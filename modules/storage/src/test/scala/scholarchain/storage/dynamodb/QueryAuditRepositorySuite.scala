package scholarchain.storage.dynamodb

import scholarchain.core.ids.{ContentHash, EvidenceBundleId, EvidenceId}
import scholarchain.core.model.{
  AnswerClaim,
  AnswerProvenance,
  AnswerResponse,
  ClaimVerification,
  EvidenceBundle,
  EvidenceItem,
  EvidenceType,
  IdentityOutcome,
  IdentityOutcomeStatus,
  ModelAttempt,
  ModelAttemptOutcome,
  QueryAuditRecord,
  QueryOperation,
  QueryPlan,
  StageTiming,
  VerificationStatus
}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.AttrValue.S

/**
 * QueryAuditRepository (EvidenceBundle table, EB4): `QueryAuditRecord.checkForWrite` runs before
 * any write (so only principal-bearing query-audit-v2 records are stored), writes are put-if-absent
 * with content comparison (identical = Unchanged, different = CONFLICT, never overwritten), records
 * never expire, reads are verified (a stored legacy query-audit-v1 still reads back), and bundle
 * reads and the byQuery index never see audit items.
 */
class QueryAuditRepositorySuite extends munit.FunSuite {
  import StorageFixtures.*

  private val queryId = "qry-audit-1"

  private val plan = QueryPlan(
    QueryPlan.SchemaVersion,
    queryId,
    "planner-v1",
    ContentHash.ofText("who coauthored with r0?"),
    None,
    None,
    Vector(QueryOperation.DirectCoauthors),
    Some(Window),
    Vector.empty,
    Vector(r(0)),
    Vector.empty,
    Vector.empty,
    Vector.empty,
    None,
    10,
    5,
    2
  )

  private val bundle: EvidenceBundle = {
    val edgeEv = EvidenceItem(
      EvidenceItem.SchemaVersion,
      EvidenceId.of(EvidenceType.CoauthorEdge, e01.edgeId, GraphRun).toOption.get,
      EvidenceType.CoauthorEdge,
      e01.edgeId,
      Vector(r(0), r(1)),
      None,
      "s3://graph-bucket/x",
      None,
      None,
      Some(Window),
      None,
      None,
      prov("spark.coauthor-graph", Policy, Vector(e01.edgeId))
    )
    EvidenceBundle(
      EvidenceBundle.SchemaVersion,
      EvidenceBundleId.of(queryId, Vector(edgeEv.evidenceId)).toOption.get,
      queryId,
      GraphRun,
      "bundle-builder-v1",
      Vector(r(0)),
      Vector(edgeEv),
      Vector.empty
    )
  }

  private val answer = AnswerResponse(
    AnswerResponse.SchemaVersion,
    queryId,
    false,
    "r0 and r1 coauthored two works.",
    Vector(AnswerClaim(
      "claim-1",
      "They coauthored two works.",
      Vector(bundle.graphEvidence.head.evidenceId),
      VerificationStatus.Verified,
      None
    )),
    bundle.bundleId,
    bundle.evidenceIds,
    AnswerProvenance(
      GraphRun,
      "planner-v1",
      Vector("synthesis-v1"),
      Vector("model-x"),
      ContentHash.ofText("answer text")
    )
  )

  private val principal = "demo-client"

  private val record = QueryAuditRecord(
    QueryAuditRecord.SchemaVersion,
    queryId,
    Some(principal),
    plan.questionHash,
    "planner-v1",
    Vector(QueryOperation.DirectCoauthors),
    Vector(r(0)),
    Vector(IdentityOutcome("Researcher 0", IdentityOutcomeStatus.Resolved, Some(r(0)))),
    bundle.bundleId,
    bundle.graphEvidence.map(_.evidenceId),
    Vector.empty,
    Vector.empty,
    Vector(MetricVersion),
    GraphRun,
    Policy,
    Vector("synthesis-v1"),
    Vector("query-plan-v1", QueryAuditRecord.SchemaVersion),
    Vector("collaboration-workflow-v1"),
    Vector("model-x"),
    Vector(ModelAttempt("model-x", 1, ModelAttemptOutcome.Valid, Some(1200), Some(150), 40L)),
    Some(1200L),
    Some(150L),
    Some(1100),
    Vector(StageTiming("plan", 2L), StageTiming("synthesize", 40L)),
    60L,
    Vector(ClaimVerification("claim-1", VerificationStatus.Verified)),
    false,
    ContentHash.ofText("answer text"),
    Vector.empty,
    "2026-11-03T16:53:07Z"
  )

  test("the record and its persisted plan, bundle and answer are consistent (fixture check)") {
    assertEquals(QueryAuditRecord.checkAgainst(record, Some(plan), bundle, answer), Vector.empty)
  }

  test("put stores the record once, without TTL; get returns exactly it; a rerun is Unchanged") {
    val store = new InMemoryDynamoStore
    val repo = new QueryAuditRepository(store, retrier())
    assertEquals(repo.put(record), Right(WriteOutcome.Created))
    assertEquals(repo.put(record), Right(WriteOutcome.Unchanged))
    assertEquals(store.writeCount, 1)
    assertEquals(repo.get(queryId), Right(Some(record)))
    val item = store.items(LogicalTable.EvidenceBundle).head
    assertEquals(Item.str(item, "bundleId"), Some("QA#" + queryId))
    assertEquals(Item.str(item, "recordKey"), Some("QUERY_AUDIT"))
    assert(!item.contains("expiresAt"), "audit records never expire")
    assert(TableDesigns.EvidenceBundle.ttlAttribute.isEmpty)
    assert(TableDesigns.EvidenceBundle.immutable)
    assertEquals(repo.get("qry-audit-2"), Right(None))
  }

  test(
    "a conflicting rewrite for the same query is CONFLICT and never overwrites the stored record"
  ) {
    val store = new InMemoryDynamoStore
    val repo = new QueryAuditRepository(store, retrier())
    assertEquals(repo.put(record), Right(WriteOutcome.Created))
    val later = record.copy(recordedAt = "2026-11-03T16:54:00Z", latencyMs = 70L)
    assert(repo.put(later).left.exists(_.isInstanceOf[StorageError.Conflict]), repo.put(later))
    val flipped = record.copy(abstained = true)
    assert(repo.put(flipped).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(store.writeCount, 1)
    assertEquals(repo.get(queryId), Right(Some(record)))
  }

  test(
    "the core validator runs before the write: invalid or provenance-free records write nothing"
  ) {
    val store = new InMemoryDynamoStore
    val repo = new QueryAuditRepository(store, retrier())
    val invalid = Vector(
      record.copy(graphRunId = ""), // missing graph-run provenance
      record.copy(answerHash = "not-a-hash"),
      record.copy(promptVersions = Vector.empty),
      record.copy(evidenceBundleId = bundle.bundleId.dropRight(1) + "0"),
      record.copy(inputTokens = Some(1L)), // not the attempts' sum
      record.copy(recordedAt = "2026-11-03T16:53:07+01:00"),
      record.copy(stageTimings = Vector(StageTiming("plan", 100L))), // exceeds latencyMs
      record.copy(queryId = "bad id")
    )
    invalid.foreach { r =>
      val out = repo.put(r)
      assert(out.left.exists(_.isInstanceOf[StorageError.Invalid]), s"$out for $r")
    }
    assert(repo.put(null).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(store.writeCount, 0)
    assertEquals(store.callCount, 0, "no request is sent for an invalid record")
  }

  test("putChecked refuses an audit that disagrees with the persisted plan, bundle or answer") {
    val store = new InMemoryDynamoStore
    val repo = new QueryAuditRepository(store, retrier())
    val wrongHash = record.copy(answerHash = ContentHash.ofText("another answer"))
    val out = repo.putChecked(wrongHash, Some(plan), bundle, answer)
    assert(
      out.left.exists {
        case StorageError.Invalid(m) => m.contains("answer.answerHash=ID_MISMATCH")
        case _ => false
      },
      out
    )
    val wrongClaims =
      record.copy(verification =
        Vector(ClaimVerification("claim-1", VerificationStatus.Unsupported))
      )
    assert(repo.putChecked(wrongClaims, Some(plan), bundle, answer).isLeft)
    assertEquals(store.writeCount, 0)
    assertEquals(repo.putChecked(record, Some(plan), bundle, answer), Right(WriteOutcome.Created))
    assertEquals(repo.get(queryId), Right(Some(record)))
  }

  test("reads are retried through throttling and verified against the stored hash") {
    val store = new InMemoryDynamoStore
    val repo = new QueryAuditRepository(store, retrier())
    assertEquals(repo.put(record), Right(WriteOutcome.Created))
    store.injectFailures(StorageError.Throttled("slow down"), StorageError.Transient("503"))
    assertEquals(repo.get(queryId), Right(Some(record)))
    store.injectFailures(StorageError.AccessDenied("no"))
    assert(repo.get(queryId).left.exists(_.isInstanceOf[StorageError.AccessDenied]))
    assert(repo.get("not a query id").left.exists(_.isInstanceOf[StorageError.Invalid]))

    // A payload whose hash does not match, or a record of another query, is CORRUPT.
    val tamperStore = new InMemoryDynamoStore
    val json = scholarchain.core.json.CoreJson.encode(record).toOption.get
    assert(tamperStore.putItem(
      LogicalTable.EvidenceBundle,
      Map(
        "bundleId" -> S("QA#" + queryId),
        "recordKey" -> S("QUERY_AUDIT"),
        "auditQueryId" -> S(queryId),
        "auditJson" -> S(json.replace("\"latencyMs\":60", "\"latencyMs\":61")),
        "contentHash" -> S(ContentHash.ofText(json))
      ),
      WriteCondition.NotExists("bundleId")
    ).isRight)
    val other = record.copy(
      queryId = "qry-audit-9",
      evidenceBundleId =
        EvidenceBundleId.of("qry-audit-9", record.graphEvidenceIds).toOption.get
    )
    val otherJson = scholarchain.core.json.CoreJson.encode(other).toOption.get
    assert(tamperStore.putItem(
      LogicalTable.EvidenceBundle,
      Map(
        "bundleId" -> S("QA#qry-audit-3"),
        "recordKey" -> S("QUERY_AUDIT"),
        "auditQueryId" -> S("qry-audit-3"),
        "auditJson" -> S(otherJson),
        "contentHash" -> S(ContentHash.ofText(otherJson))
      ),
      WriteCondition.NotExists("bundleId")
    ).isRight)
    val tampered = new QueryAuditRepository(tamperStore, retrier())
    assert(tampered.get(queryId).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    assert(tampered.get("qry-audit-3").left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test("audit items stay out of bundle reads and the byQuery index (EB1-EB4 against each other)") {
    val store = new InMemoryDynamoStore
    val bundles = new EvidenceBundleRepository(store, retrier())
    val audits = new QueryAuditRepository(store, retrier())
    assertEquals(bundles.put(bundle), Right(WriteOutcome.Created))
    assertEquals(audits.put(record), Right(WriteOutcome.Created))
    assertEquals(bundles.bundlesForQuery(queryId, 10), Right(Vector(bundle.bundleId)))
    assertEquals(bundles.get(bundle.bundleId), Right(Some(bundle)))
    assertEquals(bundles.get("QA#" + queryId), Right(None))
    assertEquals(audits.get(queryId), Right(Some(record)))
    // A second query's audit is not returned for the first.
    val q2 = "qry-audit-2"
    val second = record.copy(
      queryId = q2,
      evidenceBundleId = EvidenceBundleId.of(q2, record.graphEvidenceIds).toOption.get
    )
    assertEquals(audits.put(second), Right(WriteOutcome.Created))
    assertEquals(audits.get(queryId), Right(Some(record)))
    assertEquals(audits.get(q2), Right(Some(second)))
  }

  // ---- principal (query-audit-v2) -------------------------------------------------------------

  test("the submitting principal survives the round trip and is part of the stored payload") {
    val store = new InMemoryDynamoStore
    val repo = new QueryAuditRepository(store, retrier())
    assertEquals(repo.put(record), Right(WriteOutcome.Created))
    val got = repo.get(queryId).toOption.flatten
    assertEquals(got.flatMap(_.principalId), Some(principal))
    assertEquals(got.map(_.schemaVersion), Some(QueryAuditRecord.SchemaVersion))
    assert(got.exists(QueryAuditRecord.isRecordedFor(_, principal)))
    assert(!got.exists(QueryAuditRecord.isRecordedFor(_, "other-client")))
    val item = store.items(LogicalTable.EvidenceBundle).head
    assertEquals(Item.str(item, "auditSchemaVersion"), Some("query-audit-v2"))
    assert(Item.str(item, "auditJson").exists(_.contains("\"principalId\":\"demo-client\"")))
    // The same query recorded for another principal is a different record: CONFLICT, no overwrite.
    val stolen = record.copy(principalId = Some("other-client"))
    assert(repo.put(stolen).left.exists(_.isInstanceOf[StorageError.Conflict]), repo.put(stolen))
    assertEquals(store.writeCount, 1)
    assertEquals(repo.get(queryId).toOption.flatten.flatMap(_.principalId), Some(principal))
  }

  test("a query-audit-v2 record without a well-formed principal is refused before any request") {
    val store = new InMemoryDynamoStore
    val repo = new QueryAuditRepository(store, retrier())
    Vector(None, Some(""), Some("Not A Principal")).foreach { p =>
      val out = repo.put(record.copy(principalId = p))
      assert(
        out.left.exists {
          case StorageError.Invalid(m) => m.contains("principalId=MISSING_PROVENANCE")
          case _ => false
        },
        s"$out for $p"
      )
      val checked = repo.putChecked(record.copy(principalId = p), Some(plan), bundle, answer)
      assert(checked.left.exists(_.isInstanceOf[StorageError.Invalid]), s"$checked for $p")
    }
    val nullPrincipal = repo.put(record.copy(principalId = null))
    assert(nullPrincipal.left.exists(_.isInstanceOf[StorageError.Invalid]), nullPrincipal)
    assertEquals(store.callCount, 0, "no request is sent for a principal-less record")
  }

  private val legacyV1 = record.copy(
    schemaVersion = QueryAuditRecord.LegacySchemaVersionV1,
    principalId = None,
    schemaVersions = Vector("query-plan-v1", QueryAuditRecord.LegacySchemaVersionV1)
  )

  test("a legacy query-audit-v1 record is never written, by put or putChecked") {
    // The fixture is a valid v1 record: only the write rule refuses it.
    assertEquals(QueryAuditRecord.validator.validate(legacyV1), Vector.empty)
    val store = new InMemoryDynamoStore
    val repo = new QueryAuditRepository(store, retrier())
    def isUnsupported(out: Either[StorageError, WriteOutcome]) =
      out.left.exists {
        case StorageError.Invalid(m) => m.contains("schemaVersion=UNSUPPORTED_SCHEMA_VERSION")
        case _ => false
      }
    assert(isUnsupported(repo.put(legacyV1)), repo.put(legacyV1))
    assert(isUnsupported(repo.putChecked(legacyV1, Some(plan), bundle, answer)))
    // A v1 record carrying a principal is refused too (INCONSISTENT and read-only).
    assert(repo.put(legacyV1.copy(principalId = Some(principal))).isLeft)
    assertEquals(store.callCount, 0)
    assertEquals(repo.get(queryId), Right(None))
  }

  test("a stored legacy query-audit-v1 record still reads back, visible to no principal") {
    val store = new InMemoryDynamoStore
    val json = scholarchain.core.json.CoreJson.encode(legacyV1).toOption.get
    assert(!json.contains("principalId"), json)
    assert(store.putItem(
      LogicalTable.EvidenceBundle,
      Map(
        "bundleId" -> S("QA#" + queryId),
        "recordKey" -> S("QUERY_AUDIT"),
        "auditQueryId" -> S(queryId),
        "auditBundleId" -> S(legacyV1.evidenceBundleId),
        "auditSchemaVersion" -> S(QueryAuditRecord.LegacySchemaVersionV1),
        "auditJson" -> S(json),
        "contentHash" -> S(ContentHash.ofText(json))
      ),
      WriteCondition.NotExists("bundleId")
    ).isRight)
    val repo = new QueryAuditRepository(store, retrier())
    val got = repo.get(queryId)
    assertEquals(got, Right(Some(legacyV1)))
    assert(!got.toOption.flatten.exists(QueryAuditRecord.isRecordedFor(_, principal)))
    // It cannot be replaced by a v2 record either: the stored audit is never overwritten.
    assert(repo.put(record).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(repo.get(queryId), Right(Some(legacyV1)))
  }
}

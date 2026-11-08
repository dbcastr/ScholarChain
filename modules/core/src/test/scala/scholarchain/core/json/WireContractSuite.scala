package scholarchain.core.json

import scholarchain.core.Fixtures.*
import scholarchain.core.{JobFixtures, TestResources}
import scholarchain.core.model.*
import scholarchain.core.validation.{Validator, ViolationCode}
import upickle.default.ReadWriter

/**
 * Frozen JSON wire examples (src/test/resources/scholarchain/core/wire/<schemaVersion>.json). The
 * encoder must reproduce each file byte for byte and the decoder must read it back to the same
 * record, under both Scala 3 and Scala 2.13.
 */
class WireContractSuite extends munit.FunSuite {

  private def frozen[A: ReadWriter: Validator](schemaVersion: String, record: A): Unit =
    frozenAs(schemaVersion, record)

  /** `name` is the file stem: the schema version, optionally with a `-<variant>` suffix. */
  private def frozenAs[A: ReadWriter: Validator](name: String, record: A): Unit =
    test(s"wire example $name is frozen and round-trips") {
      val expected = TestResources.text(s"/scholarchain/core/wire/$name.json")
      assertEquals(CoreJson.encode(record), Right(expected))
      assertEquals(CoreJson.decode[A](expected), Right(record))
    }

  frozen(WorkRecord.SchemaVersion, Work)
  frozenAs("work-v2-openalex", OpenAlexWork)
  frozen(MatchCandidate.SchemaVersion, ResearcherCandidate)
  frozenAs("match-candidate-v1-work", WorkCandidate)
  frozen(ExactIdGroup.SchemaVersion, IdGroup)
  frozen(ResearcherProfileEvidence.SchemaVersion, OrcidProfile)
  frozen(CitationLink.SchemaVersion, Citation)
  frozen(WorkAbstract.SchemaVersion, Abstract)
  frozen(RejectRecord.SchemaVersion, Reject)
  frozen(CanonicalResearcher.SchemaVersion, Researcher)
  frozen(AuthorshipRecord.SchemaVersion, Authorship)
  frozen(PublicationTeam.SchemaVersion, Team)
  frozen(CoauthorPairCandidate.SchemaVersion, PairCandidate)
  frozen(CoauthorEdge.SchemaVersion, Edge)
  frozen(ResearcherMetrics.SchemaVersion, Metrics)
  frozenAs("researcher-metrics-v2-member", IncompleteMetrics)
  frozenAs("researcher-metrics-v2-component", ComponentIncompleteMetrics)
  frozen(Venue.SchemaVersion, VenueRecord)
  frozen(Institution.SchemaVersion, InstitutionRecord)
  frozen(Topic.SchemaVersion, TopicRecord)
  frozen(MatchDecision.SchemaVersion, Decision)
  frozen(GraphNode.SchemaVersion, Node)
  frozen(GraphEdge.SchemaVersion, CoauthorGraphEdge)
  frozen(EvidenceItem.SchemaVersion, MetricEvidence)
  frozen(EvidenceBundle.SchemaVersion, Bundle)
  frozen(QueryPlan.SchemaVersion, Plan)
  frozen(AnswerResponse.SchemaVersion, Answer)
  frozenAs("answer-response-v1-abstained-no-model", AbstainedAnswer)
  frozen(RunManifest.SchemaVersion, Manifest)
  frozen(QueryAuditRecord.SchemaVersion, Audit)
  frozenAs("query-audit-v2-abstained", AbstainedAudit)
  // The legacy query-audit-v1 examples, committed in Phase 9, still read and write byte for byte.
  frozenAs("query-audit-v1", LegacyAudit)
  frozenAs("query-audit-v1-abstained", LegacyAbstainedAudit)
  frozen(QueryJob.SchemaVersion, JobFixtures.Running)
  frozenAs("query-job-v1-failed", JobFixtures.FailedRetry)
  frozen(IdempotencyRecord.SchemaVersion, JobFixtures.Idempotency)
  frozen(QueryJobMessage.SchemaVersion, JobFixtures.Message)

  private val workJson = TestResources.text("/scholarchain/core/wire/work-v2.json")
  private val workV1Json = TestResources.text("/scholarchain/core/wire/work-v1.json")
  private def workObj = ujson.read(workJson).obj

  private def codes(e: Either[CodecError, ?]): Vector[String] =
    e.fold(_.violations.map(_.code), _ => Vector.empty)

  test("an author mention embedded in a work decodes on its own") {
    val m = ujson.write(ujson.read(workJson)("authors")(0))
    assertEquals(CoreJson.decode[AuthorMention](m), Right(Mention1))
  }

  test("map fields are written with sorted keys regardless of insertion order") {
    val d = Decision.copy(features = Map("z" -> 1.0, "m" -> 0.5, "a" -> 0.25))
    val json = CoreJson.writeUnchecked(d)
    assert(json.contains("\"features\":{\"a\":0.25,\"m\":0.5,\"z\":1}"), json)
  }

  test("whole-number doubles are written without a fraction and read back equal") {
    assert(workJson.nonEmpty)
    val json = TestResources.text("/scholarchain/core/wire/researcher-metrics-v2.json")
    assert(json.contains("\"weightedDegree\":6,"), json)
    assertEquals(CoreJson.decode[ResearcherMetrics](json).map(_.weightedDegree), Right(6.0))
  }

  // researcher-metrics-v2: completeness fields. Cut-over, not a legacy read path.
  private val metricsV2Json =
    TestResources.text("/scholarchain/core/wire/researcher-metrics-v2.json")
  private val metricsMemberJson =
    TestResources.text("/scholarchain/core/wire/researcher-metrics-v2-member.json")
  private val metricsV1Json =
    TestResources.text("/scholarchain/core/wire/researcher-metrics-v1.json")

  private val completenessKeys = Vector(
    "unexpandedTeamWorkCount",
    "unexpandedTeamWorkIds",
    "unexpandedCoauthorOccurrences",
    "pairExpansionLimit",
    "degreeMeasuresComplete",
    "structuralMeasuresComplete"
  )

  test("researcher-metrics-v2 writes the completeness fields between coreness and provenance") {
    assert(
      metricsV2Json.contains(
        "\"coreness\":2,\"unexpandedTeamWorkCount\":0,\"unexpandedTeamWorkIds\":[]," +
          "\"unexpandedCoauthorOccurrences\":0,\"pairExpansionLimit\":null," +
          "\"degreeMeasuresComplete\":true,\"structuralMeasuresComplete\":true,\"provenance\":"
      ),
      metricsV2Json
    )
    assert(
      metricsMemberJson.contains(
        "\"unexpandedTeamWorkCount\":1," +
          "\"unexpandedTeamWorkIds\":[\"doi:10.5555/scholarchain-synthetic.0002\"]," +
          "\"unexpandedCoauthorOccurrences\":100,\"pairExpansionLimit\":100," +
          "\"degreeMeasuresComplete\":false,\"structuralMeasuresComplete\":false,"
      ),
      metricsMemberJson
    )
  }

  test("the committed researcher-metrics-v1 example is refused, never read as complete") {
    assertEquals(ResearcherMetrics.RetiredSchemaVersionV1, "researcher-metrics-v1")
    val r = CoreJson.decode[ResearcherMetrics](metricsV1Json)
    assertEquals(
      r.swap.map(_.violations.map(v => v.path -> v.code)),
      Right(Vector("schemaVersion" -> ViolationCode.UnsupportedSchemaVersion))
    )
    // A v1 label on a body that carries every v2 field is refused too: the label decides.
    val relabelled = ujson.read(metricsV2Json).obj
    relabelled("schemaVersion") = ujson.Str("researcher-metrics-v1")
    assertEquals(
      codes(CoreJson.decode[ResearcherMetrics](ujson.write(relabelled))),
      Vector(ViolationCode.UnsupportedSchemaVersion)
    )
    // A v1 body relabelled v2 lacks the completeness keys and is malformed, not defaulted.
    val upgraded = ujson.read(metricsV1Json).obj
    upgraded("schemaVersion") = ujson.Str("researcher-metrics-v2")
    assertEquals(
      codes(CoreJson.decode[ResearcherMetrics](ujson.write(upgraded))),
      Vector("MALFORMED_JSON")
    )
  }

  test("a researcher-metrics-v2 object missing any completeness key is rejected") {
    completenessKeys.foreach { k =>
      val o = ujson.read(metricsV2Json).obj
      o.remove(k)
      val r = CoreJson.decode[ResearcherMetrics](ujson.write(o))
      assertEquals(codes(r), Vector("MALFORMED_JSON"), k)
      assert(r.swap.exists(_.violations.head.message.contains(k)), s"$k: $r")
    }
  }

  test("JSON null in a required completeness field is rejected, never read as 0 or complete") {
    completenessKeys.filterNot(_ == "pairExpansionLimit").foreach { k =>
      val o = ujson.read(metricsV2Json).obj
      o(k) = ujson.Null
      val r = CoreJson.decode[ResearcherMetrics](ujson.write(o))
      assert(r.isLeft, s"$k = null decoded as $r")
    }
    // Same on the incomplete example: a null flag or count must not turn it into a complete row.
    Vector("unexpandedCoauthorOccurrences", "degreeMeasuresComplete").foreach { k =>
      val o = ujson.read(metricsMemberJson).obj
      o(k) = ujson.Null
      assert(CoreJson.decode[ResearcherMetrics](ujson.write(o)).isLeft, k)
    }
  }

  test("JSON null at any numeric or boolean researcher-metrics key is MALFORMED_JSON naming it") {
    assert(ResearcherMetrics.NonNullablePrimitiveKeys.contains("distinctCoauthorCount"))
    ResearcherMetrics.NonNullablePrimitiveKeys.foreach { k =>
      val o = ujson.read(metricsV2Json).obj
      assert(o.contains(k), k)
      o(k) = ujson.Null
      val r = CoreJson.decode[ResearcherMetrics](ujson.write(o))
      assertEquals(codes(r), Vector("MALFORMED_JSON"), k)
      assert(r.swap.exists(_.violations.head.message.contains(s"$k must not be null")), s"$k: $r")
    }
    // The work-ID list is a reference type: null is caught by the null scan.
    val o = ujson.read(metricsV2Json).obj
    o("unexpandedTeamWorkIds") = ujson.Null
    assertEquals(
      codes(CoreJson.decode[ResearcherMetrics](ujson.write(o))),
      Vector(ViolationCode.NullField)
    )
    // pairExpansionLimit is optional: null is its None, valid when nothing is unexpanded.
    assertEquals(
      CoreJson.decode[ResearcherMetrics](metricsV2Json).map(_.pairExpansionLimit),
      Right(None)
    )
  }

  test("a researcher-metrics-v2 completeness flag that contradicts the counts is rejected") {
    val o = ujson.read(metricsMemberJson).obj
    o("degreeMeasuresComplete") = ujson.True
    o("structuralMeasuresComplete") = ujson.True
    val vs =
      CoreJson.decode[ResearcherMetrics](ujson.write(o)).fold(_.violations, _ => Vector.empty)
    assertEquals(
      vs.map(v => v.path -> v.code),
      Vector("degreeMeasuresComplete" -> ViolationCode.Inconsistent)
    )
  }

  test("None is written as an explicit null") {
    assert(workJson.contains("\"venueId\":null"))
    assert(workJson.contains("\"abstractTextRef\":null"))
    val audit = TestResources.text("/scholarchain/core/wire/query-audit-v1-abstained.json")
    assert(audit.contains("\"inputTokens\":null,\"outputTokens\":null"), audit)
    assert(audit.contains("\"modelIds\":[],\"modelAttempts\":[]"), audit)
  }

  test("an absent optional key is rejected: nullability is explicit") {
    val o = workObj
    o.remove("venueId")
    assert(CoreJson.decode[WorkRecord](ujson.write(o)).isLeft)
  }

  private val auditV2Json = TestResources.text("/scholarchain/core/wire/query-audit-v2.json")
  private val auditV1Json = TestResources.text("/scholarchain/core/wire/query-audit-v1.json")

  test("query-audit-v2 writes principalId right after queryId and requires the key on read") {
    assert(
      auditV2Json.startsWith(
        "{\"schemaVersion\":\"query-audit-v2\",\"queryId\":\"qry-example-1\",\"principalId\":\"demo-client\","
      ),
      auditV2Json
    )
    val o = ujson.read(auditV2Json).obj
    o.remove("principalId")
    val r = CoreJson.decode[QueryAuditRecord](ujson.write(o))
    assertEquals(codes(r), Vector("MALFORMED_JSON"))
    assert(
      r.swap.exists(
        _.violations.head.message.contains("query-audit-v2 requires the principalId key")
      ),
      r.toString
    )
  }

  test("a query-audit-v2 principal that is null or malformed is rejected, not defaulted") {
    Vector(ujson.Null, ujson.Str(""), ujson.Str("Demo Client"), ujson.Str("-demo")).foreach { p =>
      val o = ujson.read(auditV2Json).obj
      o("principalId") = p
      val r = CoreJson.decode[QueryAuditRecord](ujson.write(o))
      assertEquals(
        r.left.map(_.violations.map(v => v.path -> v.code)),
        Left(Vector("principalId" -> ViolationCode.MissingProvenance)),
        p.toString
      )
    }
  }

  test("legacy query-audit-v1 (no principalId key) decodes with no principal") {
    assert(!auditV1Json.contains("principalId"))
    val r = CoreJson.decode[QueryAuditRecord](auditV1Json)
    assertEquals(r, Right(LegacyAudit))
    assertEquals(r.map(_.principalId), Right(None))
    assertEquals(CoreJson.encode(LegacyAudit), Right(auditV1Json))
  }

  test("a query-audit-v1 object carrying a principalId key is rejected") {
    Vector(ujson.Str("demo-client"), ujson.Null).foreach { p =>
      val o = ujson.read(auditV1Json).obj
      o("principalId") = p
      assertEquals(
        codes(CoreJson.decode[QueryAuditRecord](ujson.write(o))),
        Vector("MALFORMED_JSON"),
        p.toString
      )
    }
  }

  test("legacy work-v1 (no externalIds key) still decodes, with externalIds empty") {
    assert(!workV1Json.contains("externalIds"))
    assertEquals(
      CoreJson.decode[WorkRecord](workV1Json),
      Right(Work.copy(schemaVersion = WorkRecord.LegacySchemaVersionV1))
    )
  }

  test("work-v2 always writes externalIds, and requires the key on read") {
    assert(workJson.endsWith(",\"externalIds\":[]}"), workJson)
    val o = workObj
    o.remove("externalIds")
    val r = CoreJson.decode[WorkRecord](ujson.write(o))
    assertEquals(codes(r), Vector("MALFORMED_JSON"))
    assert(r.swap.exists(_.violations.head.message.contains("externalIds")), r.toString)
  }

  test("a work-v1 object carrying an externalIds key is rejected") {
    val o = ujson.read(workV1Json).obj
    o("externalIds") = ujson.Arr()
    assertEquals(codes(CoreJson.decode[WorkRecord](ujson.write(o))), Vector("MALFORMED_JSON"))
  }

  test("work-v2 external IDs and the abstract reference round-trip in canonical order") {
    val json = TestResources.text("/scholarchain/core/wire/work-v2-openalex.json")
    assert(
      json.contains(
        "\"externalIds\":[{\"idType\":\"mag\",\"value\":\"9000000001\"},{\"idType\":\"pmid\",\"value\":\"90000001\"}]"
      ),
      json
    )
    assert(json.contains("\"abstractTextRef\":\"" + Abstract.contentHash + "\""), json)
  }

  test("candidate features are written with sorted keys; block keys are a canonical set") {
    val json = TestResources.text("/scholarchain/core/wire/match-candidate-v1.json")
    assert(
      json.contains("\"features\":{\"coauthorJaccard\":0.5,\"nameExact\":1,\"yearGap\":0}"),
      json
    )
    assert(json.contains("\"blockKeys\":[\"R|ilsa|v\",\"R|varnquist|i\"]"), json)
  }

  test("unknown keys are rejected") {
    val o = workObj
    o("unexpected") = ujson.Str("x")
    val r = CoreJson.decode[WorkRecord](ujson.write(o))
    assert(r.isLeft)
    assertEquals(codes(r), Vector("MALFORMED_JSON"))
  }

  test("a record without a provenance key is rejected") {
    val o = workObj
    o.remove("provenance")
    val r = CoreJson.decode[WorkRecord](ujson.write(o))
    assertEquals(codes(r), Vector("MALFORMED_JSON"))
    assert(r.swap.exists(_.violations.head.message.contains("provenance")), r.toString)
  }

  test("a null provenance is rejected as MISSING_PROVENANCE") {
    val o = workObj
    o("provenance") = ujson.Null
    assertEquals(
      codes(CoreJson.decode[WorkRecord](ujson.write(o))),
      Vector(ViolationCode.MissingProvenance)
    )
  }

  test("an empty provenance (no sources, no record IDs, no run) is rejected") {
    val o = workObj
    o("provenance")("sources") = ujson.Arr()
    o("provenance")("sourceRecordIds") = ujson.Arr()
    o("provenance")("runId") = ujson.Str("")
    val r = CoreJson.decode[WorkRecord](ujson.write(o))
    val vs = r.fold(_.violations, _ => Vector.empty)
    // Three structural failures plus the two own-source failures (dblp source, own record ID).
    assertEquals(
      vs.filter(_.code == ViolationCode.MissingProvenance).map(_.path),
      Vector(
        "provenance.sources",
        "provenance.sourceRecordIds",
        "provenance.runId",
        "provenance.sources",
        "provenance.sourceRecordIds"
      ),
      vs.toString
    )
  }

  test("null in a required string field is rejected as NULL_FIELD") {
    val o = workObj
    o("title") = ujson.Null
    assertEquals(
      codes(CoreJson.decode[WorkRecord](ujson.write(o))),
      Vector(ViolationCode.NullField)
    )
  }

  test("an unsupported schema version is reported as such before the typed read") {
    val o = workObj
    o("schemaVersion") = ujson.Str("work-v9")
    o("someFutureField") = ujson.Num(1)
    assertEquals(
      codes(CoreJson.decode[WorkRecord](ujson.write(o))),
      Vector(ViolationCode.UnsupportedSchemaVersion)
    )
    val missing = workObj
    missing.remove("schemaVersion")
    assertEquals(codes(CoreJson.decode[WorkRecord](ujson.write(missing))), Vector("MALFORMED_JSON"))
  }

  test("a nested author mention with an unsupported schema version is rejected") {
    val o = workObj
    o("authors")(0)("schemaVersion") = ujson.Str("author-mention-v9")
    assert(codes(
      CoreJson.decode[WorkRecord](ujson.write(o))
    ).contains(ViolationCode.UnsupportedSchemaVersion))
  }

  test("unknown enum values are rejected") {
    val o = workObj
    o("source") = ujson.Str("arxiv")
    assertEquals(codes(CoreJson.decode[WorkRecord](ujson.write(o))), Vector("MALFORMED_JSON"))
  }

  test("invalid JSON text is Malformed") {
    assertEquals(codes(CoreJson.decode[WorkRecord]("{not json")), Vector("MALFORMED_JSON"))
  }

  test("encode refuses to write an invalid record") {
    val r = CoreJson.encode(Work.copy(provenance = null))
    assertEquals(codes(r), Vector(ViolationCode.MissingProvenance))
  }

  test("enum wire strings are frozen") {
    assertEquals(
      SourceType.values.map(_.wire),
      Vector("dblp", "openalex", "orcid", "crossref", "opencitations")
    )
    assertEquals(
      MatchOutcome.values.map(_.wire),
      Vector("ACCEPTED", "REJECTED", "UNRESOLVED", "CONFLICT")
    )
    assertEquals(MatchEntityKind.values.map(_.wire), Vector("RESEARCHER", "WORK"))
    assertEquals(
      EvidenceType.values.map(e => e.wire -> e.deterministic),
      Vector(
        "METRIC_RECORD" -> true,
        "COAUTHOR_EDGE" -> true,
        "GRAPH_PATH" -> true,
        "PUBLICATION" -> true,
        "COMMUNITY_RECORD" -> true,
        "IDENTITY_RESOLUTION" -> true,
        "TEXT_CHUNK" -> false,
        "RESEARCHER_PROFILE" -> false,
        "COMMUNITY_SUMMARY" -> false,
        "PATH_SUMMARY" -> false,
        "TOPIC_INSTITUTION_SUMMARY" -> false
      )
    )
    assertEquals(
      CollaborationMetric.values.map(_.wire),
      Vector(
        "PUBLICATION_COUNT",
        "DISTINCT_COAUTHOR_COUNT",
        "TOTAL_COAUTHOR_OCCURRENCES",
        "AVERAGE_COAUTHORS_PER_PAPER",
        "MAXIMUM_COAUTHORS_ON_ONE_PAPER",
        "WEIGHTED_DEGREE",
        "BRIDGE_SCORE",
        "CORENESS"
      )
    )
    assertEquals(
      QueryOperation.values.map(_.wire),
      Vector(
        "RESEARCHER_RANKING",
        "MAXIMUM_TEAM_SIZE",
        "DIRECT_COAUTHORS",
        "SHORTEST_PATH",
        "COMPONENT_LOOKUP",
        "COMMUNITY_COMPARISON",
        "BRIDGE_RANKING",
        "TEMPORAL_COMPARISON",
        "TOPIC_FILTER",
        "INSTITUTION_FILTER",
        "SEMANTIC_EXPLANATION"
      )
    )
    assertEquals(
      VerificationStatus.values.map(_.wire),
      Vector("VERIFIED", "PARTIALLY_SUPPORTED", "UNSUPPORTED", "CONFLICTING")
    )
    assertEquals(
      IdentityOutcomeStatus.values.map(_.wire),
      Vector("RESOLVED", "AMBIGUOUS", "LOW_CONFIDENCE", "NOT_FOUND", "LOOKUP_FAILED")
    )
    assertEquals(
      ModelAttemptOutcome.values.map(_.wire),
      Vector("VALID", "INVALID_OUTPUT", "MODEL_FAILURE")
    )
    assertEquals(
      GraphNodeType.values.map(_.wire),
      Vector(
        "Researcher",
        "AuthorMention",
        "Work",
        "Venue",
        "Institution",
        "Topic",
        "TextChunk",
        "DatasetSnapshot"
      )
    )
    assertEquals(
      GraphEdgeType.values.map(e => e.wire -> e.undirected),
      Vector(
        "AUTHORED" -> false,
        "RESOLVES_TO" -> false,
        "COAUTHORED_WITH" -> true,
        "PUBLISHED_IN" -> false,
        "AFFILIATED_WITH" -> false,
        "HAS_TOPIC" -> false,
        "DERIVED_FROM" -> false,
        "SUPPORTED_BY" -> false
      )
    )
    assertEquals(
      QueryJobState.values.map(s => s.wire -> s.terminal),
      Vector("QUEUED" -> false, "RUNNING" -> false, "SUCCEEDED" -> true, "FAILED" -> true)
    )
    assertEquals(QueryExecutionMode.values.map(_.wire), Vector("SYNC", "ASYNC"))
    assertEquals(IdempotencyState.values.map(_.wire), Vector("IN_PROGRESS", "COMPLETED"))
    assertEquals(IdempotentOperation.values.map(_.wire), Vector("POST /v1/query"))
  }

  test("every versioned record declares exactly its own schema version as supported") {
    val declared = Vector(
      AuthorMention.SupportedSchemaVersions -> "author-mention-v1",
      CanonicalResearcher.SupportedSchemaVersions -> "canonical-researcher-v1",
      AuthorshipRecord.SupportedSchemaVersions -> "authorship-v1",
      PublicationTeam.SupportedSchemaVersions -> "publication-team-v1",
      CoauthorPairCandidate.SupportedSchemaVersions -> "coauthor-pair-candidate-v1",
      CoauthorEdge.SupportedSchemaVersions -> "coauthor-edge-v1",
      ResearcherMetrics.SupportedSchemaVersions -> "researcher-metrics-v2",
      Venue.SupportedSchemaVersions -> "venue-v1",
      Institution.SupportedSchemaVersions -> "institution-v1",
      Topic.SupportedSchemaVersions -> "topic-v1",
      MatchDecision.SupportedSchemaVersions -> "match-decision-v1",
      GraphNode.SupportedSchemaVersions -> "graph-node-v1",
      GraphEdge.SupportedSchemaVersions -> "graph-edge-v1",
      EvidenceItem.SupportedSchemaVersions -> "evidence-v1",
      EvidenceBundle.SupportedSchemaVersions -> "evidence-bundle-v1",
      QueryPlan.SupportedSchemaVersions -> "query-plan-v1",
      AnswerResponse.SupportedSchemaVersions -> "answer-response-v1",
      RunManifest.SupportedSchemaVersions -> "run-manifest-v1",
      QueryJob.SupportedSchemaVersions -> "query-job-v1",
      IdempotencyRecord.SupportedSchemaVersions -> "idempotency-record-v1",
      QueryJobMessage.SupportedSchemaVersions -> "query-job-message-v1"
    )
    declared.foreach { case (set, v) => assertEquals(set, Set(v)) }
  }

  test("the query audit writes query-audit-v2 and still reads query-audit-v1") {
    assertEquals(QueryAuditRecord.SchemaVersion, "query-audit-v2")
    assertEquals(QueryAuditRecord.LegacySchemaVersionV1, "query-audit-v1")
    assertEquals(QueryAuditRecord.SupportedSchemaVersions, Set("query-audit-v1", "query-audit-v2"))
  }

  test("ingestion contracts declare their frozen schema versions") {
    assertEquals(WorkRecord.SchemaVersion, "work-v2")
    assertEquals(WorkRecord.SupportedSchemaVersions, Set("work-v1", "work-v2"))
    val declared = Vector(
      MatchCandidate.SupportedSchemaVersions -> "match-candidate-v1",
      ExactIdGroup.SupportedSchemaVersions -> "exact-id-group-v1",
      ResearcherProfileEvidence.SupportedSchemaVersions -> "researcher-profile-evidence-v1",
      CitationLink.SupportedSchemaVersions -> "citation-link-v1",
      WorkAbstract.SupportedSchemaVersions -> "work-abstract-v1",
      RejectRecord.SupportedSchemaVersions -> "reject-record-v1"
    )
    declared.foreach { case (set, v) => assertEquals(set, Set(v)) }
  }
}

package scholarchain.adversarial.crossmodule

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

import scholarchain.adversarial.support.{GraphWorld, RepoConfig}
import scholarchain.core.ids.{ContentHash, EvidenceBundleId, IdOrdering, ResearcherId}
import scholarchain.core.model.{
  CollaborationMetric, EvidenceBundle, SourceSnapshot, SourceType, TimeWindow, VerificationStatus
}
import scholarchain.rag.workflow.{
  AnswerPolicy, ClaimVerdict, ClaimVerifier, EvidenceBuilder, GraphAccess, GraphBinding,
  SynthAssertion, SynthClaim, WorkflowConfig
}
import scholarchain.storage.common.{Clock, RejectCode, Retrier, RetryPolicy, Sleeper, StorageError}
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.loaders.{MetricsLoadReport, MetricsLoader, MetricsReader}
import scholarchain.storage.rows.{ExportProblem, ExportSource, SparkExportRows, SparkLoadExport}

/**
 * Phase 11 finding F1 across the runtime chain, starting at the Spark stage's versioned output:
 *   1. `researcher-metrics-v2` rows written by hand in the Spark load-export row format (the JSON
 *      Lines rows of `load-exports/researcher-metrics/part-*.jsonl.gz`, field names and types of
 *      spark's `ResearcherMetricsRow`, provenance as `<source>/<snapshot>` strings), packed in a
 *      `graph-load-export-v1` export anchored in its `graph-analytics-manifest.json`;
 *   2. storage: `SparkLoadExport.open` verifies the export, `SparkExportRows` decodes each row,
 *      `MetricsLoader` loads them into an in-memory DynamoDB store, `MetricsReader` reads them
 *      back;
 *   3. rag: `GraphAccess.metricRecord` and `metricFact` turn the stored record into evidence
 *      (`EvidenceBuilder`), and `ClaimVerifier` (claim-verification-v2) checks model claims against
 *      it; `AnswerPolicy` attaches the label a client sees.
 *
 * The graph (window 2015-2026, Hadoop pair-expansion limit 3):
 * {{{
 *   O1 (4 authors, above the limit: pairs never expanded) = {Zed, Xia, two others}
 *   C1 = {Zed, Yan}           the only expanded coauthorship
 * }}}
 *   - Xia: MEMBER. Stored distinct coauthors 0, weighted degree 0, component of 1, coreness 0. All
 *     four are disproved by O1 (Xia has 3 coauthors there), so "Xia has 0 distinct coauthors" or
 *     "Xia is isolated" must never be VERIFIED.
 *   - Zed: MEMBER. Stored distinct coauthors 1 (Yan) is a lower bound: PARTIALLY_SUPPORTED, O1
 *     cited.
 *   - Yan: COMPONENT. Degree measures exact (distinct coauthors 1 is VERIFIED); the component size
 *     2 is a lower bound.
 */
class IncompleteMetricsCrossModuleSuite extends munit.FunSuite {

  private val GraphRun = "run-" + "f2" * 32
  private val Window = TimeWindow(2015, 2026)
  private val Snapshot = "2026-10-03"
  private val Limit = 3
  private val O1 = "dblp:journals/adv/O1"
  private val C1 = "dblp:journals/adv/C1"
  private val MetricVersion = RepoConfig.metricVersion
  private val GraphPolicy = RepoConfig.graphPolicyVersion

  private def rid(mention: String): String =
    ResearcherId.forCluster("er-policy-v2", Vector(mention)).fold(e => fail(e), identity)
  private val Xia = rid("mention:dblp:journals/adv/O1#2")
  private val Zed = rid("mention:dblp:journals/adv/O1#1")
  private val Yan = rid("mention:dblp:journals/adv/C1#2")
  private val zedComponent = "component:" + Vector(Zed, Yan).min(IdOrdering)

  private object FixedClock extends Clock { def nowMillis(): Long = 1793000000000L }
  private val retrier = new Retrier(RetryPolicy.noRetry, FixedClock, Sleeper.blocking, () => 0.0)

  /** One row as spark's load export writes `ResearcherMetricsRow` (researcher-metrics-v2). */
  private def row(
      id: String,
      publications: Long,
      distinct: Long,
      occurrences: Long,
      maxTeam: Long,
      maxTeamWorks: Vector[String],
      weighted: Double,
      component: String,
      componentSize: Long,
      coreness: Int,
      leftOut: Vector[String],
      leftOutOccurrences: Long,
      structural: Boolean,
      schema: String = "researcher-metrics-v2"
  ): ujson.Obj = {
    val degree = leftOutOccurrences == 0L
    // Spark's LoadJson writes Long and Int as JSON integers (ujson would make a Long a string).
    def n(v: Long): ujson.Value = ujson.Num(v.toDouble)
    ujson.Obj(
      "schemaVersion" -> schema,
      "researcherId" -> id,
      "metricVersion" -> MetricVersion,
      "publicationCount" -> n(publications),
      "distinctCoauthorCount" -> n(distinct),
      "totalCoauthorOccurrences" -> n(occurrences),
      "averageCoauthorsPerPaper" -> occurrences.toDouble / publications.toDouble,
      "maximumCoauthorsOnOnePaper" -> n(maxTeam),
      "maximumTeamWorkIds" -> ujson.Arr.from(maxTeamWorks.map(ujson.Str(_))),
      "weightedDegree" -> weighted,
      "componentId" -> component,
      "componentSize" -> n(componentSize),
      "communityId" -> s"community:$id",
      "communitySize" -> n(1L),
      "bridgeMetricName" -> "cross-community-degree",
      "bridgeScore" -> 0.0,
      "coreness" -> n(coreness.toLong),
      "unexpandedTeamWorkCount" -> n(leftOut.size.toLong),
      "unexpandedTeamWorkIds" -> ujson.Arr.from(leftOut.map(ujson.Str(_))),
      "unexpandedCoauthorOccurrences" -> n(leftOutOccurrences),
      "pairExpansionLimit" -> (if (leftOut.isEmpty) ujson.Null else ujson.Num(Limit)),
      "degreeMeasuresComplete" -> degree,
      "structuralMeasuresComplete" -> structural,
      "graphPolicyVersion" -> GraphPolicy,
      "runId" -> GraphRun,
      "provenance" -> ujson.Obj(
        "sources" -> ujson.Arr(s"dblp/$Snapshot"),
        "sourceRecordIds" ->
          ujson.Arr.from(IdOrdering.canonicalSet(id +: leftOut).map(ujson.Str(_))),
        "runId" -> GraphRun,
        "producer" -> "spark.window-analytics",
        "producerVersion" -> MetricVersion,
        "contentHash" -> ujson.Null
      ),
      "windowStartYear" -> n(Window.startYear.toLong),
      "windowEndYear" -> n(Window.endYear.toLong)
    )
  }

  private val xiaRow =
    row(Xia, 1, 0, 3, 3, Vector(O1), 0.0, s"component:$Xia", 1, 0, Vector(O1), 3, false)
  private val zedRow =
    row(Zed, 2, 1, 4, 3, Vector(O1), 1.0, zedComponent, 2, 1, Vector(O1), 3, false)
  private val yanRow =
    row(Yan, 1, 1, 1, 1, Vector(C1), 1.0, zedComponent, 2, 1, Vector.empty, 0, false)

  /** The same Xia row in the retired v1 shape: no completeness field at all. */
  private val xiaV1: ujson.Obj = {
    val o = ujson.Obj.from(xiaRow.value.toSeq)
    Vector(
      "unexpandedTeamWorkCount",
      "unexpandedTeamWorkIds",
      "unexpandedCoauthorOccurrences",
      "pairExpansionLimit",
      "degreeMeasuresComplete",
      "structuralMeasuresComplete"
    ).foreach(o.value.remove)
    o("schemaVersion") = "researcher-metrics-v1"
    o
  }

  private def gzip(lines: Vector[ujson.Value]): Array[Byte] = {
    val bos = new ByteArrayOutputStream()
    val gz = new GZIPOutputStream(bos)
    gz.write(lines.map(ujson.write(_) + "\n").mkString.getBytes(StandardCharsets.UTF_8))
    gz.close()
    bos.toByteArray
  }

  /**
   * A Spark run directory in memory: `graph-analytics-manifest.json`, `load-exports/_manifest.json`
   * and one part file of `researcher-metrics`, declared under `declaredSchema`.
   */
  private def exportOf(
      rows: Vector[ujson.Value],
      declaredSchema: String = "researcher-metrics-v2"
  ): ExportSource = {
    val part = "load-exports/researcher-metrics/part-00000.jsonl.gz"
    val bytes = gzip(rows)
    val manifest = ujson.write(ujson.Obj(
      "schemaVersion" -> "graph-load-export-v1",
      "format" -> "jsonl-gzip",
      "pathsRelativeTo" -> "runDirectory",
      "runId" -> GraphRun,
      "datasets" -> ujson.Obj(
        "researcher-metrics" -> ujson.Obj(
          "schemaVersion" -> declaredSchema,
          "path" -> "load-exports/researcher-metrics",
          "recordCount" -> rows.size,
          "parquetRecordCount" -> rows.size,
          "files" -> ujson.Arr(ujson.Obj(
            "path" -> part,
            "recordCount" -> rows.size,
            "bytes" -> bytes.length,
            "sha256" -> SparkLoadExport.sha256Hex(bytes)
          ))
        )
      )
    )).getBytes(StandardCharsets.UTF_8)
    val analytics = ujson.write(ujson.Obj(
      "schemaVersion" -> "graph-analytics-manifest-v1",
      "runId" -> GraphRun,
      "loadExport" -> ujson.Obj(
        "manifest" -> "load-exports/_manifest.json",
        "schemaVersion" -> "graph-load-export-v1",
        "manifestSha256" -> ContentHash.ofBytes(manifest)
      )
    )).getBytes(StandardCharsets.UTF_8)
    val files = Map(
      "graph-analytics-manifest.json" -> analytics,
      "load-exports/_manifest.json" -> manifest,
      part -> bytes
    )
    new ExportSource {
      def describe: String = s"memory://graph/run=$GraphRun/"
      def read(path: String, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] =
        files.get(path) match {
          case Some(b) if b.length.toLong > maxBytes =>
            Left(StorageError.LimitExceeded(s"$path is larger than $maxBytes bytes"))
          case other => Right(other)
        }
      def list(dir: String, maxEntries: Int): Either[StorageError, Vector[String]] =
        Right(files.keys.filter(_.startsWith(dir + "/")).toVector.sorted.take(maxEntries))
    }
  }

  /** Verifies the export and loads `researcher-metrics` into a fresh store. */
  private def load(src: ExportSource): (InMemoryDynamoStore, MetricsLoadReport) = {
    val verified = SparkLoadExport
      .open(src, GraphRun, Set("researcher-metrics"), 1000L, 1024L * 1024L)
      .fold(ps => fail(s"export refused: $ps"), identity)
    val rows = verified.rowSource("researcher-metrics").fold(e => fail(e), identity)
    val store = new InMemoryDynamoStore
    val report =
      new MetricsLoader(
        store,
        retrier
      ).load(GraphRun, rows, 10, 1000).fold(e => fail(e.toString), identity)
    (store, report)
  }

  private lazy val cfg: WorkflowConfig = WorkflowConfig.from(
    RepoConfig.services.scholarChain,
    GraphBinding.of(
      GraphRun,
      GraphPolicy,
      MetricVersion,
      Vector(SourceSnapshot(SourceType.Dblp, Snapshot))
    ).fold(e => fail(e), identity)
  ).fold(e => fail(e), identity)

  private lazy val graph =
    GraphWorld.reader(GraphWorld.plan(Vector.empty, Vector.empty, Vector.empty).toOption.get)

  private def access(store: InMemoryDynamoStore) =
    new GraphAccess(graph, new MetricsReader(store, retrier, 10), cfg)

  /** The loaded v2 export, and the rag evidence bundle built from the three stored records. */
  private lazy val (store, report) = load(exportOf(Vector(xiaRow, zedRow, yanRow)))
  private lazy val items = Vector(Xia, Zed, Yan).map { id =>
    val stored = access(store).metricRecord(id, Window).fold(e => fail(e.toString), identity)
      .getOrElse(fail(s"no stored metric record for $id"))
    EvidenceBuilder.item(access(store).metricFact(stored, Vector.empty)).fold(
      e => fail(e),
      identity
    )
  }
  private lazy val bundle: EvidenceBundle = EvidenceBundle(
    EvidenceBundle.SchemaVersion,
    EvidenceBundleId.of("qry-adv-f1-1", items.map(_.evidenceId)).toOption.get,
    "qry-adv-f1-1",
    GraphRun,
    EvidenceBuilder.Version,
    Vector(Xia, Zed, Yan),
    items,
    Vector.empty
  )
  private def evidenceOf(id: String): String =
    items.find(_.researcherIds == Vector(id)).get.evidenceId

  private def metric(id: String, m: CollaborationMetric, v: Double): SynthAssertion =
    SynthAssertion(
      "METRIC_VALUE",
      Vector(id),
      Some(m),
      Some(Window),
      Some(v),
      None,
      None,
      None,
      None
    )
  private def componentSize(id: String, v: Double): SynthAssertion =
    SynthAssertion(
      "COMPONENT_SIZE",
      Vector(id),
      None,
      Some(Window),
      Some(v),
      None,
      None,
      None,
      None
    )

  private def verify(id: String, text: String, a: SynthAssertion*): ClaimVerdict =
    ClaimVerifier.verify(
      bundle,
      Vector(SynthClaim("claim-1", text, Vector(evidenceOf(id)), a.toVector))
    )
      .head

  test("storage: the v2 export verifies, every row decodes and loads, the flags come back") {
    assertEquals(report.rejects, Vector.empty)
    assertEquals(report.metricItemsCreated, 3)
    val reader = new MetricsReader(store, retrier, 10)
    val x = reader.metricsWithCommunitySize(Xia, Window, MetricVersion, GraphRun)
      .fold(e => fail(e.toString), identity).get
    assertEquals((x.degreeMeasuresComplete, x.structuralMeasuresComplete), (false, false))
    assertEquals(x.metrics.unexpandedTeamWorkIds, Vector(O1))
    assertEquals(x.metrics.pairExpansionLimit, Some(Limit))
    assert(!x.valueComplete(CollaborationMetric.DistinctCoauthorCount))
    assert(x.valueComplete(CollaborationMetric.PublicationCount), "team measures stay exact")
    val y = reader.metricsWithCommunitySize(Yan, Window, MetricVersion, GraphRun)
      .fold(e => fail(e.toString), identity).get
    assertEquals((y.degreeMeasuresComplete, y.structuralMeasuresComplete), (true, false))
    // A ranking of distinct coauthors over these rows is not an exact order.
    val top =
      reader.topK(GraphRun, Window, MetricVersion, CollaborationMetric.DistinctCoauthorCount, 3)
        .fold(e => fail(e.toString), identity)
    assert(top.nonEmpty && top.forall(!_.rankingComplete), top.toString)
  }

  test("rag: 'Xia has 0 distinct coauthors' is never VERIFIED; the record disproves it") {
    val v = verify(
      Xia,
      s"$Xia has 0 distinct coauthors in 2015-2026.",
      metric(Xia, CollaborationMetric.DistinctCoauthorCount, 0)
    )
    assertNotEquals(v.status, VerificationStatus.Verified)
    assertEquals(v.status, VerificationStatus.Conflicting, v.reasons.toString)
    val label = AnswerPolicy.claim(v).uncertainty.getOrElse(fail("no uncertainty label"))
    assert(label.contains(O1), label)
    // The other stored isolation values are disproved the same way.
    Vector(
      verify(
        Xia,
        s"$Xia has a weighted degree of 0 in 2015-2026.",
        metric(Xia, CollaborationMetric.WeightedDegree, 0)
      ),
      verify(
        Xia,
        s"$Xia has a coreness of 0 in 2015-2026.",
        metric(Xia, CollaborationMetric.Coreness, 0)
      ),
      verify(
        Xia,
        s"The connected component of $Xia has 1 researcher in 2015-2026.",
        componentSize(Xia, 1)
      )
    ).foreach(x =>
      assertEquals(x.status, VerificationStatus.Conflicting, s"${x.text}: ${x.reasons}")
    )
  }

  test("rag: 'Xia is isolated' and 'has no coauthors' are never VERIFIED") {
    Vector(
      s"$Xia is isolated in 2015-2026.",
      s"$Xia has no coauthors in 2015-2026.",
      s"$Xia never collaborated with anyone in 2015-2026."
    ).foreach { text =>
      val bare = verify(Xia, text)
      assertNotEquals(bare.status, VerificationStatus.Verified, text)
      val backed = verify(Xia, text, metric(Xia, CollaborationMetric.PublicationCount, 1))
      assertNotEquals(backed.status, VerificationStatus.Verified, text)
      assert(
        Set[VerificationStatus](VerificationStatus.Unsupported, VerificationStatus.Conflicting)
          .contains(backed.status),
        s"$text: ${backed.status} ${backed.reasons}"
      )
    }
  }

  test(
    "rag: Zed's stored lower bound is PARTIALLY_SUPPORTED and the label cites the left-out work"
  ) {
    val v = verify(
      Zed,
      s"$Zed has at least 1 distinct coauthor in 2015-2026.",
      metric(Zed, CollaborationMetric.DistinctCoauthorCount, 1)
    )
    assertEquals(v.status, VerificationStatus.PartiallySupported, v.reasons.toString)
    val label = AnswerPolicy.claim(v).uncertainty.getOrElse(fail("no uncertainty label"))
    assert(label.contains("lower bound"), label)
    assert(label.contains(O1), label)
    // Stating it as exact is not allowed.
    val exact = verify(
      Zed,
      s"$Zed has exactly 1 distinct coauthor in 2015-2026.",
      metric(Zed, CollaborationMetric.DistinctCoauthorCount, 1)
    )
    assertEquals(exact.status, VerificationStatus.Unsupported, exact.reasons.toString)
  }

  test("rag controls: exact measures stay VERIFIED; a COMPONENT size is only a lower bound") {
    assertEquals(
      verify(
        Xia,
        s"$Xia has 1 publication in 2015-2026.",
        metric(Xia, CollaborationMetric.PublicationCount, 1)
      ).status,
      VerificationStatus.Verified
    )
    assertEquals(
      verify(
        Yan,
        s"$Yan has 1 distinct coauthor in 2015-2026.",
        metric(Yan, CollaborationMetric.DistinctCoauthorCount, 1)
      ).status,
      VerificationStatus.Verified,
      "Yan's degree measures are complete"
    )
    val size = verify(
      Yan,
      s"The connected component of $Yan has at least 2 researchers in 2015-2026.",
      componentSize(Yan, 2)
    )
    assertEquals(size.status, VerificationStatus.PartiallySupported, size.reasons.toString)
  }

  test(
    "contrast: the same Xia row without the omission (pre-F1 Spark output) would verify '0 coauthors'"
  ) {
    // What Spark exported before F1: identical values, no left-out work, both flags true. The
    // verifier then has nothing that disproves the 0, so it VERIFIES it: the verdicts above come
    // from the completeness fields carried through storage, not from the claim wording.
    val blind =
      row(Xia, 1, 0, 3, 3, Vector(O1), 0.0, s"component:$Xia", 1, 0, Vector.empty, 0, true)
    val (s, rep) = load(exportOf(Vector(blind)))
    assertEquals((rep.metricItemsCreated, rep.rejects), (1, Vector.empty))
    val stored = access(s).metricRecord(Xia, Window).fold(e => fail(e.toString), identity).get
    val item =
      EvidenceBuilder.item(access(s).metricFact(stored, Vector.empty)).fold(fail(_), identity)
    val b = bundle.copy(
      bundleId = EvidenceBundleId.of("qry-adv-f1-1", Vector(item.evidenceId)).toOption.get,
      resolvedResearcherIds = Vector(Xia),
      graphEvidence = Vector(item)
    )
    val v = ClaimVerifier.verify(
      b,
      Vector(SynthClaim(
        "claim-1",
        s"$Xia has 0 distinct coauthors in 2015-2026.",
        Vector(item.evidenceId),
        Vector(metric(Xia, CollaborationMetric.DistinctCoauthorCount, 0))
      ))
    ).head
    assertEquals(v.status, VerificationStatus.Verified, v.reasons.toString)
  }

  test("v1 end to end: a v1 export is refused whole, and a v1 row never becomes a stored metric") {
    // A load export that declares the retired schema is refused before any row is read.
    val refused = SparkLoadExport.open(
      exportOf(Vector(xiaV1), declaredSchema = "researcher-metrics-v1"),
      GraphRun,
      Set("researcher-metrics"),
      1000L,
      1024L * 1024L
    )
    assertEquals(
      refused.left.toOption.map(_.map(_.code)),
      Some(Vector(ExportProblem.DatasetSchemaMismatch))
    )
    // A v1 row, or the v1 body relabelled v2, inside a v2 export: the row is rejected, nothing is
    // stored, and rag finds no record to build evidence from.
    val relabelled = ujson.Obj.from(xiaV1.value.toSeq)
    relabelled("schemaVersion") = "researcher-metrics-v2"
    Vector(xiaV1, relabelled).foreach { r =>
      assert(
        SparkExportRows.researcherMetrics(
          scholarchain.storage.rows.SourceRow("researcher-metrics:1", r)
        ).isLeft,
        r.toString
      )
      val (s, rep) = load(exportOf(Vector(r)))
      assertEquals(rep.metricItemsCreated, 0)
      assertEquals(rep.rejects.size, 1, rep.rejects.toString)
      assert(
        rep.rejects.head.codes.forall(c =>
          c == RejectCode.MalformedRow || c == RejectCode.ContractViolation
        ),
        rep.rejects.toString
      )
      assertEquals(access(s).metricRecord(Xia, Window), Right(None))
    }
  }
}

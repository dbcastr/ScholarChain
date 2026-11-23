package scholarchain.storage

import scholarchain.core.config.{
  NeptuneConfig,
  NeptuneLoadParallelism,
  S3VectorsConfig,
  StorageConfig,
  VectorDistanceMetric
}
import scholarchain.core.ids.{
  ChunkId,
  CoauthorEdgeId,
  ContentHash,
  GraphEdgeId,
  Hashing,
  IdOrdering
}
import scholarchain.core.model.{
  CoauthorEdge,
  GraphEdge,
  GraphEdgeType,
  GraphNode,
  GraphNodeType,
  Provenance,
  ResearcherMetrics,
  SourceSnapshot,
  SourceType,
  TimeWindow
}
import scholarchain.storage.common.{Clock, Retrier, RetryPolicy, Sleeper}
import scholarchain.storage.rows.{RowSource, SemanticSummary}
import scholarchain.storage.s3.S3Location

/** Valid core records and their Spark export row JSON, built without Spark. */
object StorageFixtures {
  val GraphRun: String = "run-" + Hashing.sha256Hex("graph-run".getBytes("UTF-8"))
  val OtherRun: String = "run-" + Hashing.sha256Hex("other-run".getBytes("UTF-8"))
  val Policy = "coauthor-graph-v2"
  val MetricVersion = "collab-metrics-v1"
  val SummaryVersion = "summary-v1"
  val Window: TimeWindow = TimeWindow(2015, 2026)
  val Window2: TimeWindow = TimeWindow(2020, 2026)
  val Dblp: SourceSnapshot = SourceSnapshot(SourceType.Dblp, "2026-10-03")
  val OpenAlex: SourceSnapshot = SourceSnapshot(SourceType.OpenAlex, "2026-10-14")

  /** Every zone gets a distinct bucket, so a test can tell which configured bucket was chosen. */
  val storageConfig: StorageConfig =
    StorageConfig(
      "raw-bucket",
      "curated-bucket",
      "graph-bucket",
      "rag-bucket",
      "reports-bucket",
      "logs-bucket"
    )
  val buckets: Set[String] = Set(
    "raw-bucket",
    "curated-bucket",
    "graph-bucket",
    "rag-bucket",
    "reports-bucket",
    "logs-bucket"
  )
  val vectorBucket = "sc-vectors-test"
  val vectorsConfig: S3VectorsConfig = S3VectorsConfig(
    vectorBucket,
    Map(
      "researchers" -> "researcher-profile-v1",
      "communities" -> "collaboration-community-v1",
      "abstracts" -> "paper-abstract-v1",
      "paths" -> "collaboration-path-v1",
      "topicInstitutions" -> "topic-institution-summary-v1"
    ),
    4,
    VectorDistanceMetric.Cosine,
    500,
    100
  )
  val neptuneConfig: NeptuneConfig = NeptuneConfig(
    "writer.neptune.test",
    "reader.neptune.test",
    8182,
    1500,
    "arn:aws:iam::123456789012:role/neptune-load",
    NeptuneLoadParallelism.Medium
  )
  val sparkRunDir: S3Location =
    S3Location("graph-bucket", s"graph/spark-graph-analytics/run=$GraphRun/")

  /** Researchers sorted by IdOrdering, so r(0) < r(1) < ... */
  val researchers: Vector[String] = (0 until 6).map(i =>
    s"sc-researcher:er-v1:${Hashing.sha256Hex(s"r$i".getBytes("UTF-8"))}"
  ).toVector.sorted(IdOrdering)
  def r(i: Int): String = researchers(i)
  def w(i: Int): String = s"dblp:conf/test/p$i"
  def mention(i: Int, pos: Int): String = s"mention:dblp:conf/test/p$i#$pos"

  def prov(
      producer: String,
      version: String,
      ids: Vector[String],
      run: String = GraphRun,
      hash: Option[String] = None
  ): Provenance =
    Provenance.canonical(Vector(Dblp, OpenAlex), ids, run, producer, version, hash)

  def node(
      id: String,
      t: GraphNodeType,
      props: Map[String, String] = Map.empty,
      run: String = GraphRun
  ): GraphNode =
    GraphNode(
      GraphNode.SchemaVersion,
      id,
      t,
      props,
      prov("spark.canonical-graph", Policy, Vector(id), run)
    )

  def edge(
      t: GraphEdgeType,
      from: String,
      to: String,
      evidence: Vector[String],
      props: Map[String, String] = Map.empty
  ): GraphEdge = {
    val ev = IdOrdering.canonicalSet(evidence)
    GraphEdge(
      GraphEdge.SchemaVersion,
      GraphEdgeId.of(t, from, to, Policy, ev).toOption.get,
      t,
      from,
      to,
      Policy,
      ev,
      props,
      prov("spark.canonical-graph", Policy, ev)
    )
  }

  def coauthor(
      a: String,
      b: String,
      window: TimeWindow,
      works: Vector[String],
      years: (Int, Int)
  ): CoauthorEdge = {
    val (x, y) = if (IdOrdering.compare(a, b) < 0) (a, b) else (b, a)
    val id = CoauthorEdgeId.of(x, y, window.startYear, window.endYear, Policy).toOption.get
    val reps = IdOrdering.canonicalSet(works)
    CoauthorEdge(
      CoauthorEdge.SchemaVersion,
      id,
      x,
      y,
      window.startYear,
      window.endYear,
      Policy,
      reps.size.toLong,
      years._1,
      years._2,
      reps,
      Some(
        s"supporting-work-ids/windowStartYear=${window.startYear}/windowEndYear=${window.endYear}#edgeId=$id"
      ),
      prov("spark.coauthor-graph", Policy, reps)
    )
  }

  def metrics(
      id: String,
      window: TimeWindow,
      pubs: Long,
      coauthors: Long,
      weighted: Double,
      community: Option[String] = Some("comm-1")
  ): ResearcherMetrics =
    ResearcherMetrics(
      ResearcherMetrics.SchemaVersion,
      id,
      window.startYear,
      window.endYear,
      MetricVersion,
      pubs,
      coauthors,
      coauthors,
      if (pubs == 0) 0.0 else coauthors.toDouble / pubs.toDouble,
      math.min(coauthors, 1L),
      if (pubs == 0) Vector.empty else Vector(w(1)),
      weighted,
      "component-1",
      3L,
      community,
      None,
      None,
      Some(1),
      0L,
      Vector.empty,
      0L,
      None,
      true,
      true,
      prov("spark.researcher-metrics", MetricVersion, Vector(id))
    )

  /**
   * `m` with `works` left out of the coauthor graph by the pair-expansion limit (Spark scope
   * MEMBER): `omitted` (> 0, <= totalCoauthorOccurrences) occurrences are missing, so both the
   * degree and the structural measures are incomplete.
   */
  def degreeIncomplete(
      m: ResearcherMetrics,
      works: Vector[String],
      omitted: Long,
      limit: Int = 100
  ): ResearcherMetrics =
    m.copy(
      unexpandedTeamWorkCount = works.size.toLong,
      unexpandedTeamWorkIds = IdOrdering.canonicalSet(works),
      unexpandedCoauthorOccurrences = omitted,
      pairExpansionLimit = Some(limit),
      degreeMeasuresComplete = false,
      structuralMeasuresComplete = false
    )

  /** `m` in a component that holds an incomplete researcher (Spark scope COMPONENT). */
  def structureIncomplete(m: ResearcherMetrics): ResearcherMetrics =
    m.copy(structuralMeasuresComplete = false)

  // ---- Spark export row JSON (modules/spark exports/Rows.scala) ---------------------------------

  def provRow(p: Provenance): ujson.Obj =
    ujson.Obj(
      "sources" -> ujson.Arr.from(p.sources.map(s => ujson.Str(Provenance.sourceKey(s)))),
      "sourceRecordIds" -> ujson.Arr.from(p.sourceRecordIds.map(ujson.Str(_))),
      "runId" -> p.runId,
      "producer" -> p.producer,
      "producerVersion" -> p.producerVersion,
      "contentHash" -> p.contentHash.map(ujson.Str(_)).getOrElse(ujson.Null)
    )

  private def strMap(m: Map[String, String]): ujson.Obj =
    ujson.Obj.from(m.toVector.sortBy(_._1).map { case (k, v) => k -> ujson.Str(v) })
  private def strs(xs: Vector[String]): ujson.Arr = ujson.Arr.from(xs.map(ujson.Str(_)))
  private def opt[A](o: Option[A])(f: A => ujson.Value): ujson.Value =
    o.map(f).getOrElse(ujson.Null)

  def nodeRow(n: GraphNode): ujson.Obj =
    ujson.Obj(
      "schemaVersion" -> n.schemaVersion,
      "nodeId" -> n.nodeId,
      "nodeType" -> n.nodeType.wire,
      "properties" -> strMap(n.properties),
      "runId" -> n.provenance.runId,
      "provenance" -> provRow(n.provenance)
    )

  def edgeRow(e: GraphEdge): ujson.Obj =
    ujson.Obj(
      "schemaVersion" -> e.schemaVersion,
      "edgeId" -> e.edgeId,
      "edgeType" -> e.edgeType.wire,
      "fromId" -> e.fromId,
      "toId" -> e.toId,
      "policyVersion" -> e.policyVersion,
      "sourceEvidence" -> strs(e.sourceEvidence),
      "properties" -> strMap(e.properties),
      "runId" -> e.provenance.runId,
      "provenance" -> provRow(e.provenance)
    )

  def coauthorRow(e: CoauthorEdge): ujson.Obj =
    ujson.Obj(
      "schemaVersion" -> e.schemaVersion,
      "edgeId" -> e.edgeId,
      "researcherA" -> e.researcherA,
      "researcherB" -> e.researcherB,
      "policyVersion" -> e.policyVersion,
      "jointPublicationCount" -> e.jointPublicationCount.toDouble,
      "firstCollaborationYear" -> e.firstCollaborationYear,
      "lastCollaborationYear" -> e.lastCollaborationYear,
      "representativeWorkIds" -> strs(e.representativeWorkIds),
      "supportingWorkIdsRef" -> opt(e.supportingWorkIdsRef)(ujson.Str(_)),
      "runId" -> e.provenance.runId,
      "provenance" -> provRow(e.provenance),
      "windowStartYear" -> e.windowStartYear,
      "windowEndYear" -> e.windowEndYear
    )

  def supportingRow(e: CoauthorEdge, work: String, year: Int): ujson.Obj =
    ujson.Obj(
      "schemaVersion" -> "supporting-work-v1",
      "edgeId" -> e.edgeId,
      "researcherA" -> e.researcherA,
      "researcherB" -> e.researcherB,
      "workId" -> work,
      "year" -> year,
      "runId" -> e.provenance.runId,
      "provenance" -> provRow(e.provenance),
      "windowStartYear" -> e.windowStartYear,
      "windowEndYear" -> e.windowEndYear
    )

  def metricsRow(m: ResearcherMetrics, communitySize: Option[Long] = Some(3L)): ujson.Obj =
    ujson.Obj(
      "schemaVersion" -> m.schemaVersion,
      "researcherId" -> m.researcherId,
      "metricVersion" -> m.metricVersion,
      "publicationCount" -> m.publicationCount.toDouble,
      "distinctCoauthorCount" -> m.distinctCoauthorCount.toDouble,
      "totalCoauthorOccurrences" -> m.totalCoauthorOccurrences.toDouble,
      "averageCoauthorsPerPaper" -> m.averageCoauthorsPerPaper,
      "maximumCoauthorsOnOnePaper" -> m.maximumCoauthorsOnOnePaper.toDouble,
      "maximumTeamWorkIds" -> strs(m.maximumTeamWorkIds),
      "weightedDegree" -> m.weightedDegree,
      "componentId" -> m.componentId,
      "componentSize" -> m.componentSize.toDouble,
      "communityId" -> opt(m.communityId)(ujson.Str(_)),
      "communitySize" ->
        opt(communitySize.filter(_ => m.communityId.isDefined))(n => ujson.Num(n.toDouble)),
      "bridgeMetricName" -> opt(m.bridgeMetricName)(ujson.Str(_)),
      "bridgeScore" -> opt(m.bridgeScore)(ujson.Num(_)),
      "coreness" -> opt(m.coreness)(n => ujson.Num(n.toDouble)),
      "unexpandedTeamWorkCount" -> m.unexpandedTeamWorkCount.toDouble,
      "unexpandedTeamWorkIds" -> strs(m.unexpandedTeamWorkIds),
      "unexpandedCoauthorOccurrences" -> m.unexpandedCoauthorOccurrences.toDouble,
      "pairExpansionLimit" -> opt(m.pairExpansionLimit)(n => ujson.Num(n.toDouble)),
      "degreeMeasuresComplete" -> m.degreeMeasuresComplete,
      "structuralMeasuresComplete" -> m.structuralMeasuresComplete,
      "graphPolicyVersion" -> Policy,
      "runId" -> m.provenance.runId,
      "provenance" -> provRow(m.provenance),
      "windowStartYear" -> m.windowStartYear,
      "windowEndYear" -> m.windowEndYear
    )

  def summary(
      entityId: String,
      documentType: String,
      text: String,
      refs: Vector[String],
      window: Option[TimeWindow],
      run: String = GraphRun
  ): SemanticSummary = {
    val hash = ContentHash.ofText(text)
    val chunk = ChunkId.of(entityId, SummaryVersion, documentType, None, hash).toOption.get
    val canonicalRefs = IdOrdering.canonicalSet(refs)
    SemanticSummary(
      chunk,
      entityId,
      text,
      hash,
      SummaryVersion,
      MetricVersion,
      canonicalRefs,
      window,
      run,
      prov(
        "spark.semantic-summaries",
        SummaryVersion,
        IdOrdering.canonicalSet(entityId +: canonicalRefs),
        run,
        Some(hash)
      ),
      documentType
    )
  }

  def summaryRow(s: SemanticSummary): ujson.Obj =
    ujson.Obj(
      "schemaVersion" -> "semantic-summary-v1",
      "chunkId" -> s.chunkId,
      "entityId" -> s.entityId,
      "text" -> s.text,
      "textHash" -> s.textHash,
      "summaryVersion" -> s.summaryVersion,
      "metricVersion" -> s.metricVersion,
      "evidenceRefs" -> strs(s.evidenceRefs),
      "windowStartYear" -> opt(s.window)(w => ujson.Num(w.startYear.toDouble)),
      "windowEndYear" -> opt(s.window)(w => ujson.Num(w.endYear.toDouble)),
      "runId" -> s.runId,
      "provenance" -> provRow(s.provenance),
      "documentType" -> s.documentType
    )

  // ---- A small, consistent graph -----------------------------------------------------------------
  //  r0 - r1 (works p1, p2)   r1 - r2 (p3)   r2 - r3 (p4)   r4 has no metric row (exclusion rule)

  val works: Vector[GraphNode] = (1 to 5).toVector.map(i =>
    node(w(i), GraphNodeType.Work, Map("title" -> s"Paper \"$i\", part one"))
  )
  val researcherNodes: Vector[GraphNode] = (0 to 4).toVector.map(i =>
    node(r(i), GraphNodeType.Researcher, Map("name" -> s"Researcher $i"))
  )
  val mentionNode: GraphNode =
    node(mention(1, 1), GraphNodeType.AuthorMention, Map("position" -> "1"))
  val allNodes: Vector[GraphNode] = works ++ researcherNodes :+ mentionNode

  val e01: CoauthorEdge = coauthor(r(0), r(1), Window, Vector(w(1), w(2)), (2016, 2018))
  val e12: CoauthorEdge = coauthor(r(1), r(2), Window, Vector(w(3)), (2019, 2019))
  val e23: CoauthorEdge = coauthor(r(2), r(3), Window, Vector(w(4)), (2021, 2021))
  val e34: CoauthorEdge = coauthor(r(3), r(4), Window, Vector(w(5)), (2022, 2022))
  val coauthorEdges: Vector[CoauthorEdge] = Vector(e01, e12, e23, e34)

  val supportingRows: Vector[ujson.Obj] = Vector(
    supportingRow(e01, w(1), 2016),
    supportingRow(e01, w(2), 2018),
    supportingRow(e12, w(3), 2019),
    supportingRow(e23, w(4), 2021),
    supportingRow(e34, w(5), 2022)
  )

  val authored: GraphEdge = edge(
    GraphEdgeType.Authored,
    mention(1, 1),
    w(1),
    Vector("dblp:conf/test/p1"),
    Map("position" -> "1")
  )
  val resolves: GraphEdge =
    edge(GraphEdgeType.ResolvesTo, mention(1, 1), r(0), Vector(mention(1, 1)))

  /**
   * The graph-edges COAUTHORED_WITH view of a coauthor edge, in Spark's current shape
   * (CoauthorGraph.buildEdge with graphEdgeEvidence): source evidence is the canonical set of the
   * representative works plus the window-scoped coauthor edge ID.
   */
  def coauthorGraphEdge(e: CoauthorEdge): GraphEdge =
    coauthorGraphEdgeWithEvidence(e, e.representativeWorkIds :+ e.edgeId)

  /** The pre-repair shape: works only, so two windows with the same works share one edge ID. */
  def legacyCoauthorGraphEdge(e: CoauthorEdge): GraphEdge =
    coauthorGraphEdgeWithEvidence(e, e.representativeWorkIds)

  def coauthorGraphEdgeWithEvidence(e: CoauthorEdge, evidence: Vector[String]): GraphEdge =
    edge(
      GraphEdgeType.CoauthoredWith,
      e.researcherA,
      e.researcherB,
      evidence,
      Map(
        "jointPublicationCount" -> e.jointPublicationCount.toString,
        "firstCollaborationYear" -> e.firstCollaborationYear.toString,
        "lastCollaborationYear" -> e.lastCollaborationYear.toString,
        "windowStartYear" -> e.windowStartYear.toString,
        "windowEndYear" -> e.windowEndYear.toString,
        "coauthorEdgeId" -> e.edgeId
      )
    ).copy(provenance = e.provenance)

  def source(name: String, rows: Vector[ujson.Value]): RowSource = RowSource.fromValues(name, rows)

  // ---- Deterministic retry -----------------------------------------------------------------------

  // Thread-safe: metrics-load and name-index-load write from several threads (WriteConcurrency).
  final class FakeClock(@volatile var now: Long) extends Clock {
    def nowMillis(): Long = synchronized(now)
  }
  final class RecordingSleeper(clock: FakeClock) extends Sleeper {
    val slept = scala.collection.mutable.ArrayBuffer.empty[Long]
    def sleep(millis: Long): Unit = clock.synchronized { slept += millis; clock.now += millis }
  }

  def retrier(maxAttempts: Int = 4): Retrier = {
    val clock = new FakeClock(0L)
    new Retrier(
      RetryPolicy.of(maxAttempts, 10L, 100L, 10000L).toOption.get,
      clock,
      new RecordingSleeper(clock),
      () => 0.5
    )
  }
}

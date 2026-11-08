package scholarchain.adversarial.support

import scholarchain.core.ids.{CoauthorEdgeId, IdOrdering, ResearcherId}
import scholarchain.storage.common.StorageError
import scholarchain.storage.neptune.{
  CoauthorSource, CypherExecutor, CypherRequest, GraphQueryBounds, GraphReader, InMemoryGraph,
  NeptuneLoadPlan, NeptuneLoadPlanner, NeptunePlanInput
}
import scholarchain.storage.rows.RowSource
import scholarchain.storage.s3.S3Location

/**
 * Builds Spark export rows (the versioned `graph-node-v1`, `coauthor-edge-v1` and
 * `supporting-work-v1` row contracts that storage decodes) for small known graphs, plans them with
 * storage's real NeptuneLoadPlanner, and serves them through the real InMemoryGraph and
 * GraphReader. Nothing here re-implements production logic: it only writes input rows.
 */
object GraphWorld {
  val RunId: String = "run-" + "d" * 64

  /** The configured graph policy: the served binding and the resolver read the graph under it. */
  lazy val Policy: String = RepoConfig.graphPolicyVersion
  val Snapshot = "2026-10-03"
  val RunDir: S3Location = S3Location("graph-bucket", s"graph/spark-graph-analytics/run=$RunId/")

  /** A stable cluster researcher ID for a short label (one dblp mention per label). */
  def rid(label: String): String =
    ResearcherId
      .forCluster("er-v1", Vector(s"mention:dblp:journals/adv/$label#1"))
      .fold(e => throw new IllegalStateException(e), identity)

  def wid(label: String): String = s"dblp:journals/adv/$label"

  def prov(recordIds: Vector[String], producer: String, version: String): ujson.Obj =
    ujson.Obj(
      "sources" -> ujson.Arr(s"dblp/$Snapshot"),
      "sourceRecordIds" -> ujson.Arr.from(IdOrdering.canonicalSet(recordIds).map(ujson.Str(_))),
      "runId" -> RunId,
      "producer" -> producer,
      "producerVersion" -> version,
      "contentHash" -> ujson.Null
    )

  def researcherNode(id: String, name: String): ujson.Obj = ujson.Obj(
    "schemaVersion" -> "graph-node-v1",
    "nodeId" -> id,
    "nodeType" -> "Researcher",
    "properties" -> ujson.Obj("displayName" -> name),
    "runId" -> RunId,
    "provenance" -> prov(Vector(id), "spark.canonical-graph", "canonical-graph-v1")
  )

  def workNode(id: String, title: String, year: Int): ujson.Obj = ujson.Obj(
    "schemaVersion" -> "graph-node-v1",
    "nodeId" -> id,
    "nodeType" -> "Work",
    "properties" -> ujson.Obj("title" -> title, "year" -> year.toString),
    "runId" -> RunId,
    "provenance" -> prov(Vector(id), "spark.canonical-graph", "canonical-graph-v1")
  )

  final case class Edge(a: String, b: String, works: Vector[(String, Int)], ws: Int, we: Int) {
    val (ra, rb) = if (IdOrdering.compare(a, b) < 0) (a, b) else (b, a)
    val edgeId: String = CoauthorEdgeId.of(ra, rb, ws, we, Policy)
      .fold(e => throw new IllegalStateException(e), identity)
  }

  def coauthorRow(e: Edge): ujson.Obj = {
    val years = e.works.map(_._2)
    ujson.Obj(
      "schemaVersion" -> "coauthor-edge-v1",
      "edgeId" -> e.edgeId,
      "researcherA" -> e.ra,
      "researcherB" -> e.rb,
      "windowStartYear" -> e.ws,
      "windowEndYear" -> e.we,
      "policyVersion" -> Policy,
      "jointPublicationCount" -> e.works.size,
      "firstCollaborationYear" -> years.min,
      "lastCollaborationYear" -> years.max,
      "representativeWorkIds" ->
        ujson.Arr.from(IdOrdering.canonicalSet(e.works.map(_._1)).map(ujson.Str(_))),
      "supportingWorkIdsRef" -> "supporting-work-ids/part-00000.jsonl",
      "runId" -> RunId,
      "provenance" -> prov(Vector(e.ra, e.rb), "spark.canonical-graph", "canonical-graph-v1")
    )
  }

  /** Supporting-work rows; `as` overrides the researcher pair written into the rows. */
  def supportRows(e: Edge, as: Option[(String, String)] = None): Vector[ujson.Obj] = {
    val (a, b) = as.getOrElse((e.ra, e.rb))
    e.works.map { case (w, y) =>
      ujson.Obj(
        "schemaVersion" -> "supporting-work-v1",
        "edgeId" -> e.edgeId,
        "researcherA" -> a,
        "researcherB" -> b,
        "workId" -> w,
        "year" -> y,
        "runId" -> RunId,
        "provenance" -> prov(Vector(w), "spark.canonical-graph", "canonical-graph-v1"),
        "windowStartYear" -> e.ws,
        "windowEndYear" -> e.we
      )
    }
  }

  /**
   * A graph of researchers (`labels`) and undirected edges (pairs of labels), one work per edge in
   * window 2015-2026; every node and work row is emitted.
   */
  final case class Spec(labels: Vector[String], edges: Vector[(String, String)]) {
    val ids: Map[String, String] = labels.map(l => l -> rid(l)).toMap
    val built: Vector[Edge] = edges.zipWithIndex.map { case ((x, y), i) =>
      Edge(ids(x), ids(y), Vector(wid(s"W$i") -> (2016 + (i % 10))), 2015, 2026)
    }
    def nodes: Vector[ujson.Value] =
      labels.map(l => researcherNode(ids(l), s"Researcher $l")) ++
        built.flatMap(_.works).distinct.map { case (w, y) => workNode(w, s"Work $w", y) }
    def coauthors: Vector[ujson.Value] = built.map(coauthorRow)
    def supporting: Vector[ujson.Value] = built.flatMap(e => supportRows(e))
  }

  def plan(
      nodes: Vector[ujson.Value],
      coauthors: Vector[ujson.Value],
      supporting: Vector[ujson.Value],
      maxRecords: Int = 100000
  ): Either[String, NeptuneLoadPlan] =
    NeptuneLoadPlanner.plan(
      NeptunePlanInput(
        RunId,
        RunDir,
        RowSource.fromValues("graph-nodes", nodes),
        RowSource.fromValues("graph-edges", Vector.empty),
        RowSource.fromValues("coauthor-edges", coauthors),
        RowSource.fromValues("supporting-work-ids", supporting),
        CoauthorSource.CoauthorEdges,
        maxRecords,
        1000
      )
    )

  def planOf(s: Spec): NeptuneLoadPlan =
    plan(s.nodes, s.coauthors, s.supporting).fold(e => throw new IllegalStateException(e), identity)

  def bounds(maxLimit: Int = 1000, maxDepth: Int = 6): GraphQueryBounds =
    GraphQueryBounds.of(maxLimit, maxDepth, 5000).fold(
      e => throw new IllegalStateException(e),
      identity
    )

  def reader(p: NeptuneLoadPlan, maxExpansions: Int = 100000): GraphReader =
    new GraphReader(InMemoryGraph.fromPlan(p, maxExpansions), bounds())

  /** An executor that answers every request with a fixed error (Neptune timeouts, throttling). */
  final class Failing(error: StorageError) extends CypherExecutor {
    @volatile var calls = 0
    def run(request: CypherRequest): Either[StorageError, Vector[ujson.Obj]] = {
      calls += 1
      Left(error)
    }
  }

  /** An executor that blocks for `ms` before delegating (a Neptune query that hangs). */
  final class Slow(inner: CypherExecutor, ms: Long) extends CypherExecutor {
    def run(request: CypherRequest): Either[StorageError, Vector[ujson.Obj]] = {
      Thread.sleep(ms)
      inner.run(request)
    }
  }

  /** An executor that throws (an SDK bug or a parse failure inside the adapter). */
  final class Throwing(message: String) extends CypherExecutor {
    def run(request: CypherRequest): Either[StorageError, Vector[ujson.Obj]] =
      throw new IllegalStateException(message)
  }
}

package scholarchain.services

import scholarchain.storage.StorageFixtures
import scholarchain.storage.neptune.{
  CoauthorSource, InMemoryGraph, NeptuneLoadPlan, NeptuneLoadPlanner, NeptunePlanInput
}

/**
 * The loaded graph of the graph tests: storage's graph fixtures run through the real bulk-load
 * planner, executed by storage's `InMemoryGraph` from the loader's own CSV files. Researchers
 * r(0)..r(5), works, one author mention; r(1) has coauthors r(0) (in two windows) and r(2); mention
 * m(1,1) AUTHORED w(1) and RESOLVES_TO r(0).
 */
object GraphFixture {
  import StorageFixtures.*

  val e01w2 = coauthor(r(0), r(1), Window2, Vector(w(1)), (2021, 2021))

  lazy val plan: NeptuneLoadPlan = NeptuneLoadPlanner
    .plan(
      NeptunePlanInput(
        GraphRun,
        sparkRunDir,
        source("graph-nodes", allNodes.map(nodeRow)),
        source("graph-edges", Vector(authored, resolves).map(edgeRow)),
        source("coauthor-edges", (coauthorEdges :+ e01w2).map(coauthorRow)),
        source("supporting-work-ids", supportingRows :+ supportingRow(e01w2, w(1), 2021)),
        CoauthorSource.CoauthorEdges,
        1000,
        1000
      )
    )
    .fold(e => throw new IllegalStateException(e), identity)

  def graph(): InMemoryGraph = InMemoryGraph.fromPlan(plan, 10000)
}

package scholarchain.spark.graph

import org.apache.spark.Partitioner
import org.apache.spark.rdd.RDD
import scholarchain.core.model.GraphEdge
import scholarchain.spark.runtime.Bounded

/**
 * Whole-dataset invariants of the exported graph, checked distributed before export.
 *
 * Graph-edge IDs are unique across the whole `graph-edges` dataset. An edge ID is the stable key
 * every loader upserts on, so two rows under one ID are either a duplicate the stage failed to
 * aggregate or two different edges whose ID formula did not separate them (which is what the
 * window-free COAUTHORED_WITH ID did before the window-scoped coauthor edge ID became part of its
 * source evidence). Either way the published contract would be broken, so the run fails with
 * `GRAPH_EDGE_ID_COLLISION`, the number of colliding IDs, and the first colliding IDs.
 */
object GraphInvariants {
  val MaxReportedCollisions = 10

  /** `(edgeId, rows)` for every edge ID held by more than one row. */
  def edgeIdCollisions(edges: RDD[GraphEdge], partitioner: Partitioner): RDD[(String, Long)] =
    edges
      .map(e => (e.edgeId, 1L))
      .reduceByKey(partitioner, _ + _)
      .filter(_._2 > 1L)

  /** Throws [[RunInvariantFailure]] unless every edge ID is held by exactly one row. */
  def requireUniqueEdgeIds(edges: RDD[GraphEdge], partitioner: Partitioner): Unit = {
    val collisions = edgeIdCollisions(edges, partitioner)
    val collisionCount = Bounded.count(collisions)
    if (collisionCount > 0L) {
      val shown = Bounded.topK(
        collisions,
        math.min(collisionCount, MaxReportedCollisions.toLong).toInt,
        MaxReportedCollisions,
        "colliding graph-edge IDs"
      )
      throw new RunInvariantFailure(
        IntegrityCode.GraphEdgeIdCollision,
        s"$collisionCount graph-edge ID(s) are held by more than one graph-edges row; first " +
          s"${shown.size}: ${shown.map { case (id, n) => s"$id x$n" }.mkString(", ")}"
      )
    }
  }
}

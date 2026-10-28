package scholarchain.spark.algorithms

import org.apache.spark.rdd.RDD

/**
 * Collaboration communities by weighted, deterministic label propagation (LPA).
 *
 * Method: every researcher starts in their own community and, in each synchronous round, adopts the
 * community label with the largest total edge weight among their neighbours. The run stops when no
 * vertex changes or after `maxIterations` rounds.
 *
 * Tie-break, chosen by `graph.community.parameters.tieBreak`:
 *   - `smallest-label`: the smallest label among those with the maximum weight. Simple, but a
 *     vertex abandons a label it already agrees on, which makes synchronous rounds oscillate on
 *     bipartite-like structures.
 *   - `current-then-smallest-label`: keep the vertex's current label when it is among the
 *     maximum-weight labels, otherwise take the smallest. This is the usual stabilization of
 *     synchronous label propagation: it removes the oscillation whenever the vertex already holds a
 *     winning label, so far more graphs converge inside the round bound, and it stays a
 *     deterministic function of the graph (no randomness, no update order). A two-vertex graph,
 *     where no vertex ever holds a neighbour's label, still oscillates under either rule.
 * Both rules are deterministic; the chosen rule is recorded with every community row.
 *
 * Why LPA here: it needs only the primitives `spark-sql` provides (join and reduceByKey), it is
 * near-linear in the number of edges per round, and it never materializes the graph on the driver.
 * Modularity-optimizing alternatives (Louvain, Leiden) have no implementation in the approved
 * dependency set and would require a new dependency.
 *
 * Stated limitations (reported with every community output):
 *   - LPA optimizes no global objective, so community count and membership are not a modularity
 *     optimum and must not be presented as one;
 *   - synchronous LPA can oscillate (classically on bipartite-like structures), which is why the
 *     round count is bounded and recorded; a run that stops at the bound is reported as not
 *     converged;
 *   - the result depends on the label tie-break rule, which is configuration
 *     (`graph.community.parameters.tieBreak`, one of the two deterministic rules above) and is
 *     recorded with every community row, so the same graph, the same iteration bound and the same
 *     rule always give the same communities, while two runs with different rules may differ;
 *   - community labels are run-local vertex indices made stable by mapping them back to the
 *     smallest researcher ID in the community.
 */
object LabelPropagation {
  val Algorithm = "label-propagation-v1"

  /** `graph.community.parameters.tieBreak` values this implementation supports. */
  val SmallestLabel = "smallest-label"
  val CurrentThenSmallestLabel = "current-then-smallest-label"

  final case class Result(labels: RDD[(Long, Long)], convergence: Convergence)

  def compute(
      graph: GraphIndex,
      maxIterations: Int,
      checkpointInterval: Int,
      preferCurrentLabel: Boolean
  ): Result = {
    val part = graph.partitioner
    val sc = graph.vertices.sparkContext
    var labels: RDD[(Long, Long)] =
      graph.vertices.map { case (vid, _) => (vid, vid) }.partitionBy(part)
    labels = Iterate.step(labels, 0, checkpointInterval)
    Iterate.force(labels)
    var iteration = 0
    var changed = true
    var lastChanged = 0L
    while (changed && iteration < maxIterations) {
      iteration += 1
      val changes = sc.longAccumulator(s"lpa-changes-$iteration")
      // Weight of every (neighbour, label) pair, then the best label per vertex.
      val weighted = graph.adjacency
        .join(labels, part)
        .map { case (_, ((to, weight), label)) => ((to, label), weight) }
        .reduceByKey(_ + _)
      val best = weighted
        .map { case ((to, label), weight) => (to, (weight, label)) }
        .reduceByKey(
          part,
          (a, b) =>
            if (a._1 != b._1) { if (a._1 > b._1) a else b }
            else if (a._2 <= b._2) a
            else b
        )
      // The weight the vertex's own current label already carries, so the tie-break can keep it.
      val currentWeight: RDD[(Long, Long)] =
        if (!preferCurrentLabel) sc.emptyRDD[(Long, Long)]
        else
          labels
            .map { case (vid, label) => ((vid, label), ()) }
            .join(weighted)
            .map { case ((vid, _), (_, weight)) => (vid, weight) }
      val updated = labels
        .leftOuterJoin(best, part)
        .leftOuterJoin(currentWeight, part)
        .map { case (vid, ((current, candidate), currentLabelWeight)) =>
          val next = candidate match {
            case None => current
            case Some((bestWeight, bestLabel)) =>
              if (preferCurrentLabel && currentLabelWeight.exists(_ >= bestWeight)) current
              else bestLabel
          }
          if (next != current) changes.add(1L)
          (vid, next)
        }
      val next = Iterate.step(updated, iteration, checkpointInterval)
      Iterate.force(next)
      Iterate.release(labels)
      labels = next
      lastChanged = changes.value
      changed = lastChanged > 0L
    }
    Result(labels, Convergence(Algorithm, iteration, !changed, lastChanged))
  }
}

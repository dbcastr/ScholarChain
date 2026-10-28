package scholarchain.spark.algorithms

import org.apache.spark.rdd.RDD

/**
 * Connected components of the undirected researcher graph by distributed min-label propagation.
 *
 * Each vertex starts as its own component and repeatedly adopts the smallest label among itself and
 * its neighbours. After `d` iterations every vertex knows the smallest label within distance `d`,
 * so the algorithm converges in at most the component's diameter many iterations and the fixed
 * point is exact: the component ID of a vertex is the smallest vertex index in its component. An
 * isolated researcher converges immediately to a singleton component of size 1.
 *
 * Cost: one shuffle per iteration (the message `reduceByKey`). The adjacency list is already
 * partitioned by the same partitioner, so it is never reshuffled.
 */
object ConnectedComponents {
  val Algorithm = "min-label-propagation-v1"

  final case class Result(
      labels: RDD[(Long, Long)],
      convergence: Convergence
  )

  def compute(graph: GraphIndex, maxIterations: Int, checkpointInterval: Int): Result = {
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
      val changes = sc.longAccumulator(s"cc-changes-$iteration")
      val messages = graph.adjacency
        .join(labels, part)
        .map { case (_, ((to, _), label)) => (to, label) }
        .reduceByKey(part, (a, b) => math.min(a, b))
      val updated = labels
        .leftOuterJoin(messages, part)
        .map { case (vid, (current, message)) =>
          val next = message.map(m => math.min(current, m)).getOrElse(current)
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

  /** Component sizes, keyed by component ID. One shuffle. */
  def sizes(labels: RDD[(Long, Long)], partitions: Int): RDD[(Long, Long)] =
    labels
      .map { case (_, component) => (component, 1L) }
      .reduceByKey(new org.apache.spark.HashPartitioner(partitions), _ + _)
}

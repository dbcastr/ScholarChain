package scholarchain.spark.algorithms

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel

/**
 * Coreness (the k-core number) of every researcher, by distributed h-index iteration.
 *
 * Method (Montresor, De Pellegrini, Miorandi, "Distributed k-core decomposition"): every vertex
 * starts with an estimate equal to its distinct degree and repeatedly replaces it with the h-index
 * of its neighbours' estimates, capped by its own previous estimate. The estimates decrease
 * monotonically and the fixed point is the exact coreness, so the result is not an approximation: a
 * vertex with coreness k belongs to the k-core and to no (k+1)-core.
 *
 * Why not peeling: iterative peeling of all vertices with degree < k answers one k at a time and
 * needs a pass per k; the h-index iteration computes the whole decomposition and uses only
 * `reduceByKey`-shaped shuffles.
 *
 * Cost: one shuffle per iteration. Memory per key is bounded by the vertex's degree, because
 * neighbour estimates are folded into a histogram (`combineByKey`) instead of a collected list.
 */
object KCore {
  val Algorithm = "h-index-coreness-v1"

  final case class Result(coreness: RDD[(Long, Int)], convergence: Convergence)

  /**
   * The h-index of a multiset of neighbour estimates given as value -> count: the largest `h` such
   * that at least `h` neighbours have an estimate of at least `h`.
   */
  def hIndex(histogram: Map[Int, Int]): Int =
    if (histogram.isEmpty) 0
    else {
      val values = histogram.keys.toVector.sorted.reverse
      var seen = 0
      var h = 0
      values.foreach { v =>
        seen += histogram(v)
        val candidate = math.min(v, seen)
        if (candidate > h) h = candidate
      }
      h
    }

  def compute(graph: GraphIndex, maxIterations: Int, checkpointInterval: Int): Result = {
    val part = graph.partitioner
    val sc = graph.vertices.sparkContext
    // Deduplicated neighbour list. Coreness is defined on the simple graph, so a duplicated
    // undirected pair must not raise a degree or an h-index, and this is the single list both the
    // initial degree and every per-iteration histogram are built from, so the two agree by
    // construction instead of by assumption.
    //
    // Duplicates would really change the answer: capping the h-index by the previous estimate
    // does not pull the fixed point down to simple-graph coreness, because the cap only starts at
    // the distinct degree and a vertex whose duplicated neighbours report unequal estimates can
    // hold a value above its coreness forever. On a triangle `c1,c2,c3` plus `c1-v` and `v-w`
    // fed twice, a duplicate-counting histogram converges to `v = 2` where the coreness is 1
    // (`AlgorithmSuite`, "a duplicated undirected pair cannot change coreness").
    //
    // It is still defence rather than a repair of a live defect: `CoauthorGraph` aggregates by
    // `(windowStartYear, windowEndYear, researcherA, researcherB)` and `GraphIndex.build` emits
    // each direction of each aggregated edge once, so no duplicate adjacency row can reach here
    // today. The dedup is what keeps that an input property rather than a load-bearing assumption.
    val neighbours: RDD[(Long, Long)] = graph.adjacency
      .map { case (from, (to, _)) => ((from, to), ()) }
      .reduceByKey((_, _) => ())
      .map { case ((from, to), _) => (from, to) }
      .partitionBy(part)
      .persist(StorageLevel.MEMORY_AND_DISK)
    val distinctDegree: RDD[(Long, Int)] = neighbours
      .map { case (from, _) => (from, 1) }
      .reduceByKey(part, _ + _)
    var estimates: RDD[(Long, Int)] = graph.vertices
      .leftOuterJoin(distinctDegree, part)
      .map { case (vid, (_, degree)) => (vid, degree.getOrElse(0)) }
    estimates = Iterate.step(estimates, 0, checkpointInterval)
    Iterate.force(estimates)
    var iteration = 0
    var changed = true
    var lastChanged = 0L
    while (changed && iteration < maxIterations) {
      iteration += 1
      val changes = sc.longAccumulator(s"kcore-changes-$iteration")
      val histograms: RDD[(Long, Map[Int, Int])] = neighbours
        .join(estimates, part)
        .map { case (_, (to, estimate)) => (to, estimate) }
        .combineByKey[Map[Int, Int]](
          (v: Int) => Map(v -> 1),
          (acc: Map[Int, Int], v: Int) => acc.updated(v, acc.getOrElse(v, 0) + 1),
          (a: Map[Int, Int], b: Map[Int, Int]) =>
            b.foldLeft(a) { case (m, (k, c)) => m.updated(k, m.getOrElse(k, 0) + c) },
          part
        )
      val updated = estimates
        .leftOuterJoin(histograms, part)
        .map { case (vid, (current, histogram)) =>
          val next = histogram.map(h => math.min(current, hIndex(h))).getOrElse(0)
          if (next != current) changes.add(1L)
          (vid, next)
        }
      val next = Iterate.step(updated, iteration, checkpointInterval)
      Iterate.force(next)
      Iterate.release(estimates)
      estimates = next
      lastChanged = changes.value
      changed = lastChanged > 0L
    }
    Result(estimates, Convergence(Algorithm, iteration, !changed, lastChanged))
  }
}

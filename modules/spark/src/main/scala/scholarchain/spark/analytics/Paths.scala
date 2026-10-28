package scholarchain.spark.analytics

import org.apache.spark.rdd.RDD
import org.apache.spark.HashPartitioner
import scholarchain.spark.algorithms.{BfsState, VertexPath}

/** A named shortest path: researcher IDs in order from source to target. */
final case class NamedPath(
    sourceResearcherId: String,
    targetResearcherId: String,
    hops: Int,
    researcherPath: Vector[String]
)

/**
 * The sampled distance statistics of one component. `sampledRoots` is the number of roots the
 * sample actually drew in this component, which is at most the configured roots per component and
 * is smaller whenever the component is smaller than that bound.
 */
final case class DistanceStats(
    componentLabel: Long,
    sampledRoots: Int,
    reachedPairs: Long,
    meanDistance: Double,
    effectiveDiameter: Int,
    maxObservedDistance: Int
)

/** Translation of vertex-index results into researcher-ID results, and the distance estimate. */
object Paths {

  /**
   * Maps each materialized path's vertex indices back to researcher IDs. The number of paths is
   * bounded by configuration, so this joins a small RDD against the vertex dictionary; the
   * dictionary itself is never collected.
   */
  def namePaths(
      paths: RDD[VertexPath],
      vertexById: RDD[(Long, String)],
      partitions: Int
  ): RDD[NamedPath] = {
    val part = new HashPartitioner(partitions)
    val elements = paths.flatMap { p =>
      p.vertices.zipWithIndex.map { case (vid, i) => (vid, ((p.source, p.target), i)) }
    }
    val ordered = elements
      .join(vertexById, part)
      .map { case (_, ((key, i), researcherId)) => (key, (i, researcherId)) }
      .aggregateByKey(Vector.empty[(Int, String)], part)(
        (acc, v) => acc :+ v,
        (a, b) => a ++ b
      )
      .mapValues(items => items.sortBy(_._1).map(_._2))
    paths
      .map(p => ((p.source, p.target), p.distance))
      .join(ordered, part)
      .flatMap { case (_, (distance, researcherPath)) =>
        if (researcherPath.isEmpty) None
        else Some(NamedPath(researcherPath.head, researcherPath.last, distance, researcherPath))
      }
  }

  /**
   * Per-component distance statistics from the sampled BFS states.
   *
   * The histogram per component is bounded by the BFS depth bound, so this aggregation cannot grow
   * with the component size. `meanDistance` is the mean over reached (root, researcher) pairs with
   * a positive distance and `effectiveDiameter` the smallest distance at which the cumulative share
   * of those pairs reaches `quantile`. Both are sample estimates, truncated at the depth bound.
   *
   * The result is driven by `rootCounts` (component -> roots actually sampled there, from
   * `BoundedPaths.rootCounts`), not by the reached distances: every component that was sampled gets
   * exactly one row carrying its true sample size, including a component whose roots reached
   * nothing, which is reported as zero reached pairs rather than silently omitted.
   */
  def distanceStats(
      states: RDD[BfsState],
      componentLabels: RDD[(Long, Long)],
      rootCounts: RDD[(Long, Int)],
      quantile: Double,
      partitions: Int
  ): RDD[DistanceStats] = {
    val part = new HashPartitioner(partitions)
    val histograms: RDD[(Long, Map[Int, Long])] = states
      .filter(_.distance > 0)
      .map(s => (s.vertex, s.distance))
      .join(componentLabels, part)
      .map { case (_, (distance, component)) => ((component, distance), 1L) }
      .reduceByKey(_ + _)
      .map { case ((component, distance), count) => (component, Map(distance -> count)) }
      .reduceByKey(
        part,
        (a, b) => b.foldLeft(a) { case (m, (k, v)) => m.updated(k, m.getOrElse(k, 0L) + v) }
      )
    rootCounts
      .leftOuterJoin(histograms, part)
      .map { case (component, (roots, maybeHistogram)) =>
        val histogram = maybeHistogram.getOrElse(Map.empty[Int, Long])
        val total = histogram.values.sum
        val weighted = histogram.map { case (d, n) => d.toLong * n }.sum
        val sorted = histogram.toVector.sortBy(_._1)
        val threshold = quantile * total.toDouble
        var cumulative = 0L
        var effective = sorted.lastOption.map(_._1).getOrElse(0)
        var found = false
        sorted.foreach { case (d, n) =>
          cumulative += n
          if (!found && cumulative.toDouble >= threshold) {
            effective = d
            found = true
          }
        }
        DistanceStats(
          component,
          roots,
          total,
          if (total == 0L) 0.0 else weighted.toDouble / total.toDouble,
          effective,
          sorted.lastOption.map(_._1).getOrElse(0)
        )
      }
  }
}

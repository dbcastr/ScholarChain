package scholarchain.spark.report

import org.apache.spark.rdd.RDD
import org.apache.spark.HashPartitioner
import scholarchain.spark.algorithms.Convergence
import scholarchain.spark.runtime.Bounded

/**
 * A bounded distribution summary of one metric: exact count, minimum, maximum and mean, plus a
 * power-of-two bucket histogram.
 *
 * The histogram is bucketed rather than exact because an exact value histogram is unbounded in the
 * number of distinct values, and this summary is read on the driver. Buckets are `0`, `1`, `2-3`,
 * `4-7`, ... so there are at most 64 of them for any Long and the bound holds for any graph.
 */
final case class DistributionSummary(
    name: String,
    count: Long,
    min: Double,
    max: Double,
    mean: Double,
    buckets: Vector[(String, Long)]
)

object DistributionSummary {

  def bucketOf(value: Double): String =
    if (value <= 0.0) "0"
    else {
      val v = math.floor(value).toLong
      if (v <= 0L) "0"
      else {
        val exponent = 63 - java.lang.Long.numberOfLeadingZeros(v)
        val low = 1L << exponent
        val high = (low << 1) - 1L
        if (low == high) low.toString else s"$low-$high"
      }
    }

  /**
   * Summarizes a metric. Two scalar aggregates (through `Bounded.foldScalar`, whose result type is
   * constrained to fixed-width values) and one bounded histogram reach the driver.
   */
  def of(name: String, values: RDD[Double], partitions: Int): DistributionSummary = {
    val part = new HashPartitioner(partitions)
    val stats = Bounded.foldScalar(
      values.map(v => (1L, v, v, v)),
      (0L, Double.MaxValue, Double.MinValue, 0.0)
    ) { (a, b) =>
      (a._1 + b._1, math.min(a._2, b._2), math.max(a._3, b._3), a._4 + b._4)
    }
    val buckets = values
      .map(v => (bucketOf(v), 1L))
      .reduceByKey(part, _ + _)
    val collected =
      Bounded.take(buckets, 128, s"distribution buckets of $name").sortBy(b => (b._1.length, b._1))
    if (stats._1 == 0L) DistributionSummary(name, 0L, 0.0, 0.0, 0.0, Vector.empty)
    else
      DistributionSummary(
        name,
        stats._1,
        stats._2,
        stats._3,
        stats._4 / stats._1.toDouble,
        collected
      )
  }
}

/**
 * Everything the run report says about one graph window.
 *
 * The closure counters are part of the evidence, not decoration: `researchers` is the vertex set of
 * the window graph, `metricsRows` the rows `researcher-metrics` holds for it, and
 * `researchersWithoutMetricRow` their difference, which must be zero unless a row failed its own
 * contract (in which case a violation names it). `coauthorEdgesExcluded` and
 * `researchersWithEdgesButNoPublication` count the edges and endpoints this window deliberately
 * left out of the graph because they have no resolved in-window publication.
 */
final case class WindowReport(
    windowStartYear: Int,
    windowEndYear: Int,
    researchers: Long,
    coauthorEdges: Long,
    coauthorEdgesExcluded: Long,
    researchersWithEdgesButNoPublication: Long,
    researchersWithoutMetricRow: Long,
    publicationsInWindow: Long,
    components: Long,
    largestComponentSize: Long,
    largestComponentFraction: Double,
    singletonResearchers: Long,
    communities: Long,
    largestCommunitySize: Long,
    crossCommunityEdges: Long,
    maxCoreness: Int,
    convergence: Vector[Convergence],
    pathQueries: Long,
    pathsFound: Long,
    pathsBeyondDepthBound: Long,
    pathsInDifferentComponents: Long,
    meanPathHops: Double,
    bfsRounds: Int,
    bfsTruncated: Boolean,
    selectedBridgeMeasure: String,
    betweennessSources: Int,
    distanceEstimatedComponents: Long,
    metricsRows: Long,
    violations: Long,
    distributions: Vector[DistributionSummary],
    partitionCounts: Map[String, Int],
    unexpandedTeams: UnexpandedTeamReport
)

/**
 * What one window's coauthor graph leaves out because the Hadoop stage did not expand the pairs of
 * teams larger than `hadoop.teams.maxPairExpansionTeamSize` (the `oversize-teams` dataset), and
 * which researchers' measures are therefore incomplete (the `edge-measure-exclusions` dataset).
 *
 *   - `works`: oversize-team works whose year lies in the window;
 *   - `worksWithResolvedCoauthors`: those with at least two distinct resolved researchers, i.e. the
 *     works that actually remove an edge contribution from the graph;
 *   - `resolvedPairsNotInGraph`: the sum of n * (n - 1) / 2 over resolved team sizes n, the (pair,
 *     work) rows the graph would otherwise hold (an upper bound on the missing edges, because some
 *     of those pairs may also be edges through another work);
 *   - `coauthorOccurrencesNotInGraph`: the sum over researchers of their omitted occurrences (twice
 *     `resolvedPairsNotInGraph`), the total weighted degree the graph does not hold;
 *   - `researchersWithIncompleteDegreeMeasures`: MEMBER rows;
 *   - `researchersWithIncompleteStructuralMeasures`: every row (MEMBER and COMPONENT);
 *   - `componentsWithIncompleteMeasures`: components holding at least one MEMBER;
 *   - `pairExpansionLimits`: the distinct limits recorded on the window's oversize-team records.
 */
final case class UnexpandedTeamReport(
    works: Long,
    worksWithResolvedCoauthors: Long,
    resolvedPairsNotInGraph: Long,
    coauthorOccurrencesNotInGraph: Long,
    researchersWithIncompleteDegreeMeasures: Long,
    researchersWithIncompleteStructuralMeasures: Long,
    componentsWithIncompleteMeasures: Long,
    pairExpansionLimits: Vector[Int]
)

object UnexpandedTeamReport {
  val empty: UnexpandedTeamReport = UnexpandedTeamReport(0L, 0L, 0L, 0L, 0L, 0L, 0L, Vector.empty)
}

package scholarchain.spark.analytics

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.HashPartitioner
import scholarchain.core.model.TimeWindow
import scholarchain.spark.config.GraphAnalyticsConfig
import scholarchain.spark.exports.{
  ProvRow,
  ResearcherMetricsRow,
  RowContracts,
  RowSchemas,
  TemporalChangeRow
}
import scholarchain.spark.graph.{IntegrityViolation, Producer, ProvenanceContext}

/**
 * Job 9: temporal collaboration analysis across the configured windows.
 *
 * Every consecutive pair of configured windows (ordered by start year, then end year) is compared
 * researcher by researcher: the deltas of the publication count, the distinct coauthor count, the
 * average and maximum team size, the weighted degree, the coreness and the bridge score, plus
 * whether the researcher's component or community changed and whether they were present at all.
 *
 * Comparability (the stated limitation, carried in every row):
 *   - `windowLengthsEqual` is false when the two windows span a different number of years. A count
 *     measured over 12 years is not comparable with the same count over 6 years, so the row is
 *     marked `comparable = false` and `inclusionNote` says why.
 *   - `windowsOverlap` is true when the windows share a year, in which case the delta is not a
 *     change over disjoint time but a change of aggregation range, which `inclusionNote` states.
 *   - a researcher absent from one window has no measure there; the row records presence on both
 *     sides and the deltas treat the absent side as zero, which `inclusionNote` also states.
 * Nothing here compares two windows silently: a consumer that ignores `comparable` is ignoring an
 * explicit field.
 */
object Temporal {
  val Stage = "temporal-analysis"

  /** The change rows and the rows that failed their own contract instead of being exported. */
  final case class Result(
      rows: RDD[TemporalChangeRow],
      violations: RDD[IntegrityViolation]
  )

  def compare(
      spark: SparkSession,
      metricsByWindow: Vector[(TimeWindow, RDD[ResearcherMetricsRow])],
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Result = {
    val part = new HashPartitioner(cfg.spark.graphPartitions)
    val ordered = metricsByWindow.sortBy { case (w, _) => (w.startYear, w.endYear) }
    if (ordered.size < 2)
      Result(
        spark.sparkContext.emptyRDD[TemporalChangeRow],
        spark.sparkContext.emptyRDD[IntegrityViolation]
      )
    else {
      val comparisons = ordered.sliding(2).toVector.collect {
        case Vector((fromWindow, fromRows), (toWindow, toRows)) =>
          val overlap = fromWindow.endYear >= toWindow.startYear
          val lengthsEqual = (fromWindow.endYear - fromWindow.startYear) ==
            (toWindow.endYear - toWindow.startYear)
          val note = inclusionNote(fromWindow, toWindow, overlap, lengthsEqual)
          fromRows
            .map(r => (r.researcherId, r))
            .fullOuterJoin(toRows.map(r => (r.researcherId, r)), part)
            .map { case (researcherId, (before, after)) =>
              row(
                researcherId,
                before,
                after,
                fromWindow,
                toWindow,
                overlap,
                lengthsEqual,
                note,
                cfg,
                prov
              )
            }
      }
      val attempts = spark.sparkContext
        .union(comparisons)
        .persist(org.apache.spark.storage.StorageLevel.MEMORY_AND_DISK)
      Result(attempts.flatMap(_.toOption), attempts.flatMap(_.left.toOption))
    }
  }

  def inclusionNote(
      from: TimeWindow,
      to: TimeWindow,
      overlap: Boolean,
      lengthsEqual: Boolean
  ): String = {
    val parts = Vector(
      if (!lengthsEqual)
        Some(
          s"windows span different numbers of years (${from.endYear - from.startYear + 1} vs " +
            s"${to.endYear - to.startYear + 1}): count deltas are not comparable as rates"
        )
      else None,
      if (overlap)
        Some("windows overlap: the delta is a change of aggregation range, not of disjoint time")
      else None,
      Some("a researcher absent from a window contributes zero to that side of every delta")
    ).flatten
    parts.mkString("; ")
  }

  private def row(
      researcherId: String,
      before: Option[ResearcherMetricsRow],
      after: Option[ResearcherMetricsRow],
      from: TimeWindow,
      to: TimeWindow,
      overlap: Boolean,
      lengthsEqual: Boolean,
      note: String,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, TemporalChangeRow] = {
    def longDelta(f: ResearcherMetricsRow => Long): Long =
      after.map(f).getOrElse(0L) - before.map(f).getOrElse(0L)
    def doubleDelta(f: ResearcherMetricsRow => Double): Double =
      after.map(f).getOrElse(0.0) - before.map(f).getOrElse(0.0)
    val changeRow = TemporalChangeRow(
      RowSchemas.TemporalChange,
      researcherId,
      from.startYear,
      from.endYear,
      to.startYear,
      to.endYear,
      overlap,
      lengthsEqual,
      lengthsEqual && !overlap && before.isDefined && after.isDefined,
      note,
      longDelta(_.publicationCount),
      longDelta(_.distinctCoauthorCount),
      doubleDelta(_.averageCoauthorsPerPaper),
      longDelta(_.maximumCoauthorsOnOnePaper),
      doubleDelta(_.weightedDegree),
      for {
        b <- before.flatMap(_.coreness)
        a <- after.flatMap(_.coreness)
      } yield a - b,
      for {
        b <- before.flatMap(_.bridgeScore)
        a <- after.flatMap(_.bridgeScore)
      } yield a - b,
      before.map(_.componentId) != after.map(_.componentId),
      before.flatMap(_.communityId) != after.flatMap(_.communityId),
      before.isDefined,
      after.isDefined,
      cfg.spark.metricVersion,
      prov.runId,
      ProvRow.of(prov.metric(Producer.Temporal, Vector(researcherId)))
    )
    RowContracts.temporalChange(Stage, changeRow)
  }
}

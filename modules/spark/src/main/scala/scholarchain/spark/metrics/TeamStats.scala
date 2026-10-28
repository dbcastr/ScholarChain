package scholarchain.spark.metrics

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner
import scholarchain.core.model.TimeWindow
import scholarchain.spark.graph.Ids

/**
 * The team-size side of the collaboration measures for one researcher and one window. Every
 * component stays visible; there is no composite score.
 *
 *   - `publicationCount` (P_r): distinct works in the window with at least one resolved authorship
 *     of this researcher.
 *   - `totalCoauthorOccurrences` (T_r): sum over those works of the number of other distinct
 *     researchers on the work. A coauthor met on three papers counts three times; that is what
 *     distinguishes T_r from the distinct coauthor count C_r.
 *   - `maximumCoauthorsOnOnePaper` (M_r): the largest of those per-work values, and
 *     `maximumTeamWorkIds` the works that achieve it (bounded, canonical, so the evidence for M_r
 *     is always present and reproducible).
 *   - `averageCoauthorsPerPaper` (A_r) is derived as T_r / P_r by the metric assembler, never
 *     stored independently.
 *
 * Counting rule, stated because it bounds every comparison: a team is the set of *resolved*
 * researchers on a work. An unresolved mention is not a researcher, so it contributes to no team
 * size; it stays in the graph as an AuthorMention node and is counted in the run report.
 */
final case class TeamStats(
    publicationCount: Long,
    totalCoauthorOccurrences: Long,
    maximumCoauthorsOnOnePaper: Long,
    maximumTeamWorkIds: Vector[String]
)

object TeamStats {

  def merge(a: TeamStats, b: TeamStats, maxWorkIds: Int): TeamStats = {
    val maximum = math.max(a.maximumCoauthorsOnOnePaper, b.maximumCoauthorsOnOnePaper)
    val works =
      if (a.maximumCoauthorsOnOnePaper == b.maximumCoauthorsOnOnePaper)
        Ids.merge(a.maximumTeamWorkIds, b.maximumTeamWorkIds, maxWorkIds)
      else if (a.maximumCoauthorsOnOnePaper > b.maximumCoauthorsOnOnePaper) a.maximumTeamWorkIds
      else b.maximumTeamWorkIds
    TeamStats(
      a.publicationCount + b.publicationCount,
      a.totalCoauthorOccurrences + b.totalCoauthorOccurrences,
      maximum,
      works
    )
  }

  /**
   * Per-researcher team statistics for one window.
   *
   * Shuffles: one `reduceByKey` for the team size per work, one `join` to attach it to each (work,
   * researcher) row, and one `reduceByKey` to fold the per-researcher statistics. Nothing is
   * grouped without a bound: the only growing value is the bounded evidence list.
   */
  def compute(
      workResearchers: RDD[(String, String)],
      workYears: RDD[(String, Int)],
      window: TimeWindow,
      maxWorkIds: Int,
      partitions: Int
  ): RDD[(String, TeamStats)] = {
    val part = new HashPartitioner(partitions)
    val inWindow: RDD[(String, Unit)] = workYears
      .flatMap { case (workId, year) => if (window.contains(year)) Some((workId, ())) else None }
    val pairs: RDD[(String, String)] = workResearchers
      .join(inWindow, part)
      .map { case (workId, (researcher, _)) => (workId, researcher) }
      .persist(StorageLevel.MEMORY_AND_DISK)
    val teamSize: RDD[(String, Long)] =
      pairs.map { case (workId, _) => (workId, 1L) }.reduceByKey(part, _ + _)
    pairs
      .join(teamSize, part)
      .map { case (workId, (researcher, size)) =>
        val coauthors = size - 1L
        (researcher, TeamStats(1L, coauthors, coauthors, Vector(workId)))
      }
      .reduceByKey(part, (a, b) => merge(a, b, maxWorkIds))
  }
}

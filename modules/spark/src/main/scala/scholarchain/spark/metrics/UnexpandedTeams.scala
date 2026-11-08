package scholarchain.spark.metrics

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner
import scholarchain.core.model.TimeWindow
import scholarchain.spark.graph.Ids

/**
 * What the coauthor graph of one window leaves out for one researcher: the in-window works on which
 * the researcher is a resolved author but whose coauthor pairs the Hadoop stage did not expand,
 * because the team was larger than `hadoop.teams.maxPairExpansionTeamSize` (the Hadoop
 * `oversize-teams` dataset).
 *
 *   - `workCount`: the number of those works.
 *   - `coauthorOccurrences`: the sum over those works of (resolved researchers on the work - 1). It
 *     is exact, and it is the amount by which the weighted degree of this researcher in the graph
 *     *with* those works' cliques would exceed `weightedDegree`: in that graph each such work adds
 *     1 to the weight of each of the researcher's pairs on it, whatever the overlap with other
 *     works. The same occurrences are already part of `totalCoauthorOccurrences`, which is computed
 *     from authorships, not from edges.
 *   - `workIds`: the canonical, bounded sample of those works (the evidence).
 *   - `limit`: the smallest pair-expansion limit recorded on those works' oversize-team records.
 *
 * Why the distinct coauthor count is *not* corrected: the exact union of a researcher's edge
 * neighbours with the members of two or more large teams can only be computed by materializing
 * every (researcher, team mate) pair, which is the O(n^2) expansion the Hadoop limit exists to
 * prevent. The measure is therefore left as defined on the expanded graph and marked incomplete
 * instead of being replaced by an estimate presented as exact.
 */
final case class UnexpandedTeams(
    workCount: Long,
    coauthorOccurrences: Long,
    workIds: Vector[String],
    limit: Int
) {

  /** The degree measures (distinct coauthors, weighted degree) omit at least one coauthor. */
  def degreeIncomplete: Boolean = coauthorOccurrences > 0L
}

/** One unexpanded work of a window: its limit and the number of distinct resolved researchers. */
final case class UnexpandedWork(workId: String, limit: Int, resolvedTeamSize: Long) {

  /** Distinct resolved researcher pairs this work would have contributed: n * (n - 1) / 2. */
  def resolvedPairs: Long = resolvedTeamSize * (resolvedTeamSize - 1L) / 2L
}

object UnexpandedTeams {

  def merge(a: UnexpandedTeams, b: UnexpandedTeams, maxWorkIds: Int): UnexpandedTeams =
    UnexpandedTeams(
      a.workCount + b.workCount,
      a.coauthorOccurrences + b.coauthorOccurrences,
      Ids.merge(a.workIds, b.workIds, maxWorkIds),
      math.min(a.limit, b.limit)
    )

  final case class Result(
      inWindowWorks: RDD[(String, Int)],
      works: RDD[UnexpandedWork],
      perResearcher: RDD[(String, UnexpandedTeams)]
  )

  /**
   * The unexpanded works of one window and their per-researcher totals.
   *
   * @param unexpanded
   *   (work ID, pair-expansion limit) for every work of the Hadoop `oversize-teams` dataset; a work
   *   listed twice is counted once
   * @param workResearchers
   *   distinct (work ID, resolved researcher ID): the same input the team statistics use, so the
   *   two measures count the same team
   * @param workYears
   *   (work ID, year): the same window key the team statistics and the coauthor edges use
   *
   * Cost: linear in the authorships of the unexpanded works (each member is one row), never in
   * their pairs. Shuffles: one `reduceByKey` to deduplicate the works, one `join` with the years,
   * one `join` with the members, one `reduceByKey` for the resolved team size, one `join` to attach
   * it, and one `reduceByKey` to fold per researcher.
   */
  def compute(
      unexpanded: RDD[(String, Int)],
      workResearchers: RDD[(String, String)],
      workYears: RDD[(String, Int)],
      window: TimeWindow,
      maxWorkIds: Int,
      partitions: Int
  ): Result = {
    val part = new HashPartitioner(partitions)
    val inWindow: RDD[(String, Int)] = unexpanded
      .reduceByKey(part, (a, b) => math.min(a, b))
      .join(workYears, part)
      .flatMap { case (workId, (limit, year)) =>
        if (window.contains(year)) Some((workId, limit)) else None
      }
      .persist(StorageLevel.MEMORY_AND_DISK)
    val members: RDD[(String, (String, Int))] = workResearchers
      .join(inWindow, part)
      .persist(StorageLevel.MEMORY_AND_DISK)
    val teamSize: RDD[(String, Long)] =
      members.map { case (workId, _) => (workId, 1L) }.reduceByKey(part, _ + _)
    val works: RDD[UnexpandedWork] = inWindow
      .leftOuterJoin(teamSize, part)
      .map { case (workId, (limit, size)) => UnexpandedWork(workId, limit, size.getOrElse(0L)) }
    val perResearcher: RDD[(String, UnexpandedTeams)] = members
      .join(teamSize, part)
      .map { case (workId, ((researcher, limit), size)) =>
        (researcher, UnexpandedTeams(1L, size - 1L, Vector(workId), limit))
      }
      .reduceByKey(part, (a, b) => merge(a, b, maxWorkIds))
    Result(inWindow, works, perResearcher)
  }
}

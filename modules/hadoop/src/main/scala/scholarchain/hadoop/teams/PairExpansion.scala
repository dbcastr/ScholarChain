package scholarchain.hadoop.teams

import scholarchain.core.ids.CoauthorPair
import scholarchain.core.model.{
  AuthorshipRecord, CoauthorPairCandidate, Provenance, PublicationTeam, WorkRecord
}

/**
 * Publication-team extraction and coauthor pair expansion, policy `teams-v1`.
 *
 * For a retained work with n ordered author mentions:
 *   - one PublicationTeam with the mention IDs in position order 1..n and `teamSize = n`;
 *   - n AuthorshipRecords (unresolved: no researcher ID, no confidence);
 *   - when 2 <= n <= `maxPairExpansionTeamSize`: exactly n * (n - 1) / 2 CoauthorPairCandidates,
 *     one per unordered pair of distinct positions, with the two mention IDs in canonical order
 *     (IdOrdering) and each side's position, plus the work ID, year, team size, and provenance.
 *     Pairs are mention-level: two mentions with the same name are still two positions (duplicate
 *     resolution is entity resolution's job); a self-pair at mention level is impossible because
 *     positions are distinct.
 * All records carry provenance naming the work's source snapshot and source record, this run, and
 * producer `hadoop.teams`/`teams-v1`, with the source record content hash.
 */
object PairExpansion {
  val Producer = "hadoop.teams"
  val Version = "teams-v1"

  /** n * (n - 1) / 2 as a Long (no Int overflow for large teams). */
  def pairCount(n: Int): Long = if (n < 2) 0L else n.toLong * (n.toLong - 1L) / 2L

  def provenance(w: WorkRecord, runId: String): Provenance =
    Provenance.canonical(
      w.provenance.sources,
      Vector(w.sourceRecordId),
      runId,
      Producer,
      Version,
      w.provenance.contentHash
    )

  def team(w: WorkRecord, runId: String): PublicationTeam =
    PublicationTeam(
      PublicationTeam.SchemaVersion,
      w.workId,
      w.year,
      w.authors.sortBy(_.position).map(_.mentionId),
      w.authors.size,
      provenance(w, runId)
    )

  def authorships(w: WorkRecord, runId: String): Vector[AuthorshipRecord] = {
    val p = provenance(w, runId)
    w.authors.sortBy(_.position).map { m =>
      AuthorshipRecord(
        AuthorshipRecord.SchemaVersion,
        w.workId,
        m.mentionId,
        None,
        m.position,
        w.year,
        None,
        p
      )
    }
  }

  /** All unordered pairs, generated lazily in (i, j) position order with i < j. */
  def pairs(w: WorkRecord, runId: String): Iterator[CoauthorPairCandidate] = {
    val p = provenance(w, runId)
    val ms = w.authors.sortBy(_.position)
    val n = ms.size
    for {
      i <- (0 until n).iterator
      j <- (i + 1 until n).iterator
      (a, b) <- CoauthorPair.canonical(ms(i).mentionId, ms(j).mentionId).iterator
    } yield {
      val (pa, pb) =
        if (a == ms(i).mentionId) (ms(i).position, ms(j).position)
        else (ms(j).position, ms(i).position)
      CoauthorPairCandidate(
        CoauthorPairCandidate.SchemaVersion,
        w.workId,
        w.year,
        a,
        pa,
        b,
        pb,
        n,
        p
      )
    }
  }
}

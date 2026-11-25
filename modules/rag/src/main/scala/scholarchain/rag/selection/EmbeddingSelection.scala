package scholarchain.rag.selection

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{Hashing, IdOrdering, ResearcherId, WorkId}
import scholarchain.core.model.{GraphEdgeType, GraphNodeType}
import scholarchain.rag.render.{GraphRecords, Templates}
import scholarchain.rag.units.PreparedUnit
import scholarchain.storage.embedding.EmbeddingQueueBounds

/**
 * The settings of one selection: the policy version and the per-run target (how many distinct units
 * to choose at most). Built only through [[SelectionSettings.of]], so an unknown policy or an
 * out-of-range target never reaches the selection.
 */
final case class SelectionSettings private (policyVersion: String, target: Int)

object SelectionSettings {
  def of(policyVersion: String, target: Int): Either[String, SelectionSettings] =
    if (!EmbeddingSelection.Policies.contains(policyVersion))
      Left(
        s"selection policy '$policyVersion' is not one of " +
          EmbeddingSelection.Policies.toVector.sorted(IdOrdering).mkString(",")
      )
    else if (target < 1 || target > EmbeddingSelection.MaxTargetCap)
      Left(s"selection target must be within 1..${EmbeddingSelection.MaxTargetCap}")
    else Right(SelectionSettings(policyVersion, target))
}

/**
 * The record of one selection, as written to the rag run manifest
 * ([[SelectionOutcome.manifestParameters]]) and to the command summary
 * ([[SelectionOutcome.toJson]]).
 *
 *   - `unitsSeen`: prepared units offered to the selection (render rejects excluded; they are
 *     reported and gated by `--max-rejects` as before); `distinctChunkIds`: their distinct chunk
 *     IDs (identical copies of one unit count once).
 *   - `seenPerType`, `quotaPerType`, `selectedPerType`: distinct chunk IDs per document type, in
 *     the policy's priority order ([[EmbeddingSelection.Shares]]), zeros included.
 *   - `selectedChunkIds`: the selected chunk IDs (the vector keys) in canonical order (IdOrdering);
 *     `selectedChunkIdsSha256`: `sha256:<hex>` of those IDs joined with `\n` (UTF-8), so the
 *     selected set can be checked against the run's texts, ledger and vectors without storing the
 *     list.
 *   - `selected` (the exact count of distinct units selected) and `shortfall` (target minus
 *     selected, 0 when the target was reached).
 */
final case class SelectionOutcome(
    policyVersion: String,
    target: Int,
    unitsSeen: Int,
    distinctChunkIds: Int,
    seenPerType: Vector[(String, Int)],
    quotaPerType: Vector[(String, Int)],
    selectedPerType: Vector[(String, Int)],
    selectedChunkIds: Vector[String]
) {
  def selected: Int = selectedChunkIds.size

  /**
   * How far the selection fell short of the target (`target - selected`, never negative): the
   * target is an upper bound, and when fewer distinct units are eligible every one is selected and
   * the gap is recorded here. The selection never pads, repeats or invents units to reach it.
   */
  def shortfall: Int = math.max(0, target - selected)

  def selectedChunkIdsSha256: String = EmbeddingSelection.hashOf(selectedChunkIds)

  /**
   * The selection record as rag run manifest parameters (`embeddingSelection.*`). They feed the rag
   * run ID, so a different policy, target, input set or result is a different rag run.
   */
  def manifestParameters: Map[String, String] = {
    import EmbeddingSelection.{perType, ParameterPrefix => P}
    Map(
      s"${P}policy" -> policyVersion,
      s"${P}target" -> target.toString,
      s"${P}shares" -> perType(EmbeddingSelection.Shares),
      s"${P}unitsSeen" -> unitsSeen.toString,
      s"${P}distinctChunkIds" -> distinctChunkIds.toString,
      s"${P}seenPerType" -> perType(seenPerType),
      s"${P}quotaPerType" -> perType(quotaPerType),
      s"${P}selectedPerType" -> perType(selectedPerType),
      s"${P}selected" -> selected.toString,
      s"${P}shortfall" -> shortfall.toString,
      s"${P}selectedChunkIdsSha256" -> selectedChunkIdsSha256
    )
  }

  def toJson: ujson.Obj = {
    def counts(xs: Vector[(String, Int)]) = ujson.Obj.from(xs.map { case (t, n) =>
      t -> ujson.Num(n)
    })
    ujson.Obj(
      "policyVersion" -> policyVersion,
      "target" -> target,
      "shares" -> counts(EmbeddingSelection.Shares),
      "unitsSeen" -> unitsSeen,
      "distinctChunkIds" -> distinctChunkIds,
      "seenPerType" -> counts(seenPerType),
      "quotaPerType" -> counts(quotaPerType),
      "selectedPerType" -> counts(selectedPerType),
      "selected" -> selected,
      "shortfall" -> shortfall,
      "selectedChunkIdsSha256" -> selectedChunkIdsSha256
    )
  }
}

/** The selected units (every prepared copy of each selected chunk ID) and the selection record. */
final case class Selection(units: Vector[PreparedUnit], outcome: SelectionOutcome)

/**
 * Deterministic embedding-unit selection at embed-enqueue (policy `embedding-selection-v1`).
 *
 * Spark and rag render every unit of a graph run; at about 10,000 works that is tens of thousands
 * and at about 50,000 works hundreds of thousands, while the Titan V2 quota (60 requests per
 * minute) bounds what one run can embed. The selection chooses at most `target` distinct units. It
 * affects only which descriptive semantic context exists: exact counts, paths, components,
 * communities, bridge and k-core values still come from the graph and metric stores, and a question
 * whose subject has no embedded unit is answered from graph evidence alone (semantic context is
 * optional evidence in the query workflow). Units that are not selected are not written or
 * enqueued; the Spark load export they were rendered from stays in S3 untouched.
 *
 * Determinism: the result depends only on the set of prepared units, the graph records and the
 * settings, never on input order (every ranking is a total order ending in the chunk ID; identical
 * copies of one chunk ID collapse; the output is in canonical chunk-ID order).
 *
 * '''Quotas.''' `floor(target * share / 10000)` per document type ([[Shares]], basis points); the
 * rounding remainder goes one unit each to types in priority order. A type with fewer units than
 * its quota takes them all, and the spare slots go to the other types in priority order (the first
 * type with units left takes as many as it can, then the next). So when the run has at most
 * `target` units every unit is selected, and the selection never exceeds `target`.
 *
 * '''Rankings''' (within a type; ties always broken by entity ID, window and chunk ID under
 * IdOrdering), and the benchmark question classes each serves:
 *   - `researcher-profile` (60%): the query workflow fetches a profile only for a researcher the
 *     resolver resolved (researcher filter, exact window). Per window, researchers are ranked by
 *     distinct coauthors, then weighted degree, then publications (descending); a researcher's rank
 *     is the best rank over all windows, and all of a researcher's window profiles are taken
 *     together (by window). This favours the researchers that the ranking classes name (coauthor
 *     breadth, repeated collaboration, weighted degree, team size, bridges, coreness, publications)
 *     and that comparison, path, component and community questions are most likely to ask about,
 *     gives every window the same chance, and keeps a researcher's windows together for
 *     temporal-change questions.
 *   - `community-summary` (10%, COMMUNITY_COMPARISON and BRIDGE_RANKING): by member count in the
 *     window (metric rows of that community), descending.
 *   - `topic-summary` (8%, TOPIC_FILTER): by the number of works with the topic, descending.
 *   - `institution-summary` (5%, INSTITUTION_FILTER): by the number of affiliated researchers,
 *     descending.
 *   - `collaboration-path` (5%, SHORTEST_PATH): by path ID (Spark writes few path summaries; they
 *     are normally all selected).
 *   - `work-summary` (12%, SEMANTIC_EXPLANATION and TOPIC_FILTER, retrieved through the work-level
 *     group of `semantic-query-plan-v2`): most recent year first (unknown years last), then more
 *     authors first.
 *
 * A document type the policy has no share for refuses the selection: a new unit type needs a new
 * policy version, never a silent zero quota.
 */
object EmbeddingSelection {
  val PolicyVersion = "embedding-selection-v1"
  val Policies: Set[String] = Set(PolicyVersion)

  /** The flag value that turns selection off explicitly (today's behaviour). */
  val Disabled = "none"

  /**
   * Hard upper bound of the target, and so of the distinct units one run selects: 12,000 real
   * units. History: 10,000 under decision-08 ("up to 10k real vectors"); raised by Phase 15
   * decision-14 (at least 10,000 real vectors per run, course target 10,250 and hard bound 10,500,
   * which the human may override at plan review). Justification of 12,000:
   *   - it admits the decision-14 values with about 14% headroom above the hard bound for a plan
   *     review override, while the 10K input offers far more eligible units (78,785 at p15-10k-04);
   *   - embed-enqueue time scales about linearly with the units (720 s for 9,250 at p15-10k-04), so
   *     12,000 units take about 935 s, inside infra's 1,200 s enqueue bound;
   *   - spend stays negligible: about 3.7M estimated tokens (ceil(chars / 3), 305 per unit at
   *     p15-10k-04), about USD 0.07 at either provider's list price, and Voyage's queue time at
   *     1,000 requests per minute is minutes;
   *   - the bound is a ceiling, not a target: under bedrock (60 requests per minute) infra's guard
   *     keeps the target within the embed-work sessions' request capacity (9,900 today).
   * The selection function, shares and quotas are unchanged; only the admissible range of the
   * target grew, so every target accepted before selects exactly the same units as before, and the
   * policy version stays `embedding-selection-v1`.
   */
  val MaxTargetCap: Int = 12000
  require(MaxTargetCap <= EmbeddingQueueBounds.MaxEnqueuePerRunCap)

  /** Bound of `--max-candidate-units`, the hard cap on the units a selection may be offered. */
  val MaxCandidateUnitsCap = 1000000

  /** Prefix of the rag run manifest parameters of a selection. */
  val ParameterPrefix = "embeddingSelection."

  /**
   * Document types in priority order with their shares of the target (basis points, sum 10,000).
   */
  val Shares: Vector[(String, Int)] = Vector(
    Templates.ResearcherProfile.documentType -> 6000,
    Templates.CommunityProfile.documentType -> 1000,
    Templates.TopicSummary.documentType -> 800,
    Templates.InstitutionSummary.documentType -> 500,
    Templates.CollaborationPath.documentType -> 500,
    Templates.WorkSummary.documentType -> 1200
  )
  require(Shares.map(_._2).sum == 10000 && Shares.map(_._1).distinct.size == Shares.size)

  private val types: Vector[String] = Shares.map(_._1)

  def perType(xs: Vector[(String, Int)]): String =
    xs.map { case (t, n) => s"$t=$n" }.mkString(",")

  def hashOf(chunkIds: Vector[String]): String =
    "sha256:" + Hashing.sha256Hex(
      chunkIds.sorted(IdOrdering).mkString("\n").getBytes(StandardCharsets.UTF_8)
    )

  /**
   * Quota per type (priority order) for `target` slots and the distinct units `available` per type.
   * Never more than `available` of a type; the sum is min(target, total available).
   */
  def quotas(target: Int, available: Map[String, Int]): Vector[(String, Int)] = {
    val base = Shares.map { case (t, bp) => t -> (target.toLong * bp / 10000L).toInt }
    val remainder = target - base.map(_._2).sum // < number of types: each floor loses < 1
    val rounded = base.zipWithIndex.map { case ((t, q), i) =>
      t -> (q + (if (i < remainder) 1 else 0))
    }
    val capped = rounded.map { case (t, q) => t -> math.min(q, available.getOrElse(t, 0)) }
    var spare = target - capped.map(_._2).sum
    capped.map { case (t, q) =>
      val add = math.min(spare, available.getOrElse(t, 0) - q)
      spare -= add
      t -> (q + add)
    }
  }

  /**
   * A rank key: numeric parts first (ascending), then the entity ID, the window and the chunk ID.
   */
  private final case class Key(
      primary: Vector[Long],
      entityId: String,
      secondary: Vector[Long],
      chunkId: String
  )
  private val longs: Ordering[Vector[Long]] = new Ordering[Vector[Long]] {
    def compare(a: Vector[Long], b: Vector[Long]): Int = {
      val n = math.min(a.size, b.size)
      var i = 0
      var c = 0
      while (c == 0 && i < n) { c = java.lang.Long.compare(a(i), b(i)); i += 1 }
      if (c != 0) c else Integer.compare(a.size, b.size)
    }
  }
  private implicit val keyOrdering: Ordering[Key] = new Ordering[Key] {
    def compare(a: Key, b: Key): Int = {
      val p = longs.compare(a.primary, b.primary)
      if (p != 0) p
      else {
        val e = IdOrdering.compare(a.entityId, b.entityId)
        if (e != 0) e
        else {
          val s = longs.compare(a.secondary, b.secondary)
          if (s != 0) s else IdOrdering.compare(a.chunkId, b.chunkId)
        }
      }
    }
  }

  private val Last = Long.MaxValue

  /** The ranking signals of one graph run (all derived from graph and metric records). */
  private final class Signals(r: GraphRecords) {
    private val rows = r.metrics.map(_.metrics)

    /** Best per-window position of each researcher (0 = first in some window). */
    val researcherRank: Map[String, Long] = {
      val byWindow = rows.groupBy(m => (m.windowStartYear, m.windowEndYear))
      val order = Ordering.Tuple4(
        Ordering.Long.reverse,
        Ordering.Double.TotalOrdering.reverse,
        Ordering.Long.reverse,
        IdOrdering
      )
      byWindow.values.toVector
        .flatMap(ms =>
          ms.sortBy(m =>
            (m.distinctCoauthorCount, m.weightedDegree, m.publicationCount, m.researcherId)
          )(order).zipWithIndex.map { case (m, i) => m.researcherId -> i.toLong }
        )
        .groupBy(_._1)
        .map { case (id, ps) => id -> ps.map(_._2).min }
    }

    /** Members (metric rows) of each (window start, window end, community). */
    val communityMembers: Map[(Int, Int, String), Long] =
      rows.flatMap(m =>
        m.communityId.map(c => ((m.windowStartYear, m.windowEndYear, c), m.researcherId))
      ).groupBy(_._1).map { case (k, v) => k -> v.map(_._2).distinct.size.toLong }

    private def edges(t: GraphEdgeType) = r.edges.filter(_.edgeType == t)

    val topicWorks: Map[String, Long] =
      edges(GraphEdgeType.HasTopic).filter(e => WorkId.isValid(e.fromId))
        .groupBy(_.toId).map { case (k, v) => k -> v.map(_.fromId).distinct.size.toLong }

    val institutionMembers: Map[String, Long] =
      edges(GraphEdgeType.AffiliatedWith).filter(e => ResearcherId.isValid(e.fromId))
        .groupBy(_.toId).map { case (k, v) => k -> v.map(_.fromId).distinct.size.toLong }

    val workAuthors: Map[String, Long] =
      edges(GraphEdgeType.Authored).filter(e => ResearcherId.isValid(e.fromId))
        .groupBy(_.toId).map { case (k, v) => k -> v.map(_.fromId).distinct.size.toLong }

    val workYear: Map[String, Long] =
      r.nodes.filter(_.nodeType == GraphNodeType.Work).flatMap(n =>
        n.properties.get("year").flatMap(_.trim.toIntOption).map(y => n.nodeId -> y.toLong)
      ).toMap
  }

  private def key(s: Signals, p: PreparedUnit): Key = {
    val u = p.unit
    val e = u.entityId
    val w = u.window.toVector.flatMap(x => Vector(x.startYear.toLong, x.endYear.toLong))
    val primary: Vector[Long] = u.documentType match {
      case "researcher-profile" => Vector(s.researcherRank.getOrElse(e, Last))
      case "community-summary" =>
        val n = u.window.flatMap(x => s.communityMembers.get((x.startYear, x.endYear, e)))
        Vector(n.fold(Last)(-_))
      case "topic-summary" => Vector(s.topicWorks.get(e).fold(Last)(-_))
      case "institution-summary" => Vector(s.institutionMembers.get(e).fold(Last)(-_))
      case "work-summary" =>
        Vector(s.workYear.get(e).fold(Last)(-_), -s.workAuthors.getOrElse(e, 0L))
      case _ => Vector.empty // collaboration-path: entity ID order
    }
    Key(primary, e, w, u.chunkId)
  }

  /**
   * Selects at most `settings.target` distinct units of `units` (prepared under one rag run from
   * `records`). Left when a unit's document type has no share in the policy (nothing is selected).
   */
  def select(
      units: Vector[PreparedUnit],
      records: GraphRecords,
      settings: SelectionSettings
  ): Either[String, Selection] = {
    val unknown = units.map(_.unit.documentType).distinct.filterNot(types.contains)
      .sorted(IdOrdering)
    if (unknown.nonEmpty)
      Left(
        s"document types ${unknown.mkString(",")} have no share under ${settings.policyVersion}; " +
          "a new unit type needs a new selection policy version"
      )
    else {
      val signals = new Signals(records)
      val byChunk = units.groupBy(_.unit.chunkId)
      // One representative per chunk ID: identical copies share every rank input.
      val distinct = byChunk.values.map(_.head).toVector
      val ranked: Map[String, Vector[String]] = distinct
        .groupBy(_.unit.documentType)
        .map { case (t, ps) => t -> ps.map(p => key(signals, p)).sorted.map(_.chunkId) }
      val seen = types.map(t => t -> ranked.get(t).fold(0)(_.size))
      val quota = quotas(settings.target, seen.toMap)
      val chosen = quota.map { case (t, q) => t -> ranked.getOrElse(t, Vector.empty).take(q) }
      val ids = chosen.flatMap(_._2).sorted(IdOrdering)
      val selected = ids.flatMap(id =>
        // Every copy of a selected chunk ID goes on, so the pipeline still detects a conflicting
        // duplicate; copies are ordered by their full value, never by input order.
        byChunk(id).sortBy(_.unit.toString)(IdOrdering)
      )
      Right(
        Selection(
          selected,
          SelectionOutcome(
            settings.policyVersion,
            settings.target,
            units.size,
            byChunk.size,
            seen,
            quota,
            chosen.map { case (t, xs) => t -> xs.size },
            ids
          )
        )
      )
    }
  }
}

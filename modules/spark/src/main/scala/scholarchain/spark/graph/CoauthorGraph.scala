package scholarchain.spark.graph

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner
import scholarchain.core.ids.{CoauthorEdgeId, CoauthorPair}
import scholarchain.core.model.{
  CoauthorEdge,
  CoauthorPairCandidate,
  GraphEdge,
  GraphEdgeType,
  TimeWindow
}
import scholarchain.core.validation.Validator
import scholarchain.spark.config.GraphAnalyticsConfig

/**
 * One (edge, work) support row: the complete list `CoauthorEdge.supportingWorkIdsRef` points at.
 */
final case class SupportingWork(
    edgeId: String,
    windowStartYear: Int,
    windowEndYear: Int,
    researcherA: String,
    researcherB: String,
    workId: String,
    year: Int
)

/**
 * Job 2: the temporal weighted coauthorship graph.
 *
 * Pair law (CLAUDE.md): a pair is undirected and canonicalized by ordered researcher IDs
 * (`researcherA < researcherB` under IdOrdering), a pair whose two sides resolve to one researcher
 * is dropped as a self-pair, and duplicate pairs are aggregated. Every drop is counted and written
 * to `integrity-violations`; nothing disappears silently.
 *
 * Weight: `jointPublicationCount` is the exact number of distinct works that support the pair
 * inside the window. It is exact rather than estimated because the pair-work rows are deduplicated
 * before counting (`reduceByKey` on (pair, work)), so one work supports a pair once however many
 * source records described it.
 *
 * Years: the pair candidate's year comes from the work. When source records of one work disagree,
 * the smallest year is used (`WORK_YEAR_DISAGREEMENT` in the canonical job); a pair without a year
 * cannot enter any window and is written as `PAIR_MISSING_YEAR`.
 *
 * Shuffle boundaries: two `leftOuterJoin`s against the resolution map (keyed by mention), one
 * `reduceByKey` to deduplicate (pair, work), and one `reduceByKey` per window group to aggregate
 * the weight. The window expansion is a narrow `flatMap`, so adding a window costs no extra shuffle
 * of the input.
 */
object CoauthorGraph {
  val Stage = "coauthor-graph"

  final case class Result(
      edges: RDD[CoauthorEdge],
      graphEdges: RDD[GraphEdge],
      supporting: RDD[SupportingWork],
      violations: RDD[IntegrityViolation]
  )

  /** The reference string stored in `supportingWorkIdsRef`, resolved inside the run directory. */
  def supportingRef(edgeId: String, w: TimeWindow): String =
    s"supporting-work-ids/windowStartYear=${w.startYear}/windowEndYear=${w.endYear}#edgeId=$edgeId"

  def build(
      spark: SparkSession,
      pairs: RDD[CoauthorPairCandidate],
      resolution: RDD[(String, String)],
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Result = {
    val part = new HashPartitioner(cfg.spark.graphPartitions)
    val windows = cfg.windows
    val maxRep = cfg.graph.maxRepresentativeWorkIds
    val policy = cfg.graph.policyVersion
    val violations = Vector.newBuilder[RDD[IntegrityViolation]]

    // Resolve side A, then side B. Both joins are left outer: an unresolved side is reported, not
    // guessed, and the pair is excluded.
    val sideA: RDD[(String, (String, String, Option[Int]))] =
      pairs.map(p => (p.mentionIdA, (p.workId, p.mentionIdB, p.year)))
    val resolvedA = sideA.leftOuterJoin(resolution, part).map {
      case (mentionA, ((workId, mentionB, year), researcherA)) =>
        (mentionB, (workId, mentionA, year, researcherA))
    }
    val resolvedBoth = resolvedA
      .leftOuterJoin(resolution, part)
      .map { case (mentionB, ((workId, mentionA, year, researcherA), researcherB)) =>
        (workId, mentionA, mentionB, year, researcherA, researcherB)
      }
      .persist(StorageLevel.MEMORY_AND_DISK)

    violations += resolvedBoth.flatMap {
      case (workId, mentionA, mentionB, _, researcherA, researcherB) =>
        if (researcherA.isDefined && researcherB.isDefined) None
        else {
          val unresolved =
            (if (researcherA.isEmpty) Vector(mentionA) else Vector.empty) ++
              (if (researcherB.isEmpty) Vector(mentionB) else Vector.empty)
          Some(
            IntegrityViolation(
              Stage,
              IntegrityCode.PairUnresolvedMention,
              "coauthor-pair-candidate",
              s"$workId|$mentionA|$mentionB",
              s"unresolved mention(s): ${unresolved.mkString(",")}",
              None,
              None
            )
          )
        }
    }

    val bothResolved = resolvedBoth.flatMap {
      case (workId, mentionA, mentionB, year, Some(ra), Some(rb)) =>
        Some((workId, mentionA, mentionB, year, ra, rb))
      case _ => None
    }

    violations += bothResolved.flatMap { case (workId, mentionA, mentionB, _, ra, rb) =>
      if (ra != rb) None
      else
        Some(
          IntegrityViolation(
            Stage,
            IntegrityCode.PairSelfAfterResolution,
            "coauthor-pair-candidate",
            s"$workId|$mentionA|$mentionB",
            s"identity resolution mapped both mentions onto researcher '$ra'; the pair is dropped",
            None,
            None
          )
        )
    }

    val distinctPairs = bothResolved.flatMap { case (workId, _, _, year, ra, rb) =>
      CoauthorPair.canonical(ra, rb).map { case (a, b) => ((a, b, workId), year) }
    }
    violations += distinctPairs.flatMap { case ((a, b, workId), year) =>
      if (year.isDefined) None
      else
        Some(
          IntegrityViolation(
            Stage,
            IntegrityCode.PairMissingYear,
            "coauthor-pair",
            s"$a|$b|$workId",
            "no publication year; the pair cannot enter any configured window",
            None,
            None
          )
        )
    }

    // One row per (pair, work): this is what makes jointPublicationCount an exact distinct count.
    val pairWork: RDD[((String, String, String), Int)] = distinctPairs
      .flatMap { case (key, year) => year.map(y => (key, y)) }
      .reduceByKey(part, (a, b) => math.min(a, b))
      .persist(StorageLevel.MEMORY_AND_DISK)

    violations += pairWork.flatMap { case ((a, b, workId), year) =>
      if (windows.exists(_.contains(year))) None
      else
        Some(
          IntegrityViolation(
            Stage,
            IntegrityCode.PairOutsideWindows,
            "coauthor-pair",
            s"$a|$b|$workId",
            s"year $year lies outside every configured window",
            None,
            None
          )
        )
    }

    val supporting: RDD[SupportingWork] = pairWork
      .flatMap { case ((a, b, workId), year) =>
        windows.filter(_.contains(year)).flatMap { w =>
          CoauthorEdgeId
            .of(a, b, w.startYear, w.endYear, policy)
            .toOption
            .map(id => SupportingWork(id, w.startYear, w.endYear, a, b, workId, year))
        }
      }
      .persist(StorageLevel.MEMORY_AND_DISK)

    // (window, pair) -> (distinct works, first year, last year, bounded representative works)
    val aggregated: RDD[((Int, Int, String, String), (Long, Int, Int, Vector[String]))] = pairWork
      .flatMap { case ((a, b, workId), year) =>
        windows
          .filter(_.contains(year))
          .map(w => ((w.startYear, w.endYear, a, b), (1L, year, year, Vector(workId))))
      }
      .reduceByKey(
        part,
        (x, y) =>
          (
            x._1 + y._1,
            math.min(x._2, y._2),
            math.max(x._3, y._3),
            Ids.merge(x._4, y._4, maxRep)
          )
      )

    val attempts: RDD[Either[IntegrityViolation, (CoauthorEdge, GraphEdge)]] = aggregated
      .map { case ((ws, we, a, b), (count, first, last, representatives)) =>
        buildEdge(ws, we, a, b, count, first, last, representatives, policy, prov)
      }
      .persist(StorageLevel.MEMORY_AND_DISK)
    violations += attempts.flatMap(e => e.left.toOption)
    val built = attempts.flatMap(_.toOption).persist(StorageLevel.MEMORY_AND_DISK)

    Result(
      built.map(_._1),
      built.map(_._2),
      supporting,
      spark.sparkContext.union(violations.result())
    )
  }

  /**
   * The source evidence of the COAUTHORED_WITH graph edge of one window edge: its representative
   * work IDs plus the window-scoped `coauthorEdgeId`, as one canonical set.
   *
   * Why the coauthor edge ID is evidence: the core `GraphEdgeId` formula hashes the edge type, the
   * endpoints, the policy version and the source evidence, but no window. With the representative
   * works alone, two windows whose representative works coincide (overlapping windows, or a pair
   * that collaborated only inside the smaller one) minted one graph-edge ID for two edges with
   * different properties. The `CoauthorEdgeId` does hash the window, so adding it separates the two
   * IDs while every ID stays a function of core formulas only. Traceability to works is unchanged:
   * the representative works are still listed, and the coauthor edge ID resolves to the complete
   * supporting-work list (`supporting-work-ids`). A loader that expects only work IDs in this list
   * must select the entries that are work IDs; the coauthor edge ID is also the edge's
   * `coauthorEdgeId` property.
   *
   * Policy version: this rule is graph policy `coauthor-graph-v2`. Under `coauthor-graph-v1` the
   * evidence was the representative works alone. Because the policy label is itself hashed into
   * both `CoauthorEdgeId` and `GraphEdgeId`, a change to this rule needs a new label, so that one
   * label always names one set of ID rules. The label is never written here: it comes only from
   * `graph.policyVersion` in the configuration (see `modules/spark/config/spark-local-bounded.yaml`
   * for the label history).
   */
  def graphEdgeEvidence(coauthorEdgeId: String, representatives: Vector[String]): Vector[String] =
    Ids.bounded(representatives :+ coauthorEdgeId, representatives.size + 1)

  /** Builds and validates the pair of records for one aggregated window edge. */
  def buildEdge(
      windowStartYear: Int,
      windowEndYear: Int,
      researcherA: String,
      researcherB: String,
      jointPublicationCount: Long,
      firstYear: Int,
      lastYear: Int,
      representativeWorkIds: Vector[String],
      policyVersion: String,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, (CoauthorEdge, GraphEdge)] = {
    val window = TimeWindow(windowStartYear, windowEndYear)
    def fail(code: String, detail: String) =
      IntegrityViolation(
        Stage,
        code,
        "coauthor-edge",
        s"$researcherA|$researcherB",
        detail,
        Some(windowStartYear),
        Some(windowEndYear)
      )
    CoauthorEdgeId.of(
      researcherA,
      researcherB,
      windowStartYear,
      windowEndYear,
      policyVersion
    ) match {
      case Left(err) => Left(fail(IntegrityCode.OutputContractViolation, err))
      case Right(edgeId) =>
        val representatives = Ids.bounded(representativeWorkIds, representativeWorkIds.size)
        val provenance = prov.graph(Producer.CoauthorGraph, representatives)
        val edge = CoauthorEdge(
          CoauthorEdge.SchemaVersion,
          edgeId,
          researcherA,
          researcherB,
          windowStartYear,
          windowEndYear,
          policyVersion,
          jointPublicationCount,
          firstYear,
          lastYear,
          representatives,
          Some(supportingRef(edgeId, window)),
          provenance
        )
        val edgeViolations = Validator.validate(edge)
        if (edgeViolations.nonEmpty)
          Left(
            fail(
              IntegrityCode.OutputContractViolation,
              edgeViolations.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(",")
            )
          )
        else
          Records
            .edge(
              Stage,
              GraphEdgeType.CoauthoredWith,
              researcherA,
              researcherB,
              policyVersion,
              graphEdgeEvidence(edgeId, representatives),
              Map(
                "jointPublicationCount" -> jointPublicationCount.toString,
                "firstCollaborationYear" -> firstYear.toString,
                "lastCollaborationYear" -> lastYear.toString,
                "windowStartYear" -> windowStartYear.toString,
                "windowEndYear" -> windowEndYear.toString,
                "coauthorEdgeId" -> edgeId
              ),
              provenance,
              Some((windowStartYear, windowEndYear))
            )
            .map(graphEdge => (edge, graphEdge))
    }
  }
}

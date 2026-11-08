package scholarchain.spark.semantic

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.HashPartitioner
import scholarchain.core.ids.{ChunkId, ContentHash, IdOrdering}
import scholarchain.core.model.{CoauthorEdge, TimeWindow}
import scholarchain.spark.config.GraphAnalyticsConfig
import scholarchain.spark.exports.{
  CommunityRow,
  EdgeMeasureExclusionRow,
  PathEvidenceRow,
  ProvRow,
  ResearcherMetricsRow,
  RowSchemas,
  SemanticSummaryRow
}
import scholarchain.spark.graph.{
  IntegrityCode, IntegrityViolation, Producer, ProvenanceContext, WorkFacts
}

/** Everything the summary job reads. All of it is computed data or source records. */
final case class SummaryInputs(
    metricsByWindow: Vector[(TimeWindow, RDD[ResearcherMetricsRow])],
    communitiesByWindow: Vector[(TimeWindow, RDD[CommunityRow])],
    pathsByWindow: Vector[(TimeWindow, RDD[PathEvidenceRow])],
    exclusionsByWindow: Vector[(TimeWindow, RDD[EdgeMeasureExclusionRow])],
    coauthorEdges: RDD[CoauthorEdge],
    researcherNames: RDD[(String, String)],
    works: RDD[WorkFacts],
    workResearchers: RDD[(String, String)],
    topicNames: RDD[(String, String)],
    workTopics: RDD[(String, String)]
)

/**
 * Job 10: semantic-context text units for later embedding.
 *
 * Every sentence in every summary is rendered from a computed value or a source record field: the
 * metric rows of this run, the community and path tables of this run, and the canonical work,
 * researcher, venue and topic records. No number is estimated, rounded into a claim, or invented
 * here, and nothing is summarized that the graph does not contain.
 *
 * This job writes text units only. Embedding, prompts, retrieval, and answer synthesis belong to
 * rag-engineer; nothing here calls a model or writes a prompt.
 *
 * Each unit carries its `ChunkId` (the frozen core formula over entity, summary version, document
 * type and text hash), the exact content hash of its text, the window it describes, the metric
 * version it was computed from, the run ID, and the evidence IDs a runtime answer must cite.
 */
object Summaries {
  val Stage = "semantic-summaries"

  val ResearcherProfile = "researcher-profile"
  val CommunitySummary = "community-summary"
  val PathSummary = "collaboration-path"
  val WorkSummary = "work-summary"
  val TopicSummary = "topic-summary"

  final case class Result(
      rows: RDD[SemanticSummaryRow],
      violations: RDD[IntegrityViolation]
  )

  def build(
      spark: SparkSession,
      inputs: SummaryInputs,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Result = {
    val part = new HashPartitioner(cfg.spark.graphPartitions)
    val listed = cfg.spark.maxListedItems
    val names =
      inputs.researcherNames.persist(org.apache.spark.storage.StorageLevel.MEMORY_AND_DISK)
    val attempts = Vector.newBuilder[RDD[Either[IntegrityViolation, SemanticSummaryRow]]]

    // ---- researcher profiles ---------------------------------------------------------------
    val exclusionsOf: Map[(Int, Int), RDD[EdgeMeasureExclusionRow]] =
      inputs.exclusionsByWindow.map { case (w, rows) => ((w.startYear, w.endYear), rows) }.toMap
    inputs.metricsByWindow.foreach { case (window, metrics) =>
      val exclusions: RDD[(String, EdgeMeasureExclusionRow)] = exclusionsOf
        .getOrElse((window.startYear, window.endYear), spark.sparkContext.emptyRDD)
        .map(r => (r.researcherId, r))
      val windowEdges = inputs.coauthorEdges.filter(e =>
        e.windowStartYear == window.startYear && e.windowEndYear == window.endYear
      )
      // Bounded top coauthors per researcher: the aggregation keeps at most `listed` entries.
      val topCoauthors: RDD[(String, Vector[(String, Long)])] = windowEdges
        .flatMap(e =>
          Vector(
            (e.researcherA, Vector((e.researcherB, e.jointPublicationCount))),
            (e.researcherB, Vector((e.researcherA, e.jointPublicationCount)))
          )
        )
        .reduceByKey(part, (a, b) => boundedTop(a ++ b, listed))
      val namedCoauthors: RDD[(String, Vector[(String, Long)])] = topCoauthors
        .flatMap { case (researcherId, coauthors) =>
          coauthors.map { case (coauthorId, joint) => (coauthorId, (researcherId, joint)) }
        }
        .leftOuterJoin(names, part)
        .map { case (coauthorId, ((researcherId, joint), name)) =>
          (researcherId, Vector((name.getOrElse(coauthorId), joint)))
        }
        .reduceByKey(part, (a, b) => boundedTop(a ++ b, listed))
      attempts +=
        metrics
          .map(m => (m.researcherId, m))
          .leftOuterJoin(names, part)
          .leftOuterJoin(namedCoauthors, part)
          .leftOuterJoin(exclusions, part)
          .map { case (researcherId, (((metric, name), coauthors), exclusion)) =>
            researcherProfile(
              researcherId,
              name,
              metric,
              coauthors.getOrElse(Vector.empty),
              exclusion,
              window,
              cfg,
              prov
            )
          }
    }

    // ---- community summaries ---------------------------------------------------------------
    val metricsOf: Map[(Int, Int), RDD[ResearcherMetricsRow]] = inputs.metricsByWindow.map {
      case (w, rows) => ((w.startYear, w.endYear), rows)
    }.toMap
    inputs.communitiesByWindow.foreach { case (window, communities) =>
      metricsOf.get((window.startYear, window.endYear)).foreach { metrics =>
        val members: RDD[(String, Vector[(String, Double)])] = metrics
          .flatMap(m => m.communityId.map(c => (m.researcherId, (c, m.weightedDegree))))
          .leftOuterJoin(names, part)
          .map { case (researcherId, ((communityId, degree), name)) =>
            (communityId, Vector((name.getOrElse(researcherId), degree)))
          }
          .reduceByKey(part, (a, b) => boundedTopDouble(a ++ b, listed))
        attempts +=
          communities
            .map(c => (c.communityId, c))
            .leftOuterJoin(members, part)
            .map { case (communityId, (community, topMembers)) =>
              communitySummary(
                communityId,
                community,
                topMembers.getOrElse(Vector.empty),
                window,
                cfg,
                prov
              )
            }
      }
    }

    // ---- collaboration paths ---------------------------------------------------------------
    inputs.pathsByWindow.foreach { case (window, paths) =>
      attempts += paths.map(p => pathSummary(p, window, cfg, prov))
    }

    // ---- works ------------------------------------------------------------------------------
    val workAuthors: RDD[(String, Vector[String])] = inputs.workResearchers
      .map { case (workId, researcherId) => (researcherId, workId) }
      .leftOuterJoin(names, part)
      .map { case (researcherId, (workId, name)) => (workId, Vector(name.getOrElse(researcherId))) }
      .reduceByKey(part, (a, b) => IdOrdering.canonicalSet(a ++ b).take(listed))
    val workTopicNames: RDD[(String, Vector[String])] = inputs.workTopics
      .leftOuterJoin(inputs.topicNames, part)
      .map { case (topicId, (workId, name)) => (workId, Vector(name.getOrElse(topicId))) }
      .reduceByKey(part, (a, b) => IdOrdering.canonicalSet(a ++ b).take(listed))
    attempts +=
      inputs.works
        .map(w => (w.workId, w))
        .leftOuterJoin(workAuthors, part)
        .leftOuterJoin(workTopicNames, part)
        .map { case (workId, ((work, authors), topics)) =>
          workSummary(
            workId,
            work,
            authors.getOrElse(Vector.empty),
            topics.getOrElse(Vector.empty),
            cfg,
            prov
          )
        }

    // ---- topics -----------------------------------------------------------------------------
    val topicWorks: RDD[(String, (Long, Vector[String]))] = inputs.workTopics
      .map { case (topicId, workId) => (workId, topicId) }
      .leftOuterJoin(inputs.works.map(w => (w.workId, w)), part)
      .map { case (workId, (topicId, work)) =>
        (topicId, (1L, Vector(work.map(w => title(w)).getOrElse(workId))))
      }
      .reduceByKey(
        part,
        (a, b) => (a._1 + b._1, IdOrdering.canonicalSet(a._2 ++ b._2).take(listed))
      )
    attempts +=
      inputs.topicNames
        .join(topicWorks, part)
        .map { case (topicId, (name, (count, examples))) =>
          topicSummary(topicId, name, count, examples, cfg, prov)
        }

    val all = spark.sparkContext.union(attempts.result())
    Result(all.flatMap(_.toOption), all.flatMap(e => e.left.toOption))
  }

  private def title(w: WorkFacts): String =
    w.year.map(y => s"'${w.title}' ($y)").getOrElse(s"'${w.title}'")

  private def boundedTop(items: Vector[(String, Long)], max: Int): Vector[(String, Long)] =
    items.distinct.sortBy(x => (-x._2, x._1)).take(max)

  private def boundedTopDouble(
      items: Vector[(String, Double)],
      max: Int
  ): Vector[(String, Double)] =
    items.distinct.sortBy(x => (-x._2, x._1)).take(max)

  private def two(d: Double): String = f"$d%.2f"

  private def researcherProfile(
      researcherId: String,
      name: Option[String],
      m: ResearcherMetricsRow,
      coauthors: Vector[(String, Long)],
      exclusion: Option[EdgeMeasureExclusionRow],
      window: TimeWindow,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, SemanticSummaryRow] = {
    val who = name.map(n => s"$n ($researcherId)").getOrElse(researcherId)
    val unexpandedWorkIds =
      exclusion.map(_.unexpandedWorkIds.toVector).getOrElse(Vector.empty)
    val sentences = Vector(
      s"Researcher $who, collaboration window ${window.startYear}-${window.endYear}.",
      s"Publications in window: ${m.publicationCount}.",
      s"Distinct coauthors: ${m.distinctCoauthorCount}.",
      s"Total coauthor occurrences: ${m.totalCoauthorOccurrences}.",
      s"Average coauthors per paper: ${two(m.averageCoauthorsPerPaper)}.",
      s"Largest team: ${m.maximumCoauthorsOnOnePaper} coauthors on one paper" +
        (if (m.maximumTeamWorkIds.isEmpty) "."
         else s" (works ${m.maximumTeamWorkIds.take(cfg.spark.maxListedItems).mkString(", ")})."),
      s"Weighted degree: ${two(m.weightedDegree)}.",
      s"Connected component ${m.componentId} with ${m.componentSize} researchers.",
      m.communityId
        .map(c =>
          s"Community $c" + m.communitySize.map(s => s" with $s researchers.").getOrElse(".")
        )
        .getOrElse("No community assignment."),
      m.coreness.map(k => s"Coreness (k-core): $k.").getOrElse("Coreness not computed."),
      (for {
        measure <- m.bridgeMetricName
        score <- m.bridgeScore
      } yield s"Bridge measure $measure: ${two(score)}.").getOrElse("No bridge measure."),
      if (coauthors.isEmpty) "No recorded coauthors in this window."
      else
        "Most frequent coauthors: " +
          coauthors.map { case (n, c) => s"$n ($c joint works)" }.mkString(", ") + "."
    ) ++ exclusion.map(e => incompleteMeasuresSentence(e, cfg)).toVector
    row(
      ResearcherProfile,
      researcherId,
      sentences.mkString(" "),
      Vector(researcherId) ++ m.maximumTeamWorkIds ++ unexpandedWorkIds,
      Some(window),
      cfg,
      prov
    )
  }

  /**
   * The statement a profile carries when the researcher has an `edge-measure-exclusions` row: which
   * measures above are incomplete and why, rendered from that row only.
   */
  def incompleteMeasuresSentence(e: EdgeMeasureExclusionRow, cfg: GraphAnalyticsConfig): String =
    if (e.scope == EdgeMeasureExclusionRow.Member) {
      val limit = e.pairExpansionLimit.map(l => s" of $l authors").getOrElse("")
      val works = e.unexpandedWorkIds.take(cfg.spark.maxListedItems).mkString(", ")
      s"Incomplete measures: ${e.unexpandedWorkCount} work(s) in this window (works $works) " +
        s"exceed the pair-expansion limit$limit, so their " +
        s"${e.unexpandedCoauthorOccurrences} coauthor occurrences are not coauthor edges; " +
        s"${e.incompleteMeasures.mkString(", ")} are computed without them and may understate " +
        "this researcher's collaborations, while the publication and team-size figures include " +
        "them."
    } else
      s"Incomplete measures: the connected component ${e.componentId} contains " +
        s"${e.componentMembersOnUnexpandedWorks} researcher(s) on works that exceed the " +
        "pair-expansion limit, whose coauthor pairs are not edges; " +
        s"${e.incompleteMeasures.mkString(", ")} and the component's paths may be incomplete."

  private def communitySummary(
      communityId: String,
      c: CommunityRow,
      members: Vector[(String, Double)],
      window: TimeWindow,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, SemanticSummaryRow] = {
    val sentences = Vector(
      s"Collaboration community $communityId, window ${window.startYear}-${window.endYear}.",
      s"Researchers in community: ${c.size}.",
      s"Collaborations inside the community: ${c.internalEdges}.",
      s"Collaborations leaving the community: ${c.crossCommunityEdges}, reaching " +
        s"${c.distinctNeighbourCommunities} other communities.",
      s"Detection method: ${c.algorithmName} (${c.algorithmVersion}), ${c.iterations} iterations, " +
        (if (c.converged) "converged." else "stopped at the iteration bound without converging."),
      if (members.isEmpty) "No member measures available."
      else
        "Members with the highest weighted degree: " +
          members.map { case (n, d) => s"$n (${two(d)})" }.mkString(", ") + ".",
      s"Limitations: ${c.limitations}."
    )
    row(
      CommunitySummary,
      communityId,
      sentences.mkString(" "),
      Vector(communityId),
      Some(window),
      cfg,
      prov
    )
  }

  private def pathSummary(
      p: PathEvidenceRow,
      window: TimeWindow,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, SemanticSummaryRow] = {
    val sentences =
      if (p.status == "FOUND")
        Vector(
          s"Shortest collaboration path in window ${window.startYear}-${window.endYear} between " +
            s"${p.sourceResearcherId} and ${p.targetResearcherId}: ${p.hopCount} hops.",
          s"Path: ${p.researcherPath.mkString(" -> ")}.",
          if (p.jointPublicationCounts.isEmpty) "No hop weights recorded."
          else s"Joint publications per hop: ${p.jointPublicationCounts.mkString(", ")}.",
          s"Coauthor edge evidence: ${p.edgeIds.mkString(", ")}.",
          s"Depth bound of the search: ${p.maxDepth} hops."
        )
      else
        Vector(
          s"No collaboration path materialized in window ${window.startYear}-${window.endYear} " +
            s"between ${p.sourceResearcherId} and ${p.targetResearcherId}.",
          s"Status: ${p.status} (depth bound ${p.maxDepth} hops).",
          if (p.status == "BEYOND_DEPTH_BOUND")
            "The researchers are in the same connected component, so a path exists but is longer " +
              "than the depth bound of this run."
          else
            "The component table shows the researchers in different components, so no path exists."
        )
    row(
      PathSummary,
      p.pathId,
      sentences.mkString(" "),
      Vector(p.pathId, p.sourceResearcherId, p.targetResearcherId) ++ p.edgeIds,
      Some(window),
      cfg,
      prov
    )
  }

  private def workSummary(
      workId: String,
      w: WorkFacts,
      authors: Vector[String],
      topics: Vector[String],
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, SemanticSummaryRow] = {
    val sentences = Vector(
      s"Work $workId: ${title(w)}.",
      w.venueName.map(v => s"Venue: $v.").getOrElse("Venue not recorded."),
      w.recordType.map(t => s"Record type: $t.").getOrElse("Record type not recorded."),
      s"Primary source dataset: ${w.primarySource} (${w.sourceRecordCount} source records).",
      if (authors.isEmpty) "No resolved researchers on this work."
      else s"Resolved researchers: ${authors.mkString(", ")}.",
      if (topics.isEmpty) "No topics recorded." else s"Topics: ${topics.mkString(", ")}."
    )
    row(WorkSummary, workId, sentences.mkString(" "), Vector(workId), None, cfg, prov)
  }

  private def topicSummary(
      topicId: String,
      name: String,
      workCount: Long,
      examples: Vector[String],
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, SemanticSummaryRow] = {
    val sentences = Vector(
      s"Topic $name ($topicId).",
      s"Works carrying this topic in the graph: $workCount.",
      if (examples.isEmpty) "No example works." else s"Example works: ${examples.mkString(", ")}."
    )
    row(TopicSummary, topicId, sentences.mkString(" "), Vector(topicId), None, cfg, prov)
  }

  private def row(
      documentType: String,
      entityId: String,
      text: String,
      evidence: Vector[String],
      window: Option[TimeWindow],
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, SemanticSummaryRow] = {
    val textHash = ContentHash.ofText(text)
    ChunkId.of(entityId, cfg.spark.summaryVersion, documentType, None, textHash) match {
      case Left(err) =>
        Left(
          IntegrityViolation(
            Stage,
            IntegrityCode.OutputContractViolation,
            s"summary:$documentType",
            entityId,
            err,
            window.map(_.startYear),
            window.map(_.endYear)
          )
        )
      case Right(chunkId) =>
        val refs = IdOrdering.canonicalSet(evidence)
        Right(
          SemanticSummaryRow(
            RowSchemas.SemanticSummary,
            chunkId,
            entityId,
            text,
            textHash,
            cfg.spark.summaryVersion,
            cfg.spark.metricVersion,
            refs,
            window.map(_.startYear),
            window.map(_.endYear),
            prov.runId,
            ProvRow.of(
              prov.summary(Producer.Summaries, Vector(entityId) ++ refs, textHash)
            ),
            documentType
          )
        )
    }
  }
}

package scholarchain.spark.graph

import org.apache.spark.rdd.RDD
import org.apache.spark.HashPartitioner
import org.apache.spark.sql.SparkSession
import org.apache.spark.storage.StorageLevel
import scholarchain.core.ids.IdOrdering
import scholarchain.core.model.{
  AuthorMention,
  CanonicalResearcher,
  GraphEdge,
  GraphEdgeType,
  GraphNode,
  GraphNodeType,
  MatchOutcome,
  SourceType,
  WorkRecord
}
import scholarchain.spark.config.GraphAnalyticsConfig
import scholarchain.spark.input.{ErInputs, HadoopInputs}

/** The facts of one canonical work, reused by summaries and by the work node. */
final case class WorkFacts(
    workId: String,
    title: String,
    normalizedTitle: String,
    year: Option[Int],
    venueId: Option[String],
    venueName: Option[String],
    recordType: Option[String],
    doi: Option[String],
    primarySource: String,
    sourceRecordId: String,
    topicIds: Vector[String],
    sourceRecordCount: Long
)

/**
 * Job 1: the canonical researcher, work, authorship, topic, institution, and venue tables.
 *
 * Shuffle boundaries of this job (one per `reduceByKey`/`join`, none hidden):
 *   1. mention to researcher resolution: `reduceByKey` over accepted assignments (keyed by mention)
 *      and a `leftOuterJoin` against the canonical researcher IDs (keyed by researcher);
 *   2. work consolidation: `reduceByKey` over work records keyed by work ID (several source records
 *      can describe one work), plus a `reduceByKey` for the source-record count;
 *   3. authorship consolidation: `reduceByKey` keyed by (actor, work);
 *   4. endpoint integrity: `subtractByKey` of edge endpoints against the node table.
 * Every stage is keyed by an identifier, so the partitioning is a hash of a stable ID and the same
 * input always produces the same partition assignment.
 *
 * Provenance rule of this job: `sourceRecordIds` carry the identifier of the *upstream* record a
 * row derives from, not the identifier this stage derived from it. A work node therefore cites
 * `WorkFacts.sourceRecordId` (the dblp key, DOI or OpenAlex ID of the record the work was
 * consolidated from) rather than the work ID computed from it, a mention node cites the mention's
 * source record, and an authorship edge cites the mentions behind it. Lineage then leads back to
 * the raw record instead of in a circle.
 *
 * Identity rules: a mention is resolved only by an ACCEPTED assignment that names an existing
 * canonical researcher. Every other mention stays unresolved and keeps its own AuthorMention node
 * and its own AUTHORED edges, so no merge is forced and no mention disappears.
 */
object CanonicalGraph {
  val Stage = "canonical-graph"

  /**
   * Dataset authority order for consolidating several source records of one work. It reuses the
   * frozen anchor priority of `ResearcherId.AnchorSourcePriority` (dblp, openalex, crossref, orcid,
   * opencitations) so the whole pipeline ranks datasets the same way. Ties are broken by the
   * smallest source record ID under IdOrdering, so consolidation is deterministic.
   */
  val SourceAuthority: Vector[SourceType] = scholarchain.core.ids.ResearcherId.AnchorSourcePriority

  def authorityRank(s: SourceType): Int = {
    val i = SourceAuthority.indexOf(s)
    if (i < 0) SourceAuthority.size else i
  }

  final case class Tables(
      nodes: RDD[GraphNode],
      edges: RDD[GraphEdge],
      resolution: RDD[(String, String)],
      unresolvedMentions: RDD[(String, String)],
      works: RDD[WorkFacts],
      workYears: RDD[(String, Int)],
      workResearchers: RDD[(String, String)],
      researchers: RDD[CanonicalResearcher],
      violations: RDD[IntegrityViolation]
  )

  def build(
      spark: SparkSession,
      hadoop: HadoopInputs,
      er: ErInputs,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Tables = {
    val part = new HashPartitioner(cfg.spark.graphPartitions)
    val maxEvidence = cfg.graph.maxRepresentativeWorkIds
    val policy = cfg.graph.policyVersion
    val violations = Vector.newBuilder[RDD[IntegrityViolation]]

    // ---- canonical researchers (one record per researcher ID) --------------------------------
    val researcherById: RDD[(String, CanonicalResearcher)] = er.researchers
      .map(r => (r.researcherId, r))
      .reduceByKey(
        part,
        (a, b) => if (IdOrdering.compare(a.displayName, b.displayName) <= 0) a else b
      )
      .persist(StorageLevel.MEMORY_AND_DISK)
    val researcherRecordCount: RDD[(String, Long)] =
      er.researchers.map(r => (r.researcherId, 1L)).reduceByKey(part, _ + _)
    violations += researcherRecordCount.filter(_._2 > 1L).map { case (id, n) =>
      IntegrityViolation(
        Stage,
        IntegrityCode.DuplicateResearcher,
        "researcher",
        id,
        s"$n canonical researcher records share this researcher ID",
        None,
        None
      )
    }

    // ---- mention -> researcher resolution ----------------------------------------------------
    val acceptedTargets: RDD[(String, Vector[String])] = er.assignments
      .filter(d => d.decision == MatchOutcome.Accepted)
      .map(d => (d.sourceId, Vector(d.targetId)))
      .reduceByKey(part, (a, b) => IdOrdering.canonicalSet(a ++ b))
      .persist(StorageLevel.MEMORY_AND_DISK)
    violations += acceptedTargets.filter(_._2.size > 1).map { case (mention, targets) =>
      IntegrityViolation(
        Stage,
        IntegrityCode.MentionMultipleResearchers,
        "author-mention",
        mention,
        s"accepted assignments to ${targets.size} researchers: ${targets.take(4).mkString(",")}",
        None,
        None
      )
    }
    val singleTarget: RDD[(String, String)] =
      acceptedTargets.filter(_._2.size == 1).map { case (m, t) => (m, t.head) }
    // An accepted assignment must name an existing canonical researcher; otherwise the mention
    // stays unresolved (keeping the edge would dangle) and the gap is written.
    val byTarget: RDD[(String, (String, Option[CanonicalResearcher]))] = singleTarget
      .map { case (m, r) => (r, m) }
      .leftOuterJoin(researcherById, part)
    val resolution: RDD[(String, String)] = byTarget
      .flatMap { case (researcher, (mention, found)) =>
        found.map(_ => (mention, researcher))
      }
      .persist(StorageLevel.MEMORY_AND_DISK)
    violations += byTarget.flatMap { case (researcher, (mention, found)) =>
      if (found.isDefined) None
      else
        Some(
          IntegrityViolation(
            Stage,
            IntegrityCode.ResolutionTargetMissing,
            "author-mention",
            mention,
            s"accepted assignment names researcher '$researcher', which has no canonical record",
            None,
            None
          )
        )
    }

    // Non-accepted assignment outcomes, kept as the reason a mention is unresolved.
    val assignmentReason: RDD[(String, String)] = er.assignments
      .filter(d => d.decision != MatchOutcome.Accepted)
      .map(d => (d.sourceId, s"ASSIGNMENT_${d.decision.wire}"))
      .reduceByKey(part, (a, b) => if (a <= b) a else b)

    val mentionById: RDD[(String, AuthorMention)] = hadoop.mentions
      .map(m => (m.mentionId, m))
      .reduceByKey(part, (a, b) => if (IdOrdering.compare(a.workId, b.workId) <= 0) a else b)
      .persist(StorageLevel.MEMORY_AND_DISK)

    val unresolvedMentions: RDD[(String, String)] = mentionById
      .subtractByKey(resolution, part)
      .leftOuterJoin(assignmentReason, part)
      .map { case (id, (_, reason)) => (id, reason.getOrElse("NO_ACCEPTED_ASSIGNMENT")) }
      .persist(StorageLevel.MEMORY_AND_DISK)

    // ---- works ------------------------------------------------------------------------------
    val workSourceCount: RDD[(String, Long)] =
      hadoop.works.map(w => (w.workId, 1L)).reduceByKey(part, _ + _)
    val primaryWork: RDD[(String, WorkRecord)] = hadoop.works
      .map(w => (w.workId, w))
      .reduceByKey(part, (a, b) => if (betterWork(a, b)) a else b)
    val workTopics: RDD[(String, Vector[String])] = hadoop.works
      .map(w => (w.workId, w.topicIds))
      .reduceByKey(part, (a, b) => IdOrdering.canonicalSet(a ++ b))
    val works: RDD[WorkFacts] = primaryWork
      .join(workSourceCount, part)
      .leftOuterJoin(workTopics, part)
      .map { case (id, ((w, count), topics)) =>
        WorkFacts(
          id,
          w.title,
          w.normalizedTitle,
          w.year,
          w.venueId,
          w.venueName,
          w.recordType,
          w.doi,
          w.source.wire,
          w.sourceRecordId,
          topics.getOrElse(Vector.empty),
          count
        )
      }
      .persist(StorageLevel.MEMORY_AND_DISK)

    // ---- work years (the window key of every temporal measure) -------------------------------
    val yearCandidates: RDD[(String, (Int, Int))] = hadoop.authorships
      .flatMap(a => a.year.map(y => (a.workId, (y, y))))
      .union(hadoop.works.flatMap(w => w.year.map(y => (w.workId, (y, y)))))
    val yearRange: RDD[(String, (Int, Int))] = yearCandidates
      .reduceByKey(part, (a, b) => (math.min(a._1, b._1), math.max(a._2, b._2)))
      .persist(StorageLevel.MEMORY_AND_DISK)
    violations += yearRange.filter { case (_, (lo, hi)) => lo != hi }.map { case (id, (lo, hi)) =>
      IntegrityViolation(
        Stage,
        IntegrityCode.WorkYearDisagreement,
        "work",
        id,
        s"source records disagree on the year ($lo..$hi); the smallest year is used",
        None,
        None
      )
    }
    val workYears: RDD[(String, Int)] = yearRange.mapValues(_._1)
    violations +=
      works
        .map(w => (w.workId, ()))
        .subtractByKey(workYears, part)
        .map { case (id, _) =>
          IntegrityViolation(
            Stage,
            IntegrityCode.WorkMissingYear,
            "work",
            id,
            "no publication year in any source record; excluded from every window",
            None,
            None
          )
        }

    // ---- publication teams: the team size must match the authorship records of the work ------
    val authorshipCounts: RDD[(String, Long)] =
      hadoop.authorships.map(a => (a.workId, 1L)).reduceByKey(part, _ + _)
    violations +=
      hadoop.teams
        .map(t => (t.workId, t.teamSize.toLong))
        .leftOuterJoin(authorshipCounts, part)
        .flatMap { case (workId, (teamSize, authorships)) =>
          val counted = authorships.getOrElse(0L)
          if (counted == teamSize) None
          else
            Some(
              IntegrityViolation(
                Stage,
                IntegrityCode.TeamSizeMismatch,
                "work",
                workId,
                s"publication team size $teamSize differs from $counted authorship records",
                None,
                None
              )
            )
        }

    // ---- nodes ------------------------------------------------------------------------------
    val researcherNodes = researcherById.map { case (id, r) =>
      Records.node(
        Stage,
        GraphNodeType.Researcher,
        id,
        Map(
          "displayName" -> r.displayName,
          "mentionCount" -> r.mentionCount.toString,
          "nameVariantCount" -> r.nameVariants.size.toString,
          "institutionCount" -> r.institutionIds.size.toString,
          "resolutionPolicyVersion" -> r.resolutionPolicyVersion,
          "identityAnchor" -> (if (r.orcid.isDefined) "orcid" else "cluster")
        ) ++ r.orcid.map("orcid" -> _),
        prov.graph(Producer.Canonical, Vector(id))
      )
    }
    // Every author mention keeps its own node, resolved or not: the RESOLVES_TO edge from a mention
    // to its researcher is the identity evidence a runtime answer cites, and an unresolved mention
    // must stay visible instead of disappearing into a merge.
    val mentionNodes = mentionById
      .leftOuterJoin(resolution, part)
      .leftOuterJoin(unresolvedMentions, part)
      .map { case (id, ((m, researcher), reason)) =>
        Records.node(
          Stage,
          GraphNodeType.AuthorMention,
          id,
          Map(
            "normalizedName" -> m.normalizedName,
            "rawName" -> m.rawName,
            "source" -> m.source.wire,
            "workId" -> m.workId,
            "position" -> m.position.toString,
            "resolutionStatus" -> (if (researcher.isDefined) "RESOLVED" else "UNRESOLVED")
          ) ++ researcher.map("researcherId" -> _) ++ reason.map("unresolvedReason" -> _),
          prov.graph(Producer.Canonical, Vector(m.sourceRecordId))
        )
      }
    val workNodes = works.map { w =>
      Records.node(
        Stage,
        GraphNodeType.Work,
        w.workId,
        Map(
          "title" -> w.title,
          "normalizedTitle" -> w.normalizedTitle,
          "primarySource" -> w.primarySource,
          "sourceRecordCount" -> w.sourceRecordCount.toString,
          "topicCount" -> w.topicIds.size.toString
        ) ++ w.year.map(y => "year" -> y.toString) ++ w.venueId.map("venueId" -> _) ++
          w.recordType.map("recordType" -> _) ++ w.doi.map("doi" -> _),
        prov.graph(Producer.Canonical, Vector(w.sourceRecordId))
      )
    }
    val venueNodes = hadoop.venues
      .map(v => (v.venueId, v))
      .reduceByKey(part, (a, b) => if (IdOrdering.compare(a.name, b.name) <= 0) a else b)
      .map { case (id, v) =>
        Records.node(
          Stage,
          GraphNodeType.Venue,
          id,
          Map("name" -> v.name) ++ v.venueType.map("venueType" -> _),
          prov.graph(Producer.Canonical, Vector(id))
        )
      }
    val institutionNodes = hadoop.institutions
      .map(i => (i.institutionId, i))
      .reduceByKey(part, (a, b) => if (IdOrdering.compare(a.name, b.name) <= 0) a else b)
      .map { case (id, i) =>
        Records.node(
          Stage,
          GraphNodeType.Institution,
          id,
          Map("name" -> i.name) ++ i.countryCode.map("countryCode" -> _),
          prov.graph(Producer.Canonical, Vector(id))
        )
      }
    val topicNodes = hadoop.topics
      .map(t => (t.topicId, t))
      .reduceByKey(part, (a, b) => if (IdOrdering.compare(a.name, b.name) <= 0) a else b)
      .map { case (id, t) =>
        Records.node(
          Stage,
          GraphNodeType.Topic,
          id,
          Map("name" -> t.name, "hasDescription" -> t.description.isDefined.toString),
          prov.graph(Producer.Canonical, Vector(id))
        )
      }
    val nodeAttempts = spark.sparkContext
      .union(
        Vector(researcherNodes, mentionNodes, workNodes, venueNodes, institutionNodes, topicNodes)
      )
      .persist(StorageLevel.MEMORY_AND_DISK)
    val nodes = nodeAttempts.flatMap(_.toOption).persist(StorageLevel.MEMORY_AND_DISK)
    violations += nodeAttempts.flatMap(e => e.left.toOption)

    // ---- authorship (AUTHORED) ---------------------------------------------------------------
    // Every mention of one actor on one work collapses into a single AUTHORED edge whose evidence
    // is the bounded, canonical set of the mentions behind it.
    val mentionActor: RDD[(String, String)] = mentionById
      .leftOuterJoin(resolution, part)
      .map { case (mentionId, (_, researcher)) => (mentionId, researcher.getOrElse(mentionId)) }
      .persist(StorageLevel.MEMORY_AND_DISK)
    val authoredParts: RDD[((String, String), (Vector[String], Int, Option[Int]))] =
      hadoop.authorships
        .map(a => (a.mentionId, (a.workId, a.position, a.year)))
        .join(mentionActor, part)
        .map { case (mentionId, ((workId, position, year), actor)) =>
          ((actor, workId), (Vector(mentionId), position, year))
        }
        .reduceByKey(
          part,
          (a, b) =>
            (
              Ids.merge(a._1, b._1, maxEvidence),
              math.min(a._2, b._2),
              (a._3.toVector ++ b._3.toVector).minOption
            )
        )
        .persist(StorageLevel.MEMORY_AND_DISK)
    val authoredAttempts = authoredParts.map { case ((actor, workId), (mentions, position, year)) =>
      Records.edge(
        Stage,
        GraphEdgeType.Authored,
        actor,
        workId,
        policy,
        mentions,
        Map("position" -> position.toString, "mentionCount" -> mentions.size.toString) ++
          year.map(y => "year" -> y.toString),
        prov.graph(Producer.Canonical, Ids.merge(Vector(workId), mentions, maxEvidence))
      )
    }

    // ---- identity resolution (RESOLVES_TO) ---------------------------------------------------
    val resolvesAttempts = resolution.map { case (mentionId, researcherId) =>
      Records.edge(
        Stage,
        GraphEdgeType.ResolvesTo,
        mentionId,
        researcherId,
        policy,
        Vector(mentionId),
        Map("entityResolutionRunId" -> prov.erRunId, "policyVersion" -> er.policyVersion),
        prov.graph(Producer.Canonical, Vector(mentionId))
      )
    }

    // ---- work-derived edges (PUBLISHED_IN, HAS_TOPIC) ----------------------------------------
    val publishedAttempts = works.flatMap { w =>
      w.venueId.map { venue =>
        Records.edge(
          Stage,
          GraphEdgeType.PublishedIn,
          w.workId,
          venue,
          policy,
          Vector(w.workId),
          Map("venueName" -> w.venueName.getOrElse("")),
          prov.graph(Producer.Canonical, Vector(w.sourceRecordId))
        )
      }
    }
    val topicAttempts = works.flatMap { w =>
      w.topicIds.map { topic =>
        Records.edge(
          Stage,
          GraphEdgeType.HasTopic,
          w.workId,
          topic,
          policy,
          Vector(w.workId),
          Map("source" -> w.primarySource),
          prov.graph(Producer.Canonical, Vector(w.sourceRecordId))
        )
      }
    }

    // ---- affiliation (AFFILIATED_WITH) -------------------------------------------------------
    val affiliationAttempts = mentionById
      .join(mentionActor, part)
      .flatMap { case (mentionId, (m, actor)) =>
        m.institutionIds.map(i => ((actor, i), Vector(mentionId)))
      }
      .reduceByKey(part, (a, b) => Ids.merge(a, b, maxEvidence))
      .map { case ((actor, institution), mentions) =>
        Records.edge(
          Stage,
          GraphEdgeType.AffiliatedWith,
          actor,
          institution,
          policy,
          mentions,
          Map("mentionCount" -> mentions.size.toString),
          prov.graph(Producer.Canonical, mentions)
        )
      }

    val edgeAttempts = spark.sparkContext
      .union(
        Vector(
          authoredAttempts,
          resolvesAttempts,
          publishedAttempts,
          topicAttempts,
          affiliationAttempts
        )
      )
      .persist(StorageLevel.MEMORY_AND_DISK)
    violations += edgeAttempts.flatMap(e => e.left.toOption)
    val builtEdges = edgeAttempts.flatMap(_.toOption).persist(StorageLevel.MEMORY_AND_DISK)

    // ---- endpoint integrity: every edge endpoint must be a node ------------------------------
    val nodeIds: RDD[(String, Unit)] = nodes.map(n => (n.nodeId, ()))
    val endpoints: RDD[(String, (String, String, String))] = builtEdges.flatMap(e =>
      Vector(
        (e.fromId, (e.edgeId, e.edgeType.wire, "fromId")),
        (e.toId, (e.edgeId, e.edgeType.wire, "toId"))
      )
    )
    val dangling = endpoints
      .subtractByKey(nodeIds, part)
      .persist(StorageLevel.MEMORY_AND_DISK)
    violations += dangling.map { case (missing, (edgeId, edgeType, side)) =>
      IntegrityViolation(
        Stage,
        IntegrityCode.DanglingEdgeEndpoint,
        s"edge:$edgeType",
        edgeId,
        s"$side '$missing' has no node record; the edge is excluded",
        None,
        None
      )
    }
    val badEdgeIds: RDD[(String, Unit)] = dangling.map { case (_, (edgeId, _, _)) => (edgeId, ()) }
    val edges = builtEdges
      .keyBy(_.edgeId)
      .subtractByKey(badEdgeIds, part)
      .values
      .persist(StorageLevel.MEMORY_AND_DISK)

    // ---- resolved authorship (the input of every collaboration measure) ----------------------
    val workResearchers: RDD[(String, String)] = hadoop.authorships
      .map(a => (a.mentionId, a.workId))
      .join(resolution, part)
      .map { case (_, (workId, researcher)) => ((workId, researcher), ()) }
      .reduceByKey(part, (_, _) => ())
      .map { case ((workId, researcher), _) => (workId, researcher) }
      .persist(StorageLevel.MEMORY_AND_DISK)

    Tables(
      nodes,
      edges,
      resolution,
      unresolvedMentions,
      works,
      workYears,
      workResearchers,
      researcherById.values,
      spark.sparkContext.union(violations.result())
    )
  }

  /** True when `a` is the more authoritative source record of a work than `b`. */
  def betterWork(a: WorkRecord, b: WorkRecord): Boolean = {
    val ra = authorityRank(a.source)
    val rb = authorityRank(b.source)
    if (ra != rb) ra < rb
    else IdOrdering.compare(a.sourceRecordId, b.sourceRecordId) <= 0
  }
}

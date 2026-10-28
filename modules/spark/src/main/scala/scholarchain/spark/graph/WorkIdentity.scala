package scholarchain.spark.graph

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner
import scholarchain.core.ids.CoauthorPair
import scholarchain.core.model.{MatchDecision, MatchEntityKind}
import scholarchain.spark.algorithms.{ConnectedComponents, GraphIndex, UndirectedEdge}
import scholarchain.spark.analytics.Grouping
import scholarchain.spark.config.GraphAnalyticsConfig
import scholarchain.spark.exports.{ProvRow, RowContracts}

/** One work and the canonical work of its accepted-link group. */
final case class WorkIdentityRow(
    schemaVersion: String,
    workId: String,
    canonicalWorkId: String,
    groupSize: Long,
    isCanonical: Boolean,
    entityResolutionPolicyVersion: String,
    entityResolutionRunId: String,
    runId: String,
    provenance: ProvRow
)

/**
 * Part of job 1: the accepted *work* entity links of the entity-resolution run.
 *
 * Two source records can describe one work under two different work IDs (for example a dblp key and
 * a DOI minted later). The Hadoop stage already collapses records that share a work ID; the links
 * that say "these two work IDs are the same work" are entity-resolution decisions, and this job
 * reads them from `decisions/accepted` with `entityKind = WORK`.
 *
 * What this job does: it groups the linked work IDs with the same exact connected-components
 * algorithm the researcher graph uses and publishes `work-identity-links`, mapping every member of
 * a group to the group's canonical work ID (the smallest work ID under IdOrdering, so the mapping
 * is a function of the group alone).
 *
 * What this job deliberately does not do: it does not merge the members into one work node, and it
 * does not rewrite authorships onto the canonical work. Merging would change publication counts and
 * team sizes, which is a policy decision that needs an approved merge policy and a gold-set
 * evaluation from entity-resolution-engineer; silently applying it here would make
 * `publicationCount` depend on an unevaluated link quality. The mapping is therefore exported for
 * the stores to apply when that policy exists, and the count of links is in the run report.
 *
 * A link that names a work with no canonical work record is written as an integrity violation
 * instead of being followed.
 */
object WorkIdentity {
  val Stage = "work-identity"
  val SchemaVersion = "work-identity-v1"

  /** Group-ID prefix; the canonical work ID is the part after it. */
  val GroupPrefix = "work-group"

  final case class Result(
      rows: RDD[WorkIdentityRow],
      violations: RDD[IntegrityViolation],
      linkCount: Long,
      groupedWorks: Long
  )

  def build(
      spark: SparkSession,
      acceptedDecisions: RDD[MatchDecision],
      workIds: RDD[String],
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext,
      erPolicyVersion: String
  ): Result = {
    val part = new HashPartitioner(cfg.spark.graphPartitions)
    val links = acceptedDecisions
      .filter(_.entityKind == MatchEntityKind.Work)
      .flatMap(d => CoauthorPair.canonical(d.sourceId, d.targetId).map(pair => (pair, ())))
      .reduceByKey(part, (_, _) => ())
      .keys
      .persist(StorageLevel.MEMORY_AND_DISK)
    val linkCount = links.count()
    if (linkCount == 0L)
      Result(
        spark.sparkContext.emptyRDD[WorkIdentityRow],
        spark.sparkContext.emptyRDD[IntegrityViolation],
        0L,
        0L
      )
    else {
      val known = workIds.map(id => (id, ())).reduceByKey(part, (_, _) => ())
      val endpoints = links.flatMap { case (a, b) => Vector((a, (a, b)), (b, (a, b))) }
      val unknown = endpoints.subtractByKey(known, part).persist(StorageLevel.MEMORY_AND_DISK)
      val violations = unknown.map { case (missing, (a, b)) =>
        IntegrityViolation(
          Stage,
          IntegrityCode.WorkLinkUnknownWork,
          "work-link",
          s"$a|$b",
          s"accepted work link names '$missing', which has no canonical work record",
          None,
          None
        )
      }
      val badLinks = unknown.map { case (_, pair) => (pair, ()) }
      val usable = links.map(pair => (pair, ())).subtractByKey(badLinks, part).keys
      val graph = GraphIndex.build(
        usable.flatMap { case (a, b) => Vector(a, b) },
        usable.map { case (a, b) => UndirectedEdge(a, b, 1L) },
        cfg.spark.graphPartitions
      )
      val components = ConnectedComponents.compute(
        graph,
        cfg.spark.componentsMaxIterations,
        cfg.spark.checkpointInterval
      )
      val groups = Grouping.resolve(
        components.labels,
        graph.vertexById,
        GroupPrefix,
        cfg.spark.graphPartitions
      )
      val attempts = groups.membership
        .map { case (workId, (groupId, size)) =>
          val canonical = groupId.substring(GroupPrefix.length + 1)
          val row = WorkIdentityRow(
            SchemaVersion,
            workId,
            canonical,
            size,
            workId == canonical,
            erPolicyVersion,
            prov.erRunId,
            prov.runId,
            ProvRow.of(prov.graph(Producer.Canonical, Vector(workId, canonical)))
          )
          RowContracts.workIdentity(Stage, SchemaVersion, row)
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val rows = attempts.flatMap(_.toOption)
      Result(
        rows,
        violations.union(attempts.flatMap(_.left.toOption)),
        linkCount,
        rows.count()
      )
    }
  }
}

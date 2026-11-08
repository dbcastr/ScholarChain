package scholarchain.spark.exports

import scholarchain.core.ids.IdOrdering
import scholarchain.spark.graph.{IntegrityCode, IntegrityViolation, WorkIdentityRow}

/**
 * Contracts of the export rows this stage defines itself.
 *
 * The rows built from a `core` record (nodes, edges, coauthor edges, researcher metrics) are
 * validated by that record's own `core` validator before the row is built. The ten datasets below
 * have no `core` record, so without these checks they would be the only tables in the run that
 * nothing verifies: a `PathEvidenceRow` with `status = FOUND`, `hopCount = 4` and an empty
 * researcher path, or a `DistanceEstimateRow` claiming eight sampled roots in a component of five,
 * would be written and loaded in Phase 7 as if it were evidence.
 *
 * Every check is a statement that must hold by construction, so a failure is a defect in this
 * stage, not bad input: the row is therefore kept out of the Parquet table and written to
 * `integrity-violations` as `OUTPUT_CONTRACT_VIOLATION` naming the fields that failed. Nothing is
 * dropped silently.
 *
 * The checks are deliberately relational (sizes agree with hop counts, a sample is not larger than
 * the population it was drawn from, a canonical pair is ordered) rather than null checks, which
 * would prove nothing.
 */
object RowContracts {

  private def require(condition: Boolean, problem: => String): Vector[String] =
    if (condition) Vector.empty else Vector(problem)

  private def nonBlank(field: String, value: String): Vector[String] =
    require(value.trim.nonEmpty, s"$field is blank")

  private def finite(field: String, value: Double): Vector[String] =
    require(!value.isNaN && !value.isInfinite, s"$field is not finite")

  private def nonNegative(field: String, value: Double): Vector[String] =
    finite(field, value) ++ require(value >= 0.0, s"$field is negative")

  private def window(startYear: Int, endYear: Int): Vector[String] =
    require(startYear <= endYear, s"window $startYear-$endYear has startYear > endYear")

  /** Provenance of a row: present, addressed to this run, and carrying real upstream record IDs. */
  private def provenance(runId: String, p: ProvRow): Vector[String] =
    nonBlank("provenance.runId", p.runId) ++
      require(p.runId == runId, "provenance.runId differs from the row's runId") ++
      require(p.sources.nonEmpty, "provenance.sources is empty") ++
      require(p.sourceRecordIds.nonEmpty, "provenance.sourceRecordIds is empty") ++
      require(
        p.sourceRecordIds.forall(_.trim.nonEmpty),
        "provenance.sourceRecordIds contains a blank identifier"
      ) ++
      nonBlank("provenance.producer", p.producer) ++
      nonBlank("provenance.producerVersion", p.producerVersion)

  private def schema(expected: String, actual: String): Vector[String] =
    require(actual == expected, s"schemaVersion '$actual' is not '$expected'")

  /** A group ID is `<prefix>:<representative>`; the representative must be the suffix. */
  private def groupId(field: String, id: String, representative: String): Vector[String] =
    nonBlank(field, id) ++ nonBlank(s"$field.representative", representative) ++
      require(
        id.endsWith(s":$representative"),
        s"$field '$id' does not end with its representative '$representative'"
      )

  /** Either the checked row, or the violation that keeps it out of the export. */
  private def result[A](
      stage: String,
      subjectType: String,
      subjectId: String,
      windowYears: Option[(Int, Int)],
      row: A,
      problems: Vector[String]
  ): Either[IntegrityViolation, A] =
    if (problems.isEmpty) Right(row)
    else
      Left(
        IntegrityViolation(
          stage,
          IntegrityCode.OutputContractViolation,
          subjectType,
          subjectId,
          problems.distinct.sorted.mkString(","),
          windowYears.map(_._1),
          windowYears.map(_._2)
        )
      )

  def component(stage: String, r: ComponentRow): Either[IntegrityViolation, ComponentRow] =
    result(
      stage,
      "graph-component",
      r.componentId,
      Some((r.windowStartYear, r.windowEndYear)),
      r,
      schema(RowSchemas.Component, r.schemaVersion) ++
        groupId("componentId", r.componentId, r.representativeResearcherId) ++
        require(r.size >= 1L, "a component holds at least one researcher") ++
        require(
          r.fractionOfResearchers > 0.0 && r.fractionOfResearchers <= 1.0,
          s"fractionOfResearchers ${r.fractionOfResearchers} is outside (0, 1]"
        ) ++
        require(r.iterations >= 0, "iterations is negative") ++
        nonBlank("algorithm", r.algorithm) ++
        nonBlank("metricVersion", r.metricVersion) ++
        window(r.windowStartYear, r.windowEndYear) ++
        provenance(r.runId, r.provenance)
    )

  def community(stage: String, r: CommunityRow): Either[IntegrityViolation, CommunityRow] =
    result(
      stage,
      "graph-community",
      r.communityId,
      Some((r.windowStartYear, r.windowEndYear)),
      r,
      schema(RowSchemas.Community, r.schemaVersion) ++
        groupId("communityId", r.communityId, r.representativeResearcherId) ++
        require(r.size >= 1L, "a community holds at least one researcher") ++
        require(r.internalEdges >= 0L, "internalEdges is negative") ++
        require(r.crossCommunityEdges >= 0L, "crossCommunityEdges is negative") ++
        require(
          r.distinctNeighbourCommunities <= r.crossCommunityEdges,
          s"${r.distinctNeighbourCommunities} neighbouring communities need at least as many " +
            s"crossing edges, but only ${r.crossCommunityEdges} are recorded"
        ) ++
        require(
          r.size > 1L || r.internalEdges == 0L,
          "a community of one researcher has no internal edge"
        ) ++
        nonBlank("algorithmName", r.algorithmName) ++
        nonBlank("algorithmVersion", r.algorithmVersion) ++
        require(r.algorithmParameters.nonEmpty, "algorithmParameters is empty") ++
        require(r.iterations >= 0, "iterations is negative") ++
        nonBlank("limitations", r.limitations) ++
        nonBlank("metricVersion", r.metricVersion) ++
        window(r.windowStartYear, r.windowEndYear) ++
        provenance(r.runId, r.provenance)
    )

  def communityEdge(
      stage: String,
      r: CommunityEdgeRow
  ): Either[IntegrityViolation, CommunityEdgeRow] =
    result(
      stage,
      "graph-community-edge",
      s"${r.communityA}|${r.communityB}",
      Some((r.windowStartYear, r.windowEndYear)),
      r,
      schema(RowSchemas.CommunityEdge, r.schemaVersion) ++
        nonBlank("communityA", r.communityA) ++
        nonBlank("communityB", r.communityB) ++
        require(
          IdOrdering.compare(r.communityA, r.communityB) < 0,
          s"community pair '${r.communityA}','${r.communityB}' is not in canonical order"
        ) ++
        require(r.edgeCount >= 1L, "a community edge aggregates at least one researcher edge") ++
        require(
          r.jointPublicationCount >= r.edgeCount,
          s"${r.edgeCount} crossing edges cannot have joint publication count " +
            s"${r.jointPublicationCount}"
        ) ++
        nonBlank("metricVersion", r.metricVersion) ++
        window(r.windowStartYear, r.windowEndYear) ++
        provenance(r.runId, r.provenance)
    )

  def bridge(stage: String, r: BridgeRow): Either[IntegrityViolation, BridgeRow] =
    result(
      stage,
      "graph-bridge",
      s"${r.researcherId}|${r.measureName}",
      Some((r.windowStartYear, r.windowEndYear)),
      r,
      schema(RowSchemas.Bridge, r.schemaVersion) ++
        nonBlank("researcherId", r.researcherId) ++
        nonBlank("measureName", r.measureName) ++
        nonBlank("measureVersion", r.measureVersion) ++
        nonNegative("score", r.score) ++
        nonNegative("rawScore", r.rawScore) ++
        r.distinctCommunitiesConnected.toVector.flatMap(n =>
          require(n >= 0L, "distinctCommunitiesConnected is negative")
        ) ++
        r.ownCommunityId.toVector.flatMap(id => nonBlank("ownCommunityId", id)) ++
        r.sampledSources.toVector.flatMap(n =>
          require(n >= 1, "sampledSources is set but not positive")
        ) ++
        r.maxDepth.toVector.flatMap(d => require(d >= 1, "maxDepth is set but not positive")) ++
        require(
          r.truncated.isEmpty == r.maxDepth.isEmpty,
          "truncated is meaningful exactly when a depth bound applies"
        ) ++
        require(r.parameters.nonEmpty, "parameters is empty") ++
        nonBlank("limitations", r.limitations) ++
        nonBlank("metricVersion", r.metricVersion) ++
        window(r.windowStartYear, r.windowEndYear) ++
        provenance(r.runId, r.provenance)
    )

  /** The statuses a path row may carry; `FOUND` is the only one with a materialized path. */
  def pathEvidence(
      stage: String,
      r: PathEvidenceRow,
      foundStatus: String,
      statuses: Set[String]
  ): Either[IntegrityViolation, PathEvidenceRow] = {
    val found = r.status == foundStatus
    val shape =
      if (found)
        require(r.hopCount >= 1, s"a found path has at least one hop, not ${r.hopCount}") ++
          require(
            r.researcherPath.size == r.hopCount + 1,
            s"${r.researcherPath.size} researchers on a path of ${r.hopCount} hops"
          ) ++
          require(
            r.edgeIds.size == r.hopCount,
            s"${r.edgeIds.size} hop edges on a path of ${r.hopCount} hops"
          ) ++
          require(
            r.jointPublicationCounts.size == r.hopCount,
            s"${r.jointPublicationCounts.size} hop weights on a path of ${r.hopCount} hops"
          ) ++
          require(
            r.jointPublicationCounts.forall(_ >= 1L),
            "every hop of a found path is supported by at least one joint publication"
          ) ++
          require(
            r.researcherPath.headOption.contains(r.sourceResearcherId),
            "the path does not start at its source researcher"
          ) ++
          require(
            r.researcherPath.lastOption.contains(r.targetResearcherId),
            "the path does not end at its target researcher"
          ) ++
          require(
            r.researcherPath.distinct.size == r.researcherPath.size,
            "a shortest path visits no researcher twice"
          ) ++
          require(
            r.hopCount <= r.maxDepth,
            s"a path of ${r.hopCount} hops exceeds the depth bound ${r.maxDepth}"
          )
      else
        require(
          r.hopCount == -1,
          s"a path with status ${r.status} must not claim ${r.hopCount} hops"
        ) ++
          require(
            r.researcherPath.isEmpty && r.edgeIds.isEmpty && r.jointPublicationCounts.isEmpty,
            s"a path with status ${r.status} carries no path, hop edges or hop weights"
          )
    result(
      stage,
      "graph-path-evidence",
      r.pathId,
      Some((r.windowStartYear, r.windowEndYear)),
      r,
      schema(RowSchemas.PathEvidence, r.schemaVersion) ++
        nonBlank("pathId", r.pathId) ++
        nonBlank("sourceResearcherId", r.sourceResearcherId) ++
        nonBlank("targetResearcherId", r.targetResearcherId) ++
        require(
          r.sourceResearcherId != r.targetResearcherId,
          "a path between a researcher and themselves is not evidence"
        ) ++
        require(statuses.contains(r.status), s"status '${r.status}' is not a declared status") ++
        require(r.maxDepth >= 1, "maxDepth is not positive") ++
        nonBlank("algorithm", r.algorithm) ++
        shape ++
        nonBlank("metricVersion", r.metricVersion) ++
        window(r.windowStartYear, r.windowEndYear) ++
        provenance(r.runId, r.provenance)
    )
  }

  def distanceEstimate(
      stage: String,
      r: DistanceEstimateRow
  ): Either[IntegrityViolation, DistanceEstimateRow] =
    result(
      stage,
      "graph-distance-estimate",
      r.componentId,
      Some((r.windowStartYear, r.windowEndYear)),
      r,
      schema(RowSchemas.DistanceEstimate, r.schemaVersion) ++
        nonBlank("componentId", r.componentId) ++
        require(r.componentSize >= 2L, "only a component of two or more is estimated") ++
        require(r.sampledRoots >= 1, "an estimate needs at least one sampled root") ++
        require(
          r.sampledRoots.toLong <= r.componentSize,
          s"${r.sampledRoots} sampled roots cannot come from a component of ${r.componentSize}"
        ) ++
        require(
          r.sampledRoots <= r.rootsRequestedPerComponent,
          s"${r.sampledRoots} sampled roots exceed the configured " +
            s"${r.rootsRequestedPerComponent} per component"
        ) ++
        require(r.reachedPairs >= 0L, "reachedPairs is negative") ++
        nonNegative("meanDistance", r.meanDistance) ++
        require(
          r.effectiveDiameterQuantile > 0.0 && r.effectiveDiameterQuantile <= 1.0,
          s"effectiveDiameterQuantile ${r.effectiveDiameterQuantile} is outside (0, 1]"
        ) ++
        require(r.effectiveDiameter >= 0, "effectiveDiameter is negative") ++
        require(
          r.effectiveDiameter <= r.maxObservedDistance,
          s"effective diameter ${r.effectiveDiameter} exceeds the largest observed distance " +
            s"${r.maxObservedDistance}"
        ) ++
        require(
          r.maxObservedDistance <= r.maxDepth,
          s"observed distance ${r.maxObservedDistance} exceeds the depth bound ${r.maxDepth}"
        ) ++
        require(
          r.reachedPairs > 0L || (r.meanDistance == 0.0 && r.maxObservedDistance == 0),
          "a component with no reached pair has no distance to report"
        ) ++
        nonBlank("method", r.method) ++
        nonBlank("limitations", r.limitations) ++
        nonBlank("metricVersion", r.metricVersion) ++
        window(r.windowStartYear, r.windowEndYear) ++
        provenance(r.runId, r.provenance)
    )

  def temporalChange(
      stage: String,
      r: TemporalChangeRow
  ): Either[IntegrityViolation, TemporalChangeRow] =
    result(
      stage,
      "graph-temporal-change",
      r.researcherId,
      Some((r.fromWindowStartYear, r.toWindowEndYear)),
      r,
      schema(RowSchemas.TemporalChange, r.schemaVersion) ++
        nonBlank("researcherId", r.researcherId) ++
        window(r.fromWindowStartYear, r.fromWindowEndYear) ++
        window(r.toWindowStartYear, r.toWindowEndYear) ++
        require(
          r.windowsOverlap == (r.fromWindowEndYear >= r.toWindowStartYear),
          "windowsOverlap disagrees with the two windows"
        ) ++
        require(
          r.windowLengthsEqual ==
            ((r.fromWindowEndYear - r.fromWindowStartYear) ==
              (r.toWindowEndYear - r.toWindowStartYear)),
          "windowLengthsEqual disagrees with the two windows"
        ) ++
        require(
          r.comparable ==
            (r.windowLengthsEqual && !r.windowsOverlap && r.presentInFromWindow &&
              r.presentInToWindow),
          "comparable is not the conjunction of its stated conditions"
        ) ++
        nonBlank("inclusionNote", r.inclusionNote) ++
        require(
          r.presentInFromWindow || r.presentInToWindow,
          "a change row names a researcher present in neither window"
        ) ++
        finite("averageCoauthorsPerPaperDelta", r.averageCoauthorsPerPaperDelta) ++
        finite("weightedDegreeDelta", r.weightedDegreeDelta) ++
        r.bridgeScoreDelta.toVector.flatMap(d => finite("bridgeScoreDelta", d)) ++
        nonBlank("metricVersion", r.metricVersion) ++
        provenance(r.runId, r.provenance)
    )

  def supportingWork(
      stage: String,
      r: SupportingWorkRow
  ): Either[IntegrityViolation, SupportingWorkRow] =
    result(
      stage,
      "supporting-work",
      s"${r.edgeId}|${r.workId}",
      Some((r.windowStartYear, r.windowEndYear)),
      r,
      schema(RowSchemas.SupportingWork, r.schemaVersion) ++
        nonBlank("edgeId", r.edgeId) ++
        nonBlank("workId", r.workId) ++
        nonBlank("researcherA", r.researcherA) ++
        nonBlank("researcherB", r.researcherB) ++
        require(
          IdOrdering.compare(r.researcherA, r.researcherB) < 0,
          s"pair '${r.researcherA}','${r.researcherB}' is not in canonical order"
        ) ++
        window(r.windowStartYear, r.windowEndYear) ++
        require(
          r.year >= r.windowStartYear && r.year <= r.windowEndYear,
          s"supporting year ${r.year} lies outside the window " +
            s"${r.windowStartYear}-${r.windowEndYear}"
        ) ++
        provenance(r.runId, r.provenance)
    )

  def edgeMeasureExclusion(
      stage: String,
      r: EdgeMeasureExclusionRow
  ): Either[IntegrityViolation, EdgeMeasureExclusionRow] = {
    val member = r.scope == EdgeMeasureExclusionRow.Member
    val ids = r.unexpandedWorkIds.toVector
    result(
      stage,
      "edge-measure-exclusion",
      r.researcherId,
      Some((r.windowStartYear, r.windowEndYear)),
      r,
      schema(RowSchemas.EdgeMeasureExclusion, r.schemaVersion) ++
        nonBlank("researcherId", r.researcherId) ++
        require(
          member || r.scope == EdgeMeasureExclusionRow.Component,
          s"scope '${r.scope}' is neither MEMBER nor COMPONENT"
        ) ++
        require(
          r.incompleteMeasures.toVector == EdgeMeasureExclusionRow.incompleteMeasuresOf(r.scope),
          s"incompleteMeasures ${r.incompleteMeasures.mkString(",")} do not match scope ${r.scope}"
        ) ++
        require(r.unexpandedWorkCount >= 0L, "unexpandedWorkCount is negative") ++
        require(
          r.unexpandedCoauthorOccurrences >= 0L,
          "unexpandedCoauthorOccurrences is negative"
        ) ++
        // MEMBER exactly when the researcher shares an unexpanded work with another researcher.
        require(
          member == (r.unexpandedCoauthorOccurrences > 0L),
          "scope MEMBER must hold exactly when unexpandedCoauthorOccurrences > 0"
        ) ++
        require(
          r.unexpandedWorkCount == 0L || ids.nonEmpty,
          "unexpanded works are counted but none is listed as evidence"
        ) ++
        require(
          ids.size.toLong <= r.unexpandedWorkCount,
          s"${ids.size} unexpanded work IDs listed for ${r.unexpandedWorkCount} works"
        ) ++
        require(ids == IdOrdering.canonicalSet(ids), "unexpandedWorkIds is not a canonical set") ++
        require(
          r.pairExpansionLimit.isDefined == (r.unexpandedWorkCount > 0L),
          "pairExpansionLimit is set exactly when the researcher is on an unexpanded work"
        ) ++
        require(r.pairExpansionLimit.forall(_ >= 1), "pairExpansionLimit must be >= 1") ++
        nonBlank("componentId", r.componentId) ++
        require(
          r.componentMembersOnUnexpandedWorks >= 1L,
          "an incomplete component holds at least one MEMBER researcher"
        ) ++
        nonBlank("metricVersion", r.metricVersion) ++
        nonBlank("graphPolicyVersion", r.graphPolicyVersion) ++
        nonBlank("limitations", r.limitations) ++
        window(r.windowStartYear, r.windowEndYear) ++
        provenance(r.runId, r.provenance)
    )
  }

  def workIdentity(
      stage: String,
      schemaVersion: String,
      r: WorkIdentityRow
  ): Either[IntegrityViolation, WorkIdentityRow] =
    result(
      stage,
      "work-identity",
      r.workId,
      None,
      r,
      schema(schemaVersion, r.schemaVersion) ++
        nonBlank("workId", r.workId) ++
        nonBlank("canonicalWorkId", r.canonicalWorkId) ++
        require(r.groupSize >= 2L, "a published work-identity group holds at least two works") ++
        require(
          r.isCanonical == (r.workId == r.canonicalWorkId),
          "isCanonical disagrees with the canonical work ID"
        ) ++
        require(
          IdOrdering.compare(r.canonicalWorkId, r.workId) <= 0,
          s"canonical work '${r.canonicalWorkId}' is not the smallest ID of the group"
        ) ++
        nonBlank("entityResolutionPolicyVersion", r.entityResolutionPolicyVersion) ++
        nonBlank("entityResolutionRunId", r.entityResolutionRunId) ++
        provenance(r.runId, r.provenance)
    )
}

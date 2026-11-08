package scholarchain.spark.exports

import scholarchain.spark.analytics.PathEvidence
import scholarchain.spark.graph.WorkIdentityRow

/**
 * Contracts of the ten exported datasets that have no `core` record.
 *
 * Each test states a row that must be refused and names the invariant it breaks, so the checks are
 * relational rather than null checks: a sample larger than the component it was drawn from, a
 * "found" path with no path, a canonical pair in the wrong order, a supporting year outside its
 * window, provenance addressed to another run.
 */
class RowContractSuite extends munit.FunSuite {
  private val runId = "run-" + "a" * 64
  private val stage = "test-stage"

  private val prov = ProvRow(
    sources = Seq("dblp/2026-10-03"),
    sourceRecordIds = Seq("conf/fix/W1"),
    runId = runId,
    producer = "spark.test",
    producerVersion = "graph-metrics-v1",
    contentHash = None
  )

  private def problems[A](result: Either[scholarchain.spark.graph.IntegrityViolation, A]): String =
    result.swap.map(_.detail).getOrElse("")

  private val component = ComponentRow(
    RowSchemas.Component,
    "component:researcher:r1",
    "researcher:r1",
    7L,
    isLargest = true,
    7.0 / 8.0,
    "graph-metrics-v1",
    "min-label-propagation-v1",
    4,
    converged = true,
    runId,
    prov,
    1936,
    2026
  )

  test("a component row must be identified by its own representative and hold someone") {
    assert(RowContracts.component(stage, component).isRight)
    assert(
      problems(RowContracts.component(stage, component.copy(size = 0L)))
        .contains("at least one researcher")
    )
    assert(
      problems(RowContracts.component(stage, component.copy(componentId = "component:other")))
        .contains("does not end with its representative")
    )
    assert(
      problems(RowContracts.component(stage, component.copy(fractionOfResearchers = 1.5)))
        .contains("outside (0, 1]")
    )
    val wrongRun = component.copy(provenance = prov.copy(runId = "run-" + "b" * 64))
    assert(problems(RowContracts.component(stage, wrongRun)).contains("provenance.runId differs"))
    val noEvidence = component.copy(provenance = prov.copy(sourceRecordIds = Seq.empty))
    assert(
      problems(RowContracts.component(stage, noEvidence))
        .contains("provenance.sourceRecordIds is empty")
    )
  }

  private val community = CommunityRow(
    RowSchemas.Community,
    "community:researcher:r1",
    "researcher:r1",
    3L,
    internalEdges = 3L,
    crossCommunityEdges = 1L,
    distinctNeighbourCommunities = 1L,
    "label-propagation",
    "community-label-propagation-v1",
    Map("maxIterations" -> "10"),
    4,
    converged = true,
    "limitations",
    "graph-metrics-v1",
    runId,
    prov,
    1936,
    2026
  )

  test("a community cannot touch more communities than it has crossing edges") {
    assert(RowContracts.community(stage, community).isRight)
    assert(
      problems(RowContracts.community(stage, community.copy(distinctNeighbourCommunities = 2L)))
        .contains("crossing edges")
    )
    assert(
      problems(RowContracts.community(stage, community.copy(size = 1L)))
        .contains("no internal edge")
    )
    assert(
      problems(RowContracts.community(stage, community.copy(algorithmParameters = Map.empty)))
        .contains("algorithmParameters is empty")
    )
  }

  private val communityEdge = CommunityEdgeRow(
    RowSchemas.CommunityEdge,
    "community:researcher:a",
    "community:researcher:b",
    2L,
    3L,
    "graph-metrics-v1",
    runId,
    prov,
    1936,
    2026
  )

  test("a community edge is canonical and weighs at least one publication per edge") {
    assert(RowContracts.communityEdge(stage, communityEdge).isRight)
    val reversed = communityEdge.copy(
      communityA = communityEdge.communityB,
      communityB = communityEdge.communityA
    )
    assert(problems(RowContracts.communityEdge(stage, reversed)).contains("canonical order"))
    assert(
      problems(RowContracts.communityEdge(stage, communityEdge.copy(jointPublicationCount = 1L)))
        .contains("crossing edges cannot have joint publication count")
    )
  }

  private val bridge = BridgeRow(
    RowSchemas.Bridge,
    "researcher:r1",
    "cross-community-degree",
    "cross-community-degree-v1",
    2.0,
    3.0,
    Some(2L),
    Some("community:researcher:r1"),
    None,
    None,
    None,
    isSelectedMeasure = true,
    Map("hops" -> "1"),
    "limitations",
    "graph-metrics-v1",
    runId,
    prov,
    1936,
    2026
  )

  test("a bridge row keeps truncation and the depth bound together, and scores finite") {
    assert(RowContracts.bridge(stage, bridge).isRight)
    assert(
      RowContracts
        .bridge(
          stage,
          bridge.copy(sampledSources = Some(8), maxDepth = Some(6), truncated = Some(false))
        )
        .isRight
    )
    assert(
      problems(RowContracts.bridge(stage, bridge.copy(truncated = Some(false))))
        .contains("truncated is meaningful exactly when a depth bound applies")
    )
    assert(
      problems(RowContracts.bridge(stage, bridge.copy(score = Double.NaN)))
        .contains("score is not finite")
    )
    assert(
      problems(RowContracts.bridge(stage, bridge.copy(sampledSources = Some(0))))
        .contains("sampledSources is set but not positive")
    )
  }

  private val found = PathEvidenceRow(
    RowSchemas.PathEvidence,
    "path:1936-2026:researcher:a->researcher:c#0",
    "researcher:a",
    "researcher:c",
    2,
    Seq("researcher:a", "researcher:b", "researcher:c"),
    Seq("edge:1", "edge:2"),
    Seq(3L, 1L),
    "bounded-multi-source-bfs-v1",
    6,
    PathEvidence.StatusFound,
    "graph-metrics-v1",
    runId,
    prov,
    1936,
    2026
  )

  test("a found path carries exactly its hops, its edges and its weights") {
    assert(
      RowContracts.pathEvidence(stage, found, PathEvidence.StatusFound, PathEvidence.Statuses)
        .isRight
    )
    def check(row: PathEvidenceRow) = problems(
      RowContracts.pathEvidence(stage, row, PathEvidence.StatusFound, PathEvidence.Statuses)
    )
    assert(check(found.copy(researcherPath = Seq.empty)).contains("researchers on a path"))
    assert(check(found.copy(edgeIds = Seq("edge:1"))).contains("hop edges on a path"))
    assert(check(found.copy(jointPublicationCounts = Seq(0L, 1L))).contains("joint publication"))
    assert(check(found.copy(hopCount = 7)).contains("exceeds the depth bound"))
    assert(
      check(found.copy(researcherPath = Seq("researcher:a", "researcher:b", "researcher:z")))
        .contains("does not end at its target")
    )
    assert(
      check(found.copy(researcherPath = Seq("researcher:a", "researcher:a", "researcher:c")))
        .contains("visits no researcher twice")
    )
    assert(check(found.copy(status = "GUESSED")).contains("not a declared status"))
  }

  test("a path that was not found claims no path at all") {
    val missing = found.copy(
      hopCount = -1,
      researcherPath = Seq.empty,
      edgeIds = Seq.empty,
      jointPublicationCounts = Seq.empty,
      status = PathEvidence.StatusBeyondDepth
    )
    assert(
      RowContracts.pathEvidence(stage, missing, PathEvidence.StatusFound, PathEvidence.Statuses)
        .isRight
    )
    val fabricated = missing.copy(researcherPath = Seq("researcher:a", "researcher:c"))
    assert(
      problems(
        RowContracts
          .pathEvidence(stage, fabricated, PathEvidence.StatusFound, PathEvidence.Statuses)
      ).contains("carries no path")
    )
    val claimed = missing.copy(hopCount = 3)
    assert(
      problems(
        RowContracts.pathEvidence(stage, claimed, PathEvidence.StatusFound, PathEvidence.Statuses)
      ).contains("must not claim 3 hops")
    )
  }

  private val estimate = DistanceEstimateRow(
    RowSchemas.DistanceEstimate,
    "component:researcher:a",
    5L,
    5,
    8,
    20261027L,
    20L,
    2.0,
    0.9,
    3,
    4,
    6,
    truncated = false,
    "bounded-multi-source-bfs-v1",
    "limitations",
    "graph-metrics-v1",
    runId,
    prov,
    1936,
    2026
  )

  test("a distance estimate cannot have drawn more roots than its component holds") {
    assert(RowContracts.distanceEstimate(stage, estimate).isRight)
    // The defect of the first implementation: the configured 8 roots recorded for a component of 5.
    assert(
      problems(RowContracts.distanceEstimate(stage, estimate.copy(sampledRoots = 8)))
        .contains("sampled roots cannot come from a component of 5")
    )
    assert(
      problems(RowContracts.distanceEstimate(stage, estimate.copy(sampledRoots = 0)))
        .contains("at least one sampled root")
    )
    assert(
      problems(
        RowContracts.distanceEstimate(
          stage,
          estimate.copy(sampledRoots = 9, rootsRequestedPerComponent = 8, componentSize = 20L)
        )
      ).contains("exceed the configured")
    )
    assert(
      problems(RowContracts.distanceEstimate(stage, estimate.copy(effectiveDiameter = 5)))
        .contains("exceeds the largest observed distance")
    )
    assert(
      problems(RowContracts.distanceEstimate(stage, estimate.copy(maxObservedDistance = 7)))
        .contains("exceeds the depth bound")
    )
    assert(
      problems(RowContracts.distanceEstimate(stage, estimate.copy(reachedPairs = 0L)))
        .contains("no reached pair")
    )
    assert(
      problems(RowContracts.distanceEstimate(stage, estimate.copy(componentSize = 1L)))
        .contains("two or more")
    )
  }

  private val change = TemporalChangeRow(
    RowSchemas.TemporalChange,
    "researcher:r1",
    2003,
    2014,
    2015,
    2026,
    windowsOverlap = false,
    windowLengthsEqual = true,
    comparable = true,
    "note",
    1L,
    1L,
    0.5,
    1L,
    1.0,
    Some(1),
    Some(0.25),
    componentChanged = false,
    communityChanged = false,
    presentInFromWindow = true,
    presentInToWindow = true,
    "graph-metrics-v1",
    runId,
    prov
  )

  test("comparability of a temporal change is the conjunction of its stated conditions") {
    assert(RowContracts.temporalChange(stage, change).isRight)
    assert(
      problems(RowContracts.temporalChange(stage, change.copy(presentInToWindow = false)))
        .contains("comparable is not the conjunction")
    )
    assert(
      problems(RowContracts.temporalChange(stage, change.copy(windowsOverlap = true)))
        .contains("windowsOverlap disagrees")
    )
    assert(
      problems(
        RowContracts.temporalChange(
          stage,
          change.copy(
            presentInFromWindow = false,
            presentInToWindow = false,
            comparable = false
          )
        )
      ).contains("present in neither window")
    )
  }

  private val supporting = SupportingWorkRow(
    RowSchemas.SupportingWork,
    "coauthor-edge:1",
    "researcher:a",
    "researcher:b",
    "dblp:conf/fix/W1",
    2016,
    runId,
    prov,
    2015,
    2026
  )

  test("a supporting work lies inside the window of the edge it supports") {
    assert(RowContracts.supportingWork(stage, supporting).isRight)
    assert(
      problems(RowContracts.supportingWork(stage, supporting.copy(year = 2008)))
        .contains("lies outside the window")
    )
    val reversed =
      supporting.copy(researcherA = "researcher:b", researcherB = "researcher:a")
    assert(problems(RowContracts.supportingWork(stage, reversed)).contains("canonical order"))
  }

  private val workLink = WorkIdentityRow(
    "work-identity-v1",
    "dblp:conf/fix/W2",
    "dblp:conf/fix/W1",
    2L,
    isCanonical = false,
    "er-policy-v2",
    "run-" + "c" * 64,
    runId,
    prov
  )

  test("a work-identity row agrees with its own canonical work") {
    assert(RowContracts.workIdentity(stage, "work-identity-v1", workLink).isRight)
    assert(
      problems(RowContracts.workIdentity(
        stage,
        "work-identity-v1",
        workLink.copy(isCanonical = true)
      ))
        .contains("isCanonical disagrees")
    )
    assert(
      problems(RowContracts.workIdentity(stage, "work-identity-v1", workLink.copy(groupSize = 1L)))
        .contains("at least two works")
    )
    val notSmallest = workLink.copy(
      workId = "dblp:conf/fix/W1",
      canonicalWorkId = "dblp:conf/fix/W2",
      isCanonical = false
    )
    assert(
      problems(RowContracts.workIdentity(stage, "work-identity-v1", notSmallest))
        .contains("is not the smallest ID of the group")
    )
    assert(
      problems(RowContracts.workIdentity(stage, "work-identity-v2", workLink))
        .contains("is not 'work-identity-v2'")
    )
  }

  private val member = EdgeMeasureExclusionRow(
    RowSchemas.EdgeMeasureExclusion,
    "researcher:r1",
    EdgeMeasureExclusionRow.Member,
    EdgeMeasureExclusionRow.incompleteMeasuresOf(EdgeMeasureExclusionRow.Member),
    2L,
    Seq("dblp:conf/big/W1", "dblp:conf/big/W2"),
    200L,
    Some(100),
    "component:researcher:r1",
    1L,
    "graph-metrics-v1",
    "coauthor-graph-v2",
    EdgeMeasureExclusionRow.Limitations,
    runId,
    prov,
    2015,
    2026
  )
  private val componentOnly = member.copy(
    researcherId = "researcher:r2",
    scope = EdgeMeasureExclusionRow.Component,
    incompleteMeasures =
      EdgeMeasureExclusionRow.incompleteMeasuresOf(EdgeMeasureExclusionRow.Component),
    unexpandedWorkCount = 0L,
    unexpandedWorkIds = Seq.empty,
    unexpandedCoauthorOccurrences = 0L,
    pairExpansionLimit = None
  )

  test("an edge-measure exclusion row's scope agrees with what the researcher lost") {
    assert(RowContracts.edgeMeasureExclusion(stage, member).isRight)
    assert(RowContracts.edgeMeasureExclusion(stage, componentOnly).isRight)
    assertEquals(
      componentOnly.incompleteMeasures,
      Seq("componentId", "componentSize", "communityId", "coreness", "bridgeScore"),
      "a COMPONENT row never marks the degree measures"
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(
        stage,
        member.copy(unexpandedCoauthorOccurrences = 0L)
      ))
        .contains("scope MEMBER must hold exactly when")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(
        stage,
        componentOnly.copy(unexpandedCoauthorOccurrences = 5L)
      )).contains("scope MEMBER must hold exactly when")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(
        stage,
        member.copy(incompleteMeasures = componentOnly.incompleteMeasures)
      )).contains("do not match scope")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(stage, member.copy(unexpandedWorkIds = Seq.empty)))
        .contains("none is listed as evidence")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(
        stage,
        member.copy(unexpandedWorkIds = member.unexpandedWorkIds.reverse)
      )).contains("not a canonical set")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(stage, member.copy(unexpandedWorkCount = 1L)))
        .contains("2 unexpanded work IDs listed for 1 works")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(stage, member.copy(pairExpansionLimit = None)))
        .contains("pairExpansionLimit is set exactly when")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(
        stage,
        member.copy(componentMembersOnUnexpandedWorks = 0L)
      )).contains("at least one MEMBER")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(stage, member.copy(scope = "PARTIAL")))
        .contains("neither MEMBER nor COMPONENT")
    )
    assert(
      problems(RowContracts.edgeMeasureExclusion(stage, member.copy(runId = "run-" + "b" * 64)))
        .contains("provenance.runId differs")
    )
  }
}

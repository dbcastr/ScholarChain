package scholarchain.core

import scholarchain.core.ids.*
import scholarchain.core.model.*

/**
 * Valid records built from synthetic identifiers only: DOI prefix 10.5555 (Crossref test prefix),
 * synthetic ORCID iDs 0000-0000-0000-001X / -0028 / -0036, and the dataset-engineer's synthetic
 * dblp sample keys. No real person's identifier appears here.
 */
object Fixtures {
  def right[A](e: Either[String, A]): A = e.fold(m => throw new AssertionError(m), identity)

  val OrcidA = "0000-0000-0000-001X"
  val OrcidB = "0000-0000-0000-0028"
  val OrcidC = "0000-0000-0000-0036"
  val OrcidInvalid = "0000-0000-0000-0045"

  val ResearcherA: String = "orcid:" + OrcidA
  val ResearcherB: String = "orcid:" + OrcidB
  val ResearcherC: String = "orcid:" + OrcidC

  val DblpKey1 = "journals/scholarchain-synthetic/VarnquistQO21"
  val Doi1 = "10.5555/scholarchain-synthetic.0001"
  val WorkId1: String = "doi:" + Doi1
  val Doi2 = "10.5555/scholarchain-synthetic.0002"
  val WorkId2: String = "doi:" + Doi2

  val CodeSha = "0123456789abcdef0123456789abcdef01234567"
  val Manifest: RunManifest = right(
    RunManifest.create(
      "hadoop.dblp-extract",
      CodeSha,
      ContentHash.ofText("config"),
      Vector(
        SourceSnapshot(SourceType.OpenAlex, "2026-10-14"),
        SourceSnapshot(SourceType.Dblp, "2026-10-03")
      ),
      Vector.empty,
      Map("partitions" -> "64", "maxTeamSize" -> "500"),
      1
    )
  )
  val Run: String = Manifest.runId

  val DblpProvenance: Provenance = Provenance(
    sources = Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")),
    sourceRecordIds = Vector(DblpKey1),
    runId = Run,
    producer = "hadoop.dblp-extract",
    producerVersion = "dblp-extract-v1",
    contentHash = Some(ContentHash.ofText("<article key=\"" + DblpKey1 + "\"/>"))
  )

  val GraphProvenance: Provenance = Provenance(
    sources = Vector(
      SourceSnapshot(SourceType.Dblp, "2026-10-03"),
      SourceSnapshot(SourceType.OpenAlex, "2026-10-14")
    ),
    sourceRecordIds = Vector(WorkId1, WorkId2),
    runId = Run,
    producer = "spark.coauthor-graph",
    producerVersion = "coauthor-graph-v2",
    contentHash = None
  )

  def mention(position: Int, raw: String, norm: String, orcid: Option[String]): AuthorMention =
    AuthorMention(
      schemaVersion = AuthorMention.SchemaVersion,
      mentionId = right(AuthorMentionId.of(SourceType.Dblp, DblpKey1, position)),
      workId = WorkId1,
      source = SourceType.Dblp,
      sourceRecordId = DblpKey1,
      position = position,
      rawName = raw,
      normalizedName = norm,
      orcid = orcid,
      openAlexAuthorId = None,
      rawAffiliations = Vector.empty,
      institutionIds = Vector.empty,
      provenance = DblpProvenance
    )

  val Mention1: AuthorMention = mention(1, "Ilsa Varnquist 0001", "ilsa varnquist", Some(OrcidA))
  val Mention2: AuthorMention = mention(2, "Tomasz Qüellen", "tomasz quellen", None)
  val Mention3: AuthorMention =
    mention(3, "Adaeze Okonkwo-Lind", "adaeze okonkwo-lind", Some(OrcidB))

  val Work: WorkRecord = WorkRecord(
    schemaVersion = WorkRecord.SchemaVersion,
    workId = WorkId1,
    source = SourceType.Dblp,
    sourceRecordId = DblpKey1,
    recordType = Some("article"),
    title = "Bounded Coauthor Graphs for Temporal Collaboration Analysis.",
    normalizedTitle = "bounded coauthor graphs for temporal collaboration analysis",
    year = Some(2021),
    venueId = None,
    venueName = Some("ScholarChain Synth. J."),
    doi = Some(Doi1),
    dblpKey = Some(DblpKey1),
    openAlexWorkId = None,
    omid = None,
    authors = Vector(Mention1, Mention2, Mention3),
    topicIds = Vector.empty,
    abstractTextRef = None,
    provenance = DblpProvenance
  )

  val Researcher: CanonicalResearcher = CanonicalResearcher(
    schemaVersion = CanonicalResearcher.SchemaVersion,
    researcherId = ResearcherA,
    displayName = "Ilsa Varnquist",
    orcid = Some(OrcidA),
    openAlexAuthorIds = Vector.empty,
    nameVariants = Vector("Ilsa Varnquist 0001"),
    institutionIds = Vector.empty,
    mentionCount = 2,
    resolutionPolicyVersion = "er-v1",
    provenance = DblpProvenance
  )

  val Authorship: AuthorshipRecord = AuthorshipRecord(
    schemaVersion = AuthorshipRecord.SchemaVersion,
    workId = WorkId1,
    mentionId = Mention1.mentionId,
    researcherId = Some(ResearcherA),
    position = 1,
    year = Some(2021),
    resolutionConfidence = Some(1.0),
    provenance = DblpProvenance
  )

  val Team: PublicationTeam = PublicationTeam(
    schemaVersion = PublicationTeam.SchemaVersion,
    workId = WorkId1,
    year = Some(2021),
    mentionIds = Vector(Mention1.mentionId, Mention2.mentionId, Mention3.mentionId),
    teamSize = 3,
    provenance = DblpProvenance
  )

  val PairCandidate: CoauthorPairCandidate = CoauthorPairCandidate(
    schemaVersion = CoauthorPairCandidate.SchemaVersion,
    workId = WorkId1,
    year = Some(2021),
    mentionIdA = Mention1.mentionId,
    positionA = 1,
    mentionIdB = Mention3.mentionId,
    positionB = 3,
    teamSize = 3,
    provenance = DblpProvenance
  )

  val EdgeId: String =
    right(CoauthorEdgeId.of(ResearcherA, ResearcherB, 2015, 2026, "coauthor-graph-v2"))

  val Edge: CoauthorEdge = CoauthorEdge(
    schemaVersion = CoauthorEdge.SchemaVersion,
    edgeId = EdgeId,
    researcherA = ResearcherA,
    researcherB = ResearcherB,
    windowStartYear = 2015,
    windowEndYear = 2026,
    policyVersion = "coauthor-graph-v2",
    jointPublicationCount = 2,
    firstCollaborationYear = 2021,
    lastCollaborationYear = 2022,
    representativeWorkIds = Vector(WorkId1, WorkId2),
    supportingWorkIdsRef = None,
    provenance = GraphProvenance
  )

  val Metrics: ResearcherMetrics = ResearcherMetrics(
    schemaVersion = ResearcherMetrics.SchemaVersion,
    researcherId = ResearcherA,
    windowStartYear = 2015,
    windowEndYear = 2026,
    metricVersion = "collaboration-metrics-v1",
    publicationCount = 4,
    distinctCoauthorCount = 3,
    totalCoauthorOccurrences = 6,
    averageCoauthorsPerPaper = 1.5,
    maximumCoauthorsOnOnePaper = 2,
    maximumTeamWorkIds = Vector(WorkId1),
    weightedDegree = 6.0,
    componentId = "cc-1",
    componentSize = 4,
    communityId = Some("community-17"),
    bridgeMetricName = Some("approxBetweenness"),
    bridgeScore = Some(0.25),
    coreness = Some(2),
    unexpandedTeamWorkCount = 0,
    unexpandedTeamWorkIds = Vector.empty,
    unexpandedCoauthorOccurrences = 0,
    pairExpansionLimit = None,
    degreeMeasuresComplete = true,
    structuralMeasuresComplete = true,
    provenance = GraphProvenance
  )

  /**
   * A MEMBER researcher: one of the four works has 101 resolved authors, above the pair-expansion
   * limit 100, so its 100 coauthor occurrences are in the team measures but not in the graph.
   * weightedDegree 6 + 100 omitted == totalCoauthorOccurrences 106 (holds here, not required).
   */
  val IncompleteMetrics: ResearcherMetrics = Metrics.copy(
    totalCoauthorOccurrences = 106,
    averageCoauthorsPerPaper = 26.5,
    maximumCoauthorsOnOnePaper = 100,
    maximumTeamWorkIds = Vector(WorkId2),
    unexpandedTeamWorkCount = 1,
    unexpandedTeamWorkIds = Vector(WorkId2),
    unexpandedCoauthorOccurrences = 100,
    pairExpansionLimit = Some(100),
    degreeMeasuresComplete = false,
    structuralMeasuresComplete = false
  )

  /**
   * A COMPONENT researcher: no unexpanded work of its own, but its component holds a MEMBER, so
   * only the structural measures are incomplete.
   */
  val ComponentIncompleteMetrics: ResearcherMetrics =
    Metrics.copy(structuralMeasuresComplete = false)

  val VenueRecord: Venue = Venue(
    schemaVersion = Venue.SchemaVersion,
    venueId = "openalex:S1",
    name = "ScholarChain Synth. J.",
    venueType = Some("journal"),
    issns = Vector.empty,
    provenance = GraphProvenance
  )

  val InstitutionRecord: Institution = Institution(
    schemaVersion = Institution.SchemaVersion,
    institutionId = "ror:0abcdef12",
    name = "Synthetic Institute of Collaboration",
    rorId = Some("0abcdef12"),
    countryCode = Some("NL"),
    provenance = GraphProvenance
  )

  val TopicRecord: Topic = Topic(
    schemaVersion = Topic.SchemaVersion,
    topicId = "openalex:T1",
    name = "Distributed Systems",
    description = None,
    provenance = GraphProvenance
  )

  val Decision: MatchDecision = MatchDecision(
    schemaVersion = MatchDecision.SchemaVersion,
    entityKind = MatchEntityKind.Researcher,
    sourceId = Mention2.mentionId,
    targetId = "sc-researcher:er-v1:" + ("ab" * 32),
    features = Map("nameSimilarity" -> 0.92, "coauthorOverlap" -> 0.5, "yearDistance" -> 1.0),
    rulesFired = Vector("BLOCK_NAME_INITIALS", "COAUTHOR_OVERLAP"),
    decision = MatchOutcome.Unresolved,
    confidence = 0.71,
    reasonCodes = Vector("NO_EXACT_IDENTIFIER", "AMBIGUOUS_NAME"),
    policyVersion = "er-v1",
    modelVersion = None,
    promptVersion = None,
    decidedAt = "2026-10-21T12:00:00Z",
    runId = Run,
    provenance = DblpProvenance
  )

  val Node: GraphNode = GraphNode(
    schemaVersion = GraphNode.SchemaVersion,
    nodeId = ResearcherA,
    nodeType = GraphNodeType.Researcher,
    properties = Map("displayName" -> "Ilsa Varnquist"),
    provenance = GraphProvenance
  )

  val CoauthorGraphEdge: GraphEdge = {
    val evidence = Vector(EdgeId)
    GraphEdge(
      schemaVersion = GraphEdge.SchemaVersion,
      edgeId = right(
        GraphEdgeId.of(GraphEdgeType.CoauthoredWith, ResearcherA, ResearcherB, "graph-v1", evidence)
      ),
      edgeType = GraphEdgeType.CoauthoredWith,
      fromId = ResearcherA,
      toId = ResearcherB,
      policyVersion = "graph-v1",
      sourceEvidence = evidence,
      properties = Map(
        "windowStartYear" -> "2015",
        "windowEndYear" -> "2026",
        "jointPublicationCount" -> "2",
        "firstCollaborationYear" -> "2021",
        "lastCollaborationYear" -> "2022"
      ),
      provenance = GraphProvenance
    )
  }

  val MetricEvidence: EvidenceItem = {
    val ref = right(Metrics.metricRecordId)
    EvidenceItem(
      schemaVersion = EvidenceItem.SchemaVersion,
      evidenceId = right(EvidenceId.of(EvidenceType.MetricRecord, ref, Run)),
      evidenceType = EvidenceType.MetricRecord,
      referenceId = ref,
      researcherIds = Vector(ResearcherA),
      workId = None,
      sourceUri =
        "s3://example-graph-bucket/metrics/type=researcher_collaboration/window=2015-2026/",
      chunkId = None,
      graphPath = None,
      window = Some(TimeWindow(2015, 2026)),
      score = None,
      text = Some("distinctCoauthorCount=3 in 2015-2026"),
      provenance = GraphProvenance
    )
  }

  val ProfileText = "Example profile text."
  val ProfileChunkId: String = right(
    ChunkId.of(
      ResearcherA,
      "2026-10-14",
      "researcher-profile",
      Some(0),
      ContentHash.ofText(ProfileText)
    )
  )

  val ProfileEvidence: EvidenceItem = EvidenceItem(
    schemaVersion = EvidenceItem.SchemaVersion,
    evidenceId = right(EvidenceId.of(EvidenceType.ResearcherProfile, ProfileChunkId, Run)),
    evidenceType = EvidenceType.ResearcherProfile,
    referenceId = ProfileChunkId,
    researcherIds = Vector(ResearcherA),
    workId = None,
    sourceUri = "s3://example-rag-bucket/profiles/researcher/0000-0000-0000-001X.json",
    chunkId = Some(ProfileChunkId),
    graphPath = None,
    window = Some(TimeWindow(2015, 2026)),
    score = Some(0.842),
    text = Some(ProfileText),
    provenance = GraphProvenance.copy(contentHash = Some(ContentHash.ofText(ProfileText)))
  )

  val QueryId1 = "qry-example-1"

  val Bundle: EvidenceBundle = EvidenceBundle(
    schemaVersion = EvidenceBundle.SchemaVersion,
    bundleId = right(
      EvidenceBundleId.of(QueryId1, Vector(MetricEvidence.evidenceId, ProfileEvidence.evidenceId))
    ),
    queryId = QueryId1,
    graphRunId = Run,
    builderVersion = "evidence-builder-v1",
    resolvedResearcherIds = Vector(ResearcherA),
    graphEvidence = Vector(MetricEvidence),
    semanticContext = Vector(ProfileEvidence)
  )

  val PlanQuestion =
    "Who had the most distinct coauthors in distributed systems between 2015 and 2026?"

  val Plan: QueryPlan = QueryPlan(
    schemaVersion = QueryPlan.SchemaVersion,
    queryId = QueryId1,
    plannerVersion = "query-planner-v1",
    questionHash = ContentHash.ofText(PlanQuestion),
    modelId = Some("example-planner-model"),
    promptVersion = Some("query-planning-v1"),
    operations = Vector(QueryOperation.ResearcherRanking, QueryOperation.BridgeRanking),
    window = Some(TimeWindow(2015, 2026)),
    researcherNames = Vector.empty,
    researcherIds = Vector.empty,
    topics = Vector("distributed systems"),
    institutions = Vector.empty,
    venues = Vector.empty,
    rankingMetric = Some(CollaborationMetric.DistinctCoauthorCount),
    graphLimit = 100,
    vectorLimit = 30,
    maxPathDepth = 6
  )

  val Claim: AnswerClaim = AnswerClaim(
    claimId = "claim-1",
    text = "The researcher has 3 distinct coauthors in the selected 2015 to 2026 window.",
    evidenceIds = Vector(MetricEvidence.evidenceId),
    verificationStatus = VerificationStatus.Verified,
    uncertainty = Some("Depends on the researcher-identity resolution policy er-v1.")
  )

  val Answer: AnswerResponse = AnswerResponse(
    schemaVersion = AnswerResponse.SchemaVersion,
    queryId = QueryId1,
    abstained = false,
    summary = "Ilsa Varnquist has the most distinct coauthors in the window.",
    claims = Vector(Claim),
    evidenceBundleId = Bundle.bundleId,
    evidenceIds = Bundle.evidenceIds,
    provenance = AnswerProvenance(
      graphRunId = Run,
      plannerVersion = "query-planner-v1",
      promptVersions = Vector("answer-synthesis-v1", "claim-verification-v1"),
      modelIds = Vector("example-synthesis-model"),
      answerHash = ContentHash.ofText("answer")
    )
  )

  /** An answer that abstained without calling any model: no claims, no model IDs. */
  val AbstainedAnswer: AnswerResponse = Answer.copy(
    abstained = true,
    summary = "The name 'Wei Zhang' matches several researchers; no answer was produced.",
    claims = Vector.empty,
    provenance = Answer.provenance.copy(
      promptVersions = Vector("abstention-v1"),
      modelIds = Vector.empty,
      answerHash = ContentHash.ofText("abstained answer")
    )
  )

  // ---- query audit (query-audit-v1) -----------------------------------------------------------

  /** The plan the audit fixture was produced from: rule-based (no planner model). */
  val AuditPlan: QueryPlan = Plan.copy(modelId = None, promptVersion = None)

  val SynthesisModel = "example-synthesis-model"

  val OmittedEvidenceId: String = right(EvidenceId.of(EvidenceType.CoauthorEdge, EdgeId, Run))

  /** The principal that submitted the audited queries. */
  val AuditPrincipal = "demo-client"

  val Audit: QueryAuditRecord = QueryAuditRecord(
    schemaVersion = QueryAuditRecord.SchemaVersion,
    queryId = QueryId1,
    principalId = Some(AuditPrincipal),
    questionHash = Plan.questionHash,
    plannerVersion = "query-planner-v1",
    operations = Plan.operations,
    resolvedResearcherIds = Vector(ResearcherA),
    identityOutcomes = Vector(
      IdentityOutcome("Ilsa Varnquist", IdentityOutcomeStatus.Resolved, Some(ResearcherA))
    ),
    evidenceBundleId = Bundle.bundleId,
    graphEvidenceIds = Vector(MetricEvidence.evidenceId),
    semanticEvidenceIds = Vector(ProfileEvidence.evidenceId),
    omittedEvidenceIds = Vector(OmittedEvidenceId),
    metricVersions = Vector("collaboration-metrics-v1"),
    graphRunId = Run,
    graphPolicyVersion = "coauthor-graph-v2",
    promptVersions = Answer.provenance.promptVersions,
    schemaVersions =
      Vector("query-plan-v1", "evidence-bundle-v1", "answer-response-v1", "query-audit-v2"),
    stageVersions = Vector(
      "query-planner-v1",
      "researcher-resolver-v1",
      "evidence-builder-v1",
      "claim-verification-v1"
    ),
    modelIds = Vector(SynthesisModel),
    modelAttempts = Vector(
      ModelAttempt(
        SynthesisModel,
        1,
        ModelAttemptOutcome.InvalidOutput,
        Some(1200),
        Some(80),
        900L
      ),
      ModelAttempt(SynthesisModel, 2, ModelAttemptOutcome.Valid, Some(1250), Some(140), 1100L)
    ),
    inputTokens = Some(2450L),
    outputTokens = Some(220L),
    inputTokenEstimate = Some(1180),
    stageTimings = Vector(
      StageTiming("plan", 3L),
      StageTiming("resolve", 12L),
      StageTiming("answer-synthesis", 2001L),
      StageTiming("audit", 15L)
    ),
    latencyMs = 2041L,
    verification = Vector(ClaimVerification("claim-1", VerificationStatus.Verified)),
    abstained = false,
    answerHash = Answer.provenance.answerHash,
    issues = Vector(
      StageIssue(
        "semantic-context-agent-v1",
        "SEMANTIC_CONTEXT_TRUNCATED",
        "2 semantic hits dropped by the context budget"
      )
    ),
    recordedAt = "2026-11-03T16:52:00.125Z"
  )

  /**
   * The audit of [[AbstainedAnswer]]: an ambiguous name, no model called, no claims, and token
   * totals null.
   */
  val AbstainedAudit: QueryAuditRecord = Audit.copy(
    resolvedResearcherIds = Vector.empty,
    identityOutcomes = Vector(IdentityOutcome("Wei Zhang", IdentityOutcomeStatus.Ambiguous, None)),
    promptVersions = AbstainedAnswer.provenance.promptVersions,
    modelIds = Vector.empty,
    modelAttempts = Vector.empty,
    inputTokens = None,
    outputTokens = None,
    inputTokenEstimate = None,
    stageTimings = Vector(StageTiming("plan", 2L), StageTiming("resolve", 9L)),
    latencyMs = 14L,
    verification = Vector.empty,
    abstained = true,
    answerHash = AbstainedAnswer.provenance.answerHash,
    issues = Vector.empty,
    recordedAt = "2026-11-03T16:53:07Z"
  )

  /**
   * The frozen legacy `query-audit-v1` forms of [[Audit]] and [[AbstainedAudit]]
   * (query-audit-v1.json, query-audit-v1-abstained.json, committed in Phase 9): no principal, and
   * their own schema version in `schemaVersions`.
   */
  private def legacy(a: QueryAuditRecord): QueryAuditRecord = a.copy(
    schemaVersion = QueryAuditRecord.LegacySchemaVersionV1,
    principalId = None,
    schemaVersions = a.schemaVersions.map(v =>
      if (v == QueryAuditRecord.SchemaVersion) QueryAuditRecord.LegacySchemaVersionV1 else v
    )
  )
  val LegacyAudit: QueryAuditRecord = legacy(Audit)
  val LegacyAbstainedAudit: QueryAuditRecord = legacy(AbstainedAudit)

  // ---- ingestion-stage contracts (promoted from the Phase 04 hadoop drafts) -----------------

  val DblpSnapshot: SourceSnapshot = SourceSnapshot(SourceType.Dblp, "2026-10-03")
  val OpenAlexSnapshot: SourceSnapshot = SourceSnapshot(SourceType.OpenAlex, "2026-10-14")
  val CrossrefSnapshot: SourceSnapshot = SourceSnapshot(SourceType.Crossref, "2026-10-21")
  val OrcidSnapshot: SourceSnapshot = SourceSnapshot(SourceType.Orcid, "2025-10-20")
  val OpenCitationsSnapshot: SourceSnapshot = SourceSnapshot(SourceType.OpenCitations, "2026-09-08")

  def sourceProvenance(
      snapshot: SourceSnapshot,
      recordId: String,
      producer: String,
      producerVersion: String,
      raw: String
  ): Provenance =
    Provenance(
      Vector(snapshot),
      Vector(recordId),
      Run,
      producer,
      producerVersion,
      Some(ContentHash.ofText(raw))
    )

  val OpenAlexWorkId1 = "W9000000001"
  val OpenAlexAuthorId1 = "A9000000001"
  val AbstractText = "We study bounded coauthor graphs."

  val OpenAlexProvenance: Provenance = sourceProvenance(
    OpenAlexSnapshot,
    OpenAlexWorkId1,
    "hadoop.openalex-normalize",
    "openalex-normalize-v1",
    "{\"id\":\"https://openalex.org/W9000000001\"}"
  )

  val Abstract: WorkAbstract =
    WorkAbstract.of(WorkId2, SourceType.OpenAlex, OpenAlexWorkId1, AbstractText, OpenAlexProvenance)

  /** A work-v2 record carrying source-specific identifiers and an abstract reference. */
  val OpenAlexWork: WorkRecord = WorkRecord(
    schemaVersion = WorkRecord.SchemaVersion,
    workId = WorkId2,
    source = SourceType.OpenAlex,
    sourceRecordId = OpenAlexWorkId1,
    recordType = Some("article"),
    title = "Temporal Windows in Coauthorship Graphs",
    normalizedTitle = "temporal windows in coauthorship graphs",
    year = Some(2022),
    venueId = None,
    venueName = None,
    doi = Some(Doi2),
    dblpKey = None,
    openAlexWorkId = Some(OpenAlexWorkId1),
    omid = None,
    authors = Vector.empty,
    topicIds = Vector.empty,
    abstractTextRef = Some(Abstract.contentHash),
    provenance = OpenAlexProvenance,
    externalIds = Vector(ExternalId("mag", "9000000001"), ExternalId("pmid", "90000001"))
  )

  val CrossrefMentionId: String = right(AuthorMentionId.of(SourceType.Crossref, Doi1, 1))
  val SideDblpMention: CandidateRef =
    CandidateRef(Mention1.mentionId, SourceType.Dblp, DblpKey1, WorkId1)
  val SideCrossrefMention: CandidateRef =
    CandidateRef(CrossrefMentionId, SourceType.Crossref, Doi1, WorkId1)
  val SideDblpWork: CandidateRef = CandidateRef(WorkId1, SourceType.Dblp, DblpKey1, WorkId1)
  val SideCrossrefWork: CandidateRef = CandidateRef(WorkId1, SourceType.Crossref, Doi1, WorkId1)

  val CandidateProvenance: Provenance = Provenance.canonical(
    Vector(DblpSnapshot, CrossrefSnapshot),
    Vector(DblpKey1, Doi1),
    Run,
    "hadoop.candidates",
    "candidates-v1",
    None
  )

  /** Sides given in non-canonical order on purpose: `create` orders them. */
  val ResearcherCandidate: MatchCandidate = right(
    MatchCandidate.create(
      MatchEntityKind.Researcher,
      SideDblpMention,
      SideCrossrefMention,
      Map("yearGap" -> 0.0, "nameExact" -> 1.0, "coauthorJaccard" -> 0.5),
      Vector("R|varnquist|i", "R|ilsa|v"),
      "blocking-v1",
      "match-features-v1",
      CandidateProvenance
    )
  )

  val WorkCandidate: MatchCandidate = right(
    MatchCandidate.create(
      MatchEntityKind.Work,
      SideDblpWork,
      SideCrossrefWork,
      Map("titleTokenJaccard" -> 1.0, "yearGap" -> 0.0),
      Vector("W|bounded coauthor graphs"),
      "blocking-v1",
      "match-features-v1",
      CandidateProvenance
    )
  )

  val OrcidProfile: ResearcherProfileEvidence = ResearcherProfileEvidence(
    schemaVersion = ResearcherProfileEvidence.SchemaVersion,
    source = SourceType.Orcid,
    sourceRecordId = OrcidA,
    orcid = Some(OrcidA),
    openAlexAuthorId = None,
    displayName = "Ilsa Varnquist",
    normalizedName = "ilsa varnquist",
    nameVariants = Vector("I. Varnquist"),
    institutionIds = Vector.empty,
    rawAffiliations = Vector("ScholarChain Synthetic University"),
    workDois = Vector(Doi1, Doi2),
    provenance = sourceProvenance(
      OrcidSnapshot,
      OrcidA,
      "hadoop.orcid-normalize",
      "orcid-normalize-v1",
      "<record path=\"/0000-0000-0000-001X\"/>"
    )
  )

  val OpenAlexAuthorProfile: ResearcherProfileEvidence = OrcidProfile.copy(
    source = SourceType.OpenAlex,
    sourceRecordId = OpenAlexAuthorId1,
    openAlexAuthorId = Some(OpenAlexAuthorId1),
    provenance = sourceProvenance(
      OpenAlexSnapshot,
      OpenAlexAuthorId1,
      "hadoop.openalex-normalize",
      "openalex-normalize-v1",
      "{\"id\":\"https://openalex.org/A9000000001\"}"
    )
  )

  val Oci1 = "0660000001-0660000002"

  val Citation: CitationLink = CitationLink(
    schemaVersion = CitationLink.SchemaVersion,
    oci = Oci1,
    citing = CitationEndpoint(
      workId = Some(WorkId2),
      dois = Vector(Doi2),
      openAlexWorkIds = Vector(OpenAlexWorkId1),
      omids = Vector("omid:br/0660000001"),
      otherIds = Vector.empty
    ),
    cited = CitationEndpoint(
      workId = Some(WorkId1),
      dois = Vector(Doi1),
      openAlexWorkIds = Vector.empty,
      omids = Vector("omid:br/0660000002"),
      otherIds = Vector("pmid:90000002")
    ),
    creation = Some("2022-03"),
    timespan = Some("P1Y2M"),
    journalSelfCitation = Some(false),
    authorSelfCitation = None,
    provenance = sourceProvenance(
      OpenCitationsSnapshot,
      Oci1,
      "hadoop.opencitations-normalize",
      "opencitations-normalize-v1",
      "{\"oci\":\"0660000001-0660000002\"}"
    )
  )

  /** Three members hold the key; two are listed (cap), so the group is truncated. */
  val IdGroup: ExactIdGroup = ExactIdGroup(
    schemaVersion = ExactIdGroup.SchemaVersion,
    idKey = "doi:" + Doi1,
    idType = "doi",
    memberCount = 3,
    members = Vector(
      IdMember(
        ref = "work:crossref:" + Doi1,
        recordKind = "work",
        source = SourceType.Crossref,
        sourceRecordId = Doi1,
        workId = Some(WorkId1),
        mentionId = None,
        ids = Vector(ExternalId("doi", Doi1))
      ),
      IdMember(
        ref = "work:dblp:" + DblpKey1,
        recordKind = "work",
        source = SourceType.Dblp,
        sourceRecordId = DblpKey1,
        workId = Some(WorkId1),
        mentionId = None,
        ids = Vector(ExternalId("doi", Doi1), ExternalId("dblp", DblpKey1))
      )
    ),
    truncated = true,
    sourceTypes = Vector("crossref", "dblp", "openalex"),
    duplicateWithinSource = false,
    conflictTypes = Vector.empty,
    provenance = Provenance.canonical(
      Vector(CrossrefSnapshot, DblpSnapshot, OpenAlexSnapshot),
      Vector(Doi1, DblpKey1, OpenAlexWorkId1),
      Run,
      "hadoop.identifiers",
      "identifiers-v1",
      None
    )
  )

  val RejectedRaw =
    "<article key=\"journals/scholarchain-synthetic/NoAuthor21\"><title>T.</title></article>"

  val Reject: RejectRecord = RejectRecord(
    schemaVersion = RejectRecord.SchemaVersion,
    stage = "normalize",
    source = SourceType.Dblp,
    snapshot = "2026-10-03",
    inputFile = "dblp/dblp-synthetic-coauthorship-sample.xml",
    inputLocator = "byte:1024",
    sourceRecordId = Some("journals/scholarchain-synthetic/NoAuthor21"),
    reasonCode = "NO_AUTHORS",
    violations = Vector(RejectViolation("author", "NO_AUTHORS", "record has no author")),
    recordRetained = false,
    rawExcerpt = RejectedRaw,
    rawLength = RejectedRaw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong,
    rawContentHash = ContentHash.ofText(RejectedRaw),
    runId = Run,
    producer = "hadoop.dblp-normalize",
    producerVersion = "dblp-normalize-v1"
  )
}

package scholarchain.core.validation

import scholarchain.core.Fixtures.*
import scholarchain.core.ids.*
import scholarchain.core.model.*
import scholarchain.core.validation.ViolationCode.*

class ValidationSuite extends munit.FunSuite {

  private def codes[A](a: A)(implicit v: Validator[A]): Vector[String] = v.validate(a).map(_.code)

  private def assertRejects[A: Validator](a: A, code: String)(implicit
      loc: munit.Location
  ): Unit = {
    val cs = codes(a)
    assert(cs.contains(code), s"expected $code, got $cs")
  }

  test("every fixture is valid") {
    assertEquals(codes(Work), Vector.empty)
    assertEquals(codes(Mention1), Vector.empty)
    assertEquals(codes(Researcher), Vector.empty)
    assertEquals(codes(Authorship), Vector.empty)
    assertEquals(codes(Team), Vector.empty)
    assertEquals(codes(PairCandidate), Vector.empty)
    assertEquals(codes(Edge), Vector.empty)
    assertEquals(codes(Metrics), Vector.empty)
    assertEquals(codes(VenueRecord), Vector.empty)
    assertEquals(codes(InstitutionRecord), Vector.empty)
    assertEquals(codes(TopicRecord), Vector.empty)
    assertEquals(codes(Decision), Vector.empty)
    assertEquals(codes(Node), Vector.empty)
    assertEquals(codes(CoauthorGraphEdge), Vector.empty)
    assertEquals(codes(MetricEvidence), Vector.empty)
    assertEquals(codes(ProfileEvidence), Vector.empty)
    assertEquals(codes(Bundle), Vector.empty)
    assertEquals(codes(Plan), Vector.empty)
    assertEquals(codes(Claim), Vector.empty)
    assertEquals(codes(Answer), Vector.empty)
    assertEquals(codes(Manifest), Vector.empty)
  }

  // ---- provenance ---------------------------------------------------------------------------

  test("missing provenance is rejected for every provenance-carrying record") {
    assertEquals(codes(Work.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Mention1.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Researcher.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Authorship.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Team.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(PairCandidate.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Edge.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Metrics.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(VenueRecord.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(InstitutionRecord.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(TopicRecord.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Decision.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Node.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(CoauthorGraphEdge.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(MetricEvidence.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Answer.copy(provenance = null)), Vector(MissingProvenance))
  }

  test("provenance must name sources, source records, run, producer, and producer version") {
    val p = DblpProvenance
    assertRejects(Work.copy(provenance = p.copy(sources = Vector.empty)), MissingProvenance)
    assertRejects(Work.copy(provenance = p.copy(sourceRecordIds = Vector.empty)), MissingProvenance)
    assertRejects(Work.copy(provenance = p.copy(sourceRecordIds = Vector(" "))), MissingProvenance)
    assertRejects(Work.copy(provenance = p.copy(runId = "run-1")), MissingProvenance)
    assertRejects(Work.copy(provenance = p.copy(producer = "")), MissingProvenance)
    assertRejects(Work.copy(provenance = p.copy(producerVersion = "latest")), MissingProvenance)
    assertRejects(Work.copy(provenance = p.copy(contentHash = Some("sha1:x"))), InvalidValue)
    assertRejects(
      Work.copy(provenance =
        p.copy(sources = Vector(SourceSnapshot(SourceType.Dblp, "2026-02-30")))
      ),
      InvalidValue
    )
  }

  test("source-parsed records: provenance must name the record's own source and record ID") {
    val crossrefOnly =
      DblpProvenance.copy(sources = Vector(SourceSnapshot(SourceType.Crossref, "2026-10-01")))
    // Round-1 failure input: WorkRecord(source = dblp) with provenance.sources = [crossref].
    val vs = Validator.validate(Work.copy(provenance = crossrefOnly))
    assert(
      vs.exists(v => v.code == MissingProvenance && v.path == "provenance.sources"),
      vs.toString
    )
    assertEquals(
      codes(Mention1.copy(provenance = crossrefOnly)).filter(_ == MissingProvenance),
      Vector(MissingProvenance)
    )
    val otherRecord = DblpProvenance.copy(sourceRecordIds = Vector("journals/x/Other21"))
    assertEquals(
      Validator.validate(Work.copy(provenance = otherRecord)).filter(_.path ==
        "provenance.sourceRecordIds").map(_.code),
      Vector(MissingProvenance)
    )
    assertRejects(Mention2.copy(provenance = otherRecord), MissingProvenance)
    // A mention nested in a work is checked too.
    val nested = Validator.validate(
      Work.copy(authors = Vector(Mention1, Mention2.copy(provenance = crossrefOnly), Mention3))
    )
    assert(
      nested.exists(v => v.code == MissingProvenance && v.path == "authors[1].provenance.sources"),
      nested.toString
    )
    // Additional sources beyond the record's own are allowed.
    val enriched = DblpProvenance.copy(sources =
      Vector(
        SourceSnapshot(SourceType.Crossref, "2026-10-01"),
        SourceSnapshot(SourceType.Dblp, "2026-10-03")
      )
    )
    assertEquals(codes(Mention1.copy(provenance = enriched)), Vector.empty)
  }

  test("provenance sources and source record IDs must be distinct and in canonical order") {
    val p = GraphProvenance
    assertEquals(
      codes(Edge.copy(provenance = p.copy(sources = p.sources.reverse))),
      Vector(NonCanonicalOrder)
    )
    assertEquals(
      codes(Edge.copy(provenance = p.copy(sources = p.sources :+ p.sources.head))),
      Vector(DuplicateValue)
    )
    assertEquals(
      codes(Edge.copy(provenance = p.copy(sourceRecordIds = p.sourceRecordIds.reverse))),
      Vector(NonCanonicalOrder)
    )
    assertEquals(
      codes(Edge.copy(provenance = p.copy(sourceRecordIds = p.sourceRecordIds :+ WorkId1))),
      Vector(DuplicateValue)
    )
    val built = Provenance.canonical(
      p.sources.reverse :+ p.sources.head,
      p.sourceRecordIds.reverse :+ WorkId1,
      p.runId,
      p.producer,
      p.producerVersion,
      p.contentHash
    )
    assertEquals(built, p)
    // Two snapshots of one source are distinct members, ordered by snapshot date.
    val twoSnapshots = p.copy(sources =
      Vector(
        SourceSnapshot(SourceType.Dblp, "2026-10-03"),
        SourceSnapshot(SourceType.Dblp, "2026-11-01")
      )
    )
    assertEquals(codes(Edge.copy(provenance = twoSnapshots)), Vector.empty)
  }

  test("nested provenance in an author mention is checked inside a work") {
    val bad = Mention2.copy(provenance = DblpProvenance.copy(sources = Vector.empty))
    val vs = Validator.validate(Work.copy(authors = Vector(Mention1, bad, Mention3)))
    assert(
      vs.exists(v => v.code == MissingProvenance && v.path.startsWith("authors[1]")),
      vs.toString
    )
  }

  test("answer provenance requires graph run, planner, prompts, models, and answer hash") {
    val p = Answer.provenance
    assertRejects(Answer.copy(provenance = p.copy(graphRunId = "")), MissingProvenance)
    assertRejects(
      Answer.copy(provenance = p.copy(promptVersions = Vector.empty)),
      MissingProvenance
    )
    assertRejects(Answer.copy(provenance = p.copy(modelIds = Vector.empty)), MissingProvenance)
    assertRejects(Answer.copy(provenance = p.copy(answerHash = "abc")), MissingProvenance)
  }

  test("answer provenance: empty modelIds only for an answer that abstained without a model") {
    val modelIdsViolations = (a: AnswerResponse) =>
      Validator.validate(a).filter(_.path == "provenance.modelIds").map(_.code)
    // Newly allowed: abstained, no claims, no model called.
    assertEquals(codes(AbstainedAnswer), Vector.empty)
    assert(AbstainedAnswer.abstained && AbstainedAnswer.claims.isEmpty)
    assertEquals(AbstainedAnswer.provenance.modelIds, Vector.empty)
    // Still rejected: a non-abstaining answer without model IDs.
    val nonAbstaining = Answer.copy(provenance = Answer.provenance.copy(modelIds = Vector.empty))
    assertEquals(modelIdsViolations(nonAbstaining), Vector(MissingProvenance))
    assertEquals(
      modelIdsViolations(AbstainedAnswer.copy(abstained = false, claims = Vector(Claim))),
      Vector(MissingProvenance)
    )
    // Still rejected: an abstained answer that carries claims (claims are model output).
    val unsupported = Claim.copy(
      verificationStatus = VerificationStatus.Unsupported,
      evidenceIds = Vector.empty,
      uncertainty = Some("Not supported by the evidence.")
    )
    assertEquals(
      modelIdsViolations(AbstainedAnswer.copy(claims = Vector(unsupported))),
      Vector(MissingProvenance)
    )
    // Unchanged: an abstained answer may name the models it called; blank IDs are rejected.
    val withModel = AbstainedAnswer.provenance.copy(modelIds = Vector("example-synthesis-model"))
    assertEquals(codes(AbstainedAnswer.copy(provenance = withModel)), Vector.empty)
    assertEquals(
      modelIdsViolations(
        AbstainedAnswer.copy(provenance = withModel.copy(modelIds = Vector(" ")))
      ),
      Vector(MissingProvenance)
    )
  }

  // ---- confidence ---------------------------------------------------------------------------

  test("confidence outside [0, 1] is rejected") {
    assertRejects(Decision.copy(confidence = 1.0000001), ConfidenceOutOfRange)
    assertRejects(Decision.copy(confidence = -0.01), ConfidenceOutOfRange)
    assertRejects(Decision.copy(confidence = Double.NaN), NonFiniteNumber)
    assertRejects(Decision.copy(confidence = Double.PositiveInfinity), NonFiniteNumber)
    assertRejects(Authorship.copy(resolutionConfidence = Some(1.5)), ConfidenceOutOfRange)
    assertEquals(codes(Decision.copy(confidence = 0.0)), Vector.empty)
    assertEquals(codes(Decision.copy(confidence = 1.0)), Vector.empty)
  }

  test("researcher match decisions target a valid ResearcherId, never a candidate external ID") {
    val vs = Validator.validate(Decision.copy(targetId = "x"))
    assertEquals(vs.map(v => v.path -> v.code), Vector("targetId" -> MalformedId))
    assertEquals(
      Validator.validate(Decision.copy(targetId = "openalex:A123")).map(v => v.path -> v.code),
      Vector("targetId" -> MalformedId)
    )
    assertRejects(Decision.copy(targetId = "orcid:0000-0000-0000-0045"), MalformedId)
    assertRejects(Decision.copy(targetId = Mention3.mentionId), MalformedId)
    assertRejects(Decision.copy(targetId = "sc-researcher:er-v1:" + "AB" * 32), MalformedId)
    assertEquals(codes(Decision.copy(targetId = ResearcherA)), Vector.empty)
  }

  test("work match decisions target a valid WorkId") {
    val work = Decision.copy(
      entityKind = MatchEntityKind.Work,
      sourceId = "dblp:" + DblpKey1,
      targetId = WorkId1
    )
    assertEquals(codes(work), Vector.empty)
    assertRejects(work.copy(targetId = "x"), MalformedId)
    assertRejects(work.copy(targetId = "openalex:A123"), MalformedId)
    assertRejects(work.copy(targetId = "doi:10.5555/SCHOLARCHAIN-SYNTHETIC.0001"), MalformedId)
  }

  test("match decision features must be finite and reason codes present") {
    assertRejects(Decision.copy(features = Map("x" -> Double.NaN)), NonFiniteNumber)
    assertRejects(Decision.copy(reasonCodes = Vector.empty), EmptyField)
    assertRejects(Decision.copy(modelVersion = Some("model-x")), Inconsistent)
    assertRejects(Decision.copy(decidedAt = "yesterday"), InvalidValue)
    assertRejects(Decision.copy(targetId = Decision.sourceId), SelfPair)
    assertRejects(Decision.copy(runId = "run-" + "0" * 64), Inconsistent)
    assertEquals(
      codes(Decision.copy(
        modelVersion = Some("model-x"),
        promptVersion = Some("er-adjudication-v1")
      )),
      Vector.empty
    )
  }

  // ---- schema versions ----------------------------------------------------------------------

  test("unsupported schema versions are rejected") {
    assertEquals(codes(Work.copy(schemaVersion = "work-v9")), Vector(UnsupportedSchemaVersion))
    assertRejects(Edge.copy(schemaVersion = "work-v1"), UnsupportedSchemaVersion)
    assertRejects(Metrics.copy(schemaVersion = ""), UnsupportedSchemaVersion)
    assertRejects(Answer.copy(schemaVersion = "answer-response-v0"), UnsupportedSchemaVersion)
    assertRejects(Manifest.copy(schemaVersion = "run-manifest-v2"), UnsupportedSchemaVersion)
  }

  // ---- stable IDs ---------------------------------------------------------------------------

  test("malformed stable IDs are rejected") {
    assertRejects(Work.copy(workId = "doi:10.5555/SCHOLARCHAIN-SYNTHETIC.0001"), MalformedId)
    assertRejects(Researcher.copy(researcherId = "openalex:A123", orcid = None), MalformedId)
    assertRejects(Authorship.copy(mentionId = "author-1"), MalformedId)
    assertRejects(Edge.copy(researcherB = "orcid:0000-0000-0000-0045"), MalformedId)
    assertRejects(Metrics.copy(maximumTeamWorkIds = Vector("W1")), MalformedId)
    assertRejects(Node.copy(nodeType = GraphNodeType.Work), MalformedId)
    assertRejects(Claim.copy(claimId = "c1"), MalformedId)
    assertRejects(Plan.copy(queryId = "query 1"), MalformedId)
    assertRejects(InstitutionRecord.copy(institutionId = "ror:0ABC"), MalformedId)
    assertRejects(TopicRecord.copy(topicId = "openalex:K1"), MalformedId)
    assertRejects(VenueRecord.copy(venueId = "dblp:conf/x"), MalformedId)
  }

  test("IDs that disagree with their formula are rejected") {
    assertRejects(Mention1.copy(mentionId = Mention2.mentionId), IdMismatch)
    assertRejects(Edge.copy(edgeId = "coauthor-" + "0" * 64), IdMismatch)
    assertRejects(Edge.copy(policyVersion = "coauthor-graph-test-alt-v1"), IdMismatch)
    assertRejects(CoauthorGraphEdge.copy(edgeId = "edge-" + "0" * 64), IdMismatch)
    assertRejects(MetricEvidence.copy(referenceId = "metrics/other"), IdMismatch)
    assertRejects(Bundle.copy(queryId = "qry-other"), IdMismatch)
    assertRejects(Manifest.copy(attempt = 2), IdMismatch)
    assertRejects(Manifest.copy(runId = "run-" + "1" * 64), IdMismatch)
  }

  test("work ID must be the preferred authoritative ID, or a fallback when none exists") {
    assertRejects(Work.copy(workId = "dblp:" + DblpKey1, authors = Vector.empty), IdMismatch)
    val noIds = Work.copy(doi = None, dblpKey = None, authors = Vector.empty)
    assertRejects(noIds.copy(workId = "dblp:" + DblpKey1), IdMismatch)
    val fallback = right(
      WorkId.fromBibliographicFields("work-id-v1", Work.normalizedTitle, Work.year, Vector.empty)
    )
    assertEquals(codes(noIds.copy(workId = fallback)), Vector.empty)
  }

  test("authors must be in position order and belong to the work") {
    assertRejects(Work.copy(authors = Vector(Mention2, Mention1, Mention3)), Inconsistent)
    assertRejects(Work.copy(authors = Vector(Mention1.copy(workId = WorkId2))), Inconsistent)
  }

  test("researcher ORCID field must agree with the researcher ID") {
    assertRejects(Researcher.copy(orcid = None), Inconsistent)
    assertRejects(Researcher.copy(orcid = Some(OrcidB)), Inconsistent)
    val cluster = "sc-researcher:er-v1:" + "a" * 64
    assertEquals(codes(Researcher.copy(researcherId = cluster, orcid = None)), Vector.empty)
    assertRejects(
      Researcher.copy(researcherId = cluster, orcid = None, resolutionPolicyVersion = "er-v2"),
      Inconsistent
    )
  }

  // ---- undirected pair ordering -------------------------------------------------------------

  test("coauthor edge endpoints must be canonically ordered; self-pairs are rejected") {
    assertRejects(Edge.copy(researcherA = ResearcherB, researcherB = ResearcherA), UnorderedPair)
    assertRejects(Edge.copy(researcherB = ResearcherA), SelfPair)
  }

  test("coauthor pair candidates must be canonically ordered; self-pairs are rejected") {
    val swapped = PairCandidate.copy(
      mentionIdA = PairCandidate.mentionIdB,
      positionA = PairCandidate.positionB,
      mentionIdB = PairCandidate.mentionIdA,
      positionB = PairCandidate.positionA
    )
    assertRejects(swapped, UnorderedPair)
    assertRejects(
      PairCandidate.copy(
        mentionIdB = PairCandidate.mentionIdA,
        positionB = PairCandidate.positionA
      ),
      SelfPair
    )
    assertRejects(PairCandidate.copy(positionB = 2), Inconsistent)
    assertRejects(PairCandidate.copy(teamSize = 2), InvalidValue)
  }

  test("undirected graph edges must be canonically ordered; directed edges keep direction") {
    assertRejects(CoauthorGraphEdge.copy(fromId = ResearcherB, toId = ResearcherA), UnorderedPair)
    assertRejects(CoauthorGraphEdge.copy(toId = ResearcherA), SelfPair)
    val evidence = Vector(Mention3.mentionId)
    val authored = GraphEdge(
      GraphEdge.SchemaVersion,
      right(GraphEdgeId.of(GraphEdgeType.Authored, ResearcherB, WorkId1, "graph-v1", evidence)),
      GraphEdgeType.Authored,
      ResearcherB,
      WorkId1,
      "graph-v1",
      evidence,
      Map.empty,
      GraphProvenance
    )
    assertEquals(codes(authored), Vector.empty)
    assertRejects(authored.copy(fromId = WorkId1, toId = ResearcherB), MalformedId)
  }

  test("COAUTHORED_WITH graph edges must carry the required integer properties") {
    assertRejects(
      CoauthorGraphEdge.copy(properties = CoauthorGraphEdge.properties - "jointPublicationCount"),
      EmptyField
    )
    assertRejects(
      CoauthorGraphEdge.copy(properties =
        CoauthorGraphEdge.properties + ("jointPublicationCount" -> "0")
      ),
      InvalidValue
    )
    assertRejects(
      CoauthorGraphEdge.copy(properties =
        CoauthorGraphEdge.properties + ("firstCollaborationYear" -> "2x")
      ),
      EmptyField
    )
  }

  // ---- time windows -------------------------------------------------------------------------

  test("time windows with start year > end year are rejected everywhere") {
    assertRejects(Edge.copy(windowStartYear = 2027), InvalidTimeWindow)
    assertRejects(Metrics.copy(windowStartYear = 2027), InvalidTimeWindow)
    assertRejects(Plan.copy(window = Some(TimeWindow(2026, 2015))), InvalidTimeWindow)
    assertRejects(MetricEvidence.copy(window = Some(TimeWindow(2026, 2015))), InvalidTimeWindow)
    assertRejects(
      CoauthorGraphEdge.copy(properties =
        CoauthorGraphEdge.properties + ("windowStartYear" -> "2027")
      ),
      InvalidTimeWindow
    )
    assertRejects(
      CoauthorGraphEdge.copy(properties =
        CoauthorGraphEdge.properties + ("firstCollaborationYear" -> "2023")
      ),
      InvalidTimeWindow
    )
    assertEquals(TimeWindow.of(2027, 2026), Left("start year 2027 exceeds end year 2026"))
    assertEquals(TimeWindow.of(2026, 2026), Right(TimeWindow(2026, 2026)))
    assertEquals(TimeWindow.parse("2015-2026"), Right(TimeWindow(2015, 2026)))
    assert(TimeWindow.parse("2026-2015").isLeft)
    assert(TimeWindow.parse("15-26").isLeft)
    assertEquals(codes(Metrics.copy(windowStartYear = 2026)), Vector.empty)
  }

  test("collaboration years must be ordered and inside the edge window") {
    assertRejects(Edge.copy(firstCollaborationYear = 2023), InvalidTimeWindow)
    assertRejects(Edge.copy(firstCollaborationYear = 2010), InvalidTimeWindow)
  }

  // ---- record-specific invariants -----------------------------------------------------------

  test("coauthor edge evidence: count, sorted representative works") {
    assertRejects(Edge.copy(jointPublicationCount = 0), InvalidValue)
    assertRejects(Edge.copy(jointPublicationCount = 1), Inconsistent)
    assertRejects(Edge.copy(representativeWorkIds = Vector(WorkId2, WorkId1)), Inconsistent)
    assertRejects(Edge.copy(representativeWorkIds = Vector.empty), MissingEvidence)
  }

  test("researcher metric invariants") {
    assertRejects(Metrics.copy(averageCoauthorsPerPaper = 1.6), Inconsistent)
    assertRejects(
      Metrics.copy(totalCoauthorOccurrences = 2, averageCoauthorsPerPaper = 0.5),
      Inconsistent
    )
    assertRejects(Metrics.copy(bridgeScore = None), Inconsistent)
    assertRejects(Metrics.copy(bridgeScore = Some(Double.NaN)), NonFiniteNumber)
    assertRejects(Metrics.copy(maximumTeamWorkIds = Vector.empty), MissingEvidence)
    assertRejects(Metrics.copy(publicationCount = 0), Inconsistent)
    assertRejects(Metrics.copy(coreness = Some(-1)), InvalidValue)
    assertRejects(Metrics.copy(componentSize = 0), InvalidValue)
    val isolated = Metrics.copy(
      publicationCount = 0,
      distinctCoauthorCount = 0,
      totalCoauthorOccurrences = 0,
      averageCoauthorsPerPaper = 0.0,
      maximumCoauthorsOnOnePaper = 0,
      maximumTeamWorkIds = Vector.empty,
      weightedDegree = 0.0
    )
    assertEquals(codes(isolated), Vector.empty)
  }

  private def metricViolations(m: ResearcherMetrics): Vector[(String, String)] =
    Validator.validate(m).map(v => v.path -> v.code)

  test("researcher-metrics-v2: complete, MEMBER and COMPONENT examples are valid") {
    assertEquals(ResearcherMetrics.SchemaVersion, "researcher-metrics-v2")
    assertEquals(codes(Metrics), Vector.empty)
    assertEquals(codes(IncompleteMetrics), Vector.empty)
    assertEquals(codes(ComponentIncompleteMetrics), Vector.empty)
    // An unexpanded work whose other members are unresolved omits no coauthor: degree complete.
    val soloOnOversize = Metrics.copy(
      unexpandedTeamWorkCount = 1,
      unexpandedTeamWorkIds = Vector(WorkId2),
      pairExpansionLimit = Some(100)
    )
    assertEquals(codes(soloOnOversize), Vector.empty)
    assertEquals(codes(soloOnOversize.copy(structuralMeasuresComplete = false)), Vector.empty)
    // The work-ID list may be a bounded sample smaller than the count.
    assertEquals(codes(IncompleteMetrics.copy(unexpandedTeamWorkCount = 3)), Vector.empty)
    // Not a rule: weightedDegree + omitted occurrences may differ from totalCoauthorOccurrences.
    assertEquals(codes(IncompleteMetrics.copy(unexpandedCoauthorOccurrences = 50)), Vector.empty)
  }

  test("researcher-metrics-v2: counts are non-negative and bounded") {
    assertEquals(
      metricViolations(Metrics.copy(unexpandedTeamWorkCount = -1)),
      Vector("unexpandedTeamWorkCount" -> InvalidValue)
    )
    assertEquals(
      metricViolations(
        IncompleteMetrics.copy(unexpandedCoauthorOccurrences = -1, degreeMeasuresComplete = true)
      ),
      Vector(
        "unexpandedCoauthorOccurrences" -> InvalidValue,
        "degreeMeasuresComplete" -> Inconsistent
      )
    )
    assertEquals(
      metricViolations(IncompleteMetrics.copy(unexpandedTeamWorkCount = 5)),
      Vector("unexpandedTeamWorkCount" -> Inconsistent)
    )
    assertEquals(
      metricViolations(IncompleteMetrics.copy(unexpandedCoauthorOccurrences = 107)),
      Vector("unexpandedCoauthorOccurrences" -> Inconsistent)
    )
  }

  test("researcher-metrics-v2: unexpanded work IDs are valid, canonical, bounded and required") {
    val two = IncompleteMetrics.copy(
      unexpandedTeamWorkCount = 2,
      unexpandedTeamWorkIds = Vector(WorkId1, WorkId2)
    )
    assertEquals(codes(two), Vector.empty)
    assertEquals(
      metricViolations(two.copy(unexpandedTeamWorkIds = Vector(WorkId2, WorkId1))),
      Vector("unexpandedTeamWorkIds" -> NonCanonicalOrder)
    )
    assertEquals(
      metricViolations(two.copy(unexpandedTeamWorkIds = Vector(WorkId1, WorkId1))),
      Vector("unexpandedTeamWorkIds" -> DuplicateValue)
    )
    assertEquals(
      metricViolations(IncompleteMetrics.copy(unexpandedTeamWorkIds = Vector("W2"))),
      Vector("unexpandedTeamWorkIds[0]" -> MalformedId)
    )
    assertEquals(
      metricViolations(IncompleteMetrics.copy(unexpandedTeamWorkIds = Vector(WorkId1, WorkId2))),
      Vector("unexpandedTeamWorkIds" -> Inconsistent)
    )
    assertEquals(
      metricViolations(IncompleteMetrics.copy(unexpandedTeamWorkIds = Vector.empty)),
      Vector("unexpandedTeamWorkIds" -> MissingEvidence)
    )
    assertEquals(
      metricViolations(Metrics.copy(unexpandedTeamWorkIds = Vector(WorkId1))),
      Vector("unexpandedTeamWorkIds" -> Inconsistent)
    )
  }

  test("researcher-metrics-v2: no omitted occurrences without an unexpanded work") {
    assertEquals(
      metricViolations(
        IncompleteMetrics.copy(
          unexpandedTeamWorkCount = 0,
          unexpandedTeamWorkIds = Vector.empty,
          pairExpansionLimit = None
        )
      ),
      Vector("unexpandedCoauthorOccurrences" -> Inconsistent)
    )
  }

  test("researcher-metrics-v2: pairExpansionLimit is set exactly when there are unexpanded works") {
    assertEquals(
      metricViolations(IncompleteMetrics.copy(pairExpansionLimit = None)),
      Vector("pairExpansionLimit" -> Inconsistent)
    )
    assertEquals(
      metricViolations(Metrics.copy(pairExpansionLimit = Some(100))),
      Vector("pairExpansionLimit" -> Inconsistent)
    )
    assertEquals(
      metricViolations(IncompleteMetrics.copy(pairExpansionLimit = Some(0))),
      Vector("pairExpansionLimit" -> InvalidValue)
    )
    assertEquals(codes(IncompleteMetrics.copy(pairExpansionLimit = Some(1))), Vector.empty)
  }

  test("researcher-metrics-v2: degreeMeasuresComplete equals (omitted occurrences == 0)") {
    assertEquals(
      metricViolations(IncompleteMetrics.copy(degreeMeasuresComplete = true)),
      Vector("degreeMeasuresComplete" -> Inconsistent)
    )
    // A complete row may not under-report itself as incomplete either: the flag is exact.
    assertEquals(
      metricViolations(Metrics.copy(
        degreeMeasuresComplete = false,
        structuralMeasuresComplete = false
      )),
      Vector("degreeMeasuresComplete" -> Inconsistent)
    )
  }

  test("researcher-metrics-v2: incomplete degree measures imply incomplete structural measures") {
    assertEquals(
      metricViolations(IncompleteMetrics.copy(structuralMeasuresComplete = true)),
      Vector("structuralMeasuresComplete" -> Inconsistent)
    )
  }

  test("researcher-metrics-v2: no publications means nothing unexpanded and both flags true") {
    val isolated = Metrics.copy(
      publicationCount = 0,
      distinctCoauthorCount = 0,
      totalCoauthorOccurrences = 0,
      averageCoauthorsPerPaper = 0.0,
      maximumCoauthorsOnOnePaper = 0,
      maximumTeamWorkIds = Vector.empty,
      weightedDegree = 0.0
    )
    assertEquals(codes(isolated), Vector.empty)
    assertEquals(
      metricViolations(isolated.copy(structuralMeasuresComplete = false)),
      Vector("publicationCount" -> Inconsistent)
    )
    assert(
      metricViolations(
        isolated.copy(
          unexpandedTeamWorkCount = 1,
          unexpandedTeamWorkIds = Vector(WorkId1),
          pairExpansionLimit = Some(100)
        )
      ).contains("publicationCount" -> Inconsistent)
    )
  }

  test("publication team: size and position order") {
    assertRejects(Team.copy(teamSize = 4), Inconsistent)
    assertRejects(Team.copy(mentionIds = Team.mentionIds.reverse), Inconsistent)
    assertRejects(Team.copy(mentionIds = Vector.empty, teamSize = 0), EmptyField)
  }

  test("unresolved authorship carries no resolution confidence") {
    assertEquals(
      codes(Authorship.copy(researcherId = None, resolutionConfidence = None)),
      Vector.empty
    )
    assertRejects(Authorship.copy(researcherId = None), Inconsistent)
    assertRejects(Authorship.copy(position = 2), Inconsistent)
  }

  test("evidence: METRIC_RECORD references a metric record ID computed from the record") {
    assertEquals(MetricEvidence.referenceId, right(Metrics.metricRecordId))
    // A legacy free-form reference with a matching evidence ID is still rejected as malformed.
    val legacyRef = "metrics/" + ResearcherA + "/2015-2026"
    val legacy = MetricEvidence.copy(
      evidenceId = right(EvidenceId.of(EvidenceType.MetricRecord, legacyRef, Run)),
      referenceId = legacyRef
    )
    assertEquals(codes(legacy), Vector(MalformedId))
    // A different, well-formed metric record (other metric version) with its own evidence ID is valid.
    val v2Ref = right(Metrics.copy(metricVersion = "collaboration-metrics-v2").metricRecordId)
    assertNotEquals(v2Ref, MetricEvidence.referenceId)
    val v2 = MetricEvidence.copy(
      evidenceId = right(EvidenceId.of(EvidenceType.MetricRecord, v2Ref, Run)),
      referenceId = v2Ref
    )
    assertEquals(codes(v2), Vector.empty)
    // The metric-record shape is required only for METRIC_RECORD: a coauthor edge ID is not one.
    val edgeRef = MetricEvidence.copy(
      evidenceId = right(EvidenceId.of(EvidenceType.MetricRecord, Edge.edgeId, Run)),
      referenceId = Edge.edgeId
    )
    assertEquals(codes(edgeRef), Vector(MalformedId))
  }

  test("evidence: semantic types need a chunk; graph paths need two nodes") {
    assertRejects(ProfileEvidence.copy(chunkId = None), MissingEvidence)
    val pathRef = "path/" + ResearcherA + "/" + ResearcherC
    val path = MetricEvidence.copy(
      evidenceId = right(EvidenceId.of(EvidenceType.GraphPath, pathRef, Run)),
      evidenceType = EvidenceType.GraphPath,
      referenceId = pathRef,
      graphPath = Some(Vector(ResearcherA))
    )
    assertRejects(path, MissingEvidence)
    assertEquals(
      codes(path.copy(graphPath = Some(Vector(ResearcherA, ResearcherB, ResearcherC)))),
      Vector.empty
    )
    assertRejects(MetricEvidence.copy(score = Some(Double.NegativeInfinity)), NonFiniteNumber)
  }

  test("evidence bundle keeps graph evidence and semantic context apart") {
    val swapped =
      Bundle.copy(graphEvidence = Bundle.semanticContext, semanticContext = Bundle.graphEvidence)
    val cs = codes(swapped)
    assertEquals(cs.count(_ == MisplacedEvidence), 2, cs.toString)
    assertRejects(
      Bundle.copy(semanticContext = Vector(ProfileEvidence, ProfileEvidence)),
      DuplicateValue
    )
  }

  test("query plans: allowlisted operations, ranking metric, positive limits, configured bounds") {
    assertRejects(Plan.copy(operations = Vector.empty), EmptyField)
    assertRejects(Plan.copy(rankingMetric = None), EmptyField)
    assertRejects(
      Plan.copy(operations = Vector(QueryOperation.BridgeRanking, QueryOperation.BridgeRanking)),
      DuplicateValue
    )
    assertRejects(Plan.copy(maxPathDepth = 0), InvalidValue)
    val bounds = QueryBounds(maxGraphLimit = 100, maxVectorLimit = 50, maxPathDepth = 6)
    assertEquals(QueryPlan.checkBounds(Plan, bounds), Vector.empty)
    assertEquals(
      QueryPlan.checkBounds(Plan.copy(graphLimit = 101, maxPathDepth = 7), bounds).map(v =>
        v.path -> v.code
      ),
      Vector("graphLimit" -> BoundExceeded, "maxPathDepth" -> BoundExceeded)
    )
  }

  test("query plans carry a question hash and set modelId and promptVersion together") {
    assertEquals(Plan.questionHash, ContentHash.ofText(PlanQuestion))
    assertEquals(
      Validator.validate(Plan.copy(promptVersion = None)).map(v => v.path -> v.code),
      Vector("modelId" -> Inconsistent)
    )
    assertEquals(
      Validator.validate(Plan.copy(modelId = None)).map(v => v.path -> v.code),
      Vector("modelId" -> Inconsistent)
    )
    assertEquals(codes(Plan.copy(modelId = None, promptVersion = None)), Vector.empty)
    assertRejects(Plan.copy(questionHash = ""), MissingProvenance)
    assertRejects(Plan.copy(questionHash = "sha256:" + "A" * 64), MissingProvenance)
    assertRejects(Plan.copy(modelId = Some("a model")), InvalidValue)
    assertRejects(Plan.copy(modelId = Some("")), InvalidValue)
    assertRejects(Plan.copy(promptVersion = Some("latest")), InvalidValue)
  }

  test("claims: evidence and uncertainty labeling by verification status") {
    assertRejects(Claim.copy(evidenceIds = Vector.empty), MissingEvidence)
    assertRejects(
      Claim.copy(verificationStatus = VerificationStatus.PartiallySupported, uncertainty = None),
      EmptyField
    )
    assertRejects(
      Claim.copy(verificationStatus = VerificationStatus.Conflicting, evidenceIds = Vector.empty),
      MissingEvidence
    )
    val unsupported = Claim.copy(
      verificationStatus = VerificationStatus.Unsupported,
      evidenceIds = Vector.empty,
      uncertainty = Some("No evidence in the bundle supports this.")
    )
    assertEquals(codes(unsupported), Vector.empty)
    assertRejects(unsupported.copy(uncertainty = None), EmptyField)
  }

  test("answer claims may cite only evidence in the answer's bundle") {
    val stray = "ev-" + "0" * 64
    val bad = Answer.copy(claims = Vector(Claim.copy(evidenceIds = Vector(stray))))
    assertRejects(bad, MissingEvidence)
    assertRejects(Answer.copy(claims = Vector.empty), EmptyField)
    assertEquals(codes(Answer.copy(claims = Vector.empty, abstained = true)), Vector.empty)
    assertRejects(Answer.copy(claims = Vector(Claim, Claim)), DuplicateValue)
  }

  test("run manifests need dataset snapshots and a Git SHA") {
    assertRejects(Manifest.copy(codeVersion = "main"), InvalidValue)
    assertRejects(Manifest.copy(datasetSnapshots = Vector.empty), MissingProvenance)
  }

  test("run manifests must list snapshots and input runs in canonical distinct order") {
    // Round-1 failure input: reordered or duplicated sets validated and shared the run ID.
    val reordered = Manifest.copy(datasetSnapshots = Manifest.datasetSnapshots.reverse)
    assertEquals(RunManifest.computeRunId(reordered), Right(Manifest.runId))
    assertEquals(
      Validator.validate(reordered).map(v => v.path -> v.code),
      Vector("datasetSnapshots" -> NonCanonicalOrder)
    )
    val dupSnap =
      Manifest.copy(datasetSnapshots = Manifest.datasetSnapshots :+ Manifest.datasetSnapshots.head)
    assertEquals(
      Validator.validate(dupSnap).map(v => v.path -> v.code),
      Vector("datasetSnapshots" -> DuplicateValue)
    )
    val r1 = "run-" + "1" * 64
    val r2 = "run-" + "2" * 64
    def withInputs(ids: Vector[String]): RunManifest = {
      val m = Manifest.copy(inputRunIds = ids)
      m.copy(runId = right(RunManifest.computeRunId(m)))
    }
    assertEquals(codes(withInputs(Vector(r1, r2))), Vector.empty)
    assertEquals(
      Validator.validate(withInputs(Vector(r2, r1))).map(v => v.path -> v.code),
      Vector("inputRunIds" -> NonCanonicalOrder)
    )
    assertEquals(
      Validator.validate(withInputs(Vector(r1, r1))).map(v => v.path -> v.code),
      Vector("inputRunIds" -> DuplicateValue)
    )
    // create() produces exactly the canonical form the validator requires.
    val created = right(
      RunManifest.create(
        Manifest.pipelineStage,
        Manifest.codeVersion,
        Manifest.configHash,
        Manifest.datasetSnapshots.reverse :+ Manifest.datasetSnapshots.head,
        Vector(r2, r1, r2),
        Manifest.parameters,
        1
      )
    )
    assertEquals(created.inputRunIds, Vector(r1, r2))
    assertEquals(created.datasetSnapshots, Manifest.datasetSnapshots)
    assertEquals(codes(created), Vector.empty)
  }

  test("null scan reports nulls nested in collections") {
    val vs = Validator.validate(Team.copy(mentionIds = Vector(Mention1.mentionId, null)))
    assertEquals(vs.map(_.code), Vector(NullField))
  }

  // ---- ingestion-stage contracts --------------------------------------------------------------

  test("every ingestion fixture is valid") {
    assertEquals(codes(OpenAlexWork), Vector.empty)
    assertEquals(codes(ResearcherCandidate), Vector.empty)
    assertEquals(codes(WorkCandidate), Vector.empty)
    assertEquals(codes(OrcidProfile), Vector.empty)
    assertEquals(codes(OpenAlexAuthorProfile), Vector.empty)
    assertEquals(codes(Citation), Vector.empty)
    assertEquals(codes(Abstract), Vector.empty)
    assertEquals(codes(IdGroup), Vector.empty)
    assertEquals(codes(Reject), Vector.empty)
  }

  test("missing provenance is rejected for every ingestion record") {
    assertEquals(codes(ResearcherCandidate.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(OrcidProfile.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Citation.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(Abstract.copy(provenance = null)), Vector(MissingProvenance))
    assertEquals(codes(IdGroup.copy(provenance = null)), Vector(MissingProvenance))
    val noSources = ResearcherCandidate.provenance.copy(sources = Vector.empty)
    assertRejects(ResearcherCandidate.copy(provenance = noSources), MissingProvenance)
  }

  test("work-v2: external IDs are validated, canonical, and never reuse a dedicated field") {
    val ids = OpenAlexWork.externalIds
    assertRejects(OpenAlexWork.copy(externalIds = ids.reverse), NonCanonicalOrder)
    assertRejects(OpenAlexWork.copy(externalIds = ids :+ ids.head), DuplicateValue)
    assertRejects(
      OpenAlexWork.copy(externalIds = Vector(ExternalId("pmid", "pmid:90000001"))),
      MalformedId
    )
    assertRejects(
      OpenAlexWork.copy(externalIds = Vector(ExternalId("doi", Doi2))),
      InvalidValue
    )
    assertRejects(OpenAlexWork.copy(abstractTextRef = Some("abstract-1")), InvalidValue)
    val v1WithIds = OpenAlexWork.copy(schemaVersion = WorkRecord.LegacySchemaVersionV1)
    assertRejects(v1WithIds, Inconsistent)
    assertEquals(codes(v1WithIds.copy(externalIds = Vector.empty)), Vector.empty)
  }

  test("match candidate: sides must be distinct and in canonical order") {
    val c = ResearcherCandidate
    assertRejects(c.copy(a = c.b, b = c.a), UnorderedPair)
    assertRejects(c.copy(b = c.a), SelfPair)
  }

  test("match candidate: malformed IDs and a wrong candidate ID are rejected") {
    val c = ResearcherCandidate
    assertRejects(c.copy(a = c.a.copy(id = "crossref-1")), MalformedId)
    assertRejects(c.copy(candidateId = "cand-1"), MalformedId)
    assertRejects(c.copy(candidateId = WorkCandidate.candidateId), IdMismatch)
    assertRejects(c.copy(blockingPolicyVersion = "blocking-v2"), IdMismatch)
    assertRejects(c.copy(entityKind = MatchEntityKind.Work), MalformedId)
  }

  test("match candidate: side consistency, features, block keys, versions") {
    val c = ResearcherCandidate
    assertRejects(c.copy(a = c.a.copy(sourceRecordId = "10.5555/other")), Inconsistent)
    assertRejects(
      WorkCandidate.copy(a = WorkCandidate.a.copy(workId = WorkId2)),
      Inconsistent
    )
    assertRejects(c.copy(features = Map.empty), EmptyField)
    assertRejects(c.copy(features = Map("nameExact" -> Double.NaN)), NonFiniteNumber)
    assertRejects(c.copy(blockKeys = Vector.empty), EmptyField)
    assertRejects(c.copy(blockKeys = c.blockKeys.reverse), NonCanonicalOrder)
    assertRejects(c.copy(featurePolicyVersion = "features"), InvalidValue)
  }

  test("match candidate: provenance must name both sides' records") {
    val c = ResearcherCandidate
    val oneSide = c.provenance.copy(sourceRecordIds = Vector(DblpKey1))
    assertRejects(c.copy(provenance = oneSide), MissingProvenance)
  }

  test("profile evidence: source, own identifier, and canonical sets") {
    assertRejects(OrcidProfile.copy(source = SourceType.Dblp), InvalidValue)
    assertRejects(OrcidProfile.copy(orcid = None), Inconsistent)
    assertRejects(OrcidProfile.copy(orcid = Some(OrcidInvalid)), MalformedId)
    assertRejects(OpenAlexAuthorProfile.copy(openAlexAuthorId = Some("W9000000001")), MalformedId)
    assertRejects(OrcidProfile.copy(workDois = OrcidProfile.workDois.reverse), NonCanonicalOrder)
    assertRejects(OrcidProfile.copy(workDois = Vector("10.5555/UPPER")), MalformedId)
    assertRejects(OrcidProfile.copy(normalizedName = " "), EmptyField)
  }

  test("citation link: OCI, endpoint identifiers, dates and durations") {
    assertRejects(Citation.copy(oci = "oci:1-2"), MalformedId)
    val noIds = CitationEndpoint(None, Vector.empty, Vector.empty, Vector.empty, Vector.empty)
    assertRejects(Citation.copy(cited = noIds), EmptyField)
    assertRejects(
      Citation.copy(cited = Citation.cited.copy(workId = Some(WorkId2))),
      Inconsistent
    )
    assertRejects(
      Citation.copy(citing = Citation.citing.copy(omids = Vector("omid:ra/1"))),
      MalformedId
    )
    assertRejects(Citation.copy(creation = Some("2022-13")), InvalidValue)
    assertRejects(Citation.copy(timespan = Some("5 years")), InvalidValue)
    assertRejects(Citation.copy(timespan = Some("P")), InvalidValue)
    assertEquals(
      codes(Citation.copy(timespan = Some("-P1Y2M3D"), creation = Some("2022"))),
      Vector.empty
    )
    val foreign = Citation.provenance.copy(sourceRecordIds = Vector("0660000009-0660000010"))
    assertRejects(Citation.copy(provenance = foreign), MissingProvenance)
  }

  test("work abstract: the content hash must match the exact text") {
    assertRejects(Abstract.copy(text = AbstractText + " "), IdMismatch)
    assertRejects(Abstract.copy(text = ""), EmptyField)
    assertEquals(OpenAlexWork.abstractTextRef, Some(Abstract.contentHash))
  }

  test("exact-ID group: key, counts, truncation, members") {
    assertRejects(IdGroup.copy(idKey = "doi:10.5555/UPPER"), MalformedId)
    assertRejects(IdGroup.copy(idType = "dblp"), MalformedId)
    assertRejects(IdGroup.copy(idType = "isbn"), InvalidValue)
    assertRejects(IdGroup.copy(truncated = false), Inconsistent)
    assertRejects(IdGroup.copy(memberCount = 1, truncated = false), Inconsistent)
    assertRejects(IdGroup.copy(members = IdGroup.members.reverse), NonCanonicalOrder)
    assertRejects(IdGroup.copy(sourceTypes = Vector("crossref")), Inconsistent)
    assertRejects(IdGroup.copy(conflictTypes = Vector("isbn")), InvalidValue)
    val m = IdGroup.members.head
    val noKey = m.copy(ids = Vector(ExternalId("dblp", DblpKey1)))
    assertRejects(IdGroup.copy(members = Vector(noKey, IdGroup.members(1))), Inconsistent)
    val badKind = m.copy(recordKind = "author")
    assertRejects(IdGroup.copy(members = Vector(badKind, IdGroup.members(1))), InvalidValue)
    val mention = m.copy(recordKind = "mention")
    assertRejects(IdGroup.copy(members = Vector(mention, IdGroup.members(1))), Inconsistent)
  }

  test("exact-ID group key function matches the member ID types") {
    assertEquals(ExactIdGroup.keyOf("doi", Doi1), Some("doi:" + Doi1))
    assertEquals(ExactIdGroup.keyOf("openalex-work", "W1"), Some("openalex:W1"))
    assertEquals(ExactIdGroup.keyOf("openalex-author", "A1"), Some("openalex:A1"))
    assertEquals(ExactIdGroup.keyOf("omid", "omid:br/1"), Some("omid:br/1"))
    assertEquals(ExactIdGroup.keyOf("orcid", OrcidA), Some("orcid:" + OrcidA))
    assertEquals(ExactIdGroup.keyOf("orcid", OrcidInvalid), None)
    assertEquals(ExactIdGroup.keyOf("openalex-work", "A1"), None)
    assert(ExactIdGroup.isValidKey("openalex", "openalex:A1"))
    assert(ExactIdGroup.isValidKey("omid", "omid:br/1"))
    assert(!ExactIdGroup.isValidKey("omid", "omid:ra/1"))
  }

  test("reject record: flattened provenance and locator grammar") {
    assertRejects(Reject.copy(runId = "run-1"), MissingProvenance)
    assertRejects(Reject.copy(snapshot = "2026-13-01"), MissingProvenance)
    assertRejects(Reject.copy(rawContentHash = "sha256:x"), MissingProvenance)
    assertRejects(Reject.copy(inputLocator = "offset:12"), MissingProvenance)
    assertRejects(Reject.copy(producerVersion = "v1"), MissingProvenance)
    assertRejects(Reject.copy(reasonCode = "no authors"), InvalidValue)
    assertRejects(Reject.copy(rawLength = -1), InvalidValue)
    assertEquals(codes(Reject.copy(inputLocator = "line-byte:0")), Vector.empty)
    assertEquals(codes(Reject.copy(inputLocator = "file", sourceRecordId = None)), Vector.empty)
  }
}

package scholarchain.core.ids

import scholarchain.core.Fixtures
import scholarchain.core.Fixtures.right
import scholarchain.core.model.{EvidenceType, GraphEdgeType, SourceType}

/**
 * Frozen stable-ID formulas. Every expected ID below was computed by the independent Python oracle
 * (src/test/resources/scholarchain/core/stable-id-oracle.py); a change to any formula, field order,
 * separator, encoding, or hex case fails this suite. The same suite runs under Scala 3 (Hadoop,
 * runtime) and Scala 2.13 (Spark).
 */
class StableIdContractSuite extends munit.FunSuite {
  private val A = "orcid:0000-0000-0000-001X"
  private val B = "orcid:0000-0000-0000-0028"
  private val Run = "run-4681bc852c6de2aa809f72084d95d973eb17626090b523defa22c9cecddf1115"
  private val CoauthorKnown =
    "coauthor-57dac54bf83f092430550c0a977045bdea21c3a6ee97b849c28a12165e1dfcb8"

  test("work ID fallback known answer") {
    assertEquals(
      right(
        WorkId.fromBibliographicFields(
          "work-id-v1",
          "bounded coauthor graphs for temporal collaboration analysis",
          Some(2021),
          Vector("ilsa varnquist", "tomasz quellen")
        )
      ),
      "sc-work:work-id-v1:b3179cb4c0d921fc7b6c4447c41ff44f6a2f06709208248b5e0057f194aad7e1"
    )
  }

  test("work ID fallback depends on author order and year presence") {
    val base =
      right(WorkId.fromBibliographicFields("work-id-v1", "t", Some(2021), Vector("a", "b")))
    assertNotEquals(
      right(WorkId.fromBibliographicFields("work-id-v1", "t", Some(2021), Vector("b", "a"))),
      base
    )
    assertNotEquals(
      right(WorkId.fromBibliographicFields("work-id-v1", "t", None, Vector("a", "b"))),
      base
    )
    assert(WorkId.fromBibliographicFields("work-id-v1", " ", None, Vector.empty).isLeft)
    assert(WorkId.fromBibliographicFields("v1", "t", None, Vector.empty).isLeft)
  }

  test("work ID namespaces: doi, dblp, openalex, omid") {
    assertEquals(
      WorkId.fromDoi("https://doi.org/10.5555/SCHOLARCHAIN-SYNTHETIC.0001"),
      Some("doi:10.5555/scholarchain-synthetic.0001")
    )
    assertEquals(
      WorkId.fromDblpKey("journals/scholarchain-synthetic/VarnquistQO21"),
      Some("dblp:journals/scholarchain-synthetic/VarnquistQO21")
    )
    assertEquals(WorkId.fromOpenAlex("https://openalex.org/w123"), Some("openalex:W123"))
    assertEquals(WorkId.fromOpenAlex("A123"), None)
    assertEquals(WorkId.fromOmid("omid:br/0612"), Some("omid:br/0612"))
    assertEquals(WorkId.fromOmid("omid:ra/0612"), None)
  }

  test("preferred work ID order is DOI, dblp key, OpenAlex, OMID; invalid input is an error") {
    val key = Some("journals/scholarchain-synthetic/VarnquistQO21")
    assertEquals(
      WorkId.preferred(Some("10.5555/X"), key, Some("W1"), Some("omid:br/1")),
      Right(Some("doi:10.5555/x"))
    )
    assertEquals(
      WorkId.preferred(None, key, Some("W1"), Some("omid:br/1")),
      Right(Some("dblp:journals/scholarchain-synthetic/VarnquistQO21"))
    )
    assertEquals(
      WorkId.preferred(None, None, Some("W1"), Some("omid:br/1")),
      Right(Some("openalex:W1"))
    )
    assertEquals(WorkId.preferred(None, None, None, Some("omid:br/1")), Right(Some("omid:br/1")))
    assertEquals(WorkId.preferred(None, None, None, None), Right(None))
    assert(WorkId.preferred(Some("not-a-doi"), key, None, None).isLeft)
  }

  test("work ID validation") {
    assert(WorkId.isValid("doi:10.5555/scholarchain-synthetic.0001"))
    assert(!WorkId.isValid("doi:10.5555/SCHOLARCHAIN"))
    assert(WorkId.isValid("dblp:conf/x/Y22"))
    assert(WorkId.isValid("openalex:W1"))
    assert(!WorkId.isValid("openalex:A1"))
    assert(WorkId.isValid("omid:br/1"))
    assert(WorkId.isValid("sc-work:work-id-v1:" + "0" * 64))
    assert(!WorkId.isValid("sc-work:work-id:" + "0" * 64))
    assert(!WorkId.isValid("arxiv:2101.00001"))
    assert(!WorkId.isValid(""))
  }

  private val DblpM2 = "mention:dblp:journals/scholarchain-synthetic/VarnquistQO21#2"
  private val CrossrefM1 = "mention:crossref:10.5555/scholarchain-synthetic.0001#1"
  private val OrcidM1 = "mention:orcid:0000-0000-0000-001X#1"
  private val OpenCitationsM3 = "mention:opencitations:omid:br/1#3"
  private val ClusterKnown =
    "sc-researcher:er-v1:9c278a697636d773402024c5ad1a556f04a26fbbd613756b2e16259dfe4fb4a8"

  test("researcher ID: validated ORCID, else versioned cluster ID (known answer)") {
    assertEquals(ResearcherId.fromOrcid("https://orcid.org/0000-0000-0000-001X"), Some(A))
    assertEquals(ResearcherId.fromOrcid("0000-0000-0000-0045"), None)
    val members = Vector("mention:openalex:W1#1", DblpM2)
    assertEquals(right(ResearcherId.forCluster("er-v1", members)), ClusterKnown)
    assertEquals(right(ResearcherId.forCluster("er-v1", members.reverse)), ClusterKnown)
    assertNotEquals(right(ResearcherId.forCluster("er-v2", members)), ClusterKnown)
  }

  test("researcher anchor policy is frozen: anchor-source-priority-v1, researcher domain tag v2") {
    assertEquals(ResearcherId.ClusterDomainTag, "scholarchain:researcher:v2")
    assertEquals(ResearcherId.AnchorPolicyVersion, "anchor-source-priority-v1")
    assertEquals(
      ResearcherId.AnchorSourcePriority.map(_.wire),
      Vector("dblp", "openalex", "crossref", "orcid", "opencitations")
    )
    assertEquals(ResearcherId.AnchorSourcePriority.toSet, SourceType.values.toSet)
    // Byte-exact preimage: H(tag, policyVersion, anchorPolicyVersion, anchorMentionId).
    assertEquals(
      ClusterKnown,
      "sc-researcher:er-v1:" + Hashing.digest(
        "scholarchain:researcher:v2",
        Vector(
          Hashing.str("er-v1"),
          Hashing.str("anchor-source-priority-v1"),
          Hashing.str(DblpM2)
        )
      )
    )
  }

  test(
    "a smaller-sorting crossref mention joining a dblp-anchored cluster does not change the ID"
  ) {
    assert(IdOrdering.compare(CrossrefM1, DblpM2) < 0, "crossref sorts before dblp")
    val before = Vector("mention:openalex:W1#1", DblpM2)
    val after = before :+ CrossrefM1
    assertEquals(right(ResearcherId.anchorOf(after)), DblpM2)
    assertEquals(right(ResearcherId.forCluster("er-v1", after)), ClusterKnown)
    assertEquals(
      right(ResearcherId.forCluster("er-v1", after :+ OrcidM1 :+ OpenCitationsM3)),
      ClusterKnown
    )
    // Oracle vector researcher-cluster-crossref-joins equals researcher-cluster.
  }

  test("the anchor changes only when a mention from a higher-priority source joins") {
    val low = Vector(OrcidM1, OpenCitationsM3)
    val orcidAnchored =
      "sc-researcher:er-v1:790ff6b96f531582750f620bf196091f026b3b11ffd02864131220927d04e774"
    val crossrefAnchored =
      "sc-researcher:er-v1:53e89470b65de9d6f1135f220964e6df1267c771d061a568bfb200aede1504c4"
    assertEquals(right(ResearcherId.anchorOf(low)), OrcidM1)
    assertEquals(right(ResearcherId.forCluster("er-v1", low)), orcidAnchored)
    // A lower-priority (opencitations) mention that sorts first does not move the anchor.
    val lowerJoins = low :+ "mention:opencitations:omid:br/0#1"
    assertEquals(right(ResearcherId.forCluster("er-v1", lowerJoins)), orcidAnchored)
    // A higher-priority (crossref) mention moves it.
    assertEquals(right(ResearcherId.forCluster("er-v1", low :+ CrossrefM1)), crossrefAnchored)
    // A dblp mention outranks everything; within dblp the smallest ID under IdOrdering anchors.
    val withDblp = low :+ CrossrefM1 :+ DblpM2
    assertEquals(right(ResearcherId.anchorOf(withDblp)), DblpM2)
    val smallerDblp = "mention:dblp:journals/scholarchain-synthetic/VarnquistQO21#1"
    assertEquals(right(ResearcherId.anchorOf(withDblp :+ smallerDblp)), smallerDblp)
    assertEquals(
      right(ResearcherId.anchorOf(Vector("mention:openalex:W9#1", CrossrefM1))),
      "mention:openalex:W9#1"
    )
  }

  test("researcher cluster ID depends only on the anchor") {
    val grown = Vector("mention:openalex:W1#1", DblpM2, OrcidM1)
    assertEquals(
      right(ResearcherId.forCluster("er-v1", grown)),
      right(ResearcherId.forCluster("er-v1", Vector(DblpM2)))
    )
    assert(ResearcherId.forCluster("er-v1", Vector.empty).isLeft)
    assert(ResearcherId.forCluster("er-v1", Vector("not-a-mention")).isLeft)
    assert(ResearcherId.forCluster("er-v1", Vector(DblpM2, "mention:arxiv:x#1")).isLeft)
  }

  test("researcher ID validation rejects OpenAlex author IDs and bad ORCIDs") {
    assert(ResearcherId.isValid(A))
    assert(!ResearcherId.isValid("orcid:0000-0000-0000-0045"))
    assert(!ResearcherId.isValid("openalex:A123"))
    assert(ResearcherId.isValid("sc-researcher:er-v1:" + "f" * 64))
    assert(!ResearcherId.isValid("sc-researcher:er-v1:" + "F" * 64))
    assertEquals(ResearcherId.orcidOf(A), Some("0000-0000-0000-001X"))
    assertEquals(ResearcherId.orcidOf("sc-researcher:er-v1:" + "f" * 64), None)
  }

  test("author mention ID formula and parse; '#' inside a record ID is allowed") {
    assertEquals(
      right(AuthorMentionId.of(SourceType.Dblp, "conf/x/Y22", 3)),
      "mention:dblp:conf/x/Y22#3"
    )
    assertEquals(
      AuthorMentionId.parse("mention:crossref:a#b#12"),
      Some((SourceType.Crossref, "a#b", 12))
    )
    assertEquals(AuthorMentionId.parse("mention:dblp:conf/x/Y22#0"), None)
    assertEquals(AuthorMentionId.parse("mention:dblp:conf/x/Y22#03"), None)
    assertEquals(AuthorMentionId.parse("mention:arxiv:x#1"), None)
    assertEquals(AuthorMentionId.parse("mention:dblp:#1"), None)
    assert(AuthorMentionId.of(SourceType.Dblp, "a b", 1).isLeft)
    assert(AuthorMentionId.of(SourceType.Dblp, "x", 0).isLeft)
  }

  test("pair rule: canonical order by code point, self-pairs dropped") {
    assertEquals(CoauthorPair.canonical(B, A), Some((A, B)))
    assertEquals(CoauthorPair.canonical(A, B), Some((A, B)))
    assertEquals(CoauthorPair.canonical(A, A), None)
    assert(CoauthorPair.isCanonical(A, B))
    assert(!CoauthorPair.isCanonical(B, A))
    assert(!CoauthorPair.isCanonical(A, A))
  }

  test("IdOrdering is code-point order, not UTF-16 order") {
    val bmpHigh = "￿"
    val astral = "😀" // U+1F600
    assert(bmpHigh.compareTo(astral) > 0, "String.compareTo orders by UTF-16 units")
    assert(IdOrdering.compare(bmpHigh, astral) < 0, "IdOrdering orders by code point")
    assert(IdOrdering.compare("a", "ab") < 0)
    assert(IdOrdering.compare("ab", "a") > 0)
    assertEquals(IdOrdering.compare("x", "x"), 0)
    assertEquals(IdOrdering.canonicalSet(Vector("b", "a", "b")), Vector("a", "b"))
  }

  test("coauthor edge ID known answer, independent of argument order") {
    assertEquals(right(CoauthorEdgeId.of(A, B, 2015, 2026, "coauthor-graph-v1")), CoauthorKnown)
    assertEquals(right(CoauthorEdgeId.of(B, A, 2015, 2026, "coauthor-graph-v1")), CoauthorKnown)
  }

  test("coauthor edge ID varies with window and policy version; rejects bad input") {
    assertNotEquals(right(CoauthorEdgeId.of(A, B, 2016, 2026, "coauthor-graph-v1")), CoauthorKnown)
    assertNotEquals(right(CoauthorEdgeId.of(A, B, 2015, 2026, "coauthor-graph-v2")), CoauthorKnown)
    assertEquals(CoauthorEdgeId.of(A, A, 2015, 2026, "coauthor-graph-v1"), Left("self-pair"))
    assertEquals(
      CoauthorEdgeId.of(A, B, 2027, 2026, "coauthor-graph-v1"),
      Left("window start year > end year")
    )
    assert(CoauthorEdgeId.of(A, "openalex:A1", 2015, 2026, "coauthor-graph-v1").isLeft)
  }

  test("graph edge ID known answers; undirected endpoints and evidence order are canonical") {
    val ev = Vector(CoauthorKnown)
    val expected = "edge-6c250006c3f14b6a4410d28a0aa8a25b05b135b18759d69bfd9045ff7543a1bd"
    assertEquals(
      right(GraphEdgeId.of(GraphEdgeType.CoauthoredWith, A, B, "graph-v1", ev)),
      expected
    )
    assertEquals(
      right(GraphEdgeId.of(GraphEdgeType.CoauthoredWith, B, A, "graph-v1", ev)),
      expected
    )
    assertEquals(
      right(
        GraphEdgeId.of(
          GraphEdgeType.Authored,
          B,
          "doi:10.5555/scholarchain-synthetic.0001",
          "graph-v1",
          Vector("mention:dblp:journals/scholarchain-synthetic/VarnquistQO21#3")
        )
      ),
      "edge-3187fb943227d0ca6efbcaf9e321d68cfda1c8b2a8a3972b85a9e6e3e84fa855"
    )
    val e1 =
      right(GraphEdgeId.of(GraphEdgeType.SupportedBy, "x", "y", "graph-v1", Vector("p", "q")))
    val e2 =
      right(GraphEdgeId.of(GraphEdgeType.SupportedBy, "x", "y", "graph-v1", Vector("q", "p", "q")))
    assertEquals(e1, e2)
  }

  test("graph edge ID: directed types keep direction; undirected self-loops rejected") {
    assertNotEquals(
      right(GraphEdgeId.of(GraphEdgeType.SupportedBy, "x", "y", "graph-v1", Vector("p"))),
      right(GraphEdgeId.of(GraphEdgeType.SupportedBy, "y", "x", "graph-v1", Vector("p")))
    )
    assertEquals(
      GraphEdgeId.of(GraphEdgeType.CoauthoredWith, A, A, "graph-v1", Vector("p")),
      Left("self-loop")
    )
    assert(GraphEdgeId.of(GraphEdgeType.SupportedBy, "x", "y", "graph-v1", Vector.empty).isLeft)
  }

  test("chunk ID known answer; ordinal and text hash are part of the identity") {
    val textHash = ContentHash.ofText("Example profile text.")
    val expected = "chunk-e54cc410e654b8185698189934971bc9823499df253ea5b99caaf72fd002c5ed"
    assertEquals(
      right(ChunkId.of(A, "2026-10-14", "researcher-profile", Some(0), textHash)),
      expected
    )
    assertNotEquals(
      right(ChunkId.of(A, "2026-10-14", "researcher-profile", None, textHash)),
      expected
    )
    assertNotEquals(
      right(ChunkId.of(
        A,
        "2026-10-14",
        "researcher-profile",
        Some(0),
        ContentHash.ofText("other")
      )),
      expected
    )
    assert(ChunkId.of(A, "2026-10-14", "researcher-profile", Some(0), "abc").isLeft)
  }

  test("run ID known answer, independent of snapshot, parameter, and input order") {
    val expected = Run
    def run(
        snaps: Vector[(SourceType, String)],
        params: Map[String, String],
        attempt: Int
    ) = RunId.of(
      "hadoop.dblp-extract",
      Fixtures.CodeSha,
      ContentHash.ofText("config"),
      snaps,
      Vector.empty,
      params,
      attempt
    )
    val snaps = Vector(SourceType.Dblp -> "2026-10-03", SourceType.OpenAlex -> "2026-10-14")
    val params = Map("maxTeamSize" -> "500", "partitions" -> "64")
    assertEquals(right(run(snaps, params, 1)), expected)
    assertEquals(
      right(run(snaps.reverse, Map("partitions" -> "64", "maxTeamSize" -> "500"), 1)),
      expected
    )
    assertNotEquals(right(run(snaps, params, 2)), expected)
    assertNotEquals(right(run(snaps, params + ("partitions" -> "65"), 1)), expected)
    assert(run(snaps, params, 0).isLeft)
    assert(
      RunId.of("s", "ABC", ContentHash.ofText("c"), Vector.empty, Vector.empty, Map.empty, 1).isLeft
    )
    assertEquals(Fixtures.Run, expected)
  }

  test("evidence and bundle ID known answers") {
    val ev = right(
      EvidenceId.of(EvidenceType.MetricRecord, "metrics/orcid:0000-0000-0000-001X/2015-2026", Run)
    )
    assertEquals(ev, "ev-6311ba39cceac2bdd0a1e080a7de59a17d0176be27f777e92610fae4d40d2aed")
    assertEquals(
      right(EvidenceBundleId.of("qry-example-1", Vector(ev, ev))),
      "bundle-f9c2b1691f6ab2b19cf68b8a7158bb888163cff591ed1fb3e5919978fe5c192a"
    )
    assert(EvidenceId.of(EvidenceType.MetricRecord, "m", "run-x").isLeft)
  }

  test("prefixed hash ID validators require exactly 64 lowercase hex characters") {
    assert(CoauthorEdgeId.isValid(CoauthorKnown))
    assert(!CoauthorEdgeId.isValid(CoauthorKnown.toUpperCase))
    assert(!CoauthorEdgeId.isValid(CoauthorKnown.dropRight(1)))
    assert(RunId.isValid(Run))
    assert(!RunId.isValid("run-01J000000000000000000000"))
    assert(!EvidenceId.isValid("ev-work-33"))
  }

  test("version labels, query and claim IDs, snapshot dates") {
    assert(VersionLabel.isValid("er-v1"))
    assert(VersionLabel.isValid("researcher-profile-v12"))
    assert(!VersionLabel.isValid("er-v0"))
    assert(!VersionLabel.isValid("er"))
    assert(!VersionLabel.isValid("ER-v1"))
    assert(QueryId.isValid("qry-01J000"))
    assert(QueryId.isValid(
      QueryId.fromUuid(java.util.UUID.fromString("00000000-0000-4000-8000-000000000000"))
    ))
    assert(!QueryId.isValid("qry-"))
    assert(!QueryId.isValid("qry-a b"))
    assert(ClaimId.isValid("claim-1"))
    assert(!ClaimId.isValid("claim1"))
    assert(SnapshotDate.isValid("2026-10-03"))
    assert(!SnapshotDate.isValid("2026-13-03"))
    assert(!SnapshotDate.isValid("YYYY-MM-DD"))
    assertEquals(
      right(DatasetSnapshotId.of(SourceType.Dblp, "2026-10-03")),
      "snapshot:dblp/2026-10-03"
    )
    assert(DatasetSnapshotId.isValid("snapshot:openalex/2026-10-14"))
    assert(!DatasetSnapshotId.isValid("snapshot:arxiv/2026-10-14"))
  }

  test("venue, institution, and topic IDs") {
    assertEquals(VenueId.fromOpenAlex("https://openalex.org/S1"), Some("openalex:S1"))
    assert(VenueId.isValid(right(VenueId.fromNormalizedName(
      "venue-id-v1",
      "scholarchain synth j"
    ))))
    assert(!VenueId.isValid("openalex:W1"))
    assertEquals(InstitutionId.fromRor("https://ror.org/0ABCDEF12"), Some("ror:0abcdef12"))
    assert(InstitutionId.isValid("openalex:I5"))
    assert(!InstitutionId.isValid("openalex:S5"))
    assert(TopicId.isValid("openalex:T5"))
    assert(!TopicId.isValid("openalex:K5"))
  }

  // ---- match candidates (match-candidate-v1) ------------------------------------------------

  private val CandDblpRecord = "journals/scholarchain-synthetic/VarnquistQO21"
  private val CandDoi = "10.5555/scholarchain-synthetic.0001"
  private val SideMentionDblp = s"mention:dblp:$CandDblpRecord#1|dblp|$CandDblpRecord"
  private val SideMentionCrossref = s"mention:crossref:$CandDoi#1|crossref|$CandDoi"
  private val SideWorkDblp = s"doi:$CandDoi|dblp|$CandDblpRecord"
  private val SideWorkCrossref = s"doi:$CandDoi|crossref|$CandDoi"
  private val CandResearcherKnown =
    "cand-01aa08bfef7dc08772dae203ddabe414fbf021c4990a9f412a4c7f684b0a5472"
  private val CandWorkKnown =
    "cand-53adc665881f5efa6a1062145e2c7ed8c5c674b917a0e88728a2a7192840c10d"
  private val CandBlockingV2Known =
    "cand-7b364a132a5deb8ed74429d3bfeee5e67174564d98082aba2210c62fcdd98ea7"

  test("match candidate ID known answers, independent of side order") {
    import scholarchain.core.model.MatchEntityKind.{Researcher, Work}
    assertEquals(
      right(MatchCandidateId.of(Researcher, SideMentionDblp, SideMentionCrossref, "blocking-v1")),
      CandResearcherKnown
    )
    assertEquals(
      right(MatchCandidateId.of(Researcher, SideMentionCrossref, SideMentionDblp, "blocking-v1")),
      CandResearcherKnown
    )
    assertEquals(
      right(MatchCandidateId.of(Work, SideWorkDblp, SideWorkCrossref, "blocking-v1")),
      CandWorkKnown
    )
    assertEquals(
      right(MatchCandidateId.of(Researcher, SideMentionDblp, SideMentionCrossref, "blocking-v2")),
      CandBlockingV2Known
    )
  }

  test("match candidate ID formula is frozen: tag, kind, ordered side keys, blocking policy") {
    assertEquals(MatchCandidateId.DomainTag, "scholarchain:match-candidate:v1")
    assertEquals(MatchCandidateId.Prefix, "cand-")
    assert(IdOrdering.compare(SideMentionCrossref, SideMentionDblp) < 0)
    assertEquals(
      CandResearcherKnown,
      "cand-" + Hashing.digest(
        "scholarchain:match-candidate:v1",
        Vector(
          Hashing.str("RESEARCHER"),
          Hashing.str(SideMentionCrossref),
          Hashing.str(SideMentionDblp),
          Hashing.str("blocking-v1")
        )
      )
    )
  }

  test("match candidate side key is <id>|<source>|<sourceRecordId>; the ID ignores features") {
    import scholarchain.core.model.{CandidateRef, MatchCandidate, MatchEntityKind}
    assertEquals(CandidateRef.key(Fixtures.SideDblpMention), SideMentionDblp)
    assertEquals(CandidateRef.key(Fixtures.SideCrossrefWork), SideWorkCrossref)
    assertEquals(Fixtures.ResearcherCandidate.candidateId, CandResearcherKnown)
    assertEquals(Fixtures.WorkCandidate.candidateId, CandWorkKnown)
    val refeaturized = right(
      MatchCandidate.create(
        MatchEntityKind.Researcher,
        Fixtures.SideCrossrefMention,
        Fixtures.SideDblpMention,
        Map("other" -> 2.0),
        Vector("R|x|y"),
        "blocking-v1",
        "match-features-v2",
        Fixtures.CandidateProvenance
      )
    )
    assertEquals(refeaturized.candidateId, CandResearcherKnown)
  }

  test("match candidate ID rejects self-pairs, empty sides, and bad policy versions") {
    import scholarchain.core.model.MatchEntityKind.Researcher
    assert(MatchCandidateId.of(Researcher, SideMentionDblp, SideMentionDblp, "blocking-v1").isLeft)
    assert(MatchCandidateId.of(Researcher, "", SideMentionDblp, "blocking-v1").isLeft)
    assert(
      MatchCandidateId.of(Researcher, SideMentionCrossref, SideMentionDblp, "blocking").isLeft
    )
    assert(MatchCandidateId.isValid(CandResearcherKnown))
    assert(!MatchCandidateId.isValid("cand-" + "A" * 64))
    assert(!MatchCandidateId.isValid("candidate-" + "0" * 64))
  }
}

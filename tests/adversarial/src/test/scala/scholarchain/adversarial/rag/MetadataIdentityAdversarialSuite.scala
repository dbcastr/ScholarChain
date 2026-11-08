package scholarchain.adversarial.rag

import scholarchain.adversarial.support.{GraphWorld, RepoConfig}
import scholarchain.core.ids.{ContentHash, NameKey, ResearcherId}
import scholarchain.core.model.{
  IdentityOutcomeStatus, Provenance, QueryOperation, QueryPlan, SourceSnapshot, SourceType,
  TimeWindow
}
import scholarchain.rag.render.{
  InstitutionSummaryInput, NamedRef, RenderProvenance, ResearcherProfileInput, Templates,
  TopicSummaryInput, WorkRef, WorkSummaryInput
}
import scholarchain.rag.units.{RagRun, SemanticUnits, UnitRejectCode}
import scholarchain.rag.workflow.{
  AffiliationRef, DirectoryLookup, GraphBinding, ResearcherCandidate, ResearcherDirectory,
  ResearcherResolver, WorkflowConfig
}
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.ResearcherNameMarker

/**
 * Missing topic, institution, abstract and researcher-profile metadata (rag renderings never invent
 * a missing value; inputs without provenance are refused), and common-name researcher resolution at
 * query time (a shared name is never silently resolved to one researcher).
 */
class MetadataIdentityAdversarialSuite extends munit.FunSuite {

  private val Run = RagRun("run-" + "c" * 64, "run-" + "a" * 64)
  private val Prov = RenderProvenance.of(SourceType.Dblp, "2026-10-03", "dblp:journals/adv/W1")
  private val W = TimeWindow(2015, 2026)
  private val Ada = ResearcherId.fromOrcid("0000-0002-1825-0097").get

  // ---------------------------------------------------------------------------------------------
  // Missing metadata
  // ---------------------------------------------------------------------------------------------

  test(
    "missing profile metadata: no name, topics, institutions, works or coauthors renders 'none recorded'"
  ) {
    val in = ResearcherProfileInput(
      Ada,
      None,
      W,
      "collaboration-metrics-v1",
      None,
      Vector.empty,
      Vector.empty,
      Vector.empty,
      Vector.empty,
      Prov
    )
    val r = Templates.researcher(in).fold(e => fail(e.mkString("; ")), identity)
    val t = r.text.text
    assert(t.startsWith(s"Researcher profile: $Ada ($Ada)."), t)
    assert(t.contains("Research topics: none recorded."), t)
    assert(t.contains("Institutions: none recorded."), t)
    assert(t.contains("Representative works: none recorded."), t)
    assert(t.contains("Example coauthors in this window: none recorded."), t)
    assertEquals(r.evidenceRefs, Vector(Ada), "nothing but the researcher is referenced")
    assertEquals(r.communityId, None)
    assert(SemanticUnits.render(Run, in).isRight)
  }

  test(
    "missing work metadata: an unknown year and venue are stated as not recorded, never guessed"
  ) {
    val in = WorkSummaryInput(
      WorkRef("dblp:journals/adv/W1", "A Title", None, None),
      Vector.empty,
      Vector.empty,
      Prov
    )
    val t = Templates.work(in).fold(e => fail(e.mkString("; ")), identity).text.text
    assert(t.contains("Year: not recorded."), t)
    assert(t.contains("Venue: not recorded."), t)
    assert(t.contains("Authors: none resolved."), t)
    assert(t.contains("Topics: none recorded."), t)
    assert(!t.exists(_.isDigit), s"no number may appear: $t")
  }

  test("missing topic and institution metadata: empty lists and no country code invent nothing") {
    val topic = TopicSummaryInput(
      NamedRef("openalex:T101", "Graph analytics"),
      Vector.empty,
      Vector.empty,
      Vector.empty,
      Prov
    )
    val tt = Templates.topic(topic).fold(e => fail(e.mkString("; ")), identity).text.text
    assertEquals(
      tt,
      "Topic: Graph analytics. Example works: none recorded. Researchers working on this topic: none recorded. " +
        "Institutions active in this topic: none recorded."
    )
    val inst = InstitutionSummaryInput(
      NamedRef("ror:02mhbdp94", "Example University"),
      None,
      Vector.empty,
      Vector.empty,
      Vector.empty,
      Prov
    )
    val it = Templates.institution(inst).fold(e => fail(e.mkString("; ")), identity).text.text
    assertEquals(
      it,
      "Institution: Example University. Research topics of affiliated researchers: none recorded. " +
        "Affiliated researchers (examples): none recorded. Representative works: none recorded."
    )
  }

  test("missing names are refused (an empty literal), not rendered as blanks") {
    val blankTopic = TopicSummaryInput(
      NamedRef("openalex:T101", " ​ "),
      Vector.empty,
      Vector.empty,
      Vector.empty,
      Prov
    )
    assert(Templates.topic(blankTopic).isLeft)
    val nullTopics = ResearcherProfileInput(
      Ada,
      None,
      W,
      "collaboration-metrics-v1",
      None,
      null,
      Vector.empty,
      Vector.empty,
      Vector.empty,
      Prov
    )
    assert(
      Templates.researcher(nullTopics).isLeft,
      "null is refused; only an empty list means 'none'"
    )
    val nullYear = WorkSummaryInput(
      WorkRef("dblp:journals/adv/W1", "A Title", null, None),
      Vector.empty,
      Vector.empty,
      Prov
    )
    assert(Templates.work(nullYear).isLeft)
  }

  test(
    "missing provenance: a rendering input without sources or record IDs is MISSING_PROVENANCE"
  ) {
    val noSources = RenderProvenance(Vector.empty, Vector("x"))
    val noIds =
      RenderProvenance(Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")), Vector.empty)
    val badSnapshot =
      RenderProvenance(Vector(SourceSnapshot(SourceType.Dblp, "yesterday")), Vector("x"))
    Vector(noSources, noIds, badSnapshot, null).foreach { p =>
      val in = TopicSummaryInput(
        NamedRef("openalex:T101", "Graph analytics"),
        Vector.empty,
        Vector.empty,
        Vector.empty,
        p
      )
      assertEquals(
        SemanticUnits.render(Run, in).left.map(_.code),
        Left(UnitRejectCode.MissingProvenance),
        s"$p"
      )
    }
  }

  test(
    "missing abstract: an empty or whitespace-only abstract is refused, never embedded as empty"
  ) {
    val permitted = scholarchain.rag.chunk.AbstractPermission(
      "abstract-permission-test-v1",
      Set(SourceType.Crossref)
    )
    Vector("", "   ", "​⁠").foreach { text =>
      val in = scholarchain.rag.units.AbstractInput(
        "dblp:journals/adv/W1",
        SourceType.Crossref,
        text,
        Prov
      )
      val r = SemanticUnits.abstractChunks(
        Run,
        in,
        scholarchain.rag.chunk.ChunkingPolicy.AbstractV1,
        permitted
      )
      assertEquals(r.left.map(_.code), Left(UnitRejectCode.ChunkingFailed), s"'$text'")
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Common-name researcher resolution at query time
  // ---------------------------------------------------------------------------------------------

  private lazy val cfg: WorkflowConfig = WorkflowConfig.from(
    RepoConfig.services.scholarChain,
    GraphBinding.of(
      "run-" + "a" * 64,
      RepoConfig.graphPolicyVersion,
      RepoConfig.metricVersion,
      Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03"))
    )
      .fold(e => fail(e), identity)
  ).fold(e => fail(e), identity)

  private val ErRun = "run-" + "b" * 64

  private def cand(
      i: Int,
      confidence: Double = 0.99,
      affiliation: Option[(String, Option[String])] = None,
      policy: String = cfg.erPolicyVersion
  )
      : ResearcherCandidate = {
    val id = GraphWorld.rid(s"WeiWang$i")
    ResearcherCandidate(
      id,
      "Wei Wang",
      Vector(s"mention:dblp:journals/adv/WeiWang$i#1"),
      false,
      affiliation.map { case (inst, name) => AffiliationRef(inst, name) }.toVector,
      confidence,
      policy,
      ErRun,
      s"s3://graph-bucket/er/run=$ErRun/researchers.jsonl",
      Provenance.canonical(
        Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")),
        Vector(id),
        ErRun,
        "entity-resolution.resolve",
        policy,
        None
      )
    )
  }

  private def marker(key: String): ResearcherNameMarker = ResearcherNameMarker(
    ResearcherNameMarker.SchemaVersion,
    key,
    "marker-" + "1" * 8,
    None,
    "NOT_ACCEPTED",
    cfg.erPolicyVersion,
    ErRun,
    s"s3://graph-bucket/er/run=$ErRun/markers.jsonl",
    Provenance.canonical(
      Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")),
      Vector(key),
      ErRun,
      "storage.name-index",
      "name-index-v1",
      None
    )
  )

  /** A directory answering one name key with fixed candidates and markers. */
  private final class Dir(
      byKey: Map[String, (Vector[ResearcherCandidate], Vector[ResearcherNameMarker])],
      fail: Option[StorageError] = None
  ) extends ResearcherDirectory {
    var lookups = Vector.empty[String]
    def candidatesByName(nameKey: String, limit: Int): Either[StorageError, DirectoryLookup] = {
      lookups :+= nameKey
      fail.toLeft {
        val (cs, ms) = byKey.getOrElse(nameKey, (Vector.empty, Vector.empty))
        val ms2 = ms.take(limit)
        DirectoryLookup(nameKey, limit, cs.take(limit - ms2.size), ms2)
      }
    }
    def candidateById(researcherId: String): Either[StorageError, Option[ResearcherCandidate]] =
      Right(byKey.values.flatMap(_._1).find(_.researcherId == researcherId))
  }

  private def plan(names: Vector[String], institutions: Vector[String] = Vector.empty): QueryPlan =
    QueryPlan(
      QueryPlan.SchemaVersion,
      "qry-adv-resolver-1",
      "query-planner-v1",
      ContentHash.ofText("q"),
      None,
      None,
      Vector(QueryOperation.DirectCoauthors),
      Some(W),
      names,
      Vector.empty,
      Vector.empty,
      institutions,
      Vector.empty,
      None,
      50,
      10,
      3
    )

  private lazy val graph =
    GraphWorld.reader(GraphWorld.plan(Vector.empty, Vector.empty, Vector.empty).toOption.get)
  private val key = NameKey.of("Wei Wang").get

  private def resolve(d: ResearcherDirectory, p: QueryPlan) =
    new ResearcherResolver(d, graph, cfg).resolve(p)

  test(
    "common name: five researchers named Wei Wang are AMBIGUOUS; none is chosen, all are listed"
  ) {
    val d = new Dir(Map(key -> ((1 to 5).map(cand(_)).toVector, Vector.empty)))
    val r = resolve(d, plan(Vector("Wei Wang"))).resolutions.head
    assertEquals(r.status, IdentityOutcomeStatus.Ambiguous)
    assertEquals(r.chosen, None)
    assertEquals(r.candidates.size, 5)
  }

  test(
    "common name: spelling, case and diacritic variants meet on the same key and stay ambiguous"
  ) {
    val d = new Dir(Map(key -> ((1 to 3).map(cand(_)).toVector, Vector.empty)))
    val variants =
      Vector("wei wang", "WEI WANG", "Wéi Wáng", "Wei  Wang", "Ｗｅｉ Ｗａｎｇ", "Wei Wang 0001")
    val out = resolve(d, plan(variants.take(4))).resolutions ++
      resolve(d, plan(variants.drop(4))).resolutions
    assertEquals(
      out.map(_.status).distinct,
      Vector(IdentityOutcomeStatus.Ambiguous),
      out.map(r => r.query -> r.status).toString
    )
    assertEquals(d.lookups.distinct, Vector(key))
  }

  test("common name: a single remaining candidate with a homonym marker is never resolved") {
    val d = new Dir(Map(key -> (Vector(cand(1)), Vector(marker(key)))))
    val r = resolve(d, plan(Vector("Wei Wang"))).resolutions.head
    assertEquals(r.status, IdentityOutcomeStatus.Ambiguous)
    assertEquals(r.chosen, None)
    assertEquals(r.markers.size, 1)
  }

  test("common name: a full candidate page is 'possibly more' and never resolves, even to one") {
    val limit = cfg.settings.resolverCandidateLimit
    val many = (1 to limit + 5).map(cand(_)).toVector
    val r =
      resolve(new Dir(Map(key -> (many, Vector.empty))), plan(Vector("Wei Wang"))).resolutions.head
    assertEquals(r.status, IdentityOutcomeStatus.Ambiguous)
    assertEquals(r.candidates.size, limit)
  }

  test(
    "common name: a unique candidate below the accept threshold is LOW_CONFIDENCE, not resolved"
  ) {
    val r = resolve(
      new Dir(Map(key -> (Vector(cand(1, confidence = 0.5)), Vector.empty))),
      plan(Vector("Wei Wang"))
    ).resolutions.head
    assertEquals(r.status, IdentityOutcomeStatus.LowConfidence)
    assertEquals(r.chosen, None)
  }

  test(
    "common name: context narrows only when exactly one candidate matches the named institution"
  ) {
    val c1 = cand(1, affiliation = Some("ror:02mhbdp94" -> Some("Example University")))
    val c2 = cand(2, affiliation = Some("ror:03yrm5c26" -> Some("Other Institute")))
    val c3 = cand(3, affiliation = Some("ror:04aaaaa11" -> None))
    val d = new Dir(Map(key -> (Vector(c1, c2, c3), Vector.empty)))
    val one = resolve(d, plan(Vector("Wei Wang"), Vector("example university"))).resolutions.head
    assertEquals(one.status, IdentityOutcomeStatus.Resolved)
    assertEquals(one.chosen, Some(c1.researcherId))
    val none = resolve(d, plan(Vector("Wei Wang"), Vector("Unknown College"))).resolutions.head
    assertEquals(none.status, IdentityOutcomeStatus.Ambiguous)
    // A missing affiliation name is never matched or invented.
    val f3 = none.candidates.find(_.researcherId == c3.researcherId).get
    assertEquals(f3.affiliations.map(_.name), Vector(None))
  }

  test(
    "common name: a candidate of another ER policy or a failed lookup is LOOKUP_FAILED, never chosen"
  ) {
    // The fixture policy and the configured policy must differ, or this is not a negative case.
    assertNotEquals("er-v9", cfg.erPolicyVersion)
    val other = resolve(
      new Dir(Map(key -> (Vector(cand(1, policy = "er-v9")), Vector.empty))),
      plan(Vector("Wei Wang"))
    ).resolutions.head
    assertEquals(other.status, IdentityOutcomeStatus.LookupFailed)
    assertEquals(other.chosen, None)
    val down = resolve(
      new Dir(Map.empty, Some(StorageError.Timeout("slow"))),
      plan(Vector("Wei Wang"))
    ).resolutions.head
    assertEquals(down.status, IdentityOutcomeStatus.LookupFailed)
    assertEquals(down.chosen, None)
  }

  test("confusables: a Cyrillic look-alike name does not resolve to the Latin researcher") {
    val latin = NameKey.of("Ada Lovelace").get
    val d = new Dir(Map(latin -> (Vector(cand(7)), Vector.empty)))
    val cyr = "Аdа Lovelаce" // Cyrillic A and a
    assertNotEquals(NameKey.of(cyr), Some(latin))
    val r = resolve(d, plan(Vector(cyr))).resolutions.head
    assertEquals(r.status, IdentityOutcomeStatus.NotFound)
    assertEquals(r.chosen, None)
  }
}

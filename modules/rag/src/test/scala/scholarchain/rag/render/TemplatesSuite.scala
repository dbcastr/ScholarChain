package scholarchain.rag.render

import scholarchain.core.ids.VersionLabel
import scholarchain.core.model.{SourceType, TimeWindow}
import scholarchain.rag.RagFixtures
import scholarchain.rag.RagFixtures.r
import scholarchain.rag.text.TextNormalization
import scholarchain.storage.vectors.VectorIndexCatalog

class TemplatesSuite extends munit.FunSuite {

  private val prov = RenderProvenance.of(SourceType.Dblp, "2026-10-01", "rec-1")

  private def alice: ResearcherProfileInput =
    RagFixtures.inputs.collect {
      case i: ResearcherProfileInput if i.researcherId == r("alice").id => i
    }.head

  test("golden output: researcher-profile-template-v1 for the fixture researcher Alice") {
    val expected =
      s"Researcher profile: Alice Marlowe (${r("alice").id}). Analysis window 2015 to 2026. " +
        "Research topics: Quantum error correction; Query optimization; Surface codes. " +
        "Institutions: Institute for Quantum Computing. Representative works: " +
        "\"Lattice surgery for topological quantum memories\" (2022, Quantum Information Letters); " +
        "\"Quantum algorithms for database search\" (2021, Journal of Data Management); " +
        "\"Fault tolerant surface code decoding with neural decoders\" (2019, Quantum Information " +
        "Letters). Example coauthors in this window: Bruno Okafor; Carmen Diaz. Descriptive " +
        "context only. Exact counts, paths, components, communities, bridge and k-core values " +
        "are in the graph and metric stores."
    val rendering = Templates.researcher(alice).toOption.get
    assertEquals(rendering.text.text, expected)
    assertEquals(rendering.template.templateId, "researcher-profile-template-v1")
    assertEquals(rendering.window, Some(TimeWindow(2015, 2026)))
    assertEquals(rendering.communityId, Some("comm-quantum-2015-2026"))
    assertEquals(rendering.metricVersion, "researcher-metrics-v1")
  }

  test("golden output: collaboration-path, work-summary, topic and institution templates") {
    val rendered = RagFixtures.inputs.map(Templates.render(_).toOption.get)
    def one(t: TemplateSpec, entity: String) =
      rendered.find(x => x.template == t && x.entityId == entity).get.text.text
    assertEquals(
      one(Templates.CollaborationPath, RagFixtures.PathAliceToEsther),
      "Collaboration path (path-2015-2026-alice-esther) from Alice Marlowe to Esther Nakamura. " +
        "Analysis window 2015 to 2026. Route: Alice Marlowe -> Carmen Diaz -> Esther Nakamura. " +
        "Links: Alice Marlowe and Carmen Diaz coauthored \"Quantum algorithms for database " +
        "search\" (2021); Carmen Diaz and Esther Nakamura coauthored \"Query engines for protein " +
        "structure databases\" (2022). Descriptive rendering of a verified path. The " +
        "authoritative path, its length and its edges are in the graph store."
    )
    assertEquals(
      one(Templates.WorkSummary, "openalex:W1005"),
      "Representative paper: \"Learned cardinality estimation for cost based optimizers\". " +
        "Year: 2020. Venue: Journal of Data Management. Authors: Dmitri Volkov. Topics: Query " +
        "optimization."
    )
    assertEquals(
      one(Templates.TopicSummary, "openalex:T106"),
      "Topic: Molecular dynamics. Example works: \"Molecular dynamics sampling of membrane " +
        "channels\" (2020, Bioinformatics Methods). Researchers working on this topic: Felix " +
        "Andersen. Institutions active in this topic: Center for Computational Biology."
    )
    assert(
      one(Templates.InstitutionSummary, "openalex:I204").startsWith(
        "Institution: Network Science Institute (NL). Research topics of affiliated " +
          "researchers: Community detection; Graph neural networks. Affiliated researchers " +
          "(examples): Greta Lindqvist; Hector Ramos."
      )
    )
    assert(
      one(Templates.CommunityProfile, "comm-networks-2015-2026").startsWith(
        "Collaboration community profile: comm-networks-2015-2026. Analysis window 2015 to " +
          "2026. Example members: Greta Lindqvist; Hector Ramos. Topics among members: " +
          "Community detection; Graph neural networks."
      )
    )
  }

  test("same input, byte-identical output; permuted lists render the same bytes") {
    val a = alice
    val permuted = a.copy(
      topics = a.topics.reverse,
      institutions = a.institutions.reverse,
      works = a.works.reverse,
      coauthors = a.coauthors.reverse ++ a.coauthors
    )
    val bytes = Templates.researcher(a).toOption.get.text.text.getBytes("UTF-8")
    (1 to 3).foreach(_ =>
      assert(java.util.Arrays.equals(
        Templates.researcher(a).toOption.get.text.text.getBytes("UTF-8"),
        bytes
      ))
    )
    assertEquals(Templates.researcher(permuted).toOption.get.text.text, new String(bytes, "UTF-8"))
  }

  test("template IDs are version labels and summary-version tokens; document types are stored") {
    Templates.All.foreach { t =>
      assert(VersionLabel.isValid(t.templateId), t.templateId)
      assert(t.templateId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}"))
      assert(VectorIndexCatalog.DocumentTypes.contains(t.documentType), t.documentType)
    }
    assertEquals(Templates.All.map(_.templateId).distinct.size, 6)
  }

  test("source strings are Unicode-normalized; quotes in titles cannot close the quotation") {
    val in = WorkSummaryInput(
      WorkRef("openalex:W9", "A \"quoted\"‮ title\nwith é", Some(2020), Some("Venue​ X")),
      Vector(NamedRef(r("alice").id, "Alíce\tM.")),
      Vector.empty,
      prov
    )
    val text = Templates.work(in).toOption.get.text.text
    assertEquals(
      text,
      "Representative paper: \"A 'quoted' title with é\". Year: 2020. Venue: Venue X. " +
        "Authors: Alíce M.. Topics: none recorded."
    )
  }

  test("lists are cut to the template bounds and the cut is reported") {
    val many = (1 to 20).toVector.map(i => NamedRef(s"openalex:T${500 + i}", f"Topic $i%02d"))
    val in = alice.copy(topics = many)
    val out = Templates.researcher(in).toOption.get
    assertEquals(out.truncatedLists, Vector("topics: 20 -> 8"))
    assert(out.text.text.contains("Topic 01; Topic 02") && !out.text.text.contains("Topic 09"))
  }

  test("worst-case rendering stays within the rendered-text bound and the model input limit") {
    val longName = "N" * 500
    val longTitle = "T" * 2000
    val in = ResearcherProfileInput(
      r("alice").id,
      Some(longName),
      TimeWindow(2015, 2026),
      "researcher-metrics-v1",
      Some("c" * 256),
      (1 to 30).toVector.map(i => NamedRef(s"openalex:T${i}", longName)),
      (1 to 30).toVector.map(i => NamedRef(s"openalex:I${i}", longName)),
      (1 to 30).toVector.map(i =>
        WorkRef(s"openalex:W$i", longTitle, Some(2000 + i % 20), Some(longName))
      ),
      RagFixtures.researchers.map(x => NamedRef(x.id, longName)),
      prov
    )
    val out = Templates.researcher(in).toOption.get
    val n = TextNormalization.codePointLength(out.text.text)
    assert(n <= Templates.MaxRenderedCodePoints, s"$n code points")
    assert(out.text.text.length < 50000)
  }

  test("malformed IDs, windows and versions are rejected with reasons") {
    assert(Templates.researcher(alice.copy(researcherId =
      "alice"
    )).left.exists(_.exists(_.contains("researcherId"))))
    assert(Templates.researcher(alice.copy(window = TimeWindow(2026, 2015))).isLeft)
    assert(Templates.researcher(alice.copy(window = TimeWindow(15, 26))).isLeft)
    assert(Templates.researcher(alice.copy(metricVersion = "has space")).isLeft)
    assert(Templates.researcher(alice.copy(topics = Vector(NamedRef("ror:bad id", "x")))).isLeft)
    assert(Templates.researcher(alice.copy(coauthors =
      Vector(NamedRef(r("bruno").id, "​"))
    )).isLeft)
  }

  test("inputs without provenance are rejected, not defaulted") {
    val noSources = alice.copy(provenance = RenderProvenance(Vector.empty, Vector("x")))
    val noRecords = alice.copy(provenance = RenderProvenance(prov.sources, Vector.empty))
    val nullProv = alice.copy(provenance = null)
    Vector(noSources, noRecords, nullProv).foreach(i =>
      assert(
        Templates.researcher(i).left.exists(_.exists(_.startsWith("provenance"))),
        i.provenance
      )
    )
  }

  test("paths keep their order and reject malformed shapes") {
    val path = RagFixtures.inputs.collect { case p: CollaborationPathInput => p }.head
    assert(Templates.path(path.copy(hops = path.hops.take(1))).isLeft, "hop count must match")
    assert(Templates.path(path.copy(
      researchers = path.researchers :+ path.researchers.head,
      hops = path.hops :+ path.hops.head
    )).isLeft)
    assert(Templates.path(path.copy(
      researchers = path.researchers.take(1),
      hops = Vector.empty
    )).isLeft)
    val reversed = Templates.path(path.copy(
      researchers = path.researchers.reverse,
      hops = path.hops.reverse
    )).toOption.get
    assert(reversed.text.text.contains("Route: Esther Nakamura -> Carmen Diaz -> Alice Marlowe."))
  }
}

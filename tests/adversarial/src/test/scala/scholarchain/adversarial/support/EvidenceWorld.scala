package scholarchain.adversarial.support

import scholarchain.core.ids.{
  ChunkId, CoauthorEdgeId, ContentHash, EvidenceBundleId, EvidenceId, ResearcherId
}
import scholarchain.core.model.{
  CollaborationMetric, EvidenceBundle, EvidenceItem, EvidenceType, Provenance, SourceSnapshot,
  SourceType, TimeWindow
}
import scholarchain.rag.workflow.{
  EdgeFact, EvidenceBuilder, MetricFact, NamedId, SourcedFact, SynthAssertion, SynthClaim
}

/**
 * A small evidence bundle built with rag's own EvidenceBuilder from deterministic facts (one metric
 * record for Ada, one coauthor edge Ada-Bo) plus one semantic (vector) item, for claim-verification
 * attacks. All values are fixed and known.
 */
object EvidenceWorld {
  val RunId: String = "run-" + "a1" * 32
  val QueryId = "qry-adv-evidence-1"
  val W: TimeWindow = TimeWindow(2015, 2026)
  val Ada: String = ResearcherId.fromOrcid("0000-0002-1825-0097").get
  val Bo: String = ResearcherId.fromOrcid("0000-0002-1694-233X").get
  val Sources: Vector[SourceSnapshot] = Vector(SourceSnapshot(SourceType.Dblp, "2026-10-01"))
  val Work = "doi:10.1145/3448016.3457550"

  def prov(producer: String, version: String, ids: String*): Provenance =
    Provenance.canonical(Sources, ids.toVector, RunId, producer, version, None)

  val metric: MetricFact = MetricFact(
    MetricFact.Kind,
    Ada,
    W,
    RepoConfig.metricVersion,
    5L,
    3L,
    7L,
    1.4,
    3L,
    Vector(Work),
    4.5,
    "component-1",
    12L,
    None,
    None,
    None,
    None,
    Some(2),
    // researcher-metrics-v2 completeness: nothing left out, both measure families exact.
    0L,
    Vector.empty,
    0L,
    None,
    true,
    true,
    Vector.empty,
    None
  )

  val edge: EdgeFact = EdgeFact(
    EdgeFact.Kind,
    CoauthorEdgeId.of(Ada, Bo, 2015, 2026, RepoConfig.graphPolicyVersion).toOption.get,
    if (scholarchain.core.ids.IdOrdering.compare(Ada, Bo) < 0) Ada else Bo,
    if (scholarchain.core.ids.IdOrdering.compare(Ada, Bo) < 0) Bo else Ada,
    W,
    RepoConfig.graphPolicyVersion,
    2L,
    Some(2017),
    Some(2021),
    Vector(Work),
    Vector(NamedId(Ada, "Ada Lovelace"), NamedId(Bo, "Bo Chen")).sortBy(_.id)
  )

  def item(f: scholarchain.rag.workflow.Fact): EvidenceItem =
    EvidenceBuilder.item(SourcedFact(
      f,
      s"s3://graph-bucket/graph/run=$RunId/x.jsonl",
      prov("spark", "spark-v1", Ada)
    ))
      .fold(e => throw new IllegalStateException(e), identity)

  val metricItem: EvidenceItem = item(metric)
  val edgeItem: EvidenceItem = item(edge)

  /** A retrieved (vector) researcher profile whose text states counts: data, never evidence. */
  def semanticItem(text: String): EvidenceItem = {
    val chunk = ChunkId.of(
      Ada,
      "researcher-profile-template-v1",
      "researcher-profile",
      None,
      ContentHash.ofText(text)
    )
      .toOption.get
    EvidenceItem(
      EvidenceItem.SchemaVersion,
      EvidenceId.of(EvidenceType.ResearcherProfile, chunk, RunId).toOption.get,
      EvidenceType.ResearcherProfile,
      chunk,
      Vector(Ada),
      None,
      s"s3://rag-bucket/rag/semantic-text/run=$RunId/$chunk.json",
      Some(chunk),
      None,
      None,
      Some(0.12),
      Some(text),
      prov("rag.render", "researcher-profile-template-v1", chunk)
    )
  }

  def bundle(
      graph: Vector[EvidenceItem],
      semantic: Vector[EvidenceItem] = Vector.empty
  ): EvidenceBundle = {
    val ids = (graph ++ semantic).map(_.evidenceId)
    EvidenceBundle(
      EvidenceBundle.SchemaVersion,
      EvidenceBundleId.of(QueryId, ids).toOption.get,
      QueryId,
      RunId,
      EvidenceBuilder.Version,
      Vector(Ada),
      graph,
      semantic
    )
  }

  def metricAssertion(
      value: Double,
      window: TimeWindow = W,
      m: CollaborationMetric = CollaborationMetric.DistinctCoauthorCount
  )
      : SynthAssertion =
    SynthAssertion(
      "METRIC_VALUE",
      Vector(Ada),
      Some(m),
      Some(window),
      Some(value),
      None,
      None,
      None,
      None
    )

  def edgeAssertion(a: String = Ada, b: String = Bo): SynthAssertion =
    SynthAssertion("COAUTHOR_EDGE", Vector(a, b), None, Some(W), None, None, None, None, None)

  def claim(text: String, evidence: Vector[String], assertions: SynthAssertion*): SynthClaim =
    SynthClaim("claim-1", text, evidence, assertions.toVector)

  /** A well-formed but fabricated evidence ID (valid shape, not in any bundle). */
  val FakeEvidenceId: String = "ev-" + "0123456789abcdef" * 4
}

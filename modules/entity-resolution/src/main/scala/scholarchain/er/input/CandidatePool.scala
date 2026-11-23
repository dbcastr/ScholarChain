package scholarchain.er.input

import scholarchain.core.model.{CandidateRef, MatchCandidate, Provenance, SourceSnapshot}

/**
 * Value-preserving deduplication of decoded match candidates (`er-input-io-v1`).
 *
 * A decoded candidate repeats strings that every other candidate also holds: schema and policy
 * versions, Hadoop feature names, block keys, snapshot dates, run ID, producer, and the mention,
 * source record and work IDs it shares with every other candidate of the same mention. The JSON
 * decoder allocates each of them anew, which made strings and boxed doubles about half of the
 * resolver's heap (Phase 15 scale probe). The pool replaces every repeated string with one shared
 * instance and every +0.0 or 1.0 feature value with one shared box.
 *
 * The result is equal (`==`) to the decoded record, field by field; only the number of objects in
 * memory changes. No value is altered, added or dropped. The candidate ID, unique per candidate, is
 * not pooled. One pool serves one export read and is then discarded.
 */
final class CandidatePool {
  private val strings = new java.util.HashMap[String, String]
  private val ZeroBox: AnyRef = java.lang.Double.valueOf(0.0)
  private val OneBox: AnyRef = java.lang.Double.valueOf(1.0)

  /** The shared instance equal to `s`. */
  def apply(s: String): String = {
    val prior = strings.putIfAbsent(s, s)
    if (prior == null) s else prior
  }

  /** Distinct strings held. */
  def size: Int = strings.size

  private def ref(r: CandidateRef): CandidateRef =
    CandidateRef(apply(r.id), r.source, apply(r.sourceRecordId), apply(r.workId))

  private def provenance(p: Provenance): Provenance =
    Provenance(
      p.sources.map(s => SourceSnapshot(s.source, apply(s.snapshot))),
      p.sourceRecordIds.map(apply),
      apply(p.runId),
      apply(p.producer),
      apply(p.producerVersion),
      p.contentHash
    )

  // +0.0 only: -0.0 is a different JSON value and keeps its own box.
  private def box(d: Double): AnyRef =
    if (d == 1.0) OneBox
    else if (java.lang.Double.doubleToRawLongBits(d) == 0L) ZeroBox
    else java.lang.Double.valueOf(d)

  private def features(m: Map[String, Double]): Map[String, Double] =
    // Map values are boxed at run time; sharing the box needs the erased view of the map.
    m.map { case (k, v) => (apply(k), box(v)) }.asInstanceOf[Map[String, Double]]

  val candidate: MatchCandidate => MatchCandidate = c =>
    MatchCandidate(
      apply(c.schemaVersion),
      c.candidateId,
      c.entityKind,
      ref(c.a),
      ref(c.b),
      features(c.features),
      c.blockKeys.map(apply),
      apply(c.blockingPolicyVersion),
      apply(c.featurePolicyVersion),
      provenance(c.provenance)
    )
}

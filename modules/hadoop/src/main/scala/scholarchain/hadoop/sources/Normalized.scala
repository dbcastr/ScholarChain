package scholarchain.hadoop.sources

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.{
  Institution,
  Provenance,
  SourceSnapshot,
  SourceType,
  Topic,
  Venue,
  WorkRecord
}
import scholarchain.core.validation.{Validator, Violation}
import scholarchain.core.model.{
  CitationLink,
  RejectRecord,
  RejectViolation,
  ResearcherProfileEvidence,
  WorkAbstract
}
import scholarchain.hadoop.mr.Counters

/**
 * Output of a dataset normalizer for one input record. Normalizers are pure: they return emissions
 * and counter increments, and the mapper applies them.
 *
 * `rank` orders competing versions of a shared entity (venue, institution, topic) during
 * consolidation: 0 = the dataset's own entity record (for example an OpenAlex institution), 1 = an
 * entity derived from a work that references it.
 */
sealed trait Emission
object Emission {
  final case class Work(w: WorkRecord) extends Emission
  final case class VenueRec(v: Venue, rank: Int) extends Emission
  final case class InstitutionRec(i: Institution, rank: Int) extends Emission
  final case class TopicRec(t: Topic, rank: Int) extends Emission
  final case class Profile(p: ResearcherProfileEvidence) extends Emission
  final case class Citation(c: CitationLink) extends Emission
  final case class Abstract(a: WorkAbstract) extends Emission
  final case class Reject(r: RejectRecord) extends Emission
}

final case class NormalizeResult(emissions: Vector[Emission], counters: Vector[String]) {
  def ++(o: NormalizeResult): NormalizeResult =
    NormalizeResult(emissions ++ o.emissions, counters ++ o.counters)
}

/** The input record a normalizer is working on, plus the run settings it needs. */
final case class SourceInput(
    source: SourceType,
    snapshot: String,
    runId: String,
    inputFile: String,
    inputLocator: String,
    raw: String,
    rawBytes: Array[Byte],
    maxExcerptChars: Int
) {
  lazy val contentHash: String = ContentHash.ofBytes(rawBytes)

  def provenance(sourceRecordId: String, producer: String, version: String): Provenance =
    Provenance.canonical(
      Vector(SourceSnapshot(source, snapshot)),
      Vector(sourceRecordId),
      runId,
      producer,
      version,
      Some(contentHash)
    )

  def reject(
      producer: String,
      version: String,
      sourceRecordId: Option[String],
      reasonCode: String,
      violations: Vector[RejectViolation],
      recordRetained: Boolean = false
  ): RejectRecord = {
    // Every string of a reject is well-formed Unicode (UTF-8 cannot carry an unpaired surrogate,
    // and core rejects such strings): paths can quote JSON object keys and messages quote raw
    // values, so both are repaired with U+FFFD. A source record ID is an identifier and is never
    // repaired: an ill-formed one is withheld and reported as a violation instead.
    val srid = sourceRecordId.filter(NormalizeSupport.isWellFormed)
    val sridViolation = sourceRecordId.filterNot(NormalizeSupport.isWellFormed).map(s =>
      RejectViolation(
        "sourceRecordId",
        NormalizeSupport.MalformedText,
        s"source record ID '${s.take(200)}' contains an unpaired UTF-16 surrogate; withheld"
      )
    )
    RejectRecord(
      RejectRecord.SchemaVersion,
      "normalize",
      source,
      snapshot,
      inputFile,
      inputLocator,
      srid,
      reasonCode,
      (violations ++ sridViolation).map(v =>
        RejectViolation(
          NormalizeSupport.wellFormed(v.path),
          v.code,
          NormalizeSupport.wellFormed(v.message)
        )
      ),
      recordRetained,
      NormalizeSupport.wellFormed(NormalizeSupport.excerpt(raw, maxExcerptChars)),
      rawBytes.length.toLong,
      contentHash,
      runId,
      producer,
      version
    )
  }
}

/** Shared helpers for normalizers. */
object NormalizeSupport {

  /**
   * At most `max` UTF-16 units of `raw`, never ending in the high half of a surrogate pair: when
   * the cut would split a pair, the excerpt is one unit shorter.
   */
  def excerpt(raw: String, max: Int): String =
    if (raw.length <= max) raw
    else if (max > 0 && Character.isHighSurrogate(raw.charAt(max - 1))) raw.substring(0, max - 1)
    else raw.substring(0, math.max(0, max))

  /**
   * `s` with every unpaired surrogate replaced by U+FFFD. Violation messages quote raw values cut
   * with `take`, which can split a pair; Hadoop `Text` would otherwise mangle them on write.
   */
  def wellFormed(s: String): String = {
    var i = 0
    var sb: java.lang.StringBuilder = null
    while (i < s.length) {
      val c = s.charAt(i)
      val paired =
        if (Character.isHighSurrogate(c))
          i + 1 < s.length && Character.isLowSurrogate(s.charAt(i + 1))
        else !Character.isLowSurrogate(c)
      if (!paired && sb == null) sb = new java.lang.StringBuilder(s.length).append(s, 0, i)
      if (sb != null) {
        if (paired && Character.isHighSurrogate(c)) sb.append(c).append(s.charAt(i + 1)): Unit
        else sb.append(if (paired) c else '\ufffd'): Unit
      }
      i += (if (paired && Character.isHighSurrogate(c)) 2 else 1)
    }
    if (sb == null) s else sb.toString
  }

  /** True when `s` has no unpaired UTF-16 surrogate (so it has an exact UTF-8 encoding). */
  def isWellFormed(s: String): Boolean = wellFormed(s) eq s

  /** Reason code of a string that is not well-formed Unicode (an unpaired UTF-16 surrogate). */
  val MalformedText = "MALFORMED_TEXT"

  /** Counter name `<dataset>.<KIND>`. */
  def counter(source: SourceType, kind: String): String = s"${source.wire}.$kind"

  def violation(path: String, code: String, message: String): RejectViolation =
    RejectViolation(path, code, message)

  def fromCore(vs: Vector[Violation]): Vector[RejectViolation] =
    vs.map(v => RejectViolation(v.path, v.code, v.message))

  /** A whole-record reject with its counters (`REJECTED` plus the reason counter). */
  def rejected(source: SourceType, r: RejectRecord, reasonCounter: String): NormalizeResult =
    NormalizeResult(
      Vector(Emission.Reject(r)),
      Vector(counter(source, Counters.Rejected), counter(source, reasonCounter))
    )

  /** Reason code of a present field with the wrong JSON type or shape. */
  val WrongFieldType = "WRONG_FIELD_TYPE"

  /**
   * A value reject for a present field of the wrong type or shape inside a retained record: the
   * field is treated as absent on the record and counted as INVALID_VALUE.
   */
  def fieldReject(source: SourceType, r: RejectRecord): NormalizeResult =
    NormalizeResult(Vector(Emission.Reject(r)), Vector(counter(source, Counters.InvalidValue)))

  /**
   * A derived entity that fails its core contract: written as a reject (record retained, reason
   * DERIVED_CONTRACT_VIOLATION) and counted as DERIVED_REJECTED, never filtered silently.
   */
  def derivedReject(
      in: SourceInput,
      producer: String,
      version: String,
      sourceRecordId: String,
      entityPath: String,
      vs: Vector[Violation]
  ): NormalizeResult =
    NormalizeResult(
      Vector(
        Emission.Reject(
          in.reject(
            producer,
            version,
            Some(sourceRecordId),
            "DERIVED_CONTRACT_VIOLATION",
            vs.map(v =>
              RejectViolation(
                if (v.path.isEmpty) entityPath else s"$entityPath.${v.path}",
                v.code,
                v.message
              )
            ),
            recordRetained = true
          )
        )
      ),
      Vector(counter(in.source, Counters.DerivedRejected))
    )

  /**
   * Checks a derived entity against its core contract: `Right(entity)` when valid, otherwise `Left`
   * with a [[derivedReject]] to add to the result. Normalizers never filter silently.
   */
  def checkDerived[A](
      in: SourceInput,
      producer: String,
      version: String,
      sourceRecordId: String,
      entityPath: String,
      a: A
  )(implicit v: Validator[A]): Either[NormalizeResult, A] = {
    val vs = v.validate(a)
    if (vs.isEmpty) Right(a)
    else Left(derivedReject(in, producer, version, sourceRecordId, entityPath, vs))
  }

  /**
   * True when a derived entity passes its core contract, without recording anything. Normalizers
   * use it to decide whether a record may reference the entity (`venueId`, `institutionIds`,
   * `topicIds`, `abstractTextRef`) before the record itself is validated; the failure is reported
   * later through [[RejectCollector.keep]] when the record is retained, so it is never silent.
   */
  def passes[A](a: A)(implicit v: Validator[A]): Boolean = v.validate(a).isEmpty

  /** A value-level reject inside a retained record (counted as INVALID_IDENTIFIER). */
  def valueReject(source: SourceType, r: RejectRecord): NormalizeResult =
    NormalizeResult(Vector(Emission.Reject(r)), Vector(counter(source, Counters.InvalidIdentifier)))
}

/**
 * The value-level rejects of one input record, held until the record's outcome is known (policy
 * `reject-folding-v1`, shared by every normalizer):
 *
 *   - the record is retained ([[accept]]): each held reject is written on its own, with
 *     `recordRetained = true` and its counter (INVALID_IDENTIFIER, INVALID_VALUE, or
 *     DERIVED_REJECTED);
 *   - the record is wholly rejected ([[reject]]): exactly one reject is written, with
 *     `recordRetained = false`, the whole-record reason, and the whole-record counters (REJECTED
 *     plus the reason counter). The held rejects are not written or counted separately; their
 *     violations are folded into the whole-record reject after its own violations, so no
 *     information is lost and no reject claims that a rejected record was retained.
 *
 * One instance per input record; not shared across records or tasks.
 */
final class RejectCollector(
    in: SourceInput,
    producer: String,
    version: String,
    sourceRecordId: Option[String]
) {
  import NormalizeSupport.*

  private val held = Vector.newBuilder[NormalizeResult]

  /** An invalid identifier value inside the record (counted as INVALID_IDENTIFIER if retained). */
  def identifier(path: String, reason: String, msg: String): Unit = {
    held += valueReject(in.source, retainedReject(path, reason, msg))
    ()
  }

  /** A wrongly typed or malformed field value (counted as INVALID_VALUE if retained). */
  def field(path: String, reason: String, msg: String): Unit = {
    held += fieldReject(in.source, retainedReject(path, reason, msg))
    ()
  }

  /** A present field of the wrong JSON type or shape: WRONG_FIELD_TYPE at `path`. */
  def wrongType(path: String, description: String): Unit =
    field(path, WrongFieldType, s"$path is $description")

  /** Typed JSON accessors whose wrong-type reports become [[wrongType]] rejects here. */
  val json: TypedFields = new TypedFields((path, description) => wrongType(path, description))

  /** Checks a derived entity; a failure is held as a DERIVED_CONTRACT_VIOLATION reject. */
  def keep[A: Validator](path: String, a: A): Option[A] =
    checkDerived(in, producer, version, sourceRecordId.getOrElse(""), path, a) match {
      case Right(ok) => Some(ok)
      case Left(r) => held += r; None
    }

  private def retainedReject(path: String, reason: String, msg: String): RejectRecord =
    in.reject(
      producer,
      version,
      sourceRecordId,
      reason,
      Vector(violation(path, reason, msg)),
      recordRetained = true
    )

  /** The record is retained: the held rejects plus `emissions` and the ACCEPTED counter. */
  def accept(emissions: Vector[Emission]): NormalizeResult =
    held.result().foldLeft(NormalizeResult(Vector.empty, Vector.empty))(_ ++ _) ++
      NormalizeResult(emissions, Vector(counter(in.source, Counters.Accepted)))

  /** The violations of every held reject, in the order they were found. */
  def heldViolations: Vector[RejectViolation] =
    held.result().flatMap(_.emissions).collect { case Emission.Reject(r) => r.violations }.flatten

  /**
   * The record is wholly rejected: one reject with `reason` and `violations` followed by every held
   * violation, counted as REJECTED and `reasonCounter`.
   */
  def reject(
      reason: String,
      reasonCounter: String,
      violations: Vector[RejectViolation]
  ): NormalizeResult =
    rejected(
      in.source,
      in.reject(producer, version, sourceRecordId, reason, violations ++ heldViolations),
      reasonCounter
    )
}

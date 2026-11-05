package scholarchain.storage.common

import upickle.default.{macroRW, write, ReadWriter}

/** Stable reason codes of storage rejects. Consumers match on these, never on `detail`. */
object RejectCode {
  val MalformedRow = "MALFORMED_ROW"
  val MissingProvenance = "MISSING_PROVENANCE"
  val ContractViolation = "CONTRACT_VIOLATION"
  val RunMismatch = "RUN_MISMATCH"
  val MissingEndpoint = "MISSING_ENDPOINT"
  val MissingEvidence = "MISSING_EVIDENCE"
  val DuplicateKey = "DUPLICATE_KEY"
  val ConflictingDuplicate = "CONFLICTING_DUPLICATE"
  val ExcludedSource = "EXCLUDED_SOURCE"
  val MetadataMissing = "METADATA_MISSING"
  val MetadataMalformed = "METADATA_MALFORMED"
  val MetadataTooLarge = "METADATA_TOO_LARGE"
  val DimensionMismatch = "DIMENSION_MISMATCH"
  val NonFiniteVector = "NON_FINITE_VECTOR"
  val Oversize = "OVERSIZE"
  val ExistingConflict = "EXISTING_CONFLICT"
  val ServiceRejected = "SERVICE_REJECTED"
  val RetriesExhausted = "RETRIES_EXHAUSTED"
  val KeyTextMismatch = "KEY_TEXT_MISMATCH"
  val BudgetExhausted = "BUDGET_EXHAUSTED"
  val MalformedMessage = "MALFORMED_MESSAGE"
  val ModelMismatch = "MODEL_MISMATCH"
  val TextMissing = "TEXT_MISSING"
  val TextMismatch = "TEXT_MISMATCH"
  val EmbedRejected = "EMBED_REJECTED"
  val TransientFailure = "TRANSIENT_FAILURE"

  /** A metadata refresh found no stored vector under the key (it must be embedded instead). */
  val VectorMissing = "VECTOR_MISSING"

  /** An ER record or decision was produced under another ER policy version than the load's. */
  val PolicyMismatch = "POLICY_MISMATCH"

  /** A researcher has an assignment decision that is not ACCEPTED (it is not name-indexed). */
  val NotAccepted = "NOT_ACCEPTED"

  /** A researcher's assignment decisions do not cover all of its mentions (or there are none). */
  val DecisionsIncomplete = "DECISIONS_INCOMPLETE"

  /** A name has no `name-key-v1` key, or its key exceeds the index's key bound (not indexed). */
  val NameKeyUnavailable = "NAME_KEY_UNAVAILABLE"

  /**
   * A researcher or row excluded from the name index has name keys but no name marker could be
   * built for it (no readable source provenance, or the marker does not validate).
   */
  val MarkerUnavailable = "MARKER_UNAVAILABLE"
}

/**
 * One record a loader refused, with enough identity to find it again. `recordKey` is the record's
 * stable ID when it could be read, otherwise the row location; `payloadHash` is the content hash of
 * the raw row when available. Rejected records are written to the reports zone, never dropped.
 */
final case class RejectedRecord(
    schemaVersion: String,
    target: String,
    dataset: String,
    recordKey: String,
    codes: Vector[String],
    detail: String,
    runId: Option[String],
    payloadHash: Option[String]
)

object RejectedRecord {
  val SchemaVersion = "storage-reject-v1"
  implicit val rw: ReadWriter[RejectedRecord] = macroRW

  def of(
      target: String,
      dataset: String,
      recordKey: String,
      codes: Vector[String],
      detail: String,
      runId: Option[String],
      payloadHash: Option[String]
  ): RejectedRecord =
    RejectedRecord(
      SchemaVersion,
      target,
      dataset,
      recordKey,
      codes.distinct.sorted,
      detail,
      runId,
      payloadHash
    )

  /** JSON Lines, one reject per line, in the order given. */
  def toJsonLines(rs: Vector[RejectedRecord]): String =
    rs.map(r => write(r)).mkString("", "\n", if (rs.isEmpty) "" else "\n")
}

/** Where loaders put records they refuse. */
trait RejectSink {
  def reject(r: RejectedRecord): Unit
}

/** Collects rejects in memory (bounded loads, tests); the loader writes them to S3 at the end. */
final class CollectingRejectSink extends RejectSink {
  private val buf = Vector.newBuilder[RejectedRecord]
  private var n = 0
  def reject(r: RejectedRecord): Unit = synchronized {
    buf += r
    n += 1
  }
  def all: Vector[RejectedRecord] = synchronized(buf.result())
  def count: Int = synchronized(n)
}

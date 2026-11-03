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

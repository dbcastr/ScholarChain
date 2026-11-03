package scholarchain.storage.rows

import scala.util.control.NonFatal

import scholarchain.core.ids.ContentHash
import scholarchain.storage.common.{RejectCode, RejectedRecord}

/** One input row, as a JSON tree, with a human-findable location (`file:line`). */
final case class SourceRow(location: String, value: ujson.Value) {
  def payloadHash: String = ContentHash.ofText(ujson.write(value))
}

/** Why a row could not become a record. Turned into a [[RejectedRecord]] by the loader. */
final case class RowError(
    recordKey: String,
    codes: Vector[String],
    detail: String,
    runId: Option[String],
    payloadHash: Option[String]
) {
  def toReject(target: String, dataset: String): RejectedRecord =
    RejectedRecord.of(target, dataset, recordKey, codes, detail, runId, payloadHash)
}

/**
 * A format-neutral source of rows. Loaders consume JSON trees whose field names and shapes are the
 * Spark export row schemas (see [[SparkExportRows]]); how the trees are produced (JSON Lines today,
 * a Parquet reader or a Spark-side JSON export later) does not reach the loaders.
 */
trait RowSource {
  def dataset: String
  def open(): Iterator[Either[RowError, SourceRow]]
}

object RowSource {

  /** In-memory rows (tests, bounded loads). */
  def fromValues(name: String, values: Vector[ujson.Value]): RowSource = new RowSource {
    val dataset: String = name
    def open(): Iterator[Either[RowError, SourceRow]] =
      values.iterator.zipWithIndex.map { case (v, i) => Right(SourceRow(s"$name:${i + 1}", v)) }
  }

  /**
   * JSON Lines: one JSON object per line, UTF-8; blank lines are skipped. A line that is not JSON
   * becomes a MALFORMED_ROW error with its location and hash, never a silent skip.
   */
  def jsonLines(name: String, file: String, lines: () => Iterator[String]): RowSource =
    new RowSource {
      val dataset: String = name
      def open(): Iterator[Either[RowError, SourceRow]] =
        lines().zipWithIndex.filter(_._1.trim.nonEmpty).map { case (line, i) =>
          val loc = s"$file:${i + 1}"
          try Right(SourceRow(loc, ujson.read(line)))
          catch {
            case NonFatal(e) =>
              Left(
                RowError(
                  loc,
                  Vector(RejectCode.MalformedRow),
                  s"not JSON: ${e.getClass.getSimpleName}",
                  None,
                  Some(ContentHash.ofText(line))
                )
              )
          }
        }
    }
}

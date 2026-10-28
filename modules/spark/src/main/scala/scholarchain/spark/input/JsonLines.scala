package scholarchain.spark.input

import scala.reflect.ClassTag

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.functions.{col, input_file_name}
import org.apache.spark.sql.SparkSession
import org.apache.spark.storage.StorageLevel
import scholarchain.core.ids.ContentHash
import scholarchain.core.json.CodecError

/**
 * One input line that failed its core contract. It is counted and written, never defaulted and
 * never silently dropped. `fields` and `codes` come from the contract violations; the offending
 * text itself is not copied here, only its content hash, so a reject record cannot leak a malformed
 * payload into the graph outputs.
 */
final case class InputReject(
    dataset: String,
    file: String,
    recordHash: String,
    codes: Vector[String],
    fields: Vector[String]
)

/** The valid records and the rejects of one input dataset. */
final case class Decoded[A](dataset: String, records: RDD[A], rejects: RDD[InputReject])

/**
 * Distributed reader for the JSON Lines datasets that the Hadoop and entity-resolution stages
 * publish. Every line is decoded through `CoreJson` (schema-version check, strict unknown-key
 * rejection, then the record's validator), so a record that does not satisfy its core contract
 * never enters the graph.
 *
 * Partitioning: `spark.read.text` splits the part files; the decode is a narrow map, so this stage
 * has no shuffle. The decoded RDD is persisted because both the records and the rejects are
 * consumed, and the parse must not run twice.
 *
 * Serialization note: `decode` must be a function that captures nothing (for example
 * `s => CoreJson.decode[WorkRecord](s)`, whose codec and validator are fields of the record's
 * companion object). Passing a closure over a captured validator instance would not be
 * serializable.
 */
object JsonLines {

  def read[A: ClassTag](
      spark: SparkSession,
      dataset: String,
      paths: Vector[String],
      decode: String => Either[CodecError, A]
  ): Decoded[A] =
    if (paths.isEmpty)
      Decoded(
        dataset,
        spark.sparkContext.emptyRDD[A],
        spark.sparkContext.emptyRDD[InputReject]
      )
    else {
      val name = dataset
      val rows = spark.read
        .text(paths: _*)
        .select(col("value").as("line"), input_file_name().as("file"))
        .rdd
        .map(r => (r.getString(0), r.getString(1)))
      val parsed: RDD[Either[InputReject, A]] = rows
        .flatMap { case (line, file) =>
          if (line == null || line.trim.isEmpty) None
          else
            decode(line) match {
              case Right(a) => Some(Right(a))
              case Left(err) =>
                Some(
                  Left(
                    InputReject(
                      name,
                      file,
                      ContentHash.ofText(line),
                      err.violations.map(_.code).distinct,
                      err.violations.map(_.path).distinct
                    )
                  )
                )
            }
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      Decoded(
        dataset,
        parsed.flatMap(_.toOption),
        parsed.flatMap(e => e.left.toOption)
      )
    }
}

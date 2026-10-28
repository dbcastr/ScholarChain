package scholarchain.spark.exports

import scala.reflect.runtime.universe.TypeTag

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.{Encoder, Encoders, SaveMode, SparkSession}
import org.apache.spark.storage.StorageLevel

/** One exported dataset, as the run's dataset manifest and the load manifests describe it. */
final case class ExportedDataset(
    name: String,
    relativePath: String,
    format: String,
    schemaVersion: String,
    partitionColumns: Seq[String],
    recordCount: Long,
    filePartitions: Int,
    sparkSchemaJson: String
)

/**
 * Job 11: the partitioned Parquet export.
 *
 * Partitioning policy, and why:
 *   - every windowed dataset is partitioned by `windowStartYear` and `windowEndYear`, so a consumer
 *     that answers a question about one window reads only that window's files (partition pruning),
 *     and two windows can never be mixed by a careless read;
 *   - the node, edge, summary, violation and reject datasets are partitioned by their type column
 *     (`nodeType`, `edgeType`, `documentType`, `stage`, `dataset`), which is the column every
 *     downstream loader filters on;
 *   - inside a partition the file count is `sparkAnalytics.outputPartitions`, a configured value,
 *     so the export does not inherit the shuffle partition count and does not produce one file per
 *     task.
 * The repartition before writing is the export's only shuffle.
 *
 * The Spark schema of every dataset is returned with it and recorded in the run's dataset manifest.
 * That is not decoration: a dataset that happens to be empty in a run (no integrity violation, no
 * input reject) writes no Parquet file, so a consumer needs the declared schema to read it. The
 * manifest therefore carries it.
 */
object Exporter {
  val Format = "parquet"

  def write[T <: Product: TypeTag](
      spark: SparkSession,
      rdd: RDD[T],
      name: String,
      relativePath: String,
      schemaVersion: String,
      partitionColumns: Seq[String],
      runDirectory: String,
      outputPartitions: Int
  ): ExportedDataset = {
    implicit val encoder: Encoder[T] = Encoders.product[T]
    val dataset = spark.createDataset(rdd).persist(StorageLevel.MEMORY_AND_DISK)
    val count = dataset.count()
    val path = new org.apache.hadoop.fs.Path(
      new org.apache.hadoop.fs.Path(runDirectory),
      relativePath
    ).toString
    val partitioned = dataset.repartition(outputPartitions)
    val writer = partitioned.write.mode(SaveMode.Overwrite).format(Format)
    if (partitionColumns.nonEmpty) writer.partitionBy(partitionColumns: _*).save(path)
    else writer.save(path)
    val schemaJson = dataset.schema.json
    val _ = dataset.unpersist(false)
    ExportedDataset(
      name,
      relativePath,
      Format,
      schemaVersion,
      partitionColumns,
      count,
      outputPartitions,
      schemaJson
    )
  }
}

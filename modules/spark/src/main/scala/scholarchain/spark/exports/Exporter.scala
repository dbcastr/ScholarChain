package scholarchain.spark.exports

import scala.reflect.runtime.universe.TypeTag

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.{Dataset, Encoder, Encoders, SaveMode, SparkSession}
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
 * Job 11: the partitioned Parquet export, and for the six datasets the Phase 7 loaders read, the
 * JSON Lines load export next to it ([[Exporter.writeWithLoadExport]], [[LoadExport]]).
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
    try parquet(
        dataset,
        name,
        relativePath,
        schemaVersion,
        partitionColumns,
        runDirectory,
        outputPartitions
      )
    finally {
      val _ = dataset.unpersist(false)
    }
  }

  /**
   * The Parquet export of one dataset plus its JSON Lines load export ([[LoadExport]]), both
   * written from one persisted dataset, so the two cannot drift apart by recomputation.
   *
   * The record count the load export must match is read back from the Parquet files just written
   * (with the declared schema, so an empty dataset reads as zero rows), not taken from the count
   * before writing: the check is against what a Parquet reader of the run directory will see.
   * Throws [[scholarchain.spark.graph.RunInvariantFailure]] on any mismatch or unencodable row.
   */
  def writeWithLoadExport[T <: Product: TypeTag](
      spark: SparkSession,
      rdd: RDD[T],
      name: String,
      relativePath: String,
      schemaVersion: String,
      partitionColumns: Seq[String],
      runDirectory: String,
      outputPartitions: Int,
      sortKeyName: String,
      sortKey: T => String
  ): (ExportedDataset, LoadExportedDataset) = {
    implicit val encoder: Encoder[T] = Encoders.product[T]
    val dataset = spark.createDataset(rdd).persist(StorageLevel.MEMORY_AND_DISK)
    try {
      val exported = parquet(
        dataset,
        name,
        relativePath,
        schemaVersion,
        partitionColumns,
        runDirectory,
        outputPartitions
      )
      val parquetCount = spark.read
        .schema(dataset.schema)
        .format(Format)
        .load(pathOf(runDirectory, relativePath))
        .count()
      if (parquetCount != exported.recordCount)
        throw new scholarchain.spark.graph.RunInvariantFailure(
          scholarchain.spark.graph.IntegrityCode.LoadExportCountMismatch,
          s"$name: ${exported.recordCount} rows were exported but the Parquet files hold " +
            s"$parquetCount"
        )
      val load = LoadExport.write(
        spark,
        dataset.rdd,
        name,
        schemaVersion,
        relativePath,
        sortKeyName,
        sortKey,
        runDirectory,
        outputPartitions,
        parquetCount
      )
      (exported, load)
    } finally {
      val _ = dataset.unpersist(false)
    }
  }

  private def pathOf(runDirectory: String, relativePath: String): String =
    new org.apache.hadoop.fs.Path(
      new org.apache.hadoop.fs.Path(runDirectory),
      relativePath
    ).toString

  private def parquet[T](
      dataset: Dataset[T],
      name: String,
      relativePath: String,
      schemaVersion: String,
      partitionColumns: Seq[String],
      runDirectory: String,
      outputPartitions: Int
  ): ExportedDataset = {
    val count = dataset.count()
    val path = pathOf(runDirectory, relativePath)
    val partitioned = dataset.repartition(outputPartitions)
    val writer = partitioned.write.mode(SaveMode.Overwrite).format(Format)
    if (partitionColumns.nonEmpty) writer.partitionBy(partitionColumns: _*).save(path)
    else writer.save(path)
    ExportedDataset(
      name,
      relativePath,
      Format,
      schemaVersion,
      partitionColumns,
      count,
      outputPartitions,
      dataset.schema.json
    )
  }
}

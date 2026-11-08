package scholarchain.spark.fixtures

import java.io.{BufferedReader, ByteArrayInputStream, InputStreamReader}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.GZIPInputStream

import scala.jdk.CollectionConverters.*

/**
 * Reads a load export the way an independent consumer would: plain file bytes, `java.util.zip`, and
 * `ujson`, with no Spark or Hadoop API. It also states, as data, the record shapes that
 * storage-engineer's `SparkExportRows` decoder requires (modules/storage
 * `rows/SparkExportRows.scala` is the source of truth; this is a mirror for the Spark-side contract
 * tests, not a dependency).
 */
object LoadExportFiles {

  def sha256(bytes: Array[Byte]): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  def lines(bytes: Array[Byte]): Vector[String] = {
    val reader = new BufferedReader(
      new InputStreamReader(
        new GZIPInputStream(new ByteArrayInputStream(bytes)),
        StandardCharsets.UTF_8
      )
    )
    try reader.lines().iterator().asScala.toVector
    finally reader.close()
  }

  def lines(file: Path): Vector[String] = lines(Files.readAllBytes(file))

  /** The visible files of a directory (no hidden checksum sidecars), by name. */
  def visibleFiles(dir: Path): Vector[String] =
    if (!Files.isDirectory(dir)) Vector.empty
    else {
      val stream = Files.list(dir)
      try
        stream.iterator().asScala.toVector
          .map(_.getFileName.toString)
          .filterNot(_.startsWith("."))
          .sorted
      finally stream.close()
    }

  val ProvenanceKeys: Set[String] =
    Set("sources", "sourceRecordIds", "runId", "producer", "producerVersion", "contentHash")

  /** The exact key set storage's decoder accepts for each dataset. */
  val StorageKeys: Map[String, Set[String]] = Map(
    "graph-nodes" ->
      Set("schemaVersion", "nodeId", "nodeType", "properties", "runId", "provenance"),
    "graph-edges" -> Set(
      "schemaVersion",
      "edgeId",
      "edgeType",
      "fromId",
      "toId",
      "policyVersion",
      "sourceEvidence",
      "properties",
      "runId",
      "provenance"
    ),
    "coauthor-edges" -> Set(
      "schemaVersion",
      "edgeId",
      "researcherA",
      "researcherB",
      "windowStartYear",
      "windowEndYear",
      "policyVersion",
      "jointPublicationCount",
      "firstCollaborationYear",
      "lastCollaborationYear",
      "representativeWorkIds",
      "supportingWorkIdsRef",
      "runId",
      "provenance"
    ),
    "researcher-metrics" -> Set(
      "schemaVersion",
      "researcherId",
      "windowStartYear",
      "windowEndYear",
      "metricVersion",
      "publicationCount",
      "distinctCoauthorCount",
      "totalCoauthorOccurrences",
      "averageCoauthorsPerPaper",
      "maximumCoauthorsOnOnePaper",
      "maximumTeamWorkIds",
      "weightedDegree",
      "componentId",
      "componentSize",
      "communityId",
      "bridgeMetricName",
      "bridgeScore",
      "coreness",
      "unexpandedTeamWorkCount",
      "unexpandedTeamWorkIds",
      "unexpandedCoauthorOccurrences",
      "pairExpansionLimit",
      "degreeMeasuresComplete",
      "structuralMeasuresComplete",
      "communitySize",
      "graphPolicyVersion",
      "runId",
      "provenance"
    ),
    "semantic-summaries" -> Set(
      "schemaVersion",
      "chunkId",
      "entityId",
      "text",
      "textHash",
      "summaryVersion",
      "metricVersion",
      "evidenceRefs",
      "windowStartYear",
      "windowEndYear",
      "runId",
      "provenance",
      "documentType"
    ),
    "supporting-work-ids" -> Set(
      "schemaVersion",
      "edgeId",
      "researcherA",
      "researcherB",
      "workId",
      "year",
      "runId",
      "provenance",
      "windowStartYear",
      "windowEndYear"
    )
  )

  /** The partition columns `partitionBy` removes from the Parquet data files of each dataset. */
  val PartitionColumns: Map[String, Set[String]] = Map(
    "graph-nodes" -> Set("nodeType"),
    "graph-edges" -> Set("edgeType"),
    "coauthor-edges" -> Set("windowStartYear", "windowEndYear"),
    "researcher-metrics" -> Set("windowStartYear", "windowEndYear"),
    "semantic-summaries" -> Set("documentType"),
    "supporting-work-ids" -> Set("windowStartYear", "windowEndYear")
  )

  /**
   * The JSON-type rule storage's decoder applies to the six `researcher-metrics-v2` completeness
   * fields before the `core` read (modules/storage `SparkExportRows.completenessTypes`, mirrored):
   * integral numbers for the counts, an array of strings for the work IDs, an integral number or
   * null for the limit, JSON booleans for the flags. Returns the offending `key=type` entries.
   */
  def completenessTypeErrors(record: ujson.Value): Vector[String] = {
    def integral(v: ujson.Value): Boolean = v match {
      case ujson.Num(n) => n == math.rint(n) && !n.isInfinite
      case _ => false
    }
    val checks: Vector[(String, ujson.Value => Boolean)] = Vector(
      "unexpandedTeamWorkCount" -> integral,
      "unexpandedTeamWorkIds" -> (v => v.arrOpt.exists(_.forall(_.strOpt.isDefined))),
      "unexpandedCoauthorOccurrences" -> integral,
      "pairExpansionLimit" -> (v => v.isNull || integral(v)),
      "degreeMeasuresComplete" -> (v => v.boolOpt.isDefined),
      "structuralMeasuresComplete" -> (v => v.boolOpt.isDefined)
    )
    checks.collect {
      case (k, ok) if !record.obj.get(k).exists(ok) => s"$k=${record.obj.get(k)}"
    }
  }

  /**
   * A load-export record rebuilt into the `core` JSON shape the way storage's decoder does it: the
   * listed keys copied, and provenance `sources` turned from `<type>/<snapshot>` strings back into
   * `{source, snapshot}` objects.
   */
  def coreShape(row: ujson.Value, keys: Vector[String]): ujson.Value = {
    val p = row("provenance")
    val provenance = ujson.Obj()
    provenance.value.update(
      "sources",
      ujson.Arr.from(p("sources").arr.map { s =>
        val str = s.str
        val slash = str.indexOf('/')
        ujson.Obj("source" -> str.substring(0, slash), "snapshot" -> str.substring(slash + 1))
      })
    )
    Vector("sourceRecordIds", "runId", "producer", "producerVersion", "contentHash")
      .foreach(k => provenance.value.update(k, p(k)))
    val out = ujson.Obj()
    keys.foreach(k => out.value.update(k, row(k)))
    out.value.update("provenance", provenance)
    out
  }
}

package scholarchain.spark.input

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scholarchain.core.json.CoreJson
import scholarchain.core.model.WorkRecord
import scholarchain.spark.SparkFixture
import scholarchain.spark.fixtures.{CollaborationFixture, Upstream, WorkSpec}
import scholarchain.spark.io.PathIo

/**
 * The upstream data contracts. This stage reads other owners' outputs only through their committed
 * contracts, so a manifest version, a dataset name, or a schema version this job does not support
 * is an error naming the problem, never a best-effort parse.
 */
class InputContractSuite extends munit.FunSuite {
  private val spark = SparkFixture.spark
  private val io = new PathIo(spark.sparkContext.hadoopConfiguration)
  private val built = Upstream.build(CollaborationFixture.Specs)

  test("the Hadoop export manifest is read from the manifest, not from hardcoded paths") {
    val root = SparkFixture.tempDirectory("manifest")
    val runDir = Upstream.writeHadoopRun(root, built)
    val inputs = HadoopExport
      .read(spark, io, runDir.toString)
      .fold(e => fail(s"manifest read failed: $e"), identity)
    assertEquals(inputs.runId, built.hadoopRunId)
    assertEquals(inputs.works.count(), built.works.size.toLong)
    assertEquals(inputs.mentions.count(), built.mentions.size.toLong)
    assertEquals(inputs.pairCandidates.count(), built.pairs.size.toLong)
    assertEquals(inputs.authorships.count(), built.authorships.size.toLong)
    assertEquals(inputs.teams.count(), built.teams.size.toLong)
    assertEquals(inputs.rejects.count(), 0L)
    assertEquals(inputs.snapshots, Upstream.Snapshots)
    assertEquals(inputs.manifest.partitionPolicy, "partition-sha256-v1")
    assert(inputs.manifest.get("works").exists(_.files.nonEmpty))
  }

  test("an unsupported manifest schema version is refused") {
    val error = HadoopExport
      .parseManifest(
        """{"schemaVersion":"graph-export-manifest-v9","runId":"run-x","datasets":[]}"""
      )
      .swap
      .getOrElse("")
    assert(error.contains("unsupported"), error)
    assert(error.contains("graph-export-manifest-v1"), error)
  }

  test("a missing dataset and a wrong schema version are both refused by name") {
    val manifest = HadoopExport
      .parseManifest(
        ujson
          .write(
            ujson.Obj(
              "schemaVersion" -> "graph-export-manifest-v1",
              "runId" -> "run-x",
              "partitionPolicy" -> "partition-sha256-v1",
              "partitionKeySyntax" -> "partition-key-template-v1",
              "datasets" -> ujson.Arr(
                ujson.Obj(
                  "name" -> "works",
                  "path" -> "normalize/works",
                  "schemaVersion" -> "work-v1",
                  "partitionKey" -> "{workId}",
                  "reducers" -> 1,
                  "files" -> ujson.Arr(ujson.Str("part-r-00000"))
                )
              )
            )
          )
      )
      .fold(e => fail(e), identity)
    val problems = HadoopExport.checkDatasets(manifest)
    assert(problems.exists(_.contains("'works' has schema 'work-v1'")), problems.mkString("; "))
    assert(problems.exists(_.contains("no dataset 'author-mentions'")), problems.mkString("; "))
    assert(problems.exists(_.contains("no dataset 'coauthor-pair-candidates'")))
  }

  test("a run manifest that names a different run is refused") {
    val root = SparkFixture.tempDirectory("runid")
    val runDir = Upstream.writeHadoopRun(root, built)
    val other = Upstream.build(CollaborationFixture.Specs, fixture = "other-v1")
    val _ = Files.write(
      runDir.resolve("run-manifest.json"),
      (CoreJson
        .encode(other.hadoopManifest)
        .fold(e => fail(e.toString), identity) + "\n").getBytes(StandardCharsets.UTF_8)
    )
    val error = HadoopExport.read(spark, io, runDir.toString).swap.getOrElse("")
    assert(error.contains("differs from"), error)
  }

  test("an entity-resolution run without assignments is refused") {
    val root = SparkFixture.tempDirectory("er")
    val runDir = Upstream.writeErRun(root, built)
    val inputs = EntityResolutionRun
      .read(spark, io, runDir.toString)
      .fold(e => fail(s"entity-resolution read failed: $e"), identity)
    assertEquals(inputs.runId, built.erRunId)
    assertEquals(inputs.policyVersion, Upstream.ErPolicyVersion)
    assertEquals(inputs.hadoopRunIds, Vector(built.hadoopRunId))
    assertEquals(inputs.assignments.count(), built.assignments.size.toLong)
    assertEquals(inputs.researchers.count(), built.researchers.size.toLong)

    val stripped = SparkFixture.tempDirectory("er-broken")
    val brokenDir = Upstream.writeErRun(stripped, built)
    Files
      .walk(brokenDir.resolve("assignments"))
      .sorted(java.util.Comparator.reverseOrder[java.nio.file.Path]())
      .forEach(p => Files.delete(p))
    val error = EntityResolutionRun.read(spark, io, brokenDir.toString).swap.getOrElse("")
    assert(error.contains("assignments"), error)
  }

  test("a record that fails its core contract is counted and written, not defaulted") {
    val dir = SparkFixture.tempDirectory("jsonl")
    val valid = CoreJson.encode(built.works.head).fold(e => fail(e.toString), identity)
    val invalid = ujson.read(valid)
    invalid("workId") = ujson.Str("not-a-work-id")
    val file = dir.resolve("part-r-00000")
    val _ = Files.write(
      file,
      Vector(valid, ujson.write(invalid), "", "{not json}")
        .map(_ + "\n")
        .mkString
        .getBytes(StandardCharsets.UTF_8)
    )
    val decoded = JsonLines.read(
      spark,
      "works",
      Vector(file.toString),
      s => CoreJson.decode[WorkRecord](s)
    )
    assertEquals(decoded.records.count(), 1L, "the blank line is skipped, the bad records are not")
    val rejects = decoded.rejects.collect().toVector
    assertEquals(rejects.size, 2)
    assert(rejects.forall(_.dataset == "works"))
    assert(rejects.forall(_.recordHash.startsWith("sha256:")))
    assert(
      rejects.exists(_.codes.contains("MALFORMED_ID")),
      rejects.flatMap(_.codes).mkString(",")
    )
    assert(rejects.exists(_.codes.contains("MALFORMED_JSON")), rejects.map(_.codes).mkString(";"))
  }

  // ---- oversize-teams (oversize-team-v1): works whose pairs Hadoop did not expand ----------------

  /** A 4-author work above a pair-expansion limit of 3, next to the hand-checked fixture. */
  private val oversizeSpec = WorkSpec("conf/big/W4", Some(2020), Vector("Ada", "Zed", "Yan", "Xia"))
  private val withOversize =
    Upstream.build(
      CollaborationFixture.Specs :+ oversizeSpec,
      fixture = "oversize-v1",
      pairExpansionLimit = 3
    )

  test("oversize-teams is a consumed dataset, read through its data contract") {
    assert(HadoopExport.Consumed.contains("oversize-teams" -> "oversize-team-v1"))
    val root = SparkFixture.tempDirectory("oversize")
    val runDir = Upstream.writeHadoopRun(root, withOversize)
    val inputs = HadoopExport
      .read(spark, io, runDir.toString)
      .fold(e => fail(s"manifest read failed: $e"), identity)
    val records = inputs.oversizeTeams.collect().toVector
    assertEquals(
      records.map(r => (r.workId, r.teamSize, r.limit, r.potentialPairs, r.disposition)),
      Vector((Upstream.workId(oversizeSpec.key), 4, 3, 6L, "PAIRS_NOT_EXPANDED"))
    )
    assertEquals(records.head.year, Some(2020))
    assertEquals(records.head.provenance.runId, withOversize.hadoopRunId)
    assertEquals(inputs.rejects.count(), 0L)
    // A local value, so that the Spark closures below do not capture the suite.
    val work = Upstream.workId(oversizeSpec.key)
    assertEquals(
      inputs.pairCandidates.filter(_.workId == work).count(),
      0L,
      "Hadoop writes no pair candidate for an oversize team"
    )
    assertEquals(
      inputs.authorships.filter(_.workId == work).count(),
      4L,
      "but it writes every authorship"
    )
  }

  test("an empty oversize-teams dataset (no part file) reads as no unexpanded work") {
    val root = SparkFixture.tempDirectory("oversize-empty")
    val runDir = Upstream.writeHadoopRun(root, built)
    val inputs = HadoopExport
      .read(spark, io, runDir.toString)
      .fold(e => fail(s"manifest read failed: $e"), identity)
    assertEquals(inputs.manifest.get("oversize-teams").map(_.files), Some(Vector.empty[String]))
    assertEquals(inputs.oversizeTeams.count(), 0L)
  }

  test("a Hadoop export without oversize-teams is refused by name, never read as 'none'") {
    val root = SparkFixture.tempDirectory("oversize-missing")
    val runDir = Upstream.writeHadoopRun(root, withOversize)
    val manifestFile = runDir.resolve(HadoopExport.ManifestFile)
    val manifest = ujson.read(new String(Files.readAllBytes(manifestFile), StandardCharsets.UTF_8))
    manifest("datasets") = ujson.Arr.from(
      manifest("datasets").arr.filterNot(_("name").str == "oversize-teams")
    )
    val _ = Files.write(manifestFile, ujson.write(manifest).getBytes(StandardCharsets.UTF_8))
    val error = HadoopExport.read(spark, io, runDir.toString).swap.getOrElse("")
    assert(error.contains("no dataset 'oversize-teams'"), error)
  }

  test("an oversize-team record that breaks its contract is an input reject, not a default") {
    val valid = CoreJson
      .encode(withOversize.oversizeTeams.head)
      .fold(e => fail(e.toString), identity)
    def variant(f: ujson.Value => Unit): String = {
      val js = ujson.read(valid)
      f(js)
      ujson.write(js)
    }
    // A 3-author team at a limit of 3 (pairs consistent) is not oversize: teamSize must exceed it.
    val notOversize = variant { js =>
      js("teamSize") = ujson.Num(3)
      js("potentialPairs") = ujson.Num(3)
    }
    val wrongPairs = variant(js => js("potentialPairs") = ujson.Num(5))
    val unknownDisposition = variant(js => js("disposition") = ujson.Str("TRUNCATED"))
    val unknownKey = variant(js => js("extra") = ujson.Str("x"))
    val futureVersion = variant(js => js("schemaVersion") = ujson.Str("oversize-team-v2"))
    val dir = SparkFixture.tempDirectory("oversize-jsonl")
    val file = dir.resolve("part-r-00000")
    val _ = Files.write(
      file,
      Vector(valid, notOversize, wrongPairs, unknownDisposition, unknownKey, futureVersion)
        .map(_ + "\n")
        .mkString
        .getBytes(StandardCharsets.UTF_8)
    )
    val decoded = JsonLines.read(
      spark,
      "oversize-teams",
      Vector(file.toString),
      s => CoreJson.decode[OversizeTeamRecord](s)
    )
    assertEquals(decoded.records.count(), 1L)
    val rejects = decoded.rejects.collect().toVector
    assertEquals(rejects.size, 5)
    assert(rejects.forall(_.dataset == "oversize-teams"))
    val byField = rejects.map(r => (r.fields.mkString(","), r.codes.mkString(","))).toSet
    assert(byField.contains(("teamSize", "INCONSISTENT")), byField)
    assert(byField.contains(("potentialPairs", "INCONSISTENT")), byField)
    assert(byField.contains(("disposition", "INVALID_VALUE")), byField)
    assert(byField.contains(("schemaVersion", "UNSUPPORTED_SCHEMA_VERSION")), byField)
    assert(rejects.exists(_.codes.contains("MALFORMED_JSON")), byField)
  }
}

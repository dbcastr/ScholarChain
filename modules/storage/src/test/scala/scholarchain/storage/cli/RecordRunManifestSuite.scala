package scholarchain.storage.cli

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scholarchain.core.config.{ConfigLoader, ScholarChainConfig}
import scholarchain.core.ids.{ContentHash, Hashing, RunId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{RunManifest, SourceSnapshot, SourceType}
import scholarchain.storage.{ConfigFixture, StorageFixtures, StoragePorts}
import scholarchain.storage.common.{Retrier, RetryPolicy, StorageError}
import scholarchain.storage.dynamodb.{
  AttrValue,
  ImmutableWrites,
  InMemoryDynamoStore,
  LogicalTable,
  RunLedgerRepository,
  WriteCondition
}
import scholarchain.storage.dynamodb.Item.Item
import scholarchain.storage.loaders.{ManifestProblem, RunManifestRecorder}
import scholarchain.storage.neptune.{InMemoryNeptuneBulkLoader, NeptuneBulkLoader}
import scholarchain.storage.rows.{ExportProblem, LoadExportFixture, SparkLoadExport}
import scholarchain.storage.s3.{
  InMemoryObjectStore,
  ObjectMetadata,
  ObjectStore,
  PutOutcome,
  S3Location,
  StoredObject
}
import scholarchain.storage.vectors.InMemoryVectorStore

/**
 * Feature tests of `record-run-manifest` ([[RecordRunManifestCommand]], [[RunManifestRecorder]]):
 * the production writer of the RunLedger MANIFEST item the query services bind to. Everything runs
 * through [[LoaderCli.run]] on the in-memory S3 and DynamoDB fakes, with the run directory laid out
 * exactly as the Spark stage writes it (`run-manifest.json` as `CoreJson.encode` bytes, the
 * `load-exports/_manifest.json` commit marker and its `graph-analytics-manifest.json` anchor).
 */
class RecordRunManifestSuite extends munit.FunSuite {
  import StorageFixtures.*

  private lazy val configFile: Path = {
    val in = getClass.getResourceAsStream("/scholarchain/storage/storage-config-v1.yaml")
    val text =
      try in.readAllBytes()
      finally in.close()
    val f = Files.createTempFile("record-run-manifest-config", ".yaml")
    f.toFile.deleteOnExit()
    Files.write(f, text)
  }

  private def env: Map[String, String] =
    ConfigFixture.env + (ConfigLoader.ConfigFileEnvVar -> configFile.toString)

  /**
   * `store` with every `getBytes` of a key ending in one of `failGets`' keys answered by that error
   * instead (the GET of one specific file fails; every other call reaches `store`). The keys and
   * the GETs seen are recorded.
   */
  final class FailingGets(store: ObjectStore, failGets: Map[String, StorageError])
      extends ObjectStore {
    val gets = scala.collection.mutable.ArrayBuffer.empty[String]
    def putIfAbsent(
        location: S3Location,
        bytes: Array[Byte],
        metadata: ObjectMetadata
    ): Either[StorageError, PutOutcome] = store.putIfAbsent(location, bytes, metadata)
    def get(location: S3Location): Either[StorageError, Option[StoredObject]] =
      store.get(location)
    def head(location: S3Location): Either[StorageError, Option[ObjectMetadata]] =
      store.head(location)
    def list(bucket: String, prefix: String, maxKeys: Int)
        : Either[StorageError, Vector[S3Location]] = store.list(bucket, prefix, maxKeys)
    def getBytes(location: S3Location, maxBytes: Long)
        : Either[StorageError, Option[Array[Byte]]] = {
      gets += location.key
      failGets.collectFirst { case (suffix, e) if location.key.endsWith(suffix) => e } match {
        case Some(e) => Left(e)
        case None => store.getBytes(location, maxBytes)
      }
    }
  }

  class Rt(failGets: Map[String, StorageError] = Map.empty) extends LoaderRuntime {
    val fakeClock = new FakeClock(1000000L)
    val recording = new RecordingSleeper(fakeClock)
    val objects = new InMemoryObjectStore(buckets)
    val failing = new FailingGets(objects, failGets)
    val dynamo = new InMemoryDynamoStore
    val vectors = new InMemoryVectorStore(Set(vectorBucket))
    var bulkOpened = 0
    def clock: FakeClock = fakeClock
    def sleeper: RecordingSleeper = recording
    def jitter(): Double = 0.5
    def openPorts(config: ScholarChainConfig): Either[String, (StoragePorts, AutoCloseable)] =
      Right((StoragePorts(failing, dynamo, vectors), new AutoCloseable { def close(): Unit = () }))
    def openBulkLoader(config: ScholarChainConfig)
        : Either[String, (NeptuneBulkLoader, AutoCloseable)] = {
      bulkOpened += 1
      Right((new InMemoryNeptuneBulkLoader(8), new AutoCloseable { def close(): Unit = () }))
    }
    val ledger = new RunLedgerRepository(
      dynamo,
      new Retrier(RetryPolicy.of(2, 1L, 2L, 100L).toOption.get, clock, sleeper, () => 0.5)
    )
    def ledgerItems: Vector[Item] = dynamo.items(LogicalTable.RunLedger)
  }

  final case class Result(code: Int, out: Vector[String], err: Vector[String]) {
    def summary: ujson.Obj = ujson.read(out.last).obj
    def details: ujson.Obj = summary("details").obj
    def long(k: String): Long = summary(k).num.toLong
    def problemCodes: Vector[String] =
      details.value.get("problemCodes").map(_.arr.toVector.map(_.str)).getOrElse(Vector.empty)

    /** The structured log events on standard error. */
    def events: Vector[ujson.Obj] =
      err.filter(_.startsWith("{")).map(l => ujson.read(l).obj)
    def event(name: String): ujson.Obj =
      events.find(_("event").str == name).getOrElse(throw new AssertionError(s"no $name in $err"))
  }

  private def cli(rt: Rt, args: String*): Result = {
    val out = Vector.newBuilder[String]
    val err = Vector.newBuilder[String]
    val code = LoaderCli.run(args.toVector, env, rt, out += _, err += _)
    val r = Result(code, out.result(), err.result())
    assertEquals(r.out.size, 1, s"exactly one summary line: ${r.out}")
    assertEquals(r.summary("exitCode").num.toInt, code)
    assertEquals(r.summary("command").str, RecordRunManifestCommand.name)
    (r.out ++ r.err).foreach { line =>
      assert(!line.contains("configured-loader"), line)
      assert(!line.contains("123456789012"), line)
    }
    r
  }

  // ---- fixtures ---------------------------------------------------------------------------------

  private def runIdOf(s: String): String = "run-" + Hashing.sha256Hex(s.getBytes("UTF-8"))
  private val hadoopRun = runIdOf("hadoop-run")
  private val erRun = runIdOf("er-run")

  private def graphManifest(
      attempt: Int = 1,
      inputs: Vector[String] = Vector(hadoopRun, erRun),
      stage: String = RunManifestRecorder.GraphStage
  ): RunManifest =
    RunManifest
      .create(
        stage,
        "a" * 40,
        ContentHash.ofText("graph-config"),
        Vector(
          SourceSnapshot(SourceType.Dblp, "2026-10-03"),
          SourceSnapshot(SourceType.OpenAlex, "2026-10-01")
        ),
        inputs,
        Map("graphPolicyVersion" -> "graph-policy-v1", "metricVersion" -> "metrics-v2"),
        attempt
      )
      .fold(e => fail(e), identity)

  private val m = graphManifest()
  private def canonical(x: RunManifest): String =
    CoreJson.encode(x).fold(e => fail(e.toString), identity)

  private def runDir(runId: String): S3Location =
    S3Location("graph-bucket", s"graph/spark-graph-analytics/run=$runId/")
  private def manifestUri(runId: String): String = runDir(runId).uri + "run-manifest.json"

  /** The Spark commit marker of `runId` and its anchor (no dataset is needed to commit). */
  private def commitFiles(runId: String): Map[String, Array[Byte]] = {
    val marker = ujson.write(
      ujson.Obj(
        "schemaVersion" -> SparkLoadExport.SchemaVersion,
        "runId" -> runId,
        "format" -> SparkLoadExport.Format,
        "pathsRelativeTo" -> SparkLoadExport.PathsRelativeTo,
        "datasets" -> ujson.Obj()
      )
    ).getBytes(StandardCharsets.UTF_8)
    Map(
      SparkLoadExport.ManifestPath -> marker,
      SparkLoadExport.AnalyticsManifestPath -> LoadExportFixture.analyticsManifest(runId, marker)
    )
  }

  /** Lays out run directory `dirRun` with `manifestBytes` as its run manifest. */
  private def writeRun(
      rt: Rt,
      dirRun: String,
      manifestBytes: Option[Array[Byte]],
      committed: Boolean = true
  ): Unit =
    LoadExportFixture.writeS3(
      rt.objects,
      runDir(dirRun),
      (if (committed) commitFiles(dirRun) else Map.empty[String, Array[Byte]]) ++
        manifestBytes.map(b => "run-manifest.json" -> b)
    )

  private def bytes(s: String): Array[Byte] = s.getBytes(StandardCharsets.UTF_8)

  /** The canonical manifest JSON of `m` with `edit` applied to its object. */
  private def edited(edit: ujson.Obj => Unit): Array[Byte] = {
    val o = ujson.read(canonical(m)) match {
      case x: ujson.Obj => x
      case other => fail(s"canonical manifest is not an object: $other")
    }
    edit(o)
    bytes(ujson.write(o))
  }

  private def args(runId: String, dir: String): Vector[String] =
    Vector("record-run-manifest", "--graph-run-id", runId, "--graph-run-dir", dir)

  private def record(rt: Rt, runId: String = m.runId): Result =
    cli(rt, args(runId, runDir(runId).uri): _*)

  private def expectedItem(x: RunManifest): Item = {
    val json = canonical(x)
    Map(
      "runId" -> AttrValue.S(x.runId),
      "recordKey" -> AttrValue.S("MANIFEST"),
      "pipelineStage" -> AttrValue.S(RunManifestRecorder.GraphStage),
      "stageSortKey" -> AttrValue.S(x.runId),
      "manifestUri" -> AttrValue.S(manifestUri(x.runId)),
      "manifestJson" -> AttrValue.S(json),
      ImmutableWrites.ContentHashAttr -> AttrValue.S(ContentHash.ofText(json))
    )
  }

  private def assertRefused(r: Result, rt: Rt, exit: Int, code: String): Unit = {
    assertEquals(r.code, exit, r.err.mkString("\n"))
    assert(r.problemCodes.contains(code), s"${r.problemCodes} lacks $code; ${r.err}")
    assertEquals(r.details("written").bool, false)
    assertEquals(r.long("loaded"), 0L)
    assertEquals(rt.ledgerItems, Vector.empty, "nothing may be written to the RunLedger")
    val refused = r.event("run_manifest_refused")
    assertEquals(refused("runId").str, m.runId)
    assertEquals(refused("exitCode").num.toInt, exit)
  }

  // ---- success and idempotency ------------------------------------------------------------------

  test("a committed graph run's manifest is written as the exact RunLedger MANIFEST item") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    val r = record(rt)
    assertEquals(r.code, ExitCodes.Ok, r.err.mkString("\n"))
    assertEquals(r.summary("runId").str, m.runId)
    assertEquals((r.long("loaded"), r.long("skipped"), r.long("rejected")), (1L, 0L, 0L))
    assertEquals(r.details("outcome").str, "CREATED")
    assertEquals(r.details("manifestUri").str, manifestUri(m.runId))
    assertEquals(r.details("contentHash").str, ContentHash.ofText(canonical(m)))
    assertEquals(rt.ledgerItems, Vector(expectedItem(m)))
    // The structured log lines carry the run ID, the manifest URI and the content hash.
    Vector("run_manifest_read", "run_manifest_recorded").foreach { e =>
      val line = r.event(e)
      assertEquals(line("runId").str, m.runId)
      assertEquals(line("manifestUri").str, manifestUri(m.runId))
      assertEquals(line("contentHash").str, ContentHash.ofBytes(bytes(canonical(m))))
    }
    assertEquals(r.event("run_manifest_recorded")("outcome").str, "CREATED")
    assertEquals(rt.bulkOpened, 0, "no Neptune client is opened")
  }

  test("after the command, getManifest returns what the services' graph binding needs") {
    val rt = new Rt
    // Before: the services' binding would find no manifest and refuse to start.
    assertEquals(rt.ledger.getManifest(m.runId), Right(None))
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    assertEquals(record(rt).code, ExitCodes.Ok)
    val stored = rt.ledger.getManifest(m.runId)
    assertEquals(stored, Right(Some(m)))
    val got = stored.toOption.flatten.get
    // Composition.binding -> GraphBinding.of(graphRunId, ..., manifest.datasetSnapshots) needs a
    // valid run ID and the run's own non-empty dataset snapshots.
    assert(RunId.isValid(got.runId))
    assertEquals(got.datasetSnapshots, m.datasetSnapshots)
    assert(got.datasetSnapshots.nonEmpty)
    assertEquals(got.pipelineStage, "spark-graph-analytics")
  }

  test("an identical replay is an idempotent success and leaves the item unchanged") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    assertEquals(record(rt).code, ExitCodes.Ok)
    val writes = rt.dynamo.writeCount
    val again = record(rt)
    assertEquals(again.code, ExitCodes.Ok, again.err.mkString("\n"))
    assertEquals((again.long("loaded"), again.long("skipped")), (0L, 1L))
    assertEquals(again.details("outcome").str, "UNCHANGED")
    assertEquals(again.event("run_manifest_recorded")("outcome").str, "UNCHANGED")
    assertEquals(rt.dynamo.writeCount, writes, "the replay writes nothing")
    assertEquals(rt.ledgerItems, Vector(expectedItem(m)))
  }

  test(
    "a different manifest already stored for the run is a CONFLICT (exit 8), never overwritten"
  ) {
    val rt = new Rt
    val otherJson = canonical(m).replace("graph-policy-v1", "graph-policy-v9")
    val existing: Item = expectedItem(m) ++ Map(
      "manifestJson" -> AttrValue.S(otherJson),
      ImmutableWrites.ContentHashAttr -> AttrValue.S(ContentHash.ofText(otherJson))
    )
    assertEquals(
      rt.dynamo.putItem(LogicalTable.RunLedger, existing, WriteCondition.NotExists("runId")),
      Right(())
    )
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    val r = record(rt)
    assertEquals(r.code, ExitCodes.OperatorAction, r.err.mkString("\n"))
    assertNotEquals(r.code, ExitCodes.Input)
    assertEquals(r.problemCodes, Vector("CONFLICT"))
    assertEquals(r.details("written").bool, false)
    assertEquals(rt.ledgerItems, Vector(existing), "the stored item is untouched")
    val refused = r.event("run_manifest_refused")
    assertEquals(refused("manifestUri").str, manifestUri(m.runId))
    assertEquals(refused("contentHash").str, ContentHash.ofText(canonical(m)))
  }

  test("a stored item whose hash matches but whose payload differs is a CONFLICT on read-back") {
    val rt = new Rt
    val existing: Item =
      expectedItem(m) + ("manifestJson" -> AttrValue.S(canonical(m).replace("metrics-v2", "x")))
    assertEquals(
      rt.dynamo.putItem(LogicalTable.RunLedger, existing, WriteCondition.NotExists("runId")),
      Right(())
    )
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    val r = record(rt)
    assertEquals(r.code, ExitCodes.OperatorAction, r.err.mkString("\n"))
    assertEquals(rt.ledgerItems, Vector(existing))
  }

  // ---- refusals (exit 4, nothing written) -------------------------------------------------------

  test("a manifest naming another run is refused (RUN_MISMATCH, exit 4)") {
    val rt = new Rt
    val other = graphManifest(attempt = 2)
    writeRun(rt, m.runId, Some(bytes(canonical(other))))
    assertRefused(record(rt), rt, ExitCodes.Input, ManifestProblem.RunMismatch)
  }

  test("a missing or empty datasetSnapshots is refused (MISSING_PROVENANCE, exit 4)") {
    val missing = new Rt
    writeRun(missing, m.runId, Some(edited(o => { o.value.remove("datasetSnapshots"); () })))
    assertRefused(record(missing), missing, ExitCodes.Input, ManifestProblem.MissingProvenance)

    val empty = new Rt
    writeRun(empty, m.runId, Some(edited(_("datasetSnapshots") = ujson.Arr())))
    assertRefused(record(empty), empty, ExitCodes.Input, ManifestProblem.MissingProvenance)
  }

  test("missing provenance fields are refused, never defaulted (MISSING_PROVENANCE, exit 4)") {
    Vector("codeVersion", "configHash", "inputRunIds").foreach { field =>
      val rt = new Rt
      writeRun(rt, m.runId, Some(edited(o => { o.value.remove(field); () })))
      val r = record(rt)
      assertRefused(r, rt, ExitCodes.Input, ManifestProblem.MissingProvenance)
      assert(r.err.exists(_.contains(field)), s"$field named in ${r.err}")
    }
    // A content-valid manifest with no upstream runs: a graph run must name its inputs.
    val orphan = graphManifest(inputs = Vector.empty)
    val rt = new Rt
    writeRun(rt, orphan.runId, Some(bytes(canonical(orphan))))
    val r = record(rt, orphan.runId)
    assertEquals(r.code, ExitCodes.Input)
    assertEquals(r.problemCodes, Vector(ManifestProblem.MissingProvenance))
    assertEquals(rt.ledgerItems, Vector.empty)
  }

  test("a missing run-manifest.json is refused (RUN_MANIFEST_MISSING, exit 4)") {
    val rt = new Rt
    writeRun(rt, m.runId, None)
    assertRefused(record(rt), rt, ExitCodes.Input, ManifestProblem.Missing)
  }

  test("malformed JSON is refused (RUN_MANIFEST_MALFORMED, exit 4)") {
    Vector(bytes("{not json"), bytes("[1,2]"), edited(_("attempt") = "one")).foreach { b =>
      val rt = new Rt
      writeRun(rt, m.runId, Some(b))
      assertRefused(record(rt), rt, ExitCodes.Input, ManifestProblem.Malformed)
    }
  }

  test("an unsupported schema version is refused (exit 4)") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(edited(_("schemaVersion") = "run-manifest-v0")))
    assertRefused(record(rt), rt, ExitCodes.Input, ManifestProblem.UnsupportedSchema)
  }

  test("a manifest whose content does not hash to its run ID is refused (INVALID, exit 4)") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(edited(_("attempt") = 7)))
    val r = record(rt)
    assertRefused(r, rt, ExitCodes.Input, ManifestProblem.Invalid)
    assert(r.err.exists(_.contains("ID_MISMATCH")), r.err.toString)
  }

  test("a manifest of another stage is refused (STAGE_MISMATCH, exit 4)") {
    val hadoop = graphManifest(stage = "hadoop-dblp-extract")
    val rt = new Rt
    writeRun(rt, hadoop.runId, Some(bytes(canonical(hadoop))))
    val r = record(rt, hadoop.runId)
    assertEquals(r.code, ExitCodes.Input)
    assertEquals(r.problemCodes, Vector(ManifestProblem.StageMismatch))
    assertEquals(rt.ledgerItems, Vector.empty)
  }

  test("bytes that are not the canonical encoding are refused (NOT_CANONICAL, exit 4)") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(ujson.write(ujson.read(canonical(m)), indent = 2))))
    assertRefused(record(rt), rt, ExitCodes.Input, ManifestProblem.NotCanonical)
  }

  test("an invalid UTF-8 byte in a parameters value is refused (NOT_CANONICAL, exit 4)") {
    // A manifest whose parameter value holds U+FFFD, valid under its run ID. The S3 object carries
    // a lone 0xFF byte where the canonical bytes hold EF BF BD: it decodes to the same text (so a
    // text comparison and the run-ID check both pass), yet its sha256 differs from the canonical
    // bytes' hash that would be logged and stored.
    val base = graphManifest()
    val fffd = RunManifest
      .create(
        base.pipelineStage,
        base.codeVersion,
        base.configHash,
        base.datasetSnapshots,
        base.inputRunIds,
        base.parameters + ("note" -> "a�b"),
        base.attempt
      )
      .fold(e => fail(e), identity)
    val good = bytes(canonical(fffd))
    val replacement = Array(0xef, 0xbf, 0xbd).map(_.toByte)
    val at = good.indexOfSlice(replacement)
    assert(at >= 0, "the canonical bytes hold U+FFFD as EF BF BD")
    val bad = good.patch(at, Array(0xff.toByte), replacement.length)
    // Preconditions: same decoded text, different bytes and different hash.
    assertEquals(new String(bad, StandardCharsets.UTF_8), canonical(fffd))
    assertNotEquals(ContentHash.ofBytes(bad), ContentHash.ofBytes(good))

    val rt = new Rt
    writeRun(rt, fffd.runId, Some(bad))
    val r = record(rt, fffd.runId)
    assertEquals(r.code, ExitCodes.Input, r.err.mkString("\n"))
    assertEquals(r.problemCodes, Vector(ManifestProblem.NotCanonical))
    assertEquals(r.details("written").bool, false)
    assertEquals(rt.ledgerItems, Vector.empty, "nothing may be written to the RunLedger")
    assert(r.err.exists(_.contains(ContentHash.ofBytes(bad))), r.err.toString)

    // The canonical bytes of the same manifest are accepted, with the S3 object's own hash.
    val ok = new Rt
    writeRun(ok, fffd.runId, Some(good))
    val accepted = record(ok, fffd.runId)
    assertEquals(accepted.code, ExitCodes.Ok, accepted.err.mkString("\n"))
    assertEquals(accepted.details("contentHash").str, ContentHash.ofBytes(good))
  }

  test("a run without the Spark commit marker, or with a foreign one, is refused (exit 4)") {
    val uncommitted = new Rt
    writeRun(uncommitted, m.runId, Some(bytes(canonical(m))), committed = false)
    assertRefused(record(uncommitted), uncommitted, ExitCodes.Input, ManifestProblem.NotCommitted)

    val foreign = new Rt
    writeRun(foreign, m.runId, Some(bytes(canonical(m))), committed = false)
    LoadExportFixture.writeS3(foreign.objects, runDir(m.runId), commitFiles(erRun))
    assertRefused(record(foreign), foreign, ExitCodes.Input, ExportProblem.RunMismatch)

    val unanchored = new Rt
    writeRun(unanchored, m.runId, Some(bytes(canonical(m))), committed = false)
    LoadExportFixture.writeS3(
      unanchored.objects,
      runDir(m.runId),
      commitFiles(m.runId) - SparkLoadExport.AnalyticsManifestPath
    )
    assertRefused(
      record(unanchored),
      unanchored,
      ExitCodes.Input,
      ExportProblem.MissingAnalyticsManifest
    )
  }

  // ---- usage and store failures -----------------------------------------------------------------

  test("a run directory other than the canonical graph run directory is a usage error (exit 2)") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    Vector(
      s"s3://graph-bucket/graph/spark/run=${m.runId}/",
      s"s3://other-bucket/graph/spark-graph-analytics/run=${m.runId}/",
      s"s3://graph-bucket/graph/spark-graph-analytics/run=$erRun/"
    ).foreach { dir =>
      val r = cli(rt, args(m.runId, dir): _*)
      assertEquals(r.code, ExitCodes.Usage, dir)
    }
    assertEquals(cli(rt, "record-run-manifest", "--graph-run-id", m.runId).code, ExitCodes.Usage)
    assertEquals(
      cli(rt, args("run-123", runDir(m.runId).uri): _*).code,
      ExitCodes.Usage
    )
    assertEquals(rt.ledgerItems, Vector.empty)
  }

  test("an S3 read failure is a store failure (exit 5) and writes nothing") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    rt.objects.injectFailures(StorageError.AccessDenied("s3:GetObject denied"))
    val r = record(rt)
    assertEquals(r.code, ExitCodes.Store, r.err.mkString("\n"))
    assertEquals(r.problemCodes, Vector("ACCESS_DENIED"))
    assertEquals(rt.ledgerItems, Vector.empty)
  }

  private val anchor = SparkLoadExport.AnalyticsManifestPath
  private val marker = SparkLoadExport.ManifestPath

  /** One byte over the 4 MiB cap of the load-export manifest and its anchor. */
  private def oversize: Array[Byte] =
    Array.fill[Byte]((SparkLoadExport.MaxManifestBytes + 1).toInt)(' '.toByte)

  /** The keys of the GETs made, relative to the run directory of `m`. */
  private def getsOf(rt: Rt): Vector[String] =
    rt.failing.gets.toVector.map(_.stripPrefix(runDir(m.runId).key))

  test("a committed run is read with exactly three GETs: manifest, commit marker, anchor") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    assertEquals(record(rt).code, ExitCodes.Ok)
    assertEquals(getsOf(rt), Vector("run-manifest.json", marker, anchor))
  }

  test("a 403 on the anchor GET keeps ACCESS_DENIED (exit 5) and writes nothing") {
    val rt = new Rt(Map(anchor -> StorageError.AccessDenied("s3:GetObject denied")))
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    val r = record(rt)
    assertRefused(r, rt, ExitCodes.Store, "ACCESS_DENIED")
    assertEquals(r.problemCodes, Vector("ACCESS_DENIED"))
    // The failure is the anchor GET's: the manifest and the marker were read before it.
    assertEquals(getsOf(rt), Vector("run-manifest.json", marker, anchor))
    assert(r.summary("error").str.contains(anchor), r.summary.toString)
  }

  test("a transient failure on the anchor GET stays TRANSIENT (exit 5) and writes nothing") {
    val rt = new Rt(Map(anchor -> StorageError.Transient("503 SlowDown")))
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    val r = record(rt)
    assertRefused(r, rt, ExitCodes.Store, "TRANSIENT")
    assertEquals(r.problemCodes, Vector("TRANSIENT"))
  }

  test("an anchor over 4 MiB is a contract refusal (LOAD_EXPORT_OVER_LIMIT, exit 4)") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    LoadExportFixture.writeS3(rt.objects, runDir(m.runId), Map(anchor -> oversize))
    val r = record(rt)
    assertRefused(r, rt, ExitCodes.Input, ExportProblem.OverLimit)
    assertEquals(r.problemCodes, Vector(ExportProblem.OverLimit))
    assertEquals(getsOf(rt), Vector("run-manifest.json", marker, anchor))
  }

  test("a missing anchor is refused (LOAD_EXPORT_MISSING_ANALYTICS_MANIFEST, exit 4)") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))), committed = false)
    LoadExportFixture.writeS3(rt.objects, runDir(m.runId), commitFiles(m.runId) - anchor)
    val r = record(rt)
    assertRefused(r, rt, ExitCodes.Input, ExportProblem.MissingAnalyticsManifest)
    assertEquals(r.problemCodes, Vector(ExportProblem.MissingAnalyticsManifest))
    assertEquals(getsOf(rt), Vector("run-manifest.json", marker, anchor))
  }

  // ---- an anchor that exists but is invalid (the content checks of checkAnchorBytes) ------------

  /** The valid commit marker of `m`'s run, exactly as [[commitFiles]] writes it. */
  private def markerBytes: Array[Byte] = commitFiles(m.runId)(marker)

  /** The valid anchor of `m`'s run with `edit` applied to its JSON object. */
  private def editedAnchor(edit: ujson.Obj => Unit): Array[Byte] = {
    val o = ujson.read(LoadExportFixture.analyticsManifest(m.runId, markerBytes)) match {
      case x: ujson.Obj => x
      case other => fail(s"the anchor fixture is not an object: $other")
    }
    edit(o)
    bytes(ujson.write(o, indent = 2))
  }

  /**
   * A committed run of `m` (valid run manifest, valid commit marker for the run) whose anchor is
   * replaced by `anchorBytes`, so only the anchor's content check can refuse it.
   */
  private def runWithAnchor(anchorBytes: Array[Byte]): Rt = {
    // Precondition: the commit marker is valid and names the run, so its own checks pass.
    val parsed = SparkLoadExport.parseManifest(markerBytes)
    assert(parsed.isRight, s"the commit marker is valid: $parsed")
    assertEquals(parsed.toOption.get.runId, m.runId)
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    LoadExportFixture.writeS3(rt.objects, runDir(m.runId), Map(anchor -> anchorBytes))
    rt
  }

  /**
   * Exit 4 with exactly `code`, nothing written, the anchor read (all three GETs), and the refusal
   * message carrying the anchor check's own `detail` (so it is not the marker's check).
   */
  private def assertAnchorRefused(rt: Rt, code: String, detail: String): Unit = {
    val r = record(rt)
    assertRefused(r, rt, ExitCodes.Input, code)
    assertEquals(r.problemCodes, Vector(code))
    assertEquals(r.details("written").bool, false)
    assertEquals(rt.ledgerItems, Vector.empty, "nothing may be written to the RunLedger")
    assertEquals(rt.dynamo.writeCount, 0, "no DynamoDB write is attempted")
    assertEquals(getsOf(rt), Vector("run-manifest.json", marker, anchor))
    assert(r.summary("error").str.contains(detail), s"'$detail' not in ${r.summary}")
  }

  test("a stale anchor hash is refused (LOAD_EXPORT_MANIFEST_HASH_MISMATCH, exit 4)") {
    // The marker was rewritten after the anchor: the anchor records the sha256 of an earlier
    // marker of the same run, not of the marker now in the run directory.
    val earlier = bytes(new String(markerBytes, StandardCharsets.UTF_8) + "\n")
    val stale = ContentHash.ofBytes(earlier)
    assertNotEquals(stale, ContentHash.ofBytes(markerBytes))
    val rt = runWithAnchor(LoadExportFixture.analyticsManifest(m.runId, earlier))
    assertAnchorRefused(rt, ExportProblem.ManifestHashMismatch, s"records $stale")
  }

  test("an anchor hash that is valid but names other content is refused (exit 4)") {
    val other = ContentHash.ofText("some other load-export manifest")
    val rt = runWithAnchor(editedAnchor(o => o("loadExport")("manifestSha256") = other))
    assertAnchorRefused(rt, ExportProblem.ManifestHashMismatch, s"records $other")
  }

  test("an anchor naming another run is refused (LOAD_EXPORT_RUN_MISMATCH, exit 4)") {
    // The anchor records the hash of this run's marker, so only its runId is wrong.
    val rt = runWithAnchor(LoadExportFixture.analyticsManifest(erRun, markerBytes))
    assertAnchorRefused(
      rt,
      ExportProblem.RunMismatch,
      s"$anchor names run $erRun, $marker names ${m.runId}"
    )
  }

  test("an anchor with a wrong schemaVersion is refused (LOAD_EXPORT_UNSUPPORTED_SCHEMA, exit 4)") {
    val rt = runWithAnchor(editedAnchor(_("schemaVersion") = "graph-analytics-manifest-v0"))
    assertAnchorRefused(
      rt,
      ExportProblem.UnsupportedSchema,
      s"$anchor: schemaVersion must be ${SparkLoadExport.AnalyticsManifestSchema}"
    )
  }

  test("an anchor that is not JSON is refused (LOAD_EXPORT_MALFORMED_MANIFEST, exit 4)") {
    val rt = runWithAnchor(bytes("{not json"))
    assertAnchorRefused(rt, ExportProblem.MalformedManifest, s"$anchor: not JSON")
  }

  test("a 403 or transient failure on the commit-marker GET keeps its code (exit 5)") {
    Vector(
      StorageError.AccessDenied("s3:GetObject denied") -> "ACCESS_DENIED",
      StorageError.Transient("503 SlowDown") -> "TRANSIENT"
    ).foreach { case (e, code) =>
      val rt = new Rt(Map(marker -> e))
      writeRun(rt, m.runId, Some(bytes(canonical(m))))
      val r = record(rt)
      assertRefused(r, rt, ExitCodes.Store, code)
      assertEquals(r.problemCodes, Vector(code))
      // The anchor is never read once the marker GET fails (a TRANSIENT GET is retried within the
      // configured attempts, so the marker may appear more than once).
      assertEquals(getsOf(rt).distinct, Vector("run-manifest.json", marker))
    }
  }

  test("a commit marker over 4 MiB is a contract refusal (LOAD_EXPORT_OVER_LIMIT, exit 4)") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    LoadExportFixture.writeS3(rt.objects, runDir(m.runId), Map(marker -> oversize))
    val r = record(rt)
    assertRefused(r, rt, ExitCodes.Input, ExportProblem.OverLimit)
    assertEquals(r.problemCodes, Vector(ExportProblem.OverLimit))
    assertEquals(getsOf(rt), Vector("run-manifest.json", marker))
  }

  test("a DynamoDB write failure is a store failure (exit 5) and writes nothing") {
    val rt = new Rt
    writeRun(rt, m.runId, Some(bytes(canonical(m))))
    rt.dynamo.injectFailures(StorageError.AccessDenied("dynamodb:PutItem denied"))
    val r = record(rt)
    assertEquals(r.code, ExitCodes.Store, r.err.mkString("\n"))
    assertEquals(rt.ledgerItems, Vector.empty)
    // The retry after the failure records the manifest.
    assertEquals(record(rt).code, ExitCodes.Ok)
    assertEquals(rt.ledgerItems, Vector(expectedItem(m)))
  }

  test("the usage text lists the command") {
    assert(LoaderCli.usage.contains(RecordRunManifestCommand.usage))
  }
}

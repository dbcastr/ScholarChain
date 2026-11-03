package scholarchain.storage.s3

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{ContentHash, Hashing, IdOrdering}
import scholarchain.core.model.{RunManifest, SourceSnapshot, SourceType}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError

class S3Suite extends munit.FunSuite {
  import StorageFixtures.*

  private val layout = new S3Layout(storageConfig)

  private def meta(bytes: Array[Byte]) =
    ObjectMetadata(
      ContentHash.ofBytes(bytes),
      "graph-node-v1",
      GraphRun,
      "text/plain",
      Vector("src-1")
    )

  test("zones map to configured buckets and fixed prefixes") {
    assertEquals(
      layout.runObject(
        S3Zone.Graph,
        "spark-graph-analytics",
        GraphRun,
        "graph-nodes/a.parquet"
      ).map(_.uri),
      Right(s"s3://graph-bucket/graph/spark-graph-analytics/run=$GraphRun/graph-nodes/a.parquet")
    )
    assertEquals(layout.bucketFor(S3Zone.SemanticContext), "rag-bucket")
    assertEquals(layout.bucketFor(S3Zone.Reports), "reports-bucket")
    assertEquals(layout.bucketFor(S3Zone.Logs), "logs-bucket")
    assertEquals(
      layout.runManifest(S3Zone.Curated, "hadoop-parse", GraphRun).map(_.key),
      Right(s"curated/hadoop-parse/run=$GraphRun/run-manifest.json")
    )
    assertEquals(
      layout.rawObject("dblp", "2026-10-03", "dblp.xml.gz").map(_.key),
      Right("raw/dblp/2026-10-03/dblp.xml.gz")
    )
    assertEquals(
      S3Zone.values.map(_.prefix),
      Vector("raw", "curated", "graph", "semantic-context", "reports", "logs")
    )
  }

  test(
    "reports and logs zones use their configured buckets, also when they equal the curated one"
  ) {
    assertEquals(
      S3Zone.values.map(z => z -> layout.bucketFor(z)).toMap,
      Map(
        S3Zone.Raw -> "raw-bucket",
        S3Zone.Curated -> "curated-bucket",
        S3Zone.Graph -> "graph-bucket",
        S3Zone.SemanticContext -> "rag-bucket",
        S3Zone.Reports -> "reports-bucket",
        S3Zone.Logs -> "logs-bucket"
      )
    )
    assertEquals(
      layout.rejects(GraphRun, "neptune").map(_.uri),
      Right(s"s3://reports-bucket/reports/storage-load/run=$GraphRun/rejects/neptune.jsonl")
    )
    assertEquals(
      layout.runObject(S3Zone.Logs, "storage-load", GraphRun, "load.txt").map(_.uri),
      Right(s"s3://logs-bucket/logs/storage-load/run=$GraphRun/load.txt")
    )

    // A deployment that keeps reports and logs in the curated bucket: same bucket, disjoint prefixes.
    val shared = new S3Layout(
      storageConfig.copy(reportsBucket = "curated-bucket", logsBucket = "curated-bucket")
    )
    val curated = shared.runObject(S3Zone.Curated, "storage-load", GraphRun, "x.json")
    val report = shared.runObject(S3Zone.Reports, "storage-load", GraphRun, "x.json")
    val log = shared.runObject(S3Zone.Logs, "storage-load", GraphRun, "x.json")
    assertEquals(
      Vector(curated, report, log).map(_.map(_.uri)),
      Vector(
        Right(s"s3://curated-bucket/curated/storage-load/run=$GraphRun/x.json"),
        Right(s"s3://curated-bucket/reports/storage-load/run=$GraphRun/x.json"),
        Right(s"s3://curated-bucket/logs/storage-load/run=$GraphRun/x.json")
      )
    )
    assertEquals(Vector(curated, report, log).flatMap(_.toOption).map(_.key).distinct.size, 3)

    // A blank reports or logs bucket is refused, never silently defaulted to another bucket.
    val blank = new S3Layout(storageConfig.copy(reportsBucket = " ", logsBucket = ""))
    assert(blank.rejects(GraphRun, "neptune").isLeft)
    assert(blank.runObject(S3Zone.Logs, "storage-load", GraphRun, "load.txt").isLeft)
  }

  test(
    "unsafe keys are rejected: traversal, whitespace, bad run IDs, raw-zone run keys, oversize keys"
  ) {
    assert(layout.runObject(S3Zone.Graph, "s", GraphRun, "../x").isLeft)
    assert(layout.runObject(S3Zone.Graph, "s", GraphRun, "a//b").isLeft)
    assert(layout.runObject(S3Zone.Graph, "s", GraphRun, "a b").isLeft)
    assert(layout.runObject(S3Zone.Graph, "Bad Stage", GraphRun, "a").isLeft)
    assert(layout.runObject(S3Zone.Graph, "s", "run-123", "a").isLeft)
    assert(layout.runPrefix(S3Zone.Raw, "s", GraphRun).isLeft)
    assert(layout.runObject(S3Zone.Graph, "s", GraphRun, "x" * 1100).isLeft)
    assert(layout.rawObject("dblp", "2026-13-40", "a").isLeft)
  }

  test(
    "put-if-absent: same bytes are a no-op, different bytes are a conflict and the original stays"
  ) {
    val store = new InMemoryObjectStore(buckets)
    val loc = layout.runObject(S3Zone.Graph, "s", GraphRun, "a.json").toOption.get
    val a = "alpha".getBytes(StandardCharsets.UTF_8)
    val b = "beta".getBytes(StandardCharsets.UTF_8)
    assertEquals(store.putIfAbsent(loc, a, meta(a)), Right(PutOutcome.Created))
    assertEquals(store.putIfAbsent(loc, a, meta(a)), Right(PutOutcome.AlreadyPresent))
    assert(store.putIfAbsent(loc, b, meta(b)).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(store.get(loc).map(_.map(_.text)), Right(Some("alpha")))
    assertEquals(store.writeCount, 1)
  }

  test(
    "object metadata must carry a matching hash, a run ID, a schema version, sources, and fit 2 KB"
  ) {
    val store = new InMemoryObjectStore(buckets)
    val loc = S3Location("graph-bucket", "graph/x")
    val a = "alpha".getBytes(StandardCharsets.UTF_8)
    assert(store.putIfAbsent(
      loc,
      a,
      meta("other".getBytes(StandardCharsets.UTF_8))
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(store.putIfAbsent(loc, a, meta(a).copy(runId = "nope")).isLeft)
    assert(store.putIfAbsent(loc, a, meta(a).copy(sourceRefs = Vector.empty)).isLeft)
    val big = meta(a).copy(sourceRefs = Vector.fill(40)("source-record-" + "x" * 40))
    assert(store.putIfAbsent(loc, a, big).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assert(store.putIfAbsent(
      S3Location("missing-bucket", "k"),
      a,
      meta(a)
    ).left.exists(_.isInstanceOf[StorageError.NotFound]))
  }

  test("listing is bounded and prefix-scoped") {
    val store = new InMemoryObjectStore(buckets)
    (1 to 5).foreach { i =>
      val b = s"v$i".getBytes(StandardCharsets.UTF_8)
      store.putIfAbsent(S3Location("graph-bucket", s"graph/p/$i"), b, meta(b))
    }
    assertEquals(store.list("graph-bucket", "graph/p/", 3).map(_.size), Right(3))
    assert(store.list("graph-bucket", "graph/p/", 0).isLeft)
    assert(store.list("graph-bucket", "graph/p/", 1001).isLeft)
  }

  private def manifest(attempt: Int): RunManifest =
    RunManifest
      .create(
        "spark-graph-analytics",
        "a" * 40,
        ContentHash.ofText("config"),
        Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")),
        Vector.empty,
        Map("windows" -> "2015-2026"),
        attempt
      )
      .toOption
      .get

  test("run manifests are written at their versioned key, reloaded, and verified") {
    val store = new InMemoryObjectStore(buckets)
    val manifests = new RunManifestStore(store, layout)
    val m = manifest(1)
    val (loc, first) = manifests.put(S3Zone.Graph, m).toOption.get
    assertEquals(first, PutOutcome.Created)
    assertEquals(loc.key, s"graph/spark-graph-analytics/run=${m.runId}/run-manifest.json")
    assertEquals(manifests.put(S3Zone.Graph, m).map(_._2), Right(PutOutcome.AlreadyPresent))
    assertEquals(manifests.get(S3Zone.Graph, "spark-graph-analytics", m.runId), Right(m))
    // A manifest whose run ID does not match its content is refused before any write.
    assert(manifests.put(
      S3Zone.Graph,
      m.copy(attempt = 2)
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
  }

  test("corrupted stored bytes are detected on read") {
    val store = new InMemoryObjectStore(buckets)
    val manifests = new RunManifestStore(store, layout)
    val m = manifest(1)
    val (loc, _) = manifests.put(S3Zone.Graph, m).toOption.get
    store.corruptForTest(loc, "{}".getBytes(StandardCharsets.UTF_8))
    assert(manifests.get(
      S3Zone.Graph,
      "spark-graph-analytics",
      m.runId
    ).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test("semantic text documents keep long text in S3 and verify the text hash both ways") {
    val store = new InMemoryObjectStore(buckets)
    val texts = new SemanticTextStore(store, layout)
    val s =
      summary(r(0), "researcher-profile", "A long profile. " * 200, Vector(r(0)), Some(Window))
    val doc = SemanticTextDocument(
      SemanticTextDocument.SchemaVersion,
      s.chunkId,
      s.entityId,
      s.documentType,
      "researcher-profile-v1",
      s.text,
      s.textHash,
      s.evidenceRefs,
      Some(2015),
      Some(2026),
      s.runId,
      s.provenance
    )
    val (loc, out) = texts.put(doc).toOption.get
    assertEquals(out, TextPutOutcome.Created)
    assertEquals(texts.put(doc).map(_._2), Right(TextPutOutcome.AlreadyPresent))
    assertEquals(
      loc.uri,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/${s.chunkId}.json"
    )
    assertEquals(texts.get(loc).map(_.text), Right(s.text))
    assert(texts.put(doc.copy(textHash =
      ContentHash.ofText("other")
    )).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(texts.put(doc.copy(provenance = null)).isLeft)
    assert(texts.put(doc.copy(runId = OtherRun)).isLeft)
    // The same unit from a later graph run keeps the stored object (never overwritten); a unit
    // that differs in anything but run and provenance under the same chunk key is a CONFLICT.
    val later = doc.copy(runId = OtherRun, provenance = s.provenance.copy(runId = OtherRun))
    val writes = store.writeCount
    assertEquals(texts.put(later).map(_._2), Right(TextPutOutcome.KeptExisting(GraphRun)))
    assertEquals(store.writeCount, writes)
    assertEquals(texts.get(loc).map(_.runId), Right(GraphRun))
    val changed = later.copy(evidenceRefs = Vector(r(0), r(1)).sorted(IdOrdering))
    assert(texts.put(changed).left.exists(_.isInstanceOf[StorageError.Conflict]))
  }

  test("neptune load prefixes are run- and plan-scoped") {
    val h = Hashing.sha256Hex("plan".getBytes(StandardCharsets.UTF_8))
    assertEquals(
      layout.neptuneLoadPrefix(GraphRun, h).map(_.uri),
      Right(s"s3://graph-bucket/graph/neptune-load/run=$GraphRun/plan=$h/")
    )
    assert(layout.neptuneLoadFile(GraphRun, "short", "x").isLeft)
  }
}

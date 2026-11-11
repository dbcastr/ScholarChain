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
      layout.rawObject("dblp", "2026-10-03", "dblp.xml.gz").map(_.uri),
      Right("s3://raw-bucket/dblp/snapshot_date=2026-10-03/dblp.xml.gz")
    )
    assertEquals(
      S3Zone.values.map(_.prefix),
      Vector("", "curated", "graph", "semantic-context", "reports", "logs")
    )
  }

  test("raw zone (D2): <dataset_id>/snapshot_date=YYYY-MM-DD/ in the raw bucket, no raw/ prefix") {
    // Exactly the raw_prefix of every dataset in datasets/dataset-manifest.yaml.
    val manifestPrefixes = Vector(
      "dblp" -> "2026-10-03",
      "openalex" -> "2026-10-14",
      "orcid" -> "2025-10-20",
      "opencitations" -> "2026-09-08",
      "crossref" -> "2026-11-01"
    )
    manifestPrefixes.foreach { case (id, date) =>
      assertEquals(
        layout.rawSnapshotPrefix(id, date).map(_.uri),
        Right(s"s3://raw-bucket/$id/snapshot_date=$date/")
      )
    }
    assertEquals(
      layout.rawObject(SourceType.Dblp, "2026-10-03", "dblp-2023-06-28.dtd").map(_.key),
      Right("dblp/snapshot_date=2026-10-03/dblp-2023-06-28.dtd")
    )
    assertEquals(
      layout.rawObject("openalex", "2026-10-14", "data/authors/part_000.gz").map(_.key),
      Right("openalex/snapshot_date=2026-10-14/data/authors/part_000.gz")
    )
    // The old layout is gone: no key starts with raw/, none lacks the snapshot_date= segment.
    val key = layout.rawObject("dblp", "2026-10-03", "dblp.xml.gz").toOption.get.key
    assert(!key.startsWith("raw/"), key)
    assert(key.split("/")(1).startsWith(S3Layout.SnapshotDatePartition), key)
    // The raw bucket's dataset prefixes never collide with a derived-zone prefix.
    assert(SourceType.values.map(_.wire).forall(id => !S3Zone.values.map(_.prefix).contains(id)))
  }

  test("raw zone (D2) refuses unknown dataset IDs, unreal dates and traversal") {
    Vector("raw", "DBLP", "dblp-x", "semanticscholar", "", "curated", null).foreach { id =>
      assert(layout.rawObject(id, "2026-10-03", "a.gz").isLeft, s"dataset '$id'")
      assert(layout.rawSnapshotPrefix(id, "2026-10-03").isLeft, s"dataset '$id'")
    }
    Vector("2026-02-30", "2026-13-01", "2026-1-03", "20261003", "2026-10-03T00:00", "", null)
      .foreach(d => assert(layout.rawObject("dblp", d, "a.gz").isLeft, s"date '$d'"))
    Vector("../x", "a/../b", "./a", "/a", "a//b", "a b", "a\\b", "", "a/", "a\tb", null).foreach(
      p => assert(layout.rawObject("dblp", "2026-10-03", p).isLeft, s"path '$p'")
    )
    assert(layout.rawObject(SourceType.Orcid, "2025-10-20", "x" * 1100).isLeft)
  }

  test("run directory URIs parse only as canonical run prefixes of the configured zone bucket") {
    val uri = s"s3://graph-bucket/graph/spark/run=$GraphRun/"
    assertEquals(
      layout.parseRunPrefix(S3Zone.Graph, uri, GraphRun),
      layout.runPrefix(S3Zone.Graph, "spark", GraphRun)
    )
    Vector(
      s"s3://curated-bucket/graph/spark/run=$GraphRun/",
      s"s3://graph-bucket/graph/spark/run=$GraphRun",
      s"s3://graph-bucket/graph/spark/run=$OtherRun/",
      s"s3://graph-bucket/curated/spark/run=$GraphRun/",
      s"s3://graph-bucket/graph/a/b/run=$GraphRun/",
      s"s3://graph-bucket/graph/../run=$GraphRun/",
      s"s3://graph-bucket/graph/Spark/run=$GraphRun/",
      s"graph-bucket/graph/spark/run=$GraphRun/"
    ).foreach(u => assert(layout.parseRunPrefix(S3Zone.Graph, u, GraphRun).isLeft, u))
    assert(layout.parseRunPrefix(S3Zone.Raw, s"s3://raw-bucket/x/run=$GraphRun/", GraphRun).isLeft)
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
    assert(layout.rawObject("dblp", "2026-10-03", "../a").isLeft)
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
    val doc = SemanticTextDocument.of(
      "researcher-profile-v1",
      scholarchain.storage.embedding.TextUnit.fromSummary(s, Some("comm-1"))
    )
    assertEquals((doc.windowStartYear, doc.windowEndYear), (Some(2015), Some(2026)))
    assertEquals(doc.schemaVersion, "semantic-text-v2")
    val (loc, out) = texts.put(doc).toOption.get
    assertEquals(out, TextPutOutcome.Created)
    assertEquals(texts.put(doc).map(_._2), Right(TextPutOutcome.AlreadyPresent))
    assertEquals(
      loc.uri,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$GraphRun/${s.chunkId}.json"
    )
    assertEquals(texts.get(loc).map(_.text), Right(s.text))
    assert(texts.put(doc.copy(textHash =
      ContentHash.ofText("other")
    )).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(texts.put(doc.copy(provenance = null)).isLeft)
    assert(texts.put(doc.copy(runId = OtherRun)).isLeft)
    // The same text in a later graph run, with that run's community: its own document under its
    // own run segment. The earlier run's object is never touched and still holds its facets.
    val later = doc.copy(
      runId = OtherRun,
      provenance = s.provenance.copy(runId = OtherRun),
      communityId = Some("comm-2")
    )
    val writes = store.writeCount
    val (laterLoc, laterOut) = texts.put(later).fold(e => fail(e.toString), identity)
    assertEquals(laterOut, TextPutOutcome.Created)
    assertEquals(
      laterLoc.uri,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$OtherRun/${s.chunkId}.json"
    )
    assertEquals(store.writeCount, writes + 1)
    assertEquals(
      texts.get(loc).map(d => (d.runId, d.communityId)),
      Right((GraphRun, Some("comm-1")))
    )
    assertEquals(texts.get(laterLoc).map(_.communityId), Right(Some("comm-2")))
    // Within one run, any other document under the same key is a CONFLICT; nothing is replaced.
    val changed = later.copy(evidenceRefs = Vector(r(0), r(1)).sorted(IdOrdering))
    assert(texts.put(changed).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(texts.get(laterLoc).map(_.evidenceRefs), Right(later.evidenceRefs))
    // A document whose chunk ID does not hash its own text identity is refused.
    val rekeyed = doc.copy(chunkOrdinal = Some(1))
    assert(texts.put(rekeyed).left.exists(e =>
      e.isInstanceOf[StorageError.Invalid] && e.message.contains("ChunkId formula")
    ))
    // Unknown fields are refused on read.
    val json = ujson.read(upickle.default.write(doc))
    json("extra") = "x"
    val bytes = ujson.write(json).getBytes(StandardCharsets.UTF_8)
    val odd =
      S3Location("rag-bucket", s"semantic-context/researcher-profile-v1/odd/${s.chunkId}.json")
    store.putIfAbsent(
      odd,
      bytes,
      ObjectMetadata(
        ContentHash.ofBytes(bytes),
        "semantic-text-v2",
        GraphRun,
        "application/json",
        Vector("x")
      )
    )
    assert(texts.get(odd).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test(
    "the read path follows a vector's textRef only into the text bucket, zone and chunk object"
  ) {
    val store = new InMemoryObjectStore(buckets)
    val texts = new SemanticTextStore(store, layout)
    val s = summary(r(0), "researcher-profile", "Profile text.", Vector(r(0)), Some(Window))
    val other = summary(r(1), "researcher-profile", "Other text.", Vector(r(1)), Some(Window))
    val unit = scholarchain.storage.embedding.TextUnit.fromSummary(s, None)
    val (loc, _) =
      texts.put(SemanticTextDocument.of("researcher-profile-v1", unit)).toOption.get
    val (otherLoc, _) = texts.put(
      SemanticTextDocument.of(
        "researcher-profile-v1",
        scholarchain.storage.embedding.TextUnit.fromSummary(other, None)
      )
    ).toOption.get
    val idx = "researcher-profile-v1"
    val runDir = s"semantic-context/$idx/run=$GraphRun"
    assertEquals(
      texts.resolve(loc.uri, s.chunkId, idx, GraphRun, s.textHash).map(_.text),
      Right("Profile text.")
    )
    // Another bucket, another zone, another chunk's or another run's or index's location:
    // refused before any read.
    Vector(
      s"s3://raw-bucket/$runDir/${s.chunkId}.json",
      s"s3://rag-bucket/reports/$idx/run=$GraphRun/${s.chunkId}.json",
      s"s3://rag-bucket/semantic-context/$idx/${s.chunkId}.json",
      s"s3://rag-bucket/semantic-context/$idx/run=$OtherRun/${s.chunkId}.json",
      s"s3://rag-bucket/semantic-context/paper-abstract-v1/run=$GraphRun/${s.chunkId}.json",
      otherLoc.uri,
      "https://example.org/x"
    ).foreach(ref =>
      assert(
        texts.resolve(ref, s.chunkId, idx, GraphRun, s.textHash).left.exists(
          _.isInstanceOf[StorageError.Invalid]
        ),
        ref
      )
    )
    // The right object, but the vector names another hash: CORRUPT, not returned.
    assert(texts.resolve(loc.uri, s.chunkId, idx, GraphRun, other.textHash).left.exists(
      _.isInstanceOf[StorageError.Corrupt]
    ))
    // A pointer to the exact location of a missing object is NOT_FOUND.
    val missing = summary(r(2), "researcher-profile", "Never stored.", Vector(r(2)), Some(Window))
    assert(texts.resolve(
      s"s3://rag-bucket/$runDir/${missing.chunkId}.json",
      missing.chunkId,
      idx,
      GraphRun,
      missing.textHash
    ).left.exists(_.isInstanceOf[StorageError.NotFound]))
    // At the vector's exact location, a document of another index, run or chunk is CORRUPT.
    val foreign = SemanticTextDocument.of("paper-abstract-v1", unit)
    val planted = S3Location("rag-bucket", s"$runDir/${missing.chunkId}.json")
    val plantedBytes = upickle.default.write(foreign).getBytes(StandardCharsets.UTF_8)
    store.putIfAbsent(
      planted,
      plantedBytes,
      ObjectMetadata(
        ContentHash.ofBytes(plantedBytes),
        "semantic-text-v2",
        GraphRun,
        "application/json",
        Vector("x")
      )
    )
    assert(texts.resolve(planted.uri, missing.chunkId, idx, GraphRun, s.textHash).left.exists(
      _.isInstanceOf[StorageError.Corrupt]
    ))
  }

  test(
    "pointer hardening: dot, empty and unusual key segments and look-alike pointers are refused"
  ) {
    val store = new InMemoryObjectStore(buckets)
    val texts = new SemanticTextStore(store, layout)
    val s = summary(r(0), "researcher-profile", "Profile text.", Vector(r(0)), Some(Window))
    val (loc, _) = texts.put(
      SemanticTextDocument.of(
        "researcher-profile-v1",
        scholarchain.storage.embedding.TextUnit.fromSummary(s, None)
      )
    ).toOption.get
    val idx = "researcher-profile-v1"
    val c = s.chunkId
    val runSeg = s"run=$GraphRun"
    // Every one of these names the vector's chunk object (or would after path normalization, or
    // after URL decoding), but none is the exact generated location: each is INVALID before any
    // read. Planting the target object at the literal key changes nothing.
    val tricks = Vector(
      s"s3://rag-bucket/semantic-context/../reports/x/$c.json",
      s"s3://rag-bucket/semantic-context/$idx/$runSeg/../$runSeg/$c.json",
      s"s3://rag-bucket/semantic-context/./$idx/$runSeg/$c.json",
      s"s3://rag-bucket/semantic-context//$idx/$runSeg/$c.json",
      s"s3://rag-bucket/semantic-context/$idx/$runSeg//$c.json",
      s"s3://rag-bucket//semantic-context/$idx/$runSeg/$c.json",
      s"s3://rag-bucket/semantic-context/$idx/.../$runSeg/$c.json",
      s"s3://rag-bucket/semantic-context/%2e%2e/$idx/$runSeg/$c.json",
      s"s3://rag-bucket/semantic-context/$idx%2F$runSeg/$c.json",
      s"s3://rag-bucket/semantic-context/$idx/$runSeg\\..\\$c.json",
      s"s3://rag-bucket/semantic-context/$idx/$runSeg/ $c.json",
      s"s3://rag-bucket/semantic-context/$idx/$runSeg/$c.json?versionId=1",
      s"s3://rag-bucket/semantic-context/$idx/$runSeg/$c.json#x",
      s"s3://rag-bucket/semantic-context/$idx/$runSeg/$c.json/",
      s"s3://rag-bucket/semantic-context/$idx/run＝$GraphRun/$c.json",
      s"s3://rag-bucket/semantic-context․/$idx/$runSeg/$c.json",
      s"s3://rag-bucket/SEMANTIC-CONTEXT/$idx/$runSeg/$c.json",
      s"s3://rag-bucket/semantic-context"
    )
    tricks.foreach { ref =>
      S3Location.parse(ref).foreach { l =>
        val bytes = store.get(loc).toOption.flatten.get.bytes
        store.putIfAbsent(
          l,
          bytes,
          ObjectMetadata(
            ContentHash.ofBytes(bytes),
            "semantic-text-v2",
            GraphRun,
            "application/json",
            Vector("x")
          )
        )
      }
      assert(
        texts.resolve(ref, c, idx, GraphRun, s.textHash).left.exists(
          _.isInstanceOf[StorageError.Invalid]
        ),
        ref
      )
    }
    // The segment rule names the offending segment.
    assert(texts.resolve(tricks.head, c, idx, GraphRun, s.textHash).left.exists(
      _.message.contains("unsafe key segment '..'")
    ))
    Vector(".", "..", "...", "", "a b", "a\\b", "%2e", "．", "a?b").foreach(seg =>
      assert(!SemanticTextStore.safeSegment(seg), seg)
    )
    Vector(idx, runSeg, s"$c.json", "it-abc123").foreach(seg =>
      assert(SemanticTextStore.safeSegment(seg), seg)
    )
    // An injected locate that produces an unsafe location is refused on write too.
    val sloppy = new SemanticTextStore(
      store,
      "rag-bucket",
      (index, run, chunk) =>
        Right(S3Location("rag-bucket", s"semantic-context/$index/../run=$run/$chunk.json"))
    )
    assert(sloppy.location(idx, GraphRun, c).left.exists(_.isInstanceOf[StorageError.Invalid]))
    // The exact location still resolves.
    assertEquals(texts.resolve(loc.uri, c, idx, GraphRun, s.textHash).map(_.chunkId), Right(c))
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

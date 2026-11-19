package scholarchain.storage.loaders

import java.nio.charset.StandardCharsets

import scholarchain.core.json.CoreJson
import scholarchain.core.model.RunManifest
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.embedding.EmbeddingFixtures
import scholarchain.storage.rows.{
  ExportProblem,
  ExportSource,
  LoadExportFixture,
  SparkLoadExport,
  VerifiedLoadExport
}
import scholarchain.storage.s3.{
  DataListing,
  InMemoryObjectStore,
  ListedObject,
  ObjectMetadata,
  ObjectStore,
  PutOutcome,
  S3Location,
  StoredObject
}

/**
 * S3 directory markers in run directories (phase 14 repair 26). On EMR, `s3://` is the S3A
 * connector, and `hadoop fs -copyFromLocal`, Spark and S3A leave a zero-byte object whose key ends
 * in `/` for each directory they create (Hadoop 3.4 keeps them by default). Run p14-sample-07
 * failed name-index-load with `LOAD_EXPORT_UNLISTED_FILE researchers/; ... assignments/` because
 * the ER reader took those markers for stray files.
 *
 * The fakes model a marker exactly as ListObjectsV2 returns it: a key with a trailing `/` and size 0.
 * A marker is not data: it is never a part file, never satisfies a dataset, never counts toward a
 * byte limit, but it does count toward the 1000-object listing bound (fail closed). A key ending in
 * `/` with any other size, and any other non-part file, is still refused.
 */
class DirectoryMarkerSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val erPolicy = "er-policy-v2"
  private val bucket = "curated-bucket"
  private val buckets = Set(bucket, "graph-bucket", "rag-bucket")

  private def problems[A](r: Either[Vector[ExportProblem], A]): Vector[ExportProblem] =
    r.left.toOption.getOrElse(Vector.empty)
  private def codes[A](r: Either[Vector[ExportProblem], A]): Set[String] =
    problems(r).map(_.code).toSet

  // ---- the listing primitive -------------------------------------------------------------------

  test("a directory marker is a key ending in '/' with size 0, and nothing else") {
    def at(k: String, size: Option[Long]) = ListedObject(S3Location(bucket, k), size)
    assert(at("run=x/researchers/", Some(0L)).isDirectoryMarker)
    assert(!at("run=x/researchers/", Some(1L)).isDirectoryMarker, "non-zero size is data")
    assert(!at("run=x/researchers/", None).isDirectoryMarker, "unknown size fails closed")
    assert(!at("run=x/researchers/part-00000.jsonl", Some(0L)).isDirectoryMarker)
  }

  test("DataListing drops markers at and below the prefix and counts them toward truncation") {
    val store = new InMemoryObjectStore(buckets)
    store.putDirectoryMarkerForTest(bucket, "d")
    store.putDirectoryMarkerForTest(bucket, "d/sub")
    store.putForeignForTest(S3Location(bucket, "d/part-00000.jsonl"), Array[Byte](1))
    store.putForeignForTest(S3Location(bucket, "d/full/"), Array[Byte](7))
    // The fake reports S3's sizes: 0 for a marker, the byte length otherwise.
    assertEquals(
      store.listObjects(bucket, "d/", 10).map(_.map(o => o.location.key -> o.size)),
      Right(Vector(
        "d/" -> Some(0L),
        "d/full/" -> Some(1L),
        "d/part-00000.jsonl" -> Some(1L),
        "d/sub/" -> Some(0L)
      ))
    )
    val l = DataListing.list(store, bucket, "d/", 10).fold(e => fail(e.toString), identity)
    assertEquals(l.objects.map(_.location.key), Vector("d/full/", "d/part-00000.jsonl"))
    assertEquals((l.markers, l.truncated), (2, false))
    // A full page is truncated even when markers fill part of it.
    assertEquals(DataListing.list(store, bucket, "d/", 4).map(_.truncated), Right(true))
    assertEquals(DataListing.list(store, bucket, "d/", 5).map(_.truncated), Right(false))
  }

  test("sizes survive ObjectStore.retrying; a wrapper that does not report sizes fails closed") {
    val store = new InMemoryObjectStore(buckets)
    store.putDirectoryMarkerForTest(bucket, "d")
    val retrying = ObjectStore.retrying(store, retrier())
    // A throttled first attempt is retried and the retry keeps the sizes.
    store.injectFailures(StorageError.Throttled("slow down"))
    assertEquals(DataListing.list(retrying, bucket, "d/", 10).map(_.markers), Right(1))
    val sizeless = new ObjectStore {
      def putIfAbsent(l: S3Location, b: Array[Byte], m: ObjectMetadata)
          : Either[StorageError, PutOutcome] = store.putIfAbsent(l, b, m)
      def get(l: S3Location): Either[StorageError, Option[StoredObject]] = store.get(l)
      def head(l: S3Location): Either[StorageError, Option[ObjectMetadata]] = store.head(l)
      def list(b: String, p: String, n: Int): Either[StorageError, Vector[S3Location]] =
        store.list(b, p, n)
      def getBytes(l: S3Location, n: Long): Either[StorageError, Option[Array[Byte]]] =
        store.getBytes(l, n)
    }
    val l = DataListing.list(sizeless, bucket, "d/", 10).fold(e => fail(e.toString), identity)
    assertEquals((l.objects.map(_.location.key), l.markers), (Vector("d/"), 0))
  }

  // ---- entity-resolution run (name-index-load input) -------------------------------------------

  private def erManifest: RunManifest =
    RunManifest.create(
      "entity-resolution",
      "a" * 40,
      "sha256:" + "b" * 64,
      Vector(Dblp),
      Vector(GraphRun),
      Map("policyVersion" -> erPolicy),
      1
    ).fold(e => fail(e), identity)

  private val researchersPart = "{\"r\":1}\n{\"r\":2}\n".getBytes(StandardCharsets.UTF_8)
  private val assignmentsPart = "{\"a\":1}\n".getBytes(StandardCharsets.UTF_8)

  /** An ER run directory as `ResolveCli.writeAll` writes it, without markers. */
  private def erRun(store: InMemoryObjectStore, m: RunManifest): S3Location = {
    val dir = S3Location(bucket, s"curated/entity-resolution/run=${m.runId}/")
    def put(rel: String, b: Array[Byte]) =
      store.putForeignForTest(S3Location(bucket, dir.key + rel), b)
    put(
      ErRunReader.RunManifestFile,
      CoreJson.encode(m).toOption.get.getBytes(StandardCharsets.UTF_8)
    )
    put("researchers/part-00000.jsonl", researchersPart)
    put("assignments/part-00000.jsonl", assignmentsPart)
    dir
  }

  /**
   * The directories with markers in the p14-sample-07 ER run: the root, adjudication/,
   * assignments/, decisions/ and its four subdirectories (named here d1..d4), pair-decisions/,
   * rejects/, reports/ and researchers/.
   */
  private val observedErMarkers = Vector(
    "",
    "adjudication",
    "assignments",
    "decisions",
    "decisions/d1",
    "decisions/d2",
    "decisions/d3",
    "decisions/d4",
    "pair-decisions",
    "rejects",
    "reports",
    "researchers"
  )

  private def mark(store: InMemoryObjectStore, dir: S3Location, rels: Vector[String]): Unit =
    rels.foreach(r => store.putDirectoryMarkerForTest(dir.bucket, (dir.key + r).stripSuffix("/")))

  private def readEr(store: ObjectStore, dir: S3Location, maxBytes: Long = 1L << 20) =
    ErRunReader.read(store, dir, erManifest.runId, erPolicy, maxBytes)

  test("an ER run with markers at the root and in every directory loads (p14-sample-07)") {
    val store = new InMemoryObjectStore(buckets)
    val dir = erRun(store, erManifest)
    mark(store, dir, observedErMarkers)
    // Markers below a dataset directory (an empty subdirectory) are not data either.
    mark(store, dir, Vector("researchers/_temporary"))
    val markerKeys =
      store.list(bucket, dir.key, 1000).toOption.get.map(_.key).filter(_.endsWith("/"))
    assertEquals(markerKeys.size, observedErMarkers.size + 1)
    val in = readEr(store, dir).fold(ps => fail(ps.toString), identity)
    // Only the two part files are data: markers are not files and add no bytes.
    assertEquals(
      (in.files, in.bytes),
      (2, (researchersPart.length + assignmentsPart.length).toLong)
    )
    assertEquals(in.researchers.open().size, 2)
    assertEquals(in.assignments.open().size, 1)
    assertEquals(in.researchersUri, s"s3://$bucket/${dir.key}researchers/")
  }

  test("markers do not count toward the ER byte limit") {
    val store = new InMemoryObjectStore(buckets)
    val dir = erRun(store, erManifest)
    mark(store, dir, observedErMarkers)
    val exact = (researchersPart.length + assignmentsPart.length).toLong
    assert(readEr(store, dir, exact).isRight)
    assertEquals(codes(readEr(store, dir, exact - 1)), Set(ExportProblem.OverLimit))
  }

  test("a non-zero-byte 'researchers/' key is still LOAD_EXPORT_UNLISTED_FILE") {
    val store = new InMemoryObjectStore(buckets)
    val dir = erRun(store, erManifest)
    store.putForeignForTest(S3Location(bucket, dir.key + "researchers/"), Array[Byte](42))
    assertEquals(
      problems(readEr(store, dir)),
      Vector(ExportProblem(ExportProblem.UnlistedFile, "researchers/"))
    )
    // Also below the dataset directory.
    val store2 = new InMemoryObjectStore(buckets)
    val dir2 = erRun(store2, erManifest)
    store2.putForeignForTest(S3Location(bucket, dir2.key + "assignments/sub/"), Array[Byte](1, 2))
    assertEquals(
      problems(readEr(store2, dir2)),
      Vector(ExportProblem(ExportProblem.UnlistedFile, "assignments/sub/"))
    )
  }

  test("a stray non-part file is still refused when markers are present") {
    val store = new InMemoryObjectStore(buckets)
    val dir = erRun(store, erManifest)
    mark(store, dir, observedErMarkers)
    store.putForeignForTest(S3Location(bucket, dir.key + "researchers/notes.txt"), Array[Byte](1))
    // A zero-byte object whose key does not end in '/' is a file, not a marker.
    store.putForeignForTest(
      S3Location(bucket, dir.key + "assignments/_SUCCESS"),
      Array.emptyByteArray
    )
    assertEquals(
      problems(readEr(store, dir)).toSet,
      Set(
        ExportProblem(ExportProblem.UnlistedFile, "researchers/notes.txt"),
        ExportProblem(ExportProblem.UnlistedFile, "assignments/_SUCCESS")
      )
    )
  }

  test("a dataset directory holding only a marker is still LOAD_EXPORT_MISSING_DATASET") {
    val store = new InMemoryObjectStore(buckets)
    val m = erManifest
    val dir = S3Location(bucket, s"curated/entity-resolution/run=${m.runId}/")
    store.putForeignForTest(
      S3Location(bucket, dir.key + ErRunReader.RunManifestFile),
      CoreJson.encode(m).toOption.get.getBytes(StandardCharsets.UTF_8)
    )
    store.putForeignForTest(
      S3Location(bucket, dir.key + "assignments/part-00000.jsonl"),
      assignmentsPart
    )
    mark(store, dir, Vector("", "researchers", "assignments"))
    assertEquals(
      problems(readEr(store, dir)),
      Vector(ExportProblem(ExportProblem.MissingDataset, ErRunReader.ResearchersDir))
    )
  }

  test("markers count toward the ER listing bound: 999 parts and a marker are truncated") {
    val store = new InMemoryObjectStore(buckets)
    val dir = erRun(store, erManifest)
    (1 until 999).foreach(i =>
      store.putForeignForTest(
        S3Location(bucket, f"${dir.key}researchers/part-$i%05d.jsonl"),
        "\n".getBytes(StandardCharsets.UTF_8)
      )
    )
    assert(readEr(store, dir).isRight, "999 part files alone fit the 1000-object page")
    mark(store, dir, Vector("researchers"))
    assert(codes(readEr(store, dir)).contains(ExportProblem.ListingTruncated))
  }

  // ---- Spark load export (metrics-load, neptune-load input) ------------------------------------

  private val sparkDir = S3Location("graph-bucket", s"graph/spark/run=$GraphRun/")
  private val all = SparkLoadExport.NeptuneDatasets + "researcher-metrics"

  private def openS3(store: ObjectStore): Either[Vector[ExportProblem], VerifiedLoadExport] =
    SparkLoadExport.open(
      ExportSource.objectStore(store, sparkDir),
      GraphRun,
      all,
      1000L,
      64L * 1024 * 1024
    )

  private def sparkExport(): InMemoryObjectStore = {
    val store = new InMemoryObjectStore(buckets)
    LoadExportFixture.writeS3(store, sparkDir, LoadExportFixture.build().all)
    store
  }

  private def sparkStore(store: InMemoryObjectStore): InMemoryObjectStore = {
    // As observed in p14-sample-07 (root, load-manifests/, reports/), plus every load-export
    // directory, where Spark or S3A may equally leave markers.
    val rels = Vector("", "load-manifests", "reports", "load-exports") ++
      all.toVector.sorted.map(d => s"load-exports/$d")
    rels.foreach(r =>
      store.putDirectoryMarkerForTest(sparkDir.bucket, (sparkDir.key + r).stripSuffix("/"))
    )
    store
  }

  test("a Spark load export with markers in every directory verifies and serves its rows") {
    val store = sparkStore(sparkExport())
    val ex = openS3(store).fold(ps => fail(ps.toString), identity)
    assertEquals(ex.datasets.toSet, all)
    assert(ex.rowSource("graph-nodes").toOption.get.open().forall(_.isRight))
  }

  test("a non-zero-byte dataset 'dir/' key and a stray file are still refused in a Spark export") {
    val store = sparkStore(sparkExport())
    store.putForeignForTest(
      S3Location(sparkDir.bucket, sparkDir.key + "load-exports/graph-nodes/"),
      Array[Byte](1)
    )
    assertEquals(
      problems(openS3(store)),
      Vector(ExportProblem(ExportProblem.UnlistedFile, "load-exports/graph-nodes/"))
    )
    val store2 = sparkStore(sparkExport())
    store2.putForeignForTest(
      S3Location(sparkDir.bucket, sparkDir.key + "load-exports/graph-edges/part-00007.jsonl.gz"),
      LoadExportFixture.gzip("{}\n")
    )
    assertEquals(
      problems(openS3(store2)),
      Vector(ExportProblem(
        ExportProblem.UnlistedFile,
        "load-exports/graph-edges/part-00007.jsonl.gz"
      ))
    )
  }

  test("the S3 export source drops markers but counts them toward its bound (LISTING_TRUNCATED)") {
    val store = sparkStore(sparkExport())
    val src = ExportSource.objectStore(store, sparkDir)
    val parts = store.list(sparkDir.bucket, sparkDir.key + "load-exports/graph-nodes/", 1000)
      .toOption.get.count(!_.key.endsWith("/"))
    assertEquals(src.list("load-exports/graph-nodes", parts + 2).map(_.size), Right(parts))
    // parts + 1 raw objects (the marker included) fill a page of parts + 1: refused, not trimmed.
    assert(src.list("load-exports/graph-nodes", parts + 1).left.exists(
      _.isInstanceOf[StorageError.LimitExceeded]
    ))
    // The verifier reports a source's LIMIT_EXCEEDED listing as a truncated listing.
    val built = LoadExportFixture.build()
    val truncating = new ExportSource {
      val describe = "truncating"
      def read(rel: String, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] =
        Right(built.all.get(rel))
      def list(dir: String, max: Int): Either[StorageError, Vector[String]] =
        Left(StorageError.LimitExceeded(s"$dir: listing returned $max objects"))
    }
    assert(codes(SparkLoadExport.open(truncating, GraphRun, all, 1000L, 64L * 1024 * 1024))
      .contains(ExportProblem.ListingTruncated))
  }

  // ---- embedded units (vector-load input) ------------------------------------------------------

  private val unitsDir = S3Location("rag-bucket", s"semantic-context/embedded-units/run=$GraphRun/")

  private def embeddedUnits(store: InMemoryObjectStore): Unit = {
    val lines = EmbeddingFixtures.profiles(3).map(u =>
      upickle.default.write(EmbeddedUnitLine.of(
        EmbeddedUnit(u, EmbeddingFixtures.hashVector(u.text, 8), EmbeddingFixtures.Model)
      ))
    )
    EmbeddedUnitFile.render(GraphRun, lines).foreach { case (rel, b) =>
      store.putForeignForTest(S3Location(unitsDir.bucket, unitsDir.key + rel), b)
    }
  }

  private def readUnits(store: ObjectStore) =
    EmbeddedUnitFile.read(store, unitsDir, GraphRun, 1000, 64L * 1024 * 1024)

  test("an embedded-units directory with markers reads; a non-zero 'dir/' key is refused") {
    val store = new InMemoryObjectStore(buckets)
    embeddedUnits(store)
    store.putDirectoryMarkerForTest(unitsDir.bucket, unitsDir.key)
    store.putDirectoryMarkerForTest(unitsDir.bucket, unitsDir.key + "_temporary")
    val in = readUnits(store).fold(ps => fail(ps.toString), identity)
    assertEquals((in.files, in.units.size, in.rejects), (1, 3, Vector.empty))
    store.putForeignForTest(S3Location(unitsDir.bucket, unitsDir.key + "extra/"), Array[Byte](1))
    assertEquals(
      problems(readUnits(store)),
      Vector(ExportProblem(ExportProblem.UnlistedFile, "extra/"))
    )
  }
}

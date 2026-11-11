package scholarchain.hadoop.config

import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import scholarchain.core.model.SourceType
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.io.RawLayout
import scholarchain.hadoop.pipeline.PipelineDriver

/**
 * The committed local raw zone (`modules/hadoop/local-raw-zone`) is the dataset manifest's layout
 * on the local filesystem: it agrees with the manifest's raw prefixes and with both local
 * configurations, and each of its links resolves to a committed sample inside the repository.
 */
class LocalRawZoneSuite extends munit.FunSuite {
  private val zone = TestSupport.localRawZone
  private val manifest =
    TestSupport.read(TestSupport.repoRoot.resolve("datasets/dataset-manifest.yaml"))

  private def list(p: Path): Vector[Path] =
    Files.list(p).iterator().asScala.toVector.sortBy(_.getFileName.toString)

  test("the manifest's raw prefixes are exactly the raw-layout-v1 snapshot prefixes") {
    assert(
      manifest.contains(
        "raw_prefix_pattern: \"s3://${SCHOLARCHAIN_RAW_BUCKET}/<dataset_id>/snapshot_date=YYYY-MM-DD/\""
      )
    )
    val selected = """(?m)^  selected: \[([^\]]*)\]""".r
      .findFirstMatchIn(manifest)
      .map(_.group(1).split(',').toVector.map(_.trim))
      .getOrElse(fail("no portfolio.selected"))
    // Every manifest dataset ID passes the dataset-ID check, and only those do.
    assertEquals(selected.sorted, SourceType.values.map(_.wire).sorted)
    selected.foreach(id => assert(RawLayout.requireDatasetId(id).isRight, id))
    val prefixes =
      """raw_prefix: "s3://\$\{SCHOLARCHAIN_RAW_BUCKET\}/([^/"]+)/snapshot_date=([^/"]+)/"""".r
        .findAllMatchIn(manifest)
        .map(m => m.group(1) -> m.group(2))
        .toVector
    assertEquals(prefixes.map(_._1).sorted, selected.sorted)
    prefixes.foreach { case (id, date) =>
      val source = SourceType.fromWire(id).get
      if (date == "YYYY-MM-DD") assertEquals(source, SourceType.Crossref) // TBD-at-retrieval
      else {
        // Same snapshot in the local configuration, and RawLayout builds the manifest's prefix.
        assertEquals(TestSupport.Snapshots(source), date, id)
        assertEquals(
          RawLayout.snapshotPrefix("s3://raw-bucket/", source, date).map(_.toString + "/"),
          Right(s"s3://raw-bucket/$id/snapshot_date=$date/")
        )
      }
    }
    // The DTD named by the DOCTYPE lives in the dblp snapshot prefix.
    assert(manifest.contains("system_id: \"dblp-2023-06-28.dtd\""))
    assert(Files.isRegularFile(TestSupport.snapshotDir(
      zone,
      SourceType.Dblp
    ).resolve("dblp-2023-06-28.dtd")))
  }

  test("one snapshot directory per dataset, matching both local configurations") {
    assertEquals(
      list(zone).filter(Files.isDirectory(_)).map(_.getFileName.toString),
      SourceType.values.map(_.wire).sorted
    )
    SourceType.values.foreach { s =>
      assertEquals(
        list(zone.resolve(s.wire)).map(_.getFileName.toString),
        Vector(s"snapshot_date=${TestSupport.Snapshots(s)}")
      )
    }
    for (file <- Vector(TestSupport.localConfig, TestSupport.erGoldConfig)) {
      val (cfg, _) = TestSupport.config(zone, TestSupport.tempDir("zone-out"), file = file)
      assertEquals(cfg.snapshots, TestSupport.Snapshots, file.toString)
      val layout = RawLayout.resolve(cfg).fold(e => fail(s"$file: $e"), identity)
      assertEquals(
        layout.dblpDtdDirectory.map(_.toUri.getPath),
        Some(TestSupport.snapshotDir(zone, SourceType.Dblp).toString)
      )
      // Every configured glob matches at least one file under its snapshot prefix.
      PipelineDriver
        .expandInputs(TestSupport.hadoopConf(TestSupport.tempDir("zone-tmp")), layout)
        .fold(e => fail(s"$file: $e"), identity)
    }
  }

  test("every link resolves inside the repository: samples or the fixture DTD, nothing else") {
    val samples = TestSupport.samples.toRealPath()
    // The committed source of the test-fixture DTD (the classpath copy lives under target/).
    val dtd = TestSupport.repoRoot
      .resolve("modules/hadoop/src/test/resources/scholarchain/hadoop/dtd/dblp-2023-06-28.dtd")
      .toRealPath()
    val repo = TestSupport.repoRoot.toRealPath()
    val entries = SourceType.values.flatMap(s => list(TestSupport.snapshotDir(zone, s)))
    assert(entries.size >= 8, entries.toString)
    entries.foreach { e =>
      assert(Files.isSymbolicLink(e), s"$e is not a link: the local raw zone holds no data")
      val target = Files.readSymbolicLink(e)
      assert(!target.isAbsolute, s"$e -> $target must be relative")
      val real = e.toRealPath()
      assert(real.startsWith(repo), s"$e resolves outside the repository: $real")
      assert(real.startsWith(samples) || real == dtd, s"$e -> $real")
    }
  }
}

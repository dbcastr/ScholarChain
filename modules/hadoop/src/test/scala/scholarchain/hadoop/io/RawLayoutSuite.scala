package scholarchain.hadoop.io

import org.apache.hadoop.fs.Path
import scholarchain.core.model.SourceType
import scholarchain.hadoop.TestSupport

/** Unit tests of the raw-layout-v1 rules (decision D2): resolution, traversal, DTD, provenance. */
class RawLayoutSuite extends munit.FunSuite {
  private val out = TestSupport.tempDir("layout-out")

  /** The core loader's verdict on the committed local config, optionally rewritten first. */
  private def load(root: String, dtd: Option[String], edit: String => String) = {
    val env = Map(
      "SCHOLARCHAIN_HADOOP_INPUT_ROOT" -> root,
      "SCHOLARCHAIN_HADOOP_OUTPUT_ROOT" -> out.toString,
      "SCHOLARCHAIN_DBLP_DTD_DIR" ->
        dtd.getOrElse(root.stripSuffix("/") + "/dblp/snapshot_date=2026-10-03")
    )
    val doc = scholarchain.core.config.ConfigLoader
      .fromText(edit(TestSupport.read(TestSupport.localConfig)), "t.yaml", env)
      .fold(es => fail(es.mkString("; ")), identity)
    scholarchain.core.config.HadoopConfig.from(doc)
  }

  private def cfg(
      root: String,
      dtd: Option[String] = None,
      edit: String => String = identity
  ) = load(root, dtd, edit).fold(es => fail(es.mkString("; ")), identity)

  test("each dataset resolves to <inputRoot>/<dataset_id>/snapshot_date=<configured snapshot>") {
    val expected: Map[SourceType, String] = Map(
      SourceType.Dblp -> "s3://raw-bucket/dblp/snapshot_date=2026-10-03",
      SourceType.OpenAlex -> "s3://raw-bucket/openalex/snapshot_date=2026-10-14",
      SourceType.Orcid -> "s3://raw-bucket/orcid/snapshot_date=2025-10-20",
      SourceType.Crossref -> "s3://raw-bucket/crossref/snapshot_date=2026-10-21",
      SourceType.OpenCitations -> "s3://raw-bucket/opencitations/snapshot_date=2026-09-08"
    )
    val r = RawLayout.resolve(cfg("s3://raw-bucket/")).fold(e => fail(e), identity)
    assertEquals(r.inputRoot.toString, "s3://raw-bucket/")
    assertEquals(r.prefixes.map { case (s, p) => s -> p.toString }, expected)
    // Globs resolve under their own dataset's prefix (not the input root).
    val byKey = r.inputs.map(i => i.key -> (i.source, i.prefix.toString)).toMap
    assertEquals(byKey("dblp"), (SourceType.Dblp, expected(SourceType.Dblp)))
    assertEquals(byKey("openalexTopics"), (SourceType.OpenAlex, expected(SourceType.OpenAlex)))
    assertEquals(byKey("orcidSummaries"), (SourceType.Orcid, expected(SourceType.Orcid)))
    assertEquals(byKey("crossrefWorks"), (SourceType.Crossref, expected(SourceType.Crossref)))
    assertEquals(
      byKey("opencitations"),
      (SourceType.OpenCitations, expected(SourceType.OpenCitations))
    )
    assertEquals(r.dblpDtdDirectory.map(_.toString), Some(expected(SourceType.Dblp)))
    // A bucket root without the trailing slash and the s3a scheme resolve the same way.
    assertEquals(
      RawLayout.snapshotPrefix(
        "s3a://raw-bucket",
        SourceType.Crossref,
        "2026-10-21"
      ).map(_.toString),
      Right("s3a://raw-bucket/crossref/snapshot_date=2026-10-21")
    )
    // A local root resolves the same layout.
    assertEquals(
      RawLayout.snapshotPrefix("/data/raw", SourceType.Orcid, "2025-10-20").map(_.toString),
      Right("/data/raw/orcid/snapshot_date=2025-10-20")
    )
  }

  test("a changed snapshot date moves every path with it; the date is never taken from a glob") {
    val r = RawLayout
      .resolve(cfg(
        "s3://raw-bucket/",
        Some("s3://raw-bucket/dblp/snapshot_date=2026-11-01"),
        _.replace("dblp: \"2026-10-03\"", "dblp: \"2026-11-01\"")
      ))
      .fold(e => fail(e), identity)
    assertEquals(
      r.prefixes(SourceType.Dblp).toString,
      "s3://raw-bucket/dblp/snapshot_date=2026-11-01"
    )
    // A glob that names a snapshot (the old or any other date) is refused.
    for (
      g <- Vector(
        "snapshot_date=2026-10-03/*.xml",
        "samples/snapshot_date=2026-09-01/*.xml",
        "dblp/*.xml",
        "dblp/snapshot_date=2026-10-03/*.xml"
      )
    ) {
      val e = RawLayout.checkGlob("dblp", g)
      assert(e.isLeft, g)
    }
    // Layer 1 (core): the YAML form is refused at load time, at the glob's exact path.
    val oldGlob = "dblp/snapshot_date=2026-10-03/*.xml"
    val yamlEdit: String => String = text => {
      val edited = text.replace("dblp: [\"samples/*.xml\"]", s"dblp: [\"$oldGlob\"]")
      assertNotEquals(edited, text, "the YAML edit must apply")
      edited
    }
    val core = load("s3://raw-bucket/", None, yamlEdit)
    assert(
      core.left.exists(_.exists(e =>
        e.path == "hadoop.inputs.dblp[0]" && e.message.contains("snapshot_date= segment")
      )),
      core.toString
    )
    // Layer 2 (hadoop): the same glob injected past the core loader is refused by RawLayout.
    val base = cfg("s3://raw-bucket/")
    val bad = RawLayout.resolve(base.copy(inputs = base.inputs.copy(dblp = Vector(oldGlob))))
    assert(bad.left.exists(_.contains("hadoop.inputs.dblp")), bad.toString)
  }

  test("the dblp DTD directory must be the dblp snapshot prefix") {
    val ok = RawLayout.resolve(cfg(
      "s3://raw-bucket",
      Some("s3://raw-bucket/dblp/snapshot_date=2026-10-03/")
    ))
    assertEquals(
      ok.map(_.dblpDtdDirectory.map(_.toString)),
      Right(Some("s3://raw-bucket/dblp/snapshot_date=2026-10-03"))
    )
    for (
      dtd <- Vector(
        "s3://raw-bucket/dblp/snapshot_date=2026-09-01", // another snapshot
        "s3://raw-bucket/raw/dblp/2026-10-03", // the old raw/ layout
        "s3://other-bucket/dblp/snapshot_date=2026-10-03", // another bucket
        "s3://raw-bucket/dtd", // a side directory
        "/local/dblp/snapshot_date=2026-10-03" // another scheme
      )
    ) {
      val r = RawLayout.resolve(cfg("s3://raw-bucket/", Some(dtd)))
      assert(r.left.exists(_.contains("hadoop.dblpDtdDirectory")), s"$dtd: $r")
    }
  }

  test("the DOCTYPE system ID resolves inside the dblp snapshot prefix, never elsewhere") {
    val dir = new Path("s3://raw-bucket/dblp/snapshot_date=2026-10-03")
    assertEquals(
      RawLayout.dtdPath(dir, "dblp-2023-06-28.dtd").map(_.toString),
      Right("s3://raw-bucket/dblp/snapshot_date=2026-10-03/dblp-2023-06-28.dtd")
    )
    for (
      sys <- Vector(
        "..",
        ".",
        "https:dblp.dtd",
        "http://dblp.org/dblp.dtd",
        "../dblp.dtd",
        "sub/dblp.dtd",
        "a\\b.dtd",
        "",
        "{a,b}.dtd"
      )
    ) assert(RawLayout.dtdPath(dir, sys).isLeft, sys)
  }

  test("traversal, schemes, and unsafe segments are refused in roots, globs, IDs, and dates") {
    for (
      root <- Vector(
        "s3://raw-bucket/raw/", // a key prefix: not the bucket root
        "s3://raw-bucket/dblp/snapshot_date=2026-10-03/",
        "s3:///", // no bucket
        "/data/../etc",
        "/data/./raw",
        "relative/root",
        "hdfs://nn/raw",
        "https://example.org/raw",
        "/data/raw?x=1",
        "s3://raw-bucket/#frag"
      )
    ) assert(RawLayout.checkInputRoot(root).isLeft, root)
    for (
      g <- Vector(
        "../dblp/*.xml",
        "samples/../../orcid/*.xml",
        "/abs/*.xml",
        "s3://other/*.xml",
        "samples//x.xml",
        "./x.xml",
        "{..,x}/*.xml",
        "a\\..\\b",
        "samples/ x.xml",
        ""
      )
    ) assert(RawLayout.checkGlob("dblp", g).isLeft, g)
    assert(RawLayout.checkGlob("dblp", "samples/*.xml").isRight)
    assert(RawLayout.checkGlob("orcidSummaries", "samples/summaries-2025/*.xml").isRight)
    for (id <- Vector("DBLP", "dblp/..", "semanticscholar", "s2", "", "dblp-x", null))
      assert(RawLayout.requireDatasetId(id).isLeft, String.valueOf(id))
    SourceType.values.foreach(s => assertEquals(RawLayout.requireDatasetId(s.wire), Right(s)))
    for (d <- Vector("2026-02-30", "2026-13-01", "26-10-03", "2026-10-3", "YYYY-MM-DD", "TBD"))
      assert(RawLayout.requireSnapshotDate(d).isLeft, d)
    assert(RawLayout.snapshotPrefix("s3://b/", SourceType.Dblp, "2026-02-30").isLeft)
    // The whole configuration reports a traversing glob before any file system access, even if
    // the core check were bypassed (core refuses a '..' segment as well).
    val base = cfg("s3://raw-bucket/")
    val r = RawLayout.resolve(base.copy(inputs =
      base.inputs.copy(opencitations =
        Vector("samples/../../../dblp/snapshot_date=2026-10-03/*.xml")
      )
    ))
    assert(r.left.exists(_.contains("hadoop.inputs.opencitations")), r.toString)
    val braces = RawLayout.resolve(base.copy(inputs =
      base.inputs.copy(crossrefWorks = Vector("{..,samples}/*.jsonl"))
    ))
    assert(braces.left.exists(_.contains("hadoop.inputs.crossrefWorks")), braces.toString)
    val badRoot = RawLayout.resolve(base.copy(inputRoot = "s3://raw-bucket/raw/"))
    assert(badRoot.left.exists(_.contains("hadoop.inputRoot")), badRoot.toString)
  }

  test("record provenance must equal the dataset and snapshot of the path read") {
    assertEquals(
      RawLayout.checkProvenance(
        SourceType.Dblp,
        "2026-10-03",
        "dblp/snapshot_date=2026-10-03/a.xml"
      ),
      Right(())
    )
    assertEquals(
      RawLayout.checkProvenance(
        SourceType.Orcid,
        "2025-10-20",
        "orcid/snapshot_date=2025-10-20/samples/summaries-2025/x.xml"
      ),
      Right(())
    )
    for (
      (source, snap, file) <- Vector(
        (SourceType.Dblp, "2026-10-03", "dblp/snapshot_date=2026-09-01/a.xml"), // other date
        (SourceType.Dblp, "2026-10-03", "openalex/snapshot_date=2026-10-03/a.xml"), // other dataset
        (SourceType.Dblp, "2026-10-03", "dblp/a.xml"), // old layout
        (SourceType.Dblp, "2026-10-03", "dblp/snapshot_date=2026-10-03"), // the prefix itself
        (SourceType.Dblp, "2026-10-03", "dblp/snapshot_date=2026-10-03/../x/a.xml"),
        (SourceType.Dblp, "2026-10-03", "file:/elsewhere/dblp/snapshot_date=2026-10-03/a.xml"),
        (SourceType.Dblp, "2026-02-30", "dblp/snapshot_date=2026-02-30/a.xml") // not a date
      )
    ) assert(RawLayout.checkProvenance(source, snap, file).isLeft, s"$source $snap $file")
  }

  test("isUnder compares scheme, bucket, and path boundary") {
    val p = new Path("s3://raw-bucket/dblp/snapshot_date=2026-10-03")
    assert(RawLayout.isUnder(new Path("s3://raw-bucket/dblp/snapshot_date=2026-10-03/a.xml"), p))
    assert(!RawLayout.isUnder(new Path("s3://raw-bucket/dblp/snapshot_date=2026-10-030/a"), p))
    assert(!RawLayout.isUnder(new Path("s3://other/dblp/snapshot_date=2026-10-03/a.xml"), p))
    assert(!RawLayout.isUnder(new Path("s3a://raw-bucket/dblp/snapshot_date=2026-10-03/a"), p))
    assert(!RawLayout.isUnder(p, p))
    assert(RawLayout.isUnder(new Path("file:/r/dblp/x"), new Path("/r")))
  }
}

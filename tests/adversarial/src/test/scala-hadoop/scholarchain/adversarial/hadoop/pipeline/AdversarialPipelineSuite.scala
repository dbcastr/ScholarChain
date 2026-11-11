package scholarchain.adversarial.hadoop.pipeline

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.conf.Configuration
import scholarchain.core.config.{ConfigDocument, ConfigLoader, HadoopConfig}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  AuthorMention,
  AuthorshipRecord,
  CoauthorPairCandidate,
  ExactIdGroup,
  MatchCandidate,
  PublicationTeam,
  RejectRecord,
  WorkRecord
}
import scholarchain.adversarial.hadoop.RepeatedRejectFixtures
import scholarchain.hadoop.contracts.{ConflictRecord, OversizeBlock, OversizeTeam}
import scholarchain.hadoop.pipeline.{PipelineDriver, PipelineResult}

/**
 * Adversarial LocalJobRunner runs of all five real MapReduce jobs (owner: test-engineer).
 *
 * Wired into `sbt check` by build-engineer (phase 04, build round 2): the adversarialTests project
 * has the Hadoop client jars in Test scope, a forked JVM with the Java 17 module openings, and this
 * `src/test/scala-hadoop` source root. Run it alone with
 * `sbt "adversarialTests/testOnly scholarchain.adversarial.hadoop.pipeline.*"`.
 *
 * Fixture A (`mixed`) counts are derived by hand from the records written in `mixedRoot`; each
 * assertion names the records behind its number. Since the hadoop round-3 repair, differing
 * versions of one source record are quarantined together whatever their work IDs (shuffle key
 * `<source>|<sourceRecordId>`), so neither version of journals/adv/KD is emitted.
 *
 * Every fixture follows `raw-layout-v1` (decision D2): files sit under
 * `<inputRoot>/<dataset_id>/snapshot_date=<snapshot>/`, globs are relative to that prefix, and the
 * fixture DTD sits in each input root's dblp snapshot prefix. Fixture E attacks the layout itself.
 */
class AdversarialPipelineSuite extends munit.FunSuite {
  override val munitTimeout = scala.concurrent.duration.Duration(900, "s")

  private val CodeVersion = "fedcba9876543210fedcba9876543210fedcba98"
  private val DtdName = "adversarial-1.dtd"

  // ------------------------------------------------------------------------------------------
  // Fixture plumbing
  // ------------------------------------------------------------------------------------------

  private val latin1Names = Vector(
    "nbsp",
    "iexcl",
    "cent",
    "pound",
    "curren",
    "yen",
    "brvbar",
    "sect",
    "uml",
    "copy",
    "ordf",
    "laquo",
    "not",
    "shy",
    "reg",
    "macr",
    "deg",
    "plusmn",
    "sup2",
    "sup3",
    "acute",
    "micro",
    "para",
    "middot",
    "cedil",
    "sup1",
    "ordm",
    "raquo",
    "frac14",
    "frac12",
    "frac34",
    "iquest",
    "Agrave",
    "Aacute",
    "Acirc",
    "Atilde",
    "Auml",
    "Aring",
    "AElig",
    "Ccedil",
    "Egrave",
    "Eacute",
    "Ecirc",
    "Euml",
    "Igrave",
    "Iacute",
    "Icirc",
    "Iuml",
    "ETH",
    "Ntilde",
    "Ograve",
    "Oacute",
    "Ocirc",
    "Otilde",
    "Ouml",
    "times",
    "Oslash",
    "Ugrave",
    "Uacute",
    "Ucirc",
    "Uuml",
    "Yacute",
    "THORN",
    "szlig",
    "agrave",
    "aacute",
    "acirc",
    "atilde",
    "auml",
    "aring",
    "aelig",
    "ccedil",
    "egrave",
    "eacute",
    "ecirc",
    "euml",
    "igrave",
    "iacute",
    "icirc",
    "iuml",
    "eth",
    "ntilde",
    "ograve",
    "oacute",
    "ocirc",
    "otilde",
    "ouml",
    "divide",
    "oslash",
    "ugrave",
    "uacute",
    "ucirc",
    "uuml",
    "yacute",
    "thorn",
    "yuml"
  )

  /**
   * The snapshot of each dataset, as configured in [[yaml]]. Under `raw-layout-v1` (decision D2)
   * every input file lives under `<inputRoot>/<dataset_id>/snapshot_date=<snapshot>/`, and every
   * glob is relative to that prefix.
   */
  private val Snapshots: Map[String, String] = Map(
    "dblp" -> "2026-10-03",
    "openalex" -> "2026-10-14",
    "orcid" -> "2025-10-20",
    "crossref" -> "2026-10-21",
    "opencitations" -> "2026-09-08"
  )

  /** `<dataset_id>/snapshot_date=<snapshot>`, relative to an input root. */
  private def snapRel(ds: String): String = s"$ds/snapshot_date=${Snapshots(ds)}"

  /** Creates and returns the snapshot prefix of `ds` under `root`. */
  private def snapDir(root: Path, ds: String): Path =
    Files.createDirectories(root.resolve(snapRel(ds)))

  /** The dblp snapshot prefix, which is also the DTD directory (`raw-layout-v1`). */
  private def dtdDirOf(root: Path): Path = root.resolve(snapRel("dblp"))

  /**
   * A fresh input root with the fixture DTD in its dblp snapshot prefix. The DTD directory is part
   * of the config hash, hence of the run ID; it is fixed per input root.
   */
  private def newRoot(prefix: String): Path = {
    val root = Files.createTempDirectory(prefix)
    writeDtd(snapDir(root, "dblp"))
    root
  }

  private def writeDtd(dir: Path): Unit = {
    val text = latin1Names.zipWithIndex
      .map { case (n, i) => s"""<!ENTITY $n "&#${160 + i};">""" }
      .mkString("\n")
    Files.write(dir.resolve(DtdName), text.getBytes(StandardCharsets.ISO_8859_1)): Unit
  }

  private def yaml(inputs: Map[String, Seq[String]], maxRecordBytes: Int): String = {
    val names = Vector(
      "dblp",
      "openalexWorks",
      "openalexAuthors",
      "openalexInstitutions",
      "openalexSources",
      "openalexTopics",
      "crossrefWorks",
      "orcidSummaries",
      "opencitations"
    )
    val inputLines = names
      .map(n => s"    $n: [${inputs.getOrElse(n, Nil).map(g => "\"" + g + "\"").mkString(", ")}]")
      .mkString("\n")
    s"""configVersion: "scholarchain-config-v1"
       |hadoop:
       |  inputRoot: "$${SCHOLARCHAIN_HADOOP_INPUT_ROOT}"
       |  outputRoot: "$${SCHOLARCHAIN_HADOOP_OUTPUT_ROOT}"
       |  dblpDtdDirectory: "$${SCHOLARCHAIN_DBLP_DTD_DIR}"
       |  snapshots:
       |    dblp: "2026-10-03"
       |    openalex: "2026-10-14"
       |    orcid: "2025-10-20"
       |    crossref: "2026-10-21"
       |    opencitations: "2026-09-08"
       |  inputs:
       |$inputLines
       |  dblp:
       |    recordElements: [article, inproceedings, proceedings, book, incollection, phdthesis, mastersthesis, www, person, data]
       |    retainedRecordTypes: [article, inproceedings, incollection]
       |    yearStart: 1936
       |    yearEnd: 2026
       |    maxRecordBytes: $maxRecordBytes
       |  venuePolicyVersion: "venue-name-v1"
       |  teams:
       |    sources: [dblp]
       |    largeTeamThreshold: 10
       |    maxPairExpansionTeamSize: 100
       |  blocking:
       |    maxBlockSize: 50
       |    oversizeSampleMembers: 20
       |    titleKeyTokens: 3
       |    maxCoauthorContext: 50
       |    blockingPolicyVersion: "blocking-v1"
       |    featurePolicyVersion: "match-features-v1"
       |  identifiers:
       |    maxGroupMembers: 1000
       |  provenance:
       |    maxSourceRecordIds: 100
       |  rejects:
       |    maxExcerptChars: 2000
       |  partitions:
       |    normalize: 4
       |    identifiers: 2
       |    blocking: 4
       |    candidates: 2
       |    teams: 4
       |  mapreduce:
       |    intermediateCompressionCodec: "org.apache.hadoop.io.compress.DefaultCodec"
       |    outputCompressionCodec: "none"
       |""".stripMargin
  }

  /** Loads the suite config through core (`ConfigLoader` and `HadoopConfig.from`). */
  private def load(
      inputRoot: Path,
      outputRoot: Path,
      inputs: Map[String, Seq[String]],
      maxRecordBytes: Int
  ): Either[String, (ConfigDocument, HadoopConfig)] =
    for {
      doc <- ConfigLoader
        .fromText(
          yaml(inputs, maxRecordBytes),
          "adv.yaml",
          Map(
            "SCHOLARCHAIN_HADOOP_INPUT_ROOT" -> inputRoot.toString,
            "SCHOLARCHAIN_HADOOP_OUTPUT_ROOT" -> outputRoot.toString,
            "SCHOLARCHAIN_DBLP_DTD_DIR" -> dtdDirOf(inputRoot).toString
          )
        )
        .left
        .map(_.mkString("; "))
      cfg <- HadoopConfig.from(doc).left.map(_.mkString("; "))
    } yield (doc, cfg)

  private def run(
      inputRoot: Path,
      outputRoot: Path,
      inputs: Map[String, Seq[String]],
      maxRecordBytes: Int = 1048576,
      splitMaxBytes: Option[Long] = None
  ): PipelineResult =
    attempt(inputRoot, outputRoot, inputs, maxRecordBytes, splitMaxBytes).fold(
      e => fail(e),
      identity
    )

  /**
   * Like [[run]], but returns the driver's refusal instead of failing the test. `inject` edits the
   * loaded config before the driver sees it, to reach hadoop's own checks past core's.
   */
  private def attempt(
      inputRoot: Path,
      outputRoot: Path,
      inputs: Map[String, Seq[String]],
      maxRecordBytes: Int = 1048576,
      splitMaxBytes: Option[Long] = None,
      inject: HadoopConfig => HadoopConfig = identity
  ): Either[String, PipelineResult] = {
    val (doc, loaded) =
      load(inputRoot, outputRoot, inputs, maxRecordBytes).fold(e => fail(e), identity)
    val cfg = inject(loaded)
    val conf = new Configuration()
    conf.set("mapreduce.framework.name", "local")
    conf.set("fs.defaultFS", "file:///")
    conf.set(
      "hadoop.tmp.dir",
      outputRoot.resolveSibling(outputRoot.getFileName.toString + "-tmp").toString
    )
    splitMaxBytes.foreach(b => conf.setLong("mapreduce.input.fileinputformat.split.maxsize", b))
    PipelineDriver
      .run(conf, cfg, doc.canonicalHash, CodeVersion, 1, PipelineDriver.AllStages, _ => ())
  }

  private def lines(r: PipelineResult, rel: String): Vector[String] = {
    val dir = Path.of(r.runDir.toUri.getPath, rel)
    if (!Files.exists(dir)) Vector.empty
    else
      Files.list(dir).iterator().asScala.toVector
        .filter(_.getFileName.toString.startsWith("part-"))
        .sortBy(_.getFileName.toString)
        .flatMap(f => Files.readAllLines(f, StandardCharsets.UTF_8).asScala.toVector)
  }

  private def decode[A: upickle.default.Reader: scholarchain.core.validation.Validator](
      ls: Vector[String]
  ): Vector[A] =
    ls.map(l => CoreJson.decode[A](l).fold(e => fail(s"invalid record: $e\n$l"), identity))

  private def counters(r: PipelineResult, stage: String): Map[String, Long] =
    r.stages.find(_.stage == stage).get.counters.map { case (k, v) =>
      k.substring(k.indexOf('/') + 1) -> v
    }

  /** Every regular file of the run tree as text (for leak checks). */
  private def allText(r: PipelineResult): String = {
    val root = Path.of(r.runDir.toUri.getPath)
    Files.walk(root).iterator().asScala.toVector
      .filter(p => Files.isRegularFile(p) && !p.getFileName.toString.endsWith(".crc"))
      .map(p => new String(Files.readAllBytes(p), StandardCharsets.UTF_8))
      .mkString("\n")
  }

  // ------------------------------------------------------------------------------------------
  // Fixture A: mixed adversarial records from all five datasets
  // ------------------------------------------------------------------------------------------

  private def art(
      key: String,
      authors: Seq[String],
      title: String,
      year: String = "2020",
      extra: String = ""
  ): String =
    s"""<article key="$key">""" + authors.map(a => s"<author>$a</author>").mkString +
      s"<title>$title</title><year>$year</year><journal>J. Adv.</journal>$extra</article>\n"

  private lazy val canaryFile: Path = {
    val d = Files.createTempDirectory("adv-canary")
    val f = d.resolve("canary.txt")
    Files.write(f, "CANARY-PIPELINE-5e1d".getBytes(StandardCharsets.UTF_8))
    f
  }

  private lazy val mixedRoot: Path = {
    val root = newRoot("adv-mixed-in")
    snapDir(root, "dblp")
    val sb = new StringBuilder
    sb.append("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n")
    sb.append(s"<!DOCTYPE dblp SYSTEM \"$DtdName\">\n<dblp>\n")
    sb.append(art(
      "journals/adv/G1",
      Seq("Hans M&uuml;ller", "Ann Lee"),
      "Shared One.",
      extra = "<ee>https://doi.org/10.9999/SHARED</ee>"
    ))
    sb.append(art(
      "journals/adv/G2",
      Seq("Bo Kim", "Cy Dee"),
      "Shared Two.",
      extra = "<ee>http://dx.doi.org/10.9999/shared</ee>"
    ))
    sb.append(art("journals/adv/N1", Seq("Hans Mu&#776;ller"), "Nfd Spelling.", "2021"))
    sb.append(art("journals/adv/X1", Seq("Eve"), "Leak &xxe; here"))
    sb.append("""<article key="journals/adv/M1"><author>A B</author><title>T</titel><year>2020</year></article>""" +
      "\n")
    sb.append(art("journals/adv/NA", Nil, "No Authors."))
    sb.append(
      """<article key="journals/adv/NY"><author>A B</author><title>No Year.</title></article>""" +
        "\n"
    )
    sb.append("""<article key="journals/adv/NT"><author>A B</author><year>2020</year></article>""" +
      "\n")
    sb.append(art("", Seq("A B"), "Empty Key."))
    sb.append(art("journals/adv/K1", Seq("C D"), "Version one."))
    sb.append(art("journals/adv/K1", Seq("C D"), "Version two."))
    val same = art("journals/adv/SAME", Seq("E F"), "Same.")
    sb.append(same).append(same)
    sb.append(art(
      "journals/adv/KD",
      Seq("Ann Lee"),
      "With Doi.",
      extra = "<ee>https://doi.org/10.9999/kd</ee>"
    ))
    sb.append(art("journals/adv/KD", Seq("Ann Lee"), "Without Doi."))
    sb.append("""<article key="journals/adv/O1"><author orcid="0000-0002-1825-0097">Josiah Carberry</author><title>Orcid One.</title><year>2020</year><journal>J</journal></article>""" +
      "\n")
    sb.append("""<article key="journals/adv/O2"><author orcid="https://orcid.org/0000-0002-1825-0097">J. Carberry-Smith</author><title>Orcid Two.</title><year>2021</year><journal>J</journal></article>""" +
      "\n")
    sb.append(art("journals/adv/OV", Seq("Big Record"), "x" * 5000))
    sb.append(art("journals/adv/FW", Seq("A B"), "Full Width Year.", "\uff12\uff10\uff12\uff10"))
    sb.append(art("journals/adv/EMO", Seq("&#129302;"), "Emoji Author."))
    sb.append("""<article key="journals/adv/TT"><author>G H</author><title>Cut""")
    val bom = Array[Byte](0xef.toByte, 0xbb.toByte, 0xbf.toByte)
    Files.write(
      root.resolve(snapRel("dblp")).resolve("adv.xml"),
      bom ++ sb.toString.getBytes(StandardCharsets.UTF_8)
    )

    snapDir(root, "openalex")
    val oa = Vector(
      """{"id":"https://openalex.org/W901","doi":"https://doi.org/10.9999/shared","title":"Shared One","authorships":[{"author":{"id":"https://openalex.org/A1","display_name":"Ann Lee"},"raw_author_name":"Ann Lee"}]}""",
      """{"id":"https://openalex.org/W902","title":"Alpha"}""",
      """{"id":"https://openalex.org/W902","title":"Beta"}""",
      """{"id":"https://openalex.org/W903"}""",
      """not json at all""",
      "   "
    )
    Files.write(
      root.resolve(snapRel("openalex")).resolve("works.jsonl"),
      oa.mkString("\n").getBytes(StandardCharsets.UTF_8)
    )

    snapDir(root, "crossref")
    Files.write(
      root.resolve(snapRel("crossref")).resolve("works.jsonl"),
      Vector(
        """{"DOI":"10.9999/CR1","title":["Cross"],"author":[{"given":"Ann","family":"Lee"}]}""",
        """{"title":["No Doi"]}"""
      ).mkString("\n").getBytes(StandardCharsets.UTF_8)
    )

    snapDir(root, "orcid")
    def orcidXml(doctype: String, givenName: String) =
      s"""<?xml version="1.0" encoding="UTF-8"?>
         |$doctype
         |<record:record xmlns:common="http://www.orcid.org/ns/common" xmlns:record="http://www.orcid.org/ns/record" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details">
         |<common:orcid-identifier><common:path>0000-0002-1825-0097</common:path></common:orcid-identifier>
         |<person:person><person:name><personal-details:given-names>$givenName</personal-details:given-names>
         |<personal-details:family-name>Carberry</personal-details:family-name></person:name></person:person>
         |</record:record>""".stripMargin
    Files.write(
      root.resolve(snapRel("orcid")).resolve("good.xml"),
      orcidXml("", "Josiah").getBytes(StandardCharsets.UTF_8)
    )
    Files.write(
      root.resolve(snapRel("orcid")).resolve("xxe.xml"),
      orcidXml(s"""<!DOCTYPE r [<!ENTITY xxe SYSTEM "${canaryFile.toUri}">]>""", "&xxe;")
        .getBytes(StandardCharsets.UTF_8)
    )

    snapDir(root, "opencitations")
    Files.write(
      root.resolve(snapRel("opencitations")).resolve("citations.jsonl"),
      Vector(
        """{"oci":"0601-0602","citing":"omid:br/0601 doi:10.9999/shared","cited":"omid:br/0602"}""",
        """{"citing":"omid:br/1","cited":"omid:br/2"}"""
      ).mkString("\n").getBytes(StandardCharsets.UTF_8)
    )
    root
  }

  private lazy val mixed: PipelineResult = run(
    mixedRoot,
    Files.createTempDirectory("adv-mixed-out").resolve("out"),
    Map(
      "dblp" -> Seq("*.xml"),
      "openalexWorks" -> Seq("works.jsonl"),
      "crossrefWorks" -> Seq("works.jsonl"),
      "orcidSummaries" -> Seq("*.xml"),
      "opencitations" -> Seq("*.jsonl")
    ),
    maxRecordBytes = 4096
  )

  test("mixed: every input record is accepted or rejected; rejects are valid RejectRecords") {
    val n = counters(mixed, "normalize")
    val sources = Vector("dblp", "openalex", "crossref", "orcid", "opencitations")
    assertEquals(
      sources.map(s =>
        (
          s,
          n.getOrElse(s"$s.INPUT_RECORDS", 0L),
          n.getOrElse(s"$s.ACCEPTED", 0L),
          n.getOrElse(s"$s.REJECTED", 0L)
        )
      ),
      Vector(
        ("dblp", 21L, 11L, 10L),
        ("openalex", 5L, 3L, 2L),
        ("crossref", 2L, 1L, 1L),
        ("orcid", 2L, 1L, 1L),
        ("opencitations", 2L, 1L, 1L)
      )
    )
    assertEquals(n("openalex.BLANK_LINE"), 1L)
    assertEquals(
      Vector("SCHEMA_FAILURE", "MISSING_REQUIRED_FIELD", "MISSING_KEY", "TRUNCATED_RECORD")
        .map(c => c -> n.getOrElse(s"dblp.$c", 0L)),
      Vector(
        "SCHEMA_FAILURE" -> 4L,
        "MISSING_REQUIRED_FIELD" -> 3L,
        "MISSING_KEY" -> 1L,
        "TRUNCATED_RECORD" -> 2L
      )
    )
    val rejects = decode[RejectRecord](lines(mixed, "normalize/rejects"))
    assertEquals(rejects.size.toLong, n("written.rejects"))
    assertEquals(rejects.size, 15)
    assert(rejects.forall(r => r.runId == mixed.runId && !r.recordRetained))
    assertEquals(
      rejects.filter(_.source.wire == "dblp").map(_.reasonCode).sorted,
      Vector(
        "CONTRACT_VIOLATION",
        "MALFORMED_XML",
        "MALFORMED_YEAR",
        "MISSING_KEY",
        "MISSING_TITLE",
        "MISSING_YEAR",
        "NO_AUTHORS",
        "OVERSIZE",
        "TRUNCATED",
        "UNKNOWN_ENTITY"
      )
    )
    assertEquals(
      rejects.filter(_.source.wire != "dblp").map(r => (r.source.wire, r.reasonCode)).sorted,
      Vector(
        ("crossref", "MISSING_KEY"),
        ("openalex", "MALFORMED_JSON"),
        ("openalex", "MISSING_TITLE"),
        ("opencitations", "MISSING_KEY"),
        ("orcid", "MALFORMED_XML")
      )
    )
    // raw-layout-v1: each reject names the file actually read, relative to the input root, under
    // its dataset's configured snapshot prefix, and carries that snapshot.
    assertEquals(
      rejects.map(r => (r.source.wire, r.snapshot, r.inputFile)).groupBy(identity).map {
        case (k, v) => k -> v.size
      },
      Map(
        ("dblp", "2026-10-03", "dblp/snapshot_date=2026-10-03/adv.xml") -> 10,
        ("openalex", "2026-10-14", "openalex/snapshot_date=2026-10-14/works.jsonl") -> 2,
        ("crossref", "2026-10-21", "crossref/snapshot_date=2026-10-21/works.jsonl") -> 1,
        ("orcid", "2025-10-20", "orcid/snapshot_date=2025-10-20/xxe.xml") -> 1,
        (
          "opencitations",
          "2026-09-08",
          "opencitations/snapshot_date=2026-09-08/citations.jsonl"
        ) -> 1
      )
    )
    assert(rejects.forall(r => Files.isRegularFile(mixedRoot.resolve(r.inputFile))), rejects)
  }

  test("mixed: XXE canaries never reach any output file") {
    assert(mixed.runId.nonEmpty)
    assert(!allText(mixed).contains("CANARY"), "external entity content leaked into the run tree")
  }

  test("mixed: NFC, NFD, and entity spellings of one name normalize identically") {
    val ws = decode[WorkRecord](lines(mixed, "normalize/works"))
    val names = ws.flatMap(_.authors).filter(_.rawName.startsWith("Hans")).map(_.normalizedName)
    assertEquals(names.distinct, Vector("hans muller"))
    assertEquals(names.size, 2)
  }

  test("mixed: duplicate and conflicting source records are deduplicated or quarantined") {
    val n = counters(mixed, "normalize")
    assertEquals(n("work.DUPLICATE"), 1L) // journals/adv/SAME twice, byte-identical
    // One per source record with differing versions: dblp K1 (titles differ), dblp KD (one
    // version has a DOI, so the work IDs differ too), and openalex W902 (titles differ).
    assertEquals(n("work.CONFLICT"), 3L)
    assertEquals(n("work.WORK_ID_SHARED_WITHIN_SOURCE"), 2L) // G1 and G2 share a DOI
    val conflicts = decode[ConflictRecord](lines(mixed, "normalize/conflicts"))
    assertEquals(
      conflicts.map(c => (c.reasonCode, c.disposition)).distinct,
      Vector(("SOURCE_RECORD_VERSIONS_DIFFER", "QUARANTINED"))
    )
    // Every version of each conflicting source record is quarantined: 2 + 2 + 2.
    assertEquals(
      conflicts.groupBy(_.groupKey).map { case (k, v) => k -> v.size },
      Map(
        "work\tdblp|journals/adv/K1" -> 2,
        "work\tdblp|journals/adv/KD" -> 2,
        "work\topenalex|W902" -> 2
      )
    )
    val ws = decode[WorkRecord](lines(mixed, "normalize/works"))
    assertEquals(ws.count(_.sourceRecordId == "journals/adv/SAME"), 1)
    assertEquals(ws.count(_.sourceRecordId == "journals/adv/K1"), 0)
    assertEquals(ws.count(_.sourceRecordId == "journals/adv/KD"), 0)
    assertEquals(ws.count(_.sourceRecordId == "W902"), 0)
    // 11 accepted dblp records minus K1 (2), KD (2), and the second SAME leave G1, G2, N1, SAME,
    // O1, O2; openalex W901 (W902 quarantined); crossref 10.9999/cr1.
    assertEquals(
      ws.map(w => (w.source.wire, w.sourceRecordId)).sorted,
      Vector(
        ("crossref", "10.9999/cr1"),
        ("dblp", "journals/adv/G1"),
        ("dblp", "journals/adv/G2"),
        ("dblp", "journals/adv/N1"),
        ("dblp", "journals/adv/O1"),
        ("dblp", "journals/adv/O2"),
        ("dblp", "journals/adv/SAME"),
        ("openalex", "W901")
      )
    )
    assertEquals(ws.size, 8)
  }

  test("mixed: one DOI on two dblp works keeps one team basis and records the conflict") {
    val t = counters(mixed, "teams")
    assertEquals(
      Vector(
        "INPUT_RECORDS",
        "SKIPPED_NON_TEAM_SOURCE",
        "TEAMS",
        "CONFLICT",
        "EMITTED_PAIR",
        "SINGLE_AUTHOR_TEAM"
      ).map(k => k -> t.getOrElse(k, 0L)),
      // INPUT: the 8 normalized works. SKIPPED: W901 and the crossref work (teams.sources is
      // dblp only). The 6 dblp works form 5 teams because G1 and G2 share doi:10.9999/shared
      // (1 CONFLICT; G1 kept, 1 pair). Single-author teams: N1, SAME, O1, O2.
      Vector(
        "INPUT_RECORDS" -> 8L,
        "SKIPPED_NON_TEAM_SOURCE" -> 2L,
        "TEAMS" -> 5L,
        "CONFLICT" -> 1L,
        "EMITTED_PAIR" -> 1L,
        "SINGLE_AUTHOR_TEAM" -> 4L
      )
    )
    val tc = decode[ConflictRecord](lines(mixed, "teams/conflicts"))
    assertEquals(
      tc.map(c => (c.groupKey, c.reasonCode, c.disposition)),
      Vector(("doi:10.9999/shared", "WORK_ID_SHARED_DIFFERENT_AUTHORS", "NOT_SELECTED"))
    )
    assert(tc.head.recordJson.contains("journals/adv/G2"))
    val pairs = decode[CoauthorPairCandidate](lines(mixed, "teams/pairs"))
    assertEquals(
      pairs.map(p => (p.workId, p.mentionIdA, p.mentionIdB)),
      Vector((
        "doi:10.9999/shared",
        "mention:dblp:journals/adv/G1#1",
        "mention:dblp:journals/adv/G1#2"
      ))
    )
    val i = counters(mixed, "identifiers")
    assertEquals((i("DUPLICATE"), i("CONFLICT")), (1L, 1L))
    val g = decode[ExactIdGroup](lines(mixed, "identifiers/groups"))
      .find(_.idKey == "doi:10.9999/shared").get
    assertEquals(
      g.members.map(_.ref),
      Vector(
        "citation-endpoint:doi:10.9999/shared,omid:br/0601",
        "work:dblp:journals/adv/G1",
        "work:dblp:journals/adv/G2",
        "work:openalex:W901"
      )
    )
    assertEquals((g.duplicateWithinSource, g.conflictTypes), (true, Vector("dblp")))
  }

  test("mixed: one ORCID on different names forms one exact-ID group without conflict") {
    val g = decode[ExactIdGroup](lines(mixed, "identifiers/groups"))
      .find(_.idKey == "orcid:0000-0002-1825-0097").get
    assertEquals(
      g.members.map(_.ref),
      Vector(
        "mention:dblp:journals/adv/O1#1",
        "mention:dblp:journals/adv/O2#1",
        "profile:orcid:0000-0002-1825-0097"
      )
    )
    assertEquals((g.memberCount, g.conflictTypes), (3L, Vector.empty[String]))
  }

  test("mixed: two versions of one dblp key that differ in DOI are not both emitted") {
    // Version A of journals/adv/KD has a DOI (work ID doi:10.9999/kd), version B has none (work
    // ID dblp:journals/adv/KD). Both versions mint mention:dblp:journals/adv/KD#1.
    val ws = decode[WorkRecord](lines(mixed, "normalize/works"))
    val perSourceRecord = ws.groupBy(w => (w.source.wire, w.sourceRecordId)).collect {
      case (k, v) if v.size > 1 => k -> v.map(_.workId).sorted
    }
    val ms = decode[AuthorMention](lines(mixed, "normalize/mentions"))
    val dupMentions = ms.groupBy(_.mentionId).collect {
      case (id, v) if v.size > 1 => id -> v.map(_.workId).sorted
    }
    val as = decode[AuthorshipRecord](lines(mixed, "teams/authorships"))
    val dupAuthorships = as.groupBy(_.mentionId).collect {
      case (id, v) if v.size > 1 => id -> v.map(_.workId).sorted
    }
    assertEquals(
      (perSourceRecord, dupMentions, dupAuthorships),
      (
        Map.empty[(String, String), Vector[String]],
        Map.empty[String, Vector[String]],
        Map.empty[String, Vector[String]]
      )
    )
  }

  // ------------------------------------------------------------------------------------------
  // Fixture B: giant teams and common-name blocks (dblp only), forced small input splits
  // ------------------------------------------------------------------------------------------

  private lazy val scaleRoot: Path = {
    val root = newRoot("adv-scale-in")
    snapDir(root, "dblp")
    val sb = new StringBuilder
    sb.append("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n")
    sb.append(s"<!DOCTYPE dblp SYSTEM \"$DtdName\">\n<dblp>\n")
    for (size <- Vector(2, 100, 101, 1000))
      sb.append(art(
        s"journals/adv/T$size",
        (1 to size).map(i => s"Given${i}t$size Family${i}t$size"),
        s"Giant Team $size."
      ))
    def common(name: String, tag: String, n: Int): Unit = (1 to n).foreach(i =>
      sb.append(art(s"journals/adv/$tag$i", Seq(name), s"Topic $tag$i Study.", "2019"))
    )
    common("Wei Wang", "WW", 50) // exactly maxBlockSize: expanded
    common("Li Zhang", "LZ", 51) // one over: oversize
    common("Jun Chen", "JC", 1000) // far over: oversize, bounded reducer buffer
    sb.append("</dblp>\n")
    Files.write(
      root.resolve(snapRel("dblp")).resolve("scale.xml"),
      sb.toString.getBytes(StandardCharsets.ISO_8859_1)
    )
    root
  }

  private lazy val scaleOut: Path = Files.createTempDirectory("adv-scale-out").resolve("out")

  private lazy val scale: PipelineResult =
    run(scaleRoot, scaleOut, Map("dblp" -> Seq("*.xml")), splitMaxBytes = Some(4096L))

  test("scale: forced 4 KiB splits read every record once, including a 1000-author record") {
    val n = counters(scale, "normalize")
    assertEquals(
      (n("dblp.INPUT_RECORDS"), n("dblp.ACCEPTED"), n.getOrElse("dblp.REJECTED", 0L)),
      (1105L, 1105L, 0L)
    )
    assertEquals(n("written.works"), 1105L)
    val ws = decode[WorkRecord](lines(scale, "normalize/works"))
    assertEquals(ws.find(_.sourceRecordId == "journals/adv/T1000").map(_.authors.size), Some(1000))
  }

  test("scale: teams at, just over, and far above the pair-expansion limit") {
    val t = counters(scale, "teams")
    assertEquals(
      Vector(
        "TEAMS",
        "EMITTED_PAIR",
        "OVERSIZE_AUTHOR_TEAM",
        "PAIRS_NOT_EXPANDED",
        "LARGE_AUTHOR_TEAM",
        "SINGLE_AUTHOR_TEAM",
        "TEAM_SIZE_2",
        "TEAM_SIZE_51-100",
        "TEAM_SIZE_101-500",
        "TEAM_SIZE_501+"
      ).map(k => k -> t.getOrElse(k, 0L)),
      Vector(
        "TEAMS" -> 1105L,
        "EMITTED_PAIR" -> 4951L,
        "OVERSIZE_AUTHOR_TEAM" -> 2L,
        "PAIRS_NOT_EXPANDED" -> 504550L,
        "LARGE_AUTHOR_TEAM" -> 3L,
        "SINGLE_AUTHOR_TEAM" -> 1101L,
        "TEAM_SIZE_2" -> 1L,
        "TEAM_SIZE_51-100" -> 1L,
        "TEAM_SIZE_101-500" -> 1L,
        "TEAM_SIZE_501+" -> 1L
      )
    )
    val pairs = decode[CoauthorPairCandidate](lines(scale, "teams/pairs"))
    assertEquals(pairs.size, 4951)
    assertEquals(
      pairs.groupBy(_.workId).map { case (k, v) => k -> v.size },
      Map("dblp:journals/adv/T2" -> 1, "dblp:journals/adv/T100" -> 4950)
    )
    val over = decode[OversizeTeam](lines(scale, "teams/oversize-teams"))
    assertEquals(
      over.map(o => (o.workId, o.teamSize, o.limit, o.potentialPairs, o.disposition)).sorted,
      Vector(
        ("dblp:journals/adv/T1000", 1000, 100, 499500L, "PAIRS_NOT_EXPANDED"),
        ("dblp:journals/adv/T101", 101, 100, 5050L, "PAIRS_NOT_EXPANDED")
      )
    )
    val teams = decode[PublicationTeam](lines(scale, "teams/teams"))
    assertEquals(teams.find(_.workId == "dblp:journals/adv/T1000").map(_.teamSize), Some(1000))
    assertEquals(
      decode[AuthorshipRecord](lines(scale, "teams/authorships")).size,
      2 + 100 + 101 +
        1000 + 1101
    )
    val stats = scale.stats.map(s => s.name -> (s.value, s.witness)).toMap
    assertEquals(stats("maxTeamSize"), (1000L, "dblp:journals/adv/T1000"))
    assertEquals(stats("largestPairExpansion"), (4950L, "dblp:journals/adv/T100"))
    assertEquals(stats("largestPotentialPairExpansion"), (499500L, "dblp:journals/adv/T1000"))
  }

  test("scale: common-name blocks at, just over, and far above maxBlockSize") {
    val b = counters(scale, "blocking")
    assertEquals(
      (b("OVERSIZE_BLOCK"), b("OVERSIZE_BLOCK_MEMBERS"), b("COAUTHOR_CONTEXT_CAPPED")),
      (4L, 2102L, 3L)
    )
    val blocks = decode[OversizeBlock](lines(scale, "blocking/oversize-blocks"))
    assertEquals(
      blocks.map(x => (x.blockKey, x.memberCount, x.limit, x.sampleMemberIds.size)).sortBy(_._1),
      Vector(
        ("R|chen|j", 1000L, 50, 20),
        ("R|jun|c", 1000L, 50, 20),
        ("R|li|z", 51L, 50, 20),
        ("R|zhang|l", 51L, 50, 20)
      )
    )
    val c = counters(scale, "candidates")
    // Wei Wang: two blocks of 50 (R|wang|w and R|wei|w), 1225 pairs each, merged into 1225.
    assertEquals(
      (c("INPUT_RECORDS"), c("DUPLICATE"), c("RESEARCHER.MATCH_CANDIDATES")),
      (2450L, 1225L, 1225L)
    )
    val cands = decode[MatchCandidate](lines(scale, "candidates/match-candidates"))
    assertEquals(cands.size, 1225)
    assert(cands.forall(x => x.blockKeys == Vector("R|wang|w", "R|wei|w")))
    assert(!cands.exists(x => x.a.id.contains("/LZ") || x.a.id.contains("/JC")))
    val stats = scale.stats.map(s => s.name -> (s.value, s.witness)).toMap
    assertEquals(stats("largestBlock"), (1000L, "R|chen|j"))
    assertEquals(stats("largestExpandedBlock"), (50L, "R|wang|w"))
  }

  test("scale: output is byte-identical with default splits (determinism across split sizes)") {
    val first = scale
    val moved = Files.createTempDirectory("adv-scale-moved").resolve("out")
    Files.move(scaleOut, moved)
    val second = run(scaleRoot, scaleOut, Map("dblp" -> Seq("*.xml")))
    assertEquals(second.runId, first.runId)
    def parts(root: Path): Map[String, String] =
      Files.walk(root).iterator().asScala.toVector
        .filter(p => p.getFileName.toString.startsWith("part-r-"))
        .map(p =>
          root.relativize(p).toString ->
            scholarchain.core.ids.Hashing.sha256Hex(Files.readAllBytes(p))
        )
        .toMap
    val a = parts(moved)
    val b = parts(scaleOut)
    assert(a.nonEmpty)
    assertEquals(b, a)
  }

  // ------------------------------------------------------------------------------------------
  // Fixture C: one citation endpoint repeated by several citations (identifier representative)
  // ------------------------------------------------------------------------------------------

  /**
   * Three citations cite the same work (doi:10.9999/rep, omid:br/1), listing its identifiers in
   * different orders, from two input files. The OCIs are chosen so that byte order ("10-1" < "11-1"
   * < "9-1") and numeric order (9 < 10 < 11) disagree. `swap` exchanges the file contents, which
   * changes which map task sees which citation.
   */
  private def repRun(swap: Boolean): PipelineResult = {
    val root = newRoot("adv-rep-in")
    snapDir(root, "crossref")
    snapDir(root, "opencitations")
    Files.write(
      root.resolve(snapRel("crossref")).resolve("works.jsonl"),
      """{"DOI":"10.9999/REP","title":["Represented"],"author":[{"given":"Ann","family":"Lee"}]}"""
        .getBytes(StandardCharsets.UTF_8)
    )
    val a = Vector(
      """{"oci":"9-1","citing":"omid:br/9","cited":"omid:br/1 doi:10.9999/rep"}""",
      """{"oci":"11-1","citing":"omid:br/11","cited":"doi:10.9999/rep omid:br/1"}"""
    ).mkString("\n")
    val b = """{"oci":"10-1","citing":"omid:br/10","cited":"doi:10.9999/REP omid:br/1"}"""
    val (fa, fb) = if (swap) (b, a) else (a, b)
    Files.write(
      root.resolve(snapRel("opencitations")).resolve("a.jsonl"),
      fa.getBytes(StandardCharsets.UTF_8)
    )
    Files.write(
      root.resolve(snapRel("opencitations")).resolve("b.jsonl"),
      fb.getBytes(StandardCharsets.UTF_8)
    )
    run(
      root,
      Files.createTempDirectory("adv-rep-out").resolve("out"),
      Map("crossrefWorks" -> Seq("*.jsonl"), "opencitations" -> Seq("*"))
    )
  }

  test("identifiers: a repeated citation endpoint is represented by its smallest OCI, always") {
    def group(r: PipelineResult) =
      decode[ExactIdGroup](lines(r, "identifiers/groups")).find(_.idKey == "doi:10.9999/rep")
    val first = repRun(swap = false)
    val second = repRun(swap = true)
    val i = counters(first, "identifiers")
    // Keys: doi:10.9999/rep (crossref work + the endpoint, cited 3 times: 2 members, 2 repeats),
    // omid:br/1 (the endpoint only: singleton, 2 repeats), omid:br/9, /10, /11 (singletons).
    assertEquals(
      (i("GROUPS"), i("SINGLETON_KEY"), i("REPEATED_MEMBER")),
      (1L, 4L, 4L)
    )
    val g = group(first).getOrElse(fail("no group for doi:10.9999/rep"))
    assertEquals(
      g.members.map(m => (m.ref, m.sourceRecordId)),
      Vector(
        ("citation-endpoint:doi:10.9999/rep,omid:br/1", "10-1"),
        ("work:crossref:10.9999/rep", "10.9999/rep")
      )
    )
    assertEquals(g.memberCount, 2L)
    assertEquals(g.provenance.sourceRecordIds.toSet, Set("10-1", "10.9999/rep"))
    // The choice depends on content only: swapping which file (map task) holds which citation
    // changes nothing but the run ID.
    val g2 = group(second).getOrElse(fail("no group for doi:10.9999/rep (swapped run)"))
    assertEquals(g2.members, g.members)
    assertEquals(g2.provenance.sourceRecordIds, g.provenance.sourceRecordIds)
  }

  // ------------------------------------------------------------------------------------------
  // Fixture D: repeated invalid values in one record (review finding 2) and one work ID from
  // three sources (review finding 1)
  // ------------------------------------------------------------------------------------------

  private val MultiDoi = "10.9999/multi"

  private lazy val repeated: PipelineResult = {
    val root = newRoot("adv-repeat-in")
    snapDir(root, "dblp")
    val sb = new StringBuilder
    sb.append("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n")
    sb.append(s"<!DOCTYPE dblp SYSTEM \"$DtdName\">\n<dblp>\n")
    sb.append(RepeatedRejectFixtures.dblpRecord).append("\n")
    sb.append(art(
      "journals/adv/M1",
      Seq("Ann Lee", "Bo Chen"),
      "Multi Source.",
      extra = s"<ee>https://doi.org/$MultiDoi</ee>"
    ))
    sb.append("</dblp>\n")
    Files.write(
      root.resolve(snapRel("dblp")).resolve("rep.xml"),
      sb.toString.getBytes(StandardCharsets.ISO_8859_1)
    )
    snapDir(root, "orcid")
    Files.write(
      root.resolve(snapRel("orcid")).resolve("rep.xml"),
      RepeatedRejectFixtures.orcidXml.getBytes(StandardCharsets.UTF_8)
    )
    snapDir(root, "crossref")
    Files.write(
      root.resolve(snapRel("crossref")).resolve("works.jsonl"),
      s"""{"DOI":"${MultiDoi.toUpperCase}","title":["Multi Source"],"author":[{"given":"Ann","family":"Lee"}]}"""
        .getBytes(StandardCharsets.UTF_8)
    )
    snapDir(root, "openalex")
    Files.write(
      root.resolve(snapRel("openalex")).resolve("works.jsonl"),
      s"""{"id":"https://openalex.org/W950","doi":"https://doi.org/$MultiDoi","title":"Multi Source","authorships":[{"author":{"id":"https://openalex.org/A1","display_name":"Ann Lee"},"raw_author_name":"Ann Lee"}]}"""
        .getBytes(StandardCharsets.UTF_8)
    )
    run(
      root,
      Files.createTempDirectory("adv-repeat-out").resolve("out"),
      Map(
        "dblp" -> Seq("*.xml"),
        "orcidSummaries" -> Seq("*.xml"),
        "crossrefWorks" -> Seq("*.jsonl"),
        "openalexWorks" -> Seq("*.jsonl")
      )
    )
  }

  test("repeated: each repeated invalid value is its own reject line; counters match lines") {
    val n = counters(repeated, "normalize")
    val rejects = decode[RejectRecord](lines(repeated, "normalize/rejects"))
    assert(rejects.forall(r => r.recordRetained && r.violations.size == 1), rejects)
    val paths = rejects.map(r => (r.source.wire, r.violations.head.path, r.violations.head.code))
    assertEquals(
      paths.sorted,
      (RepeatedRejectFixtures.dblpExpected.map { case (p, c) => ("dblp", p, c) } ++
        RepeatedRejectFixtures.orcidExpected.map { case (p, c) => ("orcid", p, c) }).sorted
    )
    // Every value reject points at the file it came from, under the snapshot prefix (raw-layout-v1).
    assertEquals(
      rejects.map(r => (r.source.wire, r.snapshot, r.inputFile)).distinct.sorted,
      Vector(
        ("dblp", "2026-10-03", "dblp/snapshot_date=2026-10-03/rep.xml"),
        ("orcid", "2025-10-20", "orcid/snapshot_date=2025-10-20/rep.xml")
      )
    )
    // Counters and reject outputs reconcile: one INVALID_IDENTIFIER per value reject, and the
    // written.rejects counter equals the reject lines on disk.
    assertEquals(
      (
        n.getOrElse("dblp.INVALID_IDENTIFIER", 0L),
        n.getOrElse("orcid.INVALID_IDENTIFIER", 0L),
        n.getOrElse("written.rejects", 0L),
        rejects.size.toLong
      ),
      (2L, 4L, 6L, 6L)
    )
    val valueRejectCounters = n.collect {
      case (k, v)
          if k.endsWith(".INVALID_IDENTIFIER") || k.endsWith(".INVALID_VALUE") ||
            k.endsWith(".REJECTED") => v
    }.sum
    assertEquals(valueRejectCounters, rejects.size.toLong)
    // Every record was accepted: dblp RP1 and M1, the ORCID profile, crossref and openalex works.
    assertEquals(
      Vector("dblp", "orcid", "crossref", "openalex").map(s =>
        s -> n.getOrElse(s"$s.ACCEPTED", 0L)
      ),
      Vector("dblp" -> 2L, "orcid" -> 1L, "crossref" -> 1L, "openalex" -> 1L)
    )
  }

  /**
   * Renders a manifest partitionKey under `partition-key-template-v1` (declared by the manifest's
   * `partitionKeySyntax`): literal text, with each `{a.b.c}` placeholder replaced by the string at
   * that dot-separated field path of the output record's JSON. An unknown or non-string field fails
   * the test: a consumer could not reproduce the key either.
   */
  private def resolveKey(template: String, json: ujson.Value): String =
    "\\{([A-Za-z0-9_.]+)\\}".r.replaceAllIn(
      template,
      m => {
        val path = m.group(1)
        val v = path.split('.').foldLeft(Option(json)) { (acc, f) =>
          acc.flatMap(x => x.objOpt.flatMap(_.get(f)))
        }
        scala.util.matching.Regex.quoteReplacement(v match {
          case Some(ujson.Str(str)) => str
          case other => fail(s"partitionKey '$template': field {$path} is $other")
        })
      }
    )

  test("repeated: works and mentions of a multi-source work ID sit where the manifest key says") {
    val manifest = ujson.read(
      Files.readString(Path.of(repeated.runDir.toUri.getPath, "graph-export-manifest.json"))
    )
    assertEquals(manifest("partitionKeySyntax").str, "partition-key-template-v1")
    val byName = manifest("datasets").arr.map(d => d("name").str -> d).toMap
    val workId = s"doi:$MultiDoi"
    // The fixture discriminates: under partition-sha256-v1 with 4 reducers, the work-ID key and
    // the source-record keys of the three works do not all fall in the same partition.
    val workIdPart = scholarchain.hadoop.mr.StablePartition.of(s"work\t$workId", 4)
    val srcParts = Vector("dblp|journals/adv/M1", s"crossref|$MultiDoi", "openalex|W950")
      .map(k => scholarchain.hadoop.mr.StablePartition.of(s"work\t$k", 4))
    assert(
      srcParts.exists(_ != workIdPart),
      s"fixture does not discriminate: $workIdPart $srcParts"
    )
    for (name <- Vector("works", "author-mentions")) {
      val d = byName.getOrElse(name, fail(s"manifest has no dataset '$name'"))
      val template = d("partitionKey").str
      val reducers = d("reducers").num.toInt
      val dir = Path.of(repeated.runDir.toUri.getPath, d("path").str)
      val placed = Files.list(dir).iterator().asScala.toVector
        .filter(_.getFileName.toString.startsWith("part-r-"))
        .flatMap { f =>
          val part = f.getFileName.toString.stripPrefix("part-r-").toInt
          Files.readAllLines(f, StandardCharsets.UTF_8).asScala.toVector
            .filter(_.nonEmpty)
            .map(l => (ujson.read(l), part))
        }
        .filter { case (j, _) => j("workId").str == workId }
      assertEquals(
        placed.map { case (j, _) => j("source").str }.distinct.sorted,
        Vector("crossref", "dblp", "openalex"),
        s"$name: the multi-source work ID is not present from all three sources"
      )
      val wrong = placed.collect {
        case (j, part)
            if scholarchain.hadoop.mr.StablePartition.of(resolveKey(template, j), reducers) !=
              part =>
          (j("source").str, part, resolveKey(template, j))
      }
      assertEquals(wrong, Vector.empty, s"$name: records not in the partition of '$template'")
    }
  }

  // ------------------------------------------------------------------------------------------
  // Fixture E: the raw layout itself (raw-layout-v1, decision D2)
  // ------------------------------------------------------------------------------------------

  private def oneArticle(key: String): Array[Byte] =
    (
      "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n" +
        s"<!DOCTYPE dblp SYSTEM \"$DtdName\">\n<dblp>\n" +
        art(key, Seq("Layout Author"), s"Layout $key.") + "</dblp>\n"
    ).getBytes(StandardCharsets.ISO_8859_1)

  test("layout: files outside the configured snapshot prefix are never read or written past") {
    val root = newRoot("adv-layout-in")
    // Decoys: the pre-D2 location (no snapshot_date= segment), for dblp and crossref, and another
    // snapshot of dblp that has its own DTD.
    Files.write(root.resolve("dblp/old.xml"), oneArticle("journals/adv/OLD"))
    val other = Files.createDirectories(root.resolve("dblp/snapshot_date=2026-09-01"))
    writeDtd(other)
    Files.write(other.resolve("other.xml"), oneArticle("journals/adv/OTHER"))
    Files.createDirectories(root.resolve("crossref"))
    Files.write(
      root.resolve("crossref/works.jsonl"),
      """{"DOI":"10.9999/OLD","title":["Old Layout"],"author":[{"given":"Ann","family":"Lee"}]}"""
        .getBytes(StandardCharsets.UTF_8)
    )
    val out = Files.createTempDirectory("adv-layout-out").resolve("out")
    def refused(what: String, r: Either[String, PipelineResult], expected: String*): Unit = {
      r match {
        case Right(res) => fail(s"$what: the run was not refused (runId ${res.runId})")
        case Left(e) =>
          expected.foreach(x => assert(e.contains(x), s"$what: '$x' not in refusal: $e"))
      }
      assert(!Files.exists(out), s"$what: the refused run wrote $out")
    }

    // 1. A snapshot-relative glob matches nothing at the old location or under another snapshot,
    // so the run is refused before the run manifest (or anything else) is written.
    refused(
      "dblp, old layout",
      attempt(root, out, Map("dblp" -> Seq("*.xml"))),
      "matched no file under",
      dtdDirOf(root).toString
    )
    refused(
      "crossref, old layout",
      attempt(root, out, Map("crossrefWorks" -> Seq("*.jsonl"))),
      "matched no file under",
      root.resolve(snapRel("crossref")).toString
    )

    // 2. Globs that try to reach the decoys are refused by core at load time and, injected past
    // core, by hadoop's own layout check. Nothing is written either way.
    val escapes = Vector(
      "dblp/*.xml", // the pre-D2 glob, relative to the input root
      "../old.xml",
      "../snapshot_date=2026-09-01/*.xml",
      "snapshot_date=2026-09-01/*.xml",
      "x/../../old.xml",
      "{.,..}/*.xml",
      root.resolve("dblp/old.xml").toString,
      root.resolve("dblp/old.xml").toUri.toString
    )
    escapes.foreach { g =>
      load(root, out, Map("dblp" -> Seq(g)), 1048576) match {
        case Right(_) => fail(s"core accepted the glob '$g'")
        case Left(e) => assert(e.contains("hadoop.inputs.dblp[0]"), s"'$g': $e")
      }
      refused(
        s"hadoop, injected glob '$g'",
        attempt(
          root,
          out,
          Map("dblp" -> Seq("*.xml")),
          inject = c => c.copy(inputs = c.inputs.copy(dblp = Vector(g)))
        ),
        "hadoop.inputs.dblp"
      )
    }

    // 3. Control: the same kind of file in the configured snapshot prefix is read, and only it.
    Files.write(dtdDirOf(root).resolve("right.xml"), oneArticle("journals/adv/RIGHT"))
    val ok = attempt(root, out, Map("dblp" -> Seq("*.xml"))).fold(e => fail(e), identity)
    assertEquals(counters(ok, "normalize")("dblp.INPUT_RECORDS"), 1L)
    val ws = decode[WorkRecord](lines(ok, "normalize/works"))
    assertEquals(
      ws.map(w => (w.sourceRecordId, w.provenance.sources.map(s => (s.source.wire, s.snapshot)))),
      Vector(("journals/adv/RIGHT", Vector(("dblp", "2026-10-03"))))
    )
    val runManifest = upickle.default.read[scholarchain.core.model.RunManifest](
      Files.readString(Path.of(ok.runDir.toUri.getPath, "run-manifest.json"))
    )
    assertEquals(runManifest.parameters.get("rawLayout"), Some("raw-layout-v1"))
    assertEquals(runManifest.runId, ok.runId)
  }
}

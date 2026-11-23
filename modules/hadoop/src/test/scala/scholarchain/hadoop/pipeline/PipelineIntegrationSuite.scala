package scholarchain.hadoop.pipeline

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  AuthorMention,
  AuthorshipRecord,
  CitationLink,
  CoauthorPairCandidate,
  ExactIdGroup,
  ExternalId,
  Institution,
  MatchCandidate,
  PublicationTeam,
  RejectRecord,
  ResearcherProfileEvidence,
  Topic,
  Venue,
  SourceSnapshot,
  SourceType,
  WorkAbstract,
  WorkRecord
}
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.contracts.{ConflictRecord, OversizeBlock, OversizeTeam}

/**
 * End-to-end LocalJobRunner runs of all five MapReduce jobs (real Job API, shuffle, partitioner,
 * grouping comparator, reducers) over the repository samples and over an edge-case fixture.
 */
class PipelineIntegrationSuite extends munit.FunSuite {
  override val munitTimeout = scala.concurrent.duration.Duration(600, "s")

  private def runPipeline(inputRoot: Path, outputRoot: Path, edit: String => String = identity) = {
    val (cfg, hash) = TestSupport.config(inputRoot, outputRoot, edit)
    PipelineDriver
      .run(
        TestSupport.hadoopConf(outputRoot),
        cfg,
        hash,
        TestSupport.CodeVersion,
        1,
        PipelineDriver.AllStages,
        _ => ()
      )
  }

  private def lines(runDir: org.apache.hadoop.fs.Path, rel: String): Vector[String] = {
    val dir = Path.of(runDir.toUri.getPath, rel)
    if (!Files.exists(dir)) Vector.empty
    else
      Files.list(dir).iterator().asScala.toVector
        .filter(_.getFileName.toString.startsWith("part-"))
        .sortBy(_.getFileName.toString)
        .flatMap(f => Files.readAllLines(f, StandardCharsets.UTF_8).asScala.toVector)
  }

  private def counters(r: PipelineResult, stage: String): Map[String, Long] =
    r.stages.find(_.stage == stage).get.counters.map { case (k, v) =>
      k.substring(k.indexOf('/') + 1) -> v
    }

  /** Every file under a run directory, relative path -> bytes (hex SHA-256). */
  private def tree(runDir: org.apache.hadoop.fs.Path): Map[String, String] = {
    val root = Path.of(runDir.toUri.getPath)
    Files.walk(root).iterator().asScala.toVector
      .filter(p => Files.isRegularFile(p) && !p.getFileName.toString.endsWith(".crc"))
      .map(p =>
        root.relativize(p).toString ->
          scholarchain.core.ids.Hashing.sha256Hex(Files.readAllBytes(p))
      )
      .toMap
  }

  private def decodeAll[A: upickle.default.Reader: scholarchain.core.validation.Validator](
      ls: Vector[String]
  ): Vector[A] =
    ls.map(l => CoreJson.decode[A](l).fold(e => fail(s"invalid record: $e\n$l"), identity))

  /**
   * Reads graph-export-manifest.json and decodes every listed dataset with the core (or hadoop
   * operational) codec and validator of the schema version the manifest declares, plus the reject
   * and conflict outputs. An unknown schema version fails the test, so a new export cannot skip
   * validation. Returns record counts by dataset name.
   */
  private def validateAllOutputs(runDir: org.apache.hadoop.fs.Path): Map[String, Int] = {
    val manifest = ujson.read(
      Files.readString(Path.of(runDir.toUri.getPath, "graph-export-manifest.json"))
    )
    val exported = manifest("datasets").arr.toVector.map { d =>
      val (name, path, schema) = (d("name").str, d("path").str, d("schemaVersion").str)
      val ls = lines(runDir, path)
      val n = schema match {
        case WorkRecord.SchemaVersion =>
          decodeAll[WorkRecord](ls).map(w => assertEquals(w.schemaVersion, schema)).size
        case AuthorMention.SchemaVersion => decodeAll[AuthorMention](ls).size
        case Venue.SchemaVersion => decodeAll[Venue](ls).size
        case Institution.SchemaVersion => decodeAll[Institution](ls).size
        case Topic.SchemaVersion => decodeAll[Topic](ls).size
        case ResearcherProfileEvidence.SchemaVersion =>
          decodeAll[ResearcherProfileEvidence](ls).size
        case CitationLink.SchemaVersion => decodeAll[CitationLink](ls).size
        case WorkAbstract.SchemaVersion => decodeAll[WorkAbstract](ls).size
        case PublicationTeam.SchemaVersion => decodeAll[PublicationTeam](ls).size
        case AuthorshipRecord.SchemaVersion => decodeAll[AuthorshipRecord](ls).size
        case CoauthorPairCandidate.SchemaVersion => decodeAll[CoauthorPairCandidate](ls).size
        case OversizeTeam.SchemaVersion => decodeAll[OversizeTeam](ls).size
        case ExactIdGroup.SchemaVersion => decodeAll[ExactIdGroup](ls).size
        case MatchCandidate.SchemaVersion => decodeAll[MatchCandidate](ls).size
        case OversizeBlock.SchemaVersion => decodeAll[OversizeBlock](ls).size
        case other => fail(s"export '$name' declares unknown schema version '$other'")
      }
      name -> n
    }
    val rejects = decodeAll[RejectRecord](lines(runDir, "normalize/rejects")).size
    val conflicts = decodeAll[ConflictRecord](
      lines(runDir, "normalize/conflicts") ++ lines(runDir, "teams/conflicts")
    ).size
    exported.toMap + ("rejects" -> rejects) + ("conflicts" -> conflicts)
  }

  /**
   * Renders a `partition-key-template-v1` key: literal text with `{a.b}` placeholders replaced by
   * the record's string field at that JSON path. Written from the manifest's syntax description,
   * not from the job code.
   */
  private def renderKey(template: String, record: ujson.Value): String = {
    val sb = new StringBuilder
    var i = 0
    while (i < template.length) {
      if (template.charAt(i) == '{') {
        val end = template.indexOf('}', i)
        val path = template.substring(i + 1, end)
        sb.append(path.split('.').foldLeft(record)((j, f) => j(f)).str)
        i = end + 1
      } else { sb.append(template.charAt(i)); i += 1 }
    }
    sb.toString
  }

  /** partition-sha256-v1, from its specification: first 4 bytes of SHA-256, unsigned, mod n. */
  private def partitionOf(key: String, n: Int): Int = {
    val d = java.security.MessageDigest.getInstance("SHA-256")
      .digest(key.getBytes(StandardCharsets.UTF_8))
    val u = ((d(0) & 0xffL) << 24) | ((d(1) & 0xffL) << 16) | ((d(2) & 0xffL) << 8) | (d(3) & 0xffL)
    (u % n).toInt
  }

  /**
   * Checks every record of every graph-export dataset: the manifest's `partitionKey`, rendered
   * against the record and hashed with the manifest's partition policy, names the part file the
   * record is in. Returns (dataset, part number, rendered key, record) for further checks.
   */
  private def assertPartitionKeys(
      runDir: org.apache.hadoop.fs.Path
  ): Vector[(String, Int, String, ujson.Value)] = {
    val manifest = ujson.read(
      Files.readString(Path.of(runDir.toUri.getPath, "graph-export-manifest.json"))
    )
    assertEquals(manifest("partitionPolicy").str, "partition-sha256-v1")
    assertEquals(manifest("partitionKeySyntax").str, "partition-key-template-v1")
    manifest("datasets").arr.toVector.flatMap { d =>
      val (name, template, reducers) =
        (d("name").str, d("partitionKey").str, d("reducers").num.toInt)
      d("files").arr.toVector.map(_.str).flatMap { f =>
        val part = f.stripPrefix("part-r-").toInt
        val file = Path.of(runDir.toUri.getPath, d("path").str, f)
        Files.readAllLines(file, StandardCharsets.UTF_8).asScala.toVector.map { l =>
          val rec = ujson.read(l)
          val key = renderKey(template, rec)
          assertEquals(partitionOf(key, reducers), part, s"$name: key '$key' in $f")
          (name, part, key, rec)
        }
      }
    }
  }

  test("graph-export manifest: every partitionKey reproduces the part-file assignment") {
    val out = TestSupport.tempDir("pipeline-keys")
    val r = runPipeline(TestSupport.localRawZone, out).fold(e => fail(e), identity)
    val checked = assertPartitionKeys(r.runDir)
    val perDataset = checked.groupBy(_._1).map { case (k, v) => k -> v.size }
    // Every non-empty export was checked record by record.
    Vector(
      "works",
      "author-mentions",
      "venues",
      "institutions",
      "topics",
      "researcher-profile-evidence",
      "citations",
      "publication-teams",
      "authorships",
      "coauthor-pair-candidates",
      "exact-id-groups",
      "match-candidates"
    ).foreach { n =>
      assert(perDataset.getOrElse(n, 0) > 0, s"$n has no records to check")
    }
    assertEquals(perDataset("works"), 42)
    // Works are keyed by source record: one work ID held by several sources is in several groups,
    // and the samples have such a work ID split across part files.
    val works = checked.filter(_._1 == "works")
    val multi =
      works.groupBy(_._4("workId").str).filter(_._2.map(_._4("source").str).distinct.size > 1)
    assert(multi.nonEmpty, "the samples must contain a work ID from two or more sources")
    assert(
      multi.values.exists(_.map(_._2).distinct.size > 1),
      "expected a multi-source work ID split across part files"
    )
    assert(works.forall(w =>
      w._3 == s"work\t${w._4("source").str}|${w._4("sourceRecordId").str}"
    ))
    // The key the manifest used to declare (work\t<workId>) would misplace some records.
    assert(works.exists(w => partitionOf(s"work\t${w._4("workId").str}", 4) != w._2))
    // The samples have no abstracts, so the abstract key is checked against the normalize shuffle
    // key directly: a Crossref record with an abstract, keyed as the mapper keys it.
    val (cfg, _) = TestSupport.config(TestSupport.localRawZone, out)
    val templates = PipelineDriver.graphExport(cfg).map(d => d.name -> d.partitionKey).toMap
    val crossref = scholarchain.hadoop.sources.CrossrefNormalizer.normalize(
      TestSupport.input(
        scholarchain.core.model.SourceType.Crossref,
        """{"DOI":"10.1234/c","title":["T"],"abstract":"<p>Hello world</p>"}""",
        "2026-10-21"
      ),
      "venue-name-v1"
    )
    val abs = crossref.emissions.collect {
      case e @ scholarchain.hadoop.sources.Emission.Abstract(a) => (e, upickle.default.write(a))
    }
    assertEquals(abs.size, 1)
    abs.foreach { case (e, js) =>
      val group = scholarchain.hadoop.mr.CompositeKey.group(
        scholarchain.hadoop.jobs.NormalizeJob.shuffleOf(e)._1
      )
      assertEquals(renderKey(templates("abstracts"), ujson.read(js)), group)
      assertEquals(group, "abstract\tcrossref|10.1234/c")
    }
    // Mentions sit with their work's group.
    val workPart = works.map(w => w._3 -> w._2).toMap
    checked.filter(_._1 == "author-mentions").foreach(m =>
      assertEquals(workPart.get(m._3), Some(m._2))
    )
  }

  test(
    "samples: five MapReduce jobs run; counters, rejects, provenance, determinism, idempotency"
  ) {
    val out1 = TestSupport.tempDir("pipeline-a")
    val r = runPipeline(TestSupport.localRawZone, out1).fold(e => fail(e), identity)
    assertEquals(r.stages.map(s => (s.stage, s.status)), PipelineDriver.AllStages.map(_ -> "RAN"))
    assert(
      r.runDir.toString.contains(s"run=${r.runId}/snapshot=crossref-2026-10-21_dblp-2026-10-03_")
    )

    val n = counters(r, "normalize")
    assertEquals(n("dblp.INPUT_RECORDS"), 30L)
    assertEquals(n("dblp.ACCEPTED"), 21L)
    assertEquals(n("dblp.REJECTED"), 9L)
    assertEquals(n("dblp.UNSUPPORTED_RECORD"), 6L)
    assertEquals(n("dblp.MISSING_REQUIRED_FIELD"), 3L)
    assertEquals(n("dblp.INVALID_IDENTIFIER"), 1L)
    assertEquals(n("orcid.INPUT_RECORDS"), 7L)
    // Both ORCID globs are combined into one map task (CombineWholeFileInputFormat), not seven.
    assertEquals(n("orcid.INPUT_SPLITS"), 1L)
    assertEquals(n("orcid.REJECTED"), 2L)
    assertEquals(n("openalex.ACCEPTED"), 19L)
    assertEquals(n("crossref.ACCEPTED"), 11L)
    assertEquals(n("opencitations.ACCEPTED"), 134L)
    assertEquals(n("written.works"), 42L)
    assertEquals(n("written.rejects"), 14L)

    val t = counters(r, "teams")
    assertEquals(t("TEAMS"), 21L)
    assertEquals(t("EMITTED_PAIR"), 92L)
    assertEquals(t("LARGE_AUTHOR_TEAM"), 1L)
    assertEquals(t.get("OVERSIZE_AUTHOR_TEAM"), None)
    assertEquals(t("SKIPPED_NON_TEAM_SOURCE"), 21L)
    val stats = r.stats.map(s => s.name -> (s.value, s.witness)).toMap
    assertEquals(stats("maxTeamSize"), (12L, "doi:10.5555/scholarchain-synthetic.0004"))
    assertEquals(stats("largestPairExpansion"), (66L, "doi:10.5555/scholarchain-synthetic.0004"))
    assert(stats("largestBlock")._1 >= 2L)

    // Every output record satisfies its contract and names this run in its provenance.
    val counts = validateAllOutputs(r.runDir)
    assertEquals(counts("works"), 42)
    assertEquals(counts("rejects"), 14)
    assertEquals(counts("coauthor-pair-candidates"), 92)
    val works = decodeAll[WorkRecord](lines(r.runDir, "normalize/works"))
    assertEquals(works.size, 42)
    assert(works.forall(_.schemaVersion == WorkRecord.SchemaVersion))
    // OpenAlex source-specific IDs survive normalization on work-v2 externalIds.
    assertEquals(
      works.filter(_.externalIds.nonEmpty).map(w => (w.sourceRecordId, w.externalIds)).sortBy(_._1),
      Vector(
        "W2635008134" -> Vector(ExternalId("mag", "2635008134")),
        "W973186634" -> Vector(ExternalId("mag", "973186634"))
      )
    )
    // Every abstract reference resolves to a written WorkAbstract with that content hash.
    val abstractHashes =
      decodeAll[WorkAbstract](lines(r.runDir, "normalize/abstracts")).map(_.contentHash).toSet
    assert(works.flatMap(_.abstractTextRef).forall(abstractHashes.contains))
    assert(works.forall(_.provenance.runId == r.runId))
    assertEquals(
      decodeAll[AuthorMention](lines(r.runDir, "normalize/mentions")).size,
      works.map(_.authors.size).sum
    )
    decodeAll[Venue](lines(r.runDir, "normalize/venues"))
    decodeAll[Institution](lines(r.runDir, "normalize/institutions"))
    decodeAll[Topic](lines(r.runDir, "normalize/topics"))
    decodeAll[ResearcherProfileEvidence](lines(r.runDir, "normalize/profiles"))
    decodeAll[CitationLink](lines(r.runDir, "normalize/citations"))
    val rejects = decodeAll[RejectRecord](lines(r.runDir, "normalize/rejects"))
    assertEquals(rejects.size, 14)
    assert(rejects.exists(x =>
      x.reasonCode == "MISSING_YEAR" &&
        x.sourceRecordId.contains("journals/scholarchain-synthetic/Aranwyn00")
    ))
    assert(rejects.forall(x => x.runId == r.runId && x.rawExcerpt.nonEmpty))
    // raw-layout-v1: the snapshot recorded on every record is the snapshot of the path it was read
    // from. Rejects carry that path relative to the input root.
    assert(rejects.map(_.source).distinct.size >= 2, rejects.map(_.source).distinct.toString)
    rejects.foreach { x =>
      assertEquals(x.snapshot, TestSupport.Snapshots(x.source))
      assert(
        x.inputFile.startsWith(s"${x.source.wire}/snapshot_date=${x.snapshot}/"),
        s"${x.source.wire} reject of snapshot ${x.snapshot} read from ${x.inputFile}"
      )
      assert(Files.isRegularFile(TestSupport.localRawZone.resolve(x.inputFile)), x.inputFile)
    }
    assertEquals(
      works.map(_.source).distinct.sortBy(_.wire),
      Vector(SourceType.Crossref, SourceType.Dblp, SourceType.OpenAlex)
    )
    works.foreach(w =>
      assertEquals(
        w.provenance.sources,
        Vector(SourceSnapshot(w.source, TestSupport.Snapshots(w.source)))
      )
    )
    val runManifest = ujson.read(
      Files.readString(Path.of(r.runDir.toUri.getPath, "run-manifest.json"))
    )
    assertEquals(runManifest("parameters")("rawLayout").str, "raw-layout-v1")
    val teams = decodeAll[PublicationTeam](lines(r.runDir, "teams/teams"))
    val pairs = decodeAll[CoauthorPairCandidate](lines(r.runDir, "teams/pairs"))
    val authorships = decodeAll[AuthorshipRecord](lines(r.runDir, "teams/authorships"))
    assertEquals(pairs.size.toLong, teams.map(x => x.teamSize.toLong * (x.teamSize - 1) / 2).sum)
    assertEquals(authorships.size, teams.map(_.teamSize).sum)
    assert(pairs.forall(p =>
      p.provenance.runId == r.runId && p.provenance.sourceRecordIds.nonEmpty
    ))
    decodeAll[ExactIdGroup](lines(r.runDir, "identifiers/groups")).foreach(g =>
      assert(g.memberCount >= 2)
    )
    val candidates = decodeAll[MatchCandidate](lines(r.runDir, "candidates/match-candidates"))
    assert(candidates.nonEmpty)
    assertEquals(candidates.map(c => (c.a, c.b)).distinct.size, candidates.size)

    // Partitioning: the configured reducer count is the number of partitions per dataset.
    assert(Files.list(Path.of(
      r.runDir.toUri.getPath,
      "normalize/works"
    )).iterator().asScala.count(_.getFileName.toString.startsWith("part-r-")) <= 4)

    // Idempotency: the same run ID and output root skips every completed stage.
    val again = runPipeline(TestSupport.localRawZone, out1).fold(e => fail(e), identity)
    assertEquals(again.runId, r.runId)
    assert(again.stages.forall(_.status == "SKIPPED_ALREADY_COMPLETE"))
    assertEquals(counters(again, "teams")("EMITTED_PAIR"), 92L)

    // Determinism: an independent run with the identical configuration (same output root string,
    // hence the same config hash and run ID) produces byte-identical files. The first run's tree is
    // moved aside first so the second run starts from nothing.
    val firstCopy = TestSupport.tempDir("pipeline-a-moved").resolve("out")
    Files.move(out1, firstCopy)
    val r2 = runPipeline(TestSupport.localRawZone, out1).fold(e => fail(e), identity)
    assertEquals(r2.runId, r.runId)
    assert(r2.stages.forall(_.status == "RAN"))
    val movedRunDir = new org.apache.hadoop.fs.Path(
      r.runDir.toUri.getPath.replace(out1.toString, firstCopy.toString)
    )
    // pipeline-report.json records the statuses of the latest invocation (the first tree's was
    // rewritten by the idempotent rerun: SKIPPED_ALREADY_COMPLETE), so it is excluded; every data
    // file, manifest, and counters report must be identical.
    val report = "reports/pipeline-report.json"
    val (t1, t2) = (tree(movedRunDir) - report, tree(r2.runDir) - report)
    assert(t1.keySet.exists(_.startsWith("teams/pairs/part-r-")))
    assertEquals(t2, t1)
  }

  test("an incomplete stage directory stops the run and is not overwritten") {
    val out = TestSupport.tempDir("pipeline-partial")
    val (cfg, hash) = TestSupport.config(TestSupport.localRawZone, out)
    val m = PipelineDriver.manifest(
      cfg,
      hash,
      TestSupport.CodeVersion,
      1,
      PipelineDriver.AllStages
    ).toOption.get
    val stageDir = Path.of(PipelineDriver.runDirOf(cfg, m.runId).toUri.getPath, "normalize")
    Files.createDirectories(stageDir)
    val r = runPipeline(TestSupport.localRawZone, out)
    assert(r.left.exists(_.contains("exists without _SUCCESS")), r.toString)
    assert(Files.exists(stageDir))
  }

  /**
   * dblp-only fixture with edge cases, written to a temporary input root in the raw-layout-v1
   * layout (`dblp/snapshot_date=2026-10-03/edge.xml`, DTD in the same prefix).
   */
  private def edgeFixture(): Path = {
    val root = TestSupport.rawZone("edge-in")
    val dblpDir = TestSupport.snapshotDir(root, SourceType.Dblp)
    val sb = new StringBuilder
    sb.append(
      "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<!DOCTYPE dblp SYSTEM \"dblp-2023-06-28.dtd\">\n<dblp>\n"
    )
    // A 120-author team: above maxPairExpansionTeamSize (100), so pairs are not expanded.
    sb.append(
      """<article key="journals/edge/Giant"><title>A Giant Team.</title><year>2020</year><journal>J</journal>"""
    )
    (1 to 120).foreach(i => sb.append(s"<author>Member Number$i</author>"))
    sb.append("</article>\n")
    // 60 papers by the same common name: one researcher block of 60 > maxBlockSize (50).
    (1 to 60).foreach { i =>
      sb.append(
        s"""<article key="journals/edge/Wang$i"><author>Wei Wang</author><title>Distinct Topic Number$i.</title><year>2021</year><journal>J</journal></article>\n"""
      )
    }
    // Two dblp records with one DOI and the same authors: one team basis, one DUPLICATE.
    sb.append("""<article key="journals/edge/DupA"><author>Ann Lee</author><author>Bo Kim</author><title>Twin.</title><year>2019</year><journal>J</journal><ee>https://doi.org/10.9999/twin</ee></article>""" +
      "\n")
    sb.append("""<article key="journals/edge/DupB"><author>Ann Lee</author><author>Bo Kim</author><title>Twin.</title><year>2019</year><journal>J</journal><ee>https://doi.org/10.9999/TWIN</ee></article>""" +
      "\n")
    // The same source record twice with different content: quarantined as a conflict.
    sb.append("""<article key="journals/edge/Twice"><author>C D</author><title>Version one.</title><year>2018</year><journal>J</journal></article>""" +
      "\n")
    sb.append("""<article key="journals/edge/Twice"><author>C D</author><title>Version two.</title><year>2018</year><journal>J</journal></article>""" +
      "\n")
    // The same source record twice, identical: one work, one DUPLICATE.
    val same =
      """<article key="journals/edge/Same"><author>E F</author><title>Same.</title><year>2018</year><journal>J</journal></article>"""
    sb.append(same + "\n" + same + "\n")
    // One source record in two versions that differ in DOI: different work IDs, same mention IDs.
    // Grouped by source record, both are quarantined (round 3; before, both were emitted).
    sb.append("""<article key="journals/edge/KD"><author>Kay Dee</author><title>With Doi.</title><year>2018</year><journal>J</journal><ee>https://doi.org/10.9999/kd</ee></article>""" +
      "\n")
    sb.append("""<article key="journals/edge/KD"><author>Kay Dee</author><title>Without Doi.</title><year>2018</year><journal>J</journal></article>""" +
      "\n")
    // A self-closing record with attributes: complete on its own, swallows nothing after it.
    sb.append("""<www key="homepages/edge/S" mdate="2020-01-01"/>""" + "\n")
    // The same invalid DOI link twice: two retained rejects with distinct paths ee[0], ee[1].
    sb.append("""<article key="journals/edge/EE"><author>Zed Quill</author><title>Bad Links.</title><year>2017</year><journal>J</journal><ee>https://doi.org/bad</ee><ee>https://doi.org/bad</ee></article>""" +
      "\n")
    // A record larger than maxRecordBytes (8192 in this test's config): OVERSIZE.
    sb.append(
      """<article key="journals/edge/Big"><author>I J</author><title>""" + ("Long " * 2000) +
        "</title><year>2016</year><journal>J</journal></article>\n"
    )
    // A record cut off at the end of the file.
    sb.append("""<article key="journals/edge/Cut"><author>G H</author><title>Cut""")
    Files.write(dblpDir.resolve("edge.xml"), sb.toString.getBytes(StandardCharsets.ISO_8859_1))
    root
  }

  private val dblpOnly: String => String = { text =>
    val start = text.indexOf("  inputs:\n")
    val end = text.indexOf("  dblp:\n", start)
    text.substring(0, start) +
      """  inputs:
        |    dblp: ["*.xml"]
        |    openalexWorks: []
        |    openalexAuthors: []
        |    openalexInstitutions: []
        |    openalexSources: []
        |    openalexTopics: []
        |    crossrefWorks: []
        |    orcidSummaries: []
        |    opencitations: []
        |""".stripMargin + text.substring(end)
  }

  test(
    "edge cases: giant team, common-name block, shared DOI, conflicting and duplicate records, truncation"
  ) {
    val out = TestSupport.tempDir("edge-out")
    val edgeConfig = dblpOnly.andThen(
      _.replace("maxRecordBytes: 1048576", "maxRecordBytes: 8192")
        .replace("maxSourceRecordIds: 100", "maxSourceRecordIds: 50")
        .replace("oversizeSampleMembers: 20", "oversizeSampleMembers: 7")
    )
    val r = runPipeline(edgeFixture(), out, edgeConfig).fold(e => fail(e), identity)
    val counts = validateAllOutputs(r.runDir)
    assertPartitionKeys(r.runDir)
    assertEquals(counts("oversize-teams"), 1)
    assertEquals(counts("oversize-blocks"), counters(r, "blocking")("OVERSIZE_BLOCK").toInt)
    val n = counters(r, "normalize")
    assertEquals(n("dblp.INPUT_RECORDS"), 73L)
    assertEquals(n("dblp.TRUNCATED_RECORD"), 2L)
    assertEquals(n("dblp.RECORD_TRUNCATED"), 1L)
    assertEquals(n("dblp.RECORD_OVERSIZE"), 1L)
    assertEquals(n("dblp.INVALID_IDENTIFIER"), 2L)
    assertEquals(n("dblp.UNSUPPORTED_RECORD"), 1L) // the self-closing www record
    assertEquals(n("work.DUPLICATE"), 1L)
    assertEquals(n("work.CONFLICT"), 2L) // Twice (same work ID) and KD (two work IDs)
    assertEquals(n("work.WORK_ID_SHARED_WITHIN_SOURCE"), 2L) // DupA and DupB share a DOI
    assertEquals(n("written.works"), 65L) // 1 giant + 60 + 2 twins + 1 same + EE; no KD version
    val conflicts = decodeAll[ConflictRecord](lines(r.runDir, "normalize/conflicts"))
    assertEquals(conflicts.size, 4)
    assertEquals(conflicts.map(_.recordJson).distinct.size, 4)
    assert(conflicts.forall(_.disposition == "QUARANTINED"))
    assertEquals(
      conflicts.map(_.groupKey).distinct.sorted,
      Vector("work\tdblp|journals/edge/KD", "work\tdblp|journals/edge/Twice")
    )
    // Conflict provenance: the version's own dataset, snapshot, source record, and content hash.
    conflicts.foreach { c =>
      val w = upickle.default.read[WorkRecord](c.recordJson)
      assertEquals(c.provenance.sources, Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")))
      assertEquals(c.provenance.sourceRecordIds, Vector(w.sourceRecordId))
      assertEquals(c.provenance.contentHash, w.provenance.contentHash)
      assert(c.provenance.contentHash.isDefined)
      assertEquals(c.provenance.runId, r.runId)
    }
    val teamConflicts = decodeAll[ConflictRecord](lines(r.runDir, "teams/conflicts"))
    assertEquals(
      teamConflicts.map(c => (c.groupKey, c.provenance.sourceRecordIds)),
      Vector(("doi:10.9999/twin", Vector("journals/edge/DupB")))
    )
    assertEquals(
      conflicts.filter(_.groupKey.endsWith("KD")).map(c =>
        upickle.default.read[WorkRecord](c.recordJson).workId
      ).sorted,
      Vector("dblp:journals/edge/KD", "doi:10.9999/kd")
    )
    // One source record yields at most one work, so mention IDs are unique.
    val mentionIds =
      decodeAll[AuthorMention](lines(r.runDir, "normalize/mentions")).map(_.mentionId)
    assertEquals(mentionIds.distinct.size, mentionIds.size)
    assert(!mentionIds.exists(_.contains("journals/edge/KD")))

    val t = counters(r, "teams")
    assertEquals(t("OVERSIZE_AUTHOR_TEAM"), 1L)
    assertEquals(t("PAIRS_NOT_EXPANDED"), 7140L)
    assertEquals(t("DUPLICATE"), 1L)
    assertEquals(
      t("EMITTED_PAIR"),
      1L
    ) // only the twin team (2 authors); single-author papers give none
    val oversize = decodeAll[OversizeTeam](lines(r.runDir, "teams/oversize-teams"))
    assertEquals(
      oversize.map(o => (o.workId, o.teamSize, o.potentialPairs)),
      Vector(("dblp:journals/edge/Giant", 120, 7140L))
    )
    assertEquals(
      decodeAll[PublicationTeam](lines(r.runDir, "teams/teams")).find(_.workId ==
        "dblp:journals/edge/Giant").map(_.teamSize),
      Some(120)
    )
    val stats = r.stats.map(s => s.name -> (s.value, s.witness)).toMap
    assertEquals(stats("maxTeamSize"), (120L, "dblp:journals/edge/Giant"))
    assertEquals(stats("largestPotentialPairExpansion"), (7140L, "dblp:journals/edge/Giant"))
    assertEquals(stats("largestPairExpansion"), (1L, "doi:10.9999/twin"))

    val b = counters(r, "blocking")
    assert(b(scholarchain.hadoop.mr.Counters.OversizeBlock) >= 1L)
    val blocks = decodeAll[OversizeBlock](lines(r.runDir, "blocking/oversize-blocks"))
    val wang = blocks.find(_.blockKey == "R|wang|w").get
    assertEquals(wang.memberCount, 60L)
    assertEquals(wang.limit, 50)
    // Oversize-block provenance: datasets and snapshots of the members and their source record
    // IDs, capped at maxSourceRecordIds (50 here) with the cap flagged; sample size from config.
    // hadoop.blocking.oversizeSampleMembers is 7 in this test's config (20 in the committed one).
    assertEquals(wang.sampleMemberIds.size, 7)
    assert(blocks.forall(_.sampleMemberIds.size <= 7))
    assertEquals(wang.provenance.sources, Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")))
    assert(wang.sourceRecordIdsCapped)
    assertEquals(
      wang.provenance.sourceRecordIds,
      scholarchain.core.ids.IdOrdering.canonicalSet(
        (1 to 60).toVector.map(i => s"journals/edge/Wang$i")
      ).take(50)
    )
    assertEquals(wang.provenance.runId, r.runId)
    assertEquals(wang.provenance.producer, "hadoop.blocking")
    assertEquals(
      b("OVERSIZE_BLOCK_PROVENANCE_CAPPED"),
      blocks.count(_.sourceRecordIdsCapped).toLong
    )
    val giant = blocks.find(_.blockKey == "R|member|n").get
    assertEquals(giant.provenance.sourceRecordIds, Vector("journals/edge/Giant"))
    assert(!giant.sourceRecordIdsCapped)
    assertEquals(stats("largestBlock"), (120L, "R|member|n"))
    val i = counters(r, "identifiers")
    assertEquals(i("DUPLICATE"), 1L) // doi:10.9999/twin carried by two dblp records
    val g = decodeAll[ExactIdGroup](lines(r.runDir, "identifiers/groups")).find(_.idKey ==
      "doi:10.9999/twin").get
    assert(g.duplicateWithinSource)
    assertEquals(g.conflictTypes, Vector("dblp"))
    val rejects = decodeAll[RejectRecord](lines(r.runDir, "normalize/rejects"))
    assertEquals(
      rejects.map(_.reasonCode).sorted,
      Vector("INVALID_DOI", "INVALID_DOI", "OVERSIZE", "TRUNCATED", "UNSUPPORTED_RECORD_TYPE")
    )
    assertEquals(
      rejects.filter(_.reasonCode == "INVALID_DOI").flatMap(_.violations.map(_.path)).sorted,
      Vector("ee[0]", "ee[1]")
    )
    // Counters and reject outputs reconcile; pipeline-report.json surfaces the dblp cut records.
    assertEquals(n("reject.EMITTED"), 5L)
    assertEquals(n("written.rejects"), 5L)
    assertEquals(n.get("reject.DUPLICATE"), None)
    val report = ujson.read(
      Files.readString(Path.of(r.runDir.toUri.getPath, "reports/pipeline-report.json"))
    )
    assertEquals(
      report.obj.keys.toVector.take(4),
      Vector("schemaVersion", "runId", "dblpRecordBoundary", "rejectReconciliation")
    )
    val boundary = report("dblpRecordBoundary")
    assertEquals(boundary("truncatedRecords").num, 1.0)
    assertEquals(boundary("oversizeRecords").num, 1.0)
    assertEquals(boundary("truncatedRecordRejects").num, 2.0)
    assertEquals(boundary("maxRecordBytes").num, 8192.0)
    assert(boundary("escalation").str.startsWith("REQUIRED"))
    val rec = report("rejectReconciliation")
    assertEquals(
      (
        rec("emitted").num,
        rec("written").num,
        rec("duplicatesCollapsed").num,
        rec("reconciled").bool
      ),
      (5.0, 5.0, 0.0, true)
    )
    assertEquals(
      rejects.find(_.reasonCode == "UNSUPPORTED_RECORD_TYPE").flatMap(_.sourceRecordId),
      Some("homepages/edge/S")
    )
  }
}

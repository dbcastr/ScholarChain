package scholarchain.core.config

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scholarchain.core.model.TimeWindow

class ConfigSuite extends munit.FunSuite {
  private val exampleText = ConfigFixtures.ExampleText

  /** Dummy values only. */
  private val env: Map[String, String] = ConfigFixtures.Env

  private def doc(text: String, e: Map[String, String] = env): ConfigDocument =
    ConfigLoader.fromText(text, "test.yaml", e).fold(es => fail(es.toString), identity)

  private def errors(text: String, e: Map[String, String] = env): Vector[ConfigError] =
    ConfigLoader.fromText(text, "test.yaml", e).fold(identity, _ => fail("expected errors"))

  private def tempFile(text: String): Path = {
    val p = Files.createTempFile("scholarchain-config", ".yaml")
    p.toFile.deleteOnExit()
    Files.write(p, text.getBytes(StandardCharsets.UTF_8))
  }

  private val minimal = "configVersion: \"scholarchain-config-v1\"\n"

  test("the example configuration loads into every typed section") {
    val c = ScholarChainConfig.from(doc(exampleText)).fold(es => fail(es.toString), identity)
    assertEquals(c.configVersion, "scholarchain-config-v1")
    assertEquals(c.application, ApplicationConfig("test", "test-region-1", "000000000000"))
    assertEquals(
      c.storage,
      StorageConfig(
        "dummy-raw",
        "dummy-curated",
        "dummy-graph",
        "dummy-rag",
        "dummy-reports",
        "dummy-logs"
      )
    )
    assertEquals(
      c.neptune,
      NeptuneConfig(
        "dummy-neptune.invalid",
        "dummy-neptune-ro.invalid",
        8182,
        5000,
        "arn:aws:iam::000000000000:role/dummy-neptune-load",
        NeptuneLoadParallelism.Medium
      )
    )
    assertEquals(c.s3Vectors.dimension, 1024)
    assertEquals(c.dynamodb.tables.querySession, "dummy-query-session")
    assertEquals(c.storageRuntime.retry.maxAttempts, 5)
    assertEquals(c.s3Vectors.indexes("researchers"), "researcher-profile-v1")
    assertEquals(c.s3Vectors.indexes.size, 5)
    assertEquals(
      c.entityResolution,
      EntityResolutionConfig("er-policy-v2", 0.93, 0.35, 0.65, 0.93)
    )
    assertEquals(c.graph.windows, Vector(TimeWindow(2015, 2026), TimeWindow(2020, 2026)))
    assertEquals(
      c.graph.bridge,
      AlgorithmConfig(
        "approxBetweenness",
        "approx-betweenness-v1",
        Map("sampledSources" -> "256", "maxDepth" -> "6", "seed" -> "17")
      )
    )
    assertEquals(
      c.graph.community,
      AlgorithmConfig(
        "labelPropagation",
        "label-propagation-v1",
        Map("maxIterations" -> "10", "weighted" -> "true", "tieBreak" -> "smallest-label")
      )
    )
    assertEquals(c.retrieval.bounds.maxPathDepth, 6)
    assertEquals(c.models.synthesisModel, "dummy-synthesis-model")
    assertEquals(c.operations, OperationsConfig(15000, 2, 8))
    assert(c.configHash.startsWith("sha256:"))
  }

  /*
   * Cross-module alignment of the contract example, pinned on the core side. core cannot depend on
   * its consumers, so the values are frozen here and the composition itself is checked from
   * tests/contracts (ExampleConfigContractSuite):
   *   - entityResolution.policyVersion = the only implemented ER policy (MatchPolicy.Known in
   *     modules/entity-resolution); rag refuses name-index candidates of any other policy;
   *   - graph.bridge / graph.community parameters carry every key the Spark job requires, because
   *     it has no default for any of them (BridgeSettings, CommunitySettings in modules/spark);
   *   - servicesRuntime.binding.metricVersion = the metric version the committed Spark
   *     configuration stamps on metric rows (sparkAnalytics.metricVersion), the label rag reads.
   */
  test("the example names the implemented ER policy, Spark's required parameters and metrics") {
    val d = doc(exampleText)
    val c = ScholarChainConfig.from(d).fold(es => fail(es.toString), identity)
    assertEquals(c.entityResolution.policyVersion, "er-policy-v2")
    assertEquals(c.graph.bridge.parameters.keySet, Set("sampledSources", "maxDepth", "seed"))
    assertEquals(
      c.graph.community.parameters.keySet,
      Set("maxIterations", "weighted", "tieBreak")
    )
    assert(
      Set("smallest-label", "current-then-smallest-label")
        .contains(c.graph.community.parameters("tieBreak"))
    )
    assertEquals(d.string("servicesRuntime.binding.metricVersion"), Right("graph-metrics-v1"))
    // The retired labels never come back silently.
    assert(!exampleText.contains("\"er-v1\""), "the unimplemented ER policy label er-v1")
    assert(!exampleText.contains("sampleSize:"), "the bridge parameter Spark does not read")
  }

  test("precedence: an explicit path wins over SCHOLARCHAIN_CONFIG_FILE") {
    val explicit = tempFile(exampleText)
    val other = tempFile(minimal.replace("v1", "v9"))
    val e = env + (ConfigLoader.ConfigFileEnvVar -> other.toString)
    assert(ConfigLoader.load(e, Some(explicit)).isRight)
    assert(ConfigLoader.load(e).isLeft, "the env-selected file has an unsupported version")
  }

  test("precedence: SCHOLARCHAIN_CONFIG_FILE selects the file when no path is given") {
    val p = tempFile(exampleText)
    val d = ConfigLoader.load(env + (ConfigLoader.ConfigFileEnvVar -> p.toString))
    assertEquals(d.flatMap(StorageConfig.from).map(_.rawBucket), Right("dummy-raw"))
  }

  test("there is no default configuration file") {
    val r = ConfigLoader.load(env)
    assert(r.isLeft)
    assert(r.swap.exists(_.head.message.contains("SCHOLARCHAIN_CONFIG_FILE")))
  }

  test("placeholders are replaced by environment values, also inside larger strings") {
    val d = doc(minimal + "a:\n  uri: \"s3://${SCHOLARCHAIN_RAW_BUCKET}/dblp/\"\n")
    assertEquals(d.string("a.uri"), Right("s3://dummy-raw/dblp/"))
  }

  test("a referenced but unset variable is an error naming the variable and never a value") {
    val es = errors(exampleText, env - "SCHOLARCHAIN_RAW_BUCKET")
    assertEquals(es.map(_.path), Vector("storage.rawBucket"))
    assert(es.head.message.contains("SCHOLARCHAIN_RAW_BUCKET"))
    val all = es.map(_.message).mkString
    env.values.foreach(v => assert(!all.contains(v), s"error leaks value $v"))
  }

  test("an empty environment value is treated as unset") {
    val es = errors(exampleText, env + ("SCHOLARCHAIN_RAW_BUCKET" -> ""))
    assertEquals(es.map(_.path), Vector("storage.rawBucket"))
  }

  test("placeholders must use the SCHOLARCHAIN_ prefix and have no defaults") {
    assert(errors(minimal + "x: \"${RAW_BUCKET}\"\n", env + ("RAW_BUCKET" -> "b")).nonEmpty)
    assert(errors(minimal + "x: \"${SCHOLARCHAIN_RAW_BUCKET:-b}\"\n").nonEmpty)
    assert(errors(minimal + "x: \"${SCHOLARCHAIN_RAW_BUCKET\"\n").nonEmpty)
  }

  test("environment-specific keys reject literal values") {
    val literal = exampleText.replace("\"${SCHOLARCHAIN_RAW_BUCKET}\"", "\"scholarchain-raw\"")
    val es = StorageConfig.from(doc(literal)).fold(identity, _ => fail("literal bucket accepted"))
    assertEquals(es.map(_.path), Vector("storage.rawBucket"))
    val model = exampleText.replace("\"${SCHOLARCHAIN_SYNTHESIS_MODEL_ID}\"", "some-model")
    assert(ModelsConfig.from(doc(model)).isLeft)
    val endpoint = exampleText.replace("\"${SCHOLARCHAIN_NEPTUNE_ENDPOINT}\"", "db.example")
    assert(NeptuneConfig.from(doc(endpoint)).isLeft)
  }

  test("environment-specific keys must be exactly one placeholder, never a templated literal") {
    val templated = exampleText.replace(
      "\"${SCHOLARCHAIN_RAW_BUCKET}\"",
      "\"scholarchain-raw-${SCHOLARCHAIN_ENVIRONMENT}\""
    )
    val d = doc(templated)
    // The value resolves (placeholders are legal inside ordinary strings) ...
    assertEquals(d.string("storage.rawBucket"), Right("scholarchain-raw-test"))
    // ... but an environment-specific key rejects it because part of the bucket is hardcoded.
    val es = StorageConfig.from(d).fold(identity, _ => fail("templated bucket accepted"))
    assertEquals(es.map(_.path), Vector("storage.rawBucket"))
    assert(es.head.message.contains("exactly one"), es.head.message)
    val suffix = exampleText.replace(
      "\"${SCHOLARCHAIN_NEPTUNE_ENDPOINT}\"",
      "\"${SCHOLARCHAIN_NEPTUNE_ENDPOINT}.example\""
    )
    assert(NeptuneConfig.from(doc(suffix)).isLeft)
    val twice = exampleText.replace(
      "\"${SCHOLARCHAIN_VECTOR_BUCKET}\"",
      "\"${SCHOLARCHAIN_VECTOR_BUCKET}${SCHOLARCHAIN_ENVIRONMENT}\""
    )
    assert(S3VectorsConfig.from(doc(twice)).isLeft)
    val padded = exampleText.replace(
      "\"${SCHOLARCHAIN_RAW_BUCKET}\"",
      "\" ${SCHOLARCHAIN_RAW_BUCKET}\""
    )
    assert(StorageConfig.from(doc(padded)).isLeft)
    assert(StorageConfig.from(doc(exampleText)).isRight)
  }

  test("an unsupported or missing configVersion is rejected") {
    assertEquals(
      errors("configVersion: \"scholarchain-config-v2\"\n").map(_.path),
      Vector("configVersion")
    )
    assertEquals(errors("a: 1\n").map(_.path), Vector("configVersion"))
  }

  test("missing keys are errors; there are no defaults") {
    val noPort = exampleText.replace("  port: 8182\n", "")
    val es = NeptuneConfig.from(doc(noPort)).fold(identity, _ => fail("missing port accepted"))
    assertEquals(es.map(_.path), Vector("neptune.port"))
  }

  test("operations.maxWorkflowRetries is within 0..3; anything else is an error at that path") {
    assertEquals((OperationsConfig.MinWorkflowRetries, OperationsConfig.MaxWorkflowRetries), (0, 3))
    val original = "  maxWorkflowRetries: 2\n"
    assertEquals(exampleText.split(original, -1).length, 2, "the example has exactly one such line")
    def withValue(v: String): ConfigDocument =
      doc(exampleText.replace(original, s"  maxWorkflowRetries: $v\n"))
    Seq(0, 3).foreach { v =>
      val o = OperationsConfig.from(withValue(v.toString)).fold(es => fail(es.toString), identity)
      assertEquals(o, OperationsConfig(15000, v, 8))
      val whole = ScholarChainConfig.from(withValue(v.toString))
      assertEquals(whole.map(_.operations.maxWorkflowRetries), Right(v))
    }
    Seq("4", "-1", "1000").foreach { v =>
      val es = OperationsConfig.from(withValue(v)).fold(identity, o => fail(s"$v accepted: $o"))
      assertEquals(es, Vector(ConfigError("operations.maxWorkflowRetries", "must be within 0..3")))
      val whole = ScholarChainConfig.from(withValue(v)).fold(identity, _ => fail(s"$v accepted"))
      assertEquals(whole.map(_.path), Vector("operations.maxWorkflowRetries"))
    }
  }

  test("entity-resolution thresholds must be ordered and within [0, 1]") {
    val inverted = exampleText.replace("rejectThreshold: 0.35", "rejectThreshold: 0.95")
    assert(EntityResolutionConfig.from(doc(inverted)).isLeft)
    val outOfRange = exampleText.replace("acceptThreshold: 0.93", "acceptThreshold: 1.2")
    assertEquals(
      EntityResolutionConfig.from(doc(outOfRange)).swap.map(_.map(_.path)),
      Right(Vector("entityResolution.acceptThreshold"))
    )
  }

  test("graph windows must satisfy start year <= end year") {
    val bad =
      exampleText.replace("[\"2015-2026\", \"2020-2026\"]", "[\"2015-2026\", \"2026-2020\"]")
    assertEquals(
      GraphConfig.from(doc(bad)).swap.map(_.map(_.path)),
      Right(Vector("graph.windows[1]"))
    )
    val empty = exampleText.replace("[\"2015-2026\", \"2020-2026\"]", "[]")
    assert(GraphConfig.from(doc(empty)).isLeft)
  }

  private def hadoop(text: String): HadoopConfig =
    HadoopConfig.from(doc(text)).fold(es => fail(es.toString), identity)

  private def hadoopErrors(text: String): Vector[String] =
    HadoopConfig.from(doc(text)).fold(_.map(_.path), _ => fail("expected hadoop errors"))

  test("the hadoop section loads every value from the file and the environment") {
    import scholarchain.core.model.SourceType
    val h = hadoop(exampleText)
    assertEquals(h.inputRoot, "file:///dummy/input")
    assertEquals(h.outputRoot, "file:///dummy/output")
    assertEquals(h.dblpDtdDirectory, "file:///dummy/dtd")
    assertEquals(h.snapshots(SourceType.Dblp), "2026-10-03")
    assertEquals(h.snapshots.size, 5)
    assertEquals(h.inputs.dblp, Vector("*.xml"))
    assertEquals(h.inputs.orcidSummaries, Vector("*/*.xml"))
    assertEquals(h.inputs.openalexTopics, Vector.empty)
    assertEquals(h.dblp.retainedRecordTypes, Vector("article", "inproceedings", "incollection"))
    assertEquals(h.dblp.recordElements.size, 10)
    assertEquals((h.dblp.yearStart, h.dblp.yearEnd, h.dblp.maxRecordBytes), (1936, 2026, 1048576))
    assertEquals(h.venuePolicyVersion, "venue-name-v1")
    assertEquals(h.teams, HadoopTeamConfig(Vector(SourceType.Dblp), 10, 100))
    assertEquals(
      h.blocking,
      HadoopBlockingConfig(50, 20, 3, 50, "blocking-v1", "match-features-v1")
    )
    assertEquals(
      (h.maxIdGroupMembers, h.maxProvenanceIds, h.maxRejectExcerptChars),
      (1000, 100, 2000)
    )
    assertEquals(h.partitions, HadoopPartitionConfig(4, 2, 4, 2, 4))
    assertEquals(h.intermediateCompressionCodec, "org.apache.hadoop.io.compress.DefaultCodec")
    assertEquals(h.outputCompressionCodec, None)
    val gz = exampleText.replace(
      "outputCompressionCodec: \"none\"",
      "outputCompressionCodec: \"org.apache.hadoop.io.compress.GzipCodec\""
    )
    assertEquals(hadoop(gz).outputCompressionCodec, Some("org.apache.hadoop.io.compress.GzipCodec"))
  }

  test("hadoop roots are environment-specific placeholders; literals are rejected") {
    val literal = exampleText.replace("\"${SCHOLARCHAIN_HADOOP_INPUT_ROOT}\"", "\"s3://raw/\"")
    assertEquals(hadoopErrors(literal), Vector("hadoop.inputRoot"))
    val templated = exampleText.replace(
      "\"${SCHOLARCHAIN_HADOOP_OUTPUT_ROOT}\"",
      "\"${SCHOLARCHAIN_HADOOP_OUTPUT_ROOT}/curated\""
    )
    assertEquals(hadoopErrors(templated), Vector("hadoop.outputRoot"))
  }

  test("hadoop: every value is required; there are no defaults") {
    val noMax = exampleText.replace("    maxBlockSize: 50\n", "")
    assertEquals(hadoopErrors(noMax), Vector("hadoop.blocking.maxBlockSize"))
    val noReducers = exampleText.replace("    teams: 4\n", "")
    assertEquals(hadoopErrors(noReducers), Vector("hadoop.partitions.teams"))
    val noCodec = exampleText.replace("\n    outputCompressionCodec: \"none\"", "")
    assertEquals(hadoopErrors(noCodec), Vector("hadoop.mapreduce.outputCompressionCodec"))
  }

  test("hadoop: thresholds, windows, and subsets are validated") {
    val window = exampleText.replace("yearStart: 1936", "yearStart: 2027")
    assertEquals(hadoopErrors(window), Vector("hadoop.dblp.yearStart"))
    val teams = exampleText.replace("largeTeamThreshold: 10", "largeTeamThreshold: 101")
    assertEquals(hadoopErrors(teams), Vector("hadoop.teams.largeTeamThreshold"))
    val block = exampleText.replace("maxBlockSize: 50", "maxBlockSize: 1")
    assertEquals(hadoopErrors(block), Vector("hadoop.blocking.maxBlockSize"))
    val reducers = exampleText.replace("    normalize: 4\n", "    normalize: 0\n")
    assertEquals(hadoopErrors(reducers), Vector("hadoop.partitions.normalize"))
    val subset = exampleText.replace(
      "retainedRecordTypes: [article, inproceedings, incollection]",
      "retainedRecordTypes: [article, preprint]"
    )
    assertEquals(hadoopErrors(subset), Vector("hadoop.dblp.retainedRecordTypes"))
    val policy = exampleText.replace("\"blocking-v1\"", "\"blocking\"")
    assertEquals(hadoopErrors(policy), Vector("hadoop.blocking.blockingPolicyVersion"))
    val codec = exampleText.replace(
      "\"org.apache.hadoop.io.compress.DefaultCodec\"",
      "\"deflate\""
    )
    assertEquals(hadoopErrors(codec), Vector("hadoop.mapreduce.intermediateCompressionCodec"))
    val source = exampleText.replace("sources: [dblp]", "sources: [arxiv]")
    assertEquals(hadoopErrors(source), Vector("hadoop.teams.sources"))
  }

  test("hadoop: oversizeSampleMembers is required and bounded by 1..maxBlockSize") {
    val path = "hadoop.blocking.oversizeSampleMembers"
    val sample = "    oversizeSampleMembers: 20\n"
    def withSample(v: String) = exampleText.replace(sample, s"    oversizeSampleMembers: $v\n")
    assertEquals(hadoop(exampleText).blocking.oversizeSampleMembers, 20)
    assertEquals(hadoop(withSample("1")).blocking.oversizeSampleMembers, 1)
    assertEquals(hadoop(withSample("50")).blocking.oversizeSampleMembers, 50)
    assertEquals(hadoopErrors(exampleText.replace(sample, "")), Vector(path))
    assertEquals(hadoopErrors(withSample("0")), Vector(path))
    assertEquals(hadoopErrors(withSample("-3")), Vector(path))
    assertEquals(hadoopErrors(withSample("51")), Vector(path))
    assertEquals(hadoopErrors(withSample("twenty")), Vector(path))
    val raisedMax = withSample("51").replace("maxBlockSize: 50", "maxBlockSize: 51")
    assertEquals(hadoop(raisedMax).blocking.oversizeSampleMembers, 51)
  }

  test("hadoop: inputs are relative globs, and every used dataset has a snapshot") {
    val absolute = exampleText.replace("[\"*.xml\"]", "[\"/data/dblp/*.xml\"]")
    assertEquals(hadoopErrors(absolute), Vector("hadoop.inputs.dblp[0]"))
    val uri = exampleText.replace("[\"*.xml\"]", "[\"s3://bucket/dblp/*.xml\"]")
    assertEquals(hadoopErrors(uri), Vector("hadoop.inputs.dblp[0]"))
    val escape = exampleText.replace("[\"*.xml\"]", "[\"../dblp/*.xml\"]")
    assertEquals(hadoopErrors(escape), Vector("hadoop.inputs.dblp[0]"))
    val noSnapshot = exampleText.replace("    crossref: \"2026-10-21\"\n", "")
    assertEquals(hadoopErrors(noSnapshot), Vector("hadoop.inputs.crossrefWorks"))
    val noTeamSnapshot = exampleText
      .replace("    dblp: \"2026-10-03\"\n", "")
      .replace("[\"*.xml\"]", "[]")
    assertEquals(hadoopErrors(noTeamSnapshot), Vector("hadoop.teams.sources"))
    val badDate = exampleText.replace("orcid: \"2025-10-20\"", "orcid: \"2025-02-30\"")
    assertEquals(hadoopErrors(badDate), Vector("hadoop.snapshots.orcid"))
  }

  test("hadoop: input globs are relative to the dataset snapshot prefix (raw-layout-v1)") {
    def withDblp(glob: String) = exampleText.replace("[\"*.xml\"]", s"[\"$glob\"]")
    def messages(text: String): Vector[String] =
      HadoopConfig.from(doc(text)).fold(_.map(e => s"${e.path}: ${e.message}"), _ => Vector.empty)
    // The example loads, with snapshot-relative globs.
    assertEquals(hadoop(exampleText).inputs.crossrefWorks, Vector("*.jsonl"))
    // Old-style globs, relative to the input root, start with a dataset ID: refused for every
    // SourceType wire value, in any input key, at load time.
    for (s <- scholarchain.core.model.SourceType.values) {
      val old = withDblp(s"${s.wire}/*.xml")
      assertEquals(hadoopErrors(old), Vector("hadoop.inputs.dblp[0]"), s.wire)
      assert(messages(old).exists(_.contains("may not start with a dataset ID")), messages(old))
    }
    val oldOrcid = exampleText.replace("[\"*/*.xml\"]", "[\"samples/*.xml\", \"orcid/*/*.xml\"]")
    assertEquals(hadoopErrors(oldOrcid), Vector("hadoop.inputs.orcidSummaries[1]"))
    // A snapshot_date= segment, anywhere in the glob, is refused: the snapshot comes from
    // hadoop.snapshots only.
    for (
      g <- Vector(
        "snapshot_date=2026-10-03/*.xml",
        "samples/snapshot_date=2026-09-01/*.xml",
        "dblp/snapshot_date=2026-10-03/*.xml",
        "samples/snapshot_date=*/x.xml"
      )
    ) {
      assertEquals(hadoopErrors(withDblp(g)), Vector("hadoop.inputs.dblp[0]"), g)
      assert(messages(withDblp(g)).exists(_.contains("hadoop.snapshots")), g)
    }
    // Traversal, alternation, and malformed segments stay refused.
    for (
      g <- Vector(
        "/abs/*.xml",
        "s3://bucket/*.xml",
        "file:x.xml",
        "../x.xml",
        "samples/../../orcid/*.xml",
        "x..xml",
        "./x.xml",
        "samples//x.xml",
        "samples/",
        "{..,samples}/*.xml",
        "samples/{a,b}.xml",
        "a\\\\..\\\\b",
        "samples\\\\x.xml",
        "samples/ x.xml",
        " *.xml",
        "\\t*.xml",
        ""
      )
    ) assertEquals(hadoopErrors(withDblp(g)), Vector("hadoop.inputs.dblp[0]"), g)
    // Snapshot-relative globs, including subdirectories and names that merely contain a dataset
    // ID or the word snapshot, are accepted.
    for (
      g <- Vector(
        "*.xml",
        "samples/*.xml",
        "er-gold-v1/*.xml",
        "dblp-2026-10-03.xml.gz",
        "samples/dblp/*.xml",
        "snapshot-*-works-sample.jsonl",
        "dblpx/*.xml"
      )
    ) assertEquals(hadoop(withDblp(g)).inputs.dblp, Vector(g), g)
  }

  test("typed accessors reject wrong types") {
    val d = doc(minimal + "n: abc\nb: yes\nf: 1.5.2\n")
    assert(d.int("n").isLeft)
    assert(d.boolean("b").isLeft)
    assert(d.double("f").isLeft)
    assert(d.stringList("n").isLeft)
  }

  test("the canonical hash ignores key order and comments but not values") {
    val a = doc(minimal + "x: 1\ny: 2\n").canonicalHash
    val b = doc("# comment\ny: 2\n" + minimal + "x: 1 # trailing\n").canonicalHash
    val c = doc(minimal + "x: 1\ny: 3\n").canonicalHash
    assertEquals(a, b)
    assertNotEquals(a, c)
  }

  test("YAML subset: comments, quoted '#', block and flow sequences, single quotes") {
    val d = doc(
      minimal +
        "a:\n  s: \"x # not a comment\"\n  q: 'it''s'\n  seq:\n    - one\n    - \"two\"\n  flow: [1, 'b, c', \"d\"]\n"
    )
    assertEquals(d.string("a.s"), Right("x # not a comment"))
    assertEquals(d.string("a.q"), Right("it's"))
    assertEquals(d.stringList("a.seq"), Right(Vector("one", "two")))
    assertEquals(d.stringList("a.flow"), Right(Vector("1", "b, c", "d")))
  }

  test("YAML subset: unsupported or ambiguous constructs are rejected") {
    val rejected = Vector(
      "a:\n\tb: 1\n",
      "a: &anchor 1\n",
      "a: *alias\n",
      "a: !tag 1\n",
      "a: |\n  text\n",
      "a: >\n  text\n",
      "a: {b: 1}\n",
      "---\na: 1\n",
      "a: 1\na: 2\n",
      "a:\n",
      "a: null\n",
      "a: ~\n",
      "a: b: c\n",
      "a: \"unterminated\n",
      "a: \"bad \\x escape\"\n",
      "a: [1, [2]]\n",
      "a:\n  - [1]\n",
      "a:\n  - b: 1\n",
      "  a: 1\n",
      "a: 1\n   b: 2\n",
      "1a: 2\n"
    )
    rejected.foreach { text =>
      assert(
        ConfigYaml.parse(minimal + text, "t").isLeft,
        s"accepted: ${text.replace("\n", "\\n")}"
      )
    }
  }

  test("parse errors carry the source name and line number") {
    val es = ConfigYaml.parse("a: 1\nb: &x 2\n", "file.yaml").fold(identity, _ => fail("accepted"))
    assert(es.head.message.startsWith("file.yaml:2:"), es.toString)
  }
}

package scholarchain.core.config

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scholarchain.core.TestResources
import scholarchain.core.model.TimeWindow

class ConfigSuite extends munit.FunSuite {
  private val exampleText =
    TestResources.text("/scholarchain/core/config/scholarchain-config-v1.example.yaml")

  /** Dummy values only. */
  private val env: Map[String, String] = Map(
    "SCHOLARCHAIN_ENVIRONMENT" -> "test",
    "SCHOLARCHAIN_AWS_REGION" -> "test-region-1",
    "SCHOLARCHAIN_AWS_ACCOUNT_ID" -> "000000000000",
    "SCHOLARCHAIN_RAW_BUCKET" -> "dummy-raw",
    "SCHOLARCHAIN_CURATED_BUCKET" -> "dummy-curated",
    "SCHOLARCHAIN_GRAPH_BUCKET" -> "dummy-graph",
    "SCHOLARCHAIN_RAG_BUCKET" -> "dummy-rag",
    "SCHOLARCHAIN_NEPTUNE_ENDPOINT" -> "dummy-neptune.invalid",
    "SCHOLARCHAIN_VECTOR_BUCKET" -> "dummy-vectors",
    "SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> "dummy-embedding-model",
    "SCHOLARCHAIN_SYNTHESIS_MODEL_ID" -> "dummy-synthesis-model",
    "SCHOLARCHAIN_VERIFICATION_MODEL_ID" -> "dummy-verification-model"
  )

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
    assertEquals(c.storage, StorageConfig("dummy-raw", "dummy-curated", "dummy-graph", "dummy-rag"))
    assertEquals(c.neptune, NeptuneConfig("dummy-neptune.invalid", 8182, 5000))
    assertEquals(c.s3Vectors.indexes("researchers"), "researcher-profile-v1")
    assertEquals(c.s3Vectors.indexes.size, 5)
    assertEquals(c.entityResolution, EntityResolutionConfig("er-v1", 0.93, 0.35, 0.65, 0.93))
    assertEquals(c.graph.windows, Vector(TimeWindow(2015, 2026), TimeWindow(2020, 2026)))
    assertEquals(
      c.graph.bridge,
      AlgorithmConfig(
        "approxBetweenness",
        "approx-betweenness-v1",
        Map("sampleSize" -> "256", "seed" -> "17")
      )
    )
    assertEquals(c.graph.community.parameters, Map("maxIterations" -> "10"))
    assertEquals(c.retrieval.bounds.maxPathDepth, 6)
    assertEquals(c.models.synthesisModel, "dummy-synthesis-model")
    assertEquals(c.operations, OperationsConfig(15000, 2, 8))
    assert(c.configHash.startsWith("sha256:"))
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

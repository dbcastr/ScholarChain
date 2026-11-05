package scholarchain.core.config

import ConfigFixtures.{Env, ExampleText}

/**
 * `ragRuntime` contract: every key required and range-checked at and just outside both bounds,
 * unknown keys rejected, literal values only (no environment placeholders, whole or partial), and
 * the cross-section rule `semanticTopKPerIndex <= retrieval.vectorLimit`.
 */
class RagRuntimeConfigSuite extends munit.FunSuite {

  private type Read[A] = ConfigDocument => Either[Vector[ConfigError], A]

  private val Expected = RagRuntimeConfig(
    defaultRankingSize = 10,
    maxResearcherNames = 4,
    maxNameLength = 120,
    maxFilterTermLength = 80,
    resolverCandidateLimit = 20,
    coauthorContextSize = 5,
    maxEdgeEvidenceFetches = 10,
    maxWorksPerEdge = 5,
    maxPaths = 3,
    maxGraphEvidenceItems = 200,
    maxGraphEvidenceTokens = 6000,
    semanticTopKPerIndex = 5,
    maxInputTokens = 24000,
    maxOutputTokens = 2048,
    maxClaims = 12,
    temperature = 0.0
  )

  /** Example value of each integer key (as written in the example file). */
  private val ExampleValues: Map[String, Int] = Map(
    "defaultRankingSize" -> 10,
    "maxResearcherNames" -> 4,
    "maxNameLength" -> 120,
    "maxFilterTermLength" -> 80,
    "resolverCandidateLimit" -> 20,
    "coauthorContextSize" -> 5,
    "maxEdgeEvidenceFetches" -> 10,
    "maxWorksPerEdge" -> 5,
    "maxPaths" -> 3,
    "maxGraphEvidenceItems" -> 200,
    "maxGraphEvidenceTokens" -> 6000,
    "semanticTopKPerIndex" -> 5,
    "maxInputTokens" -> 24000,
    "maxOutputTokens" -> 2048,
    "maxClaims" -> 12
  )

  private def doc(text: String, e: Map[String, String] = Env): ConfigDocument =
    ConfigLoader.fromText(text, "test.yaml", e).fold(es => fail(es.toString), identity)

  private def ok[A](read: Read[A], text: String, e: Map[String, String] = Env)(implicit
      loc: munit.Location
  ): A = read(doc(text, e)).fold(es => fail(es.toString), identity)

  private def errorPaths[A](read: Read[A], text: String, e: Map[String, String] = Env)(implicit
      loc: munit.Location
  ): Vector[String] = read(doc(text, e)).fold(_.map(_.path), a => fail(s"expected errors, got $a"))

  private def replaceOnce(text: String, from: String, to: String)(implicit
      loc: munit.Location
  ): String = {
    val i = text.indexOf(from)
    assert(i >= 0 && text.indexOf(from, i + 1) < 0, s"'$from' must occur exactly once")
    text.substring(0, i) + to + text.substring(i + from.length)
  }

  private def line(key: String, value: String): String = s"  $key: $value\n"

  private def set(key: String, original: String, value: String, base: String = ExampleText)(
      implicit loc: munit.Location
  ): String = replaceOnce(base, line(key, original), line(key, value))

  private val Whole: Read[ScholarChainConfig] = ScholarChainConfig.from
  private val Section: Read[RagRuntimeConfig] = RagRuntimeConfig.from

  test("the example loads the section with every value, also through ScholarChainConfig") {
    assertEquals(ok(Section, ExampleText), Expected)
    assertEquals(ok(Whole, ExampleText).ragRuntime, Expected)
  }

  test("the keys and their ranges are frozen") {
    assertEquals(
      RagRuntimeConfig.IntBounds.map(b => (b.key, b.min, b.max)),
      Vector(
        ("defaultRankingSize", 1, 100),
        ("maxResearcherNames", 1, 10),
        ("maxNameLength", 8, 200),
        ("maxFilterTermLength", 8, 200),
        ("resolverCandidateLimit", 1, 50),
        ("coauthorContextSize", 0, 25),
        ("maxEdgeEvidenceFetches", 0, 50),
        ("maxWorksPerEdge", 1, 20),
        ("maxPaths", 1, 10),
        ("maxGraphEvidenceItems", 1, 500),
        ("maxGraphEvidenceTokens", 64, 200000),
        ("semanticTopKPerIndex", 1, 100),
        ("maxInputTokens", 256, 1000000),
        ("maxOutputTokens", 64, 32768),
        ("maxClaims", 1, 50)
      )
    )
    assertEquals(RagRuntimeConfig.Keys.size, 16)
    assertEquals(RagRuntimeConfig.Keys.last, "temperature")
    assertEquals(ExampleValues.keySet, RagRuntimeConfig.IntBounds.map(_.key).toSet)
  }

  /** The value of `key` read back from a config. */
  private def field(c: RagRuntimeConfig, key: String): Int =
    RagRuntimeConfig.IntBounds.map(_.key).indexOf(key) match {
      case i if i >= 0 => c.productElement(i).asInstanceOf[Int]
      case _ => fail(s"unknown key $key")
    }

  test("every integer key: both bounds accepted, just outside rejected, missing rejected") {
    // A wide retrieval.vectorLimit so semanticTopKPerIndex is tested on its own range here.
    val base = replaceOnce(ExampleText, "  vectorLimit: 50\n", "  vectorLimit: 1000\n")
    RagRuntimeConfig.IntBounds.foreach { b =>
      val original = ExampleValues(b.key).toString
      val path = s"ragRuntime.${b.key}"
      Vector(b.min, b.max).foreach { v =>
        val text = set(b.key, original, v.toString, base)
        assertEquals(field(ok(Section, text), b.key), v, s"${b.key}=$v")
        assertEquals(field(ok(Whole, text).ragRuntime, b.key), v, s"whole ${b.key}=$v")
      }
      Vector((b.min - 1).toString, (b.max + 1).toString, "2.5", "ten", "\"\"").foreach { v =>
        val text = set(b.key, original, v, base)
        assertEquals(errorPaths(Section, text), Vector(path), s"${b.key}=$v")
        assertEquals(errorPaths(Whole, text), Vector(path), s"whole ${b.key}=$v")
      }
      val missing = replaceOnce(base, line(b.key, original), "")
      assertEquals(errorPaths(Section, missing), Vector(path), s"${b.key} missing")
      assertEquals(errorPaths(Whole, missing), Vector(path), s"whole ${b.key} missing")
    }
  }

  test("temperature is a decimal in [0, 1]") {
    Vector("0" -> 0.0, "0.0" -> 0.0, "0.35" -> 0.35, "1" -> 1.0, "1.0" -> 1.0).foreach {
      case (v, expected) =>
        assertEquals(ok(Section, set("temperature", "0.0", v)).temperature, expected, v)
    }
    Vector("-0.1", "1.01", "2", "NaN", "warm", "\"\"").foreach { v =>
      val text = set("temperature", "0.0", v)
      assertEquals(errorPaths(Section, text), Vector("ragRuntime.temperature"), v)
      assertEquals(errorPaths(Whole, text), Vector("ragRuntime.temperature"), s"whole $v")
    }
    val missing = replaceOnce(ExampleText, line("temperature", "0.0"), "")
    assertEquals(errorPaths(Whole, missing), Vector("ragRuntime.temperature"))
  }

  test("unknown keys are rejected, each at its own path, alongside other errors") {
    val extra = set("maxClaims", "12", "12\n  maxClaimz: 12\n  topK: 5")
    assertEquals(errorPaths(Section, extra), Vector("ragRuntime.maxClaimz", "ragRuntime.topK"))
    assertEquals(errorPaths(Whole, extra), Vector("ragRuntime.maxClaimz", "ragRuntime.topK"))
    val extraAndBad = set("maxPaths", "3", "0", extra)
    assertEquals(
      errorPaths(Section, extraAndBad),
      Vector("ragRuntime.maxClaimz", "ragRuntime.topK", "ragRuntime.maxPaths")
    )
    val nested = set("maxClaims", "12", "12\n  limits:\n    maxClaims: 3")
    assertEquals(errorPaths(Section, nested), Vector("ragRuntime.limits"))
  }

  test("a missing or non-mapping section is one error at ragRuntime") {
    val start = ExampleText.indexOf("ragRuntime:\n")
    val end = ExampleText.indexOf("\n\n", start)
    assert(start >= 0 && end > start)
    val without = ExampleText.substring(0, start) + ExampleText.substring(end + 2)
    assertEquals(errorPaths(Section, without), Vector("ragRuntime"))
    assertEquals(errorPaths(Whole, without), Vector("ragRuntime"))
    val scalar = without + "\nragRuntime: 5\n"
    assertEquals(errorPaths(Section, scalar), Vector("ragRuntime"))
    assertEquals(errorPaths(Whole, scalar), Vector("ragRuntime"))
  }

  test("environment placeholders are rejected, whole or partial, even when the value is in range") {
    val variable = "SCHOLARCHAIN_RAG_MAX_PATHS"
    val env = Env + (variable -> "3")
    val whole = set("maxPaths", "3", "\"${" + variable + "}\"")
    assertEquals(errorPaths(Section, whole, env), Vector("ragRuntime.maxPaths"))
    assertEquals(errorPaths(Whole, whole, env), Vector("ragRuntime.maxPaths"))
    val partial = set("maxClaims", "12", "\"1${" + variable + "}\"")
    assertEquals(errorPaths(Section, partial, env), Vector("ragRuntime.maxClaims"))
    val temperature = set("temperature", "0.0", "\"0.${" + variable + "}\"")
    assertEquals(errorPaths(Section, temperature, env), Vector("ragRuntime.temperature"))
    val message = ConfigLoader
      .fromText(whole, "test.yaml", env)
      .flatMap(RagRuntimeConfig.from)
      .fold(_.head.message, _ => "")
    assert(message.contains("literal"), message)
    assert(!message.contains("3"), "messages never quote values")
  }

  test("cross-section rule: semanticTopKPerIndex must not exceed retrieval.vectorLimit") {
    val atLimit = set("semanticTopKPerIndex", "5", "50")
    assertEquals(ok(Whole, atLimit).ragRuntime.semanticTopKPerIndex, 50)
    val over = set("semanticTopKPerIndex", "5", "51")
    assertEquals(ok(Section, over).semanticTopKPerIndex, 51, "the section alone has no retrieval")
    assertEquals(errorPaths(Whole, over), Vector("ragRuntime.semanticTopKPerIndex"))
    val lowered = replaceOnce(ExampleText, "  vectorLimit: 50\n", "  vectorLimit: 4\n")
    assertEquals(errorPaths(Whole, lowered), Vector("ragRuntime.semanticTopKPerIndex"))
    // When retrieval itself is broken, only its own error is reported.
    val brokenRetrieval = replaceOnce(over, "  vectorLimit: 50\n", "  vectorLimit: 0\n")
    assertEquals(errorPaths(Whole, brokenRetrieval), Vector("retrieval.vectorLimit"))
    val rag = ok(Section, over)
    val retrieval = ok(RetrievalConfig.from, ExampleText)
    assert(RagRuntimeConfig.checkRetrieval(rag, retrieval).isLeft)
    assert(RagRuntimeConfig.checkRetrieval(rag.copy(semanticTopKPerIndex = 50), retrieval).isRight)
  }

  test("ragRuntime values change the configuration hash") {
    val a = doc(ExampleText).canonicalHash
    val b = doc(set("maxClaims", "12", "13")).canonicalHash
    assertNotEquals(a, b)
  }
}

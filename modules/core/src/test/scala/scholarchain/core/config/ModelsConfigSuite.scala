package scholarchain.core.config

import ConfigFixtures.{Env, ExampleText}

/**
 * The `models` contract: a required embedding provider (`bedrock` or `voyage`, no default), the
 * provider-family rule on `models.embeddingModel`, the fail-closed `models.bedrock` and
 * `models.voyage` sections, and the cross-section rules against `s3Vectors` and `application`.
 * Every value here is a dummy; the "key-shaped" strings are synthetic and never a real credential.
 */
class ModelsConfigSuite extends munit.FunSuite {

  private val SecretArnVar = "SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN"
  private val SecretArn =
    "arn:aws:secretsmanager:test-region-1:000000000000:secret:dummy-voyage-api-key-AbCdEf"

  private val VoyageEnv: Map[String, String] =
    Env + ("SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> "voyage-4-lite") + (SecretArnVar -> SecretArn)

  /** A synthetic string with the shape of a generated API key (never a real one). */
  private val KeyShaped: String = "pa-" + "Xy7Qm2Rt9Lk4" * 4

  private val ProviderLine = "  embeddingProvider: \"bedrock\"\n"
  private val BedrockSection = "  bedrock:\n    embeddingRequestsPerMinute: 60\n"

  private val VoyageSection: String =
    """  voyage:
      |    apiBaseUrl: "https://api.voyageai.com/v1"
      |    apiKeySecretArn: "${SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN}"
      |    maxTextsPerRequest: 1000
      |    maxTokensPerRequest: 120000
      |    requestsPerMinute: 1000
      |    tokensPerMinute: 8000000
      |    requestTimeoutSeconds: 60
      |""".stripMargin

  private val VerificationLine = "  verificationModel: \"${SCHOLARCHAIN_VERIFICATION_MODEL_ID}\"\n"

  private def once(text: String, old: String): Unit =
    assertEquals(text.split(java.util.regex.Pattern.quote(old), -1).length, 2, old)

  /** The example with provider voyage and the voyage section in place of the bedrock section. */
  private val VoyageText: String = {
    Seq(ProviderLine, BedrockSection, VerificationLine).foreach(once(ExampleText, _))
    ExampleText
      .replace(ProviderLine, "  embeddingProvider: \"voyage\"\n")
      .replace(BedrockSection, VoyageSection)
  }

  private def doc(text: String, env: Map[String, String]): ConfigDocument =
    ConfigLoader.fromText(text, "test.yaml", env).fold(es => fail(es.toString), identity)

  private def models(text: String, env: Map[String, String] = Env): ModelsConfig =
    ModelsConfig.from(doc(text, env)).fold(es => fail(es.toString), identity)

  private def modelErrors(text: String, env: Map[String, String] = Env): Vector[ConfigError] =
    ModelsConfig.from(doc(text, env)).fold(identity, m => fail(s"accepted: $m"))

  private def whole(text: String, env: Map[String, String]): ScholarChainConfig =
    ScholarChainConfig.from(doc(text, env)).fold(es => fail(es.toString), identity)

  private def wholeErrors(text: String, env: Map[String, String]): Vector[ConfigError] =
    ScholarChainConfig.from(doc(text, env)).fold(identity, _ => fail("accepted"))

  private def voyageWith(key: String, value: String): String = {
    val line = VoyageSection.linesIterator.find(_.trim.startsWith(s"$key:")).get + "\n"
    once(VoyageText, line)
    VoyageText.replace(line, s"    $key: $value\n")
  }

  private def leaks(es: Vector[ConfigError], values: String*): Unit = {
    val all = es.map(e => e.path + " " + e.message).mkString("\n")
    values.foreach(v => assert(!all.contains(v), s"an error message leaks a value: $all"))
  }

  // ---- valid configurations ----

  test("a valid bedrock configuration loads, with its pacing rate") {
    val m = models(ExampleText)
    assertEquals(m.embeddingProvider, EmbeddingProvider.Bedrock)
    assertEquals(m.embedding, BedrockEmbeddingConfig(60))
    assertEquals(m.embeddingModel, "dummy-embedding-model")
    val c = whole(ExampleText, Env)
    assertEquals(c.models.embedding, BedrockEmbeddingConfig(60))
  }

  test("a valid voyage configuration loads with every voyage value") {
    val m = models(VoyageText, VoyageEnv)
    assertEquals(m.embeddingProvider, EmbeddingProvider.Voyage)
    assertEquals(m.embeddingModel, "voyage-4-lite")
    assertEquals(
      m.embedding,
      VoyageEmbeddingConfig(
        "https://api.voyageai.com/v1",
        SecretArn,
        1000,
        120000,
        1000,
        8000000,
        60
      )
    )
    val c = whole(VoyageText, VoyageEnv)
    assertEquals(c.models, m)
    assertEquals(c.s3Vectors.dimension, 1024)
  }

  test("both provider sections may be configured; only the selected one is active") {
    val both = ExampleText.replace(BedrockSection, BedrockSection + VoyageSection)
    // bedrock selected: the inactive voyage section's placeholder must still resolve.
    val asBedrock = models(both, Env + (SecretArnVar -> SecretArn))
    assertEquals(asBedrock.embedding, BedrockEmbeddingConfig(60))
    val asVoyage =
      models(both.replace(ProviderLine, "  embeddingProvider: \"voyage\"\n"), VoyageEnv)
    assertEquals(asVoyage.embeddingProvider, EmbeddingProvider.Voyage)
  }

  test("the provider may come from one environment placeholder") {
    val text = ExampleText.replace(
      ProviderLine,
      "  embeddingProvider: \"${SCHOLARCHAIN_EMBEDDING_PROVIDER}\"\n"
    )
    val m = models(text, Env + ("SCHOLARCHAIN_EMBEDDING_PROVIDER" -> "bedrock"))
    assertEquals(m.embeddingProvider, EmbeddingProvider.Bedrock)
    val es = modelErrors(text, Env + ("SCHOLARCHAIN_EMBEDDING_PROVIDER" -> "titan"))
    assertEquals(es.map(_.path), Vector("models.embeddingProvider"))
  }

  // ---- the provider ----

  test("a missing provider is refused with a clear message, by ModelsConfig and the whole config") {
    val text = ExampleText.replace(ProviderLine, "")
    val es = modelErrors(text)
    assertEquals(es.map(_.path), Vector("models.embeddingProvider"))
    assert(es.head.message.contains("required key is missing"), es.head.message)
    assert(es.head.message.contains("bedrock, voyage"), es.head.message)
    assert(es.head.message.contains("no default"), es.head.message)
    assertEquals(wholeErrors(text, Env).map(_.path), Vector("models.embeddingProvider"))
    // A whole models section missing reports every required key, the provider among them.
    val noModels = modelErrors(minimalWithout("models"))
    assert(noModels.map(_.path).contains("models.embeddingProvider"), noModels.toString)
  }

  private def minimalWithout(section: String): String =
    ExampleText.linesIterator
      .foldLeft((Vector.empty[String], false)) { case ((acc, skipping), l) =>
        if (l == s"$section:") (acc, true)
        else if (skipping && (l.startsWith(" ") || l.isEmpty)) (acc, true)
        else (acc :+ l, false)
      }
      ._1
      .mkString("", "\n", "\n")

  test("an unknown or differently spelled provider is refused") {
    Seq("\"titan\"", "\"Bedrock\"", "\"VOYAGE\"", "\"openai\"", "\" bedrock\"", "\"\"").foreach {
      v =>
        val es = modelErrors(ExampleText.replace(ProviderLine, s"  embeddingProvider: $v\n"))
        assertEquals(es.map(_.path), Vector("models.embeddingProvider"), v)
    }
    val es = modelErrors(ExampleText.replace(ProviderLine, "  embeddingProvider: \"titan\"\n"))
    assertEquals(es.head.message, "expected one of bedrock, voyage")
  }

  test("the embedding model belongs to the selected provider's family") {
    // voyage with a Bedrock model ID
    val bedrockId = VoyageEnv +
      ("SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> "amazon.titan-embed-text-v2:0")
    val es1 = modelErrors(VoyageText, bedrockId)
    assertEquals(es1.map(_.path), Vector("models.embeddingModel"))
    leaks(es1, "amazon.titan-embed-text-v2:0")
    // bedrock with a Voyage model ID
    val es2 = modelErrors(ExampleText, Env + ("SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> "voyage-4-lite"))
    assertEquals(es2.map(_.path), Vector("models.embeddingModel"))
    // Malformed Voyage IDs are refused under voyage.
    Seq("voyage", "voyage-", "Voyage-4-lite", "voyage-4 lite", "voyage-4-lite/x").foreach { id =>
      val es = modelErrors(VoyageText, VoyageEnv + ("SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> id))
      assertEquals(es.map(_.path), Vector("models.embeddingModel"), id)
    }
    Seq("voyage-4-lite", "voyage-3.5", "voyage-4").foreach { id =>
      assertEquals(
        models(VoyageText, VoyageEnv + ("SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> id)).embeddingModel,
        id
      )
    }
    // The model ID stays an environment placeholder for both providers.
    val literal = VoyageText.replace("\"${SCHOLARCHAIN_EMBEDDING_MODEL_ID}\"", "\"voyage-4-lite\"")
    assertEquals(modelErrors(literal, VoyageEnv).map(_.path), Vector("models.embeddingModel"))
  }

  test("unknown keys under models are refused, so a stray key field is never read") {
    val stray = ExampleText.replace(VerificationLine, VerificationLine + "  voyageApiKey: \"x\"\n")
    assertEquals(modelErrors(stray).map(_.path), Vector("models.voyageApiKey"))
  }

  // ---- the voyage section ----

  test("voyage without its section is refused") {
    val text = VoyageText.replace(VoyageSection, "")
    val es = modelErrors(text, VoyageEnv)
    assertEquals(es.map(_.path), Vector("models.voyage"))
    // The bedrock section does not stand in for it.
    val withBedrock = VoyageText.replace(VoyageSection, BedrockSection)
    assertEquals(modelErrors(withBedrock, VoyageEnv).map(_.path), Vector("models.voyage"))
  }

  test("bedrock without its section is refused") {
    val es = modelErrors(ExampleText.replace(BedrockSection, ""))
    assertEquals(es.map(_.path), Vector("models.bedrock"))
  }

  test("every voyage key is required") {
    VoyageEmbeddingConfig.Keys.foreach { k =>
      val line = VoyageSection.linesIterator.find(_.trim.startsWith(s"$k:")).get + "\n"
      val es = modelErrors(VoyageText.replace(line, ""), VoyageEnv)
      assertEquals(es.map(_.path), Vector(s"models.voyage.$k"), k)
    }
  }

  test("a key-looking value in apiKeySecretArn is refused, from the environment or the file") {
    // An API-key-shaped value in the referenced environment variable.
    val es1 = modelErrors(VoyageText, VoyageEnv + (SecretArnVar -> KeyShaped))
    assertEquals(es1.map(_.path), Vector("models.voyage.apiKeySecretArn"))
    assert(es1.head.message.contains("never the API key"), es1.head.message)
    leaks(es1, KeyShaped)
    // The key written literally in the file: refused (exactly one placeholder is required).
    val es2 = modelErrors(voyageWith("apiKeySecretArn", s"\"$KeyShaped\""), VoyageEnv)
    assertEquals(es2.map(_.path), Vector("models.voyage.apiKeySecretArn"))
    leaks(es2, KeyShaped)
    // A literal, well-formed ARN in the file is refused too: the ARN names an account.
    val es3 = modelErrors(voyageWith("apiKeySecretArn", s"\"$SecretArn\""), VoyageEnv)
    assertEquals(es3.map(_.path), Vector("models.voyage.apiKeySecretArn"))
    // The key smuggled into the ARN's secret name.
    val smuggled = s"arn:aws:secretsmanager:test-region-1:000000000000:secret:$KeyShaped"
    val es4 = modelErrors(VoyageText, VoyageEnv + (SecretArnVar -> smuggled))
    assertEquals(es4.map(_.path), Vector("models.voyage.apiKeySecretArn"))
    leaks(es4, KeyShaped)
    // A misplaced apiKey key is refused as an unknown key, never read.
    val apiKey = VoyageText.replace(VoyageSection, VoyageSection + s"    apiKey: \"$KeyShaped\"\n")
    val es5 = modelErrors(apiKey, VoyageEnv)
    assertEquals(es5.map(_.path), Vector("models.voyage.apiKey"))
    leaks(es5, KeyShaped)
  }

  test("apiKeySecretArn must be a Secrets Manager secret ARN") {
    val bad = Seq(
      "arn:aws:iam::000000000000:role/dummy",
      "arn:aws:secretsmanager:test-region-1:000000000000:parameter:dummy",
      "arn:aws:secretsmanager:test-region-1:00000000000:secret:dummy",
      "arn:aws:secretsmanager::000000000000:secret:dummy",
      "arn:aws:ssm:test-region-1:000000000000:parameter/dummy",
      "dummy-voyage-api-key",
      s"$SecretArn ",
      s"$SecretArn\nx"
    )
    bad.foreach { a =>
      val es = modelErrors(VoyageText, VoyageEnv + (SecretArnVar -> a))
      assertEquals(es.map(_.path), Vector("models.voyage.apiKeySecretArn"), a)
    }
    val good = Seq(
      SecretArn,
      "arn:aws:secretsmanager:test-region-1:000000000000:secret:scholarchain/course/voyage-x1Y2z3",
      "arn:aws-us-gov:secretsmanager:test-region-1:000000000000:secret:voyage"
    )
    good.foreach(a => assert(VoyageEmbeddingConfig.isSecretArn(a), a))
    assert(!VoyageEmbeddingConfig.isSecretArn(KeyShaped))
  }

  test("apiBaseUrl must be an https URL with no credentials, query, fragment or trailing slash") {
    val bad = Seq(
      "\"http://api.voyageai.com/v1\"",
      "\"https://api.voyageai.com/v1/\"",
      "\"https://user:pw@api.voyageai.com/v1\"",
      "\"https://api.voyageai.com/v1?key=x\"",
      "\"https://api.voyageai.com/v1#x\"",
      "\"https:///v1\"",
      "\"api.voyageai.com/v1\"",
      "\"https://api.voyageai.com/v 1\"",
      "\"ftp://api.voyageai.com\"",
      "\"HTTPS://api.voyageai.com/v1\""
    )
    bad.foreach { v =>
      val es = modelErrors(voyageWith("apiBaseUrl", v), VoyageEnv)
      assertEquals(es.map(_.path), Vector("models.voyage.apiBaseUrl"), v)
    }
    Seq("\"https://api.voyageai.com\"", "\"https://localhost:8443/v1\"").foreach { v =>
      val m = models(voyageWith("apiBaseUrl", v), VoyageEnv)
      assertEquals(m.embedding.provider, EmbeddingProvider.Voyage, v)
    }
  }

  test("out-of-range batch and rate values are refused, at and just outside each bound") {
    val ranges = Seq(
      ("maxTextsPerRequest", 1, VoyageEmbeddingConfig.MaxTextsPerRequest),
      ("maxTokensPerRequest", 1, VoyageEmbeddingConfig.MaxTokensPerRequest),
      ("requestsPerMinute", 1, VoyageEmbeddingConfig.MaxRequestsPerMinute),
      ("tokensPerMinute", 1, VoyageEmbeddingConfig.MaxTokensPerMinute),
      ("requestTimeoutSeconds", 1, VoyageEmbeddingConfig.MaxRequestTimeoutSeconds)
    )
    assertEquals(
      (
        VoyageEmbeddingConfig.MaxTextsPerRequest,
        VoyageEmbeddingConfig.MaxTokensPerRequest,
        VoyageEmbeddingConfig.MaxRequestsPerMinute,
        VoyageEmbeddingConfig.MaxTokensPerMinute,
        VoyageEmbeddingConfig.MaxRequestTimeoutSeconds
      ),
      (1000, 1000000, 6000, 48000000, 300)
    )
    ranges.foreach { case (k, lo, hi) =>
      // tokensPerMinute must also stay >= maxTokensPerRequest, so lower that for its bounds.
      def text(v: Int): String = {
        val base = voyageWith(k, v.toString)
        if (k == "tokensPerMinute")
          base.replace("maxTokensPerRequest: 120000", "maxTokensPerRequest: 1")
        else base
      }
      Seq(lo, hi).foreach(v => assert(ModelsConfig.from(doc(text(v), VoyageEnv)).isRight, s"$k=$v"))
      val outside = Seq(lo - 1, hi + 1, -1)
      outside.foreach { v =>
        val es = modelErrors(text(v), VoyageEnv)
        assertEquals(es.map(_.path), Vector(s"models.voyage.$k"), s"$k=$v")
      }
      val es = modelErrors(voyageWith(k, "\"many\""), VoyageEnv)
      assertEquals(es.map(_.path), Vector(s"models.voyage.$k"))
    }
  }

  test("maxTokensPerRequest may not exceed tokensPerMinute") {
    val text = voyageWith("tokensPerMinute", "100000")
    val es = modelErrors(text, VoyageEnv)
    assertEquals(
      es,
      Vector(ConfigError("models.voyage.maxTokensPerRequest", "must not exceed tokensPerMinute"))
    )
    assert(ModelsConfig.from(doc(voyageWith("tokensPerMinute", "120000"), VoyageEnv)).isRight)
  }

  test("an inactive provider section is still validated (fail closed)") {
    val brokenVoyage = VoyageSection.replace("requestsPerMinute: 1000", "requestsPerMinute: 0")
    val es = modelErrors(
      ExampleText.replace(BedrockSection, BedrockSection + brokenVoyage),
      Env + (SecretArnVar -> SecretArn)
    )
    assertEquals(es.map(_.path), Vector("models.voyage.requestsPerMinute"))
    val brokenBedrock = "  bedrock:\n    embeddingRequestsPerMinute: 0\n"
    val es2 =
      modelErrors(VoyageText.replace(VoyageSection, VoyageSection + brokenBedrock), VoyageEnv)
    assertEquals(es2.map(_.path), Vector("models.bedrock.embeddingRequestsPerMinute"))
  }

  test("bedrock embeddingRequestsPerMinute is required, within 1..6000, with no extra keys") {
    assertEquals(BedrockEmbeddingConfig.MaxEmbeddingRequestsPerMinute, 6000)
    def withRpm(v: String) =
      ExampleText.replace(BedrockSection, s"  bedrock:\n    embeddingRequestsPerMinute: $v\n")
    assertEquals(models(withRpm("1")).embedding, BedrockEmbeddingConfig(1))
    assertEquals(models(withRpm("6000")).embedding, BedrockEmbeddingConfig(6000))
    Seq("0", "6001", "-60", "sixty").foreach { v =>
      assertEquals(
        modelErrors(withRpm(v)).map(_.path),
        Vector("models.bedrock.embeddingRequestsPerMinute"),
        v
      )
    }
    val extra = ExampleText.replace(BedrockSection, BedrockSection + "    concurrency: 4\n")
    assertEquals(modelErrors(extra).map(_.path), Vector("models.bedrock.concurrency"))
  }

  // ---- cross-section rules ----

  test("voyage requires a Voyage output dimension in s3Vectors.dimension") {
    Seq(256, 512, 1024, 2048).foreach { d =>
      val c = whole(VoyageText.replace("dimension: 1024", s"dimension: $d"), VoyageEnv)
      assertEquals(c.s3Vectors.dimension, d)
    }
    Seq(1536, 768, 4096).foreach { d =>
      val es = wholeErrors(VoyageText.replace("dimension: 1024", s"dimension: $d"), VoyageEnv)
      assertEquals(es.map(_.path), Vector("s3Vectors.dimension"), d.toString)
    }
    // bedrock leaves the dimension to rag's model family check.
    assertEquals(
      whole(ExampleText.replace("dimension: 1024", "dimension: 1536"), Env).s3Vectors.dimension,
      1536
    )
  }

  test("the voyage secret lives in the configured account and Region") {
    val otherAccount =
      "arn:aws:secretsmanager:test-region-1:111111111111:secret:dummy-voyage-api-key-AbCdEf"
    val es1 = wholeErrors(VoyageText, VoyageEnv + (SecretArnVar -> otherAccount))
    assertEquals(
      es1,
      Vector(ConfigError(
        "models.voyage.apiKeySecretArn",
        "the secret must be in application.awsAccountId"
      ))
    )
    val otherRegion =
      "arn:aws:secretsmanager:test-region-2:000000000000:secret:dummy-voyage-api-key-AbCdEf"
    val es2 = wholeErrors(VoyageText, VoyageEnv + (SecretArnVar -> otherRegion))
    assertEquals(
      es2,
      Vector(ConfigError(
        "models.voyage.apiKeySecretArn",
        "the secret must be in application.region"
      ))
    )
  }

  test("provider wire values are frozen") {
    assertEquals(EmbeddingProvider.values.map(_.wire), Vector("bedrock", "voyage"))
    assertEquals(EmbeddingProvider.fromWire("voyage"), Some(EmbeddingProvider.Voyage))
    assertEquals(EmbeddingProvider.fromWire("titan"), None)
  }
}

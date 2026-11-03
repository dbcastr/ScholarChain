package scholarchain.rag.embedding

import java.nio.charset.StandardCharsets
import java.util.concurrent.{Callable, Executors, TimeUnit}

import scala.jdk.CollectionConverters.*

import scholarchain.rag.{HashedBagOfWords, RagFixtures}
import scholarchain.storage.embedding.{EmbedFailure, EmbeddingInput, ModelVersions, TextEmbedder}
import software.amazon.awssdk.core.exception.{ApiCallAttemptTimeoutException, SdkClientException}
import software.amazon.awssdk.services.bedrockruntime.model as br

class EmbeddingModelVersionSuite extends munit.FunSuite {

  test("the label binds model ID, codec, dimension, normalization and type, in storage's grammar") {
    val v = RagFixtures.modelVersion
    assertEquals(v.label, "amazon.titan-embed-text-v2:0/titan-text-v2-codec-v1/dim-256/norm/float")
    assert(ModelVersions.isValid(v.label))
    assertEquals(EmbeddingModelVersion.parse(v.label), Right(v))
  }

  test(
    "the model ID comes from models.embeddingModel; profiles and ARNs of the family are accepted"
  ) {
    val profile = RagFixtures.configWith(RagFixtures.env.updated(
      "SCHOLARCHAIN_EMBEDDING_MODEL_ID",
      "us.amazon.titan-embed-text-v2:0"
    ))
    val v = EmbeddingModelVersion.fromConfig(profile.models, profile.s3Vectors).toOption.get
    assert(v.label.startsWith("us.amazon.titan-embed-text-v2:0/"))
    val arn = "arn:aws:bedrock:us-east-1::foundation-model/amazon.titan-embed-text-v2:0"
    assert(EmbeddingModelVersion.of(arn, 1024).exists(x => ModelVersions.isValid(x.label)))
    assertEquals(
      EmbeddingModelVersion.parse(EmbeddingModelVersion.of(
        arn,
        512
      ).toOption.get.label).map(_.modelId),
      Right(arn)
    )
  }

  test("unsupported models and dimensions are refused at startup") {
    assert(EmbeddingModelVersion.of("cohere.embed-english-v3", 1024).isLeft)
    assert(EmbeddingModelVersion.of("amazon.titan-embed-text-v1", 1024).isLeft)
    val bad = RagFixtures.configWith(RagFixtures.env, _.replace("dimension: 256", "dimension: 300"))
    assert(EmbeddingModelVersion.fromConfig(
      bad.models,
      bad.s3Vectors
    ).left.exists(_.contains("300")))
    assert(EmbeddingModelVersion.parse(
      "amazon.titan-embed-text-v2:0/titan-text-v2-codec-v9/dim-256/norm/float"
    ).isLeft)
  }

  test("startup check: embedder version and dimension must equal the configuration and indexes") {
    val env = new RagFixtures.Env()
    val v = env.version
    val ok = HashedBagOfWords.embedder(v.label, 256)
    assertEquals(
      EmbeddingModelVersion.checkStartup(v, ok, env.config.s3Vectors, env.storage.vectorCatalog),
      Right(())
    )
    val wrongDim = HashedBagOfWords.embedder(v.label, 512)
    assert(EmbeddingModelVersion.checkStartup(
      v,
      wrongDim,
      env.config.s3Vectors,
      env.storage.vectorCatalog
    ).isLeft)
    val wrongLabel = HashedBagOfWords.embedder("other-model", 256)
    assert(EmbeddingModelVersion.checkStartup(
      v,
      wrongLabel,
      env.config.s3Vectors,
      env.storage.vectorCatalog
    ).isLeft)
  }
}

class TitanV2CodecSuite extends munit.FunSuite {
  private val v = RagFixtures.modelVersion

  private def response(vector: Seq[Any], tokens: Any = 7): Array[Byte] =
    s"""{"embedding":[${vector.mkString(
        ","
      )}],"inputTextTokenCount":$tokens}""".getBytes(StandardCharsets.UTF_8)

  test("request body: fixed fields and order, JSON-escaped text") {
    val body = new String(
      TitanV2Codec.request("Quantum \"codes\"\nnext", v).toOption.get,
      StandardCharsets.UTF_8
    )
    assertEquals(
      body,
      """{"inputText":"Quantum \"codes\"\nnext","dimensions":256,"normalize":true,"embeddingTypes":["float"]}"""
    )
  }

  test("inputs the model cannot take are permanent failures before any call") {
    assert(TitanV2Codec.request("", v).left.exists(_.isInstanceOf[EmbedFailure.Permanent]))
    assert(TitanV2Codec.request("x" * 50001, v).left.exists(_.isInstanceOf[EmbedFailure.Permanent]))
    assert(TitanV2Codec.request("ok\uD800", v).left.exists(_.isInstanceOf[EmbedFailure.Permanent]))
    assert(TitanV2Codec.request("x" * 50000, v).isRight)
  }

  test("response: vector and token count; dimension and finiteness are checked") {
    val good = TitanV2Codec.response(response(Seq.fill(256)(0.0625)), 256).toOption.get
    assertEquals(good.vector.size, 256)
    assertEquals(good.inputTokens, 7)
    assert(TitanV2Codec.response(
      response(Seq.fill(255)(0.1)),
      256
    ).left.exists(_.isInstanceOf[EmbedFailure.Permanent]))
    assert(TitanV2Codec.response(
      response(Seq.fill(255)(0.1) :+ "1e40"),
      256
    ).left.exists(_.isInstanceOf[EmbedFailure.Permanent]))
    assert(TitanV2Codec.response(
      response(Seq.fill(256)(0.1), "-1"),
      256
    ).left.exists(_.isInstanceOf[EmbedFailure.Transient]))
    assert(TitanV2Codec.response(
      "not json".getBytes,
      256
    ).left.exists(_.isInstanceOf[EmbedFailure.Transient]))
    assert(TitanV2Codec.response(
      """{"inputTextTokenCount":3}""".getBytes,
      256
    ).left.exists(_.isInstanceOf[EmbedFailure.Transient]))
  }

  test("response: embeddingsByType.float is used when embedding is absent and must agree with it") {
    val floats = Seq.fill(256)(0.5).mkString(",")
    val byType = s"""{"inputTextTokenCount":2,"embeddingsByType":{"float":[$floats]}}"""
    assertEquals(TitanV2Codec.response(byType.getBytes, 256).map(_.vector.size), Right(256))
    val other = Seq.fill(256)(0.25).mkString(",")
    val disagree =
      s"""{"embedding":[$floats],"inputTextTokenCount":2,"embeddingsByType":{"float":[$other]}}"""
    assert(TitanV2Codec.response(disagree.getBytes, 256).isLeft)
  }
}

/** A fake Bedrock that answers with the hashed bag-of-words vector of the request's inputText. */
final class FakeBedrock(dimension: Int) extends InvokeModelPort {
  val calls = new java.util.concurrent.atomic.AtomicInteger(0)
  @volatile var lastModelId: String = ""
  @volatile var lastBody: String = ""
  @volatile var failWith: Option[Throwable] = None

  def invoke(modelId: String, body: Array[Byte]): Array[Byte] = {
    calls.incrementAndGet()
    lastModelId = modelId
    val local = new String(body, StandardCharsets.UTF_8)
    lastBody = local
    failWith.foreach(e => throw e)
    val json = ujson.read(local)
    val text = json("inputText").str
    require(json("dimensions").num.toInt == dimension)
    val vec = HashedBagOfWords.vector(text, dimension)
    ujson.write(ujson.Obj(
      "embedding" -> ujson.Arr.from(vec.map(f => ujson.Num(f.toDouble))),
      "inputTextTokenCount" -> ujson.Num(HashedBagOfWords.tokens(text).size.toDouble),
      "embeddingsByType" ->
        ujson.Obj("float" -> ujson.Arr.from(vec.map(f => ujson.Num(f.toDouble))))
    )).getBytes(StandardCharsets.UTF_8)
  }
}

class BedrockEmbedderSuite extends munit.FunSuite {
  private val v = RagFixtures.modelVersion
  private def input(t: String) =
    EmbeddingInput("chunk-x", "researcher-profile-v1", "researcher-profile", t, "sha256:x")

  test("calls InvokeModel with the configured model ID and the Titan V2 body; returns the vector") {
    val fake = new FakeBedrock(256)
    val e = new BedrockEmbedder(fake, v)
    val out = e.embed(input("surface code decoding")).toOption.get
    assertEquals(out, HashedBagOfWords.vector("surface code decoding", 256))
    assertEquals(fake.lastModelId, RagFixtures.ModelId)
    assert(fake.lastBody.contains("\"dimensions\":256") &&
      fake.lastBody.contains("\"normalize\":true"))
    assertEquals(e.modelVersion, v.label)
    assertEquals(e.dimension, 256)
    assertEquals(e.stats.inputTokens.get(), 3L)
  }

  test(
    "throttling, 5xx, timeouts and network errors are transient; validation and access are permanent"
  ) {
    def b[T](f: => T): T = f
    val transient: Vector[Throwable] = Vector(
      b(br.ThrottlingException.builder().message("slow").statusCode(429).build()),
      b(br.ServiceUnavailableException.builder().message("down").statusCode(503).build()),
      b(br.InternalServerException.builder().message("boom").statusCode(500).build()),
      b(br.ModelTimeoutException.builder().message("t").statusCode(408).build()),
      b(br.ModelNotReadyException.builder().message("t").statusCode(429).build()),
      b(br.ServiceQuotaExceededException.builder().message("q").statusCode(400).build()),
      b(br.ModelErrorException.builder().message("m").statusCode(424).build()),
      b(br.BedrockRuntimeException.builder().message("gw").statusCode(502).build()),
      ApiCallAttemptTimeoutException.builder().message("attempt").build(),
      SdkClientException.create("connection reset")
    )
    val permanent: Vector[Throwable] = Vector(
      b(br.ValidationException.builder().message("bad").statusCode(400).build()),
      b(br.AccessDeniedException.builder().message("no").statusCode(403).build()),
      b(br.ResourceNotFoundException.builder().message("gone").statusCode(404).build()),
      b(br.BedrockRuntimeException.builder().message("teapot").statusCode(418).build()),
      new IllegalStateException("unexpected")
    )
    val fake = new FakeBedrock(256)
    val e = new BedrockEmbedder(fake, v)
    val secretText = "UNIQUE-INPUT-TEXT-marker"
    transient.foreach { t =>
      fake.failWith = Some(t)
      val out = e.embed(input(secretText))
      assert(out.left.exists(_.isInstanceOf[EmbedFailure.Transient]), s"$t -> $out")
      assert(!out.left.exists(_.message.contains(secretText)))
    }
    permanent.foreach { t =>
      fake.failWith = Some(t)
      assert(
        e.embed(input(secretText)).left.exists(_.isInstanceOf[EmbedFailure.Permanent]),
        t.toString
      )
    }
    assertEquals(e.stats.transientFailures.get(), transient.size.toLong)
    assertEquals(e.stats.permanentFailures.get(), permanent.size.toLong)
  }

  test("an input over the model limit never reaches Bedrock") {
    val fake = new FakeBedrock(256)
    val e = new BedrockEmbedder(fake, v)
    assert(e.embed(input("x" * 50001)).left.exists(_.isInstanceOf[EmbedFailure.Permanent]))
    assertEquals(fake.calls.get(), 0)
  }

  test("thread safety: concurrent calls each get their own input's vector") {
    val fake = new FakeBedrock(256)
    val e: TextEmbedder = new BedrockEmbedder(fake, v)
    val pool = Executors.newFixedThreadPool(16)
    try {
      val texts = (0 until 400).map(i => s"topic$i word$i shared")
      val tasks = texts.map(t =>
        new Callable[Boolean] {
          def call(): Boolean = e.embed(input(t)) == Right(HashedBagOfWords.vector(t, 256))
        }
      )
      val results = pool.invokeAll(tasks.asJava).asScala.map(_.get())
      assert(results.forall(identity))
      assertEquals(fake.calls.get(), 400)
      assertEquals(e.asInstanceOf[BedrockEmbedder].stats.succeeded.get(), 400L)
    } finally { pool.shutdownNow(); pool.awaitTermination(5, TimeUnit.SECONDS); () }
  }

  test("the configured embedder is built offline from configuration (no call is made)") {
    val creds = software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider.create()
    val (embedder, client) = BedrockEmbedder.fromConfig(RagFixtures.config, creds).toOption.get
    try {
      assertEquals(embedder.modelVersion, RagFixtures.modelVersion.label)
      assertEquals(embedder.dimension, RagFixtures.config.s3Vectors.dimension)
    } finally client.close()
  }
}

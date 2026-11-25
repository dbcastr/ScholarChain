package scholarchain.core.config

import scholarchain.core.ids.VersionLabel
import scholarchain.core.model.{QueryBounds, TimeWindow}

/**
 * Typed configuration sections. Each reader collects every error in its section. No reader has a
 * default for any value: a missing key is an error. Modules read only the sections they need.
 */
object Collect {
  type R[A] = Either[Vector[ConfigError], A]

  def errors(rs: R[?]*): Vector[ConfigError] =
    rs.toVector.flatMap(_.fold(identity, _ => Vector.empty[ConfigError]))

  def get[A](r: R[A]): A =
    r.fold(_ => throw new IllegalStateException("unchecked config"), identity)

  def build[A](rs: R[?]*)(make: => A): R[A] = {
    val es = errors(rs: _*)
    if (es.nonEmpty) Left(es) else Right(make)
  }

  def require(cond: Boolean, path: String, msg: String): R[Unit] =
    if (cond) Right(()) else Left(Vector(ConfigError(path, msg)))

  def version(doc: ConfigDocument, path: String): R[String] =
    doc.string(path).flatMap { v =>
      if (VersionLabel.isValid(v)) Right(v)
      else Left(Vector(ConfigError(path, "expected a version label like name-v1")))
    }

  def positiveInt(doc: ConfigDocument, path: String): R[Int] =
    doc.int(path).flatMap(v =>
      if (v >= 1) Right(v) else Left(Vector(ConfigError(path, "must be >= 1")))
    )

  def nonNegativeInt(doc: ConfigDocument, path: String): R[Int] =
    doc.int(path).flatMap(v =>
      if (v >= 0) Right(v) else Left(Vector(ConfigError(path, "must be >= 0")))
    )

  /** An integer within the inclusive range `[min, max]`. */
  def intInRange(doc: ConfigDocument, path: String, min: Int, max: Int): R[Int] =
    doc.int(path).flatMap { v =>
      if (v >= min && v <= max) Right(v)
      else Left(Vector(ConfigError(path, s"must be within $min..$max")))
    }

  /** A long integer within the inclusive range `[min, max]`. */
  def longInRange(doc: ConfigDocument, path: String, min: Long, max: Long): R[Long] =
    doc.long(path).flatMap { v =>
      if (v >= min && v <= max) Right(v)
      else Left(Vector(ConfigError(path, s"must be within $min..$max")))
    }

  /**
   * A string from a closed vocabulary: `parse` returns `None` for an unknown value, and the error
   * lists the allowed values.
   */
  def oneOf[A](doc: ConfigDocument, path: String, allowed: Vector[String])(
      parse: String => Option[A]
  ): R[A] =
    doc.string(path).flatMap { s =>
      parse(s).toRight(
        Vector(ConfigError(path, s"expected one of ${allowed.mkString(", ")}"))
      )
    }

  /**
   * The mapping at `path` has no keys outside `allowed`. A missing or non-mapping value is an error
   * here; each allowed key is then read (and reported if missing) by its own reader.
   */
  def noExtraKeys(doc: ConfigDocument, path: String, allowed: Vector[String]): R[Unit] =
    doc.lookup(path) match {
      case Some(ConfigValue.Mapping(entries)) =>
        val extra = entries.map(_._1).filterNot(allowed.contains)
        if (extra.isEmpty) Right(())
        else
          Left(extra.map(k =>
            ConfigError(s"$path.$k", s"unknown key (allowed: ${allowed.mkString(", ")})")
          ))
      case Some(_) => Left(Vector(ConfigError(path, "expected a mapping")))
      case None => Left(Vector(ConfigError(path, "required key is missing")))
    }

  /**
   * The scalar at `path`, if present, is a literal written in the versioned file: it contained no
   * `${SCHOLARCHAIN_...}` placeholder, whole or partial. A missing key passes here; its own reader
   * reports it.
   */
  def literal(doc: ConfigDocument, path: String): R[Unit] =
    doc.lookup(path) match {
      case Some(s: ConfigValue.Scalar) if s.containsPlaceholder =>
        Left(
          Vector(
            ConfigError(
              path,
              "must be a literal value in the versioned file, not an environment placeholder"
            )
          )
        )
      case _ => Right(())
    }

  def unitInterval(doc: ConfigDocument, path: String): R[Double] =
    doc.double(path).flatMap { v =>
      if (v >= 0.0 && v <= 1.0) Right(v)
      else Left(Vector(ConfigError(path, "must be within [0, 1]")))
    }
}

import Collect.*

/** `application`: deployment identity. All values are environment-specific placeholders. */
final case class ApplicationConfig(environment: String, region: String, awsAccountId: String)
object ApplicationConfig {
  def from(doc: ConfigDocument): R[ApplicationConfig] = {
    val env = doc.envString("application.environment")
    val region = doc.envString("application.region")
    val account = doc.envString("application.awsAccountId").flatMap { a =>
      if (a.matches("[0-9]{12}")) Right(a)
      else Left(Vector(ConfigError("application.awsAccountId", "expected a 12-digit account ID")))
    }
    build(env, region, account)(ApplicationConfig(get(env), get(region), get(account)))
  }
}

/**
 * `storage`: S3 bucket names, all environment-specific placeholders. `reportsBucket` holds run
 * reports and rejected-record reports; `logsBucket` holds application and job logs. A deployment
 * may point several keys at the same physical bucket (the code then separates zones by prefix), but
 * that choice is made by configuration, not by code.
 */
final case class StorageConfig(
    rawBucket: String,
    curatedBucket: String,
    graphBucket: String,
    ragBucket: String,
    reportsBucket: String,
    logsBucket: String
)
object StorageConfig {
  def from(doc: ConfigDocument): R[StorageConfig] = {
    val raw = doc.envString("storage.rawBucket")
    val cur = doc.envString("storage.curatedBucket")
    val graph = doc.envString("storage.graphBucket")
    val rag = doc.envString("storage.ragBucket")
    val reports = doc.envString("storage.reportsBucket")
    val logs = doc.envString("storage.logsBucket")
    build(raw, cur, graph, rag, reports, logs)(
      StorageConfig(get(raw), get(cur), get(graph), get(rag), get(reports), get(logs))
    )
  }
}

/**
 * `neptune`: writer `endpoint` and `readerEndpoint` (placeholders), port, query timeout, and the
 * bulk loader settings: `bulkLoadRoleArn` (placeholder; an IAM role ARN
 * `arn:<partition>:iam::<12-digit account>:role/<name>`) and `loadParallelism`.
 */
final case class NeptuneConfig(
    endpoint: String,
    readerEndpoint: String,
    port: Int,
    queryTimeoutMs: Int,
    bulkLoadRoleArn: String,
    loadParallelism: NeptuneLoadParallelism
)
object NeptuneConfig {
  private val IamRoleArn = """arn:aws(-[a-z]+)*:iam::[0-9]{12}:role/[A-Za-z0-9+=,.@_/-]{1,512}""".r

  def from(doc: ConfigDocument): R[NeptuneConfig] = {
    val endpoint = doc.envString("neptune.endpoint")
    val reader = doc.envString("neptune.readerEndpoint")
    val port = intInRange(doc, "neptune.port", 1, 65535)
    val timeout = positiveInt(doc, "neptune.queryTimeoutMs")
    val role = doc.envString("neptune.bulkLoadRoleArn").flatMap { a =>
      if (IamRoleArn.pattern.matcher(a).matches()) Right(a)
      else
        Left(
          Vector(
            ConfigError(
              "neptune.bulkLoadRoleArn",
              "expected an IAM role ARN arn:<partition>:iam::<12-digit account>:role/<name>"
            )
          )
        )
    }
    val parallelism = oneOf(
      doc,
      "neptune.loadParallelism",
      NeptuneLoadParallelism.values.map(_.wire)
    )(NeptuneLoadParallelism.fromWire)
    build(endpoint, reader, port, timeout, role, parallelism)(
      NeptuneConfig(
        get(endpoint),
        get(reader),
        get(port),
        get(timeout),
        get(role),
        get(parallelism)
      )
    )
  }
}

/**
 * `s3Vectors`: vector bucket (placeholder), logical-name -> versioned index name, and the index and
 * request bounds shared by every index: `dimension` (1..4096), `distanceMetric`, `putBatchSize`
 * (vectors per PutVectors request, 1..500), and `maxTopK` (1..100). An index is bound to one
 * dimension and distance metric; changing either requires new versioned index names.
 */
final case class S3VectorsConfig(
    vectorBucket: String,
    indexes: Map[String, String],
    dimension: Int,
    distanceMetric: VectorDistanceMetric,
    putBatchSize: Int,
    maxTopK: Int
)
object S3VectorsConfig {
  val MaxDimension = 4096
  val MaxPutBatchSize = 500
  val MaxTopK = 100

  def from(doc: ConfigDocument): R[S3VectorsConfig] = {
    val bucket = doc.envString("s3Vectors.vectorBucket")
    val indexes = doc.stringMap("s3Vectors.indexes").flatMap { es =>
      val bad = es.filterNot(e => VersionLabel.isValid(e._2))
      if (es.isEmpty) Left(Vector(ConfigError("s3Vectors.indexes", "at least one index")))
      else if (bad.nonEmpty)
        Left(bad.map(b =>
          ConfigError(s"s3Vectors.indexes.${b._1}", "index names are versioned (name-v1)")
        ))
      else Right(es.toMap)
    }
    val dimension = intInRange(doc, "s3Vectors.dimension", 1, MaxDimension)
    val metric = oneOf(
      doc,
      "s3Vectors.distanceMetric",
      VectorDistanceMetric.values.map(_.wire)
    )(VectorDistanceMetric.fromWire)
    val batch = intInRange(doc, "s3Vectors.putBatchSize", 1, MaxPutBatchSize)
    val topK = intInRange(doc, "s3Vectors.maxTopK", 1, MaxTopK)
    build(bucket, indexes, dimension, metric, batch, topK)(
      S3VectorsConfig(
        get(bucket),
        get(indexes),
        get(dimension),
        get(metric),
        get(batch),
        get(topK)
      )
    )
  }
}

/**
 * `entityResolution`: versioned thresholds, all in [0, 1], with
 * `rejectThreshold <= llmBandMin <= llmBandMax <= acceptThreshold` and reject < accept.
 */
final case class EntityResolutionConfig(
    policyVersion: String,
    acceptThreshold: Double,
    rejectThreshold: Double,
    llmBandMin: Double,
    llmBandMax: Double
)
object EntityResolutionConfig {
  def from(doc: ConfigDocument): R[EntityResolutionConfig] = {
    val pv = version(doc, "entityResolution.policyVersion")
    val acc = unitInterval(doc, "entityResolution.acceptThreshold")
    val rej = unitInterval(doc, "entityResolution.rejectThreshold")
    val lo = unitInterval(doc, "entityResolution.llmBandMin")
    val hi = unitInterval(doc, "entityResolution.llmBandMax")
    build(pv, acc, rej, lo, hi)(()).flatMap { _ =>
      val order = require(
        get(rej) < get(acc) && get(rej) <= get(lo) && get(lo) <= get(hi) && get(hi) <= get(acc),
        "entityResolution",
        "thresholds must satisfy rejectThreshold <= llmBandMin <= llmBandMax <= acceptThreshold and rejectThreshold < acceptThreshold"
      )
      build(order)(EntityResolutionConfig(get(pv), get(acc), get(rej), get(lo), get(hi)))
    }
  }
}

/** A named, versioned graph algorithm with string parameters interpreted by its implementation. */
final case class AlgorithmConfig(name: String, version: String, parameters: Map[String, String])
object AlgorithmConfig {
  def from(doc: ConfigDocument, path: String): R[AlgorithmConfig] = {
    val name = doc.string(s"$path.name")
    val ver = version(doc, s"$path.version")
    val params = doc.stringMap(s"$path.parameters").map(_.toMap)
    build(name, ver, params)(AlgorithmConfig(get(name), get(ver), get(params)))
  }
}

/** `graph`: graph policy version, analysis windows, representative-work bound, algorithms. */
final case class GraphConfig(
    policyVersion: String,
    windows: Vector[TimeWindow],
    maxRepresentativeWorkIds: Int,
    bridge: AlgorithmConfig,
    community: AlgorithmConfig
)
object GraphConfig {
  def from(doc: ConfigDocument): R[GraphConfig] = {
    val pv = version(doc, "graph.policyVersion")
    val windows = doc.stringList("graph.windows").flatMap { ws =>
      val parsed = ws.zipWithIndex.map { case (w, i) =>
        TimeWindow
          .parse(w)
          .left
          .map(_ =>
            Vector(
              ConfigError(s"graph.windows[$i]", "expected YYYY-YYYY with start year <= end year")
            )
          )
      }
      if (ws.isEmpty) Left(Vector(ConfigError("graph.windows", "at least one window")))
      else build(parsed: _*)(parsed.map(get(_)))
    }
    val maxRep = positiveInt(doc, "graph.maxRepresentativeWorkIds")
    val bridge = AlgorithmConfig.from(doc, "graph.bridge")
    val community = AlgorithmConfig.from(doc, "graph.community")
    build(pv, windows, maxRep, bridge, community)(
      GraphConfig(get(pv), get(windows), get(maxRep), get(bridge), get(community))
    )
  }
}

/** `retrieval`: upper bounds for query plans and the fusion policy version. */
final case class RetrievalConfig(
    graphLimit: Int,
    vectorLimit: Int,
    maxPathDepth: Int,
    contextTokenBudget: Int,
    fusionPolicyVersion: String
) {
  def bounds: QueryBounds = QueryBounds(graphLimit, vectorLimit, maxPathDepth)
}
object RetrievalConfig {
  def from(doc: ConfigDocument): R[RetrievalConfig] = {
    val g = positiveInt(doc, "retrieval.graphLimit")
    val v = positiveInt(doc, "retrieval.vectorLimit")
    val d = positiveInt(doc, "retrieval.maxPathDepth")
    val t = positiveInt(doc, "retrieval.contextTokenBudget")
    val f = version(doc, "retrieval.fusionPolicyVersion")
    build(g, v, d, t, f)(RetrievalConfig(get(g), get(v), get(d), get(t), get(f)))
  }
}

/**
 * `models`: model identifiers and the embedding provider. Unknown keys under `models` are rejected.
 *   - `embeddingProvider` (**required, no default**): `bedrock` or `voyage`, as a literal or one
 *     `${SCHOLARCHAIN_...}` placeholder. Exactly one provider is active per deployment.
 *   - `embeddingModel`, `synthesisModel`, `verificationModel`: model IDs, each exactly one
 *     environment placeholder. `embeddingModel` is the model of the selected provider: with
 *     `voyage` it must be a Voyage model ID (`voyage-` followed by `[a-z0-9.-]`, for example
 *     `voyage-4-lite`); with `bedrock` it must not be one. Which models and dimensions a provider
 *     supports (for example the Titan Text Embeddings V2 ID grammar) is checked by rag's embedding
 *     model version, not here.
 *   - `bedrock`: [[BedrockEmbeddingConfig]], required when the provider is `bedrock`.
 *   - `voyage`: [[VoyageEmbeddingConfig]], required when the provider is `voyage`.
 *   - The section of the inactive provider is optional. When present it is validated with the same
 *     rules (fail closed: a deployment may keep both providers configured), but it is not carried
 *     in the result. Its placeholders must still resolve, like every placeholder in the file.
 *
 * Cross-section rules (see [[ModelsConfig.checkEmbeddingDeployment]], applied by
 * `ScholarChainConfig`): with `voyage`, `s3Vectors.dimension` is a Voyage output dimension (256,
 * 512, 1024 or 2048) and the secret ARN names `application.awsAccountId` and `application.region`.
 *
 * Migration (scholarchain-config-v1 files written before `embeddingProvider` existed): add
 * `embeddingProvider: "bedrock"` and `bedrock: { embeddingRequestsPerMinute: <quota or less> }`
 * under `models` to keep the Bedrock behaviour, or `embeddingProvider: "voyage"`, a `voyage`
 * section and a Voyage `embeddingModel` to switch. A file without `embeddingProvider` fails to load
 * with an error at `models.embeddingProvider`.
 */
final case class ModelsConfig(
    embeddingModel: String,
    synthesisModel: String,
    verificationModel: String,
    embedding: EmbeddingProviderConfig
) {

  /** The active embedding provider; always `embedding.provider`. */
  def embeddingProvider: EmbeddingProvider = embedding.provider
}
object ModelsConfig {
  val Section = "models"
  val Keys: Vector[String] = Vector(
    "embeddingProvider",
    "embeddingModel",
    "synthesisModel",
    "verificationModel",
    "bedrock",
    "voyage"
  )

  /** A Voyage model ID; matched against the whole resolved value. */
  val VoyageModelIdPattern: scala.util.matching.Regex = """voyage-[a-z0-9][a-z0-9.-]{0,62}""".r

  def isVoyageModelId(s: String): Boolean = VoyageModelIdPattern.pattern.matcher(s).matches()

  private def looksLikeVoyageModelId(s: String): Boolean =
    s.trim.toLowerCase(java.util.Locale.ROOT).startsWith("voyage")

  private val ProviderPath = s"$Section.embeddingProvider"

  private def provider(doc: ConfigDocument): R[EmbeddingProvider] =
    if (!doc.has(ProviderPath))
      Left(
        Vector(
          ConfigError(
            ProviderPath,
            "required key is missing: set models.embeddingProvider to one of " +
              s"${EmbeddingProvider.values.map(_.wire).mkString(", ")} (there is no default provider)"
          )
        )
      )
    else oneOf(doc, ProviderPath, EmbeddingProvider.values.map(_.wire))(EmbeddingProvider.fromWire)

  def from(doc: ConfigDocument): R[ModelsConfig] = {
    val keys = doc.lookup(Section) match {
      case Some(_: ConfigValue.Mapping) => noExtraKeys(doc, Section, Keys)
      case _ => Right(()) // reported by the key readers below
    }
    val p = provider(doc)
    val e = doc.envString(s"$Section.embeddingModel")
    val s = doc.envString(s"$Section.synthesisModel")
    val v = doc.envString(s"$Section.verificationModel")
    val bedrockPresent = doc.has(BedrockEmbeddingConfig.Section)
    val voyagePresent = doc.has(VoyageEmbeddingConfig.Section)
    // Each provider section is read when its provider is active or when it is present.
    def requiredFor(provider: EmbeddingProvider, section: String): R[Nothing] =
      Left(
        Vector(
          ConfigError(
            section,
            s"required key is missing: models.embeddingProvider is ${provider.wire}"
          )
        )
      )
    val bedrock: Option[R[BedrockEmbeddingConfig]] =
      if (bedrockPresent) Some(BedrockEmbeddingConfig.from(doc))
      else if (p == Right(EmbeddingProvider.Bedrock))
        Some(requiredFor(EmbeddingProvider.Bedrock, BedrockEmbeddingConfig.Section))
      else None
    val voyage: Option[R[VoyageEmbeddingConfig]] =
      if (voyagePresent) Some(VoyageEmbeddingConfig.from(doc))
      else if (p == Right(EmbeddingProvider.Voyage))
        Some(requiredFor(EmbeddingProvider.Voyage, VoyageEmbeddingConfig.Section))
      else None
    val family = (p, e) match {
      case (Right(EmbeddingProvider.Voyage), Right(id)) =>
        require(
          isVoyageModelId(id),
          s"$Section.embeddingModel",
          "models.embeddingProvider is voyage, so models.embeddingModel must be a Voyage model ID " +
            "(voyage-[a-z0-9][a-z0-9.-]*)"
        )
      case (Right(EmbeddingProvider.Bedrock), Right(id)) =>
        require(
          !looksLikeVoyageModelId(id),
          s"$Section.embeddingModel",
          "models.embeddingProvider is bedrock, so models.embeddingModel must be a Bedrock model " +
            "ID, not a Voyage model ID"
        )
      case _ => Right(())
    }
    val sections: Vector[R[?]] = bedrock.toVector ++ voyage.toVector
    build((Vector[R[?]](keys, p, e, s, v, family) ++ sections): _*) {
      val active: EmbeddingProviderConfig = get(p) match {
        case EmbeddingProvider.Bedrock => get(bedrock.get)
        case EmbeddingProvider.Voyage => get(voyage.get)
      }
      ModelsConfig(get(e), get(s), get(v), active)
    }
  }

  /**
   * Cross-section rules of the embedding provider. With `voyage`: `s3Vectors.dimension` is one of
   * [[VoyageEmbeddingConfig.OutputDimensions]] (error at `s3Vectors.dimension`), and the account
   * and Region of `models.voyage.apiKeySecretArn` are `application.awsAccountId` and
   * `application.region` (errors at `models.voyage.apiKeySecretArn`). With `bedrock`: no rule here;
   * rag checks the dimension against the model family.
   */
  def checkEmbeddingDeployment(
      models: ModelsConfig,
      application: ApplicationConfig,
      vectors: S3VectorsConfig
  ): R[Unit] = models.embedding match {
    case _: BedrockEmbeddingConfig => Right(())
    case voyage: VoyageEmbeddingConfig =>
      val dims = VoyageEmbeddingConfig.OutputDimensions.toVector.sorted
      val dimension = require(
        VoyageEmbeddingConfig.OutputDimensions.contains(vectors.dimension),
        "s3Vectors.dimension",
        s"models.embeddingProvider is voyage, so s3Vectors.dimension must be one of ${dims.mkString(", ")}"
      )
      val arnPath = s"${VoyageEmbeddingConfig.Section}.apiKeySecretArn"
      val shaped = VoyageEmbeddingConfig.isSecretArn(voyage.apiKeySecretArn)
      val account = require(
        shaped && voyage.secretAccountId == application.awsAccountId,
        arnPath,
        "the secret must be in application.awsAccountId"
      )
      val region = require(
        shaped && voyage.secretRegion == application.region,
        arnPath,
        "the secret must be in application.region"
      )
      build(dimension, account, region)(())
  }
}

/**
 * `operations`: deadlines, retry and concurrency limits.
 *
 * `maxWorkflowRetries` (structured-output retries per model call) is bounded to the inclusive range
 * `MinWorkflowRetries..MaxWorkflowRetries` (0..3), so one question can make at most four paid model
 * calls per call site however long the deadline is.
 */
final case class OperationsConfig(
    synchronousDeadlineMs: Int,
    maxWorkflowRetries: Int,
    maxConcurrentLlmCalls: Int
)
object OperationsConfig {
  val MinWorkflowRetries: Int = 0
  val MaxWorkflowRetries: Int = 3

  def from(doc: ConfigDocument): R[OperationsConfig] = {
    val d = positiveInt(doc, "operations.synchronousDeadlineMs")
    val r = intInRange(doc, "operations.maxWorkflowRetries", MinWorkflowRetries, MaxWorkflowRetries)
    val c = positiveInt(doc, "operations.maxConcurrentLlmCalls")
    build(d, r, c)(OperationsConfig(get(d), get(r), get(c)))
  }
}

/**
 * Every section, for runtimes that need the whole configuration. Cross-section rules checked here:
 * `EmbeddingQueueConfig.checkLongPoll` (embeddingQueue against storageRuntime.http),
 * `EmbeddingQueueConfig.checkVisibilityTimeout` (embeddingQueue against embeddingWorker,
 * storageRuntime.retry and storageRuntime.http), `RagRuntimeConfig.checkRetrieval` (ragRuntime
 * against retrieval), and `ModelsConfig.checkEmbeddingDeployment` (the embedding provider against
 * s3Vectors and application).
 */
final case class ScholarChainConfig(
    configVersion: String,
    configHash: String,
    application: ApplicationConfig,
    storage: StorageConfig,
    neptune: NeptuneConfig,
    s3Vectors: S3VectorsConfig,
    dynamodb: DynamoDbConfig,
    storageRuntime: StorageRuntimeConfig,
    embeddingQueue: EmbeddingQueueConfig,
    embeddingWorker: EmbeddingWorkerConfig,
    entityResolution: EntityResolutionConfig,
    graph: GraphConfig,
    retrieval: RetrievalConfig,
    models: ModelsConfig,
    operations: OperationsConfig,
    ragRuntime: RagRuntimeConfig
)
object ScholarChainConfig {
  def from(doc: ConfigDocument): R[ScholarChainConfig] = {
    val v = doc.string("configVersion")
    val a = ApplicationConfig.from(doc)
    val s = StorageConfig.from(doc)
    val n = NeptuneConfig.from(doc)
    val sv = S3VectorsConfig.from(doc)
    val dd = DynamoDbConfig.from(doc)
    val sr = StorageRuntimeConfig.from(doc)
    val eq = EmbeddingQueueConfig.from(doc)
    val ew = EmbeddingWorkerConfig.from(doc)
    // Cross-section rules, checked only when every participating section reads cleanly (their own
    // errors are already reported).
    val longPoll = (eq, sr) match {
      case (Right(q), Right(r)) => EmbeddingQueueConfig.checkLongPoll(q, r.http)
      case _ => Right(())
    }
    val visibility = (eq, ew, sr) match {
      case (Right(q), Right(w), Right(r)) =>
        EmbeddingQueueConfig.checkVisibilityTimeout(q, w, r.retry, r.http)
      case _ => Right(())
    }
    val er = EntityResolutionConfig.from(doc)
    val g = GraphConfig.from(doc)
    val r = RetrievalConfig.from(doc)
    val m = ModelsConfig.from(doc)
    val o = OperationsConfig.from(doc)
    val rr = RagRuntimeConfig.from(doc)
    val ragRetrieval = (rr, r) match {
      case (Right(x), Right(y)) => RagRuntimeConfig.checkRetrieval(x, y)
      case _ => Right(())
    }
    val embeddingDeployment = (m, a, sv) match {
      case (Right(x), Right(y), Right(z)) => ModelsConfig.checkEmbeddingDeployment(x, y, z)
      case _ => Right(())
    }
    build(
      v,
      a,
      s,
      n,
      sv,
      dd,
      sr,
      eq,
      ew,
      longPoll,
      visibility,
      er,
      g,
      r,
      m,
      embeddingDeployment,
      o,
      rr,
      ragRetrieval
    )(
      ScholarChainConfig(
        get(v),
        doc.canonicalHash,
        get(a),
        get(s),
        get(n),
        get(sv),
        get(dd),
        get(sr),
        get(eq),
        get(ew),
        get(er),
        get(g),
        get(r),
        get(m),
        get(o),
        get(rr)
      )
    )
  }
}

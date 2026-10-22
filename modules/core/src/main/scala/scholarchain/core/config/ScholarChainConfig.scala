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

/** `storage`: S3 bucket names, all environment-specific placeholders. */
final case class StorageConfig(
    rawBucket: String,
    curatedBucket: String,
    graphBucket: String,
    ragBucket: String
)
object StorageConfig {
  def from(doc: ConfigDocument): R[StorageConfig] = {
    val raw = doc.envString("storage.rawBucket")
    val cur = doc.envString("storage.curatedBucket")
    val graph = doc.envString("storage.graphBucket")
    val rag = doc.envString("storage.ragBucket")
    build(raw, cur, graph, rag)(StorageConfig(get(raw), get(cur), get(graph), get(rag)))
  }
}

/** `neptune`: endpoint (placeholder), port, and query timeout. */
final case class NeptuneConfig(endpoint: String, port: Int, queryTimeoutMs: Int)
object NeptuneConfig {
  def from(doc: ConfigDocument): R[NeptuneConfig] = {
    val endpoint = doc.envString("neptune.endpoint")
    val port = doc.int("neptune.port").flatMap { p =>
      if (p >= 1 && p <= 65535) Right(p)
      else Left(Vector(ConfigError("neptune.port", "must be within 1..65535")))
    }
    val timeout = positiveInt(doc, "neptune.queryTimeoutMs")
    build(endpoint, port, timeout)(NeptuneConfig(get(endpoint), get(port), get(timeout)))
  }
}

/** `s3Vectors`: vector bucket (placeholder) and logical-name -> versioned index name. */
final case class S3VectorsConfig(vectorBucket: String, indexes: Map[String, String])
object S3VectorsConfig {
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
    build(bucket, indexes)(S3VectorsConfig(get(bucket), get(indexes)))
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

/** `models`: model identifiers, all environment-specific placeholders. */
final case class ModelsConfig(
    embeddingModel: String,
    synthesisModel: String,
    verificationModel: String
)
object ModelsConfig {
  def from(doc: ConfigDocument): R[ModelsConfig] = {
    val e = doc.envString("models.embeddingModel")
    val s = doc.envString("models.synthesisModel")
    val v = doc.envString("models.verificationModel")
    build(e, s, v)(ModelsConfig(get(e), get(s), get(v)))
  }
}

/** `operations`: deadlines, retry and concurrency limits. */
final case class OperationsConfig(
    synchronousDeadlineMs: Int,
    maxWorkflowRetries: Int,
    maxConcurrentLlmCalls: Int
)
object OperationsConfig {
  def from(doc: ConfigDocument): R[OperationsConfig] = {
    val d = positiveInt(doc, "operations.synchronousDeadlineMs")
    val r = nonNegativeInt(doc, "operations.maxWorkflowRetries")
    val c = positiveInt(doc, "operations.maxConcurrentLlmCalls")
    build(d, r, c)(OperationsConfig(get(d), get(r), get(c)))
  }
}

/** Every section, for runtimes that need the whole configuration. */
final case class ScholarChainConfig(
    configVersion: String,
    configHash: String,
    application: ApplicationConfig,
    storage: StorageConfig,
    neptune: NeptuneConfig,
    s3Vectors: S3VectorsConfig,
    entityResolution: EntityResolutionConfig,
    graph: GraphConfig,
    retrieval: RetrievalConfig,
    models: ModelsConfig,
    operations: OperationsConfig
)
object ScholarChainConfig {
  def from(doc: ConfigDocument): R[ScholarChainConfig] = {
    val v = doc.string("configVersion")
    val a = ApplicationConfig.from(doc)
    val s = StorageConfig.from(doc)
    val n = NeptuneConfig.from(doc)
    val sv = S3VectorsConfig.from(doc)
    val er = EntityResolutionConfig.from(doc)
    val g = GraphConfig.from(doc)
    val r = RetrievalConfig.from(doc)
    val m = ModelsConfig.from(doc)
    val o = OperationsConfig.from(doc)
    build(v, a, s, n, sv, er, g, r, m, o)(
      ScholarChainConfig(
        get(v),
        doc.canonicalHash,
        get(a),
        get(s),
        get(n),
        get(sv),
        get(er),
        get(g),
        get(r),
        get(m),
        get(o)
      )
    )
  }
}

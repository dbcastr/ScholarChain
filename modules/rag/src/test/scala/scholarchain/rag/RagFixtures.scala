package scholarchain.rag

import java.nio.charset.StandardCharsets

import scholarchain.core.config.{ConfigLoader, ScholarChainConfig}
import scholarchain.core.ids.{CoauthorEdgeId, GraphEdgeId, Hashing, MetricRecordId}
import scholarchain.core.model.{
  CoauthorEdge,
  GraphEdge,
  GraphEdgeType,
  GraphNode,
  GraphNodeType,
  Provenance,
  ResearcherMetrics,
  SourceSnapshot,
  SourceType,
  TimeWindow
}
import scholarchain.rag.embedding.{EmbeddingModelVersion, EmbeddingPipeline}
import scholarchain.rag.render.{GraphRecords, GraphRenderInputs, RenderInput}
import scholarchain.rag.units.{PreparedUnit, RagRun, SemanticUnits, UnitReject}
import scholarchain.storage.{StorageComponents, StoragePorts}
import scholarchain.storage.common.{Clock, Sleeper}
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.embedding.{EmbedFailure, EmbeddingInput, TextEmbedder}
import scholarchain.storage.rows.{MetricsRow, SemanticSummary}
import scholarchain.storage.s3.{
  InMemoryObjectStore, ObjectMetadata, ObjectStore, PutOutcome, S3Location, StoredObject
}
import scholarchain.storage.vectors.InMemoryVectorStore
import scholarchain.storage.common.StorageError

/** A clock tests advance by hand. */
final class ManualClock(var now: Long) extends Clock {
  def nowMillis(): Long = synchronized(now)
  def advance(ms: Long): Unit = synchronized { now += ms }

  /** Moves the clock to `t` unless it is already later (a simulated sleep that ends at `t`). */
  def raiseTo(t: Long): Unit = synchronized { now = math.max(now, t) }
}

/** A sleeper that passes simulated time on a [[ManualClock]] (concurrent sleeps do not add up). */
final class ManualSleeper(clock: ManualClock) extends Sleeper {
  val sleeps = new java.util.concurrent.atomic.AtomicLong
  val sleptMs = new java.util.concurrent.atomic.AtomicLong
  def sleep(millis: Long): Unit = {
    sleeps.incrementAndGet()
    sleptMs.addAndGet(millis)
    clock.raiseTo(clock.nowMillis() + millis)
  }
}

/**
 * A deterministic test embedder: hashed bag of words. Each lowercase word of three or more letters
 * or digits that is not a template or stop word adds +1 or -1 (by its SHA-256) to one of
 * `dimension` buckets; the vector is L2-normalized. Texts that share content words are close under
 * cosine distance, so the expected neighbours of a query follow from the fixture text.
 */
object HashedBagOfWords {
  val StopWords: Set[String] = Set(
    "and",
    "the",
    "for",
    "with",
    "from",
    "are",
    "this",
    "that",
    "none",
    "recorded",
    "not",
    "analysis",
    "window",
    "profile",
    "researcher",
    "researchers",
    "research",
    "topics",
    "topic",
    "institutions",
    "institution",
    "representative",
    "works",
    "work",
    "example",
    "examples",
    "coauthors",
    "coauthored",
    "descriptive",
    "context",
    "only",
    "exact",
    "counts",
    "paths",
    "components",
    "communities",
    "bridge",
    "core",
    "values",
    "graph",
    "metric",
    "stores",
    "store",
    "collaboration",
    "community",
    "members",
    "among",
    "membership",
    "size",
    "internal",
    "cross",
    "links",
    "path",
    "route",
    "verified",
    "rendering",
    "authoritative",
    "its",
    "length",
    "edges",
    "share",
    "coauthorship",
    "paper",
    "year",
    "venue",
    "authors",
    "resolved",
    "affiliated",
    "active",
    "working",
    "on",
    "of",
    "in",
    "to",
    "by",
    "under"
  )

  def tokens(text: String): Vector[String] =
    text.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+").toVector
      .filter(t => t.length >= 3 && !StopWords.contains(t))

  def vector(text: String, dimension: Int): Vector[Float] = {
    val acc = new Array[Double](dimension)
    val ts = tokens(text)
    (if (ts.isEmpty) Vector("__empty__") else ts).foreach { t =>
      val h = Hashing.sha256Hex(t.getBytes(StandardCharsets.UTF_8))
      val bucket = (java.lang.Long.parseLong(h.substring(0, 8), 16) % dimension).toInt
      val sign = if (Integer.parseInt(h.substring(8, 10), 16) % 2 == 0) 1.0 else -1.0
      acc(bucket) += sign
    }
    val norm = math.sqrt(acc.map(x => x * x).sum)
    acc.toVector.map(x => (x / norm).toFloat)
  }

  /** An embedder reporting `label` as its model version (normally the configured version). */
  def embedder(label: String, dimension: Int): TextEmbedder =
    TextEmbedder.of(label, dimension)(in => Right(vector(in.text, dimension)))

  def query(dimension: Int): String => Either[EmbedFailure, Vector[Float]] =
    q => Right(vector(q, dimension))

  def input(text: String): EmbeddingInput =
    EmbeddingInput("query", "query", "query", text, scholarchain.core.ids.ContentHash.ofText(text))
}

/**
 * A deterministic concurrency probe (no sleeps). The i-th call joins generation `i / bound` and
 * waits at that generation's CyclicBarrier, whose party count is `bound` (the last generation: the
 * remaining calls). A generation trips only when `bound` calls are in flight at once, so
 * `failures == 0` proves the bound was reached; `peak` (calls in flight, counted before waiting)
 * and the distinct calling `threads` show it was never exceeded. A pool smaller than `bound` makes
 * the first generation wait out the 30 s barrier timeout and count failures, so a hang becomes a
 * failure rather than a stuck test.
 */
final class RendezvousEmbedder(label: String, dimension: Int, bound: Int, total: Int) {
  private val arrivals = new java.util.concurrent.atomic.AtomicInteger(0)
  private val inFlight = new java.util.concurrent.atomic.AtomicInteger(0)
  private val barriers =
    new java.util.concurrent.ConcurrentHashMap[Int, java.util.concurrent.CyclicBarrier]()
  val peak = new java.util.concurrent.atomic.AtomicInteger(0)
  val failures = new java.util.concurrent.atomic.AtomicInteger(0)
  val threads: java.util.Set[Thread] = java.util.concurrent.ConcurrentHashMap.newKeySet[Thread]()

  def calls: Int = arrivals.get()

  val embedder: TextEmbedder = TextEmbedder.of(label, dimension) { in =>
    val i = arrivals.getAndIncrement()
    val generation = i / bound
    val parties = math.max(1, math.min(bound, total - generation * bound))
    threads.add(Thread.currentThread())
    peak.accumulateAndGet(inFlight.incrementAndGet(), (a, b) => math.max(a, b))
    try {
      barriers
        .computeIfAbsent(generation, _ => new java.util.concurrent.CyclicBarrier(parties))
        .await(30L, java.util.concurrent.TimeUnit.SECONDS)
      ()
    } catch { case scala.util.control.NonFatal(_) => failures.incrementAndGet(); () }
    finally { inFlight.decrementAndGet(); () }
    Right(HashedBagOfWords.vector(in.text, dimension))
  }
}

/** An embedder that counts its calls (hashed bag of words). */
final class CountingEmbedder(label: String, dimension: Int) {
  val calls = new java.util.concurrent.atomic.AtomicInteger(0)
  val embedder: TextEmbedder = TextEmbedder.of(label, dimension) { in =>
    calls.incrementAndGet()
    Right(HashedBagOfWords.vector(in.text, dimension))
  }
}

/**
 * An ObjectStore decorator whose `get` reports the objects at `broken` keys as absent: the
 * pointer-to-text read path fails for them exactly as for a deleted S3 object.
 */
final class BreakableObjectStore(inner: ObjectStore) extends ObjectStore {
  @volatile var broken: Set[String] = Set.empty
  def putIfAbsent(
      l: S3Location,
      b: Array[Byte],
      m: ObjectMetadata
  ): Either[StorageError, PutOutcome] =
    inner.putIfAbsent(l, b, m)
  def get(l: S3Location): Either[StorageError, Option[StoredObject]] =
    if (broken.exists(k => l.key.endsWith(k))) Right(None) else inner.get(l)
  def head(l: S3Location): Either[StorageError, Option[ObjectMetadata]] = inner.head(l)
  def list(bucket: String, prefix: String, maxKeys: Int): Either[StorageError, Vector[S3Location]] =
    inner.list(bucket, prefix, maxKeys)
  def getBytes(l: S3Location, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] =
    inner.getBytes(l, maxBytes)
}

object RagFixtures {

  val QueueUrl = "https://sqs.us-east-1.amazonaws.com/123456789012/rag-embedding-work-test"
  val DlqUrl = "https://sqs.us-east-1.amazonaws.com/123456789012/rag-embedding-dlq-test"
  val VectorBucket = "rag-vectors-test"
  val ModelId = "amazon.titan-embed-text-v2:0"

  val env: Map[String, String] = Map(
    "SCHOLARCHAIN_ENVIRONMENT" -> "test",
    "SCHOLARCHAIN_AWS_REGION" -> "us-east-1",
    "SCHOLARCHAIN_AWS_ACCOUNT_ID" -> "123456789012",
    "SCHOLARCHAIN_RAW_BUCKET" -> "raw-bucket",
    "SCHOLARCHAIN_CURATED_BUCKET" -> "curated-bucket",
    "SCHOLARCHAIN_GRAPH_BUCKET" -> "graph-bucket",
    "SCHOLARCHAIN_RAG_BUCKET" -> "rag-bucket",
    "SCHOLARCHAIN_REPORTS_BUCKET" -> "reports-bucket",
    "SCHOLARCHAIN_LOGS_BUCKET" -> "logs-bucket",
    "SCHOLARCHAIN_NEPTUNE_ENDPOINT" -> "writer.neptune.test",
    "SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT" -> "reader.neptune.test",
    "SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN" -> "arn:aws:iam::123456789012:role/test-loader",
    "SCHOLARCHAIN_VECTOR_BUCKET" -> VectorBucket,
    "SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE" -> "t-run-ledger",
    "SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE" -> "t-entity-links",
    "SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE" -> "t-query-sessions",
    "SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE" -> "t-evidence",
    "SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE" -> "t-artifacts",
    "SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE" -> "t-metrics",
    "SCHOLARCHAIN_EMBEDDING_QUEUE_URL" -> QueueUrl,
    "SCHOLARCHAIN_EMBEDDING_DLQ_URL" -> DlqUrl,
    "SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> ModelId,
    "SCHOLARCHAIN_SYNTHESIS_MODEL_ID" -> "synth-test",
    "SCHOLARCHAIN_VERIFICATION_MODEL_ID" -> "verify-test"
  )

  def configText: String = {
    val name = "/scholarchain/rag/rag-config-v1.yaml"
    val in = getClass.getResourceAsStream(name)
    try new String(in.readAllBytes(), StandardCharsets.UTF_8)
    finally in.close()
  }

  def configWith(env: Map[String, String], edit: String => String = identity): ScholarChainConfig =
    ConfigLoader
      .fromText(edit(configText), "rag-config-v1.yaml", env)
      .flatMap(ScholarChainConfig.from)
      .fold(es => throw new IllegalStateException(es.mkString("; ")), identity)

  lazy val config: ScholarChainConfig = configWith(env)

  // ---- the voyage provider (Phase 15 work order 42) ------------------------------------------

  val VoyageModelId = "voyage-4-lite"

  /** A dummy secret reference; never a key. */
  val VoyageSecretArn =
    "arn:aws:secretsmanager:us-east-1:123456789012:secret:scholarchain-test-voyage-api-key"

  /** A dummy API key of the offline tests (no real key exists anywhere in the repository). */
  val VoyageTestKey = "test-voyage-key-not-a-secret-0000"

  /** The fixture's `models` section rewritten for voyage (`s3Vectors` unchanged: dimension 256). */
  val VoyageModelsSection: String =
    """models:
      |  embeddingProvider: "voyage"
      |  embeddingModel: "${SCHOLARCHAIN_EMBEDDING_MODEL_ID}"
      |  synthesisModel: "${SCHOLARCHAIN_SYNTHESIS_MODEL_ID}"
      |  verificationModel: "${SCHOLARCHAIN_VERIFICATION_MODEL_ID}"
      |  bedrock:
      |    embeddingRequestsPerMinute: 60
      |  voyage:
      |    apiBaseUrl: "https://api.voyage.test/v1"
      |    apiKeySecretArn: "${SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN}"
      |    maxTextsPerRequest: 8
      |    maxTokensPerRequest: 4000
      |    requestsPerMinute: 600
      |    tokensPerMinute: 200000
      |    requestTimeoutSeconds: 5
      |""".stripMargin

  /** The fixture's five index names; the voyage configuration names their `-v2` set. */
  val IndexBaseNames: Vector[String] = Vector(
    "researcher-profile",
    "collaboration-community",
    "paper-abstract",
    "collaboration-path",
    "topic-institution-summary"
  )

  /**
   * Rewrites the fixture's `models` section to [[VoyageModelsSection]] and its index names to the
   * `-v2` set (as the course configuration does: a new model needs new indexes).
   */
  def toVoyage(text: String): String = {
    val start = text.indexOf("\nmodels:\n") + 1
    val end = text.indexOf("\noperations:", start) + 1
    require(start > 0 && end > start, "fixture models section not found")
    val models = text.substring(0, start) + VoyageModelsSection + "\n" + text.substring(end)
    IndexBaseNames.foldLeft(models) { (t, n) =>
      require(t.contains(s"\"$n-v1\""), s"fixture index $n-v1 not found")
      t.replace(s"\"$n-v1\"", s"\"$n-v2\"")
    }
  }

  /** The environment of the voyage configuration: the Voyage model ID and the secret reference. */
  val voyageEnv: Map[String, String] = env ++ Map(
    "SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> VoyageModelId,
    "SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN" -> VoyageSecretArn
  )

  def voyageConfigText: String = toVoyage(configText)

  lazy val voyageConfig: ScholarChainConfig = configWith(voyageEnv, toVoyage)

  /**
   * The ER policy the fixture configuration names (`entityResolution.policyVersion`); name-index
   * fixtures are bound to it, as the resolver requires.
   */
  lazy val ErPolicy: String = config.entityResolution.policyVersion

  lazy val modelVersion: EmbeddingModelVersion =
    EmbeddingModelVersion.fromConfig(config.models, config.s3Vectors)
      .fold(e => throw new IllegalStateException(e), identity)

  val Snapshot = "2026-10-01"
  val Sources: Vector[SourceSnapshot] =
    Vector(SourceSnapshot(SourceType.Dblp, Snapshot), SourceSnapshot(SourceType.OpenAlex, Snapshot))

  val GraphRunId: String = "run-" + Hashing.sha256Hex("graph-run".getBytes(StandardCharsets.UTF_8))
  val CodeVersion: String = "0123456789abcdef0123456789abcdef01234567"
  val ConfigHash: String = scholarchain.core.ids.ContentHash.ofText("rag-config")

  lazy val run: RagRun =
    RagRun.of(
      CodeVersion,
      ConfigHash,
      GraphRunId,
      Vector(SourceType.Dblp -> Snapshot, SourceType.OpenAlex -> Snapshot),
      modelVersion.label,
      1
    ).fold(e => throw new IllegalStateException(e), identity)

  /** Storage over in-memory fakes with every configured index created. */
  final class Env(
      val config: ScholarChainConfig = RagFixtures.config,
      val clock: Clock = Clock.system
  ) {
    val rawObjects = new InMemoryObjectStore(
      Set(
        "raw-bucket",
        "curated-bucket",
        "graph-bucket",
        "rag-bucket",
        "reports-bucket",
        "logs-bucket"
      )
    )
    val objects = new BreakableObjectStore(rawObjects)
    val dynamo = new InMemoryDynamoStore
    val vectors = new InMemoryVectorStore(Set(config.s3Vectors.vectorBucket))
    val storage: StorageComponents = StorageComponents
      .from(
        config,
        StoragePorts(objects, dynamo, vectors),
        clock,
        new Sleeper { def sleep(millis: Long): Unit = () },
        () => 0.5
      )
      .fold(e => throw new IllegalStateException(e), identity)
    storage.vectorCatalog.indexes.foreach(spec =>
      vectors.createIndex(config.s3Vectors.vectorBucket, spec)
        .fold(e => throw new IllegalStateException(e.toString), _ => ())
    )
    val version: EmbeddingModelVersion =
      EmbeddingModelVersion.fromConfig(config.models, config.s3Vectors)
        .fold(e => throw new IllegalStateException(e), identity)
    val pipeline = new EmbeddingPipeline(storage, version, clock)
    val embedder: TextEmbedder =
      HashedBagOfWords.embedder(version.label, config.s3Vectors.dimension)

    def count(index: String): Int = vectors.size(config.s3Vectors.vectorBucket, index)
    def spec(documentType: String) = storage.vectorCatalog.indexFor(documentType).get
  }

  // ---- the synthetic research world --------------------------------------------------------

  val Window: TimeWindow = TimeWindow(2015, 2026)
  val GraphPolicy = "coauthor-graph-v2"
  val MetricVersion = "researcher-metrics-v1"

  private def hex(s: String): String = Hashing.sha256Hex(s.getBytes(StandardCharsets.UTF_8))
  def rid(name: String): String = s"sc-researcher:er-v1:${hex(name)}"

  def prov(ids: String*): Provenance =
    Provenance.canonical(
      Sources,
      ids.toVector,
      GraphRunId,
      "spark.canonical-graph",
      "canonical-graph-v1",
      None
    )

  final case class R(key: String, name: String, institution: String, community: String) {
    val id: String = rid(name)
  }
  final case class W(
      id: String,
      title: String,
      year: Int,
      venue: String,
      authors: Vector[String],
      topics: Vector[String]
  )

  val topics: Vector[(String, String)] = Vector(
    "openalex:T101" -> "Quantum error correction",
    "openalex:T102" -> "Surface codes",
    "openalex:T103" -> "Query optimization",
    "openalex:T104" -> "Join ordering",
    "openalex:T105" -> "Protein structure prediction",
    "openalex:T106" -> "Molecular dynamics",
    "openalex:T107" -> "Graph neural networks",
    "openalex:T108" -> "Community detection"
  )
  val institutions: Vector[(String, String, String)] = Vector(
    ("openalex:I201", "Institute for Quantum Computing", "CA"),
    ("openalex:I202", "Database Systems Laboratory", "DE"),
    ("openalex:I203", "Center for Computational Biology", "US"),
    ("openalex:I204", "Network Science Institute", "NL")
  )
  val venues: Vector[(String, String)] = Vector(
    "openalex:S301" -> "Quantum Information Letters",
    "openalex:S302" -> "Journal of Data Management",
    "openalex:S303" -> "Bioinformatics Methods",
    "openalex:S304" -> "Graph Learning Proceedings"
  )

  val researchers: Vector[R] = Vector(
    R("alice", "Alice Marlowe", "openalex:I201", "comm-quantum-2015-2026"),
    R("bruno", "Bruno Okafor", "openalex:I201", "comm-quantum-2015-2026"),
    R("carmen", "Carmen Diaz", "openalex:I202", "comm-databases-2015-2026"),
    R("dmitri", "Dmitri Volkov", "openalex:I202", "comm-databases-2015-2026"),
    R("esther", "Esther Nakamura", "openalex:I203", "comm-biology-2015-2026"),
    R("felix", "Felix Andersen", "openalex:I203", "comm-biology-2015-2026"),
    R("greta", "Greta Lindqvist", "openalex:I204", "comm-networks-2015-2026"),
    R("hector", "Hector Ramos", "openalex:I204", "comm-networks-2015-2026")
  )
  def r(key: String): R = researchers.find(_.key == key).get

  val works: Vector[W] = Vector(
    W(
      "openalex:W1001",
      "Fault tolerant surface code decoding with neural decoders",
      2019,
      "openalex:S301",
      Vector("alice", "bruno"),
      Vector("openalex:T101", "openalex:T102")
    ),
    W(
      "openalex:W1002",
      "Logical qubit error thresholds under biased noise",
      2021,
      "openalex:S301",
      Vector("bruno"),
      Vector("openalex:T101")
    ),
    W(
      "openalex:W1003",
      "Lattice surgery for topological quantum memories",
      2022,
      "openalex:S301",
      Vector("alice"),
      Vector("openalex:T102")
    ),
    W(
      "openalex:W1004",
      "Adaptive join ordering for analytical queries",
      2018,
      "openalex:S302",
      Vector("carmen", "dmitri"),
      Vector("openalex:T103", "openalex:T104")
    ),
    W(
      "openalex:W1005",
      "Learned cardinality estimation for cost based optimizers",
      2020,
      "openalex:S302",
      Vector("dmitri"),
      Vector("openalex:T103")
    ),
    W(
      "openalex:W1006",
      "Robust query plans under skewed workloads",
      2023,
      "openalex:S302",
      Vector("carmen"),
      Vector("openalex:T103")
    ),
    W(
      "openalex:W1007",
      "Protein folding with coevolutionary contact maps",
      2017,
      "openalex:S303",
      Vector("esther", "felix"),
      Vector("openalex:T105")
    ),
    W(
      "openalex:W1008",
      "Molecular dynamics sampling of membrane channels",
      2020,
      "openalex:S303",
      Vector("felix"),
      Vector("openalex:T106")
    ),
    W(
      "openalex:W1009",
      "Structure prediction of antibody loops",
      2024,
      "openalex:S303",
      Vector("esther"),
      Vector("openalex:T105")
    ),
    W(
      "openalex:W1010",
      "Message passing networks for molecular graphs",
      2019,
      "openalex:S304",
      Vector("greta", "hector"),
      Vector("openalex:T107")
    ),
    W(
      "openalex:W1011",
      "Label propagation for overlapping community detection",
      2021,
      "openalex:S304",
      Vector("hector"),
      Vector("openalex:T108")
    ),
    W(
      "openalex:W1012",
      "Spectral clustering of temporal collaboration networks",
      2022,
      "openalex:S304",
      Vector("greta"),
      Vector("openalex:T108")
    ),
    W(
      "openalex:W1013",
      "Quantum algorithms for database search",
      2021,
      "openalex:S302",
      Vector("alice", "carmen"),
      Vector("openalex:T101", "openalex:T103")
    ),
    W(
      "openalex:W1014",
      "Query engines for protein structure databases",
      2022,
      "openalex:S303",
      Vector("carmen", "esther"),
      Vector("openalex:T103", "openalex:T105")
    )
  )

  private def node(t: GraphNodeType, id: String, props: Map[String, String]): GraphNode =
    GraphNode(GraphNode.SchemaVersion, id, t, props, prov(id))

  private def edge(
      t: GraphEdgeType,
      from: String,
      to: String,
      props: Map[String, String]
  ): GraphEdge = {
    val evidence = Vector(s"$from>$to")
    GraphEdge(
      GraphEdge.SchemaVersion,
      GraphEdgeId.of(t, from, to, GraphPolicy, evidence).toOption.get,
      t,
      from,
      to,
      GraphPolicy,
      evidence,
      props,
      prov(from, to)
    )
  }

  def coauthorEdge(a: String, b: String, workIds: Vector[String]): CoauthorEdge = {
    val (x, y) = if (scholarchain.core.ids.IdOrdering.compare(a, b) < 0) (a, b) else (b, a)
    val years = workIds.map(id => works.find(_.id == id).get.year)
    CoauthorEdge(
      CoauthorEdge.SchemaVersion,
      CoauthorEdgeId.of(x, y, Window.startYear, Window.endYear, GraphPolicy).toOption.get,
      x,
      y,
      Window.startYear,
      Window.endYear,
      GraphPolicy,
      workIds.size.toLong,
      years.min,
      years.max,
      workIds.sorted(scholarchain.core.ids.IdOrdering),
      None,
      prov(x, y)
    )
  }

  lazy val coauthorEdges: Vector[CoauthorEdge] = {
    val pairs = works.flatMap(w =>
      for { i <- w.authors.indices; j <- w.authors.indices if i < j } yield (
        (r(w.authors(i)).id, r(w.authors(j)).id),
        w.id
      )
    )
    pairs.groupBy { case ((a, b), _) => if (a < b) (a, b) else (b, a) }.toVector.sortBy(_._1).map {
      case ((a, b), ws) => coauthorEdge(a, b, ws.map(_._2).distinct)
    }
  }

  def edgeBetween(a: String, b: String): CoauthorEdge =
    coauthorEdges.find(e => Set(e.researcherA, e.researcherB) == Set(r(a).id, r(b).id)).get

  def metricsRow(x: R, weightedDegree: Double): MetricsRow = {
    val pubs = works.count(_.authors.contains(x.key)).toLong
    val coauthors = works.filter(_.authors.contains(x.key)).flatMap(_.authors).filterNot(_ == x.key)
    val m = ResearcherMetrics(
      ResearcherMetrics.SchemaVersion,
      x.id,
      Window.startYear,
      Window.endYear,
      MetricVersion,
      pubs,
      coauthors.distinct.size.toLong,
      coauthors.size.toLong,
      if (pubs == 0) 0.0 else coauthors.size.toDouble / pubs.toDouble,
      works.filter(_.authors.contains(x.key)).map(_.authors.size - 1).maxOption.getOrElse(0).toLong,
      works.filter(_.authors.contains(x.key)).sortBy(_.id).take(1).map(_.id),
      weightedDegree,
      "component-2015-2026-main",
      8L,
      Some(x.community),
      Some("approxBetweenness"),
      Some(0.25),
      Some(1),
      // researcher-metrics-v2 completeness: every work of this world is fully expanded.
      0L,
      Vector.empty,
      0L,
      None,
      true,
      true,
      Provenance.canonical(
        Sources,
        Vector(MetricRecordId.of(
          x.id,
          Window.startYear,
          Window.endYear,
          MetricVersion
        ).toOption.get),
        GraphRunId,
        "spark.metrics",
        "researcher-metrics-v1",
        None
      )
    )
    MetricsRow(m, Some(2L), GraphPolicy)
  }

  /** Spark-style path summaries (exact metrics in the text; rag uses only their edge refs). */
  def pathSummary(pathId: String, keys: Vector[String]): SemanticSummary = {
    val ids = keys.map(k => r(k).id)
    val edges = keys.zip(keys.tail).map { case (a, b) => edgeBetween(a, b).edgeId }
    val text =
      s"Shortest collaboration path in window 2015-2026 between ${ids.head} and ${ids.last}: ${edges.size} hops."
    val hash = scholarchain.core.ids.ContentHash.ofText(text)
    val refs =
      scholarchain.core.ids.IdOrdering.canonicalSet(Vector(pathId, ids.head, ids.last) ++ edges)
    SemanticSummary(
      scholarchain.core.ids.ChunkId.of(
        pathId,
        "semantic-summary-v1",
        "collaboration-path",
        None,
        hash
      ).toOption.get,
      pathId,
      text,
      hash,
      "semantic-summary-v1",
      MetricVersion,
      refs,
      Some(Window),
      GraphRunId,
      Provenance.canonical(
        Sources,
        refs,
        GraphRunId,
        "spark.semantic-summaries",
        "semantic-summaries-v1",
        Some(hash)
      ),
      "collaboration-path"
    )
  }

  val PathAliceToEsther = "path-2015-2026-alice-esther"
  val PathBrunoToCarmen = "path-2015-2026-bruno-carmen"

  lazy val records: GraphRecords = {
    val nodes =
      researchers.map(x => node(GraphNodeType.Researcher, x.id, Map("displayName" -> x.name))) ++
        works.map(w =>
          node(
            GraphNodeType.Work,
            w.id,
            Map("title" -> w.title, "year" -> w.year.toString, "venueId" -> w.venue)
          )
        ) ++
        venues.map { case (id, n) => node(GraphNodeType.Venue, id, Map("name" -> n)) } ++
        institutions.map { case (id, n, c) =>
          node(GraphNodeType.Institution, id, Map("name" -> n, "countryCode" -> c))
        } ++
        topics.map { case (id, n) =>
          node(GraphNodeType.Topic, id, Map("name" -> n, "hasDescription" -> "false"))
        }
    val edges =
      works.flatMap(w =>
        w.authors.map(a =>
          edge(GraphEdgeType.Authored, r(a).id, w.id, Map("year" -> w.year.toString))
        )
      ) ++
        works.flatMap(w => w.topics.map(t => edge(GraphEdgeType.HasTopic, w.id, t, Map.empty))) ++
        works.map(w => edge(GraphEdgeType.PublishedIn, w.id, w.venue, Map.empty)) ++
        researchers.map(x => edge(GraphEdgeType.AffiliatedWith, x.id, x.institution, Map.empty))
    val metrics = researchers.zipWithIndex.map { case (x, i) => metricsRow(x, 10.0 - i) }
    GraphRecords(
      nodes,
      edges,
      coauthorEdges,
      metrics,
      Vector(
        pathSummary(PathAliceToEsther, Vector("alice", "carmen", "esther")),
        pathSummary(PathBrunoToCarmen, Vector("bruno", "alice", "carmen"))
      )
    )
  }

  lazy val inputs: Vector[RenderInput] = GraphRenderInputs.assemble(records).inputs

  /** Every fixture input rendered and prepared under the fixture run. */
  def prepared(run: RagRun = RagFixtures.run): (Vector[PreparedUnit], Vector[UnitReject]) = {
    val all = inputs.map(SemanticUnits.render(run, _))
    (all.collect { case Right(u) => u }, all.collect { case Left(e) => e })
  }
}

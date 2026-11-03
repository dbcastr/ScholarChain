package scholarchain.storage.integration

import java.util.Properties

import scholarchain.core.ids.Hashing
import scholarchain.core.model.TimeWindow
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{CollectingRejectSink, Retrier, StorageError}
import scholarchain.storage.embedding.{EmbeddingFixtures, SemanticRetrieval, TextUnit}
import scholarchain.storage.loaders.VectorFacets
import scholarchain.storage.s3.{ObjectStore, S3Location, SemanticTextDocument, SemanticTextStore}
import scholarchain.storage.vectors.{
  VectorIndexSpec, VectorQueryFilters, VectorReader, VectorRecord, VectorStore, VectorWriter
}

/**
 * Bounds of one ingestion-harness run. `maxVectors` (1..10,000) vectors of `dimension` floats,
 * `putBatchSize` (1..500) per PutVectors, `querySamples` (0..200) timed queries of `topK` (1..100),
 * `textChars` (16..4000) per synthetic text, `maxSeconds` (1..3600) wall-time budget for the
 * writes. Read from `vector-ingestion-harness.properties` (test resources), which also holds the
 * `enabled` switch of the AWS run (false in the repository).
 */
final case class HarnessParams private (
    maxVectors: Int,
    dimension: Int,
    putBatchSize: Int,
    querySamples: Int,
    topK: Int,
    textChars: Int,
    maxSeconds: Int
)

object HarnessParams {
  val MaxVectorsCap = 10000
  val MaxSecondsCap = 3600

  def of(
      maxVectors: Int,
      dimension: Int,
      putBatchSize: Int,
      querySamples: Int,
      topK: Int,
      textChars: Int,
      maxSeconds: Int
  ): Either[String, HarnessParams] =
    if (maxVectors < 1 || maxVectors > MaxVectorsCap)
      Left(s"maxVectors must be within 1..$MaxVectorsCap")
    else if (dimension < 1 || dimension > 4096) Left("dimension must be within 1..4096")
    else if (putBatchSize < 1 || putBatchSize > 500) Left("putBatchSize must be within 1..500")
    else if (querySamples < 0 || querySamples > 200) Left("querySamples must be within 0..200")
    else if (topK < 1 || topK > 100) Left("topK must be within 1..100")
    else if (textChars < 16 || textChars > 4000) Left("textChars must be within 16..4000")
    else if (maxSeconds < 1 || maxSeconds > MaxSecondsCap)
      Left(s"maxSeconds must be within 1..$MaxSecondsCap")
    else Right(HarnessParams(
      maxVectors,
      dimension,
      putBatchSize,
      querySamples,
      topK,
      textChars,
      maxSeconds
    ))

  /** (enabled, params) from the properties; every key is required. */
  def fromProperties(p: Properties): Either[String, (Boolean, HarnessParams)] = {
    def int(k: String): Either[String, Int] =
      Option(p.getProperty(k)).flatMap(_.trim.toIntOption).toRight(s"$k missing or not an integer")
    for {
      enabled <- Option(p.getProperty("enabled")).map(_.trim) match {
        case Some("true") => Right(true)
        case Some("false") => Right(false)
        case _ => Left("enabled must be true or false")
      }
      mv <- int("maxVectors")
      d <- int("dimension")
      b <- int("putBatchSize")
      q <- int("querySamples")
      k <- int("topK")
      t <- int("textChars")
      s <- int("maxSeconds")
      params <- of(mv, d, b, q, k, t, s)
    } yield (enabled, params)
  }

  def load(resource: String): Either[String, (Boolean, HarnessParams)] =
    Option(getClass.getResourceAsStream(resource)).toRight(s"$resource not found").flatMap { in =>
      try {
        val p = new Properties
        p.load(in)
        fromProperties(p)
      } finally in.close()
    }
}

final case class HarnessResult(
    written: Int,
    rejected: Int,
    objectsCreated: Int,
    putRequests: Int,
    writeMillis: Double,
    vectorsPerSecond: Double,
    rerunUnchanged: Int,
    queryLatenciesMs: Vector[Double],
    textsResolved: Int,
    stoppedEarly: Boolean
) {
  def latencyPercentile(p: Double): Double =
    if (queryLatenciesMs.isEmpty) 0.0
    else {
      val s = queryLatenciesMs.sorted
      s(math.min(s.size - 1, math.ceil(p * s.size).toInt - 1).max(0))
    }
}

/**
 * Bounded vector ingestion through the production write path (SemanticTextStore -> VectorWriter ->
 * VectorReader -> SemanticRetrieval), with synthetic, deterministic text units and embeddings (no
 * model calls). Everything it writes is run-scoped and recorded in [[CreatedResources]] before the
 * write: text objects under `semantic-context/<scope>/<index>/run=<runId>/<chunkId>.json` in
 * `textBucket`, and vectors under recorded keys in the `it-*` index. [[cleanup]] deletes exactly
 * those.
 */
object VectorIngestionHarness {

  def unitOf(scope: String, i: Int, textChars: Int): TextUnit = {
    val entity = s"sc-researcher:er-v1:${Hashing.sha256Hex(s"$scope/$i".getBytes("UTF-8"))}"
    val base = s"$scope synthetic researcher profile $i about collaboration topic ${i % 97}. "
    val text = (base * (textChars / base.length + 1)).take(textChars)
    TextUnit
      .of(
        entity,
        "researcher-profile",
        "harness-template-v1",
        StorageFixtures.MetricVersion,
        None,
        text,
        Vector(entity),
        Some(TimeWindow(2015, 2026)),
        None,
        StorageFixtures.prov("storage.ingestion-harness", "harness-template-v1", Vector(entity))
      )
      .fold(e => throw new IllegalStateException(e.mkString("; ")), identity)
  }

  def run(
      objects: ObjectStore,
      vectors: VectorStore,
      textBucket: String,
      vectorBucket: String,
      spec: VectorIndexSpec,
      scope: String,
      params: HarnessParams,
      created: CreatedResources,
      retrier: Retrier,
      modelVersion: String,
      nanoTime: () => Long
  ): Either[String, HarnessResult] =
    if (spec.dimension != params.dimension)
      Left(s"index dimension ${spec.dimension} != harness dimension ${params.dimension}")
    else {
      val texts = new SemanticTextStore(
        objects,
        textBucket,
        (index, run, chunk) =>
          Right(S3Location(textBucket, s"semantic-context/$scope/$index/run=$run/$chunk.json"))
      )
      val rejects = new CollectingRejectSink
      val writer = new VectorWriter(
        vectors,
        vectorBucket,
        spec,
        retrier,
        rejects,
        params.putBatchSize,
        4L * 1024 * 1024
      )
      val deadline = nanoTime() + params.maxSeconds * 1000000000L
      var written, objectsCreated, puts = 0
      var writeNanos = 0L
      var stopped = false
      var failure: Option[String] = None
      val units = (0 until params.maxVectors).iterator.map(unitOf(scope, _, params.textChars))
      units.grouped(params.putBatchSize).foreach { batch =>
        if (!stopped && failure.isEmpty) {
          if (nanoTime() > deadline) stopped = true
          else {
            val records = batch.flatMap { u =>
              val doc = SemanticTextDocument.of(spec.indexName, u)
              texts.location(spec.indexName, u.runId, u.chunkId).flatMap { loc =>
                created.recordObject(loc)
                texts.put(doc)
              } match {
                case Left(e) => failure = Some(s"text ${u.chunkId}: $e"); None
                case Right((loc, _)) =>
                  objectsCreated += 1
                  created.recordVector(vectorBucket, spec.indexName, u.chunkId)
                  Some(VectorRecord(
                    u.chunkId,
                    EmbeddingFixtures.hashVector(u.text, params.dimension),
                    VectorFacets.metadata(u, modelVersion, loc.uri)
                  ))
              }
            }.toVector
            val t0 = nanoTime()
            writer.write(records) match {
              case Left(e) => failure = Some(s"write: $e")
              case Right(r) =>
                written += r.written
                puts += r.putRequests
            }
            writeNanos += nanoTime() - t0
          }
        }
      }
      failure.toLeft(()).flatMap { _ =>
        // Idempotency: the first batch again writes nothing.
        val first = (0 until math.min(params.putBatchSize, written)).toVector.map { i =>
          val u = unitOf(scope, i, params.textChars)
          val loc = texts.location(spec.indexName, u.runId, u.chunkId).toOption.get
          VectorRecord(
            u.chunkId,
            EmbeddingFixtures.hashVector(u.text, params.dimension),
            VectorFacets.metadata(u, modelVersion, loc.uri)
          )
        }
        val rerun =
          if (first.isEmpty) Right(0) else writer.write(first).map(_.unchanged).left.map(_.toString)
        rerun.flatMap { unchanged =>
          val retrieval =
            new SemanticRetrieval(new VectorReader(vectors, vectorBucket, params.topK), texts)
          val step = math.max(1, written / math.max(1, params.querySamples))
          val samples = (0 until math.min(params.querySamples, written)).map(_ * step).toVector
          val timed = samples.map { i =>
            val u = unitOf(scope, i, params.textChars)
            val t0 = nanoTime()
            val res = retrieval.search(
              spec,
              EmbeddingFixtures.hashVector(u.text, params.dimension),
              params.topK,
              VectorQueryFilters.none
            )
            val ms = (nanoTime() - t0) / 1e6
            (
              ms,
              res.exists(r =>
                r.hits.headOption.exists(h => h.key == u.chunkId && h.document.text == u.text)
              ),
              res
            )
          }
          timed.collectFirst { case (_, _, Left(e)) => e } match {
            case Some(e) => Left(s"query: $e")
            case None =>
              val writeMs = writeNanos / 1e6
              Right(HarnessResult(
                written,
                rejects.count,
                objectsCreated,
                puts,
                writeMs,
                if (writeMs <= 0) 0.0 else written / (writeMs / 1000.0),
                unchanged,
                timed.map(_._1),
                timed.count(_._2),
                stopped
              ))
          }
        }
      }
    }

  /** Deletes exactly the recorded objects and vectors; returns (objects, vectors, failures). */
  def cleanup(c: ScopedCleanup, created: CreatedResources): (Int, Int, Vector[String]) = {
    val failures = Vector.newBuilder[String]
    var objs, vecs = 0
    created.objects.groupBy(_.bucket).foreach { case (bucket, locs) =>
      locs.grouped(1000).foreach { group =>
        c.deleteObjects(created, bucket, group.map(_.key)) match {
          case Right(n) => objs += n
          case Left(e) => failures += e.toString
        }
      }
    }
    created.vectors.groupBy(v => (v._1, v._2)).foreach { case ((b, i), vs) =>
      vs.map(_._3).grouped(100).foreach { keys =>
        c.deleteVectors(created, b, i, keys) match {
          case Right(()) => vecs += keys.size
          case Left(e) => failures += e.toString
        }
      }
    }
    (objs, vecs, failures.result())
  }

  /** The fake counterpart of [[SdkScopedCleanup]], with the same refusal rules. */
  final class InMemoryScopedCleanup(
      objects: scholarchain.storage.s3.InMemoryObjectStore,
      vectors: scholarchain.storage.vectors.InMemoryVectorStore
  ) extends ScopedCleanup {
    private def refuse(m: String) = Left(StorageError.Invalid(s"cleanup refused: $m"))
    def deleteObject(created: CreatedResources, location: S3Location): Either[StorageError, Unit] =
      deleteObjects(created, location.bucket, Vector(location.key)).map(_ => ())
    def deleteObjects(
        created: CreatedResources,
        bucket: String,
        keys: Vector[String]
    ): Either[StorageError, Int] = {
      val recorded = created.objects.toSet
      if (keys.exists(k => !recorded.contains(S3Location(bucket, k)) || !created.inScope(k)))
        refuse("an object was not written by this run")
      else Right(keys.count(k => objects.deleteForTest(S3Location(bucket, k))))
    }
    def deleteArtifactItem(created: CreatedResources, artifactName: String, version: String) =
      refuse("the harness writes no DynamoDB items")
    def deleteVectors(
        created: CreatedResources,
        bucket: String,
        index: String,
        keys: Vector[String]
    ): Either[StorageError, Unit] = {
      val recorded = created.vectors.toSet
      if (!index.startsWith("it-")) refuse(s"index $index is not an integration index")
      else if (keys.exists(k => !recorded.contains((bucket, index, k))))
        refuse("a key was not written by this run")
      else vectors.deleteVectors(bucket, index, keys)
    }
  }
}

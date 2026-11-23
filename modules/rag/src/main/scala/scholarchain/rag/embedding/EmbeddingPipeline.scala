package scholarchain.rag.embedding

import java.util.concurrent.{Callable, Executors, Future, TimeUnit}

import scala.jdk.CollectionConverters.*

import scholarchain.core.config.ScholarChainConfig
import scholarchain.core.ids.IdOrdering
import scholarchain.rag.units.{PreparedUnit, UnitReject}
import scholarchain.storage.StorageComponents
import scholarchain.storage.common.{
  Clock, CollectingRejectSink, RejectCode, RejectSink, RejectedRecord, StorageError
}
import scholarchain.storage.embedding.{
  EmbedFailure,
  EmbeddingInput,
  EnqueueReport,
  TextEmbedder,
  TextUnit,
  UnitKey,
  UnitState,
  WorkerReport
}
import scholarchain.storage.loaders.{EmbeddedUnit, VectorLoadReport}
import scholarchain.storage.queue.MessageQueue
import scholarchain.storage.vectors.{VectorIndexCatalog, VectorIndexSpec}

/**
 * Bounds of one direct embedding session, all from configuration:
 *   - `maxUnits`: `embeddingQueue.maxEnqueuePerRun` (the same per-run unit budget as the queued
 *     path); a larger input is refused whole, never partially embedded;
 *   - `maxEmbedCalls`: `embeddingWorker.maxMessages` (model calls of one session, retries
 *     included);
 *   - `maxDurationMs`: `embeddingWorker.maxDurationMs` (no new model call starts after it);
 *   - `concurrency`: `embeddingWorker.concurrency` (parallel model calls);
 *   - `loadBatch`: units per storage vector load or refresh, the smaller of
 *     `storageRuntime.load.maxRecords` and `maxUnits`. A session never holds more than `maxUnits`
 *     units, so a larger value could not change the batching; the minimum makes that explicit, and
 *     raising `maxRecords` for the loaders (Phase 15, 1,000,000) leaves this path unchanged.
 * Transient model failures are retried under `storageRuntime.retry` (storage's retrier).
 */
final case class DirectEmbeddingBounds(
    maxUnits: Int,
    maxEmbedCalls: Int,
    maxDurationMs: Long,
    concurrency: Int,
    loadBatch: Int
)

object DirectEmbeddingBounds {
  def fromConfig(c: ScholarChainConfig): DirectEmbeddingBounds =
    DirectEmbeddingBounds(
      c.embeddingQueue.maxEnqueuePerRun,
      c.embeddingWorker.maxMessages,
      c.embeddingWorker.maxDurationMs,
      c.embeddingWorker.concurrency,
      math.min(c.storageRuntime.loadMaxRecords, c.embeddingQueue.maxEnqueuePerRun)
    )
}

/** Units per vector index after a session. */
final case class IndexCounts(
    indexName: String,
    submitted: Int,
    skippedUnchanged: Int,
    metadataRefreshed: Int,
    embedded: Int,
    written: Int
)

/**
 * What one direct session did. Every submitted unit ends in exactly one bucket: rejected (with a
 * code, also written to the storage reject sink), collapsed duplicate, skipped unchanged (the key
 * already holds this text under this model: no model call; storage's `refresh` brought its
 * run-scoped metadata to this run, and `metadataRefreshed` counts the keys whose metadata changed),
 * failed (permanent model refusal, or transient after retries), deferred (session bound reached; a
 * rerun resumes it, because skip-unchanged makes reruns idempotent), or embedded and handed to
 * storage's vector loader (whose report says written, unchanged, refreshed or rejected per key).
 */
final case class DirectEmbeddingReport(
    submitted: Int,
    rejected: Vector[UnitReject],
    duplicatesCollapsed: Int,
    skippedUnchanged: Int,
    metadataRefreshed: Int,
    embedCalls: Int,
    embedded: Int,
    permanentFailures: Int,
    transientFailures: Int,
    deferred: Int,
    stoppedBy: String,
    loadReports: Vector[VectorLoadReport],
    refreshReports: Vector[VectorLoadReport],
    perIndex: Vector[IndexCounts],
    elapsedMs: Long
) {
  def written: Int = loadReports.map(_.perIndex.values.map(_.written).sum).sum
}

/** What one queued session did: rag-side rejects, storage's enqueue report and worker report. */
final case class QueuedEmbeddingReport(
    rejected: Vector[UnitReject],
    enqueue: Option[EnqueueReport],
    worker: Option[WorkerReport]
)

/**
 * The rag embedding pipeline: prepared text units (rendered, chunked, or checked external units) ->
 * routing to their vector index -> duplicate collapse -> index-to-model binding -> storage's
 * skip-unchanged check -> bounded, parallel model calls -> storage. rag reaches the stores only
 * through storage's ports:
 *
 *   - direct path ([[runDirect]]) over a [[DirectStorage]] (the deployment's storage unless the
 *     caller passes another composition):
 *     1. `binder.bind` of every index the session uses, before any model call; a binding CONFLICT
 *        (the index is bound to another model) refuses the whole session with zero model calls;
 *     2. `indexState.check` (skip-unchanged by text hash and model version);
 *     3. units the index already holds unchanged go to `loader.refresh`: no embedding, and their
 *        run-scoped metadata (run ID, community, window, facets, text pointer) is brought to this
 *        run, so filters on run-scoped facets see the current run;
 *     4. absent units go to the injected [[TextEmbedder]] (bounded, parallel, retried);
 *     5. `loader.load` (texts to ordinary S3, vectors with compact metadata and the text pointer to
 *        S3 Vectors);
 *   - queued path ([[enqueue]], [[work]]): `embeddingEnqueuer(queue, rejects).enqueue` (validation,
 *     binding, skip-unchanged and refresh, text to S3, SQS messages) and
 *     `embeddingWorker(queue, rejects).run(embedder)` (queue verification first; bounded by
 *     `embeddingQueue` and `embeddingWorker`).
 *
 * Before any model call the embedder is checked against the configured model version and the index
 * dimension ([[EmbeddingModelVersion.checkStartup]]).
 */
final class EmbeddingPipeline(
    storage: StorageComponents,
    expectedVersion: EmbeddingModelVersion,
    clock: Clock,
    direct: DirectStorage
) {
  def this(storage: StorageComponents, expectedVersion: EmbeddingModelVersion, clock: Clock) =
    this(storage, expectedVersion, clock, DirectStorage.of(storage))

  val Target = "rag-embedding"

  private def toRecord(r: UnitReject, runId: String): RejectedRecord =
    RejectedRecord.of(
      Target,
      "semantic-units",
      r.key,
      Vector(r.code),
      r.reasons.mkString("; "),
      Some(runId),
      None
    )

  /** Contract, run and index checks shared by both paths; returns the routed units. */
  private def admit(
      runId: String,
      units: Vector[PreparedUnit],
      rejects: RejectSink,
      catalog: VectorIndexCatalog
  ): (Vector[(PreparedUnit, VectorIndexSpec)], Vector[UnitReject], Int) = {
    val rejected = Vector.newBuilder[UnitReject]
    def refuse(p: PreparedUnit, code: String, reason: String): Unit = {
      val r = UnitReject(p.unit.chunkId, code, Vector(reason))
      rejected += r
      rejects.reject(toRecord(r, runId))
    }
    val routed = units.flatMap { p =>
      val errs = TextUnit.validate(p.unit)
      if (errs.nonEmpty) {
        refuse(
          p,
          if (errs.exists(_.startsWith("provenance"))) RejectCode.MissingProvenance
          else RejectCode.ContractViolation,
          errs.mkString("; ")
        )
        None
      } else if (p.unit.runId != runId) {
        refuse(p, RejectCode.RunMismatch, s"unit of run ${p.unit.runId}")
        None
      } else
        catalog.indexFor(p.unit.documentType) match {
          case None =>
            refuse(p, RejectCode.ContractViolation, s"no index stores ${p.unit.documentType}")
            None
          case Some(spec) => Some(p -> spec)
        }
    }
    // Identical units collapse; different units under one chunk ID cannot exist (the ID hashes
    // the text), but a unit equal in text with different provenance or refs is a conflict.
    val byKey = routed.groupBy(_._1.unit.chunkId)
    val conflicting =
      byKey.collect { case (k, ps) if ps.map(_._1.unit).distinct.size > 1 => k }.toSet
    routed.filter(p => conflicting.contains(p._1.unit.chunkId)).foreach { case (p, _) =>
      refuse(p, RejectCode.ConflictingDuplicate, "same chunk ID with different unit fields")
    }
    val kept = byKey.toVector
      .filterNot(kv => conflicting.contains(kv._1))
      .map(_._2.head)
      .sortBy(_._1.unit.chunkId)(IdOrdering)
    val collapsed = routed.size - kept.size -
      routed.count(p => conflicting.contains(p._1.unit.chunkId))
    (kept, rejected.result(), collapsed)
  }

  private def checkEmbedder(
      embedder: TextEmbedder,
      catalog: VectorIndexCatalog
  ): Either[StorageError, Unit] =
    EmbeddingModelVersion
      .checkStartup(expectedVersion, embedder, storage.config.s3Vectors, catalog)
      .left
      .map(StorageError.Invalid(_))

  /** Storage calls in batches of `loadBatch`, stopping at the first error of a whole call. */
  private def batched[A](items: Vector[A], loadBatch: Int)(
      f: Vector[A] => Either[StorageError, VectorLoadReport]
  ): Either[StorageError, Vector[VectorLoadReport]] =
    items
      .grouped(math.max(1, loadBatch))
      .toVector
      .foldLeft[Either[StorageError, Vector[VectorLoadReport]]](Right(Vector.empty)) {
        case (acc, batch) => acc.flatMap(rs => f(batch).map(rs :+ _))
      }

  /**
   * Binds every index in `specs` (index-name order) to `modelVersion`; stops at the first error.
   */
  private def bindAll(
      specs: Vector[VectorIndexSpec],
      modelVersion: String,
      runId: String
  ): Either[StorageError, Unit] =
    specs.foldLeft[Either[StorageError, Unit]](Right(())) { (acc, spec) =>
      acc.flatMap(_ => direct.binder.bind(spec, modelVersion, runId).map(_ => ()))
    }

  /** Skip-unchanged state of every kept unit, one storage check per index. */
  private def states(
      specs: Vector[VectorIndexSpec],
      kept: Vector[(PreparedUnit, VectorIndexSpec)],
      modelVersion: String
  ): Either[StorageError, Map[String, UnitState]] =
    specs.foldLeft[Either[StorageError, Map[String, UnitState]]](Right(Map.empty)) {
      (acc, spec) =>
        acc.flatMap(m =>
          direct.indexState
            .check(
              spec,
              kept.collect {
                case (p, s) if s == spec => UnitKey(p.unit.chunkId, p.unit.textHash, modelVersion)
              }
            )
            .map(m ++ _)
        )
    }

  /**
   * One direct session: binds every index it uses to the embedder's model, refreshes the units the
   * index already holds, embeds the units it does not hold yet and loads them. Left only for
   * failures that concern the whole session (startup check, oversize input, binding conflict,
   * storage access); a Left from the startup check or the binding step comes before any model call
   * and any vector or text write.
   */
  def runDirect(
      runId: String,
      units: Vector[PreparedUnit],
      embedder: TextEmbedder,
      bounds: DirectEmbeddingBounds,
      rejects: RejectSink
  ): Either[StorageError, DirectEmbeddingReport] = {
    val start = clock.nowMillis()
    val catalog = direct.catalog
    val model = embedder.modelVersion
    if (units.size > bounds.maxUnits)
      Left(StorageError.LimitExceeded(
        s"${units.size} units exceed the per-run budget ${bounds.maxUnits}"
      ))
    else
      checkEmbedder(embedder, catalog).flatMap { _ =>
        val (kept, rejected0, collapsed) = admit(runId, units, rejects, catalog)
        val rejected = Vector.newBuilder[UnitReject] ++= rejected0
        def reject(r: UnitReject): Unit = {
          rejected += r
          rejects.reject(toRecord(r, runId))
        }
        val specs = kept.map(_._2).distinct.sortBy(_.indexName)(IdOrdering)
        bindAll(specs, model, runId).flatMap(_ => states(specs, kept, model)).flatMap { state =>
          val absent = kept.filter(p =>
            !state.contains(p._1.unit.chunkId) ||
              state.get(p._1.unit.chunkId).contains(UnitState.Absent)
          )
          val unchanged =
            kept.filter(p => state.get(p._1.unit.chunkId).contains(UnitState.Unchanged))
          kept.foreach { case (p, _) =>
            state.get(p.unit.chunkId) match {
              case Some(UnitState.Conflict(detail)) =>
                reject(UnitReject(p.unit.chunkId, RejectCode.ExistingConflict, Vector(detail)))
              case _ => ()
            }
          }
          // Unchanged units: no model call; storage refreshes their run-scoped metadata. A vector
          // that vanished since the check (VECTOR_MISSING) is embedded like an absent unit.
          val refreshSink = new CollectingRejectSink
          batched(unchanged.map(_._1.unit), bounds.loadBatch)(batch =>
            direct.loader(refreshSink).refresh(runId, model, batch)
          ).flatMap { refreshReports =>
            val unchangedIds = unchanged.map(_._1.unit.chunkId).toSet
            val (vanished, refreshRejects) = refreshSink.all.partition(r =>
              r.codes == Vector(RejectCode.VectorMissing) && unchangedIds.contains(r.recordKey)
            )
            refreshRejects.foreach { r =>
              rejects.reject(r)
              rejected += UnitReject(r.recordKey, r.codes.mkString(","), Vector(r.detail))
            }
            val vanishedIds = vanished.map(_.recordKey).toSet
            val outcome = embedAll(
              absent ++ unchanged.filter(p => vanishedIds.contains(p._1.unit.chunkId)),
              embedder,
              bounds,
              start
            )
            outcome.failures.foreach { case (p, f) =>
              val code = f match {
                case _: EmbedFailure.Permanent => RejectCode.EmbedRejected
                case _: EmbedFailure.Transient => RejectCode.RetriesExhausted
              }
              reject(UnitReject(p.unit.chunkId, code, Vector(f.message)))
            }
            val embedded = outcome.embedded.sortBy(_.unit.chunkId)(IdOrdering)
            batched(embedded, bounds.loadBatch)(batch =>
              direct.loader(rejects).load(runId, batch)
            ).map { reports =>
              val specOf = kept.map { case (p, s) => p.unit.chunkId -> s }.toMap
              val skipped = unchanged.filterNot(p => vanishedIds.contains(p._1.unit.chunkId))
              val perIndex = catalog.indexes.map { spec =>
                val name = spec.indexName
                IndexCounts(
                  name,
                  kept.count(_._2.indexName == name),
                  skipped.count(_._2.indexName == name),
                  refreshReports.flatMap(_.perIndex.get(name)).map(_.metadataRefreshed).sum,
                  embedded.count(e => specOf.get(e.unit.chunkId).exists(_.indexName == name)),
                  reports.flatMap(_.perIndex.get(name)).map(_.written).sum
                )
              }
              DirectEmbeddingReport(
                units.size,
                rejected.result(),
                collapsed,
                skipped.size,
                perIndex.map(_.metadataRefreshed).sum,
                outcome.calls,
                embedded.size,
                outcome.failures.count(_._2.isInstanceOf[EmbedFailure.Permanent]),
                outcome.failures.count(_._2.isInstanceOf[EmbedFailure.Transient]),
                outcome.deferred,
                outcome.stoppedBy,
                reports,
                refreshReports,
                perIndex,
                clock.nowMillis() - start
              )
            }
          }
        }
      }
  }

  private final case class EmbedOutcome(
      embedded: Vector[EmbeddedUnit],
      failures: Vector[(PreparedUnit, EmbedFailure)],
      calls: Int,
      deferred: Int,
      stoppedBy: String
  )

  /**
   * Embeds with at most `concurrency` parallel calls. A unit starts only while the call budget and
   * the session duration allow; every call (first attempt and retries) counts against the budget.
   * Transient failures are retried by storage's retrier (`storageRuntime.retry`).
   */
  private def embedAll(
      work: Vector[(PreparedUnit, VectorIndexSpec)],
      embedder: TextEmbedder,
      bounds: DirectEmbeddingBounds,
      start: Long
  ): EmbedOutcome =
    if (work.isEmpty) EmbedOutcome(Vector.empty, Vector.empty, 0, 0, "completed")
    else {
      val calls = new java.util.concurrent.atomic.AtomicInteger(0)
      val stop = new java.util.concurrent.atomic.AtomicReference[String]("completed")
      def budgetLeft(): Boolean = {
        if (calls.get() >= bounds.maxEmbedCalls) {
          stop.compareAndSet("completed", "max-embed-calls"); false
        } else if (clock.nowMillis() - start >= bounds.maxDurationMs) {
          stop.compareAndSet("completed", "max-duration"); false
        } else true
      }
      val pool = Executors.newFixedThreadPool(math.max(1, math.min(bounds.concurrency, work.size)))
      try {
        val tasks = work.map { case (p, spec) =>
          new Callable[Option[Either[(PreparedUnit, EmbedFailure), EmbeddedUnit]]] {
            def call(): Option[Either[(PreparedUnit, EmbedFailure), EmbeddedUnit]] =
              if (!budgetLeft()) None
              else {
                val input = EmbeddingInput(
                  p.unit.chunkId,
                  spec.indexName,
                  p.unit.documentType,
                  p.unit.text,
                  p.unit.textHash
                )
                var last: Option[EmbedFailure] = None
                val outcome = direct.retrier.run { _ =>
                  if (calls.getAndIncrement() >= bounds.maxEmbedCalls) {
                    calls.decrementAndGet()
                    Left(StorageError.LimitExceeded("embed call budget"))
                  } else
                    embedder.embed(input) match {
                      case Right(v) => Right(v)
                      case Left(f: EmbedFailure.Transient) =>
                        last = Some(f); Left(StorageError.Transient(f.message))
                      case Left(f: EmbedFailure.Permanent) =>
                        last = Some(f); Left(StorageError.Invalid(f.message))
                    }
                }
                outcome.result match {
                  case Right(v)
                      if v.size == embedder.dimension && v.forall(f => !f.isNaN && !f.isInfinite) =>
                    Some(Right(EmbeddedUnit(p.unit, v, embedder.modelVersion)))
                  case Right(v) =>
                    Some(Left(p -> EmbedFailure.Permanent(
                      s"embedder returned ${v.size} components or a non-finite value"
                    )))
                  case Left(_: StorageError.LimitExceeded) if last.isEmpty => None
                  case Left(e) => Some(Left(p -> last.getOrElse(EmbedFailure.Transient(e.message))))
                }
              }
          }
        }
        val futures: Vector[Future[Option[Either[(PreparedUnit, EmbedFailure), EmbeddedUnit]]]] =
          pool.invokeAll(tasks.asJava).asScala.toVector
        val results = futures.map(_.get())
        EmbedOutcome(
          results.collect { case Some(Right(e)) => e },
          results.collect { case Some(Left(f)) => f },
          calls.get(),
          results.count(_.isEmpty),
          stop.get()
        )
      } finally {
        pool.shutdownNow()
        pool.awaitTermination(10, TimeUnit.SECONDS)
        ()
      }
    }

  /** Queued path, step 1: checked units to storage's enqueuer (text to S3, work to the queue). */
  def enqueue(
      runId: String,
      units: Vector[PreparedUnit],
      queue: MessageQueue,
      rejects: RejectSink
  ): Either[StorageError, QueuedEmbeddingReport] = {
    val (kept, rejected, _) = admit(runId, units, rejects, storage.vectorCatalog)
    storage
      .embeddingEnqueuer(queue, rejects)
      .enqueue(runId, expectedVersion.label, kept.map(_._1.unit))
      .map(r => QueuedEmbeddingReport(rejected, Some(r), None))
  }

  /** Queued path, step 2: one bounded storage worker session with the checked embedder. */
  def work(
      queue: MessageQueue,
      embedder: TextEmbedder,
      rejects: RejectSink
  ): Either[StorageError, QueuedEmbeddingReport] =
    checkEmbedder(embedder, storage.vectorCatalog).flatMap(_ =>
      storage.embeddingWorker(queue, rejects).run(embedder).map(w =>
        QueuedEmbeddingReport(Vector.empty, None, Some(w))
      )
    )
}

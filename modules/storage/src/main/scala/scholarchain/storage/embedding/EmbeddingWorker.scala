package scholarchain.storage.embedding

import java.util.concurrent.{Callable, Executors, TimeUnit}

import scala.jdk.CollectionConverters.*

import scholarchain.core.ids.Hashing
import scholarchain.storage.common.{
  Clock, RejectCode, RejectSink, RejectedRecord, Retrier, StorageError
}
import scholarchain.storage.dynamodb.{
  DeadLetterRoute,
  EmbeddingAttempt,
  EmbeddingDeadLetter,
  EmbeddingDone,
  EmbeddingLedgerRepository,
  EmbeddingOutcome
}
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.loaders.VectorFacets
import scholarchain.storage.queue.{MessageQueue, OutgoingMessage, ReceivedMessage}
import scholarchain.storage.s3.{SemanticTextDocument, SemanticTextStore}
import scholarchain.storage.vectors.{
  KeyOutcome,
  VectorIndexCatalog,
  VectorIndexSpec,
  VectorRecord,
  VectorWriter
}

/** What the embedder sees of one unit: its text and identity, never instructions. */
final case class EmbeddingInput(
    chunkId: String,
    indexName: String,
    documentType: String,
    text: String,
    textHash: String
)

/** Why an embedding call failed. */
sealed abstract class EmbedFailure extends Product with Serializable {
  def message: String
}
object EmbedFailure {

  /** Throttling, timeouts, 5xx: the message is left on the queue and retried. */
  final case class Transient(message: String) extends EmbedFailure

  /**
   * The model refuses this input (too long, filtered): the message goes to the dead-letter queue.
   */
  final case class Permanent(message: String) extends EmbedFailure
}

/**
 * The embedding port the worker calls, defined in storage so rag-engineer can plug in its Bedrock
 * embedder without storage importing rag. `modelVersion` is recorded in every vector's metadata and
 * must equal the work message's model version; `dimension` must equal the index dimension (checked
 * before the first receive); every returned vector must have exactly `dimension` finite components
 * (checked again before writing). `embed` must be safe to call from `concurrency` threads.
 */
trait TextEmbedder {
  def modelVersion: String
  def dimension: Int
  def embed(input: EmbeddingInput): Either[EmbedFailure, Vector[Float]]
}

object TextEmbedder {

  /** An embedder from a function (tests, and simple adapters). */
  def of(version: String, dims: Int)(
      f: EmbeddingInput => Either[EmbedFailure, Vector[Float]]
  ): TextEmbedder =
    new TextEmbedder {
      def modelVersion: String = version
      def dimension: Int = dims
      def embed(input: EmbeddingInput): Either[EmbedFailure, Vector[Float]] = f(input)
    }
}

/**
 * Counts of one worker session. `unchanged`: the key already held this text, model and metadata;
 * `metadataRefreshed`: the key held this text and model with another run's metadata, which was
 * brought to the message's run without embedding.
 */
final case class WorkerReport(
    received: Int,
    receiveRequests: Int,
    written: Int,
    unchanged: Int,
    metadataRefreshed: Int,
    duplicates: Int,
    retriedLater: Int,
    deadLetteredMoved: Int,
    deadLetteredRedrive: Int,
    embedCalls: Int,
    deleted: Int,
    deleteFailures: Int,
    facetTruncations: Int,
    stoppedBy: String,
    elapsedMs: Long
)

/**
 * The embedding worker loop: receive -> load the text through the message's S3 pointer -> skip if
 * unchanged -> call the injected embedder -> write the vector -> record completion -> delete the
 * message. Failures leave the message for SQS to redeliver, and SQS redrives it to the dead-letter
 * queue after `maxReceiveCount` receives.
 *
 * Startup (every [[run]], before the first receive): the embedder's model version and dimension are
 * checked against the catalog, and the queues are verified against the configuration
 * ([[EmbeddingQueueVerification]]: the source queue's redrive policy names the configured
 * dead-letter queue with the configured `maxReceiveCount`, and the dead-letter queue retains
 * messages longer). A mismatch returns Left before any message is received, so the redrive that the
 * EMB#DLQ REDRIVE records rely on is known to exist.
 *
 * Per message:
 *   - malformed body, model version other than the embedder's, document type not stored in the
 *     named index, text object missing or not matching the message (chunk, index, run, hash), key
 *     held under another model, embedder refusal, wrong dimension, or a vector the writer rejects
 *     permanently: dead-lettered at once (sent to the DLQ, recorded as EMB#DLQ MOVED, deleted);
 *   - transient failures (throttling, timeouts, 5xx of S3, S3 Vectors, DynamoDB or the embedder):
 *     an EMB#ATTEMPT record, the message is not deleted; on its last allowed receive the attempt is
 *     also recorded as EMB#DLQ REDRIVE (SQS moves it on the next receive);
 *   - a unit already finished (EMB#DONE, from a duplicate delivery or an earlier worker): not
 *     embedded again, only its message is deleted;
 *   - a key already stored with the same text hash and model (for example written by another run
 *     while this message waited): not embedded again; the stored vector's metadata is brought to
 *     the message's run from the run's text document, reusing the stored vector data (EMB#DONE
 *     UNCHANGED or METADATA_REFRESHED), then the message is deleted;
 *   - success: EMB#DONE, then delete with the latest receipt handle (a delete that fails only means
 *     a redelivery that the EMB#DONE check absorbs).
 * Works of one batch that share a vector key (the same unit enqueued by two runs) are processed in
 * successive rounds, one work per key per round, so the later one refreshes the metadata of the
 * vector the earlier one wrote instead of colliding with it in one write.
 *
 * Bounds: at most `maxMessages` received and `maxDurationMs` of receiving per session (checked
 * before every receive), at most `receiveBatchSize` messages per receive, at most `concurrency`
 * embedding calls in parallel. A session stops early when a receive returns nothing (queue drained)
 * or on an error that concerns the whole worker (access denied, missing index, model binding
 * conflict), which is returned as Left after the messages of that batch were left for redelivery.
 */
final class EmbeddingWorker(
    queue: MessageQueue,
    bounds: EmbeddingQueueBounds,
    workerBounds: EmbeddingWorkerBounds,
    texts: SemanticTextStore,
    catalog: VectorIndexCatalog,
    indexState: EmbeddingIndexState,
    binder: VectorIndexBinder,
    writerFor: VectorIndexSpec => VectorWriter,
    ledger: EmbeddingLedgerRepository,
    retrier: Retrier,
    clock: Clock,
    rejects: RejectSink
) {
  val Target = "embedding-worker"

  private final class Counters {
    var received, receiveRequests, written, unchanged, refreshed, duplicates, retried = 0
    var moved, redrive, embedCalls, deleted, deleteFailures, truncations = 0
    val toDelete = scala.collection.mutable.ArrayBuffer.empty[ReceivedMessage]
    val finished = scala.collection.mutable.Set.empty[String]
  }

  /** A received message with its decoded work and, once loaded, its text document. */
  private final case class Work(
      msg: ReceivedMessage,
      work: EmbeddingWorkMessage,
      spec: VectorIndexSpec
  )

  def run(embedder: TextEmbedder): Either[StorageError, WorkerReport] = {
    val specs = catalog.indexes
    if (!ModelVersions.isValid(embedder.modelVersion))
      Left(StorageError.Invalid(s"embedder model version '${embedder.modelVersion}' is malformed"))
    else
      specs.find(_.dimension != embedder.dimension) match {
        case Some(s) =>
          Left(StorageError.Invalid(
            s"embedder dimension ${embedder.dimension} != index ${s.indexName} dimension ${s.dimension}"
          ))
        case None =>
          // The queues must match the configuration before the first receive (retried like any
          // other call; a mismatch is a CONFLICT and nothing is received).
          retrier.run(_ => EmbeddingQueueVerification.verify(queue, bounds)).result.flatMap { _ =>
            val pool = Executors.newFixedThreadPool(workerBounds.concurrency)
            try loop(embedder, pool)
            finally {
              pool.shutdownNow()
              pool.awaitTermination(10, TimeUnit.SECONDS)
              ()
            }
          }
      }
  }

  private def loop(
      embedder: TextEmbedder,
      pool: java.util.concurrent.ExecutorService
  ): Either[StorageError, WorkerReport] = {
    val c = new Counters
    val start = clock.nowMillis()
    var stoppedBy = ""
    var fatal: Option[StorageError] = None
    while (stoppedBy.isEmpty) {
      val elapsed = clock.nowMillis() - start
      if (c.received >= workerBounds.maxMessages) stoppedBy = "max-messages"
      else if (elapsed >= workerBounds.maxDurationMs) stoppedBy = "max-duration"
      else {
        val n = math.min(bounds.receiveBatchSize, workerBounds.maxMessages - c.received)
        val got = retrier.run { _ =>
          c.receiveRequests += 1
          queue.receive(
            bounds.queueUrl,
            n,
            bounds.receiveWaitTimeSeconds,
            bounds.visibilityTimeoutSeconds
          )
        }
        got.result match {
          case Left(e) => fatal = Some(e); stoppedBy = s"receive-failed:${e.code}"
          case Right(Vector()) => stoppedBy = "queue-drained"
          case Right(msgs) =>
            c.received += msgs.size
            process(msgs, embedder, pool, c) match {
              case Left(e) => fatal = Some(e); stoppedBy = s"fatal:${e.code}"
              case Right(()) => ()
            }
        }
      }
    }
    val report = WorkerReport(
      c.received,
      c.receiveRequests,
      c.written,
      c.unchanged,
      c.refreshed,
      c.duplicates,
      c.retried,
      c.moved,
      c.redrive,
      c.embedCalls,
      c.deleted,
      c.deleteFailures,
      c.truncations,
      stoppedBy,
      clock.nowMillis() - start
    )
    fatal match {
      case Some(e) if !e.retryable => Left(e)
      case _ => Right(report)
    }
  }

  private def rejectRecord(
      runId: Option[String],
      key: String,
      code: String,
      detail: String,
      hash: Option[String]
  ): Unit =
    rejects.reject(RejectedRecord.of(
      Target,
      "embedding-work",
      key,
      Vector(code),
      detail,
      runId,
      hash
    ))

  /** Marks messages for deletion at the end of their batch. */
  private def delete(msgs: Vector[ReceivedMessage], c: Counters): Unit = { c.toDelete ++= msgs; () }

  /** Deletes the marked messages with their latest receipt handles, in batches of 10. */
  private def flushDeletes(c: Counters): Unit = {
    val msgs = c.toDelete.toVector
    c.toDelete.clear()
    msgs.distinctBy(_.receiptHandle).grouped(ServiceLimits.SqsBatchMaxEntries.value.toInt).foreach {
      group =>
        val entries = group.zipWithIndex.map { case (m, i) => s"d$i" -> m.receiptHandle }
        retrier.run(_ => queue.deleteBatch(bounds.queueUrl, entries)).result match {
          case Right(r) =>
            c.deleted += r.deleted.size
            c.deleteFailures += r.failed.size
          case Left(_) => c.deleteFailures += group.size
        }
    }
  }

  /** Sends a message to the dead-letter queue, records it, and deletes it from the queue. */
  private def deadLetter(
      m: ReceivedMessage,
      runId: Option[String],
      recordKey: String,
      code: String,
      detail: String,
      c: Counters
  ): Either[StorageError, Unit] = {
    rejectRecord(runId, recordKey, code, detail, None)
    retrier.run(_ =>
      queue.sendBatch(bounds.deadLetterQueueUrl, Vector(OutgoingMessage("dlq0", m.body)))
    ).result.flatMap(r => r.failed.get("dlq0").toLeft(())) match {
      case Right(()) =>
        val recorded = runId match {
          case Some(run) =>
            ledger.recordDeadLetter(
              EmbeddingDeadLetter(
                run,
                recordKey,
                code,
                detail,
                m.receiveCount,
                DeadLetterRoute.Moved
              )
            ).map(_ => ())
          case None => Right(())
        }
        recorded.map { _ =>
          c.moved += 1
          delete(Vector(m), c)
        }
      case Left(e) if e.retryable =>
        // The DLQ is unreachable now: leave the message; SQS redrives it after maxReceiveCount.
        c.retried += 1
        Right(())
      case Left(e) => Left(e)
    }
  }

  /** Records a failed attempt that SQS will redeliver (and, on the last receive, redrive). */
  private def retryLater(
      w: Work,
      code: String,
      detail: String,
      c: Counters
  ): Either[StorageError, Unit] = {
    val a = EmbeddingAttempt(
      w.work.runId,
      w.work.workId,
      w.work.chunkId,
      w.work.indexName,
      w.msg.receiveCount,
      code,
      retryable = true,
      detail,
      w.msg.messageId,
      w.msg.receiptHandle
    )
    c.retried += 1
    ledger.recordAttempt(a).flatMap { _ =>
      if (w.msg.receiveCount >= bounds.maxReceiveCount) {
        c.redrive += 1
        rejectRecord(
          Some(w.work.runId),
          w.work.workId,
          code,
          s"last receive: $detail",
          Some(w.work.textHash)
        )
        ledger.recordDeadLetter(
          EmbeddingDeadLetter(
            w.work.runId,
            w.work.workId,
            code,
            detail,
            w.msg.receiveCount,
            DeadLetterRoute.Redrive
          )
        ).map(_ => ())
      } else Right(())
    }
  }

  private def permanent(
      w: Work,
      code: String,
      detail: String,
      c: Counters
  ): Either[StorageError, Unit] =
    ledger.recordAttempt(
      EmbeddingAttempt(
        w.work.runId,
        w.work.workId,
        w.work.chunkId,
        w.work.indexName,
        w.msg.receiveCount,
        code,
        retryable = false,
        detail,
        w.msg.messageId,
        w.msg.receiptHandle
      )
    ).flatMap(_ => deadLetter(w.msg, Some(w.work.runId), w.work.workId, code, detail, c))

  private def finish(w: Work, outcome: String, c: Counters): Either[StorageError, Unit] =
    ledger.recordDone(
      EmbeddingDone(
        w.work.runId,
        w.work.workId,
        w.work.chunkId,
        w.work.indexName,
        w.work.textHash,
        w.work.modelVersion,
        outcome,
        w.msg.receiveCount
      )
    ).map { _ =>
      c.finished += w.work.workId
      outcome match {
        case EmbeddingOutcome.Written => c.written += 1
        case EmbeddingOutcome.Unchanged => c.unchanged += 1
        case _ => c.refreshed += 1
      }
    }

  private def process(
      msgs: Vector[ReceivedMessage],
      embedder: TextEmbedder,
      pool: java.util.concurrent.ExecutorService,
      c: Counters
  ): Either[StorageError, Unit] = {
    // Stage 1: decode and route; malformed and misrouted messages are dead-lettered.
    def stage1: Either[StorageError, Vector[Work]] =
      msgs.foldLeft[Either[StorageError, Vector[Work]]](Right(Vector.empty)) { (acc, m) =>
        acc.flatMap { ws =>
          EmbeddingWorkMessage.decode(m.body) match {
            case Left(err) =>
              val key =
                "body-" +
                  Hashing.sha256Hex(m.body.getBytes(java.nio.charset.StandardCharsets.UTF_8))
              deadLetter(
                m,
                EmbeddingWorkMessage.runIdOf(m.body),
                key,
                RejectCode.MalformedMessage,
                err,
                c
              )
                .map(_ => ws)
            case Right(work) =>
              val w = catalog.indexFor(work.documentType).filter(_.indexName == work.indexName)
              if (work.modelVersion != embedder.modelVersion)
                deadLetter(
                  m,
                  Some(work.runId),
                  work.workId,
                  RejectCode.ModelMismatch,
                  s"message model ${work.modelVersion}, worker model ${embedder.modelVersion}",
                  c
                ).map(_ => ws)
              else
                w match {
                  case None =>
                    deadLetter(
                      m,
                      Some(work.runId),
                      work.workId,
                      RejectCode.ContractViolation,
                      s"${work.documentType} is not stored in ${work.indexName}",
                      c
                    ).map(_ => ws)
                  case Some(spec) => Right(ws :+ Work(m, work, spec))
                }
          }
        }
      }

    val result = stage1.flatMap { decoded =>
      // Duplicate deliveries inside one batch: process the work once, through the copy with the
      // highest receive count (the latest receipt handle). The other copies are deleted only once
      // that work finished (EMB#DONE); after a failure they stay, because deleting them could lose
      // the work, and a redelivered copy is absorbed by the EMB#DONE check.
      val (works, copies) = {
        val groups = decoded.groupBy(_.work.workId).values.toVector
        (
          groups.map(_.maxBy(_.msg.receiveCount)),
          groups.flatMap(g => g.filterNot(_ eq g.maxBy(_.msg.receiveCount)))
        )
      }
      c.duplicates += copies.size
      // Works of different runs (or models) under one vector key: one per key per round, in
      // receive order, so a later work sees the vector an earlier one wrote.
      val order = decoded.map(_.work.workId).distinct.zipWithIndex.toMap
      val rounds = works
        .sortBy(w => order(w.work.workId))
        .groupBy(w => (w.spec.indexName, w.work.chunkId))
        .values
        .toVector
        .flatMap(_.sortBy(w => order(w.work.workId)).zipWithIndex)
        .groupBy(_._2)
        .toVector
        .sortBy(_._1)
        .map(_._2.map(_._1).sortBy(w => order(w.work.workId)))
      val outcome = rounds.foldLeft[Either[StorageError, Unit]](Right(())) { (acc, round) =>
        acc.flatMap(_ =>
          for {
            open <- notDone(round, c)
            loaded <- load(open, c)
            toEmbed <- skipUnchanged(loaded, c)
            _ <- bindAll(toEmbed)
            embedded <- embedAll(toEmbed, embedder, pool, c)
            _ <- writeAll(embedded, c)
          } yield ()
        )
      }
      delete(copies.filter(w => c.finished.contains(w.work.workId)).map(_.msg), c)
      outcome
    }
    // Messages whose work finished are deleted even when a later stage failed for the worker.
    flushDeletes(c)
    result
  }

  private def notDone(works: Vector[Work], c: Counters): Either[StorageError, Vector[Work]] =
    works.foldLeft[Either[StorageError, Vector[Work]]](Right(Vector.empty)) { (acc, w) =>
      acc.flatMap { ws =>
        ledger.done(w.work.runId, w.work.workId) match {
          case Right(Some(_)) =>
            c.duplicates += 1
            c.finished += w.work.workId
            delete(Vector(w.msg), c)
            Right(ws)
          case Right(None) => Right(ws :+ w)
          case Left(e) if e.retryable =>
            retryLater(w, RejectCode.TransientFailure, e.toString, c).map(_ => ws)
          case Left(e) => Left(e)
        }
      }
    }

  private def load(
      works: Vector[Work],
      c: Counters
  ): Either[StorageError, Vector[(Work, SemanticTextDocument)]] =
    works.foldLeft[Either[StorageError, Vector[(
        Work,
        SemanticTextDocument
    )]]](Right(Vector.empty)) {
      (acc, w) =>
        acc.flatMap { ws =>
          texts.resolve(
            w.work.textRef,
            w.work.chunkId,
            w.work.indexName,
            w.work.runId,
            w.work.textHash
          ) match {
            case Right(doc) if doc.documentType != w.work.documentType =>
              permanent(w, RejectCode.TextMismatch, s"text is a ${doc.documentType}", c).map(_ =>
                ws
              )
            case Right(doc) => Right(ws :+ (w -> doc))
            case Left(e) if e.retryable =>
              retryLater(w, RejectCode.TransientFailure, e.toString, c).map(_ => ws)
            case Left(e: StorageError.NotFound) =>
              permanent(w, RejectCode.TextMissing, e.message, c).map(_ => ws)
            case Left(e @ (_: StorageError.Corrupt | _: StorageError.Invalid)) =>
              permanent(w, RejectCode.TextMismatch, e.message, c).map(_ => ws)
            case Left(e) => Left(e)
          }
        }
    }

  private def skipUnchanged(
      loaded: Vector[(Work, SemanticTextDocument)],
      c: Counters
  ): Either[StorageError, Vector[(Work, SemanticTextDocument)]] =
    loaded.groupBy(_._1.spec).toVector.sortBy(_._1.indexName).foldLeft[Either[
      StorageError,
      Vector[(Work, SemanticTextDocument)]
    ]](Right(Vector.empty)) { case (acc, (spec, group)) =>
      acc.flatMap { out =>
        indexState.check(
          spec,
          group.map(x => UnitKey(x._1.work.chunkId, x._1.work.textHash, x._1.work.modelVersion))
        ) match {
          case Left(e) if e.retryable =>
            group.foldLeft[Either[StorageError, Unit]](Right(()))((a, x) =>
              a.flatMap(_ => retryLater(x._1, RejectCode.TransientFailure, e.toString, c))
            ).map(_ => out)
          case Left(e) => Left(e)
          case Right(states) =>
            val unchanged = Vector.newBuilder[(Work, SemanticTextDocument)]
            group.foldLeft[Either[StorageError, Vector[(Work, SemanticTextDocument)]]](Right(out)) {
              (a, x) =>
                a.flatMap { o =>
                  states.getOrElse(x._1.work.chunkId, UnitState.Absent) match {
                    case UnitState.Absent => Right(o :+ x)
                    case UnitState.Unchanged => unchanged += x; Right(o)
                    case UnitState.Conflict(d) =>
                      permanent(x._1, RejectCode.ExistingConflict, d, c).map(_ => o)
                  }
                }
            }.flatMap(o => refreshAll(spec, unchanged.result(), c).map(o ++ _))
        }
      }
    }

  /**
   * Units whose key already holds this text under this model: the stored vector's metadata is
   * brought to the message's run (from the run's text document) without embedding. Returns the
   * units whose vector vanished meanwhile, which are embedded after all.
   */
  private def refreshAll(
      spec: VectorIndexSpec,
      group: Vector[(Work, SemanticTextDocument)],
      c: Counters
  ): Either[StorageError, Vector[(Work, SemanticTextDocument)]] =
    if (group.isEmpty) Right(Vector.empty)
    else {
      val updates = group.map { case (w, doc) =>
        w.work.chunkId -> VectorFacets.metadata(doc.unit, w.work.modelVersion, w.work.textRef)
      }
      writerFor(spec).refreshDetailed(updates) match {
        case Left(e) if e.retryable =>
          group.foldLeft[Either[StorageError, Unit]](Right(()))((a, x) =>
            a.flatMap(_ => retryLater(x._1, RejectCode.TransientFailure, e.toString, c))
          ).map(_ => Vector.empty)
        case Left(e) => Left(e)
        case Right(result) =>
          group.foldLeft[Either[StorageError, Vector[(Work, SemanticTextDocument)]]](
            Right(Vector.empty)
          ) { case (a, x @ (w, doc)) =>
            a.flatMap { missing =>
              def done(outcome: String) = {
                c.truncations += VectorFacets.truncations(doc.unit).size
                finish(w, outcome, c).map { _ => delete(Vector(w.msg), c); missing }
              }
              result.outcomes.get(w.work.chunkId) match {
                case Some(KeyOutcome.Unchanged) => done(EmbeddingOutcome.Unchanged)
                // Written: the key vanished between the writer's reads and was put again with its
                // stored data and this run's metadata, which is a refresh as well.
                case Some(KeyOutcome.MetadataRefreshed | KeyOutcome.Written) =>
                  done(EmbeddingOutcome.MetadataRefreshed)
                case Some(KeyOutcome.Missing) => Right(missing :+ x)
                case Some(KeyOutcome.Rejected(code, d)) if code == RejectCode.RetriesExhausted =>
                  retryLater(w, RejectCode.TransientFailure, d, c).map(_ => missing)
                case Some(KeyOutcome.Rejected(code, d)) =>
                  permanent(w, code, d, c).map(_ => missing)
                case None =>
                  retryLater(w, RejectCode.TransientFailure, "no refresh outcome", c).map(_ =>
                    missing
                  )
              }
            }
          }
      }
    }

  private def bindAll(works: Vector[(Work, SemanticTextDocument)]): Either[StorageError, Unit] =
    works.map(x => (x._1.spec, x._1.work.modelVersion, x._1.work.runId)).distinctBy(x =>
      (x._1, x._2)
    )
      .foldLeft[Either[StorageError, Unit]](Right(())) { case (acc, (spec, model, run)) =>
        acc.flatMap(_ => binder.bind(spec, model, run).map(_ => ()))
      }

  private def embedAll(
      works: Vector[(Work, SemanticTextDocument)],
      embedder: TextEmbedder,
      pool: java.util.concurrent.ExecutorService,
      c: Counters
  ): Either[StorageError, Vector[(Work, SemanticTextDocument, Vector[Float])]] = {
    val tasks = works.map { case (w, doc) =>
      new Callable[Either[EmbedFailure, Vector[Float]]] {
        def call(): Either[EmbedFailure, Vector[Float]] =
          try
            embedder.embed(
              EmbeddingInput(doc.chunkId, doc.indexName, doc.documentType, doc.text, doc.textHash)
            )
          catch {
            case scala.util.control.NonFatal(e) =>
              Left(EmbedFailure.Transient(s"embedder threw ${e.getClass.getSimpleName}"))
          }
      }
    }
    c.embedCalls += tasks.size
    val results =
      if (tasks.isEmpty) Vector.empty
      else pool.invokeAll(tasks.asJava).asScala.toVector.map(_.get())
    works.zip(results).foldLeft[Either[StorageError, Vector[(
        Work,
        SemanticTextDocument,
        Vector[Float]
    )]]](
      Right(Vector.empty)
    ) { case (acc, ((w, doc), r)) =>
      acc.flatMap { out =>
        r match {
          case Left(EmbedFailure.Transient(m)) =>
            retryLater(w, RejectCode.TransientFailure, m, c).map(_ => out)
          case Left(EmbedFailure.Permanent(m)) =>
            permanent(w, RejectCode.EmbedRejected, m, c).map(_ => out)
          case Right(v) if v.size != w.spec.dimension =>
            permanent(
              w,
              RejectCode.DimensionMismatch,
              s"embedding has ${v.size} dimensions; ${w.spec.indexName} has ${w.spec.dimension}",
              c
            ).map(_ => out)
          case Right(v) if v.exists(f => f.isNaN || f.isInfinite) =>
            permanent(w, RejectCode.NonFiniteVector, "non-finite embedding component", c).map(_ =>
              out
            )
          case Right(v) => Right(out :+ ((w, doc, v)))
        }
      }
    }
  }

  private def writeAll(
      embedded: Vector[(Work, SemanticTextDocument, Vector[Float])],
      c: Counters
  ): Either[StorageError, Unit] =
    embedded.groupBy(_._1.spec).toVector.sortBy(_._1.indexName).foldLeft[Either[
      StorageError,
      Unit
    ]](
      Right(())
    ) { case (acc, (spec, group)) =>
      acc.flatMap { _ =>
        val records = group.map { case (w, doc, v) =>
          c.truncations += VectorFacets.truncations(doc.unit).size
          VectorRecord(
            doc.chunkId,
            v,
            VectorFacets.metadata(doc.unit, w.work.modelVersion, w.work.textRef)
          )
        }
        writerFor(spec).writeDetailed(records) match {
          case Left(e) if e.retryable =>
            group.foldLeft[Either[StorageError, Unit]](Right(()))((a, x) =>
              a.flatMap(_ => retryLater(x._1, RejectCode.TransientFailure, e.toString, c))
            )
          case Left(e) => Left(e)
          case Right(result) =>
            group.foldLeft[Either[StorageError, Unit]](Right(())) { case (a, (w, _, _)) =>
              a.flatMap { _ =>
                result.outcomes.get(w.work.chunkId) match {
                  case Some(KeyOutcome.Written) =>
                    finish(w, EmbeddingOutcome.Written, c).map(_ => delete(Vector(w.msg), c))
                  case Some(KeyOutcome.Unchanged) =>
                    finish(w, EmbeddingOutcome.Unchanged, c).map(_ => delete(Vector(w.msg), c))
                  case Some(KeyOutcome.MetadataRefreshed) =>
                    finish(w, EmbeddingOutcome.MetadataRefreshed, c).map(_ =>
                      delete(Vector(w.msg), c)
                    )
                  case Some(KeyOutcome.Rejected(code, d)) if code == RejectCode.RetriesExhausted =>
                    retryLater(w, RejectCode.TransientFailure, d, c)
                  case Some(KeyOutcome.Rejected(code, d)) => permanent(w, code, d, c)
                  case Some(KeyOutcome.Missing) | None =>
                    retryLater(w, RejectCode.TransientFailure, "no write outcome", c)
                }
              }
            }
        }
      }
    }
}

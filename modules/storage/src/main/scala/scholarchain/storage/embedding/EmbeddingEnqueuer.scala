package scholarchain.storage.embedding

import scholarchain.core.ids.IdOrdering
import scholarchain.storage.common.{RejectCode, RejectSink, RejectedRecord, Retrier, StorageError}
import scholarchain.storage.dynamodb.{
  BudgetOutcome,
  EmbeddingDone,
  EmbeddingLedgerRepository,
  EmbeddingOutcome,
  WriteOutcome
}
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.loaders.VectorFacets
import scholarchain.storage.queue.{MessageQueue, OutgoingMessage}
import scholarchain.storage.s3.{SemanticTextDocument, SemanticTextStore}
import scholarchain.storage.vectors.{KeyOutcome, VectorIndexCatalog, VectorIndexSpec, VectorWriter}

/**
 * Counts of one enqueue call; rejected units are in the reject sink with their codes.
 * `skippedUnchanged` units already had a vector with this text, model and metadata;
 * `metadataRefreshed` units had a vector with this text and model whose run-scoped metadata was
 * brought to this run without embedding (neither is enqueued).
 */
final case class EnqueueReport(
    enqueued: Int,
    resent: Int,
    alreadyEnqueued: Int,
    skippedUnchanged: Int,
    metadataRefreshed: Int,
    duplicatesCollapsed: Int,
    rejected: Int,
    budgetRefused: Int,
    sendRequests: Int
)

/**
 * Puts text units on the bounded embedding queue.
 *
 * For one run and one embedding model version, each unit is: validated (the [[TextUnit]] contract,
 * same run, a cataloged document type); collapsed with identical duplicates (conflicting duplicates
 * are rejected); checked against the vector index ([[EmbeddingIndexState]]); its run's text is
 * stored in ordinary S3 ([[SemanticTextStore]], put-if-absent); then:
 *   - Absent (no vector under the key): a pointer message ([[EmbeddingWorkMessage]]) is sent, in
 *     batches of at most 10;
 *   - Unchanged (the key holds this text hash under this model): never embedded again and never
 *     enqueued; the stored vector's metadata is refreshed to this run in place
 *     ([[VectorWriter.refreshDetailed]], stored vector data reused), counted `skippedUnchanged`
 *     when it was already identical and `metadataRefreshed` otherwise (recorded as `EMB#DONE`
 *     METADATA_REFRESHED, receive count 0). A key that vanished meanwhile is enqueued as Absent;
 *   - Conflict (another model under the key): rejected.
 *
 * Idempotency per (run, unit, text hash, model version), i.e. per work ID: an immutable RunLedger
 * claim is written before the send and a sent record after it. A rerun skips work that was sent,
 * and resends work that was claimed but not sent (a crash between the two), which can duplicate a
 * message: the worker is idempotent.
 *
 * Bounds: a call with more units than `maxEnqueuePerRun` is refused whole; every new claim first
 * reserves a slot in the run's RunLedger budget (shared by all enqueuers of the run), and units
 * that find the budget exhausted are rejected (BUDGET_EXHAUSTED), never sent. Every index used is
 * bound to the model version before anything is enqueued ([[VectorIndexBinder]]).
 */
final class EmbeddingEnqueuer(
    texts: SemanticTextStore,
    catalog: VectorIndexCatalog,
    indexState: EmbeddingIndexState,
    binder: VectorIndexBinder,
    ledger: EmbeddingLedgerRepository,
    queue: MessageQueue,
    bounds: EmbeddingQueueBounds,
    writerFor: VectorIndexSpec => VectorWriter,
    retrier: Retrier,
    rejects: RejectSink
) {
  val Target = "embedding-queue"

  private def reject(u: TextUnit, code: String, detail: String): Unit =
    rejects.reject(
      RejectedRecord.of(
        Target,
        Option(u.documentType).getOrElse("unknown"),
        Option(u.chunkId).getOrElse("unknown"),
        Vector(code),
        detail,
        Option(u.runId),
        Option(u.textHash)
      )
    )

  def enqueue(
      runId: String,
      modelVersion: String,
      units: Vector[TextUnit]
  ): Either[StorageError, EnqueueReport] =
    if (units.size > bounds.maxEnqueuePerRun)
      Left(StorageError.LimitExceeded(
        s"${units.size} units exceed maxEnqueuePerRun ${bounds.maxEnqueuePerRun}; nothing enqueued"
      ))
    else if (!ModelVersions.isValid(modelVersion))
      Left(StorageError.Invalid(s"model version '$modelVersion' is malformed"))
    else run(runId, modelVersion, units)

  private def run(
      runId: String,
      modelVersion: String,
      units: Vector[TextUnit]
  ): Either[StorageError, EnqueueReport] = {
    var rejected = 0
    def rej(u: TextUnit, code: String, detail: String): Unit = {
      reject(u, code, detail); rejected += 1
    }

    // 1. Contract, run and catalog.
    val valid = units.flatMap { u =>
      val errs = TextUnit.validate(u)
      if (errs.nonEmpty) {
        rej(
          u,
          if (errs.exists(_.startsWith("provenance"))) RejectCode.MissingProvenance
          else RejectCode.ContractViolation,
          errs.mkString("; ")
        )
        None
      } else if (u.runId != runId) {
        rej(u, RejectCode.RunMismatch, s"unit of run ${u.runId}"); None
      } else
        catalog.indexFor(u.documentType) match {
          case None =>
            rej(u, RejectCode.ContractViolation, s"no index stores ${u.documentType}"); None
          case Some(spec) => Some(spec -> u)
        }
    }
    // 2. Duplicates in the input, independent of order.
    var collapsed = 0
    val unique = valid.groupBy(_._2.chunkId).toVector.sortBy(_._1)(IdOrdering).flatMap {
      case (key, vs) =>
        if (vs.map(_._2).distinct.size > 1) {
          vs.foreach(v =>
            rej(v._2, RejectCode.ConflictingDuplicate, s"${vs.size} units share $key")
          )
          None
        } else {
          collapsed += vs.size - 1
          Some(vs.head)
        }
    }
    val byIndex = unique.groupBy(_._1).toVector.sortBy(_._1.indexName)(IdOrdering)
    for {
      // 3. Model binding of every index used, before anything is enqueued.
      _ <- byIndex.foldLeft[Either[StorageError, Unit]](Right(())) { case (acc, (spec, _)) =>
        acc.flatMap(_ => binder.bind(spec, modelVersion, runId).map(_ => ()))
      }
      // 4. Skip unchanged units.
      states <- byIndex.foldLeft[Either[StorageError, Map[String, UnitState]]](Right(Map.empty)) {
        case (acc, (spec, us)) =>
          acc.flatMap(m =>
            indexState
              .check(spec, us.map(x => UnitKey(x._2.chunkId, x._2.textHash, modelVersion)))
              .map(m ++ _)
          )
      }
      absent = unique.filter { case (_, u) =>
        states.getOrElse(u.chunkId, UnitState.Absent) match {
          case UnitState.Absent => true
          case UnitState.Unchanged => false
          case UnitState.Conflict(d) => rej(u, RejectCode.ExistingConflict, d); false
        }
      }
      unchanged = unique.filter(x => states.get(x._2.chunkId).contains(UnitState.Unchanged))
      // 5. Unchanged text and model: refresh run-scoped metadata in place, never embed.
      refreshed <- refreshUnchanged(runId, modelVersion, unchanged, rej, n => rejected += n)
      (skipped, refreshedCount, vanished) = refreshed
      report <- storeAndSend(runId, modelVersion, absent ++ vanished).map { r =>
        r.copy(
          skippedUnchanged = skipped,
          metadataRefreshed = refreshedCount,
          duplicatesCollapsed = collapsed,
          rejected = r.rejected + rejected
        )
      }
    } yield report
  }

  /**
   * Stores the run's text documents of units whose key already holds this text and model, and
   * refreshes the stored vectors' metadata to this run (stored vector data reused, no embedding).
   * Returns (already identical, refreshed, units whose vector vanished and must be enqueued).
   */
  private def refreshUnchanged(
      runId: String,
      modelVersion: String,
      units: Vector[(VectorIndexSpec, TextUnit)],
      rej: (TextUnit, String, String) => Unit,
      writerRejected: Int => Unit
  ): Either[StorageError, (Int, Int, Vector[(VectorIndexSpec, TextUnit)])] =
    units.groupBy(_._1).toVector.sortBy(_._1.indexName)(IdOrdering).foldLeft[Either[
      StorageError,
      (Int, Int, Vector[(VectorIndexSpec, TextUnit)])
    ]](Right((0, 0, Vector.empty))) { case (acc, (spec, group)) =>
      acc.flatMap { case (skipped, refreshed, vanished) =>
        // The run's document first, so a refreshed vector never points at a missing object.
        val stored = group.foldLeft[Either[StorageError, Vector[(TextUnit, String)]]](
          Right(Vector.empty)
        ) { case (a, (_, u)) =>
          a.flatMap { out =>
            texts.put(SemanticTextDocument.of(spec.indexName, u)) match {
              case Left(e: StorageError.Invalid) =>
                rej(u, RejectCode.ContractViolation, e.message); Right(out)
              case Left(e: StorageError.Conflict) =>
                rej(u, RejectCode.ExistingConflict, e.message); Right(out)
              case Left(e) => Left(e)
              case Right((loc, _)) => Right(out :+ (u -> loc.uri))
            }
          }
        }
        stored.flatMap { docs =>
          val updates = docs.map { case (u, ref) =>
            u.chunkId -> VectorFacets.metadata(u, modelVersion, ref)
          }
          (if (updates.isEmpty) Right(None)
           else writerFor(spec).refreshDetailed(updates).map(Some(_))).flatMap {
            case None => Right((skipped, refreshed, vanished))
            case Some(result) =>
              // Units the vector writer rejected are in the reject sink already; count them.
              writerRejected(result.outcomes.values.count(_.isInstanceOf[KeyOutcome.Rejected]))
              docs.foldLeft[Either[StorageError, (Int, Int, Vector[(VectorIndexSpec, TextUnit)])]](
                Right((skipped, refreshed, vanished))
              ) { case (a, (u, _)) =>
                a.flatMap { case (s, r, v) =>
                  result.outcomes.get(u.chunkId) match {
                    case Some(KeyOutcome.Unchanged) => Right((s + 1, r, v))
                    // Written: the key vanished between the writer's two reads and was put again
                    // with its stored data and this run's metadata, which is a refresh as well.
                    case Some(KeyOutcome.MetadataRefreshed | KeyOutcome.Written) =>
                      ledger.recordDone(
                        EmbeddingDone(
                          runId,
                          EmbeddingWorkId.of(
                            runId,
                            spec.indexName,
                            u.chunkId,
                            u.textHash,
                            modelVersion
                          ),
                          u.chunkId,
                          spec.indexName,
                          u.textHash,
                          modelVersion,
                          EmbeddingOutcome.MetadataRefreshed,
                          0
                        )
                      ).map(_ => (s, r + 1, v))
                    // The vector vanished after the skip-unchanged check: embed it after all.
                    case Some(KeyOutcome.Missing) => Right((s, r, v :+ (spec -> u)))
                    case Some(KeyOutcome.Rejected(_, _)) =>
                      // The vector writer already recorded it in the reject sink.
                      Right((s, r, v))
                    case None =>
                      rej(u, RejectCode.TransientFailure, "no refresh outcome; rerun the enqueue")
                      Right((s, r, v))
                  }
                }
              }
          }
        }
      }
    }

  private def storeAndSend(
      runId: String,
      modelVersion: String,
      units: Vector[(VectorIndexSpec, TextUnit)]
  ): Either[StorageError, EnqueueReport] = {
    var rejected = 0
    var enqueued = 0
    var resent = 0
    var already = 0
    var budgetRefused = 0
    var requests = 0
    var fatal: Option[StorageError] = None
    def rej(u: TextUnit, code: String, detail: String): Unit = {
      reject(u, code, detail); rejected += 1
    }

    // 5. Store texts, build messages.
    val messages = units.flatMap { case (spec, u) =>
      if (fatal.isDefined) None
      else
        texts.put(SemanticTextDocument.of(spec.indexName, u)) match {
          case Left(e: StorageError.Invalid) =>
            rej(u, RejectCode.ContractViolation, e.message); None
          case Left(e: StorageError.Conflict) =>
            rej(u, RejectCode.ExistingConflict, e.message); None
          case Left(e) => fatal = Some(e); None
          case Right((loc, _)) =>
            EmbeddingWorkMessage.of(
              runId,
              spec.indexName,
              u.documentType,
              u.chunkId,
              loc.uri,
              u.textHash,
              modelVersion
            ) match {
              case Left(e) => rej(u, RejectCode.ContractViolation, e); None
              case Right(m) => Some(u -> m)
            }
        }
    }
    // 6. Claim, budget and send, in batches of at most 10 messages.
    messages.grouped(ServiceLimits.SqsBatchMaxEntries.value.toInt).foreach { batch =>
      if (fatal.isEmpty) {
        val states = batch.map { case (u, m) =>
          for {
            s <- ledger.sent(runId, m.workId)
            c <- if (s) Right(true) else ledger.claimed(runId, m.workId)
          } yield (u, m, s, c)
        }
        states.collectFirst { case Left(e) => e } match {
          case Some(e) => fatal = Some(e)
          case None =>
            val all = states.collect { case Right(x) => x }
            already += all.count(_._3)
            val unsentClaimed = all.filter(x => !x._3 && x._4)
            val fresh = all.filter(x => !x._3 && !x._4)
            val admitted =
              if (fresh.isEmpty) Right(Vector.empty)
              else
                ledger.reserve(runId, fresh.size, bounds.maxEnqueuePerRun.toLong).map {
                  case BudgetOutcome.Reserved(_, _) => fresh
                  case BudgetOutcome.Exhausted(reserved, cap) =>
                    fresh.foreach(x =>
                      rej(x._1, RejectCode.BudgetExhausted, s"run budget $reserved of $cap used")
                    )
                    budgetRefused += fresh.size
                    Vector.empty
                }
            admitted.flatMap { ok =>
              val claims = ok.map { case (u, m, _, _) =>
                ledger.claim(runId, m.workId, m.indexName, m.chunkId, m.textHash, m.modelVersion)
                  .map(o => (u, m, o == WriteOutcome.Created))
              }
              claims.collectFirst { case Left(e) => e }.toLeft(claims.collect { case Right(x) =>
                x
              })
            } match {
              case Left(e) => fatal = Some(e)
              case Right(claimed) =>
                val toSend = claimed.map(x => (x._1, x._2, x._3)) ++
                  unsentClaimed.map(x => (x._1, x._2, false))
                if (toSend.nonEmpty) send(runId, toSend) match {
                  case Left(e) => fatal = Some(e)
                  case Right((sentNew, sentOld, failed, reqs)) =>
                    enqueued += sentNew
                    resent += sentOld
                    requests += reqs
                    failed.foreach { case (u, code, d) => rej(u, code, d) }
                }
            }
        }
      }
    }
    fatal.toLeft(
      EnqueueReport(enqueued, resent, already, 0, 0, 0, rejected, budgetRefused, requests)
    )
  }

  /**
   * Sends one batch, retrying retryable per-entry failures and retryable request errors under the
   * storage policy, and records each sent message. Returns (new sent, resent, failed, requests).
   */
  private def send(
      runId: String,
      batch: Vector[(TextUnit, EmbeddingWorkMessage, Boolean)]
  ): Either[StorageError, (Int, Int, Vector[(TextUnit, String, String)], Int)] = {
    val byEntry = batch.zipWithIndex.map { case (x, i) => s"e$i" -> x }.toMap
    var pending = byEntry.keySet
    val sentIds = scala.collection.mutable.Map.empty[String, String]
    val permanent = scala.collection.mutable.Map.empty[String, StorageError]
    var lastRetryable: Option[StorageError] = None
    var requests = 0
    val outcome = retrier.run { _ =>
      requests += 1
      val entries = pending.toVector.sorted.map(id =>
        OutgoingMessage(id, EmbeddingWorkMessage.encode(byEntry(id)._2))
      )
      queue.sendBatch(bounds.queueUrl, entries).flatMap { r =>
        sentIds ++= r.sent
        r.failed.foreach { case (id, e) => if (!e.retryable) permanent.update(id, e) }
        pending = r.failed.collect { case (id, e) if e.retryable => id }.toSet
        lastRetryable = r.failed.values.find(_.retryable)
        if (pending.isEmpty) Right(())
        else Left(lastRetryable.getOrElse(StorageError.Transient("send entries pending")))
      }
    }
    outcome.result match {
      case Left(e) if !e.retryable && sentIds.isEmpty && permanent.isEmpty => Left(e)
      case _ =>
        val records = sentIds.toVector.map { case (id, messageId) =>
          ledger.recordSent(runId, byEntry(id)._2.workId, messageId).map(_ => id)
        }
        records.collectFirst { case Left(e) => e }.toLeft {
          val failed =
            permanent.toVector.map { case (id, e) =>
              (byEntry(id)._1, RejectCode.ServiceRejected, e.toString)
            } ++ byEntry.keySet.diff(sentIds.keySet).diff(permanent.keySet).toVector.map(id =>
              (
                byEntry(id)._1,
                RejectCode.RetriesExhausted,
                s"send failed after ${outcome.attempts} attempts; claim kept for a rerun"
              )
            )
          val newSent = sentIds.keys.count(id => byEntry(id)._3)
          (newSent, sentIds.size - newSent, failed, requests)
        }
    }
  }
}

package scholarchain.storage.dynamodb

import scholarchain.core.ids.{ContentHash, RunId, VersionLabel}
import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.model.{
  AnswerResponse,
  EvidenceBundle,
  EvidenceItem,
  MatchDecision,
  MatchOutcome,
  QueryPlan,
  RunManifest
}
import scholarchain.core.validation.Validator
import scholarchain.storage.common.{Clock, Retrier, StorageError}
import scholarchain.storage.dynamodb.AttrValue.{L, S}
import scholarchain.storage.dynamodb.Item.Item
import upickle.default.{Reader, Writer}

/** Shared encode/decode helpers: every stored record is the `core` JSON of a validated record. */
private[dynamodb] object Records {

  def encode[A](a: A)(implicit w: Writer[A], v: Validator[A]): Either[StorageError, String] =
    CoreJson.encode(a).left.map(e => StorageError.Invalid(describe(e)))

  def decode[A](json: String)(implicit r: Reader[A], v: Validator[A]): Either[StorageError, A] =
    CoreJson.decode[A](json).left.map(e => StorageError.Corrupt(describe(e)))

  def describe(e: CodecError): String =
    e.violations.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(",")

  def requireStr(item: Item, name: String): Either[StorageError, String] =
    Item.str(item, name).toRight(StorageError.Corrupt(s"attribute '$name' missing"))

  /** Re-checks the stored hash against the stored payload on read. */
  def verified(item: Item, payloadAttr: String): Either[StorageError, String] =
    for {
      payload <- requireStr(item, payloadAttr)
      hash <- requireStr(item, ImmutableWrites.ContentHashAttr)
      _ <-
        if (ContentHash.ofText(payload) == hash) Right(())
        else Left(StorageError.Corrupt(s"payload hash differs from stored $hash"))
    } yield payload

  def year(y: Int): Either[StorageError, String] =
    if (y < 0 || y > 9999) Left(StorageError.Invalid(s"year $y is not four digits"))
    else Right(f"$y%04d")
}

/** Run status values and their allowed transitions (RunLedger HEAD item). */
sealed abstract class RunStatus(val wire: String) extends Product with Serializable
object RunStatus {
  case object Pending extends RunStatus("PENDING")
  case object Running extends RunStatus("RUNNING")
  case object Succeeded extends RunStatus("SUCCEEDED")
  case object Failed extends RunStatus("FAILED")

  val values: Vector[RunStatus] = Vector(Pending, Running, Succeeded, Failed)
  def fromWire(s: String): Option[RunStatus] = values.find(_.wire == s)

  def allowed(from: RunStatus, to: RunStatus): Boolean = (from, to) match {
    case (Pending, Running) | (Running, Succeeded) | (Running, Failed) | (Pending, Failed) => true
    case _ => false
  }
}

final case class RunHead(runId: String, status: RunStatus, version: Long)

/** Result of claiming a load: the first claimant loads, every later attempt sees the claim. */
sealed abstract class LoadClaim extends Product with Serializable
object LoadClaim {
  case object Claimed extends LoadClaim
  final case class AlreadyClaimed(sourceUri: String) extends LoadClaim
}

/** One load claim of a run (RunLedger `LOAD#<target>#<planHash>`). */
final case class LoadClaimRecord(target: String, planHash: String, sourceUri: String)

/**
 * RunLedger: immutable run manifests, append-only events, an optimistic-concurrency status head,
 * and load claims. Keys: `runId` (partition), `recordKey` (sort: `MANIFEST`, `HEAD`,
 * `EVENT#<seq:10>`, `LOAD#<target>#<planHash>`, `SUBMIT#<target>#<planHash>`). Only HEAD is ever
 * replaced, and only when its stored version equals the caller's expected version.
 *
 * Lost responses on HEAD: every HEAD write carries a fresh `writerToken` (from `newToken`, a random
 * UUID by default). When a retried HEAD write fails its condition, the repository re-reads HEAD
 * (consistent read) and reports success exactly when the stored head is the one this call wrote
 * (same status, the expected new version, and this call's token); a head written by anyone else
 * remains CONDITION_FAILED. So a caller can tell its own applied write from a lost race.
 */
final class RunLedgerRepository(
    store: DynamoStore,
    retrier: Retrier,
    newToken: () => String = () => java.util.UUID.randomUUID().toString
) {
  private val T = LogicalTable.RunLedger
  private val HeadKey = "HEAD"
  val WriterTokenAttr = "writerToken"

  def recordManifest(
      manifest: RunManifest,
      manifestUri: String
  ): Either[StorageError, WriteOutcome] =
    Records.encode(manifest).flatMap { json =>
      ImmutableWrites.put(
        store,
        retrier,
        T,
        Map(
          "runId" -> S(manifest.runId),
          "recordKey" -> S("MANIFEST"),
          "pipelineStage" -> S(manifest.pipelineStage),
          "stageSortKey" -> S(manifest.runId),
          "manifestUri" -> S(manifestUri),
          "manifestJson" -> S(json),
          ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json))
        )
      )
    }

  def getManifest(runId: String): Either[StorageError, Option[RunManifest]] =
    retrier.run(_ =>
      store.getItem(T, Map("runId" -> S(runId), "recordKey" -> S("MANIFEST")))
    ).result.flatMap {
      case None => Right(None)
      case Some(item) =>
        Records.verified(item, "manifestJson").flatMap(Records.decode[RunManifest]).map(Some(_))
    }

  /** Appends one event at a caller-chosen sequence number; the same event twice is Unchanged. */
  def appendEvent(
      runId: String,
      seq: Long,
      eventType: String,
      detail: String
  ): Either[StorageError, WriteOutcome] =
    if (!RunId.isValid(runId)) Left(StorageError.Invalid(s"malformed run ID '$runId'"))
    else if (seq < 0 || seq > 9999999999L)
      Left(StorageError.Invalid("seq must be within 0..9999999999"))
    else if (!eventType.matches("[A-Z][A-Z_]{0,63}"))
      Left(StorageError.Invalid(s"event type '$eventType'"))
    else {
      val payload = ujson.write(ujson.Obj(
        "runId" -> runId,
        "seq" -> seq.toDouble,
        "eventType" -> eventType,
        "detail" -> detail
      ))
      ImmutableWrites.put(
        store,
        retrier,
        T,
        Map(
          "runId" -> S(runId),
          "recordKey" -> S(f"EVENT#$seq%010d"),
          "eventType" -> S(eventType),
          "payload" -> S(payload),
          ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(payload))
        )
      )
    }

  def events(runId: String, limit: Int): Either[StorageError, Vector[(Long, String, String)]] =
    retrier
      .run(_ =>
        store.query(
          T,
          None,
          KeyCondition("runId", S(runId), Some("recordKey"), Some("EVENT#")),
          limit,
          None
        )
      )
      .result
      .flatMap { page =>
        val decoded = page.items.map { it =>
          Records.verified(it, "payload").map { p =>
            val v = ujson.read(p)
            (v("seq").num.toLong, v("eventType").str, v("detail").str)
          }
        }
        decoded.collectFirst { case Left(e) => e }.toLeft(decoded.collect { case Right(x) => x })
      }

  private def headItem(runId: String, status: RunStatus, version: Long, token: String): Item =
    Map(
      "runId" -> S(runId),
      "recordKey" -> S(HeadKey),
      "status" -> S(status.wire),
      "version" -> AttrValue.n(version),
      WriterTokenAttr -> S(token)
    )

  /**
   * One conditional HEAD write. On CONDITION_FAILED (after any retries) HEAD is re-read: if it is
   * exactly the head this call wrote (its token), the write was applied and only its response was
   * lost, so the call succeeds; otherwise the condition failure stands.
   */
  private def writeHead(
      runId: String,
      status: RunStatus,
      version: Long,
      condition: WriteCondition
  ): Either[StorageError, RunHead] = {
    val token = newToken()
    val written = RunHead(runId, status, version)
    retrier.run(_ => store.putItem(T, headItem(runId, status, version, token), condition)).result
      .map(_ => written) match {
      case Left(cf @ StorageError.ConditionFailed(_)) =>
        headWithToken(runId).flatMap {
          case Some((h, t)) if h == written && t.contains(token) => Right(written)
          case _ => Left(cf)
        }
      case other => other
    }
  }

  private def headWithToken(runId: String)
      : Either[StorageError, Option[(RunHead, Option[String])]] =
    retrier.run(_ =>
      store.getItem(T, Map("runId" -> S(runId), "recordKey" -> S(HeadKey)))
    ).result.map(
      _.flatMap(it =>
        for {
          s <- Item.str(it, "status").flatMap(RunStatus.fromWire)
          v <- Item.long(it, "version")
        } yield (RunHead(runId, s, v), Item.str(it, WriterTokenAttr))
      )
    )

  /** Creates the status head (version 1) once. */
  def createHead(runId: String, status: RunStatus): Either[StorageError, RunHead] =
    writeHead(runId, status, 1L, WriteCondition.NotExists("runId"))

  def head(runId: String): Either[StorageError, Option[RunHead]] =
    headWithToken(runId).map(_.map(_._1))

  /**
   * Moves the head from `current` to `to` if the transition is allowed and nobody else moved it
   * first (`version = current.version`). A lost race returns ConditionFailed; the caller re-reads.
   */
  def transition(current: RunHead, to: RunStatus): Either[StorageError, RunHead] =
    if (!RunStatus.allowed(current.status, to))
      Left(StorageError.Invalid(s"transition ${current.status.wire} -> ${to.wire} is not allowed"))
    else
      writeHead(
        current.runId,
        to,
        current.version + 1,
        WriteCondition.VersionEquals("version", current.version)
      )

  /**
   * Claims the load of one plan into one target. The claim is an immutable item: a second loader
   * process (or a rerun) for the same plan sees `AlreadyClaimed` and must not submit again.
   */
  def claimLoad(
      runId: String,
      target: String,
      planHash: String,
      sourceUri: String
  ): Either[StorageError, LoadClaim] = {
    val payload = s"$runId|$target|$planHash|$sourceUri"
    val item = Map(
      "runId" -> S(runId),
      "recordKey" -> S(s"LOAD#$target#$planHash"),
      "sourceUri" -> S(sourceUri),
      ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(payload))
    )
    if (
      !RunId.isValid(runId) || !target.matches("[a-z0-9-]{1,63}") ||
      !scholarchain.core.ids.Hashing.isHex64(planHash)
    )
      Left(StorageError.Invalid("malformed load claim"))
    else
      ImmutableWrites.put(store, retrier, T, item).flatMap {
        case WriteOutcome.Created => Right(LoadClaim.Claimed)
        case WriteOutcome.Unchanged => Right(LoadClaim.AlreadyClaimed(sourceUri))
      }
  }

  /**
   * Records that the claimed load was submitted (`SUBMIT#<target>#<planHash>`, immutable). A claim
   * without a submission record after a crash is reported to the operator rather than resubmitted
   * blindly.
   */
  def recordSubmission(
      runId: String,
      target: String,
      planHash: String,
      externalId: String
  ): Either[StorageError, WriteOutcome] =
    ImmutableWrites.put(
      store,
      retrier,
      T,
      Map(
        "runId" -> S(runId),
        "recordKey" -> S(s"SUBMIT#$target#$planHash"),
        "externalId" -> S(externalId),
        ImmutableWrites.ContentHashAttr ->
          S(ContentHash.ofText(s"$runId|$target|$planHash|$externalId"))
      )
    )

  def submission(
      runId: String,
      target: String,
      planHash: String
  ): Either[StorageError, Option[String]] =
    retrier
      .run(_ =>
        store.getItem(T, Map("runId" -> S(runId), "recordKey" -> S(s"SUBMIT#$target#$planHash")))
      )
      .result
      .map(_.flatMap(Item.str(_, "externalId")))

  /** The load claims of one run (access pattern RL2, `begins_with LOAD#`), at most `limit`. */
  def loadClaims(runId: String, limit: Int): Either[StorageError, Vector[LoadClaimRecord]] =
    retrier
      .run(_ =>
        store.query(
          T,
          None,
          KeyCondition("runId", S(runId), Some("recordKey"), Some("LOAD#")),
          limit,
          None
        )
      )
      .result
      .flatMap { page =>
        val decoded = page.items.map { it =>
          (for {
            rk <- Item.str(it, "recordKey")
            parts = rk.split("#", -1).toVector
            if parts.size == 3
            uri <- Item.str(it, "sourceUri")
          } yield LoadClaimRecord(parts(1), parts(2), uri))
            .toRight(StorageError.Corrupt("load claim item is malformed"))
        }
        decoded.collectFirst { case Left(e) => e }.toLeft(decoded.collect { case Right(c) => c })
      }

  /**
   * Run IDs of one pipeline stage (access pattern RL4) through the sparse KEYS_ONLY `byStage`
   * index: only key attributes come back, so only `runId` is read.
   */
  def runsOfStage(stage: String, limit: Int): Either[StorageError, Vector[String]] =
    retrier
      .run(_ =>
        store.query(
          T,
          Some("byStage"),
          KeyCondition("pipelineStage", S(stage), None, None),
          limit,
          None
        )
      )
      .result
      .map(_.items.flatMap(Item.str(_, "runId")))
}

/**
 * EntityLinkCache: one immutable item per (mention, policy version, ER run) built from a validated
 * MatchDecision. `targetId` is written only for ACCEPTED decisions, which makes the `byTarget`
 * index sparse: it lists exactly the mentions accepted for a researcher.
 */
final class EntityLinkCacheRepository(store: DynamoStore, retrier: Retrier) {
  private val T = LogicalTable.EntityLinkCache

  def toItem(d: MatchDecision): Either[StorageError, Item] =
    Records.encode(d).map { json =>
      val base: Item = Map(
        "sourceId" -> S(d.sourceId),
        "policyRun" -> S(s"${d.policyVersion}#${d.runId}"),
        "decision" -> S(d.decision.wire),
        "candidateTargetId" -> S(d.targetId),
        "decisionJson" -> S(json),
        ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json))
      )
      if (d.decision == MatchOutcome.Accepted)
        base ++ Map(
          "targetId" -> S(d.targetId),
          "targetSortKey" -> S(s"${d.policyVersion}#${d.runId}#${d.sourceId}")
        )
      else base
    }

  def put(d: MatchDecision): Either[StorageError, WriteOutcome] =
    toItem(d).flatMap(ImmutableWrites.put(store, retrier, T, _))

  def get(
      sourceId: String,
      policyVersion: String,
      runId: String
  ): Either[StorageError, Option[MatchDecision]] =
    retrier
      .run(_ =>
        store.getItem(T, Map("sourceId" -> S(sourceId), "policyRun" -> S(s"$policyVersion#$runId")))
      )
      .result
      .flatMap {
        case None => Right(None)
        case Some(it) =>
          Records.verified(it, "decisionJson").flatMap(Records.decode[MatchDecision]).map(Some(_))
      }

  /**
   * Every decision for one mention under one policy version, one per ER run (access pattern EL2,
   * `begins_with <policyVersion>#`), verified and decoded, at most `limit`.
   */
  def decisionsForMention(
      sourceId: String,
      policyVersion: String,
      limit: Int
  ): Either[StorageError, Vector[MatchDecision]] =
    retrier
      .run(_ =>
        store.query(
          T,
          None,
          KeyCondition("sourceId", S(sourceId), Some("policyRun"), Some(s"$policyVersion#")),
          limit,
          None
        )
      )
      .result
      .flatMap { page =>
        val decoded =
          page.items.map(it =>
            Records.verified(it, "decisionJson").flatMap(Records.decode[MatchDecision])
          )
        decoded.collectFirst { case Left(e) => e }.toLeft(decoded.collect { case Right(d) => d })
      }

  /** Mentions accepted for a researcher under one policy and run, at most `limit`. */
  def acceptedMentions(
      researcherId: String,
      policyVersion: String,
      runId: String,
      limit: Int
  ): Either[StorageError, Vector[String]] =
    retrier
      .run(_ =>
        store.query(
          T,
          Some("byTarget"),
          KeyCondition(
            "targetId",
            S(researcherId),
            Some("targetSortKey"),
            Some(s"$policyVersion#$runId#")
          ),
          limit,
          None
        )
      )
      .result
      .map(_.items.flatMap(Item.str(_, "sourceId")))
}

object QuerySessionRepository {

  /** The repository with the TTL of `core` DynamoDbConfig `dynamodb.querySessionTtlSeconds`. */
  def fromConfig(
      store: DynamoStore,
      retrier: Retrier,
      clock: Clock,
      cfg: scholarchain.core.config.DynamoDbConfig
  ): QuerySessionRepository =
    new QuerySessionRepository(store, retrier, clock, cfg.querySessionTtlSeconds.toLong)
}

/**
 * QuerySession: the plan and the answer of one query, each written once. TTL (`expiresAt`, epoch
 * seconds) is set because session copies are disposable; DynamoDB deletes expired items lazily, so
 * reads filter expired items themselves. The TTL comes from configuration
 * ([[QuerySessionRepository.fromConfig]]).
 */
final class QuerySessionRepository(
    store: DynamoStore,
    retrier: Retrier,
    clock: Clock,
    ttlSeconds: Long
) {
  require(
    ttlSeconds >= 3600L && ttlSeconds <= 400L * 86400L,
    "ttlSeconds must be within 1 hour..400 days"
  )
  private val T = LogicalTable.QuerySession

  private def item(queryId: String, recordKey: String, json: String): Item = {
    val now = clock.nowMillis() / 1000L
    Map(
      "queryId" -> S(queryId),
      "recordKey" -> S(recordKey),
      "payload" -> S(json),
      ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json)),
      "createdAt" -> AttrValue.n(now),
      "expiresAt" -> AttrValue.n(now + ttlSeconds)
    )
  }

  def putPlan(plan: QueryPlan): Either[StorageError, WriteOutcome] =
    Records.encode(plan).flatMap(j =>
      ImmutableWrites.put(store, retrier, T, item(plan.queryId, "PLAN", j))
    )

  def putAnswer(answer: AnswerResponse): Either[StorageError, WriteOutcome] =
    Records.encode(answer).flatMap(j =>
      ImmutableWrites.put(store, retrier, T, item(answer.queryId, "ANSWER", j))
    )

  private def live(queryId: String, recordKey: String): Either[StorageError, Option[String]] =
    retrier.run(_ =>
      store.getItem(T, Map("queryId" -> S(queryId), "recordKey" -> S(recordKey)))
    ).result.flatMap {
      case None => Right(None)
      case Some(it) if Item.long(it, "expiresAt").exists(_ <= clock.nowMillis() / 1000L) =>
        Right(None)
      case Some(it) => Records.verified(it, "payload").map(Some(_))
    }

  def getPlan(queryId: String): Either[StorageError, Option[QueryPlan]] =
    live(queryId, "PLAN").flatMap(o =>
      o.map(Records.decode[QueryPlan](_).map(Some(_))).getOrElse(Right(None))
    )

  def getAnswer(queryId: String): Either[StorageError, Option[AnswerResponse]] =
    live(queryId, "ANSWER").flatMap(o =>
      o.map(Records.decode[AnswerResponse](_).map(Some(_))).getOrElse(Right(None))
    )
}

/** One evidence item and the committed bundle it was read from ([[EvidenceBundleRepository]]). */
final case class LocatedEvidence(bundleId: String, item: EvidenceItem)

object EvidenceBundleRepository {

  /**
   * The attribute that puts an `EV#` item into the sparse `byEvidence` index. Only evidence items
   * carry it (headers and query audit items do not), so the index lists exactly the (evidence ID,
   * bundle ID) pairs.
   */
  val EvidenceIdAttr = "evidenceId"

  /**
   * Self-imposed bound of [[EvidenceBundleRepository.evidenceItemById]]: at most this many
   * candidate bundles (index entries) are examined for one evidence ID. Not an environment value:
   * it bounds the work of one lookup, like `NeptuneCsvRowsPerFileCap`. Only uncommitted bundles
   * (EV# items written, HEADER missing after a crash) are skipped, so a committed bundle is found
   * within the first candidates in practice.
   */
  val MaxEvidenceCandidates = 25

  /** Index entries read per `byEvidence` Query page. */
  val EvidenceCandidatePage = 10
}

/**
 * EvidenceBundle: an audit record, never overwritten and never expired. One `HEADER` item (the
 * commit marker, written last) plus one `EV#<evidenceId>` item per evidence item, so a bundle never
 * approaches the item size limit as a whole. A reader ignores a bundle without its header.
 */
final class EvidenceBundleRepository(store: DynamoStore, retrier: Retrier) {
  private val T = LogicalTable.EvidenceBundle
  import EvidenceBundleRepository.{EvidenceCandidatePage, EvidenceIdAttr, MaxEvidenceCandidates}

  /**
   * One evidence item by its evidence ID alone (access pattern EB5, then EB2), for
   * `GET /v1/evidence/{evidenceId}` without a bundle or query.
   *
   * Evidence IDs are content-derived (`ev-` hash of evidence type, reference ID and producing run),
   * so the same ID appears in the bundle of every query that cited the same evidence, and the
   * bundle-specific fields (score, rank) can differ between them. Determinism rule: the item is
   * read from the '''first committed bundle in ascending bundle-ID order''' (DynamoDB orders the
   * `byEvidence` sort key `bundleId` by UTF-8 bytes, which is `IdOrdering`); bundles whose HEADER
   * is missing (uncommitted) are skipped. The same stored data therefore always yields the same
   * answer, independent of write order or of which query asks. Callers that need the item as one
   * particular query saw it use [[evidenceItem]] with that query's bundle ID.
   *
   * Bounds: at most [[EvidenceBundleRepository.MaxEvidenceCandidates]] index entries are examined,
   * read in pages of [[EvidenceBundleRepository.EvidenceCandidatePage]]; if that many are all
   * uncommitted and more remain, the lookup is LIMIT_EXCEEDED instead of an unbounded scan.
   * Consistency: the GSI is eventually consistent, so a bundle committed moments ago may not be
   * visible yet (None); the item itself is read with a strongly consistent GetItem. Returns None
   * when the ID is in no committed bundle; INVALID_REQUEST for a malformed ID; CORRUPT when the
   * stored item does not verify or names another evidence ID.
   */
  def evidenceItemById(evidenceId: String): Either[StorageError, Option[LocatedEvidence]] =
    if (!scholarchain.core.ids.EvidenceId.isValid(evidenceId))
      Left(StorageError.Invalid("malformed evidence ID"))
    else {
      var start: Option[Item] = None
      var examined = 0
      var result: Option[Either[StorageError, Option[LocatedEvidence]]] = None
      while (result.isEmpty) {
        val pageLimit = math.min(EvidenceCandidatePage, MaxEvidenceCandidates - examined)
        retrier
          .run(_ =>
            store.query(
              T,
              Some("byEvidence"),
              KeyCondition(EvidenceIdAttr, S(evidenceId), None, None),
              pageLimit,
              start
            )
          )
          .result match {
          case Left(e) => result = Some(Left(e))
          case Right(page) =>
            val candidates = page.items.flatMap(Item.str(_, "bundleId"))
            if (candidates.size != page.items.size)
              result = Some(Left(StorageError.Corrupt("byEvidence entry without bundleId")))
            else {
              val it = candidates.iterator
              while (result.isEmpty && it.hasNext) {
                val bundleId = it.next()
                examined += 1
                evidenceItem(bundleId, evidenceId) match {
                  case Left(e) => result = Some(Left(e))
                  case Right(None) => () // uncommitted bundle: skip
                  case Right(Some(item)) if item.evidenceId != evidenceId =>
                    result = Some(Left(StorageError.Corrupt(
                      s"bundle $bundleId: item EV#$evidenceId holds ${item.evidenceId}"
                    )))
                  case Right(Some(item)) =>
                    result = Some(Right(Some(LocatedEvidence(bundleId, item))))
                }
              }
              if (result.isEmpty) {
                start = page.lastEvaluatedKey
                if (start.isEmpty) result = Some(Right(None))
                else if (examined >= MaxEvidenceCandidates)
                  result = Some(Left(StorageError.LimitExceeded(
                    s"evidence $evidenceId: the first $MaxEvidenceCandidates bundles are uncommitted"
                  )))
              }
            }
        }
      }
      result.get
    }

  def put(bundle: EvidenceBundle): Either[StorageError, WriteOutcome] =
    for {
      json <- Records.encode(bundle)
      evidence = bundle.graphEvidence.map("graph" -> _) ++
        bundle.semanticContext.map("semantic" -> _)
      outcomes <- evidence.zipWithIndex.foldLeft[Either[
        StorageError,
        Vector[WriteOutcome]
      ]](Right(Vector.empty)) {
        case (acc, ((section, e), i)) =>
          acc.flatMap(done =>
            Records.encode(e).flatMap { ej =>
              ImmutableWrites
                .put(
                  store,
                  retrier,
                  T,
                  Map(
                    "bundleId" -> S(bundle.bundleId),
                    "recordKey" -> S(s"EV#${e.evidenceId}"),
                    EvidenceBundleRepository.EvidenceIdAttr -> S(e.evidenceId),
                    "section" -> S(section),
                    "position" -> AttrValue.n(i),
                    "evidenceJson" -> S(ej),
                    ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(ej))
                  )
                )
                .map(done :+ _)
            }
          )
      }
      header <- ImmutableWrites.put(
        store,
        retrier,
        T,
        Map(
          "bundleId" -> S(bundle.bundleId),
          "recordKey" -> S("HEADER"),
          "queryId" -> S(bundle.queryId),
          "graphRunId" -> S(bundle.graphRunId),
          "builderVersion" -> S(bundle.builderVersion),
          "resolvedResearcherIds" -> L(bundle.resolvedResearcherIds.map(S(_))),
          "evidenceIds" -> L(bundle.evidenceIds.map(S(_))),
          "evidenceCount" -> AttrValue.n(bundle.evidenceIds.size),
          "bundleJsonHash" -> S(ContentHash.ofText(json)),
          ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json))
        )
      )
    } yield
      if (header == WriteOutcome.Created || outcomes.contains(WriteOutcome.Created))
        WriteOutcome.Created
      else WriteOutcome.Unchanged

  def get(bundleId: String): Either[StorageError, Option[EvidenceBundle]] =
    retrier.run(_ =>
      store.getItem(T, Map("bundleId" -> S(bundleId), "recordKey" -> S("HEADER")))
    ).result.flatMap {
      case None => Right(None)
      case Some(h) =>
        for {
          count <-
            Item.long(h, "evidenceCount").toRight(StorageError.Corrupt("evidenceCount missing"))
          items <- readItems(bundleId, count.toInt)
          graph <- decodeSection(items, "graph")
          semantic <- decodeSection(items, "semantic")
          bundle = EvidenceBundle(
            EvidenceBundle.SchemaVersion,
            bundleId,
            Item.str(h, "queryId").getOrElse(""),
            Item.str(h, "graphRunId").getOrElse(""),
            Item.str(h, "builderVersion").getOrElse(""),
            h.get("resolvedResearcherIds").collect { case L(vs) =>
              vs.collect { case S(s) => s }
            }.getOrElse(Vector.empty),
            graph,
            semantic
          )
          json <- Records.encode(bundle).left.map(e => StorageError.Corrupt(e.message))
          _ <-
            if (Item.str(h, "bundleJsonHash").contains(ContentHash.ofText(json))) Right(())
            else Left(StorageError.Corrupt(s"bundle $bundleId does not match its header hash"))
        } yield Some(bundle)
    }

  /**
   * One evidence item of a committed bundle (access pattern EB2). A bundle without its HEADER (the
   * commit marker) is not readable, so the header is checked first.
   */
  def evidenceItem(
      bundleId: String,
      evidenceId: String
  ): Either[StorageError, Option[EvidenceItem]] =
    retrier.run(_ =>
      store.getItem(T, Map("bundleId" -> S(bundleId), "recordKey" -> S("HEADER")))
    ).result.flatMap {
      case None => Right(None)
      case Some(_) =>
        retrier.run(_ =>
          store.getItem(T, Map("bundleId" -> S(bundleId), "recordKey" -> S(s"EV#$evidenceId")))
        ).result.flatMap {
          case None => Right(None)
          case Some(it) =>
            Records.verified(it, "evidenceJson").flatMap(Records.decode[EvidenceItem]).map(Some(_))
        }
    }

  def bundlesForQuery(queryId: String, limit: Int): Either[StorageError, Vector[String]] =
    retrier
      .run(_ =>
        store.query(
          T,
          Some("byQuery"),
          KeyCondition("queryId", S(queryId), None, None),
          limit,
          None
        )
      )
      .result
      .map(_.items.flatMap(Item.str(_, "bundleId")))

  private def readItems(bundleId: String, count: Int): Either[StorageError, Vector[Item]] = {
    var acc = Vector.empty[Item]
    var start: Option[Item] = None
    var err: Option[StorageError] = None
    var done = count == 0
    while (!done && err.isEmpty) {
      retrier
        .run(_ =>
          store.query(
            T,
            None,
            KeyCondition("bundleId", S(bundleId), Some("recordKey"), Some("EV#")),
            count - acc.size,
            start
          )
        )
        .result match {
        case Left(e) => err = Some(e)
        case Right(page) =>
          acc = acc ++ page.items
          start = page.lastEvaluatedKey
          done = start.isEmpty || acc.size >= count
      }
    }
    err.toLeft(acc).flatMap(items =>
      if (items.size == count) Right(items)
      else Left(
        StorageError.Corrupt(s"bundle $bundleId: header names $count items, found ${items.size}")
      )
    )
  }

  private def decodeSection(
      items: Vector[Item],
      section: String
  ): Either[StorageError, Vector[EvidenceItem]] = {
    val decoded = items
      .filter(it => Item.str(it, "section").contains(section))
      .sortBy(it => Item.long(it, "position").getOrElse(Long.MaxValue))
      .map(it => Records.verified(it, "evidenceJson").flatMap(Records.decode[EvidenceItem]))
    decoded.collectFirst { case Left(e) => e }.toLeft(decoded.collect { case Right(e) => e })
  }
}

/** One registered artifact version (an S3 object, a load plan, a graph load into a cluster). */
final case class ArtifactRecord(
    artifactName: String,
    version: String,
    runId: String,
    uri: String,
    contentHash: String,
    schemaVersion: String,
    producer: String
)

/**
 * ArtifactRegistry: immutable `(artifactName, version)` records with a `byRun` index. Used, among
 * other things, to record which graph run a Neptune cluster holds (`neptune-graph/<cluster>`).
 */
final class ArtifactRegistryRepository(store: DynamoStore, retrier: Retrier) {
  private val T = LogicalTable.ArtifactRegistry
  private val NameGrammar = "[a-z0-9][a-z0-9/-]{0,199}"

  def put(a: ArtifactRecord): Either[StorageError, WriteOutcome] =
    if (!a.artifactName.matches(NameGrammar))
      Left(StorageError.Invalid(s"artifact name '${a.artifactName}'"))
    else if (a.version.trim.isEmpty || a.version.exists(_.isWhitespace))
      Left(StorageError.Invalid("artifact version"))
    else if (!RunId.isValid(a.runId)) Left(StorageError.Invalid(s"run ID '${a.runId}'"))
    else if (!ContentHash.isValid(a.contentHash)) Left(StorageError.Invalid("content hash"))
    else if (!VersionLabel.isValid(a.schemaVersion)) Left(StorageError.Invalid("schema version"))
    else {
      val payload = Vector(
        a.artifactName,
        a.version,
        a.runId,
        a.uri,
        a.contentHash,
        a.schemaVersion,
        a.producer
      ).mkString("\u0000")
      ImmutableWrites.put(
        store,
        retrier,
        T,
        Map(
          "artifactName" -> S(a.artifactName),
          "version" -> S(a.version),
          "runId" -> S(a.runId),
          "artifactVersionKey" -> S(s"${a.artifactName}#${a.version}"),
          "uri" -> S(a.uri),
          "artifactHash" -> S(a.contentHash),
          "schemaVersion" -> S(a.schemaVersion),
          "producer" -> S(a.producer),
          ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(payload))
        )
      )
    }

  /** One version of an artifact (access pattern AR1). */
  def get(artifactName: String, version: String): Either[StorageError, Option[ArtifactRecord]] =
    retrier
      .run(_ =>
        store.getItem(T, Map("artifactName" -> S(artifactName), "version" -> S(version)))
      )
      .result
      .flatMap {
        case None => Right(None)
        case Some(it) =>
          fromItem(
            it
          ).toRight(StorageError.Corrupt(s"artifact $artifactName $version is malformed"))
            .map(Some(_))
      }

  def versions(artifactName: String, limit: Int): Either[StorageError, Vector[ArtifactRecord]] =
    retrier
      .run(_ =>
        store.query(T, None, KeyCondition("artifactName", S(artifactName), None, None), limit, None)
      )
      .result
      .map(_.items.flatMap(fromItem))

  def byRun(runId: String, limit: Int): Either[StorageError, Vector[ArtifactRecord]] =
    retrier
      .run(_ =>
        store.query(T, Some("byRun"), KeyCondition("runId", S(runId), None, None), limit, None)
      )
      .result
      .map(_.items.flatMap(fromItem))

  private def fromItem(it: Item): Option[ArtifactRecord] =
    for {
      n <- Item.str(it, "artifactName")
      v <- Item.str(it, "version")
      r <- Item.str(it, "runId")
      u <- Item.str(it, "uri")
      h <- Item.str(it, "artifactHash")
      s <- Item.str(it, "schemaVersion")
      p <- Item.str(it, "producer")
    } yield ArtifactRecord(n, v, r, u, h, s, p)
}

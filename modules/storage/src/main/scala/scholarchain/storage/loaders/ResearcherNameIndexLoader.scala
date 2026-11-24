package scholarchain.storage.loaders

import java.nio.charset.StandardCharsets

import scala.util.control.NonFatal

import scholarchain.core.ids.{
  ContentHash,
  IdOrdering,
  NameKey,
  ResearcherId,
  RunId,
  SnapshotDate,
  VersionLabel
}
import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.model.{
  CanonicalResearcher,
  GraphNodeType,
  MatchDecision,
  MatchEntityKind,
  MatchOutcome,
  Provenance,
  SourceSnapshot
}
import scholarchain.core.validation.{Validator, ViolationCode}
import scholarchain.storage.common.{
  BoundedParallel,
  RejectCode,
  RejectedRecord,
  Retrier,
  StorageError,
  StoreCallCounts,
  StoreCallStats,
  WriteConcurrency
}
import scholarchain.storage.dynamodb.{
  DynamoStore,
  ImmutableWrites,
  Item,
  LogicalTable,
  NameIndexKeys,
  ResearcherAffiliation,
  ResearcherNameCandidate,
  ResearcherNameIndex,
  ResearcherNameMarker,
  TableDesigns,
  WriteOutcome
}
import scholarchain.storage.rows.{RowError, RowSource, SourceRow, SparkExportRows}
import scholarchain.storage.s3.{ObjectMetadata, ObjectStore, PutOutcome, S3Layout, S3Zone}
import upickle.default.{macroRW, Reader, ReadWriter}

/**
 * Institution names for affiliations: the Spark `graph-nodes` dataset (`graph-node-v1`) of one
 * graph run. Only `Institution` rows are read; each must decode and validate as a `core` GraphNode
 * of that run and carry a non-blank `name` property.
 */
final case class InstitutionNameSource(graphRunId: String, nodes: RowSource)

/**
 * The inputs of one name-index load: the entity-resolution outputs of one ER run under one ER
 * policy (`researchers/` as `core` CanonicalResearcher, `assignments/` as `core` MatchDecision, one
 * per author mention), the URI the researchers dataset was read from, and optionally the
 * institution names.
 */
final case class NameIndexInput(
    erPolicyVersion: String,
    erRunId: String,
    researchers: RowSource,
    assignments: RowSource,
    researchersUri: String,
    institutionNames: Option[InstitutionNameSource]
)

/**
 * Bounds of a name-index load: `maxIdsPerList` caps every list a candidate stores (source IDs,
 * OpenAlex author IDs, affiliations, name keys), keeping each item far below DynamoDB's 400 KB item
 * limit; `maxRecords` caps the rows read from each input (a larger input is refused, never loaded
 * partially; from `storageRuntime.load.maxRecords`).
 */
final case class NameIndexBounds private (maxIdsPerList: Int, maxRecords: Int)

object NameIndexBounds {
  val HardMaxIdsPerList = 1000

  /**
   * Most name keys one excluded researcher (or row) may be marked under. More is LIMIT_EXCEEDED for
   * the whole load: a researcher that cannot be marked under every key it has is never left
   * partially marked.
   */
  val HardMaxMarkerKeys = 1000

  def of(maxIdsPerList: Int, maxRecords: Int): Either[String, NameIndexBounds] =
    if (maxIdsPerList < 1 || maxIdsPerList > HardMaxIdsPerList)
      Left(s"maxIdsPerList must be within 1..$HardMaxIdsPerList")
    else if (maxRecords < 1) Left("maxRecords must be >= 1")
    else Right(NameIndexBounds(maxIdsPerList, maxRecords))
}

/**
 * The candidates of one load (researcher-ID order), the markers of every excluded researcher or
 * researcher row (ordered by name key, then marker ID), every refused record or name (integrity
 * rejects, counted against `--max-rejects`), and the policy exclusions (researcher-ID order; never
 * rejects, see [[NameIndexExclusion]]).
 */
final case class NameIndexBuild(
    candidates: Vector[ResearcherNameCandidate],
    markers: Vector[ResearcherNameMarker],
    rejects: Vector[RejectedRecord],
    exclusions: Vector[NameIndexExclusion] = Vector.empty
)

/** How many of an excluded researcher's assignment decisions have one non-ACCEPTED outcome. */
final case class ExcludedOutcomeCount(outcome: String, assignments: Int)

object ExcludedOutcomeCount {
  implicit val rw: ReadWriter[ExcludedOutcomeCount] = macroRW
}

/**
 * A researcher excluded from the name index by the entity-resolution policy, not by a data or
 * contract fault (schema `storage-name-index-exclusion-v1`). Today the only reason is NOT_ACCEPTED:
 * the researcher's assignment decisions are complete (exactly `mentionCount`, none missing, none
 * conflicting) and at least one of them is CONFLICT, REJECTED or UNRESOLVED (for example a mention
 * whose ORCID the ER over-merge guard found contested). Such a researcher is not a candidate and is
 * marked under each of its name keys exactly like any other exclusion (`researcher-name-marker-v1`,
 * reason NOT_ACCEPTED), but it is not a reject: it does not count against `--max-rejects`.
 *
 * Fields: `outcomes` the non-ACCEPTED decisions by outcome (outcome order); `notAcceptedMentionIds`
 * their mention IDs (canonical order, at most `maxIdsPerList`) and `notAcceptedMentionCount` how
 * many there are; `markerCount` the name keys it is marked under; `erPolicyVersion`, `erRunId`,
 * `sourceUri` the load's ER policy, run and researchers dataset; `provenance` the researcher's
 * source datasets, its ID as source record, the ER run, this producer and version, and the hash of
 * the researcher record.
 */
final case class NameIndexExclusion(
    schemaVersion: String,
    target: String,
    dataset: String,
    researcherId: String,
    reason: String,
    outcomes: Vector[ExcludedOutcomeCount],
    mentionCount: Long,
    notAcceptedMentionIds: Vector[String],
    notAcceptedMentionCount: Int,
    markerCount: Int,
    erPolicyVersion: String,
    erRunId: String,
    sourceUri: String,
    provenance: Provenance
)

object NameIndexExclusion {
  val SchemaVersion = "storage-name-index-exclusion-v1"
  implicit val rw: ReadWriter[NameIndexExclusion] = macroRW

  /** The non-ACCEPTED assignment outcomes, in report order. */
  val Outcomes: Vector[String] =
    Vector(MatchOutcome.Conflict, MatchOutcome.Rejected, MatchOutcome.Unresolved).map(_.wire)

  /** JSON Lines, one exclusion per line, in the order given. */
  def toJsonLines(es: Vector[NameIndexExclusion]): String =
    es.map(e => upickle.default.write(e)).mkString("", "\n", if (es.isEmpty) "" else "\n")

  /** Excluded researchers per outcome: a researcher counts once under every outcome it has. */
  def researchersByOutcome(es: Vector[NameIndexExclusion]): Vector[(String, Int)] =
    Outcomes.map(o => o -> es.count(_.outcomes.exists(_.outcome == o)))

  /** Non-ACCEPTED assignment decisions of the excluded researchers, per outcome. */
  def assignmentsByOutcome(es: Vector[NameIndexExclusion]): Vector[(String, Int)] =
    Outcomes.map(o => o -> es.flatMap(_.outcomes).filter(_.outcome == o).map(_.assignments).sum)
}

/**
 * Writes the policy exclusions of a name-index load to the reports zone (JSON Lines, researcher-ID
 * order, put-if-absent: a rerun with the same exclusions is a no-op), at
 * `reports/storage-load/run=<erRunId>/rejects/<target>.exclusions.jsonl` ([[S3Layout.exclusions]]).
 */
object NameIndexExclusionReport {
  def write(
      objects: ObjectStore,
      layout: S3Layout,
      runId: String,
      target: String,
      exclusions: Vector[NameIndexExclusion]
  ): Either[StorageError, PutOutcome] = {
    val ordered = exclusions.sortBy(_.researcherId)(IdOrdering)
    val bytes = NameIndexExclusion.toJsonLines(ordered).getBytes(StandardCharsets.UTF_8)
    for {
      loc <- layout.exclusions(runId, target).left.map(StorageError.Invalid(_))
      out <- objects.putIfAbsent(
        loc,
        bytes,
        ObjectMetadata(
          ContentHash.ofBytes(bytes),
          NameIndexExclusion.SchemaVersion,
          runId,
          "application/x-ndjson",
          Vector(s"${S3Zone.Reports.prefix}:$target")
        )
      )
    } yield out
  }
}

/**
 * Builds name-index candidates from entity-resolution outputs. Pure: no store is touched.
 *
 * Rules (nothing is defaulted, every refusal is a reject with a stable code, except the policy
 * exclusions of the ACCEPTED-only rule, which are listed apart and are not rejects):
 *   - Assignments: each row must decode and validate as a `core` MatchDecision (MALFORMED_ROW,
 *     CONTRACT_VIOLATION or MISSING_PROVENANCE otherwise), be a RESEARCHER decision, and belong to
 *     the load's ER run (RUN_MISMATCH) and policy (POLICY_MISMATCH). Identical duplicates collapse;
 *     two different decisions for one mention are CONFLICTING_DUPLICATE and taint their
 *     researchers. A decision whose researcher is not in the researchers dataset is
 *     MISSING_ENDPOINT.
 *   - Researchers: each row must decode and validate as a `core` CanonicalResearcher of the load's
 *     run (`provenance.runId`) and policy (`resolutionPolicyVersion`); different records with one
 *     researcher ID are CONFLICTING_DUPLICATE.
 *   - ACCEPTED only: a researcher is indexed only when it has exactly `mentionCount` assignment
 *     decisions and every one is ACCEPTED. In this order: a tainted researcher is
 *     CONFLICTING_DUPLICATE; a missing or surplus decision is DECISIONS_INCOMPLETE (also when some
 *     decisions are not ACCEPTED: an integrity fault is never hidden behind a policy outcome);
 *     otherwise any CONFLICT, REJECTED or UNRESOLVED assignment makes the researcher a policy
 *     exclusion with reason NOT_ACCEPTED ([[NameIndexExclusion]], in `exclusions`, not in
 *     `rejects`). Such a researcher is not a candidate.
 *   - Names: the keys are `core` NameKey.of of the display name and every name variant. A name
 *     without a key, or whose key exceeds ResearcherNameIndex.MaxNameKeyBytes, is not indexed
 *     (NAME_KEY_UNAVAILABLE, the candidate is still written). More distinct keys than
 *     `maxIdsPerList` is OVERSIZE (not a candidate).
 *   - Markers (`researcher-name-marker-v1`): everything excluded from candidacy whose name keys are
 *     known leaves one [[ResearcherNameMarker]] under each of those keys, with the exclusion's
 *     reject code (NOT_ACCEPTED for a policy exclusion) as `reason`, so a lookup of the name
 *     reveals the excluded homonym:
 *     - a decoded researcher of the run that is NOT_ACCEPTED, DECISIONS_INCOMPLETE,
 *       CONFLICTING_DUPLICATE (a tainted mention, or several differing records with its ID),
 *       OVERSIZE, or whose candidate does not validate (`markerId` = researcher ID);
 *     - a researcher row of another run or policy (RUN_MISMATCH, POLICY_MISMATCH), or a row that
 *       does not decode or validate (MALFORMED_ROW, CONTRACT_VIOLATION, MISSING_PROVENANCE) but
 *       still has a readable `displayName` or `nameVariants` (`markerId` = `row:<row hash>`;
 *       `researcherId` only when the row's ID is valid);
 *     - at write time, a candidate refused by the table (EXISTING_CONFLICT, OVERSIZE): see
 *       [[ResearcherNameIndexLoader]]. A marker needs the excluded record's source datasets as
 *       provenance (never defaulted). An excluded record or row whose name keys are known but that
 *       cannot be marked (its `provenance.sources` are unreadable, or its marker does not validate:
 *       MARKER_UNAVAILABLE) refuses the whole build (INVALID_REQUEST naming every such record),
 *       because a homonym of an unmarked exclusion would otherwise resolve as unique. Rows rejected
 *       before any name key is known (an unreadable row, a row without a readable name, a decision
 *       of an unknown researcher, a name without a key) cannot collide on a name key: they stay
 *       counted in the rejects and do not refuse the load. An excluded researcher with more than
 *       NameIndexBounds.HardMaxMarkerKeys keys refuses the load (LIMIT_EXCEEDED), so no researcher
 *       is ever partially marked. Either refusal happens before anything is written.
 *   - Affiliations: the ER record's institution IDs, with the name of the institution-name source
 *     when it has exactly one name for the ID (different names for one ID are CONFLICTING_DUPLICATE
 *     and leave the name None).
 */
object ResearcherNameIndexBuilder {
  val Target = "dynamodb-researcher-name-index"
  val Producer = "storage.researcher-name-index"

  /** At most this many refused records are named in a refusal message. */
  val MaxListedInError = 20

  private def utf8(s: String): Int = s.getBytes(StandardCharsets.UTF_8).length

  private def str(row: SourceRow, field: String): Option[String] =
    row.value.objOpt.flatMap(_.get(field)).flatMap(_.strOpt)

  /** The readable names of a raw researcher row (`displayName`, `nameVariants`), for markers. */
  private def rawNames(row: SourceRow): Vector[String] = {
    val o = row.value.objOpt
    o.flatMap(_.get("displayName")).flatMap(_.strOpt).toVector ++
      o.flatMap(_.get("nameVariants")).flatMap(_.arrOpt).toVector.flatMap(_.toVector)
        .flatMap(_.strOpt)
  }

  /** The `provenance.sources` of a raw row, when they decode as valid source snapshots. */
  private def rawSources(row: SourceRow): Option[Vector[SourceSnapshot]] =
    row.value.objOpt.flatMap(_.get("provenance")).flatMap(_.objOpt).flatMap(_.get("sources"))
      .flatMap { v =>
        try Some(upickle.default.read[Vector[SourceSnapshot]](v))
        catch { case NonFatal(_) => None }
      }
      .filter(ss => ss.nonEmpty && ss.forall(x => x != null && SnapshotDate.isValid(x.snapshot)))

  /** The indexable keys of some names: defined `name-key-v1` keys within the key bound. */
  private def keysOf(names: Vector[String]): Vector[String] =
    IdOrdering.canonicalSet(
      names.flatMap(NameKey.of).filter(k => utf8(k) <= ResearcherNameIndex.MaxNameKeyBytes)
    )

  private def decode[A](row: SourceRow, keyField: String)(implicit
      r: Reader[A],
      v: Validator[A]
  ): Either[RowError, A] = {
    val key = str(row, keyField).getOrElse(row.location)
    val run = str(row, "runId").orElse(
      row.value.objOpt.flatMap(_.get("provenance")).flatMap(_.objOpt).flatMap(_.get("runId"))
        .flatMap(_.strOpt)
    )
    val result =
      try CoreJson.decodeValue[A](row.value)
      catch { case NonFatal(e) => Left(CodecError.Malformed(e.getClass.getSimpleName)) }
    // An object row whose `provenance` is absent or null is MISSING_PROVENANCE whether the codec
    // stops at the missing field (Malformed) or the validator reports it (Invalid).
    val provenanceAbsent =
      row.value.objOpt.exists(o => o.get("provenance").forall(_ == ujson.Null))
    result.left.map {
      case CodecError.Malformed(m) if provenanceAbsent =>
        RowError(key, Vector(RejectCode.MissingProvenance), m, run, Some(row.payloadHash))
      case CodecError.Malformed(m) =>
        RowError(key, Vector(RejectCode.MalformedRow), m, run, Some(row.payloadHash))
      case CodecError.Invalid(vs) =>
        val code =
          if (vs.exists(_.code == ViolationCode.MissingProvenance)) RejectCode.MissingProvenance
          else RejectCode.ContractViolation
        RowError(
          key,
          Vector(code),
          vs.map(x => s"${x.path}=${x.code}").distinct.sorted.mkString(","),
          run,
          Some(row.payloadHash)
        )
    }
  }

  /**
   * Streams at most `limit` rows of `rows`; a row beyond them marks the input as over the bound
   * (LIMIT_EXCEEDED, a partial input is never indexed). Rows are decoded as they stream and never
   * held: at the 50K scale (up to about 750,000 assignments) holding every parsed row would not fit
   * a loader task's heap (Phase 15 work order 09).
   */
  private final class Bounded(rows: RowSource, limit: Int) {
    private var n = 0
    def over: Boolean = n > limit
    def error: StorageError =
      StorageError.LimitExceeded(
        s"${rows.dataset} exceeds maxRecords $limit; refusing a partial name index"
      )
    val iterator: Iterator[Either[RowError, SourceRow]] = {
      val it = rows.open()
      new Iterator[Either[RowError, SourceRow]] {
        def hasNext: Boolean =
          if (n < limit) it.hasNext
          else {
            if (n == limit && it.hasNext) n = limit + 1
            false
          }
        def next(): Either[RowError, SourceRow] =
          if (hasNext) { n += 1; it.next() }
          else throw new NoSuchElementException("no more rows within maxRecords")
      }
    }
  }

  def build(input: NameIndexInput, bounds: NameIndexBounds): Either[StorageError, NameIndexBuild] =
    if (!VersionLabel.isValid(input.erPolicyVersion))
      Left(StorageError.Invalid("malformed ER policy version"))
    else if (!RunId.isValid(input.erRunId)) Left(StorageError.Invalid("malformed ER run ID"))
    else if (input.institutionNames.exists(s => !RunId.isValid(s.graphRunId)))
      Left(StorageError.Invalid("malformed graph run ID of the institution names"))
    else {
      val researcherRows = new Bounded(input.researchers, bounds.maxRecords)
      val decisionRows = new Bounded(input.assignments, bounds.maxRecords)
      val nodeRows = input.institutionNames.map(s => new Bounded(s.nodes, bounds.maxRecords))
      val built = assemble(
        input,
        bounds,
        researcherRows.iterator,
        decisionRows.iterator,
        nodeRows.map(_.iterator).getOrElse(Iterator.empty)
      )
      // An input over the bound refuses the build whatever else was found, naming the first such
      // input in the order researchers, assignments, institution names. Nothing is written.
      (Vector(researcherRows, decisionRows) ++ nodeRows).find(_.over) match {
        case Some(b) => Left(b.error)
        case None => built
      }
    }

  private def assemble(
      input: NameIndexInput,
      bounds: NameIndexBounds,
      researcherRows: Iterator[Either[RowError, SourceRow]],
      decisionRows: Iterator[Either[RowError, SourceRow]],
      nodeRows: Iterator[Either[RowError, SourceRow]]
  ): Either[StorageError, NameIndexBuild] = {
    val policy = input.erPolicyVersion
    val run = input.erRunId
    val rejects = Vector.newBuilder[RejectedRecord]
    def reject(
        dataset: String,
        key: String,
        code: String,
        detail: String,
        h: Option[String]
    ): Unit = {
      rejects += RejectedRecord.of(Target, dataset, key, Vector(code), detail, Some(run), h); ()
    }
    val exclusions = Vector.newBuilder[NameIndexExclusion]
    def outcomeCounts(ds: Vector[MatchDecision]): String =
      ds.groupBy(_.decision.wire).toVector.sortBy(_._1).map { case (k, v) => s"$k=${v.size}" }
        .mkString(",")

    // ---- markers -----------------------------------------------------------------------------
    val markers = Vector.newBuilder[ResearcherNameMarker]
    var overflow: Option[StorageError] = None
    // Excluded records with name keys that cannot be marked: each refuses the whole build.
    val unmarkable = Vector.newBuilder[String]
    def unavailable(
        dataset: String,
        rejectKey: String,
        reason: String,
        detail: String,
        h: Option[String]
    ): Unit = {
      reject(dataset, rejectKey, RejectCode.MarkerUnavailable, detail, h)
      unmarkable += s"$rejectKey (excluded as $reason: $detail)"; ()
    }

    /**
     * Marks an excluded researcher or row under every indexable key of `names`. `rejectKey` is the
     * reject's record key; `contentHash` the hash of the excluded record (or raw row).
     */
    def mark(
        dataset: String,
        rejectKey: String,
        markerId: String,
        researcherId: Option[String],
        reason: String,
        names: Vector[String],
        sources: Option[Vector[SourceSnapshot]],
        contentHash: String,
        h: Option[String]
    ): Unit = {
      val keys = keysOf(names)
      if (keys.isEmpty) ()
      else if (keys.size > NameIndexBounds.HardMaxMarkerKeys) {
        if (overflow.isEmpty)
          overflow = Some(StorageError.LimitExceeded(
            s"$rejectKey has ${keys.size} name keys, above the marker bound " +
              s"${NameIndexBounds.HardMaxMarkerKeys}; refusing a name index that cannot mark it"
          ))
      } else
        sources match {
          case None =>
            unavailable(
              dataset,
              rejectKey,
              reason,
              "no readable source provenance for its name marker",
              h
            )
          case Some(src) =>
            val ms = keys.map(k =>
              ResearcherNameMarker(
                ResearcherNameMarker.SchemaVersion,
                k,
                markerId,
                researcherId,
                reason,
                policy,
                run,
                input.researchersUri,
                Provenance.canonical(
                  src,
                  Vector(markerId) ++ researcherId,
                  run,
                  Producer,
                  ResearcherNameIndex.Version,
                  Some(contentHash)
                )
              )
            )
            ms.map(CoreJson.encode(_)).collectFirst { case Left(e) => e } match {
              case Some(e) =>
                unavailable(
                  dataset,
                  rejectKey,
                  reason,
                  "marker does not validate: " +
                    e.violations.map(x => s"${x.path}=${x.code}").distinct.sorted.mkString(","),
                  h
                )
              case None => markers ++= ms
            }
        }
    }

    /** Marks a researcher row that was refused as a whole (`markerId` = `row:<row hash>`). */
    def markRow(dataset: String, rejectKey: String, reason: String, row: SourceRow): Unit =
      mark(
        dataset,
        rejectKey,
        ResearcherNameMarker.rowMarkerId(row.payloadHash),
        str(row, "researcherId").filter(ResearcherId.isValid),
        reason,
        rawNames(row),
        rawSources(row),
        row.payloadHash,
        Some(row.payloadHash)
      )

    /** Marks a decoded researcher of the run (`markerId` = researcher ID). */
    def markResearcher(r: CanonicalResearcher, reason: String): Unit =
      mark(
        input.researchers.dataset,
        r.researcherId,
        r.researcherId,
        Some(r.researcherId),
        reason,
        r.displayName +: r.nameVariants,
        Some(r.provenance.sources),
        ContentHash.ofText(CoreJson.writeUnchecked(r)),
        None
      )

    // ---- assignments -------------------------------------------------------------------------
    val ds = input.assignments.dataset
    val decisions = Vector.newBuilder[(MatchDecision, String)]
    decisionRows.foreach {
      case Left(e) => rejects += e.toReject(Target, ds)
      case Right(row) =>
        decode[MatchDecision](row, "sourceId") match {
          case Left(e) => rejects += e.toReject(Target, ds)
          case Right(d) if d.entityKind != MatchEntityKind.Researcher =>
            reject(
              ds,
              d.sourceId,
              RejectCode.ContractViolation,
              "not a RESEARCHER decision",
              Some(row.payloadHash)
            )
          case Right(d) if d.runId != run =>
            reject(
              ds,
              d.sourceId,
              RejectCode.RunMismatch,
              s"ER run ${d.runId}",
              Some(row.payloadHash)
            )
          case Right(d) if d.policyVersion != policy =>
            reject(
              ds,
              d.sourceId,
              RejectCode.PolicyMismatch,
              s"policy ${d.policyVersion}",
              Some(row.payloadHash)
            )
          case Right(d) => decisions += d -> row.payloadHash
        }
    }
    val byMention = decisions.result().groupBy(_._1.sourceId)
    val tainted = scala.collection.mutable.Set.empty[String]
    val perMention: Vector[MatchDecision] =
      byMention.toVector.sortBy(_._1)(IdOrdering).flatMap { case (mention, vs) =>
        val distinct = vs.map(_._1).distinct
        if (distinct.size == 1) distinct
        else {
          distinct.foreach(d => tainted += d.targetId)
          vs.foreach { case (_, h) =>
            reject(
              ds,
              mention,
              RejectCode.ConflictingDuplicate,
              s"${distinct.size} different decisions for one mention",
              Some(h)
            )
          }
          Vector.empty
        }
      }

    // ---- researchers -------------------------------------------------------------------------
    val rs = input.researchers.dataset
    val records = Vector.newBuilder[(CanonicalResearcher, String)]
    researcherRows.foreach {
      case Left(e) => rejects += e.toReject(Target, rs)
      case Right(row) =>
        decode[CanonicalResearcher](row, "researcherId") match {
          case Left(e) =>
            rejects += e.toReject(Target, rs)
            markRow(
              rs,
              e.recordKey,
              e.codes.find(ResearcherNameMarker.Reasons.contains)
                .getOrElse(RejectCode.ContractViolation),
              row
            )
          case Right(r) if r.provenance.runId != run =>
            reject(
              rs,
              r.researcherId,
              RejectCode.RunMismatch,
              s"ER run ${r.provenance.runId}",
              Some(row.payloadHash)
            )
            markRow(rs, r.researcherId, RejectCode.RunMismatch, row)
          case Right(r) if r.resolutionPolicyVersion != policy =>
            reject(
              rs,
              r.researcherId,
              RejectCode.PolicyMismatch,
              s"policy ${r.resolutionPolicyVersion}",
              Some(row.payloadHash)
            )
            markRow(rs, r.researcherId, RejectCode.PolicyMismatch, row)
          case Right(r) => records += r -> row.payloadHash
        }
    }
    val researchers: Map[String, CanonicalResearcher] =
      records.result().groupBy(_._1.researcherId).flatMap { case (rid, vs) =>
        val distinct = vs.map(_._1).distinct
        if (distinct.size == 1) Some(rid -> distinct.head)
        else {
          vs.foreach { case (_, h) =>
            reject(
              rs,
              rid,
              RejectCode.ConflictingDuplicate,
              s"${distinct.size} different researcher records",
              Some(h)
            )
          }
          // One marker per key for the ID, covering the names of every differing record.
          mark(
            rs,
            rid,
            rid,
            Some(rid),
            RejectCode.ConflictingDuplicate,
            distinct.flatMap(r => r.displayName +: r.nameVariants),
            Some(distinct.flatMap(_.provenance.sources)),
            ContentHash.ofText(
              distinct.map(r => ContentHash.ofText(CoreJson.writeUnchecked(r))).sorted.mkString(
                "\n"
              )
            ),
            None
          )
          None
        }
      }

    // ---- institution names -------------------------------------------------------------------
    val names: Map[String, String] = input.institutionNames match {
      case None => Map.empty
      case Some(src) =>
        val nd = src.nodes.dataset
        val found = Vector.newBuilder[(String, String)]
        nodeRows.foreach {
          case Left(e) => rejects += e.toReject(Target, nd)
          case Right(row) if !str(row, "nodeType").contains(GraphNodeType.Institution.wire) => ()
          case Right(row) =>
            SparkExportRows.graphNode(row) match {
              case Left(e) => rejects += e.toReject(Target, nd)
              case Right(n) if n.provenance.runId != src.graphRunId =>
                reject(
                  nd,
                  n.nodeId,
                  RejectCode.RunMismatch,
                  s"graph run ${n.provenance.runId}",
                  Some(row.payloadHash)
                )
              case Right(n) =>
                n.properties.get("name").filter(_.trim.nonEmpty) match {
                  case Some(name) => found += n.nodeId -> name
                  case None =>
                    reject(
                      nd,
                      n.nodeId,
                      RejectCode.MetadataMissing,
                      "institution has no name",
                      Some(row.payloadHash)
                    )
                }
            }
        }
        found.result().groupBy(_._1).flatMap { case (id, vs) =>
          val distinct = vs.map(_._2).distinct
          if (distinct.size == 1) Some(id -> distinct.head)
          else {
            reject(
              nd,
              id,
              RejectCode.ConflictingDuplicate,
              s"${distinct.size} different institution names",
              None
            )
            None
          }
        }
    }

    // ---- candidates --------------------------------------------------------------------------
    val byTarget = perMention.groupBy(_.targetId)
    byTarget.keys.toVector.filterNot(researchers.contains).sorted(IdOrdering).foreach { rid =>
      if (!tainted.contains(rid))
        byTarget(rid).foreach(d =>
          reject(ds, d.sourceId, RejectCode.MissingEndpoint, s"researcher $rid is not in $rs", None)
        )
    }
    val max = bounds.maxIdsPerList
    val candidates = researchers.keys.toVector.sorted(IdOrdering).flatMap { rid =>
      val r = researchers(rid)
      val mine = byTarget.getOrElse(rid, Vector.empty)
      val notAccepted = mine.filter(_.decision != MatchOutcome.Accepted)
      if (tainted.contains(rid)) {
        reject(
          rs,
          rid,
          RejectCode.ConflictingDuplicate,
          "a mention of this researcher has conflicting decisions",
          None
        )
        markResearcher(r, RejectCode.ConflictingDuplicate)
        None
      } else if (mine.isEmpty || mine.size.toLong != r.mentionCount) {
        // Integrity before policy: an incomplete researcher is a reject even when some of its
        // decisions are not ACCEPTED.
        val also =
          if (notAccepted.isEmpty) ""
          else s"; assignments not ACCEPTED: ${outcomeCounts(notAccepted)}"
        reject(
          rs,
          rid,
          RejectCode.DecisionsIncomplete,
          s"${mine.size} assignment decisions for ${r.mentionCount} mentions$also",
          None
        )
        markResearcher(r, RejectCode.DecisionsIncomplete)
        None
      } else if (notAccepted.nonEmpty) {
        // A policy exclusion, not a reject: marked exactly like any exclusion, listed apart.
        markResearcher(r, RejectCode.NotAccepted)
        val notAcceptedMentions = IdOrdering.canonicalSet(notAccepted.map(_.sourceId))
        exclusions += NameIndexExclusion(
          NameIndexExclusion.SchemaVersion,
          Target,
          rs,
          rid,
          RejectCode.NotAccepted,
          NameIndexExclusion.Outcomes.flatMap { o =>
            val n = notAccepted.count(_.decision.wire == o)
            Option.when(n > 0)(ExcludedOutcomeCount(o, n))
          },
          r.mentionCount,
          notAcceptedMentions.take(max),
          notAcceptedMentions.size,
          keysOf(r.displayName +: r.nameVariants).size,
          policy,
          run,
          input.researchersUri,
          Provenance.canonical(
            r.provenance.sources,
            Vector(rid),
            run,
            Producer,
            ResearcherNameIndex.Version,
            Some(ContentHash.ofText(CoreJson.writeUnchecked(r)))
          )
        )
        None
      } else {
        val keyed = (r.displayName +: r.nameVariants).distinct.map(n => n -> NameKey.of(n))
        keyed.foreach {
          case (_, None) =>
            reject(rs, rid, RejectCode.NameKeyUnavailable, "a name has no name-key-v1 key", None)
          case (_, Some(k)) if utf8(k) > ResearcherNameIndex.MaxNameKeyBytes =>
            reject(
              rs,
              rid,
              RejectCode.NameKeyUnavailable,
              s"a name key exceeds ${ResearcherNameIndex.MaxNameKeyBytes} bytes",
              None
            )
          case _ => ()
        }
        val keys = IdOrdering.canonicalSet(
          keyed.flatMap(_._2).filter(k => utf8(k) <= ResearcherNameIndex.MaxNameKeyBytes)
        )
        if (keys.size > max) {
          reject(
            rs,
            rid,
            RejectCode.Oversize,
            s"${keys.size} name keys exceed maxIdsPerList $max",
            None
          )
          markResearcher(r, RejectCode.Oversize)
          None
        } else {
          val mentions = IdOrdering.canonicalSet(mine.map(_.sourceId))
          val openAlex = IdOrdering.canonicalSet(r.openAlexAuthorIds)
          val institutions = IdOrdering.canonicalSet(r.institutionIds)
          val researcherJson = CoreJson.writeUnchecked(r)
          val candidate = ResearcherNameCandidate(
            ResearcherNameCandidate.SchemaVersion,
            rid,
            r.displayName,
            keys,
            mentions.take(max),
            mentions.size.toLong,
            r.orcid,
            openAlex.take(max),
            openAlex.size,
            institutions.take(max).map(id => ResearcherAffiliation(id, names.get(id))),
            institutions.size,
            input.institutionNames.map(_.graphRunId),
            mine.map(_.confidence).min,
            policy,
            run,
            input.researchersUri,
            Provenance.canonical(
              r.provenance.sources,
              Vector(rid),
              run,
              Producer,
              ResearcherNameIndex.Version,
              Some(ContentHash.ofText(researcherJson))
            )
          )
          CoreJson.encode(candidate) match {
            case Right(_) => Some(candidate)
            case Left(e) =>
              val vs = e.violations
              val code =
                if (vs.exists(_.code == ViolationCode.MissingProvenance))
                  RejectCode.MissingProvenance
                else RejectCode.ContractViolation
              reject(
                rs,
                rid,
                code,
                vs.map(x => s"${x.path}=${x.code}").distinct.sorted.mkString(","),
                None
              )
              markResearcher(r, code)
              None
          }
        }
      }
    }
    val unmarked = IdOrdering.canonicalSet(unmarkable.result())
    overflow.orElse(
      Option.when(unmarked.nonEmpty)(
        StorageError.Invalid(
          s"${RejectCode.MarkerUnavailable}: ${unmarked.size} excluded record(s) have name keys " +
            s"but cannot be marked: ${unmarked.take(ResearcherNameIndexBuilder.MaxListedInError)
                .mkString("; ")}" +
            (if (unmarked.size > ResearcherNameIndexBuilder.MaxListedInError) "; ..." else "") +
            "; refusing a name index in which their homonyms would resolve as unique " +
            "(nothing was written)"
        )
      )
    ).toLeft(
      NameIndexBuild(
        candidates,
        markers.result().distinct.sortBy(m => (m.nameKey, m.markerId))(
          Ordering.Tuple2(IdOrdering, IdOrdering)
        ),
        rejects.result().sortBy(r => (r.dataset, r.recordKey, r.codes.mkString(",")))(
          Ordering.Tuple3(IdOrdering, IdOrdering, IdOrdering)
        ),
        exclusions.result().sortBy(_.researcherId)(IdOrdering)
      )
    )
  }
}

/**
 * The outcome of one name-index load: candidate items (EL4), candidate name entries and marker
 * entries (EL5) created or found unchanged, every reject (builder and write-time), and the build's
 * policy exclusions (not rejects; their markers are among the markers counted here).
 */
final case class NameIndexLoadReport(
    candidatesCreated: Int,
    candidatesUnchanged: Int,
    nameEntriesCreated: Int,
    nameEntriesUnchanged: Int,
    markersCreated: Int,
    markersUnchanged: Int,
    rejects: Vector[RejectedRecord],
    storeCalls: StoreCallCounts = StoreCallCounts.zero,
    exclusions: Vector[NameIndexExclusion] = Vector.empty
)

/**
 * Writes a [[NameIndexBuild]] into the EntityLinkCache table (EL4 candidates, EL5 name entries and
 * marker entries). All writes are conditional puts with content comparison: a rerun of the same
 * load is `Unchanged`; a different record under an existing key is an EXISTING_CONFLICT reject and
 * the stored record is left untouched.
 *
 * Write order, so that no name entry is ever visible without the markers of its name:
 *   1. the build's markers;
 *   2. candidates. A candidate the table refuses (EXISTING_CONFLICT: another candidate is stored
 *      for the researcher; OVERSIZE: the item exceeds the table's item limit) gets no name entries
 *      and is marked under each of its keys with that reason instead;
 *   3. the markers of refused candidates;
 *   4. name entries, in three passes:
 *      a. every planned name entry is read first (GetItem). One already stored with the same
 *         content is Unchanged; one stored with different content is EXISTING_CONFLICT, and the
 *         candidate is marked under that key instead;
 *      b. the markers of those conflicts;
 *      c. the remaining name entries (they carry the candidate's JSON hash, which the reader
 *         checks).
 *
 * Refusal: a marker is the only thing that keeps a homonym of an excluded researcher from resolving
 * as unique, so the load is refused (Left) as soon as any marker write does not succeed
 * (INVALID_REQUEST, LIMIT_EXCEEDED, ACCESS_DENIED, exhausted throttling, ...). Because every marker
 * of steps 1, 3 and 4b is written before the first name entry of this load, such a refusal leaves
 * no name entry of this load in the table, under any key. A marker that conflicts with a stored
 * marker is EXISTING_CONFLICT and does not refuse: the stored marker stays under that same key, so
 * the key remains marked. Any other store error also stops the load. Every refusal message ends
 * with exactly what this load wrote before it (markers, candidates, name entries created) and, for
 * a marker refusal, whether any name entry of this load exists under the affected key (only
 * possible when a concurrent writer creates a conflicting name entry between steps 4a and 4c).
 * Throttling and transient errors are retried by the Retrier before any of this applies.
 */
final class ResearcherNameIndexLoader(
    store: DynamoStore,
    retrier: Retrier,
    writeConcurrency: WriteConcurrency = WriteConcurrency.Sequential
) {
  private val T = LogicalTable.EntityLinkCache
  val Target: String = ResearcherNameIndexBuilder.Target

  /** The write bound of this loader (see [[write]]). */
  def concurrency: WriteConcurrency = writeConcurrency

  def load(
      input: NameIndexInput,
      bounds: NameIndexBounds
  ): Either[StorageError, NameIndexLoadReport] =
    ResearcherNameIndexBuilder.build(input, bounds).flatMap(write(_, input.researchers.dataset))

  /**
   * Writes the build in the order of the class comment. Each step is one phase of at most
   * `writeConcurrency` store calls in flight ([[BoundedParallel]]); a phase starts only after every
   * call of the previous phase has finished, so the ordering guarantees (every marker before the
   * first name entry of this load) hold exactly as in the sequential loader. Outcomes are applied
   * in input order, so counts and rejects equal the sequential ones. After a refusal no further
   * call starts; calls already in flight finish, and the refusal message counts what this load
   * wrote once they have finished. Throttled answers are retried with the configured backoff and
   * counted in [[NameIndexLoadReport.storeCalls]].
   */
  def write(build: NameIndexBuild, dataset: String): Either[StorageError, NameIndexLoadReport] = {
    val rejects = Vector.newBuilder[RejectedRecord] ++= build.rejects
    var cc, cu, nc, nu, mc, mu = 0
    // The first refusal (error and what was refused), annotated at the end with what was written.
    var fatal: Option[(StorageError, String)] = None
    val stats = new StoreCallStats
    val design = TableDesigns.of(T)
    // Name keys under which this load created a name entry (for refusal reports).
    val entryKeys = scala.collection.mutable.Set.empty[String]

    def writtenSoFar: String =
      s"written by this load before the refusal: $mc marker(s), $cc candidate(s) and " +
        s"$nc name entr${if (nc == 1) "y" else "ies"} created ($mu, $cu and $nu found unchanged)"
    def stop(e: StorageError, what: String): Unit =
      if (fatal.isEmpty) fatal = Some(e -> what)
    def refuse(key: String, run: String, code: String, detail: String): Unit = {
      rejects += RejectedRecord.of(Target, dataset, key, Vector(code), detail, Some(run), None); ()
    }
    def put(it: Item.Item): Either[StorageError, WriteOutcome] =
      ImmutableWrites.put(store, retrier, T, it, stats)
    // Only CONFLICT leaves a marker or name-entry write non-fatal.
    def fatalPut(r: Either[StorageError, WriteOutcome]): Boolean = r match {
      case Left(StorageError.Conflict(_)) => false
      case Left(_) => true
      case Right(_) => false
    }
    def keyOr(item: Either[StorageError, Item.Item], fallback: => String): String =
      item.map(ImmutableWrites.keyString(design, _)).getOrElse("\u0000unbuildable\u0000" + fallback)

    def applyMarker(m: ResearcherNameMarker, r: Either[StorageError, WriteOutcome]): Unit =
      r match {
        case Right(WriteOutcome.Created) => mc += 1
        case Right(WriteOutcome.Unchanged) => mu += 1
        case Left(e @ StorageError.Conflict(_)) =>
          refuse(
            m.markerId,
            m.erRunId,
            RejectCode.ExistingConflict,
            s"marker under '${m.nameKey}': ${e.message}"
          )
        case Left(e) =>
          val under =
            if (entryKeys.contains(m.nameKey))
              s"name entries of this load already exist under '${m.nameKey}'"
            else s"no name entry of this load was written under '${m.nameKey}'"
          stop(
            e,
            s"${RejectCode.MarkerUnavailable}: the ${m.reason} marker ${m.markerId} under " +
              s"'${m.nameKey}' could not be written; refusing the name-index load; $under"
          )
      }

    /** One phase of marker writes. */
    def putMarkers(ms: Vector[ResearcherNameMarker]): Unit =
      if (fatal.isEmpty && ms.nonEmpty) {
        val prepared = ms.map(m => m -> NameIndexKeys.markerItem(m))
        val outcomes = BoundedParallel.run(
          prepared,
          writeConcurrency,
          (p: (ResearcherNameMarker, Either[StorageError, Item.Item])) =>
            keyOr(p._2, s"${p._1.nameKey}\u0000${p._1.markerId}")
        )(p => p._2.flatMap(put))(fatalPut)
        prepared.zip(outcomes).foreach { case ((m, _), o) => o.foreach(applyMarker(m, _)) }
      }

    // 1. the build's markers
    putMarkers(build.markers)

    // 2. candidates
    val written = Vector.newBuilder[(ResearcherNameCandidate, String)]
    val refusedMarkers = Vector.newBuilder[ResearcherNameMarker]
    if (fatal.isEmpty) {
      val prepared = build.candidates.map(c => c -> NameIndexKeys.candidateItem(c))
      val outcomes = BoundedParallel.run(
        prepared,
        writeConcurrency,
        (p: (ResearcherNameCandidate, Either[StorageError, Item.Item])) =>
          keyOr(p._2, p._1.researcherId)
      )(p => p._2.flatMap(it => put(it).map(_ -> it))) {
        case Left(StorageError.Conflict(_)) | Left(StorageError.LimitExceeded(_)) => false
        case Left(_) => true
        case Right(_) => false
      }
      prepared.zip(outcomes).foreach { case ((c, _), o) =>
        o.foreach {
          case Right((outcome, it)) =>
            if (outcome == WriteOutcome.Created) cc += 1 else cu += 1
            written += c -> Item.str(it, ImmutableWrites.ContentHashAttr).getOrElse("")
          case Left(e @ StorageError.Conflict(_)) =>
            refuse(c.researcherId, c.erRunId, RejectCode.ExistingConflict, e.message)
            refusedMarkers ++= c.nameKeys.map(
              ResearcherNameMarker.forCandidate(c, _, RejectCode.ExistingConflict)
            )
          case Left(e @ StorageError.LimitExceeded(_)) =>
            refuse(c.researcherId, c.erRunId, RejectCode.Oversize, e.message)
            refusedMarkers ++= c.nameKeys.map(
              ResearcherNameMarker.forCandidate(c, _, RejectCode.Oversize)
            )
          case Left(e) => stop(e, s"candidate ${c.researcherId} could not be written")
        }
      }
    }

    // 3. the markers of refused candidates
    putMarkers(refusedMarkers.result())

    // 4a. read every planned name entry; conflicts are marked before any name entry is written
    val toWrite = Vector.newBuilder[(String, ResearcherNameCandidate, Item.Item)]
    val conflictMarkers = Vector.newBuilder[ResearcherNameMarker]
    if (fatal.isEmpty) {
      val planned = written.result().flatMap { case (c, hash) =>
        c.nameKeys.map(k => (k, c, NameIndexKeys.nameItem(k, c, hash)))
      }
      val reads = BoundedParallel.run(
        planned,
        writeConcurrency,
        (p: (String, ResearcherNameCandidate, Item.Item)) =>
          ImmutableWrites.keyString(design, p._3)
      )(p => ImmutableWrites.get(store, retrier, T, ImmutableWrites.keyOf(design, p._3), stats))(
        _.isLeft
      )
      planned.zip(reads).foreach { case ((k, c, it), o) =>
        o.foreach {
          case Right(None) => toWrite += ((k, c, it))
          case Right(Some(existing))
              if Item.str(existing, ImmutableWrites.ContentHashAttr) ==
                Item.str(it, ImmutableWrites.ContentHashAttr) =>
            nu += 1
          case Right(Some(existing)) =>
            refuse(
              c.researcherId,
              c.erRunId,
              RejectCode.ExistingConflict,
              s"name entry under '$k' exists with " +
                s"${Item.str(existing, ImmutableWrites.ContentHashAttr).getOrElse("no hash")}"
            )
            conflictMarkers += ResearcherNameMarker.forCandidate(c, k, RejectCode.ExistingConflict)
          case Left(e) => stop(e, s"name entry under '$k' could not be read")
        }
      }
    }

    // 4b. the markers of conflicting name entries
    putMarkers(conflictMarkers.result())

    // 4c. the name entries; one created by a concurrent writer since 4a is marked at once
    if (fatal.isEmpty) {
      val entries = toWrite.result()
      type EntryOutcome = (
          Either[StorageError, WriteOutcome],
          Option[(ResearcherNameMarker, Either[StorageError, WriteOutcome])]
      )
      val outcomes = BoundedParallel.run(
        entries,
        writeConcurrency,
        (p: (String, ResearcherNameCandidate, Item.Item)) =>
          ImmutableWrites.keyString(design, p._3)
      ) { case (k, c, it) =>
        val entry = put(it)
        val marker = entry match {
          case Left(StorageError.Conflict(_)) =>
            val m = ResearcherNameMarker.forCandidate(c, k, RejectCode.ExistingConflict)
            Some(m -> NameIndexKeys.markerItem(m).flatMap(put))
          case _ => None
        }
        (entry, marker): EntryOutcome
      } { case (entry, marker) => fatalPut(entry) || marker.exists(x => fatalPut(x._2)) }
      // Every name key with an entry of this load first, so a marker refusal can say whether one
      // exists under its key.
      entries.zip(outcomes).foreach {
        case ((k, _, _), Some((Right(WriteOutcome.Created), _))) => entryKeys += k
        case _ => ()
      }
      entries.zip(outcomes).foreach { case ((k, c, _), o) =>
        o.foreach {
          case (Right(WriteOutcome.Created), _) => nc += 1
          case (Right(WriteOutcome.Unchanged), _) => nu += 1
          case (Left(e @ StorageError.Conflict(_)), marker) =>
            refuse(c.researcherId, c.erRunId, RejectCode.ExistingConflict, e.message)
            marker.foreach { case (m, r) => applyMarker(m, r) }
          case (Left(e), _) => stop(e, s"name entry under '$k' could not be written")
        }
      }
    }

    fatal match {
      case Some((e, what)) =>
        Left(ResearcherNameIndexLoader.annotate(e, s"$what; $writtenSoFar"))
      case None =>
        Right(
          NameIndexLoadReport(
            cc,
            cu,
            nc,
            nu,
            mc,
            mu,
            rejects.result().sortBy(r => (r.dataset, r.recordKey, r.codes.mkString(",")))(
              Ordering.Tuple3(IdOrdering, IdOrdering, IdOrdering)
            ),
            stats.snapshot,
            build.exclusions
          )
        )
    }
  }
}

object ResearcherNameIndexLoader {

  /** `e` with `context` appended to its message; the error class (and retryability) is kept. */
  def annotate(e: StorageError, context: String): StorageError = {
    val m = s"${e.message}; $context"
    e match {
      case StorageError.ConditionFailed(_) => StorageError.ConditionFailed(m)
      case StorageError.Conflict(_) => StorageError.Conflict(m)
      case StorageError.Throttled(_) => StorageError.Throttled(m)
      case StorageError.Transient(_) => StorageError.Transient(m)
      case StorageError.Invalid(_) => StorageError.Invalid(m)
      case StorageError.AccessDenied(_) => StorageError.AccessDenied(m)
      case StorageError.LimitExceeded(_) => StorageError.LimitExceeded(m)
      case StorageError.NotFound(_) => StorageError.NotFound(m)
      case StorageError.Timeout(_) => StorageError.Timeout(m)
      case StorageError.Corrupt(_) => StorageError.Corrupt(m)
    }
  }
}

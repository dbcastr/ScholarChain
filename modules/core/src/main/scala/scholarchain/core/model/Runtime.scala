package scholarchain.core.model

import scholarchain.core.ids.{
  ChunkId,
  ClaimId,
  CoauthorEdgeId,
  ContentHash,
  EvidenceBundleId,
  EvidenceId,
  GitSha,
  IdOrdering,
  MetricRecordId,
  QueryId,
  ResearcherId,
  RunId,
  SnapshotDate,
  VersionLabel,
  WorkId
}
import scholarchain.core.json.MapCodecs.*
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * One piece of evidence. `evidenceId` must equal `EvidenceId.of(evidenceType, referenceId,
 * provenance.runId)`. Semantic evidence types (non-deterministic) must reference a chunk;
 * GRAPH_PATH needs a path of at least two nodes; COAUTHOR_EDGE references a coauthor edge ID;
 * METRIC_RECORD references a metric record ID (`MetricRecordId`); PUBLICATION needs a work ID.
 */
@allowUnknownKeys(false)
final case class EvidenceItem(
    schemaVersion: String,
    evidenceId: String,
    evidenceType: EvidenceType,
    referenceId: String,
    researcherIds: Vector[String],
    workId: Option[String],
    sourceUri: String,
    chunkId: Option[String],
    graphPath: Option[Vector[String]],
    window: Option[TimeWindow],
    score: Option[Double],
    text: Option[String],
    provenance: Provenance
)

object EvidenceItem {
  val SchemaVersion = "evidence-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[EvidenceItem] = macroRW

  def check(c: Checks, path: String, e: EvidenceItem): Unit = {
    c.schema(s"$path.schemaVersion", e.schemaVersion, SupportedSchemaVersions)
    c.nonBlank(s"$path.referenceId", e.referenceId)
    c.ids(s"$path.researcherIds", e.researcherIds, ResearcherId.isValid, "researcher")
    c.optId(s"$path.workId", e.workId, WorkId.isValid, "work")
    c.nonBlank(s"$path.sourceUri", e.sourceUri)
    c.optId(s"$path.chunkId", e.chunkId, ChunkId.isValid, "chunk")
    e.window.foreach(w => c.window(s"$path.window", w.startYear, w.endYear))
    e.score.foreach(s => c.finite(s"$path.score", s))
    if (!e.evidenceType.deterministic)
      c.check(
        e.chunkId.isDefined,
        s"$path.chunkId",
        ViolationCode.MissingEvidence,
        s"${e.evidenceType.wire} evidence must reference a chunk"
      )
    e.evidenceType match {
      case EvidenceType.GraphPath =>
        c.check(
          e.graphPath.exists(_.size >= 2),
          s"$path.graphPath",
          ViolationCode.MissingEvidence,
          "GRAPH_PATH evidence needs a path of at least two nodes"
        )
      case EvidenceType.CoauthorEdge =>
        c.id(s"$path.referenceId", e.referenceId, CoauthorEdgeId.isValid, "coauthor edge")
      case EvidenceType.MetricRecord =>
        c.id(s"$path.referenceId", e.referenceId, MetricRecordId.isValid, "metric record")
      case EvidenceType.Publication =>
        c.check(
          e.workId.isDefined,
          s"$path.workId",
          ViolationCode.MissingEvidence,
          "PUBLICATION evidence needs a work ID"
        )
      case _ => ()
    }
    e.graphPath.foreach(p =>
      p.zipWithIndex.foreach { case (n, i) => c.nonBlank(s"$path.graphPath[$i]", n) }
    )
    if (e.provenance == null)
      c.fail(s"$path.provenance", ViolationCode.MissingProvenance, "provenance is missing")
    else {
      Provenance.check(c, s"$path.provenance", e.provenance)
      EvidenceId.of(e.evidenceType, e.referenceId, e.provenance.runId) match {
        case Right(expected) =>
          c.check(
            e.evidenceId == expected,
            s"$path.evidenceId",
            ViolationCode.IdMismatch,
            s"evidence ID '${e.evidenceId}' differs from '$expected'"
          )
        case Left(_) => c.id(s"$path.evidenceId", e.evidenceId, EvidenceId.isValid, "evidence")
      }
    }
  }

  implicit val validator: Validator[EvidenceItem] =
    Validator[EvidenceItem](SupportedSchemaVersions) { e =>
      Checks.record(e, e.provenance)(c => check(c, "", e))
    }
}

/**
 * The bounded evidence for one query. Deterministic graph evidence and semantic context are kept in
 * separate lists. `bundleId` must equal `EvidenceBundleId.of(queryId, all evidence IDs)`.
 */
@allowUnknownKeys(false)
final case class EvidenceBundle(
    schemaVersion: String,
    bundleId: String,
    queryId: String,
    graphRunId: String,
    builderVersion: String,
    resolvedResearcherIds: Vector[String],
    graphEvidence: Vector[EvidenceItem],
    semanticContext: Vector[EvidenceItem]
) {
  def evidenceIds: Vector[String] = (graphEvidence ++ semanticContext).map(_.evidenceId)
}

object EvidenceBundle {
  val SchemaVersion = "evidence-bundle-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[EvidenceBundle] = macroRW

  implicit val validator: Validator[EvidenceBundle] =
    Validator[EvidenceBundle](SupportedSchemaVersions) { b =>
      Checks.structure(b) { c =>
        c.schema("schemaVersion", b.schemaVersion, SupportedSchemaVersions)
        c.id("queryId", b.queryId, QueryId.isValid, "query")
        c.id("graphRunId", b.graphRunId, RunId.isValid, "run")
        c.version("builderVersion", b.builderVersion)
        c.ids("resolvedResearcherIds", b.resolvedResearcherIds, ResearcherId.isValid, "researcher")
        b.graphEvidence.zipWithIndex.foreach { case (e, i) =>
          EvidenceItem.check(c, s"graphEvidence[$i]", e)
          c.check(
            e.evidenceType.deterministic,
            s"graphEvidence[$i].evidenceType",
            ViolationCode.MisplacedEvidence,
            s"${e.evidenceType.wire} is semantic context, not graph evidence"
          )
        }
        b.semanticContext.zipWithIndex.foreach { case (e, i) =>
          EvidenceItem.check(c, s"semanticContext[$i]", e)
          c.check(
            !e.evidenceType.deterministic,
            s"semanticContext[$i].evidenceType",
            ViolationCode.MisplacedEvidence,
            s"${e.evidenceType.wire} is graph evidence, not semantic context"
          )
        }
        c.distinct("evidenceIds", b.evidenceIds)
        EvidenceBundleId.of(b.queryId, b.evidenceIds) match {
          case Right(expected) =>
            c.check(
              b.bundleId == expected,
              "bundleId",
              ViolationCode.IdMismatch,
              s"bundle ID '${b.bundleId}' differs from '$expected'"
            )
          case Left(_) => c.id("bundleId", b.bundleId, EvidenceBundleId.isValid, "bundle")
        }
      }
    }
}

/** Upper bounds a QueryPlan must respect; supplied by configuration (`retrieval` section). */
final case class QueryBounds(maxGraphLimit: Int, maxVectorLimit: Int, maxPathDepth: Int)

/**
 * A typed, allowlisted query plan. Only enumerated operations exist; no free-form query text is
 * carried to any store. RESEARCHER_RANKING requires a ranking metric.
 *
 * Audit provenance of the plan (it may be a model output):
 *   - `questionHash`: required `sha256:<hex64>` content hash of the exact UTF-8 question text as
 *     received (no trimming or normalization); the question itself is not stored in the plan.
 *   - `modelId` and `promptVersion`: the model and versioned prompt that produced the plan. Both
 *     are present for a model-produced plan and both absent for a deterministic (rule-based) plan;
 *     one without the other is rejected.
 */
@allowUnknownKeys(false)
final case class QueryPlan(
    schemaVersion: String,
    queryId: String,
    plannerVersion: String,
    questionHash: String,
    modelId: Option[String],
    promptVersion: Option[String],
    operations: Vector[QueryOperation],
    window: Option[TimeWindow],
    researcherNames: Vector[String],
    researcherIds: Vector[String],
    topics: Vector[String],
    institutions: Vector[String],
    venues: Vector[String],
    rankingMetric: Option[CollaborationMetric],
    graphLimit: Int,
    vectorLimit: Int,
    maxPathDepth: Int
)

object QueryPlan {
  val SchemaVersion = "query-plan-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[QueryPlan] = macroRW

  implicit val validator: Validator[QueryPlan] =
    Validator[QueryPlan](SupportedSchemaVersions) { p =>
      Checks.structure(p) { c =>
        c.schema("schemaVersion", p.schemaVersion, SupportedSchemaVersions)
        c.id("queryId", p.queryId, QueryId.isValid, "query")
        c.version("plannerVersion", p.plannerVersion)
        c.check(
          ContentHash.isValid(p.questionHash),
          "questionHash",
          ViolationCode.MissingProvenance,
          "question hash must be sha256:<64 lowercase hex>"
        )
        c.check(
          p.modelId.isDefined == p.promptVersion.isDefined,
          "modelId",
          ViolationCode.Inconsistent,
          "modelId and promptVersion must be set together (model-produced plan) or both be null"
        )
        p.modelId.foreach { m =>
          c.check(
            m.nonEmpty && !m.exists(ch => scholarchain.core.ids.IdText.isForbiddenChar(ch)),
            "modelId",
            ViolationCode.InvalidValue,
            "model ID must be non-empty and free of whitespace and control characters"
          )
        }
        p.promptVersion.foreach(v => c.version("promptVersion", v))
        c.check(
          p.operations.nonEmpty,
          "operations",
          ViolationCode.EmptyField,
          "a plan needs at least one operation"
        )
        c.distinct("operations", p.operations.map(_.wire))
        p.window.foreach(w => c.window("window", w.startYear, w.endYear))
        c.ids("researcherIds", p.researcherIds, ResearcherId.isValid, "researcher")
        Vector(
          "researcherNames" -> p.researcherNames,
          "topics" -> p.topics,
          "institutions" -> p.institutions,
          "venues" -> p.venues
        ).foreach { case (path, vs) =>
          vs.zipWithIndex.foreach { case (v, i) => c.nonBlank(s"$path[$i]", v) }
        }
        c.check(
          !p.operations.contains(QueryOperation.ResearcherRanking) || p.rankingMetric.isDefined,
          "rankingMetric",
          ViolationCode.EmptyField,
          "RESEARCHER_RANKING requires a ranking metric"
        )
        c.check(p.graphLimit >= 1, "graphLimit", ViolationCode.InvalidValue, "must be >= 1")
        c.check(p.vectorLimit >= 1, "vectorLimit", ViolationCode.InvalidValue, "must be >= 1")
        c.check(p.maxPathDepth >= 1, "maxPathDepth", ViolationCode.InvalidValue, "must be >= 1")
      }
    }

  /** Violations of configured upper bounds (in addition to the structural validator). */
  def checkBounds(
      p: QueryPlan,
      bounds: QueryBounds
  ): Vector[scholarchain.core.validation.Violation] = {
    val c = new Checks
    c.check(
      p.graphLimit <= bounds.maxGraphLimit,
      "graphLimit",
      ViolationCode.BoundExceeded,
      s"graphLimit ${p.graphLimit} exceeds ${bounds.maxGraphLimit}"
    )
    c.check(
      p.vectorLimit <= bounds.maxVectorLimit,
      "vectorLimit",
      ViolationCode.BoundExceeded,
      s"vectorLimit ${p.vectorLimit} exceeds ${bounds.maxVectorLimit}"
    )
    c.check(
      p.maxPathDepth <= bounds.maxPathDepth,
      "maxPathDepth",
      ViolationCode.BoundExceeded,
      s"maxPathDepth ${p.maxPathDepth} exceeds ${bounds.maxPathDepth}"
    )
    c.result
  }
}

/**
 * One answer claim. VERIFIED, PARTIALLY_SUPPORTED, and CONFLICTING claims cite at least one
 * evidence ID; every status other than VERIFIED carries an uncertainty label.
 */
@allowUnknownKeys(false)
final case class AnswerClaim(
    claimId: String,
    text: String,
    evidenceIds: Vector[String],
    verificationStatus: VerificationStatus,
    uncertainty: Option[String]
)

object AnswerClaim {
  implicit val rw: ReadWriter[AnswerClaim] = macroRW

  def check(c: Checks, path: String, a: AnswerClaim): Unit = {
    c.id(s"$path.claimId", a.claimId, ClaimId.isValid, "claim")
    c.nonBlank(s"$path.text", a.text)
    c.ids(s"$path.evidenceIds", a.evidenceIds, EvidenceId.isValid, "evidence")
    c.distinct(s"$path.evidenceIds", a.evidenceIds)
    val needsEvidence = a.verificationStatus != VerificationStatus.Unsupported
    c.check(
      !needsEvidence || a.evidenceIds.nonEmpty,
      s"$path.evidenceIds",
      ViolationCode.MissingEvidence,
      s"a ${a.verificationStatus.wire} claim must cite evidence"
    )
    c.check(
      a.verificationStatus == VerificationStatus.Verified || a.uncertainty.exists(_.trim.nonEmpty),
      s"$path.uncertainty",
      ViolationCode.EmptyField,
      s"a ${a.verificationStatus.wire} claim must be labeled with its uncertainty"
    )
  }

  implicit val validator: Validator[AnswerClaim] =
    Validator[AnswerClaim](Set.empty) { a =>
      Checks.structure(a)(c => check(c, "", a))
    }
}

/**
 * Audit provenance of one answer: which graph run, planner, prompts, and models produced it.
 * `modelIds` names every model called for the answer. It may be empty only for an answer that
 * abstained without calling any model, which therefore has no claims (claims are model output);
 * every other answer names at least one model.
 */
@allowUnknownKeys(false)
final case class AnswerProvenance(
    graphRunId: String,
    plannerVersion: String,
    promptVersions: Vector[String],
    modelIds: Vector[String],
    answerHash: String
)

object AnswerProvenance {
  implicit val rw: ReadWriter[AnswerProvenance] = macroRW

  /**
   * `abstained` and `hasClaims` describe the answer that carries `p`; they decide whether an empty
   * `modelIds` is allowed (abstained, no claims) or missing provenance.
   */
  def check(
      c: Checks,
      path: String,
      p: AnswerProvenance,
      abstained: Boolean,
      hasClaims: Boolean
  ): Unit =
    if (p == null) c.fail(path, ViolationCode.MissingProvenance, "provenance is missing")
    else {
      c.check(
        RunId.isValid(p.graphRunId),
        s"$path.graphRunId",
        ViolationCode.MissingProvenance,
        "missing or malformed graph run ID"
      )
      c.check(
        VersionLabel.isValid(p.plannerVersion),
        s"$path.plannerVersion",
        ViolationCode.MissingProvenance,
        "missing or malformed planner version"
      )
      c.check(
        p.promptVersions.nonEmpty && p.promptVersions.forall(VersionLabel.isValid),
        s"$path.promptVersions",
        ViolationCode.MissingProvenance,
        "prompt versions are required version labels"
      )
      c.check(
        p.modelIds.forall(_.trim.nonEmpty),
        s"$path.modelIds",
        ViolationCode.MissingProvenance,
        "model IDs must not be blank"
      )
      c.check(
        p.modelIds.nonEmpty || (abstained && !hasClaims),
        s"$path.modelIds",
        ViolationCode.MissingProvenance,
        "model IDs are required unless the answer abstained without calling a model (no claims)"
      )
      c.check(
        ContentHash.isValid(p.answerHash),
        s"$path.answerHash",
        ViolationCode.MissingProvenance,
        "answer hash must be sha256:<64 lowercase hex>"
      )
    }
}

/**
 * The verified answer to one query. Every evidence ID cited by a claim must be listed in
 * `evidenceIds` (the bundle's IDs). A non-abstaining answer has at least one claim.
 */
@allowUnknownKeys(false)
final case class AnswerResponse(
    schemaVersion: String,
    queryId: String,
    abstained: Boolean,
    summary: String,
    claims: Vector[AnswerClaim],
    evidenceBundleId: String,
    evidenceIds: Vector[String],
    provenance: AnswerProvenance
)

object AnswerResponse {
  val SchemaVersion = "answer-response-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[AnswerResponse] = macroRW

  implicit val validator: Validator[AnswerResponse] =
    Validator[AnswerResponse](SupportedSchemaVersions) { r =>
      Checks.record(r, r.provenance) { c =>
        c.schema("schemaVersion", r.schemaVersion, SupportedSchemaVersions)
        c.id("queryId", r.queryId, QueryId.isValid, "query")
        c.nonBlank("summary", r.summary)
        c.id("evidenceBundleId", r.evidenceBundleId, EvidenceBundleId.isValid, "bundle")
        c.ids("evidenceIds", r.evidenceIds, EvidenceId.isValid, "evidence")
        c.distinct("evidenceIds", r.evidenceIds)
        c.check(
          r.abstained || r.claims.nonEmpty,
          "claims",
          ViolationCode.EmptyField,
          "a non-abstaining answer needs at least one claim"
        )
        c.distinct("claims.claimId", r.claims.map(_.claimId))
        val known = r.evidenceIds.toSet
        r.claims.zipWithIndex.foreach { case (cl, i) =>
          AnswerClaim.check(c, s"claims[$i]", cl)
          cl.evidenceIds.filterNot(known).foreach { id =>
            c.fail(
              s"claims[$i].evidenceIds",
              ViolationCode.MissingEvidence,
              s"claim cites evidence '$id' that is not in the answer's evidence bundle"
            )
          }
        }
        AnswerProvenance.check(c, "provenance", r.provenance, r.abstained, r.claims.nonEmpty)
      }
    }
}

/**
 * The immutable manifest a run ID is derived from. `runId` must equal `RunId.of(...)` over the
 * other fields, so a run ID never depends on wall-clock time.
 *
 * Canonical form (enforced by the validator, produced by `create`): `datasetSnapshots` distinct and
 * sorted by `<sourceType wire>/<snapshot>` under IdOrdering; `inputRunIds` distinct and sorted
 * under IdOrdering; `parameters` is a map (keys distinct by type) and is always written with keys
 * sorted under IdOrdering. Therefore one run ID corresponds to exactly one valid manifest value and
 * one `CoreJson.encode` byte string.
 */
@allowUnknownKeys(false)
final case class RunManifest(
    schemaVersion: String,
    runId: String,
    pipelineStage: String,
    codeVersion: String,
    configHash: String,
    datasetSnapshots: Vector[SourceSnapshot],
    inputRunIds: Vector[String],
    parameters: Map[String, String],
    attempt: Int
)

object RunManifest {
  val SchemaVersion = "run-manifest-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[RunManifest] = macroRW

  def computeRunId(m: RunManifest): Either[String, String] =
    RunId.of(
      m.pipelineStage,
      m.codeVersion,
      m.configHash,
      m.datasetSnapshots.map(s => (s.source, s.snapshot)),
      m.inputRunIds,
      m.parameters,
      m.attempt
    )

  /** Builds a manifest with its run ID computed. */
  def create(
      pipelineStage: String,
      codeVersion: String,
      configHash: String,
      datasetSnapshots: Vector[SourceSnapshot],
      inputRunIds: Vector[String],
      parameters: Map[String, String],
      attempt: Int
  ): Either[String, RunManifest] = {
    val draft = RunManifest(
      SchemaVersion,
      "",
      pipelineStage,
      codeVersion,
      configHash,
      Provenance.canonicalSources(datasetSnapshots),
      IdOrdering.canonicalSet(inputRunIds),
      parameters,
      attempt
    )
    computeRunId(draft).map(id => draft.copy(runId = id))
  }

  implicit val validator: Validator[RunManifest] =
    Validator[RunManifest](SupportedSchemaVersions) { m =>
      Checks.structure(m) { c =>
        c.schema("schemaVersion", m.schemaVersion, SupportedSchemaVersions)
        c.nonBlank("pipelineStage", m.pipelineStage)
        c.check(
          GitSha.isValid(m.codeVersion),
          "codeVersion",
          ViolationCode.InvalidValue,
          "code version must be a 40-character lowercase Git SHA"
        )
        c.check(
          ContentHash.isValid(m.configHash),
          "configHash",
          ViolationCode.InvalidValue,
          "config hash must be sha256:<64 lowercase hex>"
        )
        c.check(
          m.datasetSnapshots.nonEmpty,
          "datasetSnapshots",
          ViolationCode.MissingProvenance,
          "a run manifest names its dataset snapshots"
        )
        m.datasetSnapshots.zipWithIndex.foreach { case (s, i) =>
          c.check(
            SnapshotDate.isValid(s.snapshot),
            s"datasetSnapshots[$i].snapshot",
            ViolationCode.InvalidValue,
            s"snapshot '${s.snapshot}' is not YYYY-MM-DD"
          )
        }
        c.canonicalSet("datasetSnapshots", m.datasetSnapshots.map(Provenance.sourceKey))
        c.ids("inputRunIds", m.inputRunIds, RunId.isValid, "run")
        c.canonicalSet("inputRunIds", m.inputRunIds)
        m.parameters.keys.toVector.sorted(IdOrdering).foreach { k =>
          c.check(
            k.nonEmpty && !k.exists(ch => scholarchain.core.ids.IdText.isForbiddenChar(ch)),
            s"parameters{$k}",
            ViolationCode.InvalidValue,
            "parameter keys must be non-empty and free of whitespace and control characters"
          )
        }
        c.check(m.attempt >= 1, "attempt", ViolationCode.InvalidValue, "attempt must be >= 1")
        computeRunId(m) match {
          case Right(expected) =>
            c.check(
              m.runId == expected,
              "runId",
              ViolationCode.IdMismatch,
              s"run ID '${m.runId}' differs from '$expected'"
            )
          case Left(err) => c.fail("runId", ViolationCode.MalformedId, err)
        }
      }
    }
}

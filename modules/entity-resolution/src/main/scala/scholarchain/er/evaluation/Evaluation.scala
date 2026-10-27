package scholarchain.er.evaluation

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.time.{Instant, LocalDate}

import scala.jdk.CollectionConverters.*
import scala.util.Try
import scala.util.control.NonFatal

import scholarchain.core.model.{MatchEntityKind, MatchOutcome}
import scholarchain.er.model.{MatchPath, PairDecision}
import scholarchain.er.policy.Thresholds
import scholarchain.er.review.ReviewItem
import upickle.default.{macroRW, read, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * One human label (format `er-gold-label-v1`). Written only by a human reviewer; this module never
 * creates one (synthetic test fixtures carry `labelSource = SYNTHETIC_FIXTURE`).
 *
 *   - `itemId` and `itemHash` name the exact review item that was labeled.
 *   - `label`: `MATCH` (same entity), `NON_MATCH` (different entities), or `AMBIGUOUS` (the
 *     reviewer cannot decide; the human architect resolves it; excluded from metrics until then).
 *   - `labelSource`: `HUMAN` or `SYNTHETIC_FIXTURE`.
 *   - `labeler`: reviewer identifier (initials or handle; no email address).
 *   - `labeledAt`: ISO-8601 date or instant.
 *   - `evidence`: optional free-text notes on what the reviewer checked.
 */
@allowUnknownKeys(false)
final case class GoldLabel(
    schemaVersion: String,
    itemId: String,
    itemHash: String,
    label: String,
    labelSource: String,
    labeler: String,
    labeledAt: String,
    evidence: Option[String]
)
object GoldLabel {
  val SchemaVersion = "er-gold-label-v1"
  val Labels: Set[String] = Set("MATCH", "NON_MATCH", "AMBIGUOUS")
  val Human = "HUMAN"
  val Synthetic = "SYNTHETIC_FIXTURE"
  implicit val rw: ReadWriter[GoldLabel] = macroRW
}

/** A label problem; the label is excluded and reported. */
final case class LabelIssue(file: String, line: Int, itemId: Option[String], code: String)

/** Labels joined to review items and pair decisions. */
final case class LabeledPair(label: GoldLabel, item: ReviewItem, decision: PairDecision) {
  def isMatch: Boolean = label.label == "MATCH"
}

object GoldLabels {

  /**
   * Minimum human-labeled, decided, non-synthetic pairs of one entity kind for that kind's metrics
   * to be called gold (the work order's "at least 200 manually reviewed candidate pairs", applied
   * per entity kind).
   */
  val MinimumGoldPairs = 200

  private def validTime(s: String): Boolean =
    Try(Instant.parse(s)).isSuccess || Try(LocalDate.parse(s)).isSuccess

  /** Reads `*.jsonl` label files (a file or every file in a directory, sorted by name). */
  def load(path: Path): (Vector[(String, Int, GoldLabel)], Vector[LabelIssue]) =
    if (!Files.exists(path)) (Vector.empty, Vector.empty)
    else {
      val files =
        if (Files.isDirectory(path))
          Files.list(path).iterator().asScala.toVector
            .filter(_.getFileName.toString.endsWith(".jsonl"))
            .sortBy(_.getFileName.toString)
        else Vector(path)
      val ok = Vector.newBuilder[(String, Int, GoldLabel)]
      val bad = Vector.newBuilder[LabelIssue]
      files.foreach { f =>
        new String(Files.readAllBytes(f), StandardCharsets.UTF_8).split('\n').zipWithIndex.foreach {
          case (line, i) if line.trim.nonEmpty =>
            try {
              val l = read[GoldLabel](line)
              val problem =
                if (l.schemaVersion != GoldLabel.SchemaVersion) Some("UNSUPPORTED_SCHEMA_VERSION")
                else if (!GoldLabel.Labels.contains(l.label)) Some("LABEL_NOT_IN_ENUM")
                else if (l.labelSource != GoldLabel.Human && l.labelSource != GoldLabel.Synthetic)
                  Some("LABEL_SOURCE_NOT_IN_ENUM")
                else if (l.labeler.trim.isEmpty) Some("MISSING_LABELER")
                else if (l.labeler.contains("@")) Some("LABELER_MUST_NOT_BE_AN_EMAIL")
                else if (!validTime(l.labeledAt)) Some("LABELED_AT_NOT_ISO_8601")
                else None
              problem match {
                case Some(p) => bad += LabelIssue(f.getFileName.toString, i + 1, Some(l.itemId), p)
                case None => ok += ((f.getFileName.toString, i + 1, l))
              }
            } catch {
              case NonFatal(_) => bad +=
                  LabelIssue(f.getFileName.toString, i + 1, None, "MALFORMED_LABEL")
            }
          case _ => ()
        }
      }
      (ok.result(), bad.result())
    }

  /**
   * Joins labels to the queue and the run's pair decisions. Excluded (and reported): labels for
   * unknown items, labels whose `itemHash` differs from the queue item (the content changed after
   * review), items without a decision in this run, and items labeled more than once with different
   * labels (`DISAGREEING_DUPLICATE_LABELS`, for the human architect).
   */
  def join(
      labels: Vector[(String, Int, GoldLabel)],
      queue: Vector[ReviewItem],
      decisions: Vector[PairDecision]
  ): (Vector[LabeledPair], Vector[LabelIssue]) = {
    val items = queue.map(i => i.itemId -> i).toMap
    val byCandidate = decisions.map(d => d.candidateId -> d).toMap
    val issues = Vector.newBuilder[LabelIssue]
    val grouped = labels.groupBy(_._3.itemId)
    val pairs = grouped.toVector.sortBy(_._1).flatMap { case (id, ls) =>
      val (file, line, l) = ls.head
      if (ls.map(_._3.label).distinct.size > 1) {
        issues += LabelIssue(file, line, Some(id), "DISAGREEING_DUPLICATE_LABELS"); None
      } else
        items.get(id) match {
          case None => issues += LabelIssue(file, line, Some(id), "UNKNOWN_ITEM"); None
          case Some(item) if item.itemHash != l.itemHash =>
            issues += LabelIssue(file, line, Some(id), "ITEM_HASH_MISMATCH"); None
          case Some(item) =>
            byCandidate.get(id) match {
              case None => issues += LabelIssue(file, line, Some(id), "NO_DECISION_IN_RUN"); None
              case Some(d) => Some(LabeledPair(l, item, d))
            }
        }
    }
    (pairs, issues.result())
  }
}

/** Precision, recall, F1, coverage, and the confusion matrix for one slice of labeled pairs. */
final case class SliceMetrics(
    n: Int,
    goldMatches: Int,
    goldNonMatches: Int,
    /** gold label -> predicted outcome -> count */
    confusion: Map[String, Map[String, Int]],
    precision: Option[Double],
    recall: Option[Double],
    f1: Option[Double],
    coverage: Option[Double],
    unresolvedRate: Option[Double],
    conflictRate: Option[Double]
) {
  def toJson: ujson.Value = {
    def opt(d: Option[Double]): ujson.Value = d.map(ujson.Num(_)).getOrElse(ujson.Null)
    ujson.Obj(
      "n" -> n,
      "goldMatches" -> goldMatches,
      "goldNonMatches" -> goldNonMatches,
      "confusionMatrix" -> ujson.Obj.from(Metrics.GoldRows.map { g =>
        g -> ujson.Obj.from(MatchOutcome.values.map(o =>
          o.wire -> ujson.Num(confusion(g)(o.wire).toDouble)
        ))
      }),
      "precision" -> opt(precision),
      "recall" -> opt(recall),
      "f1" -> opt(f1),
      "coverage" -> opt(coverage),
      "unresolvedRate" -> opt(unresolvedRate),
      "conflictRate" -> opt(conflictRate)
    )
  }
}

object Metrics {
  val GoldRows: Vector[String] = Vector("MATCH", "NON_MATCH")

  /**
   * Definitions (the predicted positive class is ACCEPTED):
   *   - precision = TP / (TP + FP), TP = gold MATCH and ACCEPTED, FP = gold NON_MATCH and ACCEPTED
   *   - recall = TP / gold MATCH (an UNRESOLVED, CONFLICT, or REJECTED match is not recalled)
   *   - F1 = harmonic mean of precision and recall
   *   - coverage = (ACCEPTED + REJECTED) / n, the share of pairs with a definite decision
   *   - unresolvedRate = UNRESOLVED / n; conflictRate = CONFLICT / n
   * A ratio with a zero denominator is reported as null, never as 0 or 1.
   */
  def slice(ps: Vector[(Boolean, MatchOutcome)]): SliceMetrics = {
    def count(m: Boolean, o: MatchOutcome) = ps.count(p => p._1 == m && p._2 == o)
    val confusion = Map(
      "MATCH" -> MatchOutcome.values.map(o => o.wire -> count(true, o)).toMap,
      "NON_MATCH" -> MatchOutcome.values.map(o => o.wire -> count(false, o)).toMap
    )
    val tp = count(true, MatchOutcome.Accepted)
    val fp = count(false, MatchOutcome.Accepted)
    val matches = ps.count(_._1)
    def ratio(a: Int, b: Int): Option[Double] = if (b == 0) None else Some(a.toDouble / b)
    val p = ratio(tp, tp + fp)
    val r = ratio(tp, matches)
    val f1 = for (x <- p; y <- r if x + y > 0) yield 2 * x * y / (x + y)
    val n = ps.size
    SliceMetrics(
      n,
      matches,
      n - matches,
      confusion,
      p,
      r,
      f1.orElse(for (x <- p; y <- r if x + y == 0) yield 0.0),
      ratio(ps.count(x => x._2 == MatchOutcome.Accepted || x._2 == MatchOutcome.Rejected), n),
      ratio(ps.count(_._2 == MatchOutcome.Unresolved), n),
      ratio(ps.count(_._2 == MatchOutcome.Conflict), n)
    )
  }
}

/**
 * The gold-set evaluation (report format `ReportVersion`, `er-evaluation-report-v3`). It reads
 * labels, the review queue, and an entity-resolution run's pair decisions, and writes a report. It
 * never writes configuration, thresholds, or policy: threshold sensitivity is reported for a human
 * decision only.
 *
 * Gold rule (`er-evaluation-report-v3`), decided separately for each entity kind:
 *   - a kind is `GOLD` when it has at least `GoldLabels.MinimumGoldPairs` eligible pairs
 *     (labelSource HUMAN, label MATCH or NON_MATCH, no synthetic source record, decided in the
 *     run); its metrics then use only those eligible pairs. Otherwise the kind is `NOT_GOLD` and
 *     its metrics (synthetic fixtures included) are labeled as such. A kind with no labeled pair is
 *     `NOT_EVALUATED`.
 *   - the report's `mode` is only `GOLD` or `NOT_GOLD` (there is no partial mode). Top-level rule,
 *     a conservative interpretation pending confirmation by the human architect: `mode` is `GOLD`
 *     only if at least one entity kind has items in the review queue and every entity kind that has
 *     items in the review queue is gold (at least `GoldLabels.MinimumGoldPairs` eligible pairs). A
 *     kind with no queue items at all (WORK today) is `NOT_EVALUATED`; it neither makes the top
 *     level `GOLD` nor blocks it. Any queue kind below the floor, labeled or not, makes the top
 *     level `NOT_GOLD`, and each kind's own `mode` stays visible under `metrics`. Only `GOLD`
 *     satisfies `--require-gold`.
 *   - every slice (a kind's overall slice and each match-path slice) carries `sufficiency`: `GOLD`
 *     for a gold kind's slice with at least `MinimumGoldSlicePairs` pairs, `INSUFFICIENT_FOR_GOLD`
 *     for a smaller slice of a gold kind, `NOT_GOLD` for any slice of a kind that is not gold. A
 *     per-path precision or recall is quoted as a gold result only when its slice says `GOLD`.
 * Synthetic-fixture labels are never counted toward gold.
 */
object Evaluation {
  val ReportVersion = "er-evaluation-report-v3"
  val MaxListedErrors = 25

  /**
   * Smallest slice (overall or per match path) of a gold kind whose metrics are marked `GOLD`. A
   * reporting rule, not a matching rule: with 30 pairs the 95% Wilson interval of a proportion near
   * 0.9 is still about +/-0.12 wide, and below that a per-path figure is too noisy to quote. The
   * human architect may change it; it never affects any decision.
   */
  val MinimumGoldSlicePairs = 30

  sealed abstract class Mode(val wire: String) extends Product with Serializable
  object Mode {
    case object Gold extends Mode("GOLD")
    case object NotGold extends Mode("NOT_GOLD")
  }

  private def sufficiency(kindGold: Boolean, n: Int): String =
    if (!kindGold) "NOT_GOLD"
    else if (n >= MinimumGoldSlicePairs) "GOLD" else "INSUFFICIENT_FOR_GOLD"

  private def withSufficiency(m: SliceMetrics, kindGold: Boolean): ujson.Value = {
    val j = m.toJson
    j("sufficiency") = sufficiency(kindGold, m.n)
    j
  }

  final case class Report(mode: Mode, json: ujson.Value)

  private def synthetic(p: LabeledPair): Boolean =
    p.item.a.syntheticSourceRecord || p.item.b.syntheticSourceRecord

  def eligibleForGold(p: LabeledPair): Boolean =
    p.label.labelSource == GoldLabel.Human && p.label.label != "AMBIGUOUS" && !synthetic(p)

  private def errorEntry(p: LabeledPair): ujson.Value = {
    val d = p.decision
    ujson.Obj(
      "candidateId" -> d.candidateId,
      "entityKind" -> d.entityKind.wire,
      "gold" -> p.label.label,
      "predicted" -> d.outcome.wire,
      "matchPath" -> d.matchPath.wire,
      "score" -> d.score.map(ujson.Num(_)).getOrElse(ujson.Null),
      "rulesFired" -> ujson.Arr.from(d.rulesFired.map(ujson.Str(_))),
      "reasonCodes" -> ujson.Arr.from(d.reasonCodes.map(ujson.Str(_))),
      "a" -> ujson.Obj(
        "id" -> d.a.id,
        "sourceRecordId" -> d.a.sourceRecordId,
        "name" -> p.item.a.rawName.getOrElse[String]("")
      ),
      "b" -> ujson.Obj(
        "id" -> d.b.id,
        "sourceRecordId" -> d.b.sourceRecordId,
        "name" -> p.item.b.rawName.getOrElse[String]("")
      ),
      "labelEvidence" -> p.label.evidence.map(ujson.Str(_)).getOrElse(ujson.Null)
    )
  }

  /** Pairs re-decided by a probabilistic score (ruled pairs keep their rule outcome). */
  private def reScored(p: LabeledPair, t: Thresholds): MatchOutcome =
    p.decision.score match {
      case Some(s)
          if p.decision.rulesFired.contains("WEIGHTED_SCORE") &&
            !p.decision.reasonCodes.exists(r => r.startsWith("TRANSITIVE_")) =>
        if (s >= t.accept) MatchOutcome.Accepted
        else if (s < t.reject) MatchOutcome.Rejected
        else MatchOutcome.Unresolved
      case _ => p.decision.outcome
    }

  private def sensitivity(ps: Vector[LabeledPair], configured: Thresholds): ujson.Value = {
    def at(t: Thresholds) = {
      val m = Metrics.slice(ps.map(p => (p.isMatch, reScored(p, t))))
      ujson.Obj(
        "acceptThreshold" -> t.accept,
        "rejectThreshold" -> t.reject,
        "precision" -> m.precision.map(ujson.Num(_)).getOrElse(ujson.Null),
        "recall" -> m.recall.map(ujson.Num(_)).getOrElse(ujson.Null),
        "coverage" -> m.coverage.map(ujson.Num(_)).getOrElse(ujson.Null),
        "accepted" -> m.confusion.values.map(_("ACCEPTED")).sum
      )
    }
    val accepts = (14 to 19).map(_ / 20.0).toVector :+ 0.97
    val rejects = (1 to 9).map(_ / 20.0).toVector
    ujson.Obj(
      "method" ->
        ("Probabilistic pairs are re-decided from their recorded score with the " +
          "thresholds below, without LLM adjudication; rule-decided pairs keep their outcome. " +
          "Report only: nothing here changes configuration."),
      "configured" -> at(configured),
      "acceptSweep" -> ujson.Arr.from(accepts.filter(_ > configured.reject).map(a =>
        at(configured.copy(accept = a))
      )),
      "rejectSweep" -> ujson.Arr.from(rejects.filter(_ < configured.accept).map(r =>
        at(configured.copy(reject = r))
      ))
    )
  }

  private def kindReport(
      ps: Vector[LabeledPair],
      configured: Thresholds,
      kindGold: Boolean
  ): ujson.Value = {
    val overall = Metrics.slice(ps.map(p => (p.isMatch, p.decision.outcome)))
    val byPath = ujson.Obj.from(MatchPath.values.map { path =>
      path.wire -> withSufficiency(
        Metrics.slice(ps.filter(_.decision.matchPath == path).map(p =>
          (p.isMatch, p.decision.outcome)
        )),
        kindGold
      )
    })
    val fps = ps.filter(p => !p.isMatch && p.decision.outcome == MatchOutcome.Accepted)
    val fns = ps.filter(p => p.isMatch && p.decision.outcome == MatchOutcome.Rejected)
    val missed = ps.filter(p =>
      p.isMatch &&
        (p.decision.outcome == MatchOutcome.Unresolved ||
          p.decision.outcome == MatchOutcome.Conflict)
    )
    ujson.Obj(
      "overall" -> withSufficiency(overall, kindGold),
      "byMatchPath" -> byPath,
      "errors" -> ujson.Obj(
        "falsePositives" -> fps.size,
        "falseNegatives" -> fns.size,
        "matchesNotDecided" -> missed.size,
        "falsePositiveExamples" -> ujson.Arr.from(fps.take(MaxListedErrors).map(errorEntry)),
        "falseNegativeExamples" -> ujson.Arr.from(fns.take(MaxListedErrors).map(errorEntry)),
        "matchesNotDecidedExamples" -> ujson.Arr.from(missed.take(MaxListedErrors).map(errorEntry))
      ),
      "thresholdSensitivity" -> sensitivity(ps, configured)
    )
  }

  def evaluate(
      labels: Vector[(String, Int, GoldLabel)],
      labelIssues: Vector[LabelIssue],
      queue: Vector[ReviewItem],
      decisions: Vector[PairDecision],
      configured: Thresholds,
      runId: String,
      policyVersion: String
  ): Report = {
    val (joined, joinIssues) = GoldLabels.join(labels, queue, decisions)
    val eligible = joined.filter(eligibleForGold)
    val syntheticLabels = joined.filter(_.label.labelSource == GoldLabel.Synthetic)
    val ambiguous = joined.filter(_.label.label == "AMBIGUOUS")
    val decided = joined.filter(_.label.label != "AMBIGUOUS")
    val kinds: Vector[MatchEntityKind] = Vector(MatchEntityKind.Researcher, MatchEntityKind.Work)
    def eligibleOf(k: MatchEntityKind) = eligible.filter(_.decision.entityKind == k)
    val goldKinds: Set[MatchEntityKind] =
      kinds.filter(k => eligibleOf(k).size >= GoldLabels.MinimumGoldPairs).toSet
    // Per kind: GOLD metrics use only eligible human labels; NOT_GOLD metrics use every decided
    // MATCH/NON_MATCH label of the kind (synthetic fixtures included) and are labeled as such.
    def scoredOf(k: MatchEntityKind) =
      if (goldKinds.contains(k)) eligibleOf(k) else decided.filter(_.decision.entityKind == k)
    val queueKinds = kinds.filter(k => queue.exists(_.entityKind == k))
    val mode =
      if (queueKinds.nonEmpty && queueKinds.forall(goldKinds.contains)) Mode.Gold
      else Mode.NotGold
    def kindReason(k: MatchEntityKind) =
      s"${k.wire}: ${eligibleOf(k).size} eligible human-labeled pairs (minimum ${GoldLabels.MinimumGoldPairs}), ${queue
          .count(_.entityKind == k)} queue items"
    val reason = mode match {
      case Mode.Gold => kinds.map(kindReason).mkString("; ")
      case Mode.NotGold =>
        val short = queueKinds.filterNot(goldKinds.contains).map(_.wire)
        s"REFUSED: ${eligible.size} eligible human-labeled pairs; the top level is GOLD only if every entity kind with queue items has at least ${GoldLabels.MinimumGoldPairs} (" +
          kinds.map(kindReason).mkString("; ") + ")" +
          (if (short.nonEmpty) s"; below the minimum: ${short.mkString(", ")}"
           else "; no queue items") +
          ". Any metric of a NOT_GOLD kind is NOT a gold-set result."
    }
    val json = ujson.Obj(
      "schemaVersion" -> ReportVersion,
      "mode" -> mode.wire,
      "modeReason" -> reason,
      "minimumGoldSlicePairs" -> MinimumGoldSlicePairs,
      "runId" -> runId,
      "policyVersion" -> policyVersion,
      "labels" -> ujson.Obj(
        "read" -> labels.size,
        "rejected" -> (labelIssues.size + joinIssues.size),
        "joined" -> joined.size,
        "eligibleHumanGold" -> eligible.size,
        "syntheticFixture" -> syntheticLabels.size,
        "ambiguousForArchitect" -> ambiguous.size,
        "issues" -> ujson.Arr.from((labelIssues ++ joinIssues).map(i =>
          ujson.Obj(
            "file" -> i.file,
            "line" -> i.line,
            "itemId" -> i.itemId.map(ujson.Str(_)).getOrElse(ujson.Null),
            "code" -> i.code
          )
        )),
        "ambiguousItems" -> ujson.Arr.from(ambiguous.map(p => ujson.Str(p.item.itemId)))
      ),
      "queue" -> ujson.Obj(
        "items" -> queue.size,
        "researcherItems" -> queue.count(_.entityKind == MatchEntityKind.Researcher),
        "workItems" -> queue.count(_.entityKind == MatchEntityKind.Work),
        "itemsWithSyntheticRecord" ->
          queue.count(i => i.a.syntheticSourceRecord || i.b.syntheticSourceRecord),
        "unlabeled" -> queue.count(i => !labels.exists(_._3.itemId == i.itemId))
      ),
      "metrics" -> ujson.Obj.from(kinds.map { k =>
        val ps = scoredOf(k)
        val gold = goldKinds.contains(k)
        val head = ujson.Obj(
          "mode" ->
            (if (gold) Mode.Gold.wire else if (ps.isEmpty) "NOT_EVALUATED" else Mode.NotGold.wire),
          "eligibleHumanGold" -> eligibleOf(k).size,
          "minimumGoldPairs" -> GoldLabels.MinimumGoldPairs
        )
        val body =
          if (ps.isEmpty) ujson.Obj("n" -> 0, "note" -> "no labeled pairs of this kind")
          else kindReport(ps, configured, gold)
        k.wire -> ujson.Obj.from(head.value ++ body.obj.value)
      })
    )
    Report(mode, json)
  }
}

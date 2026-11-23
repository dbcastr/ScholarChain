package scholarchain.storage.loaders

import scholarchain.core.config.StorageRuntimeConfig
import scholarchain.core.ids.{
  ContentHash,
  IdOrdering,
  MetricRecordId,
  ResearcherId,
  RunId,
  VersionLabel
}
import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.model.{CollaborationMetric, ResearcherMetrics, TimeWindow}
import scholarchain.core.validation.ViolationCode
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
import scholarchain.storage.dynamodb.AttrValue.S
import scholarchain.storage.dynamodb.{
  AttrValue,
  DynamoStore,
  ImmutableWrites,
  Item,
  KeyCondition,
  LogicalTable,
  TableDesigns,
  WriteCondition,
  WriteOutcome,
  WritePolicy
}
import scholarchain.storage.rows.{MetricsRow, RowSource, SparkExportRows}

/**
 * Keys of the ResearcherMetricCache table (see TableDesigns.ResearcherMetricCache). The metric
 * item's sort key starts with the graph run, then the metric version, then the window, so one
 * `begins_with` prefix selects exactly one run and metric version (access pattern RM2) and the full
 * key selects one window (RM1). Run IDs and version labels contain no `#`, so a prefix ending in
 * `#` cannot match another run or version.
 */
object MetricKeys {
  private def y(v: Int): String = f"$v%04d"

  def metricPk(researcherId: String): String = s"R#$researcherId"

  /** RM2 prefix: every window of one graph run and metric version. */
  def metricWindowsPrefix(runId: String, metricVersion: String): String =
    s"R#$runId#M#$metricVersion#W#"

  def metricSk(w: TimeWindow, metricVersion: String, runId: String): String =
    s"${metricWindowsPrefix(runId, metricVersion)}${y(w.startYear)}-${y(w.endYear)}"

  /**
   * RM2 continuation tokens bind the researcher: `<metricPk(researcherId)>|<sort key>`. A token is
   * accepted only when it starts with [[metricWindowsCursorPrefix]] of the requested researcher,
   * run and metric version. Valid researcher IDs contain no `|`, so no token of one researcher is a
   * prefix match for another.
   */
  def metricWindowsCursor(researcherId: String, sk: String): String =
    s"${metricPk(researcherId)}|$sk"

  def metricWindowsCursorPrefix(
      researcherId: String,
      runId: String,
      metricVersion: String
  ): String = metricWindowsCursor(researcherId, metricWindowsPrefix(runId, metricVersion))

  def rankingPk(
      runId: String,
      w: TimeWindow,
      metricVersion: String,
      metric: CollaborationMetric
  ): String =
    s"K#$runId#${y(w.startYear)}-${y(w.endYear)}#$metricVersion#${metric.wire}"

  def rankSk(rank: Int): String = f"$rank%06d"

  /**
   * The metric value used for ranking; None when the metric is not defined for the row. Whether the
   * value is exact is [[valueComplete]]: a value of an incomplete measure is a lower bound or a
   * value on the graph without the unexpanded team works, never an exact one.
   */
  def value(m: ResearcherMetrics, metric: CollaborationMetric): Option[Double] = metric match {
    case CollaborationMetric.PublicationCount => Some(m.publicationCount.toDouble)
    case CollaborationMetric.DistinctCoauthorCount => Some(m.distinctCoauthorCount.toDouble)
    case CollaborationMetric.TotalCoauthorOccurrences => Some(m.totalCoauthorOccurrences.toDouble)
    case CollaborationMetric.AverageCoauthorsPerPaper => Some(m.averageCoauthorsPerPaper)
    case CollaborationMetric.MaximumCoauthorsOnOnePaper =>
      Some(m.maximumCoauthorsOnOnePaper.toDouble)
    case CollaborationMetric.WeightedDegree => Some(m.weightedDegree)
    case CollaborationMetric.BridgeScore => m.bridgeScore
    case CollaborationMetric.Coreness => m.coreness.map(_.toDouble)
  }

  /**
   * The `core` consumer rule of `researcher-metrics-v2` for one metric of one record: the team
   * measures (publication count, total coauthor occurrences, average and maximum coauthors) are
   * always exact; `distinctCoauthorCount` and `weightedDegree` are exact only when
   * `degreeMeasuresComplete`; `bridgeScore` and `coreness` only when `structuralMeasuresComplete`.
   */
  def valueComplete(m: ResearcherMetrics, metric: CollaborationMetric): Boolean = metric match {
    case CollaborationMetric.PublicationCount | CollaborationMetric.TotalCoauthorOccurrences |
        CollaborationMetric.AverageCoauthorsPerPaper |
        CollaborationMetric.MaximumCoauthorsOnOnePaper => true
    case CollaborationMetric.DistinctCoauthorCount | CollaborationMetric.WeightedDegree =>
      m.degreeMeasuresComplete
    case CollaborationMetric.BridgeScore | CollaborationMetric.Coreness =>
      m.structuralMeasuresComplete
  }
}

final case class MetricsLoadReport(
    metricItemsCreated: Int,
    metricItemsUnchanged: Int,
    rankingItemsCreated: Int,
    rankingItemsUnchanged: Int,
    duplicatesCollapsed: Int,
    rejects: Vector[RejectedRecord],
    storeCalls: StoreCallCounts = StoreCallCounts.zero
)

/**
 * A validated metrics load not yet written ([[MetricsLoader.prepare]]): the metric items to put,
 * each with its row, and the rejects found before any DynamoDB call. Only the loader builds one.
 */
final case class MetricsLoadPlan private[loaders] (
    graphRunId: String,
    dataset: String,
    rankingDepth: Int,
    items: Vector[(MetricsRow, Item.Item)],
    duplicatesCollapsed: Int,
    rejects: Vector[RejectedRecord]
)

/**
 * One rank of a top-k ranking. `metricRecordId` is the `core` MetricRecordId of the cited metric
 * record (`ResearcherMetrics.metricRecordId`), the `referenceId` of METRIC_RECORD evidence.
 *
 * Completeness (`researcher-metrics-v2`, see [[MetricKeys.valueComplete]]):
 *   - `valueComplete`: this researcher's value is exact. When false it is the value on the graph
 *     without the unexpanded team works (a lower bound for the degree measures), and the metric
 *     record lists the left-out works.
 *   - `rankingIncompleteValues`: how many ranked records of the whole (graph run, window, metric
 *     version) had an incomplete value of this metric when the ranking was built, not only the ones
 *     in the top k. When it is above 0 the order itself is not exact: a researcher with an
 *     incomplete value may belong higher, including one outside the top k. Rows are kept and
 *     marked, never dropped.
 */
final case class RankedResearcher(
    rank: Int,
    researcherId: String,
    value: Double,
    metricRecordId: String,
    valueComplete: Boolean,
    rankingIncompleteValues: Int
) {

  /** Every ranked value of the ranking was exact, so ranks and order are exact. */
  def rankingComplete: Boolean = rankingIncompleteValues == 0
}

/**
 * Loads Spark `researcher-metrics` rows into ResearcherMetricCache:
 *   - one immutable metric item per (researcher, window, metric version, graph run), holding the
 *     validated `core` ResearcherMetrics JSON (point lookup, access pattern RM1/RM2);
 *   - for every (window, metric version, metric), the exact top `rankingDepth` researchers as rank
 *     items (access pattern RM3). Order: value descending, then researcher ID ascending; ranks are
 *     positions 1..N, and ties remain visible through equal values.
 * Only researchers with a metric row are written: a coauthor-edge endpoint without an in-window
 * publication gets no synthesized item (Spark's window-graph exclusion rule).
 *
 * Completeness: the metric item keeps the whole `researcher-metrics-v2` record (with the six
 * completeness fields) in `metricsJson`, and also the two flags as the attributes
 * `degreeMeasuresComplete` and `structuralMeasuresComplete`, which the reader checks against the
 * record. Rank items carry `valueComplete` and `rankingIncompleteValues` (see
 * [[RankedResearcher]]); incomplete rows are ranked by their stored value and marked.
 *
 * Write concurrency: at most `writeConcurrency` puts are in flight at once ([[BoundedParallel]]):
 * first the metric items, then, after all of them finished, the rank items of the metric items that
 * were stored. Every put stays put-if-absent with content comparison, so concurrency changes
 * neither idempotency nor conflict detection, and the report (counts, rejects, rankings) equals the
 * sequential one. Throttled answers are retried with the configured backoff and counted in
 * [[MetricsLoadReport.storeCalls]]. After a fatal store error no further put starts; puts already
 * in flight finish (they are idempotent, so a rerun completes the load).
 */
final class MetricsLoader(
    store: DynamoStore,
    retrier: Retrier,
    writeConcurrency: WriteConcurrency = WriteConcurrency.Sequential
) {
  val Target = "dynamodb-researcher-metrics"
  private val T = LogicalTable.ResearcherMetricCache
  val MaxRankingDepth = 10000

  /**
   * A load bounded by `core` StorageRuntimeConfig: `metricsRankingDepth` ranks per ranking and at
   * most `loadMaxRecords` input rows.
   */
  def load(
      graphRunId: String,
      rows: RowSource,
      runtime: StorageRuntimeConfig
  ): Either[StorageError, MetricsLoadReport] =
    load(graphRunId, rows, runtime.metricsRankingDepth, runtime.loadMaxRecords)

  def load(
      graphRunId: String,
      rows: RowSource,
      rankingDepth: Int,
      maxRecords: Int
  ): Either[StorageError, MetricsLoadReport] =
    prepare(graphRunId, rows, rankingDepth, maxRecords).flatMap(write)

  /** The validation half of a load, bounded by `core` StorageRuntimeConfig (see [[prepare]]). */
  def prepare(
      graphRunId: String,
      rows: RowSource,
      runtime: StorageRuntimeConfig
  ): Either[StorageError, MetricsLoadPlan] =
    prepare(graphRunId, rows, runtime.metricsRankingDepth, runtime.loadMaxRecords)

  /**
   * Reads and validates the rows and builds every metric item, without any DynamoDB call. Rejected
   * (in [[MetricsLoadPlan.rejects]]): undecodable rows and rows without valid provenance, rows of
   * another graph run, every row of a conflicting duplicate, and metric items the table's write
   * policy refuses as too large (OVERSIZE). A caller applies its reject bound to the plan before
   * [[write]], so a load over the bound writes no metric item and no ranking item. Refused whole
   * (Left): a malformed run ID or ranking depth, more than `maxRecords` rows, or a metric item that
   * cannot be encoded.
   */
  def prepare(
      graphRunId: String,
      rows: RowSource,
      rankingDepth: Int,
      maxRecords: Int
  ): Either[StorageError, MetricsLoadPlan] =
    if (!RunId.isValid(graphRunId)) Left(StorageError.Invalid("malformed graph run ID"))
    else if (rankingDepth < 1 || rankingDepth > MaxRankingDepth)
      Left(StorageError.Invalid(s"rankingDepth outside 1..$MaxRankingDepth"))
    else {
      val rejects = Vector.newBuilder[RejectedRecord]
      val versions =
        scala.collection.mutable.LinkedHashMap.empty[(String, TimeWindow, String), Vector[(
            MetricsRow,
            String
        )]]
      var n = 0
      var over = false
      rows.open().takeWhile { _ => n += 1; if (n > maxRecords) over = true; !over }.foreach {
        case Left(e) => rejects += e.toReject(Target, rows.dataset)
        case Right(row) =>
          SparkExportRows.researcherMetrics(row) match {
            case Left(e) => rejects += e.toReject(Target, rows.dataset)
            case Right(mr) if mr.metrics.provenance.runId != graphRunId =>
              rejects += RejectedRecord.of(
                Target,
                rows.dataset,
                mr.metrics.researcherId,
                Vector(RejectCode.RunMismatch),
                s"run ${mr.metrics.provenance.runId}",
                Some(mr.metrics.provenance.runId),
                Some(row.payloadHash)
              )
            case Right(mr) =>
              val m = mr.metrics
              val k =
                (m.researcherId, TimeWindow(m.windowStartYear, m.windowEndYear), m.metricVersion)
              versions.update(k, versions.getOrElse(k, Vector.empty) :+ (mr -> row.payloadHash))
          }
      }
      if (over) Left(
        StorageError.LimitExceeded(s"input exceeds maxRecords $maxRecords; refusing a partial load")
      )
      else {
        var collapsed = 0
        val accepted = versions.toVector.flatMap { case ((rid, _, _), vs) =>
          val distinct = vs.map(_._1).distinct
          if (distinct.size > 1) {
            vs.foreach { case (mr, h) =>
              rejects += RejectedRecord.of(
                Target,
                rows.dataset,
                rid,
                Vector(RejectCode.ConflictingDuplicate),
                s"${distinct.size} different metric rows",
                Some(mr.metrics.provenance.runId),
                Some(h)
              )
            }
            None
          } else {
            collapsed += vs.size - 1
            Some(distinct.head)
          }
        }
        // The table's write policy, checked here exactly as the store checks it before a put.
        val design = TableDesigns.of(T)
        val condition = WriteCondition.NotExists(design.keys.partitionKey)
        val built = accepted.foldLeft[Either[StorageError, Vector[(MetricsRow, Item.Item)]]](
          Right(Vector.empty)
        ) { (acc, mr) =>
          acc.flatMap { out =>
            metricItem(graphRunId, mr).flatMap { item =>
              WritePolicy.check(design, item, condition) match {
                case Right(()) => Right(out :+ (mr -> item))
                case Left(e @ StorageError.LimitExceeded(_)) =>
                  rejects += oversize(rows.dataset, graphRunId, mr, e)
                  Right(out)
                case Left(e) => Left(e)
              }
            }
          }
        }
        built.map(items =>
          MetricsLoadPlan(
            graphRunId,
            rows.dataset,
            rankingDepth,
            items,
            collapsed,
            MetricsLoader.sorted(rejects.result())
          )
        )
      }
    }

  /**
   * The write half of a load: puts the plan's metric items, then the rankings of the items this
   * write stored, all put-if-absent with content comparison (a rerun finds every item unchanged).
   * The report's rejects are the plan's plus the items the table refuses at write time (an existing
   * item with other content: EXISTING_CONFLICT), which are left out of the rankings.
   */
  def write(plan: MetricsLoadPlan): Either[StorageError, MetricsLoadReport] = {
    val rejects = Vector.newBuilder[RejectedRecord] ++= plan.rejects
    val stats = new StoreCallStats
    writeAll(plan.graphRunId, plan.items, plan.rankingDepth, plan.dataset, rejects, stats).map {
      case (mc, mu, rc, ru) =>
        MetricsLoadReport(
          mc,
          mu,
          rc,
          ru,
          plan.duplicatesCollapsed,
          MetricsLoader.sorted(rejects.result()),
          stats.snapshot
        )
    }
  }

  /** The write bound of this loader (see the class comment). */
  def concurrency: WriteConcurrency = writeConcurrency

  private def oversize(
      dataset: String,
      graphRunId: String,
      mr: MetricsRow,
      e: StorageError
  ): RejectedRecord =
    RejectedRecord.of(
      Target,
      dataset,
      mr.metrics.researcherId,
      Vector(RejectCode.Oversize),
      e.message,
      Some(graphRunId),
      None
    )

  def metricItem(graphRunId: String, mr: MetricsRow): Either[StorageError, Item.Item] = {
    val m = mr.metrics
    for {
      json <- CoreJson.encode(m).left.map(e =>
        StorageError.Invalid(e.violations.map(_.code).mkString(","))
      )
      recordId <- m.metricRecordId.left.map(StorageError.Invalid(_))
    } yield {
      Map(
        "pk" -> S(MetricKeys.metricPk(m.researcherId)),
        "sk" -> S(MetricKeys.metricSk(
          TimeWindow(m.windowStartYear, m.windowEndYear),
          m.metricVersion,
          graphRunId
        )),
        "researcherId" -> S(m.researcherId),
        "metricRecordId" -> S(recordId),
        "graphRunId" -> S(graphRunId),
        "graphPolicyVersion" -> S(mr.graphPolicyVersion),
        "metricsJson" -> S(json),
        MetricsLoader.DegreeCompleteAttr -> AttrValue.Bool(m.degreeMeasuresComplete),
        MetricsLoader.StructuralCompleteAttr -> AttrValue.Bool(m.structuralMeasuresComplete),
        ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json))
      ) ++ mr.communitySize.map(s => "communitySize" -> AttrValue.n(s))
    }
  }

  /**
   * Ranking of one metric over the accepted rows of one window and metric version, by stored value.
   * Each rank says whether its value is exact, and every rank carries the number of ranked rows (of
   * all rows, not only the top `depth`) whose value is incomplete.
   */
  def rank(
      rows: Vector[ResearcherMetrics],
      metric: CollaborationMetric,
      depth: Int
  ): Vector[RankedResearcher] = {
    val ranked = rows
      .flatMap(m =>
        for {
          v <- MetricKeys.value(m, metric)
          recordId <- m.metricRecordId.toOption
        } yield (m.researcherId, v, recordId, MetricKeys.valueComplete(m, metric))
      )
    val incomplete = ranked.count(!_._4)
    ranked
      .sortBy { case (id, v, _, _) => (-v, id) }(Ordering.Tuple2(
        Ordering.Double.TotalOrdering,
        IdOrdering
      ))
      .take(depth)
      .zipWithIndex
      .map { case ((id, v, recordId, complete), i) =>
        RankedResearcher(i + 1, id, v, recordId, complete, incomplete)
      }
  }

  private def writeAll(
      graphRunId: String,
      items: Vector[(MetricsRow, Item.Item)],
      depth: Int,
      dataset: String,
      rejects: scala.collection.mutable.Builder[RejectedRecord, Vector[RejectedRecord]],
      stats: StoreCallStats
  ): Either[StorageError, (Int, Int, Int, Int)] = {
    var mc, mu, rc, ru = 0
    var fatal: Option[StorageError] = None
    val design = TableDesigns.of(T)
    // A CONFLICT or LIMIT_EXCEEDED put is a reject of that item; any other error ends the load.
    def isFatal(r: Either[StorageError, WriteOutcome]): Boolean = r match {
      case Left(StorageError.Conflict(_)) | Left(StorageError.LimitExceeded(_)) => false
      case Left(_) => true
      case Right(_) => false
    }
    val outcomes = BoundedParallel.run(
      items,
      writeConcurrency,
      (p: (MetricsRow, Item.Item)) => ImmutableWrites.keyString(design, p._2)
    ) { case (_, item) => ImmutableWrites.put(store, retrier, T, item, stats) }(isFatal)
    // Aggregated in input order, so counts, rejects and the first fatal error do not depend on
    // which worker finished first.
    val written = items.zip(outcomes).flatMap {
      case (_, None) => None
      case ((mr, _), Some(outcome)) =>
        outcome match {
          case Right(WriteOutcome.Created) => mc += 1; Some(mr)
          case Right(WriteOutcome.Unchanged) => mu += 1; Some(mr)
          case Left(e @ StorageError.Conflict(_)) =>
            rejects += RejectedRecord.of(
              Target,
              dataset,
              mr.metrics.researcherId,
              Vector(RejectCode.ExistingConflict),
              e.message,
              Some(graphRunId),
              None
            )
            None
          case Left(e @ StorageError.LimitExceeded(_)) =>
            rejects += oversize(dataset, graphRunId, mr, e)
            None
          case Left(e) =>
            if (fatal.isEmpty) fatal = Some(e)
            None
        }
    }
    fatal.toLeft(()).flatMap { _ =>
      val groups = written.map(_.metrics).groupBy(m =>
        (TimeWindow(m.windowStartYear, m.windowEndYear), m.metricVersion)
      )
      val writes = for {
        ((w, mv), ms) <-
          groups.toVector.sortBy { case ((w, mv), _) => (w.startYear, w.endYear, mv) }
        metric <- CollaborationMetric.values
        r <- rank(ms, metric, depth)
      } yield {
        val skOfMetric = MetricKeys.metricSk(w, mv, graphRunId)
        val payload =
          s"${metric.wire}|${r.rank}|${r.researcherId}|${r.value}|$skOfMetric|${r.metricRecordId}" +
            s"|${r.valueComplete}|${r.rankingIncompleteValues}"
        AttrValue.num(r.value).left.map(StorageError.Invalid(_)).map { num =>
          Map(
            "pk" -> S(MetricKeys.rankingPk(graphRunId, w, mv, metric)),
            "sk" -> S(MetricKeys.rankSk(r.rank)),
            "researcherId" -> S(r.researcherId),
            "value" -> num,
            "metricItemSk" -> S(skOfMetric),
            "metricRecordId" -> S(r.metricRecordId),
            MetricsLoader.ValueCompleteAttr -> AttrValue.Bool(r.valueComplete),
            MetricsLoader.RankingIncompleteAttr -> AttrValue.n(r.rankingIncompleteValues),
            ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(payload))
          )
        }
      }
      // As the sequential loop: the rank items before the first one that cannot be built are
      // written, then that error ends the load. Any error of a rank put ends it too.
      val buildable = writes.takeWhile(_.isRight).collect { case Right(it) => it }
      val buildError = writes.collectFirst { case Left(e) => e }
      val rankOutcomes = BoundedParallel.run(
        buildable,
        writeConcurrency,
        (it: Item.Item) => ImmutableWrites.keyString(design, it)
      )(ImmutableWrites.put(store, retrier, T, _, stats))(_.isLeft)
      val rankError = rankOutcomes.collectFirst { case Some(Left(e)) => e }
      rankOutcomes.foreach {
        case Some(Right(WriteOutcome.Created)) => rc += 1
        case Some(Right(WriteOutcome.Unchanged)) => ru += 1
        case _ => ()
      }
      rankError.orElse(buildError).toLeft(())
    }.map(_ => (mc, mu, rc, ru))
  }
}

object MetricsLoader {

  /** Rejects in report order: record key, then codes. */
  private[loaders] def sorted(rs: Vector[RejectedRecord]): Vector[RejectedRecord] =
    rs.sortBy(r => (r.recordKey, r.codes.mkString(",")))(Ordering.Tuple2(IdOrdering, IdOrdering))

  /** Metric item attributes: the record's completeness flags (checked against `metricsJson`). */
  val DegreeCompleteAttr = "degreeMeasuresComplete"
  val StructuralCompleteAttr = "structuralMeasuresComplete"

  /** Rank item attributes (see [[RankedResearcher]]). */
  val ValueCompleteAttr = "valueComplete"
  val RankingIncompleteAttr = "rankingIncompleteValues"
}

/**
 * One page of a researcher's metric windows (RM2). `next` is the opaque continuation: pass it back
 * as `after` to read the following page; None when the run has no more windows. Every record keeps
 * its completeness fields (`degreeMeasuresComplete`, `structuralMeasuresComplete`, the unexpanded
 * team works); apply [[MetricKeys.valueComplete]] before presenting a value as exact.
 */
final case class MetricWindowPage(metrics: Vector[ResearcherMetrics], next: Option[String]) {

  /** The windows whose degree or structural measures are incomplete, in page order. */
  def incompleteWindows: Vector[TimeWindow] =
    metrics.filter(m => !m.degreeMeasuresComplete || !m.structuralMeasuresComplete).map(m =>
      TimeWindow(m.windowStartYear, m.windowEndYear)
    )
}

/**
 * One stored metric item with its export-only columns: the `core` record, the size of its community
 * (Spark's `communitySize`; set exactly when `metrics.communityId` is), the graph policy version of
 * the graph run, and the item's `metricRecordId` (the `referenceId` of METRIC_RECORD evidence). The
 * graph run is `metrics.provenance.runId`.
 *
 * The completeness fields travel inside `metrics` (`researcher-metrics-v2`); the accessors below
 * restate the `core` consumer rule. `communitySize` is a structural measure: exact only when
 * `structuralMeasuresComplete`.
 */
final case class StoredResearcherMetrics(
    metrics: ResearcherMetrics,
    communitySize: Option[Long],
    graphPolicyVersion: String,
    metricRecordId: String
) {
  def degreeMeasuresComplete: Boolean = metrics.degreeMeasuresComplete
  def structuralMeasuresComplete: Boolean = metrics.structuralMeasuresComplete

  /** Whether `metric` of this record is exact ([[MetricKeys.valueComplete]]). */
  def valueComplete(metric: CollaborationMetric): Boolean =
    MetricKeys.valueComplete(metrics, metric)
}

/** Runtime reads of ResearcherMetricCache (point lookup, windows of one run, top-k ranking). */
final class MetricsReader(store: DynamoStore, retrier: Retrier, maxK: Int) {
  private val T = LogicalTable.ResearcherMetricCache
  val MaxWindowPage = 100

  /**
   * Verifies one metric item: payload hash, core decoding, the stored metricRecordId, the stored
   * completeness flags, and that the record is the one its key names (researcher, window, metric
   * version; the run is the key's). A record of a retired schema (for example
   * `researcher-metrics-v1`, which has no completeness fields) is CORRUPT with
   * UNSUPPORTED_SCHEMA_VERSION; it is never returned as a complete metric.
   */
  private def decodeMetricItem(
      it: Item.Item,
      researcherId: String,
      graphRunId: String
  ): Either[StorageError, ResearcherMetrics] =
    for {
      json <- Item.str(it, "metricsJson").toRight(StorageError.Corrupt("metricsJson missing"))
      _ <-
        if (Item.str(it, ImmutableWrites.ContentHashAttr).contains(ContentHash.ofText(json)))
          Right(())
        else Left(StorageError.Corrupt("metric item hash mismatch"))
      m <- CoreJson.decode[ResearcherMetrics](json).left.map(decodeError)
      expected <- m.metricRecordId.left.map(StorageError.Corrupt(_))
      _ <-
        if (Item.str(it, "metricRecordId").contains(expected)) Right(())
        else Left(StorageError.Corrupt("metric item metricRecordId differs from its record"))
      _ <-
        if (
          it.get(MetricsLoader.DegreeCompleteAttr).contains(
            AttrValue.Bool(m.degreeMeasuresComplete)
          ) &&
          it.get(MetricsLoader.StructuralCompleteAttr).contains(
            AttrValue.Bool(m.structuralMeasuresComplete)
          )
        ) Right(())
        else Left(StorageError.Corrupt(
          "metric item completeness attributes missing or different from its record"
        ))
      _ <- {
        val sk = MetricKeys.metricSk(
          TimeWindow(m.windowStartYear, m.windowEndYear),
          m.metricVersion,
          graphRunId
        )
        if (
          m.researcherId == researcherId && Item.str(it, "sk").contains(sk) &&
          Item.str(it, "graphRunId").contains(graphRunId)
        ) Right(())
        else Left(StorageError.Corrupt(s"metric item ${Item.str(it, "sk").getOrElse("")} " +
          s"does not hold the record its key names"))
      }
    } yield m

  private def decodeError(e: CodecError): StorageError = {
    val codes = e.violations.map(_.code).distinct
    if (codes.contains(ViolationCode.UnsupportedSchemaVersion))
      StorageError.Corrupt(
        s"${ViolationCode.UnsupportedSchemaVersion}: metric item holds a record of an unsupported " +
          s"schema (supported: ${ResearcherMetrics.SupportedSchemaVersions.toVector.sorted
              .mkString(",")}); reload it from a ${ResearcherMetrics.SchemaVersion} graph run"
      )
    else StorageError.Corrupt(codes.mkString(","))
  }

  private def metricItem(
      researcherId: String,
      w: TimeWindow,
      metricVersion: String,
      graphRunId: String
  ): Either[StorageError, Option[Item.Item]] =
    retrier
      .run(_ =>
        store.getItem(
          T,
          Map(
            "pk" -> S(MetricKeys.metricPk(researcherId)),
            "sk" -> S(MetricKeys.metricSk(w, metricVersion, graphRunId))
          )
        )
      )
      .result

  /** RM1: the metrics of one researcher in one graph run, metric version and window. */
  def metrics(
      researcherId: String,
      w: TimeWindow,
      metricVersion: String,
      graphRunId: String
  ): Either[StorageError, Option[ResearcherMetrics]] =
    metricItem(researcherId, w, metricVersion, graphRunId).flatMap {
      case None => Right(None)
      case Some(it) => decodeMetricItem(it, researcherId, graphRunId).map(Some(_))
    }

  /**
   * RM1 with the item's export-only columns: the same verified record as [[metrics]], plus the
   * stored `communitySize`, `graphPolicyVersion` and `metricRecordId`. The read is refused as
   * CORRUPT when the community size is present without a community ID (or absent with one), is not
   * an integer >= 1, or the graph policy version is not a version label. IDs are validated first;
   * the read is retried through the configured Retrier and writes nothing.
   */
  def metricsWithCommunitySize(
      researcherId: String,
      w: TimeWindow,
      metricVersion: String,
      graphRunId: String
  ): Either[StorageError, Option[StoredResearcherMetrics]] =
    if (!ResearcherId.isValid(researcherId)) Left(StorageError.Invalid("malformed researcher ID"))
    else if (!RunId.isValid(graphRunId)) Left(StorageError.Invalid("malformed graph run ID"))
    else if (!VersionLabel.isValid(metricVersion))
      Left(StorageError.Invalid("malformed metric version"))
    else if (w.startYear > w.endYear) Left(StorageError.Invalid("window start > end"))
    else
      metricItem(researcherId, w, metricVersion, graphRunId).flatMap {
        case None => Right(None)
        case Some(it) =>
          for {
            m <- decodeMetricItem(it, researcherId, graphRunId)
            size <- it.get("communitySize") match {
              case None => Right(None)
              case Some(AttrValue.N(n)) if n.matches("[1-9][0-9]{0,17}") => Right(Some(n.toLong))
              case Some(_) =>
                Left(StorageError.Corrupt("communitySize is not an integer >= 1"))
            }
            _ <-
              if (size.isDefined == m.communityId.isDefined) Right(())
              else Left(StorageError.Corrupt("communitySize and communityId must be set together"))
            gpv <- Item.str(it, "graphPolicyVersion").filter(VersionLabel.isValid).toRight(
              StorageError.Corrupt("graphPolicyVersion missing or malformed")
            )
            recordId <- Item.str(it, "metricRecordId").toRight(
              StorageError.Corrupt("metricRecordId missing")
            )
          } yield Some(StoredResearcherMetrics(m, size, gpv, recordId))
      }

  /**
   * RM2: one researcher's metric windows for one graph run and metric version, in window order,
   * `limit` (1..[[MaxWindowPage]]) per page. The `next` token binds the researcher, run and metric
   * version ([[MetricKeys.metricWindowsCursor]]); a continuation issued for another researcher, run
   * or metric version, or a bare sort key, is refused, so paging cannot skip or cross into another
   * researcher's or run's windows.
   */
  def metricWindows(
      researcherId: String,
      graphRunId: String,
      metricVersion: String,
      limit: Int,
      after: Option[String]
  ): Either[StorageError, MetricWindowPage] = {
    val prefix = MetricKeys.metricWindowsPrefix(graphRunId, metricVersion)
    val pk = MetricKeys.metricPk(researcherId)
    val cursorPrefix = MetricKeys.metricWindowsCursorPrefix(researcherId, graphRunId, metricVersion)
    // The sort key a token names, once its researcher, run and version binding is checked.
    val afterSk = after.map(a =>
      if (a.startsWith(cursorPrefix) && a.length > cursorPrefix.length)
        Some(a.substring(pk.length + 1))
      else None
    )
    if (!ResearcherId.isValid(researcherId)) Left(StorageError.Invalid("malformed researcher ID"))
    else if (!RunId.isValid(graphRunId)) Left(StorageError.Invalid("malformed graph run ID"))
    else if (limit < 1 || limit > MaxWindowPage)
      Left(StorageError.Invalid(s"limit outside 1..$MaxWindowPage"))
    else if (afterSk.contains(None))
      Left(StorageError.Invalid("continuation does not belong to this researcher, run and version"))
    else
      retrier
        .run(_ =>
          store.query(
            T,
            None,
            KeyCondition("pk", S(pk), Some("sk"), Some(prefix)),
            limit,
            afterSk.flatten.map(sk => Map("pk" -> S(pk), "sk" -> S(sk)))
          )
        )
        .result
        .flatMap { page =>
          val decoded = page.items.map(decodeMetricItem(_, researcherId, graphRunId))
          decoded.collectFirst { case Left(e) => e }.toLeft {
            val ms = decoded.collect { case Right(m) => m }
            MetricWindowPage(
              ms,
              page.lastEvaluatedKey
                .flatMap(Item.str(_, "sk"))
                .filter(_.startsWith(prefix))
                .map(MetricKeys.metricWindowsCursor(researcherId, _))
            )
          }
        }
  }

  /**
   * RM3: the top `k` ranks of one metric. Each rank carries `valueComplete` and
   * `rankingIncompleteValues` ([[RankedResearcher]]); a rank item without them, or with
   * `valueComplete = false` and a count of 0, is CORRUPT.
   */
  def topK(
      graphRunId: String,
      w: TimeWindow,
      metricVersion: String,
      metric: CollaborationMetric,
      k: Int
  ): Either[StorageError, Vector[RankedResearcher]] =
    if (k < 1 || k > maxK) Left(StorageError.Invalid(s"k outside 1..$maxK"))
    else
      retrier
        .run(_ =>
          store.query(
            T,
            None,
            KeyCondition(
              "pk",
              S(MetricKeys.rankingPk(graphRunId, w, metricVersion, metric)),
              None,
              None
            ),
            k,
            None
          )
        )
        .result
        .flatMap { page =>
          val ranks = page.items.map { it =>
            (for {
              r <- Item.str(it, "sk").flatMap(_.toIntOption)
              id <- Item.str(it, "researcherId")
              v <- it.get("value").collect { case AttrValue.N(x) => x.toDouble }
              recordId <- Item.str(it, "metricRecordId").filter(MetricRecordId.isValid)
              complete <- it.get(MetricsLoader.ValueCompleteAttr).collect {
                case AttrValue.Bool(b) => b
              }
              incomplete <- Item.long(it, MetricsLoader.RankingIncompleteAttr)
                .filter(n => n >= 0 && n <= Int.MaxValue && (complete || n >= 1))
            } yield RankedResearcher(r, id, v, recordId, complete, incomplete.toInt)).toRight(
              StorageError.Corrupt(
                "ranking item lacks rank, researcher, value, metricRecordId or a consistent " +
                  "valueComplete and rankingIncompleteValues"
              )
            )
          }
          ranks.collectFirst { case Left(e) => e }.toLeft(ranks.collect { case Right(r) => r })
        }
}

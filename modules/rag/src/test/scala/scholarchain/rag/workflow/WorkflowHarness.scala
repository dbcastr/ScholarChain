package scholarchain.rag.workflow

import java.time.Instant

import scholarchain.core.model.CollaborationMetric
import scholarchain.rag.{HashedBagOfWords, RagFixtures}
import scholarchain.storage.dynamodb.ResearcherNameIndex
import scholarchain.storage.neptune.CypherExecutor

/**
 * A manual [[WorkflowClock]]: the monotonic reading moves only by [[advance]] (or, to test
 * robustness, [[stepBack]]); the wall clock is fixed unless set.
 */
final class ManualWorkflowClock(
    startMillis: Long = 1000000L,
    var wall: Instant = Instant.parse("2026-11-03T12:00:00.123Z")
) extends WorkflowClock {
  private var nanos: Long = startMillis * 1000000L
  def monotonicNanos(): Long = synchronized(nanos)
  def now(): Instant = synchronized(wall)
  def advance(ms: Long): Unit = synchronized { nanos += ms * 1000000L }
  def stepBack(ms: Long): Unit = synchronized { nanos -= ms * 1000000L }
}

/**
 * The deterministic fake synthesis model (`fake-synthesis-v1`): it reads only the data blocks of
 * the user message (the plan summary and the graph-evidence-v2 block) and writes one claim per
 * relevant fact, with typed assertions and the fact's evidence ID (a joint count also cites the
 * evidence that shows it exact, see [[EchoModel.edgeCompleteness]]), exactly as the prompt asks.
 * Because it is deterministic, the benchmark's claim support rate measures the verifier and the
 * evidence, not model variance. `extraClaims` lets tests add hostile or wrong claims. With
 * `compact`, it writes the compact answer-synthesis-output-v2 form answer-synthesis-v3 asks for
 * ([[EchoModel.compactForm]]): unused assertion fields left out, and a ranked value as one
 * METRIC_VALUE that carries its rank.
 */
final class EchoModel(
    extraClaims: (ujson.Obj, ujson.Obj, String) => Vector[ujson.Obj] = (_, _, _) => Vector.empty,
    compact: Boolean = false
) extends ModelClient {
  val requests = scala.collection.mutable.ArrayBuffer.empty[ModelRequest]

  def complete(request: ModelRequest): Either[ModelFailure, ModelReply] = synchronized {
    requests += request
    val plan = EchoModel.block(request.user, "<query_plan>", "</query_plan>").get
    val evidence = EchoModel.graphBlock(request.user).get
    val ops = plan("operations").arr.map(_.str).toSet
    val descriptive =
      if (Set("SEMANTIC_EXPLANATION", "TOPIC_FILTER", "INSTITUTION_FILTER").exists(ops.contains))
        EchoModel.semanticEvidenceIds(request.user).take(1).map(id =>
          EchoModel.claim(
            "Descriptive context on the research themes is in the cited document.",
            Vector(id),
            Vector.empty
          )
        )
      else Vector.empty
    val claims =
      EchoModel.claims(plan, evidence) ++ descriptive ++ extraClaims(plan, evidence, request.user)
    val out = ujson.Obj(
      "schemaVersion" -> Prompts.AnswerSynthesisOutputSchemaVersion,
      "abstain" -> claims.isEmpty,
      "summary" -> "Collaboration analysis from the cited graph evidence.",
      "claims" -> ujson.Arr.from(claims.zipWithIndex.map { case (c, i) =>
        c("claimId") = s"claim-${i + 1}"; c
      }),
      "missingEvidence" -> ujson.Arr()
    )
    val text = ujson.write(if (compact) EchoModel.compactForm(out) else out)
    Right(ModelReply(text, Some(request.user.length / 4), Some(text.length / 4), Some("end_turn")))
  }
}

object EchoModel {

  /**
   * The compact answer-synthesis-output-v2 form of a full-form output: in every claim whose
   * assertions are exactly one RANK_POSITION and the METRIC_VALUE of the same researcher, metric
   * and window, the rank moves into the METRIC_VALUE and the RANK_POSITION is dropped; then every
   * null assertion field and every empty researcherIds is left out.
   */
  def compactForm(out: ujson.Obj): ujson.Obj = {
    val o = ujson.read(ujson.write(out)).obj
    o("claims").arr.foreach { c =>
      val as = c("assertions").arr.toVector.map(_.obj)
      def key(a: upickle.core.LinkedHashMap[String, ujson.Value]) =
        (a("researcherIds"), a("metric"), a("window"))
      val merged = as.map(_("kind").str).sorted match {
        case Vector("METRIC_VALUE", "RANK_POSITION") =>
          val rp = as.find(_("kind").str == "RANK_POSITION").get
          val mv = as.find(_("kind").str == "METRIC_VALUE").get
          if (key(rp) == key(mv)) { mv("rank") = rp("rank"); Vector(mv) }
          else as
        case _ => as
      }
      val cleaned = merged.map { a =>
        val kept = a.filter { case (k, v) =>
          !v.isNull && !(k == "researcherIds" && v.arr.isEmpty)
        }
        ujson.Obj.from(kept)
      }
      c("assertions") = ujson.Arr.from(cleaned)
    }
    o
  }

  def block(user: String, open: String, close: String): Option[ujson.Obj] = {
    val i = user.indexOf(open)
    val j = user.indexOf(close, i + 1)
    if (i < 0 || j < 0) None else Some(ujson.read(user.substring(i + open.length, j)).obj)
  }

  def graphBlock(user: String): Option[ujson.Obj] =
    block(user, GraphEvidenceBlock.OpenTag + "\n", "\n" + GraphEvidenceBlock.CloseTag)

  def assertion(
      kind: String,
      ids: Vector[String] = Vector.empty,
      metric: Option[String] = None,
      window: Option[ujson.Value] = None,
      value: Option[Double] = None,
      rank: Option[Int] = None,
      path: Option[Vector[String]] = None,
      workId: Option[String] = None,
      title: Option[String] = None
  ): ujson.Obj = ujson.Obj(
    "kind" -> kind,
    "researcherIds" -> ujson.Arr.from(ids.map(ujson.Str(_))),
    "metric" -> metric.map(ujson.Str(_)).getOrElse(ujson.Null),
    "window" -> window.getOrElse(ujson.Null),
    "value" -> value.map(ujson.Num(_)).getOrElse(ujson.Null),
    "rank" -> rank.map(r => ujson.Num(r.toDouble)).getOrElse(ujson.Null),
    "path" -> path.map(p => ujson.Arr.from(p.map(ujson.Str(_)))).getOrElse(ujson.Null),
    "workId" -> workId.map(ujson.Str(_)).getOrElse(ujson.Null),
    "title" -> title.map(ujson.Str(_)).getOrElse(ujson.Null)
  )

  def claim(text: String, evidence: Vector[String], as: Vector[ujson.Obj]): ujson.Obj =
    ujson.Obj(
      "claimId" -> "claim-0",
      "text" -> text,
      "evidenceIds" -> ujson.Arr.from(evidence.map(ujson.Str(_))),
      "assertions" -> ujson.Arr.from(as)
    )

  private def w(v: ujson.Value): String = s"${v("startYear").num.toInt}-${v("endYear").num.toInt}"

  /**
   * The evidence IDs an exact joint count of the edge fact `edge` must also cite, as
   * answer-synthesis-v2 asks: the same-window metric records of its researchers with
   * degreeMeasuresComplete true, and the same-window paths through the edge with no
   * incompleteEndpoints.
   */
  def edgeCompleteness(
      items: Vector[upickle.core.LinkedHashMap[String, ujson.Value]],
      edge: upickle.core.LinkedHashMap[String, ujson.Value]
  ): Vector[String] = {
    val ends = Set(edge("researcherA").str, edge("researcherB").str)
    val win = w(edge("window"))
    items.filter { it =>
      val f = it("fact").obj
      f("fact").str match {
        case "metric-record-v2" =>
          ends.contains(f("researcherId").str) && w(f("window")) == win &&
          f("degreeMeasuresComplete").bool
        case "graph-path-v2" =>
          w(f("window")) == win && f("incompleteEndpoints").arr.isEmpty &&
          f("edgeIds").arr.exists(_.str == edge("edgeId").str)
        case _ => false
      }
    }.map(_("evidenceId").str)
  }
  private def num(d: Double): String = if (d == math.rint(d)) d.toLong.toString else f"$d%.2f"

  def claims(plan: ujson.Obj, evidence: ujson.Obj): Vector[ujson.Obj] = {
    val ops = plan("operations").arr.map(_.str).toSet
    val metric = plan("rankingMetric").strOpt
    val items = evidence("items").arr.toVector.map(_.obj)
    val out = Vector.newBuilder[ujson.Obj]
    val resolved = plan("resolvedResearchers").arr.toVector.map(_("researcherId").str)
    items.foreach { it =>
      val ev = it("evidenceId").str
      val f = it("fact").obj
      f("fact").str match {
        case "identity-resolution-v1" if f("status").str == "RESOLVED" =>
          out += claim(
            s"The name ${f("queryName").str} resolves to ${f("researcherId").str}.",
            Vector(ev),
            Vector(assertion("IDENTITY", Vector(f("researcherId").str)))
          )
        case "metric-record-v2" =>
          val rid = f("researcherId").str
          val win = f("window")
          val ranks = f("ranks").arr.toVector.map(r => r("metric").str -> r("rank").num.toInt)
          ranks.foreach { case (m, k) =>
            val v = f(MetricFields(m)).num
            out += claim(
              s"$rid ranks $k by $m with ${num(v)} in ${w(win)}.",
              Vector(ev),
              Vector(
                assertion("RANK_POSITION", Vector(rid), Some(m), Some(win), rank = Some(k)),
                assertion("METRIC_VALUE", Vector(rid), Some(m), Some(win), Some(v))
              )
            )
          }
          if (resolved.contains(rid)) {
            val m = metric.getOrElse(CollaborationMetric.DistinctCoauthorCount.wire)
            val v = f(MetricFields(m)).num
            out += claim(
              s"$rid has $m ${num(v)} in ${w(win)}.",
              Vector(ev),
              Vector(assertion("METRIC_VALUE", Vector(rid), Some(m), Some(win), Some(v)))
            )
            if (ops.contains("COMMUNITY_COMPARISON") && !f("communitySize").isNull)
              out += claim(
                s"$rid is in a community of ${f("communitySize").num.toLong} researchers in ${w(win)}.",
                Vector(ev),
                Vector(assertion(
                  "COMMUNITY_SIZE",
                  Vector(rid),
                  None,
                  Some(win),
                  Some(f("communitySize").num)
                ))
              )
            if (ops.contains("COMPONENT_LOOKUP") || ops.contains("SHORTEST_PATH"))
              out += claim(
                s"$rid is in a component of ${f("componentSize").num.toLong} researchers in ${w(win)}.",
                Vector(ev),
                Vector(assertion(
                  "COMPONENT_SIZE",
                  Vector(rid),
                  None,
                  Some(win),
                  Some(f("componentSize").num)
                ))
              )
          }
        case "coauthor-edge-v1" =>
          val a = f("researcherA").str
          val b = f("researcherB").str
          out += claim(
            s"$a and $b share ${f("jointPublicationCount").num.toLong} joint publications in ${w(f("window"))}.",
            ev +: EchoModel.edgeCompleteness(items, f),
            Vector(assertion(
              "COAUTHOR_EDGE",
              Vector(a, b),
              None,
              Some(f("window")),
              Some(f("jointPublicationCount").num)
            ))
          )
        case "graph-path-v2" =>
          val p = f("researcherPath").arr.toVector.map(_.str)
          out += claim(
            s"The shortest path has ${f("hops").num.toInt} hops in ${w(f("window"))}.",
            Vector(ev),
            Vector(assertion(
              "PATH",
              path = Some(p),
              window = Some(f("window")),
              value = Some(f("hops").num)
            ))
          )
        case "publication-v1" if f("maximumTeamOf").arr.nonEmpty =>
          // Largest-team works: cite the work by ID (titles are data and are never quoted).
          val rid = f("maximumTeamOf").arr.head.str
          val year = f("year").numOpt.map(_.toInt)
          out += claim(
            s"$rid had its largest team on work ${f("workId").str}" +
              year.map(y => s" from $y.").getOrElse("."),
            Vector(ev),
            Vector(assertion(
              "PUBLICATION",
              workId = Some(f("workId").str),
              title = f("title").strOpt,
              value = year.map(_.toDouble)
            ))
          )
        case "community-view-v2" =>
          val rid = f("researcherId").str
          val n = f("crossCommunityCoauthorIds").arr.size
          out += claim(
            s"$rid has $n examined coauthors in other communities in ${w(f("window"))}.",
            Vector(ev),
            Vector(assertion(
              "CROSS_COMMUNITY_COAUTHORS",
              Vector(rid),
              None,
              Some(f("window")),
              Some(n.toDouble)
            ))
          )
        case _ => ()
      }
    }
    // Pairwise component and community claims for two resolved researchers.
    val metricItems = items.filter(_("fact")("fact").str == "metric-record-v2")
    if (resolved.size >= 2) {
      val win = plan("window")
      val two = resolved.take(2).flatMap(r =>
        metricItems.find(i =>
          i("fact")("researcherId").str == r && w(i("fact")("window")) == w(win)
        )
      )
      if (two.size == 2) {
        val sameComp = two(0)("fact")("componentId") == two(1)("fact")("componentId")
        val sameComm = two(0)("fact")("communityId") == two(1)("fact")("communityId")
        val evs = two.map(_("evidenceId").str)
        if (ops.contains("COMPONENT_LOOKUP") || ops.contains("SHORTEST_PATH"))
          out += claim(
            s"They are in ${if (sameComp) "the same" else "different"} components.",
            evs,
            Vector(assertion(
              if (sameComp) "SAME_COMPONENT" else "DIFFERENT_COMPONENT",
              resolved.take(2),
              window = Some(win)
            ))
          )
        if (ops.contains("COMMUNITY_COMPARISON"))
          out += claim(
            s"They are in ${if (sameComm) "the same" else "different"} communities.",
            evs,
            Vector(assertion(
              if (sameComm) "SAME_COMMUNITY" else "DIFFERENT_COMMUNITY",
              resolved.take(2),
              window = Some(win)
            ))
          )
      }
    }
    out.result()
  }

  val MetricFields: Map[String, String] = Map(
    "PUBLICATION_COUNT" -> "publicationCount",
    "DISTINCT_COAUTHOR_COUNT" -> "distinctCoauthorCount",
    "TOTAL_COAUTHOR_OCCURRENCES" -> "totalCoauthorOccurrences",
    "AVERAGE_COAUTHORS_PER_PAPER" -> "averageCoauthorsPerPaper",
    "MAXIMUM_COAUTHORS_ON_ONE_PAPER" -> "maximumCoauthorsOnOnePaper",
    "WEIGHTED_DEGREE" -> "weightedDegree",
    "BRIDGE_SCORE" -> "bridgeScore",
    "CORENESS" -> "coreness"
  )

  /** A descriptive claim citing the first semantic item, if the message has a semantic block. */
  def semanticEvidenceIds(user: String): Vector[String] = {
    val open = scholarchain.rag.context.SemanticContext.OpenTag + "\n"
    val i = user.indexOf(open)
    if (i < 0) Vector.empty
    else {
      val j = user.indexOf("\n" + scholarchain.rag.context.SemanticContext.CloseTag, i)
      ujson.read(user.substring(i + open.length, j))("items").arr.toVector.map(_("evidenceId").str)
    }
  }
}

/** A model that returns scripted replies in order (then repeats the last one). */
final class ScriptedModel(replies: Vector[Either[ModelFailure, String]]) extends ModelClient {
  val requests = scala.collection.mutable.ArrayBuffer.empty[ModelRequest]
  def complete(request: ModelRequest): Either[ModelFailure, ModelReply] = synchronized {
    requests += request
    replies(math.min(requests.size - 1, replies.size - 1))
      .map(t => ModelReply(t, None, None, Some("end_turn")))
  }
}

/** Builds workflows over the shared loaded world. */
object WorkflowHarness {
  import WorkflowWorld.*

  /**
   * The fixture configuration with `overrides` applied as edits of the YAML text (each key must
   * occur exactly once as an indented `key: value` line), loaded through the real `core` loader, so
   * every bound comes from configuration exactly as in production.
   */
  def scholarChainConfig(overrides: (
      String,
      String
  )*): scholarchain.core.config.ScholarChainConfig =
    RagFixtures.configWith(
      RagFixtures.env,
      text =>
        overrides.foldLeft(text) { case (t, (key, value)) =>
          val line = s"(?m)^(  +)$key: .*$$".r
          val n = line.findAllMatchIn(t).size
          require(n == 1, s"$key occurs $n times in the fixture configuration")
          line.replaceAllIn(t, m => s"${m.group(1)}$key: $value")
        }
    )

  val binding: GraphBinding =
    GraphBinding.of(
      RagFixtures.GraphRunId,
      RagFixtures.GraphPolicy,
      RagFixtures.MetricVersion,
      RagFixtures.Sources
    ).fold(e => throw new IllegalStateException(e), identity)

  def config(overrides: (String, String)*): WorkflowConfig =
    WorkflowConfig.from(scholarChainConfig(overrides*), binding)
      .fold(e => throw new IllegalStateException(e), identity)

  final class Built(
      val workflow: CollaborationWorkflow,
      val executor: Recording,
      val directory: RecordingNameIndex,
      val clock: ManualWorkflowClock
  )

  def build(
      model: ModelClient = new EchoModel(),
      cfg: WorkflowConfig = config(),
      executor: CypherExecutor = graph(),
      semantic: Boolean = true,
      clock: ManualWorkflowClock = new ManualWorkflowClock(),
      loaded: Loaded = shared,
      index: ResearcherNameIndex = nameIndex
  ): Built = {
    val rec = new Recording(executor)
    val dir = new RecordingNameIndex(index)
    val storage = loaded.env.storage
    val wf =
      if (semantic)
        CollaborationWorkflow.fromStorage(
          cfg,
          storage,
          rec,
          dir,
          HashedBagOfWords.query(256),
          model,
          clock
        ).fold(e => throw new IllegalStateException(e), identity)
      else
        new CollaborationWorkflow(
          cfg,
          storage.graphReader(rec),
          storage.metricsReader,
          NameIndexDirectory.of(dir, cfg).fold(e => throw new IllegalStateException(e), identity),
          None,
          model,
          AuditPorts(storage.querySessions, storage.evidenceBundles, storage.queryAudits),
          clock
        )
    new Built(wf, rec, dir, clock)
  }

  private val counter = new java.util.concurrent.atomic.AtomicInteger(0)
  def queryId(): String = s"qry-test-${counter.incrementAndGet()}"

  /** The authenticated principal the tests submit queries as (the core fixture principal). */
  val Principal = "demo-client"
}

package scholarchain.storage.scale

import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

import scala.jdk.CollectionConverters.*

import scholarchain.core.ids.{Hashing, IdOrdering, ResearcherId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  CanonicalResearcher,
  GraphEdgeType,
  GraphNodeType,
  MatchDecision,
  MatchEntityKind,
  MatchOutcome,
  Provenance,
  TimeWindow
}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.loaders.{
  MetricsLoader,
  NameIndexBounds,
  NameIndexInput,
  ResearcherNameIndexBuilder
}
import scholarchain.storage.neptune.{CoauthorSource, NeptuneLoadPlanner, NeptunePlanInput}
import scholarchain.storage.rows.{RowSource, SparkLoadExport}

/**
 * Bounded memory probe of the storage loaders at the Phase 15 row counts (work order 09). Not a
 * test and not run by `sbt check`: run it in its own JVM with the heap a loader task gets (the
 * services image sets MaxRAMPercentage=75, so a 4096 MB task has a heap of about 3072 MB):
 *
 * {{{
 * java -Xmx3072m -cp <storage Test/fullClasspath> \
 *   scholarchain.storage.scale.LoaderScaleProbe neptune <works>
 * java -Xmx3072m -cp ... scholarchain.storage.scale.LoaderScaleProbe metrics <researchers>
 * java -Xmx3072m -cp ... scholarchain.storage.scale.LoaderScaleProbe nameindex <researchers> <assignments>
 * }}}
 *
 * Synthetic rows use the Spark export and `core` shapes of [[StorageFixtures]]. Each dataset is
 * streamed into gzip JSON Lines bytes, which is how a verified load export (and an ER run) holds
 * its rows, then the real planner or builder reads them. A sampler records the largest heap in use
 * right after a collection (the live set); the probe prints it with the row counts and timings.
 * Everything stays in memory; no store, file or network is touched.
 */
object LoaderScaleProbe {
  import StorageFixtures.*

  // ---- measurement -------------------------------------------------------------------------------

  private final class LiveSetSampler extends Thread("live-set-sampler") {
    @volatile var running = true
    @volatile var maxAfterGc = 0L
    @volatile var maxUsed = 0L
    setDaemon(true)
    private val pools = ManagementFactory.getMemoryPoolMXBeans.asScala.toVector
      .filter(_.getType == java.lang.management.MemoryType.HEAP)
    override def run(): Unit =
      while (running) {
        val after = pools.flatMap(p => Option(p.getCollectionUsage)).map(_.getUsed).sum
        val used = ManagementFactory.getMemoryMXBean.getHeapMemoryUsage.getUsed
        if (after > maxAfterGc) maxAfterGc = after
        if (used > maxUsed) maxUsed = used
        Thread.sleep(20)
      }
  }

  private def mb(b: Long): String = f"${b / 1048576.0}%.0f MB"

  private def usedAfterGc(): Long = {
    System.gc(); System.gc()
    val r = Runtime.getRuntime
    r.totalMemory - r.freeMemory
  }

  private def measure[A](label: String)(f: => A): A = {
    val base = usedAfterGc()
    val s = new LiveSetSampler
    s.start()
    val t0 = System.nanoTime()
    val a = f
    val ms = (System.nanoTime() - t0) / 1000000
    val retained = usedAfterGc()
    s.running = false
    s.join()
    println(
      s"$label: ${ms} ms; heap before ${mb(base)}; peak live set after a GC ${mb(s.maxAfterGc)}; " +
        s"peak used ${mb(s.maxUsed)}; retained by the result ${mb(retained)}; " +
        s"max heap ${mb(Runtime.getRuntime.maxMemory)}"
    )
    a
  }

  // ---- generation --------------------------------------------------------------------------------

  /** One dataset as gzip JSON Lines bytes, with its row count. */
  private final class GzLines {
    private val bos = new ByteArrayOutputStream(1 << 20)
    private val gz = new GZIPOutputStream(bos, 1 << 16)
    var rows = 0L
    def add(line: String): Unit = {
      gz.write(line.getBytes(StandardCharsets.UTF_8))
      gz.write('\n')
      rows += 1
    }
    lazy val bytes: Array[Byte] = { gz.close(); bos.toByteArray }
    def source(name: String): RowSource =
      RowSource.jsonLines(name, s"$name/part-00000.jsonl.gz", () => SparkLoadExport.lines(bytes))
  }

  private def rid(i: Int): String =
    s"sc-researcher:er-v1:${Hashing.sha256Hex(s"probe-$i".getBytes(StandardCharsets.UTF_8))}"

  private def alpha(n: Int): String = {
    val sb = new StringBuilder
    var x = n
    while ({ sb.append(('a' + x % 26).toChar); x = x / 26 - 1; x >= 0 }) ()
    sb.reverse.toString.capitalize
  }

  private def name(i: Int): String = s"${alpha(i % 3000 + 30)} ${alpha(i / 3000 + 700)}"

  private val Windows = Vector(TimeWindow(2010, 2026), TimeWindow(2015, 2026))

  // ---- scenarios ---------------------------------------------------------------------------------

  /**
   * About the 10K upper estimate for `works` = 10000: 4 mentions per work, 2.5 researchers per
   * work, 18 coauthor edges per work (in two windows), 1.4 supporting works per edge, and every
   * coauthor edge also in graph-edges (not selected, as in production).
   */
  def neptune(works: Int): Unit = {
    val mentionsPerWork = 4
    val researchers = (works * 2.5).toInt
    val edgesN = works * 18
    val nodes, edges, coauthors, supporting = new GzLines
    (1 to works).foreach(i =>
      nodes.add(ujson.write(nodeRow(node(w(i), GraphNodeType.Work, Map("title" -> s"Paper $i")))))
    )
    (0 until researchers).foreach(i =>
      nodes.add(ujson.write(nodeRow(node(
        rid(i),
        GraphNodeType.Researcher,
        Map("name" -> name(i))
      ))))
    )
    for (i <- 1 to works; pos <- 1 to mentionsPerWork) {
      val m = mention(i, pos)
      nodes.add(ujson.write(nodeRow(
        node(m, GraphNodeType.AuthorMention, Map("position" -> pos.toString))
      )))
      edges.add(ujson.write(edgeRow(
        edge(GraphEdgeType.Authored, m, w(i), Vector(w(i)), Map("position" -> pos.toString))
      )))
      val r = rid(((i.toLong * mentionsPerWork + pos) % researchers).toInt)
      edges.add(ujson.write(edgeRow(edge(GraphEdgeType.ResolvesTo, m, r, Vector(m)))))
    }
    (0 until edgesN).foreach { i =>
      val j = i / 2
      val a = j % researchers
      val b = (a + 1 + j / researchers) % researchers
      val window = Windows(i % 2)
      val span = window.endYear - window.startYear + 1
      val ws =
        if (i % 5 < 2) Vector(w(i % works + 1), w((i + 1) % works + 1))
        else Vector(w(i % works + 1))
      val years = ws.indices.map(k => window.startYear + (i + 3 * k) % span).toVector
      val byWork = ws.zip(years).sortBy(_._1)(IdOrdering)
      val e = coauthor(rid(a), rid(b), window, ws, (years.min, years.max))
      coauthors.add(ujson.write(coauthorRow(e)))
      edges.add(ujson.write(edgeRow(coauthorGraphEdge(e))))
      byWork.foreach { case (wk, y) => supporting.add(ujson.write(supportingRow(e, wk, y))) }
    }
    val total = nodes.rows + edges.rows + coauthors.rows + supporting.rows
    println(
      s"neptune input: graph-nodes ${nodes.rows}, graph-edges ${edges.rows}, coauthor-edges " +
        s"${coauthors.rows}, supporting-work-ids ${supporting.rows}; total $total rows; gzip " +
        mb(Vector(nodes, edges, coauthors, supporting).map(_.bytes.length.toLong).sum)
    )
    val in = NeptunePlanInput(
      GraphRun,
      sparkRunDir,
      nodes.source("graph-nodes"),
      edges.source("graph-edges"),
      coauthors.source("coauthor-edges"),
      supporting.source("supporting-work-ids"),
      CoauthorSource.CoauthorEdges,
      Int.MaxValue,
      100000
    )
    val plan = measure("neptune plan (and the bytes and hashes of every CSV file)") {
      val p = NeptuneLoadPlanner.plan(in).fold(e => sys.error(e), identity)
      val files = p.nodeFiles ++ p.relationshipFiles
      files.foreach(f => f.contentHash)
      p
    }
    val files = plan.nodeFiles ++ plan.relationshipFiles
    println(
      s"neptune plan: ${files.size} files, ${mb(files.map(_.bytes.length.toLong).sum)} of CSV, " +
        s"nodes ${plan.stats.nodesByLabel}, relationships ${plan.stats.relationshipsByType}, " +
        s"rejected ${plan.stats.rejected}"
    )
  }

  /** `researchers` x 2 windows researcher-metrics rows; prepare only (no store). */
  def metrics(researchers: Int): Unit = {
    val rows = new GzLines
    (0 until researchers).foreach { i =>
      Windows.foreach { win =>
        rows.add(ujson.write(metricsRow(StorageFixtures.metrics(
          rid(i),
          win,
          (i % 9).toLong + 1,
          (i % 13).toLong,
          (i % 17).toDouble
        ))))
      }
    }
    println(s"metrics input: ${rows.rows} rows; gzip ${mb(rows.bytes.length.toLong)}")
    val plan = measure("metrics prepare") {
      new MetricsLoader(new InMemoryDynamoStore, retrier())
        .prepare(GraphRun, rows.source("researcher-metrics"), 100, Int.MaxValue)
        .fold(e => sys.error(e.toString), identity)
    }
    println(s"metrics plan: ${plan.items.size} items, ${plan.rejects.size} rejects")
  }

  /** `researchers` canonical researchers sharing `assignments` ACCEPTED mention decisions. */
  def nameIndex(researchers: Int, assignments: Int): Unit = {
    val policy = "er-v1"
    val run = "run-" + Hashing.sha256Hex("probe-er-run".getBytes(StandardCharsets.UTF_8))
    val rs, as = new GzLines
    val per = math.max(1, assignments / researchers)
    def prov(ids: Vector[String]) =
      Provenance.canonical(Vector(Dblp), ids, run, "entity-resolution.resolve", policy, None)
    (0 until researchers).foreach { i =>
      val extra = if (i < assignments - per * researchers) 1 else 0
      val ms = (0 until per + extra).toVector.map(k => mention(i, k + 1))
      val r = CanonicalResearcher(
        CanonicalResearcher.SchemaVersion,
        rid(i),
        name(i),
        ResearcherId.orcidOf(rid(i)),
        Vector.empty,
        IdOrdering.canonicalSet(Vector(name(i), name(i + 1))),
        Vector.empty,
        ms.size.toLong,
        policy,
        prov(ms)
      )
      rs.add(CoreJson.encode(r).fold(e => sys.error(e.toString), identity))
      ms.foreach { m =>
        val d = MatchDecision(
          MatchDecision.SchemaVersion,
          MatchEntityKind.Researcher,
          m,
          rid(i),
          Map("cluster.size" -> ms.size.toDouble, "name.similarity" -> 0.93),
          Vector("CLUSTER_ASSIGNMENT"),
          MatchOutcome.Accepted,
          0.95,
          Vector("CLUSTER_MEMBER"),
          policy,
          None,
          None,
          "2026-11-01T00:00:00Z",
          run,
          prov(Vector(m))
        )
        as.add(CoreJson.encode(d).fold(e => sys.error(e.toString), identity))
      }
    }
    println(
      s"name-index input: researchers ${rs.rows}, assignments ${as.rows}; gzip " +
        mb(rs.bytes.length.toLong + as.bytes.length.toLong)
    )
    val input = NameIndexInput(
      policy,
      run,
      rs.source("er-researchers"),
      as.source("er-assignments"),
      s"s3://curated-bucket/curated/entity-resolution/run=$run/researchers/",
      None
    )
    val build = measure("name-index build") {
      ResearcherNameIndexBuilder
        .build(input, NameIndexBounds.of(100, Int.MaxValue).fold(sys.error, identity))
        .fold(e => sys.error(e.toString), identity)
    }
    println(
      s"name-index build: ${build.candidates.size} candidates, ${build.markers.size} markers, " +
        s"${build.rejects.size} rejects"
    )
  }

  def main(args: Array[String]): Unit =
    args.toList match {
      case "neptune" :: works :: Nil => neptune(works.toInt)
      case "metrics" :: researchers :: Nil => metrics(researchers.toInt)
      case "nameindex" :: researchers :: assignments :: Nil =>
        nameIndex(researchers.toInt, assignments.toInt)
      case _ =>
        System.err.println(
          "usage: neptune <works> | metrics <researchers> | nameindex <researchers> <assignments>"
        )
        sys.exit(2)
    }
}

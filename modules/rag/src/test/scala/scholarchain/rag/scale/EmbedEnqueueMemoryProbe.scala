package scholarchain.rag.scale

import java.lang.management.ManagementFactory

import scholarchain.core.ids.{ChunkId, CoauthorEdgeId, ContentHash, GraphEdgeId, IdOrdering}
import scholarchain.core.model.{
  CoauthorEdge, GraphEdge, GraphEdgeType, GraphNode, GraphNodeType, TimeWindow
}
import scholarchain.rag.RagFixtures
import scholarchain.rag.cli.LoadExportWriter
import scholarchain.rag.ingest.BoundedIngestion
import scholarchain.rag.render.GraphRecords
import scholarchain.storage.rows.{ExportSource, SemanticSummary, SparkLoadExport}
import scholarchain.storage.s3.{InMemoryObjectStore, S3Location}

/**
 * Opt-in memory probe of embed-enqueue's export path (never run by `sbt check`): writes a synthetic
 * Spark load export of `works` works in the five datasets embed-enqueue opens, with per-work ratios
 * at the midpoint of agent-report-18's 50K estimates (1.55 researchers, 4 AUTHORED, 2 HAS_TOPIC, 1
 * PUBLISHED_IN edge per work and 1 AFFILIATED_WITH per researcher; 11.4 coauthor-edge rows and 3.1
 * metrics rows per work over 2 windows; Spark summaries: one per metrics row and per work, 0.45
 * communities per work, plus the topics; about 30 rows per work in all), then reports the live heap
 * after a full GC: with only the export in memory, after `BoundedIngestion.openExport`-style
 * verification and `records` decoding, and after `prepare` (render and unit checks).
 *
 * Run: `java -Xmx2g -cp <rag Test/fullClasspath> scholarchain.rag.scale.EmbedEnqueueMemoryProbe
 * <works>`.
 */
object EmbedEnqueueMemoryProbe {
  private val Windows = Vector(TimeWindow(2003, 2014), TimeWindow(2015, 2026))

  private def liveMb(): Long = {
    var i = 0
    while (i < 3) { System.gc(); Thread.sleep(200); i += 1 }
    ManagementFactory.getMemoryMXBean.getHeapMemoryUsage.getUsed / (1024 * 1024)
  }

  def records(works: Int): GraphRecords = {
    val researchers = (works * 1.55).toInt
    val topics = math.max(1, (works * 0.06).toInt)
    val institutions = math.max(1, (works * 0.13).toInt)
    val venues = math.max(1, works / 100)
    val communities = math.max(1, (works * 0.45 / Windows.size).toInt)
    def rid(i: Int) = RagFixtures.rid(s"probe-researcher-$i")
    def wid(i: Int) = s"openalex:W${1000000 + i}"
    def tid(i: Int) = s"openalex:T${10000 + i}"
    def iid(i: Int) = s"openalex:I${20000 + i}"
    def vid(i: Int) = s"openalex:S${30000 + i}"
    val rids = (0 until researchers).map(rid).toVector
    def node(t: GraphNodeType, id: String, props: Map[String, String]) =
      GraphNode(GraphNode.SchemaVersion, id, t, props, RagFixtures.prov(id))
    def edge(t: GraphEdgeType, from: String, to: String) = {
      GraphEdge(
        GraphEdge.SchemaVersion,
        GraphEdgeId.of(t, from, to, RagFixtures.GraphPolicy, Vector(s"$from>$to")).toOption.get,
        t,
        from,
        to,
        RagFixtures.GraphPolicy,
        Vector(s"$from>$to"),
        Map.empty,
        RagFixtures.prov(from, to)
      )
    }
    val authors = (0 until works).map(w =>
      w -> (0 until 4).map(k => (w * 3 + k * 7919) % researchers)
    )
    val nodes =
      rids.zipWithIndex.map { case (id, i) =>
        node(GraphNodeType.Researcher, id, Map("displayName" -> s"Researcher Number $i"))
      } ++ (0 until works).map(w =>
        node(
          GraphNodeType.Work,
          wid(w),
          Map(
            "title" -> s"A study of collaboration structure in scholarly networks, part $w",
            "year" -> (2003 + w % 24).toString
          )
        )
      ) ++ (0 until topics).map(t =>
        node(GraphNodeType.Topic, tid(t), Map("name" -> s"Topic $t"))
      ) ++
        (0 until institutions).map(i =>
          node(GraphNodeType.Institution, iid(i), Map("name" -> s"Institute of Studies $i"))
        ) ++ (0 until venues).map(v =>
          node(GraphNodeType.Venue, vid(v), Map("name" -> s"Venue $v"))
        )
    val edges =
      authors.flatMap { case (w, as) =>
        as.distinct.map(a => edge(GraphEdgeType.Authored, rids(a), wid(w)))
      } ++ (0 until works).flatMap(w =>
        Vector(
          edge(GraphEdgeType.HasTopic, wid(w), tid(w % topics)),
          edge(GraphEdgeType.HasTopic, wid(w), tid((w * 7 + 1) % topics)),
          edge(GraphEdgeType.PublishedIn, wid(w), vid(w % venues))
        )
      ) ++ rids.zipWithIndex.map { case (id, i) =>
        edge(GraphEdgeType.AffiliatedWith, id, iid((i * 13) % institutions))
      }
    val perWindow = (works * 11.4 / Windows.size).toInt
    val coauthors = for {
      (w, i) <- Windows.zipWithIndex
      k <- 0 until perWindow
      // Distinct pairs: the k / researchers term shifts every round over the researchers.
      a = rids(k % researchers)
      b = rids((k * 5 + 3 + i + k / researchers) % researchers)
      if a != b
    } yield {
      val (x, y) = if (IdOrdering.compare(a, b) < 0) (a, b) else (b, a)
      CoauthorEdge(
        CoauthorEdge.SchemaVersion,
        CoauthorEdgeId.of(x, y, w.startYear, w.endYear, RagFixtures.GraphPolicy).toOption.get,
        x,
        y,
        w.startYear,
        w.endYear,
        RagFixtures.GraphPolicy,
        1L + k % 4,
        w.startYear,
        w.endYear,
        Vector(wid(k % works)),
        None,
        RagFixtures.prov(x, y)
      )
    }
    val base = RagFixtures.metricsRow(RagFixtures.r("alice"), 1.0)
    val metrics = for {
      w <- Windows
      (id, i) <- rids.zipWithIndex
    } yield base.copy(metrics =
      base.metrics.copy(
        researcherId = id,
        windowStartYear = w.startYear,
        windowEndYear = w.endYear,
        communityId = Some(s"comm-${w.startYear}-${i % communities}")
      )
    )
    val template = RagFixtures.records.pathSummaries.head
    def summary(entity: String, docType: String, n: Int): SemanticSummary = {
      val text = s"Spark $docType text for $entity, number $n, with a sentence of context."
      val hash = ContentHash.ofText(text)
      template.copy(
        chunkId = ChunkId.of(entity, template.summaryVersion, docType, None, hash).toOption.get,
        entityId = entity,
        text = text,
        textHash = hash,
        evidenceRefs = Vector(entity),
        provenance =
          template.provenance.copy(sourceRecordIds = Vector(entity), contentHash = Some(hash)),
        documentType = docType
      )
    }
    val summaries =
      metrics.zipWithIndex.map { case (m, n) =>
        summary(m.metrics.researcherId, "researcher-profile", n)
      } ++
        (0 until works).map(w => summary(wid(w), "work-summary", w)) ++
        (0 until communities * Windows.size).map(c =>
          summary(s"comm-$c", "community-summary", c)
        ) ++
        (0 until topics).map(t => summary(tid(t), "topic-summary", t))
    GraphRecords(
      nodes.toVector,
      edges.toVector,
      coauthors.toVector,
      metrics.toVector,
      RagFixtures.records.pathSummaries ++ summaries.toVector
    )
  }

  def main(args: Array[String]): Unit = {
    val works = args.headOption.map(_.toInt).getOrElse(2000)
    val dir =
      S3Location("graph-bucket", s"graph/spark-graph-analytics/run=${RagFixtures.GraphRunId}/")
    val store = new InMemoryObjectStore(Set("graph-bucket"))
    val rows = {
      val r = records(works)
      val n = LoadExportWriter.rows(r).map(_._2.size).sum
      LoadExportWriter.write(store, dir, RagFixtures.GraphRunId, r)
      n
    }
    val m0 = liveMb()
    val t0 = System.nanoTime()
    val verified = SparkLoadExport.open(
      ExportSource.objectStore(store, dir),
      RagFixtures.GraphRunId,
      BoundedIngestion.ExportDatasets,
      BoundedIngestion.MaxExportRecordsCap.toLong,
      SparkLoadExport.MaxCompressedBytesCap
    ).fold(ps => throw new IllegalStateException(ps.take(3).mkString("; ")), identity)
    val recs = BoundedIngestion.records(verified).fold(
      es => throw new IllegalStateException(es.take(3).mkString("; ")),
      identity
    )
    val m1 = liveMb()
    val t1 = System.nanoTime()
    val (units, rejects, _) = BoundedIngestion.prepare(RagFixtures.run, recs)
    val m2 = liveMb()
    val t2 = System.nanoTime()
    println(
      s"PROBE works=$works rows=$rows exportOnlyMb=$m0 afterDecodeMb=$m1 afterPrepareMb=$m2 " +
        s"units=${units.size} rejects=${rejects.size} decodeS=${(t1 - t0) / 1000000000L} " +
        s"prepareS=${(t2 - t1) / 1000000000L} maxHeapMb=${Runtime.getRuntime.maxMemory /
            (1024 * 1024)}"
    )
    // Keep everything reachable until the last measurement.
    if (verified.datasets.isEmpty && recs.nodes.isEmpty && units.isEmpty) println("empty")
  }
}

package scholarchain.er.scale

import java.io.BufferedWriter
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import javax.management.{Notification, NotificationEmitter, NotificationListener}
import javax.management.openmbean.CompositeData

import scala.jdk.CollectionConverters.*

import com.sun.management.GarbageCollectionNotificationInfo
import scholarchain.core.json.CoreJson
import scholarchain.core.model.RunManifest
import scholarchain.er.Fx
import scholarchain.er.input.{ExportInputs, ExportReader}
import scholarchain.er.pipeline.ResolveCli
import scholarchain.er.policy.{MatchPolicy, Thresholds}
import scholarchain.er.resolve.{Resolver, ResolverSettings}
import scholarchain.core.config.EntityResolutionConfig

/**
 * Memory and time probe of the entity-resolution stage on a synthetic export (measurement tool, not
 * a test; run on demand with a fixed heap, for example `java -Xmx6g -cp <entityResolution
 * Test/fullClasspath> scholarchain.er.scale.ScaleProbe --works 3000 --dir <scratch>`).
 *
 * It writes a [[ScaleWorld]] export to disk the way Hadoop does (graph-export-manifest-v1, two
 * candidate part files, four normalize part files), then runs the production path in phases:
 * `ExportReader.read`, `Resolver.run`, `ResolveCli.writeAll`. After each phase it forces a full
 * collection and records the live heap; during each phase a GC listener records the largest heap
 * occupancy left after any collection (the phase's peak live set, transients included). Output is
 * one JSON object on stdout.
 */
object ScaleProbe {

  private object GcWatch extends NotificationListener {
    @volatile var maxAfterGc: Long = 0L
    def reset(): Unit = maxAfterGc = 0L
    def handleNotification(n: Notification, hb: AnyRef): Unit =
      if (n.getType == GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION) {
        val info = GarbageCollectionNotificationInfo.from(n.getUserData.asInstanceOf[CompositeData])
        val used = info.getGcInfo.getMemoryUsageAfterGc.asScala.values.map(_.getUsed).sum
        if (used > maxAfterGc) maxAfterGc = used
      }
    def install(): Unit =
      ManagementFactory.getGarbageCollectorMXBeans.asScala.foreach {
        case e: NotificationEmitter => e.addNotificationListener(this, null, null)
        case _ => ()
      }
  }

  private def live(): Long = {
    System.gc(); System.gc()
    val rt = Runtime.getRuntime
    rt.totalMemory - rt.freeMemory
  }

  private def writePart(dir: Path, name: String, lines: Iterator[String]): Unit = {
    Files.createDirectories(dir)
    val w: BufferedWriter = Files.newBufferedWriter(dir.resolve(name), StandardCharsets.UTF_8)
    try lines.foreach { l => w.write(l); w.write('\n') }
    finally w.close()
  }

  private def enc[A: upickle.default.Writer: scholarchain.core.validation.Validator](a: A) =
    CoreJson.encode(a).fold(e => throw new IllegalStateException(e.toString), identity)

  /** Writes `in` as a Hadoop graph export with `parts` part files per dataset. */
  def writeExport(dir: Path, in: ExportInputs): Long = {
    def split[A](
        path: String,
        xs: Vector[A],
        parts: Int
    )(implicit w: upickle.default.Writer[A], v: scholarchain.core.validation.Validator[A]) = {
      val names = (0 until parts).map(i => f"part-r-$i%05d").toVector
      names.zipWithIndex.foreach { case (n, i) =>
        writePart(
          dir.resolve(path),
          n,
          xs.indices.iterator.filter(_ % parts == i).map(j => enc(xs(j)))
        )
      }
      ujson.Arr.from(names.map(ujson.Str(_)))
    }
    val ds = Vector(
      (
        "match-candidates",
        "candidates/match-candidates",
        "match-candidate-v1",
        split("candidates/match-candidates", in.candidates, 2)
      ),
      (
        "author-mentions",
        "normalize/mentions",
        "author-mention-v1",
        split("normalize/mentions", in.mentions, 4)
      ),
      ("works", "normalize/works", "work-v2", split("normalize/works", in.works, 4))
    )
    val manifest = ujson.Obj(
      "schemaVersion" -> "graph-export-manifest-v1",
      "runId" -> in.hadoopRunId,
      "datasets" -> ujson.Arr.from(ds.map { case (n, p, v, f) =>
        ujson.Obj("name" -> n, "path" -> p, "schemaVersion" -> v, "files" -> f)
      })
    )
    Files.write(
      dir.resolve(ExportReader.ManifestFile),
      manifest.render().getBytes(StandardCharsets.UTF_8)
    )
    Files.walk(dir).iterator().asScala.filter(Files.isRegularFile(_)).map(Files.size).sum
  }

  def main(args: Array[String]): Unit = {
    val a = args.grouped(2).map(p => p(0).stripPrefix("--") -> p(1)).toMap
    val works = a("works").toInt
    val dir = Paths.get(a("dir"))
    val params = ScaleWorld.Params(
      works = works,
      seed = a.get("seed").map(_.toLong).getOrElse(15L),
      surnameExponent = a.get("surname-exponent").map(_.toDouble).getOrElse(0.75),
      givenExponent = a.get("given-exponent").map(_.toDouble).getOrElse(0.8),
      researchersPerWork = a.get("researchers-per-work").map(_.toDouble).getOrElse(2.0),
      productivityExponent = a.get("productivity-exponent").map(_.toDouble).getOrElse(0.5)
    )
    val out = scala.collection.mutable.LinkedHashMap.empty[String, ujson.Value]
    val t0 = System.nanoTime()
    val exportDir = dir.resolve("export")
    if (!Files.exists(exportDir.resolve(ExportReader.ManifestFile))) {
      val world = ScaleWorld.build(params)
      world.stats.foreach { case (k, v) => out(k) = v.toDouble }
      out("exportBytes") = writeExport(exportDir, world.inputs).toDouble
    } else out("exportReused") = true
    out("buildMs") = ((System.nanoTime() - t0) / 1000000).toDouble
    val base = live()
    GcWatch.install()
    out("maxHeapBytes") = Runtime.getRuntime.maxMemory.toDouble
    out("baselineLiveBytes") = base.toDouble

    def phase[A](name: String)(f: => A): A = {
      GcWatch.reset()
      val s = System.nanoTime()
      val r = f
      out(s"$name.ms") = ((System.nanoTime() - s) / 1000000).toDouble
      out(s"$name.peakLiveAfterGcBytes") = (GcWatch.maxAfterGc - base).toDouble
      out(s"$name.liveAfterBytes") = (live() - base).toDouble
      r
    }

    val inputs = phase("read")(ExportReader.read(exportDir).fold(
      e => throw new IllegalStateException(e),
      identity
    ))
    out("inputCandidates") = inputs.candidates.size.toDouble
    out("inputMentions") = inputs.mentions.size.toDouble
    out("inputRejects") = inputs.rejects.size.toDouble
    val cfg = EntityResolutionConfig("er-policy-v2", 0.90, 0.15, 0.35, 0.85)
    val policy = MatchPolicy.fromConfig(cfg).toOption.get
    val result = phase("resolve")(
      Resolver.run(inputs, ResolverSettings(policy, Fx.RunId, "2026-11-22T00:00:00Z", None))
    )
    a.get("histogram").foreach { f =>
      // Live-object histogram after the resolve phase (inputs and result retained), via jcmd.
      val pid = ProcessHandle.current().pid().toString
      new ProcessBuilder("jcmd", pid, "GC.class_histogram")
        .redirectOutput(new java.io.File(f))
        .start()
        .waitFor(): Unit
    }
    out("pairDecisions") = result.pairDecisions.size.toDouble
    out("assignments") = result.assignments.size.toDouble
    out("researchers") = result.researchers.size.toDouble
    out("candidateRejects") = result.candidateRejects.size.toDouble
    val manifest = RunManifest
      .create(
        "entity-resolution",
        Fx.CodeSha,
        "sha256:" + "0" * 64,
        Vector(Fx.snap(scholarchain.core.model.SourceType.Dblp)),
        Vector(inputs.hadoopRunId),
        Map.empty,
        1
      )
      .fold(e => throw new IllegalStateException(e.toString), identity)
    val erOut = dir.resolve("er-out")
    phase("write")(ResolveCli.writeAll(erOut, manifest, cfg, inputs, result, None))
    out("outputBytes") =
      Files.walk(
        erOut
      ).iterator().asScala.filter(Files.isRegularFile(_)).map(Files.size).sum.toDouble
    val peak = Vector("read", "resolve", "write").map(p => out(s"$p.peakLiveAfterGcBytes").num).max
    out("peakLiveAfterGcBytes") = peak
    out("peakLiveBytesPerCandidate") = peak / math.max(1.0, inputs.candidates.size.toDouble)
    out("thresholdsUsed") = Thresholds.of(cfg).toString
    println(ujson.Obj.from(out).render(indent = 2))
  }
}

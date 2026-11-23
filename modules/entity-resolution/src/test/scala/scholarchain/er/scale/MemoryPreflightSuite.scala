package scholarchain.er.scale

import java.nio.file.Files

import scala.jdk.CollectionConverters.*

import scholarchain.er.Fx
import scholarchain.er.pipeline.{ExportFixture, MemoryPreflight, ResolveCli}
import scholarchain.er.review.Repo

/** `er-memory-preflight-v1`: verdicts, and the refusal before any decoding or output. */
class MemoryPreflightSuite extends munit.FunSuite {
  import MemoryPreflight.*

  private val GiB = 1024L * 1024L * 1024L

  test("the floor is linear in candidates and mentions, and the recommendation adds GC headroom") {
    val e = evaluate(1000000L, 140000L, 16 * GiB)
    assertEquals(e.liveFloorBytes, 1000000L * LiveBytesPerCandidate + 140000L * LiveBytesPerMention)
    assertEquals(e.recommendedHeapBytes, math.ceil(e.liveFloorBytes * GcHeadroom).toLong)
    assert(GcHeadroom > 1.0)
    assertEquals(e.verdict, Verdict.Ok)
  }

  test(
    "verdicts: OK at the recommendation, LOW_HEADROOM between floor and it, INSUFFICIENT below"
  ) {
    val e = evaluate(500000L, 70000L, 1L)
    assertEquals(evaluate(500000L, 70000L, e.recommendedHeapBytes).verdict, Verdict.Ok)
    assertEquals(evaluate(500000L, 70000L, e.recommendedHeapBytes - 1).verdict, Verdict.LowHeadroom)
    assertEquals(evaluate(500000L, 70000L, e.liveFloorBytes).verdict, Verdict.LowHeadroom)
    assertEquals(evaluate(500000L, 70000L, e.liveFloorBytes - 1).verdict, Verdict.Insufficient)
    assertEquals(evaluate(0L, 0L, 1L).verdict, Verdict.Ok)
  }

  test("the 10K and 50K estimates against a default m5.xlarge heap (a quarter of 16 GiB)") {
    val defaultHeap = 4 * GiB
    // 10K: low and high candidate estimates (work order 10), mentions 110-150k.
    assertEquals(evaluate(300000L, 110000L, defaultHeap).verdict, Verdict.Ok)
    assertEquals(evaluate(2000000L, 150000L, defaultHeap).verdict, Verdict.Insufficient)
    // 50K high: no heap a 16 GiB node can give is enough.
    assertEquals(evaluate(10000000L, 750000L, 14 * GiB).verdict, Verdict.Insufficient)
    assert(evaluate(2000000L, 150000L, defaultHeap).line.contains("verdict=INSUFFICIENT"))
  }

  private def args(dir: java.nio.file.Path, out: java.nio.file.Path, extra: String*) =
    (Vector(
      "--export",
      dir.toString,
      "--config",
      Repo.module.resolve("config/er-local.yaml").toString,
      "--out",
      out.toString,
      "--code-version",
      Fx.CodeSha,
      "--attempt",
      "1",
      "--decided-at",
      "2026-11-22T00:00:00Z"
    ) ++ extra).toArray

  test("enforce refuses an insufficient heap before decoding and writes nothing") {
    val world = ScaleWorld.build(ScaleWorld.Params(works = 20, seed = 3L))
    val dir = ExportFixture.write(Files.createTempDirectory("er-preflight"), world.inputs)
    val out = Files.createTempDirectory("er-preflight-out")
    val r = ResolveCli.run(args(dir, out), Map.empty, 1024L)
    assert(r.isLeft, r.toString)
    val msg = r.swap.toOption.get
    assert(msg.contains(Version), msg)
    assert(msg.contains(s"${world.inputs.candidates.size} candidates"), msg)
    assert(msg.contains("no candidate was dropped"), msg)
    assertEquals(Files.list(out).iterator().asScala.toVector, Vector.empty)
  }

  test(
    "warn proceeds with the same heap and resolves every candidate; enforce passes when it fits"
  ) {
    val world = ScaleWorld.build(ScaleWorld.Params(works = 20, seed = 3L))
    val dir = ExportFixture.write(Files.createTempDirectory("er-preflight"), world.inputs)
    val warnOut = Files.createTempDirectory("er-preflight-out")
    val warned = ResolveCli.run(args(dir, warnOut, "--memory-preflight", "warn"), Map.empty, 1024L)
    assert(warned.isRight, warned.toString)
    val okOut = Files.createTempDirectory("er-preflight-out")
    val ok = ResolveCli.run(args(dir, okOut), Map.empty, 64 * GiB)
    assert(ok.isRight, ok.toString)
    def pairLines(o: java.nio.file.Path) = {
      val run = Files.list(o).iterator().asScala.toVector.head
      Files.readAllLines(run.resolve("pair-decisions/part-00000.jsonl")).asScala.toVector
    }
    assertEquals(pairLines(warnOut).size, world.inputs.candidates.size)
    // The preflight never changes a decision: both runs write the same pair decisions.
    assertEquals(pairLines(warnOut), pairLines(okOut))
    assert(
      ResolveCli.run(args(dir, okOut, "--memory-preflight", "off"), Map.empty, 64 * GiB).isLeft
    )
  }
}

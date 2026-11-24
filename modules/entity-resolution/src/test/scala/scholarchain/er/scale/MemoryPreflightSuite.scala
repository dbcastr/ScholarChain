package scholarchain.er.scale

import java.nio.file.Files

import scala.jdk.CollectionConverters.*

import scholarchain.er.Fx
import scholarchain.er.pipeline.{ExportFixture, MemoryPreflight, ResolveCli}
import scholarchain.er.review.Repo

/**
 * `er-memory-preflight-v2`: calibration, verdicts, and the refusal before any decoding or output.
 */
class MemoryPreflightSuite extends munit.FunSuite {
  import MemoryPreflight.*

  private val GiB = 1024L * 1024L * 1024L
  private val MiB = 1024L * 1024L

  // p15-10k-02 (work order 28): 842,092 candidates, 139,941 mentions, -Xmx6g, and the G1 log's
  // largest heap after any pause, 3280 MiB. Written out here, not read from `Calibration`, so a
  // change of the recorded evidence also fails this suite.
  private val TenKCandidates = 842092L
  private val TenKMentions = 139941L
  private val TenKObservedBytes = 3280L * MiB
  private val TenKHeap = 6 * GiB

  test("calibration: the 10K floor covers the observed 3280 MiB peak with at least a 10% margin") {
    val e = evaluate(TenKCandidates, TenKMentions, TenKHeap)
    // v1 (2400 / 6000 bytes) estimated 2,860,666,800 bytes here, 17% below the observation.
    assert(e.liveFloorBytes >= TenKObservedBytes, e.line)
    assert(e.liveFloorBytes.toDouble >= TenKObservedBytes * 1.10, e.line)
    assertEquals(e.liveFloorBytes, 3828338800L)
    assertEquals(e.recommendedHeapBytes, 5742508200L)
    assertEquals(
      (Calibration.ObservedCandidates, Calibration.ObservedMentions),
      (TenKCandidates, TenKMentions)
    )
    assertEquals(Calibration.ObservedPeakHeapAfterGcBytes, TenKObservedBytes)
    assert(e.liveFloorBytes.toDouble >= TenKObservedBytes * Calibration.SafetyMargin)
  }

  test("calibration: the 10K run's 6 GiB heap stays OK, with the exact v2 preflight line") {
    val e = evaluate(TenKCandidates, TenKMentions, TenKHeap)
    assertEquals(e.verdict, Verdict.Ok)
    // The GiB values follow the JVM's default locale (the stage script accepts '.' or ',').
    assertEquals(
      e.line.replace(',', '.'),
      "entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 " +
        "mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK"
    )
  }

  test(
    "calibration: a heap equal to the observed after-GC peak is INSUFFICIENT, not LOW_HEADROOM"
  ) {
    // The 10K run never had less than 3280 MiB of occupied heap after a pause; a -Xmx of exactly
    // that leaves no room to allocate. v1 called it LOW_HEADROOM and let the run start.
    assertEquals(
      evaluate(TenKCandidates, TenKMentions, TenKObservedBytes).verdict,
      Verdict.Insufficient
    )
    // The heap the 10K run reported as committed in its last minute (5380 MiB) is LOW_HEADROOM.
    assertEquals(evaluate(TenKCandidates, TenKMentions, 5380L * MiB).verdict, Verdict.LowHeadroom)
  }

  test("calibration: the synthetic scale-probe observations stay below their estimates") {
    // ScaleProbe, Phase 15: 31.5k mentions with 108.4k or 233.5k candidates peaked at 463 MB and
    // 776 MB (decimal megabytes).
    assert(evaluate(108400L, 31500L, 64 * GiB).liveFloorBytes >= 463000000L)
    assert(evaluate(233500L, 31500L, 64 * GiB).liveFloorBytes >= 776000000L)
  }

  test("verdict boundaries at the 10K counts: OK, LOW_HEADROOM and INSUFFICIENT, byte-exact") {
    val e = evaluate(TenKCandidates, TenKMentions, TenKHeap)
    def at(h: Long) = evaluate(TenKCandidates, TenKMentions, h).verdict
    assertEquals(at(e.recommendedHeapBytes), Verdict.Ok)
    assertEquals(at(e.recommendedHeapBytes - 1), Verdict.LowHeadroom)
    assertEquals(at(e.liveFloorBytes), Verdict.LowHeadroom)
    assertEquals(at(e.liveFloorBytes - 1), Verdict.Insufficient)
  }

  test("50K projections at the planned 12 GiB heap (5x mentions; 5x and 10x candidates)") {
    val heap = 12 * GiB
    val five = evaluate(5 * TenKCandidates, 5 * TenKMentions, heap)
    assertEquals(five.liveFloorBytes, 19141694000L)
    assertEquals(five.recommendedHeapBytes, 28712541000L)
    assertEquals(five.verdict, Verdict.Insufficient)
    val ten = evaluate(10 * TenKCandidates, 5 * TenKMentions, heap)
    assertEquals(ten.liveFloorBytes, 32825689000L)
    assertEquals(ten.recommendedHeapBytes, 49238533500L)
    assertEquals(ten.verdict, Verdict.Insufficient)
    // The largest ER heap of an r5.2xlarge primary (44 GiB, agent-report-50) holds the 5x
    // recommendation, but only the 10x floor.
    assertEquals(evaluate(5 * TenKCandidates, 5 * TenKMentions, 44 * GiB).verdict, Verdict.Ok)
    assertEquals(
      evaluate(10 * TenKCandidates, 5 * TenKMentions, 44 * GiB).verdict,
      Verdict.LowHeadroom
    )
  }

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

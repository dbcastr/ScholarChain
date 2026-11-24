package scholarchain.er.pipeline

/**
 * Memory preflight of the entity-resolution job (`er-memory-preflight-v2`).
 *
 * The resolver holds every candidate, mention and decision of one run in one JVM (the stage runs on
 * the EMR primary node). Before anything is decoded, the job counts the candidate and mention lines
 * of the export (a streamed pass, no decoding) and compares a heap estimate with the JVM's maximum
 * heap (`Runtime.maxMemory`, set by `-Xmx` or the JVM default of a quarter of RAM):
 *
 *   - `liveFloorBytes` = candidates x `LiveBytesPerCandidate` + mentions x `LiveBytesPerMention`:
 *     the live heap the run is estimated to need at its peak, calibrated on real data with a safety
 *     margin (see "Coefficients" below);
 *   - `recommendedHeapBytes` = `liveFloorBytes` x `GcHeadroom`: the `-Xmx` to configure;
 *   - verdict `OK` when the maximum heap reaches the recommendation, `LOW_HEADROOM` when it holds
 *     the floor but not the recommendation (the run proceeds; garbage collection may be slow), and
 *     `INSUFFICIENT` when it is below the floor (the run would very likely run out of memory, or
 *     spend most of its time in garbage collection).
 *
 * With `--memory-preflight enforce` (the default) an `INSUFFICIENT` verdict refuses the run before
 * any decoding or output, with exit status 2 and a message naming the heap to configure; nothing is
 * dropped or truncated, so no match is lost silently. `warn` reports the verdict and proceeds. The
 * verdict line is always written to standard error (the EMR step log). The estimate is never
 * written to a run output, because the maximum heap is a property of the machine, not of the run.
 *
 * Coefficients (`er-memory-preflight-v2`, Phase 15 work order 28). Peak heap after any collection,
 * Java 17, G1, on the `er-input-io-v1`/`er-output-io-v1` code:
 *
 *   1. Shape, synthetic (`scholarchain.er.scale.ScaleProbe`): two 3000-work exports with the same
 *      31.5k mentions and 108.4k or 233.5k candidates peaked at 463 MB and 776 MB, which gives 2505
 *      bytes per candidate and 6073 bytes per mention. v1 used these, rounded down to 2400 and
 *      6000.
 *   2. Level, real data (pipeline run p15-10k-02, ER run `run-83b49299...`, policy er-policy-v2,
 *      `-Xmx6g`): 842,092 candidates and 139,941 mentions; the G1 log's largest heap after any
 *      pause over the whole run was 3280 MiB (3,439,329,280 bytes), with no full collection. This
 *      is an upper bound on the live data (after a young pause the old generation can still hold
 *      garbage). v1 estimated 2.66 GiB there, about 17% below the observation.
 *   3. Calibration: both synthetic coefficients are scaled by one real-data factor, the observation
 *      divided by the synthetic estimate at the same counts (3,439,329,280 / 2,959,302,153 =
 *      1.162), then by a safety margin of 1.10, and rounded up to the next 50 bytes: 2505 x 1.162 x
 *      1.10 = 3202 -> 3250 bytes per candidate, 6073 x 1.162 x 1.10 = 7764 -> 7800 bytes per
 *      mention. Scaling both by one factor keeps the synthetic per-candidate to per-mention ratio,
 *      because one real data point cannot separate the two coefficients.
 *
 * Consequences: at the p15-10k-02 counts the floor is 3,828,338,800 bytes (3.57 GiB, 1.113 x the
 * observed 3280 MiB) and the recommendation 5.35 GiB, so the run's 6 GiB heap stays `OK`; the two
 * synthetic observations stay below their estimates (1.29 x). One real data point is a weak
 * calibration: candidates and mentions with other record sizes (another input, a larger subset) can
 * move the real-data factor either way. `MemoryPreflightSuite` pins the observation, the margin and
 * the boundaries. A change of the resolver's memory profile or of the coefficients requires a new
 * measurement and a new version label.
 */
object MemoryPreflight {
  val Version = "er-memory-preflight-v2"

  val LiveBytesPerCandidate: Long = 3250L
  val LiveBytesPerMention: Long = 7800L
  val GcHeadroom: Double = 1.5

  /** Calibration evidence of `Version` (documentation and tests; never read by `evaluate`). */
  object Calibration {

    /** p15-10k-02: candidates, mentions, and the largest G1 heap after any pause (3280 MiB). */
    val ObservedCandidates: Long = 842092L
    val ObservedMentions: Long = 139941L
    val ObservedPeakHeapAfterGcBytes: Long = 3280L * 1024L * 1024L

    /** The margin the floor keeps above the observation at the observed counts, at least. */
    val SafetyMargin: Double = 1.10
  }

  val Modes: Set[String] = Set("enforce", "warn")

  sealed abstract class Verdict(val wire: String) extends Product with Serializable
  object Verdict {
    case object Ok extends Verdict("OK")
    case object LowHeadroom extends Verdict("LOW_HEADROOM")
    case object Insufficient extends Verdict("INSUFFICIENT")
  }

  final case class Estimate(
      candidates: Long,
      mentions: Long,
      liveFloorBytes: Long,
      recommendedHeapBytes: Long,
      maxHeapBytes: Long,
      verdict: Verdict
  ) {
    private def gib(b: Long): String = f"${b / 1073741824.0}%.2f GiB"

    /** The standard-error line (stable keys, for log searches). */
    def line: String =
      s"entity-resolution: memory preflight $Version: candidates=$candidates mentions=$mentions " +
        s"liveFloor=${gib(liveFloorBytes)} recommendedXmx=${gib(recommendedHeapBytes)} " +
        s"maxHeap=${gib(maxHeapBytes)} verdict=${verdict.wire}"

    def refusal: String =
      s"memory preflight $Version refused the run before decoding: $candidates candidates and " +
        s"$mentions mentions need at least ${gib(liveFloorBytes)} of live heap " +
        s"(recommended -Xmx ${gib(recommendedHeapBytes)}), but the JVM maximum heap is " +
        s"${gib(maxHeapBytes)}. Nothing was written. Raise the stage JVM -Xmx (or the primary " +
        "node memory); no candidate was dropped."
  }

  def evaluate(candidates: Long, mentions: Long, maxHeapBytes: Long): Estimate = {
    require(candidates >= 0 && mentions >= 0 && maxHeapBytes > 0)
    val floor = candidates * LiveBytesPerCandidate + mentions * LiveBytesPerMention
    val recommended = math.ceil(floor * GcHeadroom).toLong
    val verdict =
      if (maxHeapBytes >= recommended) Verdict.Ok
      else if (maxHeapBytes >= floor) Verdict.LowHeadroom
      else Verdict.Insufficient
    Estimate(candidates, mentions, floor, recommended, maxHeapBytes, verdict)
  }
}

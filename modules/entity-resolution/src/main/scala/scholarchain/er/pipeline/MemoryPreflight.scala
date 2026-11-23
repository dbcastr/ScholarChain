package scholarchain.er.pipeline

/**
 * Memory preflight of the entity-resolution job (`er-memory-preflight-v1`).
 *
 * The resolver holds every candidate, mention and decision of one run in one JVM (the stage runs on
 * the EMR primary node). Before anything is decoded, the job counts the candidate and mention lines
 * of the export (a streamed pass, no decoding) and compares a heap estimate with the JVM's maximum
 * heap (`Runtime.maxMemory`, set by `-Xmx` or the JVM default of a quarter of RAM):
 *
 *   - `liveFloorBytes` = candidates x `LiveBytesPerCandidate` + mentions x `LiveBytesPerMention`:
 *     the live heap the run needs at its peak, from the Phase 15 scale probe (lower bound);
 *   - `recommendedHeapBytes` = `liveFloorBytes` x `GcHeadroom`: the `-Xmx` to configure;
 *   - verdict `OK` when the maximum heap reaches the recommendation, `LOW_HEADROOM` when it holds
 *     the floor but not the recommendation (the run proceeds; garbage collection may be slow), and
 *     `INSUFFICIENT` when it is below the floor (the run would run out of memory).
 *
 * With `--memory-preflight enforce` (the default) an `INSUFFICIENT` verdict refuses the run before
 * any decoding or output, with exit status 2 and a message naming the heap to configure; nothing is
 * dropped or truncated, so no match is lost silently. `warn` reports the verdict and proceeds. The
 * verdict line is always written to standard error (the EMR step log). The estimate is never
 * written to a run output, because the maximum heap is a property of the machine, not of the run.
 *
 * Coefficients: peak live heap after any collection, measured with
 * `scholarchain.er.scale.ScaleProbe` (Java 17, G1) on the `er-input-io-v1`/`er-output-io-v1` code,
 * Phase 15. Two synthetic 3000-work exports with the same 31.5k mentions and 108.4k or 233.5k
 * candidates peaked at 463 MB and 776 MB: 2505 bytes per candidate and 6073 bytes per mention. The
 * constants are rounded down (real records carry longer strings than the synthetic ones), so
 * `INSUFFICIENT` means an out-of-memory failure is all but certain. A change of the resolver's
 * memory profile requires re-measuring them and a new version label.
 */
object MemoryPreflight {
  val Version = "er-memory-preflight-v1"

  val LiveBytesPerCandidate: Long = 2400L
  val LiveBytesPerMention: Long = 6000L
  val GcHeadroom: Double = 1.5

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

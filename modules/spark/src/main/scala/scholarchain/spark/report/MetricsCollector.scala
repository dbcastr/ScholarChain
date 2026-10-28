package scholarchain.spark.report

import java.util.concurrent.atomic.AtomicLong

import scala.collection.concurrent.TrieMap

import org.apache.spark.scheduler.{
  SparkListener,
  SparkListenerJobEnd,
  SparkListenerStageCompleted
}

/** What one Spark stage did: its task count and the bytes and records it shuffled or wrote. */
final case class StageMetrics(
    stageId: Int,
    name: String,
    tasks: Int,
    shuffleWriteBytes: Long,
    shuffleWriteRecords: Long,
    shuffleReadBytes: Long,
    shuffleReadRecords: Long,
    outputBytes: Long,
    outputRecords: Long
)

/**
 * Collects the real stage, partition, and shuffle metrics of a run from the Spark scheduler, so the
 * run report states what the job actually did instead of what the code intends.
 *
 * Bounded by construction: at most `maxStages` stage rows are kept, and the totals are plain
 * counters, so a long run cannot grow the driver's memory through this listener.
 */
final class MetricsCollector(maxStages: Int) extends SparkListener {
  private val stageRows = TrieMap.empty[Int, StageMetrics]
  private val stages = new AtomicLong(0L)
  private val jobs = new AtomicLong(0L)
  private val tasks = new AtomicLong(0L)
  private val shuffleWriteBytes = new AtomicLong(0L)
  private val shuffleWriteRecords = new AtomicLong(0L)
  private val shuffleReadBytes = new AtomicLong(0L)
  private val shuffleReadRecords = new AtomicLong(0L)
  private val outputBytes = new AtomicLong(0L)
  private val outputRecords = new AtomicLong(0L)
  private val executorRunTimeMs = new AtomicLong(0L)

  override def onJobEnd(event: SparkListenerJobEnd): Unit = {
    val _ = jobs.incrementAndGet()
  }

  override def onStageCompleted(event: SparkListenerStageCompleted): Unit = {
    val info = event.stageInfo
    val metrics = info.taskMetrics
    val row = StageMetrics(
      info.stageId,
      info.name,
      info.numTasks,
      metrics.shuffleWriteMetrics.bytesWritten,
      metrics.shuffleWriteMetrics.recordsWritten,
      metrics.shuffleReadMetrics.totalBytesRead,
      metrics.shuffleReadMetrics.recordsRead,
      metrics.outputMetrics.bytesWritten,
      metrics.outputMetrics.recordsWritten
    )
    val _ = stages.incrementAndGet()
    tasks.addAndGet(info.numTasks.toLong): Unit
    shuffleWriteBytes.addAndGet(row.shuffleWriteBytes): Unit
    shuffleWriteRecords.addAndGet(row.shuffleWriteRecords): Unit
    shuffleReadBytes.addAndGet(row.shuffleReadBytes): Unit
    shuffleReadRecords.addAndGet(row.shuffleReadRecords): Unit
    outputBytes.addAndGet(row.outputBytes): Unit
    outputRecords.addAndGet(row.outputRecords): Unit
    executorRunTimeMs.addAndGet(metrics.executorRunTime): Unit
    if (stageRows.size < maxStages) {
      val _ = stageRows.putIfAbsent(info.stageId, row)
    }
  }

  /** The totals, as the run report records them. */
  def totals: Map[String, Long] = Map(
    "jobs" -> jobs.get(),
    "stages" -> stages.get(),
    "tasks" -> tasks.get(),
    "shuffleWriteBytes" -> shuffleWriteBytes.get(),
    "shuffleWriteRecords" -> shuffleWriteRecords.get(),
    "shuffleReadBytes" -> shuffleReadBytes.get(),
    "shuffleReadRecords" -> shuffleReadRecords.get(),
    "outputBytes" -> outputBytes.get(),
    "outputRecords" -> outputRecords.get(),
    "executorRunTimeMs" -> executorRunTimeMs.get()
  )

  /** The kept stage rows, heaviest shuffle first. */
  def topStages(limit: Int): Vector[StageMetrics] =
    stageRows.values.toVector
      .sortBy(s => (-(s.shuffleWriteBytes + s.shuffleReadBytes), s.stageId))
      .take(limit)
}

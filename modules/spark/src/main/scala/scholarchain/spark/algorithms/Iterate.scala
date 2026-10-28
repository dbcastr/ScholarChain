package scholarchain.spark.algorithms

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel

/**
 * What one iterative algorithm did: how many rounds it ran, whether it reached a fixed point, and
 * how many vertices still changed in the last round.
 *
 * `changedInLastIteration` is reported because a single oscillating structure (classically a pair
 * of researchers who coauthor only with each other) keeps the global flag false while the rest of
 * the graph has settled. The count tells a reader which of the two situations a run is in.
 */
final case class Convergence(
    algorithm: String,
    iterations: Int,
    converged: Boolean,
    changedInLastIteration: Long
)

/**
 * Lineage control for the iterative algorithms in this package.
 *
 * Every iteration builds a new RDD from the previous one, so the lineage grows without bound and
 * the DAG scheduler slows down (and recovery replays the whole chain). Each step is therefore
 * persisted and, every `checkpointInterval` iterations, checkpointed, which truncates the lineage
 * to the checkpoint files. The checkpoint directory is set by the job from the run's output root,
 * so checkpoints live beside the run they belong to; when no directory is configured the helper
 * falls back to a local checkpoint, which truncates the lineage in the executors' block manager
 * (adequate for tests, not for a long cluster run).
 */
object Iterate {

  def step[A](rdd: RDD[A], iteration: Int, checkpointInterval: Int): RDD[A] = {
    val persisted = rdd.persist(StorageLevel.MEMORY_AND_DISK)
    if (checkpointInterval > 0 && iteration % checkpointInterval == 0) {
      if (rdd.sparkContext.getCheckpointDir.isDefined) persisted.checkpoint()
      else {
        val _ = persisted.localCheckpoint()
      }
    }
    persisted
  }

  /** Materializes an RDD (so the previous step can be released) without moving a row. */
  def force[A](rdd: RDD[A]): Unit = {
    val _ = rdd.count()
  }

  def release[A](rdd: RDD[A]): Unit = {
    val _ = rdd.unpersist(false)
  }
}

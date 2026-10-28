package scholarchain.spark.runtime

import java.util.concurrent.atomic.AtomicLong

import scala.reflect.ClassTag

import org.apache.spark.rdd.RDD

/** Raised when a driver-side materialization would exceed its configured bound. */
final class DriverBoundExceeded(val what: String, val cap: Int)
    extends RuntimeException(
      s"refusing to materialize '$what' on the driver: more than $cap rows " +
        "(graph-scale results stay distributed; raise sparkAnalytics.maxDriverRows only with a bound)"
    )

/**
 * Evidence that a value is one fixed-width number (or a fixed-width tuple of them) rather than a
 * collection of rows.
 *
 * It exists so that [[Bounded.foldScalar]] can allow the legitimate scalar reductions of this job
 * (a sum, a maximum, a four-number summary) while making the dangerous shape a compile error:
 * `Bounded.foldScalar(rows, Vector.empty[Row])(_ ++ _)` does not compile, because no `Scalar`
 * instance exists for a collection. That is the difference between a convention and a guard.
 */
sealed trait Scalar[A]

object Scalar {
  private val instance: Scalar[Any] = new Scalar[Any] {}
  private def of[A]: Scalar[A] = instance.asInstanceOf[Scalar[A]]

  implicit val scalarLong: Scalar[Long] = of
  implicit val scalarInt: Scalar[Int] = of
  implicit val scalarDouble: Scalar[Double] = of
  implicit val scalarBoolean: Scalar[Boolean] = of

  implicit def scalarTuple2[A: Scalar, B: Scalar]: Scalar[(A, B)] = of
  implicit def scalarTuple3[A: Scalar, B: Scalar, C: Scalar]: Scalar[(A, B, C)] = of
  implicit def scalarTuple4[A: Scalar, B: Scalar, C: Scalar, D: Scalar]: Scalar[(A, B, C, D)] = of
}

/**
 * The only sanctioned way for this job to move a result from executors to the driver.
 *
 * Law (the repository constitution, Phase 6 gate): no stage ever collects the full graph on the
 * driver. Every driver-side result is therefore (a) a scalar aggregate ([[Bounded.count]],
 * [[Bounded.foldScalar]]), or (b) a result whose row count is bounded by configuration before the
 * action runs. [[Bounded.take]] and [[Bounded.topK]] ask for `cap + 1` rows and fail with
 * [[DriverBoundExceeded]] when more come back, so an unbounded result is a loud error instead of a
 * silent driver OOM.
 *
 * Enforcement is a test, not a convention: `DriverCollectionGuardSuite` scans every production
 * source with `DriverActionScan`, which derives the set of distributed values from the sources' own
 * `RDD[...]`/`Dataset[...]` type annotations and then forbids every row-returning driver action on
 * them (including `fold`, `reduce`, `aggregate`, `lookup` and `show`, which carry no bound of their
 * own); and it asserts after a full pipeline run that the largest single driver materialization
 * stayed under the configured bound while the graph itself was larger.
 *
 * Coupling note: the three counters below are process-global. They measure one run, which is what
 * the run report needs, and the suites that assert exact counter values run in a forked JVM with
 * serial execution (`Test/fork` and `Test/parallelExecution := false` in the build). Two concurrent
 * runs in one JVM would share them; a per-run counter object would have to be threaded through
 * every stage signature, which was judged a worse trade than this documented constraint.
 */
object Bounded {
  private val totalRows = new AtomicLong(0L)
  private val largestSingle = new AtomicLong(0L)
  private val actions = new AtomicLong(0L)

  /** Rows moved to the driver since the last [[Bounded.reset]]. */
  def rowsAtDriver: Long = totalRows.get()

  /** The largest single bounded materialization since the last [[Bounded.reset]]. */
  def maxSingleMaterialization: Long = largestSingle.get()

  /** Number of bounded driver actions since the last [[Bounded.reset]]. */
  def driverActions: Long = actions.get()

  def reset(): Unit = {
    totalRows.set(0L)
    largestSingle.set(0L)
    actions.set(0L)
  }

  private def record(rows: Int): Unit = {
    val _ = totalRows.addAndGet(rows.toLong)
    val _ = largestSingle.getAndUpdate(prev => math.max(prev, rows.toLong))
    val _ = actions.incrementAndGet()
  }

  /** A scalar count: one Long reaches the driver, never a row. */
  def count[A](rdd: RDD[A]): Long = rdd.count()

  /**
   * A scalar reduction: the result is one fixed-width value (see [[Scalar]]), so no number of rows
   * can reach the driver however large the graph is. This is the explicit permission for the sums,
   * maxima and numeric summaries the run report needs, and the reason the static scan may forbid
   * `fold`, `reduce` and `aggregate` on distributed values without exception.
   */
  def foldScalar[A: ClassTag: Scalar](rdd: RDD[A], zero: A)(op: (A, A) => A): A =
    rdd.fold(zero)(op)

  /** Up to `cap` rows; more than `cap` is an error naming `what`. */
  def take[A: ClassTag](rdd: RDD[A], cap: Int, what: String): Vector[A] = {
    if (cap < 1) throw new DriverBoundExceeded(what, cap)
    val rows = rdd.take(cap + 1)
    if (rows.length > cap) throw new DriverBoundExceeded(what, cap)
    record(rows.length)
    rows.toVector
  }

  /** The `k` smallest rows under `ord`; `k` must not exceed `cap`. */
  def topK[A: ClassTag](rdd: RDD[A], k: Int, cap: Int, what: String)(implicit
      ord: Ordering[A]
  ): Vector[A] = {
    if (k < 1 || k > cap) throw new DriverBoundExceeded(what, cap)
    val rows = rdd.takeOrdered(k)(ord)
    record(rows.length)
    rows.toVector
  }
}

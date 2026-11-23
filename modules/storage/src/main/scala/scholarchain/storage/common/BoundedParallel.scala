package scholarchain.storage.common

import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong, AtomicReference}

/**
 * How many store calls one load keeps in flight at once (the loader write bound).
 *
 * Source of the value: [[WriteConcurrency.fromHttp]], the smaller of [[WriteConcurrency.Default]]
 * and `core` StorageHttpConfig `storageRuntime.http.maxConnections`. The configuration contract has
 * no loader-concurrency field, so the default is a documented constant, and the configured pool
 * size can only lower it: more writers than pooled connections would only wait for a connection and
 * risk the configured acquisition timeout. Why 8: one DynamoDB PutItem from the loader task takes
 * about 4-10 ms in Region, so 8 writers give roughly 800-2000 writes per second. At 1-3 write
 * request units per metric item that stays under the 4000 write request units per second a new
 * on-demand table accepts before it scales, while a 50K load (about 250,000 items) finishes in
 * minutes instead of the 20-50 minutes of sequential writes. Throttled calls are still retried with
 * the configured backoff ([[Retrier]]) and counted ([[StoreCallStats]]).
 */
final case class WriteConcurrency private (value: Int)

object WriteConcurrency {

  /** Hard cap, independent of configuration (the HTTP pool cap is 200). */
  val Max = 32

  /** The bound used when the configured connection pool allows it (see the class comment). */
  val Default = 8

  /** One call at a time, in input order: exactly the sequential loader. */
  val Sequential: WriteConcurrency = WriteConcurrency(1)

  def of(n: Int): Either[String, WriteConcurrency] =
    if (n < 1 || n > Max) Left(s"write concurrency must be within 1..$Max")
    else Right(WriteConcurrency(n))

  /** min([[Default]], `storageRuntime.http.maxConnections`), at least 1. */
  def fromHttp(http: scholarchain.core.config.StorageHttpConfig): WriteConcurrency =
    WriteConcurrency(math.max(1, math.min(Default, http.maxConnections)))
}

/**
 * Store calls of one load: every attempt, the attempts that were retries, and throttled answers.
 */
final case class StoreCallCounts(calls: Long, retries: Long, throttled: Long)

object StoreCallCounts {
  val zero: StoreCallCounts = StoreCallCounts(0L, 0L, 0L)
}

/**
 * Thread-safe counters of store calls made under a [[Retrier]]. Wrap each attempt with [[observe]]:
 * every attempt is a call, an attempt numbered 2 or more is a retry, and a THROTTLED answer is
 * counted as throttled (it is retried with backoff while the retry budget lasts).
 */
final class StoreCallStats {
  private val calls = new AtomicLong
  private val retries = new AtomicLong
  private val throttled = new AtomicLong

  def observe[A](attempt: Int, result: Either[StorageError, A]): Either[StorageError, A] = {
    calls.incrementAndGet(): Unit
    if (attempt > 1) retries.incrementAndGet(): Unit
    result match {
      case Left(StorageError.Throttled(_)) => throttled.incrementAndGet(): Unit
      case _ => ()
    }
    result
  }

  def snapshot: StoreCallCounts = StoreCallCounts(calls.get, retries.get, throttled.get)
}

/**
 * Runs one task per element with at most `concurrency` tasks running at once, and returns the
 * results in input order.
 *
 *   - Elements with the same `key` (for a store write, its primary key) form one group. A group
 *     runs on one worker, in input order, so two writes of one key never race and behave exactly as
 *     they do sequentially.
 *   - Once a result satisfies `stop`, no further element is started; elements already running
 *     finish. An element that was never started has the result None. With concurrency 1 (or a
 *     single group) everything runs on the calling thread, in input order, exactly as a loop that
 *     stops at the first `stop` result.
 *   - A task that throws anything (any Throwable, fatal errors such as StackOverflowError or
 *     LinkageError included) stops the run: no further element is started, and the first throwable
 *     is rethrown on the calling thread after every worker has finished, so `run` never returns a
 *     result in that case. This is what the sequential path does, where the throwable simply
 *     propagates. Callers therefore never see a partial result as a success.
 * Workers are daemon threads created per call and joined before the call returns, so nothing
 * outlives it.
 */
object BoundedParallel {

  def run[A, B](items: Vector[A], concurrency: WriteConcurrency, key: A => String)(
      task: A => B
  )(stop: B => Boolean): Vector[Option[B]] = {
    val results = new Array[Any](items.size)
    val groups: Array[Vector[Int]] = {
      val byKey = scala.collection.mutable.LinkedHashMap.empty[String, Vector[Int]]
      items.indices.foreach { i =>
        val k = key(items(i))
        byKey.update(k, byKey.getOrElse(k, Vector.empty) :+ i)
      }
      byKey.valuesIterator.toArray
    }
    val stopped = new AtomicBoolean(false)
    def runGroup(g: Vector[Int]): Unit = {
      val it = g.iterator
      while (!stopped.get && it.hasNext) {
        val i = it.next()
        val r = task(items(i))
        results(i) = r
        if (stop(r)) stopped.set(true)
      }
    }
    val workers = math.min(concurrency.value, groups.length)
    if (workers <= 1) groups.foreach(g => if (!stopped.get) runGroup(g))
    else {
      val next = new AtomicInteger(0)
      val failure = new AtomicReference[Throwable](null)
      val threads = (0 until workers).map { w =>
        val t = new Thread(
          () => {
            var g = next.getAndIncrement()
            while (!stopped.get && g < groups.length) {
              // Every Throwable, fatal ones included (StackOverflowError, LinkageError,
              // InternalError, OutOfMemoryError, ...): a worker that died silently would leave its
              // elements None, and the caller would report a partial load as a success.
              try runGroup(groups(g))
              catch {
                case e: Throwable =>
                  failure.compareAndSet(null, e)
                  stopped.set(true)
              }
              g = next.getAndIncrement()
            }
          },
          s"scholarchain-load-writer-$w"
        )
        t.setDaemon(true)
        t
      }
      threads.foreach(_.start())
      var interrupted = false
      threads.foreach { t =>
        var done = false
        while (!done)
          try { t.join(); done = true }
          catch {
            case _: InterruptedException =>
              interrupted = true
              stopped.set(true)
          }
      }
      if (interrupted) Thread.currentThread().interrupt()
      // Thread.join gives the caller a happens-before edge over every write to `results`.
      Option(failure.get).foreach(e => throw e)
    }
    items.indices.toVector.map(i => Option(results(i)).map(_.asInstanceOf[B]))
  }
}

package scholarchain.storage.common

/** One element of a batched stream: a batch to send, or an item too large to send at all. */
sealed abstract class Batched[+A] extends Product with Serializable
object Batched {
  final case class Batch[A](items: Vector[A], bytes: Long) extends Batched[A]
  final case class Oversize[A](item: A, bytes: Long) extends Batched[A]
}

/**
 * Groups a stream into batches bounded by item count and by payload bytes, preserving order.
 * Streaming: at most one batch is held in memory. An item whose own size exceeds `maxBytes` is
 * emitted as `Oversize` (the caller records it as rejected) instead of being sent.
 */
object Batching {

  def group[A](items: Iterator[A], maxCount: Int, maxBytes: Long)(
      sizeOf: A => Long
  ): Iterator[Batched[A]] = {
    require(maxCount >= 1, "maxCount must be >= 1")
    require(maxBytes >= 1, "maxBytes must be >= 1")
    new Iterator[Batched[A]] {
      private val pending = scala.collection.mutable.Queue.empty[Batched[A]]
      private var current = Vector.newBuilder[A]
      private var count = 0
      private var bytes = 0L

      private def flush(): Unit =
        if (count > 0) {
          pending.enqueue(Batched.Batch(current.result(), bytes))
          current = Vector.newBuilder[A]
          count = 0
          bytes = 0L
        }

      private def fill(): Unit =
        while (pending.isEmpty && items.hasNext) {
          val a = items.next()
          val s = sizeOf(a)
          if (s > maxBytes) {
            flush()
            pending.enqueue(Batched.Oversize(a, s))
          } else {
            if (count == maxCount || bytes + s > maxBytes) flush()
            current += a
            count += 1
            bytes += s
          }
        }

      def hasNext: Boolean = {
        fill()
        if (pending.isEmpty) flush()
        pending.nonEmpty
      }

      def next(): Batched[A] =
        if (hasNext) pending.dequeue()
        else throw new NoSuchElementException("no more batches")
    }
  }
}

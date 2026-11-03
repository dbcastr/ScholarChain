package scholarchain.storage.s3

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.ContentHash
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError

/** The object-store port additions: raw bounded reads, foreign objects, and the retry decorator. */
class ObjectStorePortSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val loc = S3Location("graph-bucket", s"graph/spark/run=$GraphRun/load-exports/x.gz")
  private val bytes = "spark bytes".getBytes(StandardCharsets.UTF_8)

  test("a foreign object (no sc-* provenance) is readable raw, bounded, and never overwritten") {
    val store = new InMemoryObjectStore(buckets)
    store.putForeignForTest(loc, bytes)
    assertEquals(store.getBytes(loc, 64L).map(_.map(_.toVector)), Right(Some(bytes.toVector)))
    assert(store.getBytes(loc, 4L).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assert(store.get(loc).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    assertEquals(store.list("graph-bucket", "graph/spark/", 10), Right(Vector(loc)))
    val meta =
      ObjectMetadata(ContentHash.ofBytes(bytes), "x-v1", GraphRun, "application/gzip", Vector("s"))
    assert(store.putIfAbsent(loc, bytes, meta).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(store.getBytes(loc.copy(key = "absent"), 64L), Right(None))
  }

  test("the retry decorator retries transient failures and keeps put-if-absent idempotent") {
    val store = new InMemoryObjectStore(buckets)
    val retrying = ObjectStore.retrying(store, retrier(maxAttempts = 3))
    val meta =
      ObjectMetadata(ContentHash.ofBytes(bytes), "x-v1", GraphRun, "text/plain", Vector("s"))
    store.injectFailures(StorageError.Throttled("slow"), StorageError.Transient("reset"))
    assertEquals(retrying.putIfAbsent(loc, bytes, meta), Right(PutOutcome.Created))
    assertEquals(store.writeCount, 1)
    assertEquals(retrying.putIfAbsent(loc, bytes, meta), Right(PutOutcome.AlreadyPresent))
    // A non-retryable error is not retried: one injected Invalid, then the queue is empty.
    store.injectFailures(StorageError.Invalid("bad"), StorageError.Transient("unused"))
    assert(retrying.get(loc).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(store.get(loc).left.exists(_.isInstanceOf[StorageError.Transient]))
    assertEquals(store.writeCount, 1)
  }

  test("HEAD matches the S3 adapter: foreign object CORRUPT, missing key or bucket None") {
    val store = new InMemoryObjectStore(buckets)
    store.putForeignForTest(loc, bytes)
    assert(store.head(loc).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    assertEquals(store.head(loc.copy(key = "absent")), Right(None))
    // S3 sends no error body on HEAD: a missing bucket is a 404 like a missing key.
    assertEquals(store.head(S3Location("no-such-bucket", "k")), Right(None))
    // GET still tells the two apart.
    assert(store.get(S3Location("no-such-bucket", "k")).left.exists(
      _.isInstanceOf[StorageError.NotFound]
    ))
  }
}

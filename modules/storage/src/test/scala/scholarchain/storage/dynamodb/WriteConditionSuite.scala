package scholarchain.storage.dynamodb

import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.AttrValue.S

/**
 * The two conditions added for the service tables: `NotExistsOrExpired` (claim after expiry) and
 * `AttributesEqual` (compare-and-swap). Their expressions use placeholders only, the write policy
 * keeps them off immutable audit tables and non-mutable items, and the fake evaluates them as
 * DynamoDB does.
 */
class WriteConditionSuite extends munit.FunSuite {

  private def idem(id: String, exp: Long, state: String = "IN_PROGRESS"): Item.Item =
    Map(
      "recordId" -> S(id),
      "recordKey" -> S("IDEMPOTENCY"),
      "state" -> S(state),
      "expiresAt" -> AttrValue.n(exp)
    )

  test("expressions carry placeholders only; record values never reach the expression text") {
    val c = WriteCondition.NotExistsOrExpired("recordId", "expiresAt", 1234L)
    assertEquals(c.expression, "attribute_not_exists(#pk) OR #ttl <= :now")
    assertEquals(c.names, Map("#pk" -> "recordId", "#ttl" -> "expiresAt"))
    assertEquals(c.values, Map(":now" -> AttrValue.n(1234L)))
    val a = WriteCondition.AttributesEqual(Vector(
      "state" -> S("x' OR 1=1"),
      "version" -> AttrValue.n(3L)
    ))
    assertEquals(a.expression, "#a0 = :v0 AND #a1 = :v1")
    assertEquals(a.names, Map("#a0" -> "state", "#a1" -> "version"))
    assert(!a.expression.contains("OR 1=1"))
  }

  test("the fake: absent or expired items can be claimed, live ones cannot") {
    val store = new InMemoryDynamoStore
    val T = LogicalTable.Idempotency
    def claim(item: Item.Item, now: Long) =
      store.putItem(T, item, WriteCondition.NotExistsOrExpired("recordId", "expiresAt", now))
    assertEquals(claim(idem("idem-a", 100L), 50L), Right(()))
    assert(claim(
      idem("idem-a", 200L),
      99L
    ).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assertEquals(claim(idem("idem-a", 300L), 100L), Right(())) // expiresAt <= now: expired
    assertEquals(Item.long(store.items(T).head, "expiresAt"), Some(300L))
  }

  test("the fake: AttributesEqual replaces only when every named attribute matches") {
    val store = new InMemoryDynamoStore
    val T = LogicalTable.Idempotency
    assert(store.putItem(T, idem("idem-b", 100L), WriteCondition.NotExists("recordId")).isRight)
    def swap(expected: Vector[(String, AttrValue)]) =
      store.putItem(T, idem("idem-b", 100L, "COMPLETED"), WriteCondition.AttributesEqual(expected))
    assert(swap(
      Vector("state" -> S("COMPLETED"))
    ).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assert(swap(Vector("state" -> S("IN_PROGRESS"), "expiresAt" -> AttrValue.n(99L))).isLeft)
    assertEquals(
      swap(Vector("state" -> S("IN_PROGRESS"), "expiresAt" -> AttrValue.n(100L))),
      Right(())
    )
    assertEquals(Item.str(store.items(T).head, "state"), Some("COMPLETED"))
    // Against an absent item the condition fails (nothing to compare with).
    assert(store.putItem(
      T,
      idem("idem-c", 1L),
      WriteCondition.AttributesEqual(Vector("state" -> S("IN_PROGRESS")))
    ).isLeft)
  }

  test("the write policy keeps both conditions off audit tables and non-mutable items") {
    val store = new InMemoryDynamoStore
    val bundleItem: Item.Item =
      Map("bundleId" -> S("bundle-x"), "recordKey" -> S("HEADER"), "expiresAt" -> AttrValue.n(1L))
    def invalid(r: Either[StorageError, Unit]) =
      assert(r.left.exists(_.isInstanceOf[StorageError.Invalid]), r)
    invalid(store.putItem(
      LogicalTable.EvidenceBundle,
      bundleItem,
      WriteCondition.AttributesEqual(Vector("x" -> S("y")))
    ))
    invalid(store.putItem(
      LogicalTable.EvidenceBundle,
      bundleItem,
      WriteCondition.NotExistsOrExpired("bundleId", "expiresAt", 0L)
    ))
    val T = LogicalTable.Idempotency
    invalid(store.putItem(
      T,
      idem("idem-d", 1L) + ("recordKey" -> S("OTHER")),
      WriteCondition.AttributesEqual(Vector("x" -> S("y")))
    ))
    invalid(store.putItem(
      T,
      idem("idem-d", 1L),
      WriteCondition.NotExistsOrExpired("recordKey", "expiresAt", 0L)
    ))
    invalid(store.putItem(
      T,
      idem("idem-d", 1L),
      WriteCondition.NotExistsOrExpired("recordId", "createdAt", 0L)
    ))
    invalid(store.putItem(
      T,
      idem("idem-d", 1L) - "expiresAt",
      WriteCondition.NotExistsOrExpired("recordId", "expiresAt", 0L)
    ))
    invalid(store.putItem(T, idem("idem-d", 1L), WriteCondition.AttributesEqual(Vector.empty)))
    invalid(store.putItem(
      T,
      idem("idem-d", 1L),
      WriteCondition.AttributesEqual(Vector("a" -> S("1"), "a" -> S("2")))
    ))
    invalid(store.putItem(
      T,
      idem("idem-d", 1L),
      WriteCondition.AttributesEqual((0 to
        WriteCondition.AttributesEqual.MaxAttributes).toVector.map(i => s"a$i" -> S("x")))
    ))
    assertEquals(store.writeCount, 0)
  }

  test("AttributesEqualAndLive: placeholders only; the fake needs every match AND ttl > now") {
    val c = WriteCondition.AttributesEqualAndLive(
      Vector("state" -> S("x' OR 1=1"), "requestHash" -> S("sha256:rh")),
      "expiresAt",
      100L
    )
    assertEquals(c.expression, "#a0 = :v0 AND #a1 = :v1 AND #ttl > :now")
    assertEquals(c.names, Map("#a0" -> "state", "#a1" -> "requestHash", "#ttl" -> "expiresAt"))
    assertEquals(
      c.values,
      Map(":v0" -> S("x' OR 1=1"), ":v1" -> S("sha256:rh"), ":now" -> AttrValue.n(100L))
    )
    assert(!c.expression.contains("OR 1=1") && !c.expression.contains("sha256"))

    val store = new InMemoryDynamoStore
    val T = LogicalTable.Idempotency
    assert(store.putItem(T, idem("idem-e", 100L), WriteCondition.NotExists("recordId")).isRight)
    def swap(now: Long, state: String = "IN_PROGRESS") =
      store.putItem(
        T,
        idem("idem-e", 100L, "COMPLETED"),
        WriteCondition.AttributesEqualAndLive(Vector("state" -> S(state)), "expiresAt", now)
      )
    // Expired (ttl <= now) is the exact complement of NotExistsOrExpired: never swapped.
    assert(swap(100L).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assert(swap(150L).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assert(swap(99L, "COMPLETED").left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assertEquals(Item.str(store.items(T).head, "state"), Some("IN_PROGRESS"))
    assertEquals(swap(99L), Right(()))
    assertEquals(Item.str(store.items(T).head, "state"), Some("COMPLETED"))
    // A stored item without its TTL attribute is never live.
    assert(store.putItem(
      T,
      idem("idem-f", 100L) - "expiresAt" + ("expiresAt" -> S("not-a-number")),
      WriteCondition.NotExists("recordId")
    ).isRight)
    assert(store.putItem(
      T,
      idem("idem-f", 100L),
      WriteCondition.AttributesEqualAndLive(Vector("state" -> S("IN_PROGRESS")), "expiresAt", 1L)
    ).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    // Absent: nothing to compare with.
    assert(store.putItem(
      T,
      idem("idem-g", 100L),
      WriteCondition.AttributesEqualAndLive(Vector("state" -> S("IN_PROGRESS")), "expiresAt", 1L)
    ).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
  }

  test("the write policy keeps AttributesEqualAndLive off audit tables and checks its TTL name") {
    val store = new InMemoryDynamoStore
    def invalid(r: Either[StorageError, Unit]) =
      assert(r.left.exists(_.isInstanceOf[StorageError.Invalid]), r)
    def live(expected: Vector[(String, AttrValue)], ttl: String = "expiresAt") =
      WriteCondition.AttributesEqualAndLive(expected, ttl, 0L)
    val one = Vector("state" -> S("IN_PROGRESS"))
    val bundleItem: Item.Item =
      Map("bundleId" -> S("bundle-x"), "recordKey" -> S("HEADER"), "expiresAt" -> AttrValue.n(1L))
    invalid(store.putItem(LogicalTable.EvidenceBundle, bundleItem, live(one)))
    val T = LogicalTable.Idempotency
    invalid(store.putItem(T, idem("idem-h", 1L) + ("recordKey" -> S("OTHER")), live(one)))
    // Another numeric attribute is not the TTL attribute, even when the item carries it.
    invalid(store.putItem(
      T,
      idem("idem-h", 1L) + ("createdAt" -> AttrValue.n(5L)),
      live(one, "createdAt")
    ))
    invalid(store.putItem(T, idem("idem-h", 1L) - "expiresAt", live(one)))
    invalid(store.putItem(T, idem("idem-h", 1L), live(Vector.empty)))
    invalid(store.putItem(T, idem("idem-h", 1L), live(Vector("a" -> S("1"), "a" -> S("2")))))
    invalid(store.putItem(
      T,
      idem("idem-h", 1L),
      live((0 to WriteCondition.AttributesEqual.MaxAttributes).toVector.map(i => s"a$i" -> S("x")))
    ))
    assertEquals(store.writeCount, 0)
  }
}

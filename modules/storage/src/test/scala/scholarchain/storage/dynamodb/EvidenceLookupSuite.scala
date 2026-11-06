package scholarchain.storage.dynamodb

import scholarchain.core.ids.{EvidenceBundleId, EvidenceId, IdOrdering, QueryId}
import scholarchain.core.model.{EvidenceBundle, EvidenceItem, EvidenceType}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.AttrValue.S

/**
 * Evidence lookup by evidence ID alone (access pattern EB5 through the sparse KEYS_ONLY
 * `byEvidence` index, then EB2): the item comes from the first committed bundle in ascending
 * bundle-ID order, uncommitted bundles are skipped, the work per lookup is bounded, and the index
 * holds only evidence items.
 */
class EvidenceLookupSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val T = LogicalTable.EvidenceBundle

  private val edgeEvidenceId =
    EvidenceId.of(EvidenceType.CoauthorEdge, e01.edgeId, GraphRun).toOption.get

  /** The same evidence (same ID) as cited by one query, with that query's own score. */
  private def edgeItem(score: Double): EvidenceItem =
    EvidenceItem(
      EvidenceItem.SchemaVersion,
      edgeEvidenceId,
      EvidenceType.CoauthorEdge,
      e01.edgeId,
      Vector(r(0), r(1)),
      None,
      "s3://graph-bucket/x",
      None,
      None,
      Some(Window),
      Some(score),
      None,
      prov("spark.coauthor-graph", Policy, Vector(e01.edgeId))
    )

  private def bundleFor(n: Int, score: Double): EvidenceBundle = {
    val queryId = QueryId.fromUuid(new java.util.UUID(0L, n.toLong))
    val item = edgeItem(score)
    EvidenceBundle(
      EvidenceBundle.SchemaVersion,
      EvidenceBundleId.of(queryId, Vector(item.evidenceId)).toOption.get,
      queryId,
      GraphRun,
      "bundle-builder-v1",
      Vector(r(0)),
      Vector(item),
      Vector.empty
    )
  }

  /** Bundles 1..n sorted by bundle ID, so tests can name "the smallest" independent of n. */
  private def bundlesById(n: Int): Vector[EvidenceBundle] = (1 to n).toVector.map(i =>
    bundleFor(i, i.toDouble / 100.0)
  ).sortBy(_.bundleId)(IdOrdering)

  test(
    "the item comes from the first committed bundle in bundle-ID order, whatever the write order"
  ) {
    val bs = bundlesById(3)
    Vector(bs, bs.reverse).foreach { order =>
      val store = new InMemoryDynamoStore
      val repo = new EvidenceBundleRepository(store, retrier())
      order.foreach(b => assert(repo.put(b).isRight))
      val found = repo.evidenceItemById(edgeEvidenceId)
      assertEquals(
        found,
        Right(Some(LocatedEvidence(bs.head.bundleId, bs.head.graphEvidence.head)))
      )
      // Bundle-specific fields really differ, so returning another bundle's copy would be visible.
      assertNotEquals(bs(1).graphEvidence.head.score, bs.head.graphEvidence.head.score)
    }
  }

  test("uncommitted bundles (items without HEADER) are skipped") {
    val bs = bundlesById(3)
    val store = new InMemoryDynamoStore
    val scripted = new ScriptedDynamoStore(store)
    val repo = new EvidenceBundleRepository(scripted, retrier())
    // The smallest bundle's header write fails permanently: its EV# items exist, HEADER does not.
    scripted.failWhen = it =>
      Item.str(it, "recordKey").contains("HEADER") &&
        Item.str(it, "bundleId").contains(bs.head.bundleId)
    scripted.next(scripted.FailBefore(StorageError.Invalid("injected")))
    assert(repo.put(bs.head).isLeft)
    bs.tail.foreach(b => assert(repo.put(b).isRight))
    assertEquals(
      repo.evidenceItemById(edgeEvidenceId),
      Right(Some(LocatedEvidence(bs(1).bundleId, bs(1).graphEvidence.head)))
    )
  }

  test("an unknown ID is None, a malformed ID is refused before any request") {
    val store = new InMemoryDynamoStore
    val repo = new EvidenceBundleRepository(store, retrier())
    assert(repo.put(bundlesById(1).head).isRight)
    val unknown = EvidenceId.of(EvidenceType.CoauthorEdge, e12.edgeId, GraphRun).toOption.get
    assertEquals(repo.evidenceItemById(unknown), Right(None))
    val calls = store.callCount
    assert(repo.evidenceItemById("ev-x' OR 1=1").left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(store.callCount, calls)
  }

  test("byEvidence is sparse and KEYS_ONLY: only EV# items, only key attributes") {
    val store = new InMemoryDynamoStore
    val repo = new EvidenceBundleRepository(store, retrier())
    val b = bundlesById(1).head
    assert(repo.put(b).isRight)
    val page = store
      .query(
        T,
        Some("byEvidence"),
        KeyCondition("evidenceId", S(edgeEvidenceId), None, None),
        10,
        None
      )
      .toOption
      .get
    assertEquals(page.items.map(_.keySet), Vector(Set("bundleId", "recordKey", "evidenceId")))
    assertEquals(page.items.flatMap(Item.str(_, "recordKey")), Vector(s"EV#$edgeEvidenceId"))
    // Headers and query audit items carry no evidenceId attribute.
    store.items(T).filterNot(it => Item.str(it, "recordKey").exists(_.startsWith("EV#"))).foreach(
      it =>
        assert(!it.contains("evidenceId"), it.keySet)
    )
    val gsi = TableDesigns.EvidenceBundle.gsis.find(_.name == "byEvidence").get
    assertEquals(gsi.keys, KeySchema("evidenceId", Some("bundleId")))
    assertEquals(gsi.projection, "KEYS_ONLY")
  }

  test("the lookup is bounded: too many uncommitted candidates is LIMIT_EXCEEDED, not a scan") {
    val n = EvidenceBundleRepository.MaxEvidenceCandidates + 1
    val bs = bundlesById(n)
    val store = new InMemoryDynamoStore
    val scripted = new ScriptedDynamoStore(store)
    val repo = new EvidenceBundleRepository(scripted, retrier())
    // Every header but the last bundle's fails: the only committed bundle is candidate n.
    scripted.failWhen = it =>
      Item.str(it, "recordKey").contains("HEADER") &&
        !Item.str(it, "bundleId").contains(bs.last.bundleId)
    scripted.next((1 until n).map(_ => scripted.FailBefore(StorageError.Invalid("injected")))*)
    bs.foreach(b => repo.put(b))
    val r = repo.evidenceItemById(edgeEvidenceId)
    assert(r.left.exists(_.isInstanceOf[StorageError.LimitExceeded]), r)
    // One fewer uncommitted candidate and the committed one is within the bound.
    val store2 = new InMemoryDynamoStore
    val scripted2 = new ScriptedDynamoStore(store2)
    val repo2 = new EvidenceBundleRepository(scripted2, retrier())
    val bs2 = bundlesById(n - 1)
    scripted2.failWhen = it =>
      Item.str(it, "recordKey").contains("HEADER") &&
        !Item.str(it, "bundleId").contains(bs2.last.bundleId)
    scripted2.next((1 until n - 1).map(_ =>
      scripted2.FailBefore(StorageError.Invalid("injected"))
    )*)
    bs2.foreach(b => repo2.put(b))
    assertEquals(
      repo2.evidenceItemById(edgeEvidenceId).map(_.map(_.bundleId)),
      Right(Some(bs2.last.bundleId))
    )
  }

  test("an EV# item holding another evidence ID is CORRUPT") {
    val store = new InMemoryDynamoStore
    val repo = new EvidenceBundleRepository(store, retrier())
    val b = bundlesById(1).head
    assert(repo.put(b).isRight)
    // A second EV# row of the same bundle indexed under another ID, but holding this item.
    val other = EvidenceId.of(EvidenceType.CoauthorEdge, e23.edgeId, GraphRun).toOption.get
    val original = store.items(T).find(Item.str(_, "recordKey").exists(_.startsWith("EV#"))).get
    val misfiled = original ++ Map("recordKey" -> S(s"EV#$other"), "evidenceId" -> S(other))
    // NotExists is evaluated on the full primary key, so the new sort key makes it a new item.
    assert(store.putItem(T, misfiled, WriteCondition.NotExists("bundleId")).isRight)
    assertEquals(store.itemCount(T), 3)
    assert(repo.evidenceItemById(other).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }
}

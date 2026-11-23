package scholarchain.storage.dynamodb

import scholarchain.core.ids.IdOrdering
import scholarchain.storage.common.{Retrier, StorageError, StoreCallStats}
import scholarchain.storage.dynamodb.Item.Item
import scholarchain.storage.limits.ServiceLimits

/**
 * DynamoDB port. Every write is conditional (there is no unconditional put), every read is a
 * GetItem or a bounded Query. Tables are named logically; an SDK adapter maps them to physical
 * names from configuration and must call [[WritePolicy.check]] before each write, exactly as the
 * in-memory fake does.
 */
trait DynamoStore {
  def putItem(
      table: LogicalTable,
      item: Item,
      condition: WriteCondition
  ): Either[StorageError, Unit]

  def getItem(table: LogicalTable, key: Item): Either[StorageError, Option[Item]]

  def query(
      table: LogicalTable,
      index: Option[String],
      condition: KeyCondition,
      limit: Int,
      exclusiveStartKey: Option[Item]
  ): Either[StorageError, QueryPage]
}

/** Write discipline derived from the table design, enforced before any request is sent. */
object WritePolicy {

  def check(
      design: TableDesign,
      item: Item,
      condition: WriteCondition
  ): Either[StorageError, Unit] = {
    val keys = design.keys
    val pkOk = item.get(keys.partitionKey).exists {
      case AttrValue.S(v) => v.nonEmpty
      case _ => false
    }
    val skOk = keys.sortKey.forall(sk =>
      item.get(sk).exists {
        case AttrValue.S(v) => v.nonEmpty
        case _ => false
      }
    )
    val sortValue = keys.sortKey.flatMap(sk => Item.str(item, sk))
    if (!pkOk || !skOk)
      Left(StorageError.Invalid(s"${design.table.name}: key attributes must be non-empty strings"))
    else if (
      item.get(keys.partitionKey).exists(v =>
        Item.keyBytes(v) > ServiceLimits.DynamoPartitionKeyMaxBytes.value
      )
    )
      Left(StorageError.LimitExceeded(s"${design.table.name}: partition key too long"))
    else if (
      keys.sortKey.flatMap(item.get).exists(v =>
        Item.keyBytes(v) > ServiceLimits.DynamoSortKeyMaxBytes.value
      )
    ) Left(StorageError.LimitExceeded(s"${design.table.name}: sort key too long"))
    else if (Item.sizeOf(item) > ServiceLimits.DynamoItemMaxBytes.value)
      Left(
        StorageError.LimitExceeded(
          s"${design.table.name}: item is ${Item.sizeOf(item)} bytes; limit " +
            s"${ServiceLimits.DynamoItemMaxBytes.value}"
        )
      )
    else
      condition match {
        case WriteCondition.NotExists(pk) if pk == keys.partitionKey => Right(())
        case WriteCondition.NotExists(pk) =>
          Left(StorageError.Invalid(
            s"${design.table.name}: NotExists must name '${keys.partitionKey}', not '$pk'"
          ))
        case WriteCondition.VersionEquals(_, _) if design.immutable =>
          Left(StorageError.Invalid(
            s"${design.table.name} is immutable: only put-if-absent is allowed"
          ))
        case WriteCondition.VersionEquals(_, _)
            if !sortValue.exists(design.mutableItems.contains) =>
          Left(StorageError.Invalid(
            s"${design.table.name}: item ${sortValue.getOrElse("")} is not mutable"
          ))
        case WriteCondition.VersionEquals(_, _) => Right(())
        case WriteCondition.NotExistsOrExpired(pk, _, _) if pk != keys.partitionKey =>
          Left(StorageError.Invalid(
            s"${design.table.name}: NotExistsOrExpired must name '${keys.partitionKey}', not '$pk'"
          ))
        case WriteCondition.NotExistsOrExpired(_, ttl, _) if !design.ttlAttribute.contains(ttl) =>
          Left(StorageError.Invalid(
            s"${design.table.name}: '$ttl' is not the table's TTL attribute"
          ))
        case WriteCondition.NotExistsOrExpired(_, ttl, _) if Item.long(item, ttl).isEmpty =>
          Left(StorageError.Invalid(
            s"${design.table.name}: the item must carry its numeric TTL attribute '$ttl'"
          ))
        case WriteCondition.AttributesEqual(expected)
            if expected.isEmpty || expected.size > WriteCondition.AttributesEqual.MaxAttributes ||
              expected.map(_._1).distinct.size != expected.size ||
              expected.exists(e => e._1 == null || e._1.isEmpty) =>
          Left(StorageError.Invalid(
            s"${design.table.name}: AttributesEqual needs 1..${WriteCondition.AttributesEqual.MaxAttributes} distinct attribute names"
          ))
        case WriteCondition.AttributesEqualAndLive(expected, _, _)
            if expected.isEmpty || expected.size > WriteCondition.AttributesEqual.MaxAttributes ||
              expected.map(_._1).distinct.size != expected.size ||
              expected.exists(e => e._1 == null || e._1.isEmpty) =>
          Left(StorageError.Invalid(
            s"${design.table.name}: AttributesEqualAndLive needs 1..${WriteCondition.AttributesEqual.MaxAttributes} distinct attribute names"
          ))
        case WriteCondition.AttributesEqualAndLive(_, ttl, _)
            if !design.ttlAttribute.contains(ttl) =>
          Left(StorageError.Invalid(
            s"${design.table.name}: '$ttl' is not the table's TTL attribute"
          ))
        case WriteCondition.AttributesEqualAndLive(_, ttl, _) if Item.long(item, ttl).isEmpty =>
          Left(StorageError.Invalid(
            s"${design.table.name}: the item must carry its numeric TTL attribute '$ttl'"
          ))
        case WriteCondition.NotExistsOrExpired(_, _, _) | WriteCondition.AttributesEqual(_) |
            WriteCondition.AttributesEqualAndLive(_, _, _) if design.immutable =>
          Left(StorageError.Invalid(
            s"${design.table.name} is immutable: only put-if-absent is allowed"
          ))
        case WriteCondition.NotExistsOrExpired(_, _, _) | WriteCondition.AttributesEqual(_) |
            WriteCondition.AttributesEqualAndLive(_, _, _)
            if !sortValue.exists(design.mutableItems.contains) =>
          Left(StorageError.Invalid(
            s"${design.table.name}: item ${sortValue.getOrElse("")} is not mutable"
          ))
        case WriteCondition.NotExistsOrExpired(_, _, _) | WriteCondition.AttributesEqual(_) |
            WriteCondition.AttributesEqualAndLive(_, _, _) =>
          Right(())
      }
  }
}

/** Read discipline derived from the table design, enforced before any request is sent. */
object ReadPolicy {

  /** A GetItem key must name exactly the table's key attributes. */
  def checkKey(design: TableDesign, key: Item): Either[StorageError, Unit] = {
    val expected = Set(design.keys.partitionKey) ++ design.keys.sortKey.toSet
    if (key.keySet != expected)
      Left(StorageError.Invalid(s"${design.table.name}: key must be exactly $expected"))
    else Right(())
  }

  /** A Query must use a declared key schema (table or GSI) and a positive limit. */
  def checkQuery(
      design: TableDesign,
      index: Option[String],
      condition: KeyCondition,
      limit: Int
  ): Either[StorageError, KeySchema] =
    design.keyFor(index) match {
      case None =>
        Left(StorageError.NotFound(s"${design.table.name}: index ${index.getOrElse("")} not found"))
      case Some(ks)
          if ks.partitionKey != condition.partitionKey ||
            condition.sortKey.exists(s => !ks.sortKey.contains(s)) =>
        Left(
          StorageError.Invalid(s"${design.table.name}: key condition does not match the key schema")
        )
      case Some(_) if limit < 1 => Left(StorageError.Invalid("limit must be >= 1"))
      case Some(ks) => Right(ks)
    }
}

/**
 * Physical table name per logical table, from `core` DynamoDbConfig (`dynamodb.tables`). A logical
 * table without a physical name cannot be addressed (NOT_FOUND), so an adapter configured for a
 * subset of tables (the integration suite) cannot reach the others.
 */
final case class DynamoTableNames(byTable: Map[LogicalTable, String]) {
  def physical(t: LogicalTable): Either[StorageError, String] =
    byTable.get(t).filter(_.trim.nonEmpty).toRight(
      StorageError.NotFound(s"no physical table configured for ${t.name}")
    )
}

object DynamoTableNames {
  def from(cfg: scholarchain.core.config.DynamoDbConfig): DynamoTableNames = {
    val t = cfg.tables
    DynamoTableNames(
      Map(
        LogicalTable.RunLedger -> t.runLedger,
        LogicalTable.EntityLinkCache -> t.entityLinkCache,
        LogicalTable.QuerySession -> t.querySession,
        LogicalTable.EvidenceBundle -> t.evidenceBundle,
        LogicalTable.ArtifactRegistry -> t.artifactRegistry,
        LogicalTable.ResearcherMetricCache -> t.researcherMetricCache
      )
    )
  }

  /**
   * The six tables of `dynamodb.tables` plus the two service-owned tables of
   * `servicesRuntime.tables` (QueryJob -> `queryJobs`, Idempotency -> `idempotency`), for the REST
   * microservices.
   */
  def from(
      cfg: scholarchain.core.config.DynamoDbConfig,
      services: scholarchain.core.config.ServicesTablesConfig
  ): DynamoTableNames =
    DynamoTableNames(
      from(cfg).byTable ++ Map(
        LogicalTable.QueryJob -> services.queryJobs,
        LogicalTable.Idempotency -> services.idempotency
      )
    )
}

/** Result of an idempotent immutable put. */
sealed abstract class WriteOutcome extends Product with Serializable
object WriteOutcome {
  case object Created extends WriteOutcome
  case object Unchanged extends WriteOutcome
}

/**
 * Put-if-absent with content comparison: the idempotency primitive of every immutable table. On a
 * condition failure the existing item's `contentHash` is compared with the new one: equal means the
 * same record was already written (for example by a retried attempt whose first try succeeded) and
 * is `Unchanged`; different is a `Conflict`, and the existing record is left untouched.
 */
object ImmutableWrites {
  val ContentHashAttr = "contentHash"

  def put(
      store: DynamoStore,
      retrier: Retrier,
      table: LogicalTable,
      item: Item
  ): Either[StorageError, WriteOutcome] = put(store, retrier, table, item, new StoreCallStats)

  /**
   * [[put]], with every attempt of the put and of the content comparison counted in `stats` (calls,
   * retries, throttled answers). Safe to call from several threads on one `stats`.
   */
  def put(
      store: DynamoStore,
      retrier: Retrier,
      table: LogicalTable,
      item: Item,
      stats: StoreCallStats
  ): Either[StorageError, WriteOutcome] = {
    val design = TableDesigns.of(table)
    val key = keyOf(design, item)
    retrier.run(a =>
      stats.observe(
        a,
        store.putItem(table, item, WriteCondition.NotExists(design.keys.partitionKey))
      )
    ).result match {
      case Right(()) => Right(WriteOutcome.Created)
      case Left(StorageError.ConditionFailed(_)) =>
        get(store, retrier, table, key, stats).flatMap {
          case Some(existing)
              if Item.str(existing, ContentHashAttr) == Item.str(item, ContentHashAttr) =>
            Right(WriteOutcome.Unchanged)
          case Some(existing) =>
            Left(
              StorageError.Conflict(
                s"${table.name} ${render(key)} exists with ${Item.str(existing, ContentHashAttr).getOrElse("no hash")}; " +
                  s"new record has ${Item.str(item, ContentHashAttr).getOrElse("no hash")}"
              )
            )
          case None =>
            Left(StorageError.Transient(
              s"${table.name} ${render(key)}: condition failed but item absent"
            ))
        }
      case Left(other) => Left(other)
    }
  }

  /** A strongly consistent GetItem under `retrier`, every attempt counted in `stats`. */
  def get(
      store: DynamoStore,
      retrier: Retrier,
      table: LogicalTable,
      key: Item,
      stats: StoreCallStats
  ): Either[StorageError, Option[Item]] =
    retrier.run(a => stats.observe(a, store.getItem(table, key))).result

  /** The primary key of `item` under `design` as one string (the grouping key of a load). */
  def keyString(design: TableDesign, item: Item): String = render(keyOf(design, item))

  def keyOf(design: TableDesign, item: Item): Item =
    item.filter { case (k, _) => k == design.keys.partitionKey || design.keys.sortKey.contains(k) }

  def render(key: Item): String =
    key.toVector.sortBy(_._1).map { case (k, v) =>
      s"$k=${v match { case AttrValue.S(s) => s; case o => o.toString }}"
    }.mkString(",")
}

/**
 * In-memory DynamoDB with the semantics the repositories rely on: key schema and key-length checks,
 * the 400 KB item limit, condition expressions (attribute_not_exists, version equality), sparse
 * GSIs, sort order by UTF-8 bytes, `begins_with` prefixes, Limit, and the 1 MB query page.
 * `injectFailures` makes the next calls fail with a given error, to exercise retry.
 */
final class InMemoryDynamoStore extends DynamoStore {
  private val tables =
    scala.collection.mutable.Map.empty[LogicalTable, scala.collection.mutable.Map[
      (String, String),
      Item
    ]]
  private val injected = scala.collection.mutable.Queue.empty[StorageError]
  private var writes = 0
  private var calls = 0

  def writeCount: Int = synchronized(writes)
  def callCount: Int = synchronized(calls)
  def itemCount(table: LogicalTable): Int = synchronized(tables.get(table).map(_.size).getOrElse(0))
  def items(table: LogicalTable): Vector[Item] =
    synchronized(tables.get(table).map(_.values.toVector).getOrElse(Vector.empty))

  def injectFailures(errors: StorageError*): Unit = synchronized { injected.enqueueAll(errors); () }

  private def nextInjected(): Option[StorageError] = {
    calls += 1
    if (injected.nonEmpty) Some(injected.dequeue()) else None
  }

  private def tableOf(t: LogicalTable) =
    tables.getOrElseUpdate(t, scala.collection.mutable.Map.empty)

  private def primary(design: TableDesign, item: Item): (String, String) =
    (
      Item.str(item, design.keys.partitionKey).getOrElse(""),
      design.keys.sortKey.flatMap(Item.str(item, _)).getOrElse("")
    )

  def putItem(
      table: LogicalTable,
      item: Item,
      condition: WriteCondition
  ): Either[StorageError, Unit] =
    synchronized {
      nextInjected() match {
        case Some(e) => Left(e)
        case None =>
          val design = TableDesigns.of(table)
          WritePolicy.check(design, item, condition).flatMap { _ =>
            val t = tableOf(table)
            val k = primary(design, item)
            val ok = condition match {
              case WriteCondition.NotExists(_) => !t.contains(k)
              case WriteCondition.VersionEquals(attr, expected) =>
                t.get(k).exists(existing => Item.long(existing, attr).contains(expected))
              case WriteCondition.NotExistsOrExpired(_, ttl, now) =>
                t.get(k).forall(existing => Item.long(existing, ttl).exists(_ <= now))
              case WriteCondition.AttributesEqual(expected) =>
                t.get(k).exists(existing =>
                  expected.forall { case (n, v) => existing.get(n).contains(v) }
                )
              case WriteCondition.AttributesEqualAndLive(expected, ttl, now) =>
                t.get(k).exists(existing =>
                  expected.forall { case (n, v) => existing.get(n).contains(v) } &&
                    Item.long(existing, ttl).exists(_ > now)
                )
            }
            if (!ok) Left(StorageError.ConditionFailed(s"${table.name} ${condition.expression}"))
            else {
              t.update(k, item)
              writes += 1
              Right(())
            }
          }
      }
    }

  def getItem(table: LogicalTable, key: Item): Either[StorageError, Option[Item]] = synchronized {
    nextInjected() match {
      case Some(e) => Left(e)
      case None =>
        val design = TableDesigns.of(table)
        ReadPolicy.checkKey(design, key).map(_ => tableOf(table).get(primary(design, key)))
    }
  }

  def query(
      table: LogicalTable,
      index: Option[String],
      condition: KeyCondition,
      limit: Int,
      exclusiveStartKey: Option[Item]
  ): Either[StorageError, QueryPage] = synchronized {
    nextInjected() match {
      case Some(e) => Left(e)
      case None =>
        val design = TableDesigns.of(table)
        ReadPolicy.checkQuery(design, index, condition, limit) match {
          case Left(e) => Left(e)
          case Right(ks) =>
            val sortOf: Item => String = it => ks.sortKey.flatMap(Item.str(it, _)).getOrElse("")
            val tableKeyOf: Item => (String, String) = it => primary(design, it)
            val ordering = Ordering.Tuple2(IdOrdering, Ordering.Tuple2(IdOrdering, IdOrdering))
            val matching = tableOf(table).values.toVector
              .filter(it => it.get(ks.partitionKey).contains(condition.partitionValue))
              .filter(it => ks.sortKey.forall(s => it.contains(s)))
              .filter(it => condition.sortPrefix.forall(p => sortOf(it).startsWith(p)))
              .sortBy(it => (sortOf(it), tableKeyOf(it)))(ordering)
            val afterStart = exclusiveStartKey match {
              case None => matching
              case Some(sk) =>
                val marker = (sortOf(sk), tableKeyOf(sk))
                matching.filter(it => ordering.compare((sortOf(it), tableKeyOf(it)), marker) > 0)
            }
            val page = Vector.newBuilder[Item]
            var bytes = 0L
            var n = 0
            val it = afterStart.iterator
            var full = false
            while (!full && it.hasNext) {
              val next = it.next()
              val size = Item.sizeOf(next)
              if (
                n >= limit || (n > 0 && bytes + size > ServiceLimits.DynamoQueryPageMaxBytes.value)
              ) full = true
              else {
                page += next
                bytes += size
                n += 1
              }
            }
            val pageItems = page.result()
            // As DynamoDB: a KEYS_ONLY index returns only the table key and the index key
            // attributes; the last evaluated key holds the same attributes.
            val keysOnly = index.flatMap(n => design.gsis.find(_.name == n)).exists(
              _.projection == "KEYS_ONLY"
            )
            val keyAttrs = Set(design.keys.partitionKey, ks.partitionKey) ++
              design.keys.sortKey.toSet ++ ks.sortKey.toSet
            val items =
              if (keysOnly) pageItems.map(_.filter { case (k, _) => keyAttrs.contains(k) })
              else pageItems
            val more = pageItems.size < afterStart.size
            Right(QueryPage(items, if (more) items.lastOption else None))
        }
    }
  }
}

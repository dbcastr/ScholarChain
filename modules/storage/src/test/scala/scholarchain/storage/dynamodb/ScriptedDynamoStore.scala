package scholarchain.storage.dynamodb

import scala.collection.mutable

import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.Item.Item

/**
 * A [[DynamoStore]] wrapper that scripts what happens to the next PutItem calls, for the failure
 * modes the in-memory fake cannot produce on its own:
 *   - `ApplyThenFail(e)`: the put reaches the table (it is applied), but the caller sees `e`, as
 *     when DynamoDB applied a write whose response was lost;
 *   - `FailBefore(e)`: the put is not applied and the caller sees `e`;
 *   - `PassThrough`: the put is forwarded unchanged.
 * `failWhen` selects which puts consume the script (default: every put). Reads are forwarded.
 */
final class ScriptedDynamoStore(val inner: InMemoryDynamoStore) extends DynamoStore {
  sealed trait Step
  final case class ApplyThenFail(e: StorageError) extends Step
  final case class FailBefore(e: StorageError) extends Step
  case object PassThrough extends Step

  private val script = mutable.Queue.empty[Step]
  var failWhen: Item => Boolean = _ => true
  val puts: mutable.ArrayBuffer[(LogicalTable, Item, WriteCondition)] = mutable.ArrayBuffer.empty

  def next(steps: Step*): Unit = synchronized { script.enqueueAll(steps); () }

  def putItem(
      table: LogicalTable,
      item: Item,
      condition: WriteCondition
  ): Either[StorageError, Unit] = synchronized {
    puts += ((table, item, condition))
    val step = if (failWhen(item) && script.nonEmpty) script.dequeue() else PassThrough
    step match {
      case PassThrough => inner.putItem(table, item, condition)
      case FailBefore(e) => Left(e)
      case ApplyThenFail(e) => inner.putItem(table, item, condition).flatMap(_ => Left(e))
    }
  }

  def getItem(table: LogicalTable, key: Item): Either[StorageError, Option[Item]] =
    inner.getItem(table, key)

  def query(
      table: LogicalTable,
      index: Option[String],
      condition: KeyCondition,
      limit: Int,
      exclusiveStartKey: Option[Item]
  ): Either[StorageError, QueryPage] =
    inner.query(table, index, condition, limit, exclusiveStartKey)
}

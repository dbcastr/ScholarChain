package scholarchain.storage.aws

import scala.jdk.CollectionConverters.*

import scholarchain.storage.aws.AwsErrors.CallKind
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  AttrValue,
  DynamoStore,
  DynamoTableNames,
  KeyCondition,
  LogicalTable,
  QueryPage,
  ReadPolicy,
  TableDesigns,
  WriteCondition,
  WritePolicy
}
import scholarchain.storage.dynamodb.Item.Item
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.{
  GetItemRequest,
  PutItemRequest,
  QueryRequest,
  ReturnValuesOnConditionCheckFailure
}

/**
 * [[DynamoStore]] on Amazon DynamoDB (AWS SDK v2).
 *
 *   - Every PutItem carries the condition expression of its [[WriteCondition]] with placeholder
 *     names and values only (`attribute_not_exists(#pk)` or `#v = :expected`), after
 *     [[WritePolicy.check]] has validated keys, size and write discipline exactly as the fake does.
 *     A failed condition maps to CONDITION_FAILED, which [[ImmutableWrites]] resolves to Unchanged
 *     or Conflict, and which a RunLedger HEAD transition reports as a lost race.
 *   - GetItem is strongly consistent, so the content comparison after a condition failure and the
 *     HEAD version read see the latest write.
 *   - Query uses the declared key schema (table or GSI) only, `begins_with` for sort prefixes,
 *     `Limit`, and `ExclusiveStartKey`; base-table queries are strongly consistent (GSIs cannot
 *     be).
 * The adapter does not retry: callers wrap calls with the storage [[Retrier]], as with the fake.
 */
final class AwsDynamoStore(client: DynamoDbClient, tables: DynamoTableNames) extends DynamoStore {

  def putRequest(
      table: LogicalTable,
      item: Item,
      condition: WriteCondition
  ): Either[StorageError, PutItemRequest] =
    for {
      _ <- WritePolicy.check(TableDesigns.of(table), item, condition)
      name <- tables.physical(table)
    } yield {
      val b = PutItemRequest
        .builder()
        .tableName(name)
        .item(SdkCodecs.toItem(item))
        .conditionExpression(condition.expression)
        .expressionAttributeNames(condition.names.asJava)
        .returnValuesOnConditionCheckFailure(ReturnValuesOnConditionCheckFailure.NONE)
      // DynamoDB rejects an empty ExpressionAttributeValues map, so it is sent only when needed.
      val withValues =
        if (condition.values.isEmpty) b
        else
          b.expressionAttributeValues(condition.values.map { case (k, v) =>
            k -> SdkCodecs.toAttribute(v)
          }.asJava)
      withValues.build()
    }

  def putItem(
      table: LogicalTable,
      item: Item,
      condition: WriteCondition
  ): Either[StorageError, Unit] =
    putRequest(table, item, condition).flatMap(req =>
      AwsErrors.call(s"dynamodb:PutItem ${table.name}", CallKind.Write, AwsErrors.dynamoDb)(
        client.putItem(req)
      ).map(_ => ())
    )

  def getRequest(table: LogicalTable, key: Item): Either[StorageError, GetItemRequest] =
    for {
      _ <- ReadPolicy.checkKey(TableDesigns.of(table), key)
      name <- tables.physical(table)
    } yield GetItemRequest
      .builder()
      .tableName(name)
      .key(SdkCodecs.toItem(key))
      .consistentRead(java.lang.Boolean.TRUE)
      .build()

  def getItem(table: LogicalTable, key: Item): Either[StorageError, Option[Item]] =
    getRequest(table, key).flatMap(req =>
      AwsErrors.call(s"dynamodb:GetItem ${table.name}", CallKind.Read, AwsErrors.dynamoDb)(
        client.getItem(req)
      ).flatMap { r =>
        if (!r.hasItem || r.item().isEmpty) Right(None)
        else
          SdkCodecs.fromItem(r.item()).map(Some(_)).left.map(m =>
            StorageError.Corrupt(s"${table.name}: $m")
          )
      }
    )

  def queryRequest(
      table: LogicalTable,
      index: Option[String],
      condition: KeyCondition,
      limit: Int,
      exclusiveStartKey: Option[Item]
  ): Either[StorageError, QueryRequest] =
    for {
      _ <- ReadPolicy.checkQuery(TableDesigns.of(table), index, condition, limit)
      name <- tables.physical(table)
    } yield {
      val usesPrefix = condition.sortKey.isDefined && condition.sortPrefix.isDefined
      val names =
        Map("#pk" -> condition.partitionKey) ++
          (if (usesPrefix) condition.sortKey.map("#sk" -> _).toMap else Map.empty)
      val values =
        Map(":pk" -> SdkCodecs.toAttribute(condition.partitionValue)) ++
          (if (usesPrefix)
             condition.sortPrefix.map(p =>
               ":skp" -> SdkCodecs.toAttribute(AttrValue.S(p))
             ).toMap
           else Map.empty)
      val b = QueryRequest
        .builder()
        .tableName(name)
        .keyConditionExpression(condition.expression)
        .expressionAttributeNames(names.asJava)
        .expressionAttributeValues(values.asJava)
        .limit(Integer.valueOf(limit))
        .consistentRead(java.lang.Boolean.valueOf(index.isEmpty))
      index.foreach(i => b.indexName(i))
      exclusiveStartKey.foreach(k => b.exclusiveStartKey(SdkCodecs.toItem(k)))
      b.build()
    }

  def query(
      table: LogicalTable,
      index: Option[String],
      condition: KeyCondition,
      limit: Int,
      exclusiveStartKey: Option[Item]
  ): Either[StorageError, QueryPage] =
    queryRequest(table, index, condition, limit, exclusiveStartKey).flatMap(req =>
      AwsErrors.call(s"dynamodb:Query ${table.name}", CallKind.Read, AwsErrors.dynamoDb)(
        client.query(req)
      ).flatMap { r =>
        val items = SdkCodecs.sequence(r.items().asScala.toVector.map(SdkCodecs.fromItem))
        val last =
          if (r.hasLastEvaluatedKey && !r.lastEvaluatedKey().isEmpty)
            SdkCodecs.fromItem(r.lastEvaluatedKey()).map(Some(_))
          else Right(None)
        (for { is <- items; l <- last } yield QueryPage(is, l)).left
          .map(m => StorageError.Corrupt(s"${table.name}: $m"))
          .flatMap(p =>
            if (p.items.size > limit)
              Left(StorageError.Corrupt(s"${table.name}: ${p.items.size} items for Limit $limit"))
            else Right(p)
          )
      }
    )
}

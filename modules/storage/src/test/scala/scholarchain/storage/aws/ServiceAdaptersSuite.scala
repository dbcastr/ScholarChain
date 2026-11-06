package scholarchain.storage.aws

import scala.collection.mutable.{ArrayBuffer, Queue}
import scala.jdk.CollectionConverters.*

import scholarchain.core.ids.{EvidenceId, IdOrdering}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{EvidenceType, GraphEdgeType, GraphNodeType}
import scholarchain.storage.{ConfigFixture, ServicesStorageFixtures, StorageFixtures}
import scholarchain.storage.common.{CollectingRejectSink, StorageError}
import scholarchain.storage.dynamodb.{
  ClaimOutcome,
  DynamoTableNames,
  EvidenceBundleRepository,
  IdempotencyRepository,
  LogicalTable,
  QueryJobLedgerRepository
}
import scholarchain.storage.neptune.{
  CypherTemplates,
  EdgeDirection,
  GraphQueryBounds,
  GraphReader,
  LoadedGraphSchema
}
import scholarchain.storage.queue.{QueryJobQueue, QueryJobQueueBounds}
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model as ddb
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model as nep
import software.amazon.awssdk.services.sqs.SqsClient
import software.amazon.awssdk.services.sqs.model as sqsm

/**
 * The service-facing storage ports through the real SDK adapters against stub SDK clients: the
 * exact DynamoDB condition expressions and physical table names of the job ledger and the
 * idempotency store, the `byEvidence` index query, the SQS requests of the job queue, and the
 * neighbor template through the Neptune data API. No network, no credentials.
 */
class ServiceAdaptersSuite extends munit.FunSuite {
  import ServicesStorageFixtures.*
  import StorageFixtures.*

  private final class StubDynamo extends DynamoDbClient {
    val puts = ArrayBuffer.empty[ddb.PutItemRequest]
    val gets = ArrayBuffer.empty[ddb.GetItemRequest]
    val queries = ArrayBuffer.empty[ddb.QueryRequest]
    val putFailures = Queue.empty[Throwable]
    var stored: Option[java.util.Map[String, ddb.AttributeValue]] = None
    def serviceName(): String = "dynamodb"
    def close(): Unit = ()
    override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse = {
      puts += r
      if (putFailures.nonEmpty) throw putFailures.dequeue()
      ddb.PutItemResponse.builder().build()
    }
    override def getItem(r: ddb.GetItemRequest): ddb.GetItemResponse = {
      gets += r
      stored.fold(ddb.GetItemResponse.builder().build())(i =>
        ddb.GetItemResponse.builder().item(i).build()
      )
    }
    override def query(r: ddb.QueryRequest): ddb.QueryResponse = {
      queries += r
      ddb.QueryResponse.builder().items(java.util.List.of[java.util.Map[
        String,
        ddb.AttributeValue
      ]]()).build()
    }
  }

  private def ccf = ddb.ConditionalCheckFailedException.builder().statusCode(400).build()

  private lazy val names =
    DynamoTableNames.from(ConfigFixture.config.dynamodb, ServicesStorageFixtures.runtime.tables)

  test("the service tables map to servicesRuntime.tables; the pipeline tables stay as configured") {
    assertEquals(names.physical(LogicalTable.QueryJob), Right(JobTable))
    assertEquals(names.physical(LogicalTable.Idempotency), Right(IdempotencyTable))
    assertEquals(names.physical(LogicalTable.EvidenceBundle), Right("t-evidence"))
    assertEquals(LogicalTable.values.map(t => names.physical(t).isRight), Vector.fill(8)(true))
    // The pipeline-only mapping cannot reach the service tables.
    val pipeline = DynamoTableNames.from(ConfigFixture.config.dynamodb)
    assert(
      pipeline.physical(LogicalTable.QueryJob).left.exists(_.isInstanceOf[StorageError.NotFound])
    )
  }

  test("idempotency claim: put-if-absent-or-expired on the wire; a failed condition reads back") {
    val stub = new StubDynamo
    val clock = new FakeClock(NowMillis)
    val repo =
      new IdempotencyRepository(
        new AwsDynamoStore(stub, names),
        retrier(),
        clock,
        86400L,
        () => "tok-1"
      )
    val rec = idempotency()
    assertEquals(repo.claim(rec), Right(ClaimOutcome.Claimed))
    val put = stub.puts.head
    assertEquals(put.tableName(), IdempotencyTable)
    assertEquals(put.conditionExpression(), "attribute_not_exists(#pk) OR #ttl <= :now")
    assertEquals(
      put.expressionAttributeNames().asScala.toMap,
      Map("#pk" -> "recordId", "#ttl" -> "expiresAt")
    )
    assertEquals(put.expressionAttributeValues().get(":now").n(), (NowMillis / 1000L).toString)
    assertEquals(put.item().get("expiresAt").n(), (NowMillis / 1000L + 86400L).toString)
    assert(!put.item().asScala.values.exists(v =>
      Option(v.s()).exists(_.contains("client-key-0001"))
    ))

    // Another writer's live record: CONDITION_FAILED, then a consistent read returns it.
    val other = new StubDynamo
    val repo2 =
      new IdempotencyRepository(
        new AwsDynamoStore(other, names),
        retrier(),
        clock,
        86400L,
        () => "tok-2"
      )
    other.putFailures.enqueue(ccf)
    other.stored = Some(put.item())
    assertEquals(repo2.claim(rec), Right(ClaimOutcome.Existing(rec)))
    assertEquals(other.gets.head.consistentRead(), java.lang.Boolean.TRUE)
    assertEquals(other.gets.head.tableName(), IdempotencyTable)
  }

  test(
    "idempotency takeover: compare-and-swap on state, request hash, stale content hash and " +
      "liveness on the wire; a lost race reads back"
  ) {
    val stub = new StubDynamo
    val clock = new FakeClock(NowMillis)
    val repo =
      new IdempotencyRepository(
        new AwsDynamoStore(stub, names),
        retrier(),
        clock,
        86400L,
        () => "tok-t"
      )
    val stale = idempotency()
    assertEquals(repo.claim(stale), Right(ClaimOutcome.Claimed))
    val staleHash = stub.puts.head.item().get("contentHash").s()
    val next = stale.copy(createdAt = ts(120L))
    clock.now = NowMillis + 120L * 1000L
    assertEquals(repo.takeOver(stale, next), Right(ClaimOutcome.Claimed))
    val put = stub.puts(1)
    assertEquals(put.tableName(), IdempotencyTable)
    assertEquals(put.conditionExpression(), "#a0 = :v0 AND #a1 = :v1 AND #a2 = :v2 AND #ttl > :now")
    assertEquals(
      put.expressionAttributeNames().asScala.toMap,
      Map("#a0" -> "state", "#a1" -> "requestHash", "#a2" -> "contentHash", "#ttl" -> "expiresAt")
    )
    val values = put.expressionAttributeValues().asScala.toMap
    assertEquals(values.keySet, Set(":v0", ":v1", ":v2", ":now"))
    assertEquals(values(":v0").s(), "IN_PROGRESS")
    assertEquals(values(":v1").s(), stale.requestHash)
    assertEquals(values(":v2").s(), staleHash)
    assertEquals(values(":now").n(), (NowMillis / 1000L + 120L).toString)
    assert(!put.conditionExpression().contains("sha256"))
    assertEquals(
      put.returnValuesOnConditionCheckFailure(),
      ddb.ReturnValuesOnConditionCheckFailure.NONE
    )
    // The written item: next, the same TTL, the new claim time and this call's token.
    assertEquals(put.item().get("claimedAt").s(), next.createdAt)
    assertEquals(put.item().get("expiresAt").n(), stub.puts.head.item().get("expiresAt").n())
    assertEquals(put.item().get("writerToken").s(), "tok-t")
    assertNotEquals(put.item().get("contentHash").s(), staleHash)

    // A lost race: CONDITION_FAILED, then a consistent read returns the winner's record.
    val other = new StubDynamo
    val repo2 =
      new IdempotencyRepository(
        new AwsDynamoStore(other, names),
        retrier(),
        clock,
        86400L,
        () => "tok-loser"
      )
    other.putFailures.enqueue(ccf)
    other.stored = Some(put.item())
    assertEquals(
      repo2.takeOver(stale, stale.copy(createdAt = ts(121L))),
      Right(ClaimOutcome.Existing(next))
    )
    assertEquals(other.gets.head.consistentRead(), java.lang.Boolean.TRUE)
    // The record vanished: NOT_FOUND.
    val gone = new StubDynamo
    gone.putFailures.enqueue(ccf)
    val r = new IdempotencyRepository(new AwsDynamoStore(gone, names), retrier(), clock, 86400L)
      .takeOver(stale, next)
    assert(r.left.exists(_.isInstanceOf[StorageError.NotFound]), r)
  }

  test("job transition: compare-and-swap on version and content hash on the wire") {
    val stub = new StubDynamo
    val ledger = new QueryJobLedgerRepository(
      new AwsDynamoStore(stub, names),
      retrier(),
      new FakeClock(NowMillis),
      604800L,
      () => "tok"
    )
    val q = queued()
    assert(ledger.create(q).isRight)
    assertEquals(stub.puts.head.tableName(), JobTable)
    assertEquals(stub.puts.head.conditionExpression(), "attribute_not_exists(#pk)")
    assert(ledger.transition(q, q.start(ts(5))).isRight)
    val t = stub.puts(1)
    assertEquals(t.conditionExpression(), "#a0 = :v0 AND #a1 = :v1")
    assertEquals(
      t.expressionAttributeNames().asScala.toMap,
      Map("#a0" -> "version", "#a1" -> "contentHash")
    )
    assertEquals(t.expressionAttributeValues().get(":v0").n(), "0")
    assertEquals(
      t.expressionAttributeValues().get(":v1").s(),
      stub.puts.head.item().get("contentHash").s()
    )
    assertEquals(t.item().get("version").n(), "1")
    // A lost race: the condition fails and the stored item is someone else's.
    stub.putFailures.enqueue(ccf)
    stub.stored = Some(t.item())
    val r = ledger.transition(q, q.start(ts(6)))
    assert(r.left.exists(_.isInstanceOf[StorageError.ConditionFailed]), r)
  }

  test("evidence lookup queries the KEYS_ONLY byEvidence index with a bounded page") {
    val stub = new StubDynamo
    val repo = new EvidenceBundleRepository(new AwsDynamoStore(stub, names), retrier())
    val id = EvidenceId.of(EvidenceType.CoauthorEdge, e01.edgeId, GraphRun).toOption.get
    assertEquals(repo.evidenceItemById(id), Right(None))
    val q = stub.queries.head
    assertEquals(q.tableName(), "t-evidence")
    assertEquals(q.indexName(), "byEvidence")
    assertEquals(q.keyConditionExpression(), "#pk = :pk")
    assertEquals(q.expressionAttributeNames().asScala.toMap, Map("#pk" -> "evidenceId"))
    assertEquals(q.expressionAttributeValues().get(":pk").s(), id)
    assertEquals(q.limit().intValue(), EvidenceBundleRepository.EvidenceCandidatePage)
    assertEquals(q.consistentRead(), java.lang.Boolean.FALSE)
  }

  // ---- SQS -------------------------------------------------------------------------------------

  private final class StubSqs extends SqsClient {
    val sends = ArrayBuffer.empty[sqsm.SendMessageBatchRequest]
    val receives = ArrayBuffer.empty[sqsm.ReceiveMessageRequest]
    val deletes = ArrayBuffer.empty[sqsm.DeleteMessageBatchRequest]
    var messages: Vector[sqsm.Message] = Vector.empty
    def serviceName(): String = "sqs"
    def close(): Unit = ()
    override def sendMessageBatch(r: sqsm.SendMessageBatchRequest)
        : sqsm.SendMessageBatchResponse = {
      sends += r
      sqsm.SendMessageBatchResponse.builder()
        .successful(r.entries().asScala.map(e =>
          sqsm.SendMessageBatchResultEntry.builder().id(e.id()).messageId(s"mid-${e.id()}").build()
        ).asJava)
        .failed(java.util.List.of[sqsm.BatchResultErrorEntry]())
        .build()
    }
    override def receiveMessage(r: sqsm.ReceiveMessageRequest): sqsm.ReceiveMessageResponse = {
      receives += r
      sqsm.ReceiveMessageResponse.builder().messages(messages.asJava).build()
    }
    override def deleteMessageBatch(r: sqsm.DeleteMessageBatchRequest)
        : sqsm.DeleteMessageBatchResponse = {
      deletes += r
      sqsm.DeleteMessageBatchResponse.builder()
        .successful(r.entries().asScala.map(e =>
          sqsm.DeleteMessageBatchResultEntry.builder().id(e.id()).build()
        ).asJava)
        .failed(java.util.List.of[sqsm.BatchResultErrorEntry]())
        .build()
    }
  }

  private def msg(id: String, body: String): sqsm.Message =
    sqsm.Message.builder().messageId(id).receiptHandle(s"rh-$id").body(body)
      .attributes(Map(sqsm.MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT -> "1").asJava)
      .build()

  test("job queue on SQS: send, receive with the configured visibility, malformed to the DLQ") {
    val stub = new StubSqs
    val rejects = new CollectingRejectSink
    val bounds = QueryJobQueueBounds.fromConfig(config).fold(e => fail(e), identity)
    val q = new QueryJobQueue(new SqsMessageQueue(stub), bounds, retrier(), rejects)
    val m = message()
    assertEquals(q.enqueue(m), Right("mid-job0"))
    val send = stub.sends.head
    assertEquals(send.queueUrl(), JobQueueUrl)
    assertEquals(
      send.entries().asScala.map(_.messageBody()).toVector,
      Vector(CoreJson.encode(m).toOption.get)
    )

    stub.messages = Vector(msg("a", CoreJson.encode(m).toOption.get), msg("b", "{\"broken\":true}"))
    val got = q.receive(5, 4).fold(e => fail(e.toString), identity)
    assertEquals(got.map(_.message), Vector(m))
    val recv = stub.receives.head
    assertEquals(recv.queueUrl(), JobQueueUrl)
    assertEquals(recv.maxNumberOfMessages().intValue(), 5)
    assertEquals(recv.waitTimeSeconds().intValue(), 4)
    assertEquals(recv.visibilityTimeout().intValue(), 360)
    // The malformed one went to the DLQ and was deleted from the job queue with its handle.
    assertEquals(stub.sends(1).queueUrl(), JobDlqUrl)
    assertEquals(stub.sends(1).entries().get(0).messageBody(), "{\"broken\":true}")
    assertEquals(stub.deletes.head.queueUrl(), JobQueueUrl)
    assertEquals(stub.deletes.head.entries().get(0).receiptHandle(), "rh-b")
    assertEquals(rejects.count, 1)
    assertEquals(q.ack(got.head), Right(()))
    assertEquals(stub.deletes(1).entries().get(0).receiptHandle(), "rh-a")
  }

  test("job DLQ drain on SQS: receive from the DLQ URL with the job bounds, delete there only") {
    val stub = new StubSqs
    val rejects = new CollectingRejectSink
    val bounds = QueryJobQueueBounds.fromConfig(config).fold(e => fail(e), identity)
    val q = new QueryJobQueue(new SqsMessageQueue(stub), bounds, retrier(), rejects)
    val m = message()
    stub.messages = Vector(msg("d1", CoreJson.encode(m).toOption.get), msg("d2", "{\"broken\":1}"))
    val got = q.receiveDeadLetters(5, 4).fold(e => fail(e.toString), identity)
    assertEquals(
      got.map(j => (j.message, j.messageId, j.receiptHandle)),
      Vector((m, "d1", "rh-d1"))
    )
    val recv = stub.receives.head
    assertEquals(recv.queueUrl(), JobDlqUrl)
    assertEquals(recv.maxNumberOfMessages().intValue(), 5)
    assertEquals(recv.waitTimeSeconds().intValue(), 4)
    assertEquals(recv.visibilityTimeout().intValue(), 360)
    assertEquals(
      recv.messageSystemAttributeNames().asScala.toVector,
      Vector(sqsm.MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
    )
    // The malformed dead letter is deleted from the DLQ with its handle and never sent anywhere.
    assertEquals(stub.sends.size, 0)
    assertEquals(stub.deletes.size, 1)
    assertEquals(stub.deletes.head.queueUrl(), JobDlqUrl)
    assertEquals(stub.deletes.head.entries().get(0).receiptHandle(), "rh-d2")
    assertEquals(rejects.all.map(_.target), Vector("query-job-dead-letter-queue"))
    // The ack deletes from the DLQ, never from the job queue.
    assertEquals(q.ackDeadLetter(got.head), Right(()))
    assertEquals(stub.deletes(1).queueUrl(), JobDlqUrl)
    assertEquals(stub.deletes(1).entries().get(0).receiptHandle(), "rh-d1")
    assertEquals(stub.receives.map(_.queueUrl()).toVector, Vector(JobDlqUrl))
  }

  test("AwsStorage builds the service ports and the job queue from ServicesConfig only") {
    val creds = AnonymousCredentialsProvider.create()
    val (q, qClients) =
      AwsStorage.queryJobQueue(config, creds, new CollectingRejectSink).fold(e => fail(e), identity)
    try {
      assertEquals(q.bounds.queueUrl, JobQueueUrl)
      assertEquals(qClients.size, 1)
    } finally qClients.close()
    val (ports, clients) =
      AwsStorage.servicePorts(config, creds, 1024L).fold(e => fail(e), identity)
    try assertEquals(clients.size, 3)
    finally clients.close()
    assert(ports.dynamo.isInstanceOf[AwsDynamoStore])
    // A wait time the storage HTTP client would cut off is refused before any client exists.
    val tooLong = config.copy(servicesRuntime =
      runtime.copy(query = query.copy(jobReceiveWaitTimeSeconds = 5))
    )
    assert(AwsStorage.queryJobQueue(tooLong, creds, new CollectingRejectSink).isLeft)
  }

  // ---- Neptune ---------------------------------------------------------------------------------

  private final class StubNeptune extends NeptunedataClient {
    val queries = ArrayBuffer.empty[nep.ExecuteOpenCypherQueryRequest]
    var results: Document = Document.fromList(java.util.List.of[Document]())
    def serviceName(): String = "neptune-db"
    def close(): Unit = ()
    override def executeOpenCypherQuery(r: nep.ExecuteOpenCypherQueryRequest)
        : nep.ExecuteOpenCypherQueryResponse = {
      queries += r
      nep.ExecuteOpenCypherQueryResponse.builder().results(results).build()
    }
  }

  test("neighbors page through the Neptune data API: constant text, JSON parameters, typed rows") {
    val stub = new StubNeptune
    val reader =
      new GraphReader(new AwsCypherExecutor(stub), GraphQueryBounds.of(10, 3, 1500).toOption.get)
    val sortedIds = Vector(r(0), r(2)).sorted(IdOrdering)
    val (a, b) = (sortedIds(0), sortedIds(1))
    def row(n: String, edge: String) = ujson.Obj(
      "neighborId" -> n,
      "neighborLabels" -> ujson.Arr("Researcher"),
      "edgeId" -> edge,
      "edgeType" -> "COAUTHORED_WITH",
      "edgeProps" -> ujson.Obj("policyVersion" -> Policy, "jointPublicationCount" -> 2),
      "neighborProps" -> ujson.Obj("name" -> "x")
    )
    stub.results = SdkCodecs.toDocument(ujson.Arr(row(a, e01.edgeId), row(b, e12.edgeId)))
    val page = reader
      .neighborsPage(r(1), Set(GraphEdgeType.CoauthoredWith), None, Policy, 1, None, 1)
      .fold(e => fail(e.toString), identity)
    assertEquals(
      page.items.map(h => (h.neighborId, h.neighborLabel, h.direction)),
      Vector((a, GraphNodeType.Researcher, EdgeDirection.Undirected))
    )
    assertEquals(page.next.map(_.neighborId), Some(a))
    assertEquals(page.items.head.edgeProperties("jointPublicationCount"), ujson.Num(2))
    val sent = stub.queries.head
    assertEquals(sent.openCypherQuery(), CypherTemplates.NeighborsPage)
    val params = ujson.read(sent.parameters())
    assertEquals(params("nodeId").str, r(1))
    assertEquals(params("edgeTypes").arr.map(_.str).toVector, Vector("COAUTHORED_WITH"))
    assertEquals(params("limit").num.toInt, 2)
    assertEquals((params("afterNeighborId").str, params("afterEdgeId").str), ("", ""))
    assert(LoadedGraphSchema.EdgeTypes.contains(GraphEdgeType.CoauthoredWith))
  }
}

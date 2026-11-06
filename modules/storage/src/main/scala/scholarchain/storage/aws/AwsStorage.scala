package scholarchain.storage.aws

import scala.util.control.NonFatal

import scholarchain.core.config.{ScholarChainConfig, ServicesConfig}
import scholarchain.storage.StoragePorts
import scholarchain.storage.common.{RejectSink, Retrier, RetryPolicy}
import scholarchain.storage.dynamodb.DynamoTableNames
import scholarchain.storage.embedding.EmbeddingQueueBounds
import scholarchain.storage.neptune.{CypherExecutor, NeptuneBulkLoader}
import scholarchain.storage.queue.{MessageQueue, QueryJobQueue, QueryJobQueueBounds}
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.utils.SdkAutoCloseable

/** SDK clients owned by one composition; `close` releases their HTTP pools. */
final class AwsClientSet private (clients: Vector[SdkAutoCloseable]) extends AutoCloseable {
  def size: Int = clients.size
  def close(): Unit =
    clients.foreach(c =>
      try c.close()
      catch { case NonFatal(_) => () }
    )
}

object AwsClientSet {
  def of(clients: Vector[SdkAutoCloseable]): AwsClientSet = new AwsClientSet(clients)
}

/**
 * AWS-backed storage, assembled from `core` configuration and an explicit credentials provider:
 *   - Region: `application.region`; physical DynamoDB table names: `dynamodb.tables`; HTTP pool and
 *     SDK call timeouts: `storageRuntime.http` ([[HttpClientBounds.fromConfig]]).
 *   - The bulk loader talks to `neptune.endpoint` (writer) and is built only for loading processes.
 *   - The graph executor talks to `neptune.readerEndpoint`; runtime services wrap it in the
 *     read-only [[scholarchain.storage.neptune.GraphReader]].
 * Read-only graph access is an IAM action-set restriction, not an endpoint restriction: Neptune
 * data-plane IAM resources are cluster-scoped (the `neptune-db` resource ARN names the cluster
 * resource ID, never an endpoint), so the runtime task role may carry only the read actions
 * `neptune-db:ReadDataViaQuery` and `neptune-db:GetQueryStatus` on that cluster resource
 * (Terraform, infra-engineer). The reader endpoint is a routing choice that keeps reads off the
 * writer; it is not what makes the access read-only. No method here reads credentials, environment
 * variables or shared config files.
 */
object AwsStorage {

  /** The client spec: Region from `application.region`, bounds from `storageRuntime.http`. */
  def spec(
      config: ScholarChainConfig,
      credentials: AwsCredentialsProvider
  ): Either[String, AwsClientSpec] =
    HttpClientBounds
      .fromConfig(config.storageRuntime.http)
      .flatMap(AwsClientSpec.of(config.application.region, credentials, _))

  /** S3, DynamoDB and S3 Vectors ports. */
  def ports(
      config: ScholarChainConfig,
      credentials: AwsCredentialsProvider,
      maxObjectBytes: Long
  ): Either[String, (StoragePorts, AwsClientSet)] =
    portsWith(config, DynamoTableNames.from(config.dynamodb), credentials, maxObjectBytes)

  private def portsWith(
      config: ScholarChainConfig,
      tableNames: DynamoTableNames,
      credentials: AwsCredentialsProvider,
      maxObjectBytes: Long
  ): Either[String, (StoragePorts, AwsClientSet)] =
    for {
      s <- spec(config, credentials)
      _ <-
        if (maxObjectBytes >= 1 && maxObjectBytes <= S3ObjectStore.MaxObjectBytesCap) Right(())
        else Left(s"maxObjectBytes must be within 1..${S3ObjectStore.MaxObjectBytesCap}")
    } yield {
      val s3 = AwsClients.s3(s)
      val ddb = AwsClients.dynamoDb(s)
      val vec = AwsClients.s3Vectors(s)
      (
        StoragePorts(
          new S3ObjectStore(s3, maxObjectBytes),
          new AwsDynamoStore(ddb, tableNames),
          new AwsVectorStore(vec)
        ),
        AwsClientSet.of(Vector(s3, ddb, vec))
      )
    }

  /**
   * The SQS embedding-queue port, with the Region and HTTP bounds of the storage clients. The
   * `embeddingQueue` section must be valid ([[EmbeddingQueueBounds.fromConfig]]), and its
   * `receiveWaitTimeSeconds` is checked against the client's socket and attempt timeouts so long
   * polls are never cut off by the client ([[SqsMessageQueue.checkTimeouts]]).
   */
  def messageQueue(
      config: ScholarChainConfig,
      credentials: AwsCredentialsProvider
  ): Either[String, (MessageQueue, AwsClientSet)] =
    for {
      bounds <- EmbeddingQueueBounds.fromConfig(config)
      s <- spec(config, credentials)
      _ <- SqsMessageQueue.checkTimeouts(s.http, bounds.receiveWaitTimeSeconds)
    } yield {
      val c = AwsClients.sqs(s)
      (new SqsMessageQueue(c), AwsClientSet.of(Vector(c)))
    }

  /**
   * The S3, DynamoDB and S3 Vectors ports for the REST microservices: as [[ports]] (on
   * `config.scholarChain`), with the DynamoDB adapter also mapping the two service tables QueryJob
   * and Idempotency to `servicesRuntime.tables`.
   */
  def servicePorts(
      config: ServicesConfig,
      credentials: AwsCredentialsProvider,
      maxObjectBytes: Long
  ): Either[String, (StoragePorts, AwsClientSet)] =
    portsWith(
      config.scholarChain,
      DynamoTableNames.from(config.scholarChain.dynamodb, config.servicesRuntime.tables),
      credentials,
      maxObjectBytes
    )

  /**
   * The asynchronous query-job queue on SQS for the REST microservices, with the Region and HTTP
   * bounds of the storage clients and the retry policy of `storageRuntime.retry`. The
   * `servicesRuntime.query` job-queue keys must be valid ([[QueryJobQueueBounds.fromConfig]]), and
   * `jobReceiveWaitTimeSeconds` is checked against the client's socket and attempt timeouts
   * ([[SqsMessageQueue.checkTimeouts]]).
   */
  def queryJobQueue(
      config: ServicesConfig,
      credentials: AwsCredentialsProvider,
      rejects: RejectSink
  ): Either[String, (QueryJobQueue, AwsClientSet)] =
    for {
      bounds <- QueryJobQueueBounds.fromConfig(config)
      policy <- RetryPolicy.fromConfig(config.scholarChain.storageRuntime.retry)
      s <- spec(config.scholarChain, credentials)
      _ <- SqsMessageQueue.checkTimeouts(s.http, bounds.receiveWaitTimeSeconds)
    } yield {
      val c = AwsClients.sqs(s)
      (
        new QueryJobQueue(new SqsMessageQueue(c), bounds, Retrier.system(policy), rejects),
        AwsClientSet.of(Vector(c))
      )
    }

  /** The read-only graph executor on the reader endpoint. */
  def graphExecutor(
      config: ScholarChainConfig,
      credentials: AwsCredentialsProvider
  ): Either[String, (CypherExecutor, AwsClientSet)] =
    for {
      s <- spec(config, credentials)
      c <- AwsClients.neptuneData(s, config.neptune.readerEndpoint, config.neptune.port)
    } yield (new AwsCypherExecutor(c), AwsClientSet.of(Vector(c)))

  /** The bulk loader on the writer endpoint (loading processes only). */
  def bulkLoader(
      config: ScholarChainConfig,
      credentials: AwsCredentialsProvider
  ): Either[String, (NeptuneBulkLoader, AwsClientSet)] =
    for {
      s <- spec(config, credentials)
      c <- AwsClients.neptuneData(s, config.neptune.endpoint, config.neptune.port)
    } yield (new AwsNeptuneBulkLoader(c), AwsClientSet.of(Vector(c)))
}

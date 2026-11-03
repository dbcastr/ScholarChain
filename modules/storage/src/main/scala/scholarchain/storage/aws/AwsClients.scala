package scholarchain.storage.aws

import java.net.URI
import java.time.Duration

import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.http.SdkHttpClient
import software.amazon.awssdk.http.apache.ApacheHttpClient
import software.amazon.awssdk.profiles.ProfileFile
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.sqs.SqsClient

/**
 * Bounds of the Apache HTTP client and of every SDK call. All values are explicit and validated
 * against hard caps, like [[scholarchain.storage.common.RetryPolicy]]: a misconfiguration cannot
 * produce an unbounded pool or an unbounded wait.
 *
 * Source of the values: `core` StorageHttpConfig (`storageRuntime.http`), through
 * [[HttpClientBounds.fromConfig]]; [[AwsStorage]] builds every client from it. The hard caps here
 * are the same as the `core` bounds and are re-checked, so a bound can never exceed them even if a
 * caller constructs one directly (the opt-in integration suite does, with its own small values).
 */
final case class HttpClientBounds private (
    maxConnections: Int,
    connectionTimeoutMs: Int,
    socketTimeoutMs: Int,
    connectionAcquisitionTimeoutMs: Int,
    connectionTimeToLiveMs: Long,
    apiCallTimeoutMs: Int,
    apiCallAttemptTimeoutMs: Int
)

object HttpClientBounds {
  val MaxConnectionsCap = 200
  val MaxConnectTimeoutMs = 30000
  val MaxSocketTimeoutMs = 300000
  val MaxAcquisitionTimeoutMs = 60000
  val MaxConnectionTtlMs: Long = 3600000L
  val MaxApiCallTimeoutMs = 300000

  /**
   * The bounds of `core` StorageHttpConfig (`storageRuntime.http`), re-checked against the caps.
   */
  def fromConfig(h: scholarchain.core.config.StorageHttpConfig): Either[String, HttpClientBounds] =
    of(
      h.maxConnections,
      h.connectionTimeoutMs,
      h.socketTimeoutMs,
      h.connectionAcquisitionTimeoutMs,
      h.connectionTimeToLiveMs,
      h.apiCallTimeoutMs,
      h.apiCallAttemptTimeoutMs
    ).left.map(m => s"storageRuntime.http: $m")

  def of(
      maxConnections: Int,
      connectionTimeoutMs: Int,
      socketTimeoutMs: Int,
      connectionAcquisitionTimeoutMs: Int,
      connectionTimeToLiveMs: Long,
      apiCallTimeoutMs: Int,
      apiCallAttemptTimeoutMs: Int
  ): Either[String, HttpClientBounds] =
    if (maxConnections < 1 || maxConnections > MaxConnectionsCap)
      Left(s"maxConnections must be within 1..$MaxConnectionsCap")
    else if (connectionTimeoutMs < 1 || connectionTimeoutMs > MaxConnectTimeoutMs)
      Left(s"connectionTimeoutMs must be within 1..$MaxConnectTimeoutMs")
    else if (socketTimeoutMs < 1 || socketTimeoutMs > MaxSocketTimeoutMs)
      Left(s"socketTimeoutMs must be within 1..$MaxSocketTimeoutMs")
    else if (
      connectionAcquisitionTimeoutMs < 1 || connectionAcquisitionTimeoutMs > MaxAcquisitionTimeoutMs
    ) Left(s"connectionAcquisitionTimeoutMs must be within 1..$MaxAcquisitionTimeoutMs")
    else if (connectionTimeToLiveMs < 1 || connectionTimeToLiveMs > MaxConnectionTtlMs)
      Left(s"connectionTimeToLiveMs must be within 1..$MaxConnectionTtlMs")
    else if (apiCallTimeoutMs < 1 || apiCallTimeoutMs > MaxApiCallTimeoutMs)
      Left(s"apiCallTimeoutMs must be within 1..$MaxApiCallTimeoutMs")
    else if (apiCallAttemptTimeoutMs < 1 || apiCallAttemptTimeoutMs > apiCallTimeoutMs)
      Left("apiCallAttemptTimeoutMs must be within 1..apiCallTimeoutMs")
    else
      Right(
        HttpClientBounds(
          maxConnections,
          connectionTimeoutMs,
          socketTimeoutMs,
          connectionAcquisitionTimeoutMs,
          connectionTimeToLiveMs,
          apiCallTimeoutMs,
          apiCallAttemptTimeoutMs
        )
      )
}

/**
 * Everything a client needs, all explicit: the Region (from `core` ApplicationConfig) and a
 * credentials provider chosen by the caller (the ECS task role provider in services, a named
 * profile in the opt-in integration suite). Nothing here consults the default credential chain,
 * environment variables, or the shared AWS config file.
 */
final case class AwsClientSpec(
    region: Region,
    credentials: AwsCredentialsProvider,
    http: HttpClientBounds
)

object AwsClientSpec {
  private val RegionGrammar = """[a-z]{2}(-[a-z]+)+-[0-9]"""

  def of(
      region: String,
      credentials: AwsCredentialsProvider,
      http: HttpClientBounds
  ): Either[String, AwsClientSpec] =
    if (region == null || !region.matches(RegionGrammar)) Left(s"region '$region' is malformed")
    else if (credentials == null) Left("a credentials provider is required")
    else Right(AwsClientSpec(Region.of(region), credentials, http))
}

/**
 * Builds the four service clients. Each client:
 *   - uses the Apache HTTP client with the bounded pool and timeouts of [[HttpClientBounds]];
 *   - has SDK retries disabled (`AwsRetryStrategy.doNotRetry()`), because retry is the storage
 *     [[scholarchain.storage.common.Retrier]]'s job and must behave the same against fakes;
 *   - has an API-call and an API-call-attempt timeout;
 *   - uses an empty profile file and explicit FIPS/dual-stack settings, so no shared config file or
 *     environment value changes its behaviour.
 * The caller owns the returned clients and closes them.
 */
object AwsClients {

  def httpClient(b: HttpClientBounds): SdkHttpClient =
    ApacheHttpClient
      .builder()
      .maxConnections(b.maxConnections)
      .connectionTimeout(Duration.ofMillis(b.connectionTimeoutMs.toLong))
      .socketTimeout(Duration.ofMillis(b.socketTimeoutMs.toLong))
      .connectionAcquisitionTimeout(Duration.ofMillis(b.connectionAcquisitionTimeoutMs.toLong))
      .connectionTimeToLive(Duration.ofMillis(b.connectionTimeToLiveMs))
      .useIdleConnectionReaper(true)
      .build()

  /** An empty profile file: client settings never come from `~/.aws/config`. */
  def emptyProfileFile(): ProfileFile =
    ProfileFile.builder().content("").`type`(ProfileFile.Type.CONFIGURATION).build()

  def overrides(b: HttpClientBounds): ClientOverrideConfiguration =
    ClientOverrideConfiguration
      .builder()
      .retryStrategy(AwsRetryStrategy.doNotRetry())
      .apiCallTimeout(Duration.ofMillis(b.apiCallTimeoutMs.toLong))
      .apiCallAttemptTimeout(Duration.ofMillis(b.apiCallAttemptTimeoutMs.toLong))
      .defaultProfileFile(emptyProfileFile())
      .build()

  def s3(spec: AwsClientSpec): S3Client =
    S3Client
      .builder()
      .region(spec.region)
      .credentialsProvider(spec.credentials)
      .httpClient(httpClient(spec.http))
      .overrideConfiguration(overrides(spec.http))
      .fipsEnabled(false)
      .dualstackEnabled(false)
      .build()

  def dynamoDb(spec: AwsClientSpec): DynamoDbClient =
    DynamoDbClient
      .builder()
      .region(spec.region)
      .credentialsProvider(spec.credentials)
      .httpClient(httpClient(spec.http))
      .overrideConfiguration(overrides(spec.http))
      .fipsEnabled(false)
      .dualstackEnabled(false)
      .build()

  def s3Vectors(spec: AwsClientSpec): S3VectorsClient =
    S3VectorsClient
      .builder()
      .region(spec.region)
      .credentialsProvider(spec.credentials)
      .httpClient(httpClient(spec.http))
      .overrideConfiguration(overrides(spec.http))
      .fipsEnabled(false)
      .dualstackEnabled(false)
      .build()

  def sqs(spec: AwsClientSpec): SqsClient =
    SqsClient
      .builder()
      .region(spec.region)
      .credentialsProvider(spec.credentials)
      .httpClient(httpClient(spec.http))
      .overrideConfiguration(overrides(spec.http))
      .fipsEnabled(false)
      .dualstackEnabled(false)
      .build()

  private val HostGrammar = """[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?"""

  /**
   * The Neptune data-plane endpoint `https://<host>:<port>`. Writers use `NeptuneConfig.endpoint`
   * (bulk loader); runtime reads use `NeptuneConfig.readerEndpoint` only.
   */
  def neptuneEndpoint(host: String, port: Int): Either[String, URI] =
    if (host == null || !host.matches(HostGrammar)) Left("Neptune endpoint host is malformed")
    else if (port < 1 || port > 65535) Left("Neptune port must be within 1..65535")
    else Right(URI.create(s"https://$host:$port"))

  def neptuneData(
      spec: AwsClientSpec,
      host: String,
      port: Int
  ): Either[String, NeptunedataClient] =
    neptuneEndpoint(host, port).map(uri =>
      NeptunedataClient
        .builder()
        .region(spec.region)
        .credentialsProvider(spec.credentials)
        .endpointOverride(uri)
        .httpClient(httpClient(spec.http))
        .overrideConfiguration(overrides(spec.http))
        .build()
    )
}

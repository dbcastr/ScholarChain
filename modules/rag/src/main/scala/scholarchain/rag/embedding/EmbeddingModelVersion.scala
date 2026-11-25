package scholarchain.rag.embedding

import scholarchain.core.config.{EmbeddingProvider, ModelsConfig, S3VectorsConfig}
import scholarchain.storage.embedding.{ModelVersions, TextEmbedder}
import scholarchain.storage.vectors.VectorIndexCatalog

/**
 * An embedding model family rag can call, with its documented request options and limits.
 *
 * Amazon Titan Text Embeddings V2 (`amazon.titan-embed-text-v2:0`), from the AWS documentation read
 * 2026-11-02:
 *   - https://docs.aws.amazon.com/bedrock/latest/userguide/titan-embedding-models.html: up to 8,192
 *     tokens or 50,000 characters of input; output 1,024 (default), 512 or 256 dimensions; about
 *     4.7 characters per token for English; throttled by requests per minute.
 *   - https://docs.aws.amazon.com/bedrock/latest/userguide/model-parameters-titan-embed-text.html:
 *     request `{"inputText", "dimensions", "normalize" (default true), "embeddingTypes" ("float",
 *     "binary")}`; response `{"embedding": [float], "inputTextTokenCount": int, "embeddingsByType":
 *     {"float": [...]}}`.
 *   - Titan V2 has no input-type (query versus document) parameter, so queries and documents are
 *     embedded with the same request.
 *
 * Voyage AI `voyage-4-lite`, from the Voyage embeddings API reference
 * (https://docs.voyageai.com/reference/embeddings-api) as recorded in Phase 15 decision-14 and work
 * order 42 (read 2026-11-24):
 *   - request `POST {apiBaseUrl}/embeddings`, body `{"input": [texts], "model", "input_type":
 *     "document" | "query", "output_dimension", "output_dtype": "float"}`; response
 *     `data[i].embedding` with `data[i].index`, and `usage.total_tokens`;
 *   - at most 1,000 texts and 1M tokens per request, a context of 32,000 tokens per text, output
 *     dimensions 256, 512, 1024 (default) or 2048;
 *   - Voyage returns embeddings normalized to length 1, so the label says `norm`; rag keeps the
 *     vectors as returned.
 */
sealed abstract class EmbeddingFamily(val id: String) extends Product with Serializable {
  def supportedDimensions: Set[Int]
  def maxInputChars: Int
  def maxInputTokens: Int
  def matches(modelId: String): Boolean

  /** The provider that serves this family (`models.embeddingProvider` must name it). */
  def provider: EmbeddingProvider

  /** The request and response codec version, part of every model version label. */
  def codecVersion: String

  /** Whether the provider returns unit-length vectors (the `norm` part of the label). */
  def normalized: Boolean
}

object EmbeddingFamily {
  case object TitanTextV2 extends EmbeddingFamily("titan-text-v2") {
    val supportedDimensions: Set[Int] = Set(256, 512, 1024)
    val maxInputChars = 50000
    val maxInputTokens = 8192

    /**
     * The base model ID, a cross-Region inference profile ID (`<geo>.amazon.titan-embed-text-v2:0`)
     * or the ARN of either.
     */
    private val Grammar =
      ("""(arn:aws(-[a-z]+)*:bedrock:[a-z0-9-]{1,20}:[0-9]{0,12}:""" +
        """(foundation-model|inference-profile)/)?([a-z]{2,4}\.)?amazon\.titan-embed-text-v2:0""").r

    def matches(modelId: String): Boolean =
      modelId != null && Grammar.pattern.matcher(modelId).matches()
    val provider: EmbeddingProvider = EmbeddingProvider.Bedrock
    val codecVersion: String = EmbeddingModelVersion.TitanCodecVersion
    val normalized = true
  }

  /**
   * Voyage AI `voyage-4-lite` over the Voyage embeddings API (`voyage-codec-v1`, see
   * [[VoyageCodec]]). `maxInputChars` is 32,000, the per-text context in tokens: a token covers at
   * least one character of text in Latin scripts, so an accepted text stays inside the context and
   * Voyage's default truncation does not apply to it (UNVERIFIED for scripts in which one character
   * becomes several tokens; rag's chunks hold at most 20,000 characters).
   */
  case object VoyageText4Lite extends EmbeddingFamily("voyage-4-lite") {
    val supportedDimensions: Set[Int] = Set(256, 512, 1024, 2048)
    val maxInputChars = 32000
    val maxInputTokens = 32000
    val ModelId = "voyage-4-lite"
    def matches(modelId: String): Boolean = modelId == ModelId
    val provider: EmbeddingProvider = EmbeddingProvider.Voyage
    val codecVersion: String = EmbeddingModelVersion.VoyageCodecVersion
    val normalized = true
  }

  val values: Vector[EmbeddingFamily] = Vector(TitanTextV2, VoyageText4Lite)
}

/**
 * The embedding model version recorded in every vector's metadata (`modelVersion`) and bound to
 * every index. It binds everything that changes the produced vectors:
 *
 * {{{
 *   <modelId>/<codecVersion>/dim-<dimension>/<norm|raw>/float
 *   e.g. amazon.titan-embed-text-v2:0/titan-text-v2-codec-v1/dim-1024/norm/float
 *        voyage-4-lite/voyage-codec-v1/dim-1024/norm/float
 * }}}
 *
 *   - `modelId`: `models.embeddingModel` (configuration, never hardcoded);
 *   - `codecVersion`: the request and response codec of the family (request field set and order);
 *   - `dimension`: `s3Vectors.dimension`, one of the family's supported output sizes;
 *   - `norm`: Titan V2 `normalize = true`, and Voyage's unit-length output (cosine and Euclidean
 *     rank the same); `float`: `embeddingTypes = ["float"]` (Titan), `output_dtype = "float"`
 *     (Voyage).
 *
 * A Voyage label differs from every Titan label (model ID and codec), so a Voyage run has its own
 * rag run ID and work IDs, and storage refuses Voyage vectors in an index bound to Titan.
 *
 * The label matches storage's model-version grammar (`[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}`).
 * Changing any part yields a different label, which storage refuses on an index bound to the old
 * one (a new model needs a new versioned index).
 */
final case class EmbeddingModelVersion private (
    family: EmbeddingFamily,
    modelId: String,
    codecVersion: String,
    dimension: Int,
    normalize: Boolean
) {
  def embeddingType: String = "float"

  def label: String =
    s"$modelId/$codecVersion/dim-$dimension/${if (normalize) "norm" else "raw"}/$embeddingType"
}

object EmbeddingModelVersion {
  val TitanCodecVersion = "titan-text-v2-codec-v1"
  val VoyageCodecVersion = "voyage-codec-v1"

  def of(modelId: String, dimension: Int): Either[String, EmbeddingModelVersion] =
    EmbeddingFamily.values.find(_.matches(modelId)) match {
      case None =>
        Left(
          s"models.embeddingModel '$modelId' is not a supported embedding model " +
            s"(supported: ${EmbeddingFamily.values.map(_.id).mkString(", ")})"
        )
      case Some(f) if !f.supportedDimensions.contains(dimension) =>
        Left(
          s"s3Vectors.dimension $dimension is not an output size of ${f.id} " +
            s"(${f.supportedDimensions.toVector.sorted.mkString(", ")})"
        )
      case Some(f) =>
        val v = EmbeddingModelVersion(f, modelId, f.codecVersion, dimension, f.normalized)
        if (ModelVersions.isValid(v.label)) Right(v)
        else Left(s"model version label '${v.label}' violates the storage label grammar")
    }

  /**
   * The version of the configured model (`models.embeddingModel`, `s3Vectors.dimension`). The
   * model's family must be served by the configured `models.embeddingProvider`.
   */
  def fromConfig(
      models: ModelsConfig,
      vectors: S3VectorsConfig
  ): Either[String, EmbeddingModelVersion] =
    of(models.embeddingModel, vectors.dimension).flatMap { v =>
      if (v.family.provider == models.embeddingProvider) Right(v)
      else
        Left(
          s"models.embeddingModel '${models.embeddingModel}' is a ${v.family.provider.wire} " +
            s"model, but models.embeddingProvider is ${models.embeddingProvider.wire}"
        )
    }

  private val LabelGrammar =
    """(.+)/([a-z0-9-]+-v[1-9][0-9]*)/dim-([0-9]{1,4})/(norm|raw)/float""".r

  /** Parses a label back into its version (inverse of [[EmbeddingModelVersion.label]]). */
  def parse(label: String): Either[String, EmbeddingModelVersion] =
    label match {
      case LabelGrammar(model, codec, dim, norm) =>
        of(model, dim.toInt).flatMap { v =>
          if (codec != v.codecVersion) Left(s"codec '$codec' is not ${v.codecVersion}")
          else if ((norm == "norm") != v.normalize) Left("normalization differs from the codec")
          else Right(v)
        }
      case _ => Left(s"'$label' is not an embedding model version label")
    }

  /**
   * Startup check: the embedder, the configured model and every vector index agree on the model
   * version and the dimension (`s3Vectors.dimension`).
   */
  def checkStartup(
      expected: EmbeddingModelVersion,
      embedder: TextEmbedder,
      vectors: S3VectorsConfig,
      catalog: VectorIndexCatalog
  ): Either[String, Unit] =
    if (embedder.modelVersion != expected.label)
      Left(s"embedder model version ${embedder.modelVersion} is not ${expected.label}")
    else if (embedder.dimension != vectors.dimension)
      Left(s"embedder dimension ${embedder.dimension} != s3Vectors.dimension ${vectors.dimension}")
    else
      catalog.indexes.find(_.dimension != embedder.dimension) match {
        case Some(spec) =>
          Left(
            s"index ${spec.indexName} has dimension ${spec.dimension}, not ${embedder.dimension}"
          )
        case None => Right(())
      }
}

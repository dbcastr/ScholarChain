package scholarchain.rag.embedding

import scholarchain.core.config.{ModelsConfig, S3VectorsConfig}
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
 */
sealed abstract class EmbeddingFamily(val id: String) extends Product with Serializable {
  def supportedDimensions: Set[Int]
  def maxInputChars: Int
  def maxInputTokens: Int
  def matches(modelId: String): Boolean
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
  }

  val values: Vector[EmbeddingFamily] = Vector(TitanTextV2)
}

/**
 * The embedding model version recorded in every vector's metadata (`modelVersion`) and bound to
 * every index. It binds everything that changes the produced vectors:
 *
 * {{{
 *   <modelId>/<codecVersion>/dim-<dimension>/<norm|raw>/float
 *   e.g. amazon.titan-embed-text-v2:0/titan-text-v2-codec-v1/dim-1024/norm/float
 * }}}
 *
 *   - `modelId`: `models.embeddingModel` (configuration, never hardcoded);
 *   - `codecVersion`: the request and response codec of the family (request field set and order);
 *   - `dimension`: `s3Vectors.dimension`, one of the family's supported output sizes;
 *   - `norm`: Titan V2 `normalize = true` (unit-length vectors, so cosine and Euclidean rank the
 *     same); `float`: `embeddingTypes = ["float"]`.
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
        val v = EmbeddingModelVersion(f, modelId, TitanCodecVersion, dimension, normalize = true)
        if (ModelVersions.isValid(v.label)) Right(v)
        else Left(s"model version label '${v.label}' violates the storage label grammar")
    }

  /** The version of the configured model (`models.embeddingModel`, `s3Vectors.dimension`). */
  def fromConfig(
      models: ModelsConfig,
      vectors: S3VectorsConfig
  ): Either[String, EmbeddingModelVersion] =
    of(models.embeddingModel, vectors.dimension)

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

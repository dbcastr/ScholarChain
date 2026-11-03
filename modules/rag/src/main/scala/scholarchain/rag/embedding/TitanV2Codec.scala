package scholarchain.rag.embedding

import java.nio.charset.StandardCharsets

import scala.util.control.NonFatal

import scholarchain.core.ids.UnicodeText
import scholarchain.storage.embedding.EmbedFailure

/** One embedding with the model's token count for the input (for cost accounting). */
final case class ModelEmbedding(vector: Vector[Float], inputTokens: Int)

/**
 * Request and response codec of Amazon Titan Text Embeddings V2 (`titan-text-v2-codec-v1`).
 *
 * Request body (compact JSON, fixed field order, UTF-8):
 * {{{
 *   {"inputText":"<text>","dimensions":<d>,"normalize":true,"embeddingTypes":["float"]}
 * }}}
 * Response body: `embedding` (array of numbers) is required, or `embeddingsByType.float` when
 * `embedding` is absent; when both are present they must be equal. `inputTextTokenCount` is
 * required and must be a non-negative integer. The vector must have exactly `d` components, each
 * finite after conversion to float32.
 *
 * Failure classes: an input the model cannot take (empty, more than 50,000 characters, unpaired
 * surrogate) and a well-formed response of the wrong dimension or with non-finite values are
 * Permanent (retrying cannot help, and storage dead-letters the unit); an unparseable 200 response
 * is Transient (bounded by the caller's retry policy or the queue's receive count). Messages never
 * contain the input text.
 */
object TitanV2Codec {

  def checkInput(text: String, family: EmbeddingFamily): Either[EmbedFailure, Unit] =
    if (text == null || text.isEmpty) Left(EmbedFailure.Permanent("input text is empty"))
    else if (!UnicodeText.isWellFormed(text))
      Left(EmbedFailure.Permanent("input text has an unpaired surrogate"))
    else if (text.length > family.maxInputChars)
      Left(
        EmbedFailure.Permanent(
          s"input text has ${text.length} characters (model limit ${family.maxInputChars})"
        )
      )
    else Right(())

  def requestJson(text: String, v: EmbeddingModelVersion): String =
    ujson.write(
      ujson.Obj(
        "inputText" -> ujson.Str(text),
        "dimensions" -> ujson.Num(v.dimension.toDouble),
        "normalize" -> ujson.Bool(v.normalize),
        "embeddingTypes" -> ujson.Arr(ujson.Str(v.embeddingType))
      )
    )

  def request(text: String, v: EmbeddingModelVersion): Either[EmbedFailure, Array[Byte]] =
    checkInput(text, v.family).map(_ => requestJson(text, v).getBytes(StandardCharsets.UTF_8))

  private def floats(v: ujson.Value, field: String): Either[EmbedFailure, Vector[Double]] =
    v.arrOpt match {
      case None => Left(EmbedFailure.Transient(s"response field $field is not an array"))
      case Some(xs) =>
        val nums = xs.toVector.map(_.numOpt)
        if (nums.exists(_.isEmpty))
          Left(EmbedFailure.Transient(s"response field $field has a non-numeric element"))
        else Right(nums.flatten)
    }

  def response(bytes: Array[Byte], dimension: Int): Either[EmbedFailure, ModelEmbedding] = {
    val parsed =
      try Right(ujson.read(new String(bytes, StandardCharsets.UTF_8)))
      catch {
        case NonFatal(_) => Left(EmbedFailure.Transient("response body is not JSON"))
      }
    parsed.flatMap { json =>
      json.objOpt match {
        case None => Left(EmbedFailure.Transient("response body is not a JSON object"))
        case Some(o) =>
          val direct = o.get("embedding").map(floats(_, "embedding"))
          val byType = o
            .get("embeddingsByType")
            .flatMap(_.objOpt)
            .flatMap(_.get("float"))
            .map(floats(_, "embeddingsByType.float"))
          val tokens = o.get("inputTextTokenCount").flatMap(_.numOpt) match {
            case Some(n) if n >= 0 && n == math.rint(n) && n <= Int.MaxValue => Right(n.toInt)
            case _ => Left(EmbedFailure.Transient("response lacks a valid inputTextTokenCount"))
          }
          val vector: Either[EmbedFailure, Vector[Double]] = (direct, byType) match {
            case (Some(Right(a)), Some(Right(b))) if a != b =>
              Left(EmbedFailure.Transient("embedding and embeddingsByType.float differ"))
            case (Some(d), _) => d
            case (None, Some(b)) => b
            case (None, None) => Left(EmbedFailure.Transient("response has no float embedding"))
          }
          for {
            raw <- vector
            n <- tokens
            _ <-
              if (raw.size == dimension) Right(())
              else
                Left(
                  EmbedFailure.Permanent(
                    s"embedding has ${raw.size} dimensions, expected $dimension"
                  )
                )
            fs = raw.map(_.toFloat)
            _ <-
              if (fs.forall(f => !f.isNaN && !f.isInfinite)) Right(())
              else Left(EmbedFailure.Permanent("embedding has a non-finite component"))
          } yield ModelEmbedding(fs, n)
      }
    }
  }
}

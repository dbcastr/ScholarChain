package scholarchain.services.http

import scala.util.control.NonFatal

import upickle.default.{read, Reader, Writer}

/** JSON request decoding and response encoding for routes. */
object JsonBody {

  private def parseJson(text: String): Either[ApiError, ujson.Value] =
    try Right(ujson.read(text))
    catch {
      case NonFatal(_) =>
        Left(ApiError(ErrorCode.InvalidJson, "the request body is not valid JSON"))
    }

  /**
   * Decodes a JSON request body: the media type must be `application/json` (415 otherwise); text
   * that is not JSON is 400 INVALID_JSON; JSON of the wrong shape (missing or unknown key, wrong
   * type, unknown enum value) is 400 INVALID_REQUEST. Parser messages are not returned (they can
   * quote the body); the detail names the problem class only. `shape` lists fields whose JSON type
   * is wrong, so lenient coercions of the codec (a number read as a string, a numeric string read
   * as a number) are refused.
   */
  def decode[A: Reader](
      req: ApiRequest,
      shape: ujson.Value => Vector[String] = _ => Vector.empty
  ): Either[ApiError, A] = {
    val mediaType = req.header("content-type").map(_.split(';').head.trim.toLowerCase)
    if (!mediaType.contains("application/json"))
      Left(ApiError(ErrorCode.UnsupportedMediaType, "the request body must be application/json"))
    else
      parseJson(req.bodyText).flatMap { v =>
        val problems = shape(v)
        if (problems.nonEmpty)
          Left(ApiError(
            ErrorCode.InvalidRequest,
            "the request body does not match the request schema",
            problems.map(ErrorDetail(_, "wrong JSON type"))
          ))
        else typed[A](v)
      }
  }

  private def typed[A: Reader](v: ujson.Value): Either[ApiError, A] =
    try Right(read[A](v))
    catch {
      case NonFatal(_) =>
        Left(ApiError.invalid(
          "the request body does not match the request schema",
          ErrorDetail("body", "unknown, missing, or mistyped field")
        ))
    }

  def ok[A: Writer](status: Int, value: A): ApiResponse =
    ApiResponse.json(status, upickle.default.write(value))
}

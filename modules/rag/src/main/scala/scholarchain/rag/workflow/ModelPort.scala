package scholarchain.rag.workflow

import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

import scholarchain.core.model.{ModelAttempt, ModelAttemptOutcome}
import scholarchain.rag.context.TokenEstimate
import scholarchain.rag.embedding.BedrockErrors
import scholarchain.storage.embedding.EmbedFailure
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient
import software.amazon.awssdk.services.bedrockruntime.model as br

/**
 * One structured-output model call: the model ID and the versioned prompt that produced `system`,
 * the user message (the evidence as data), and the output bounds. No chain-of-thought is requested:
 * the prompts ask for the output object only, and the output schemas have no reasoning field.
 */
final case class ModelRequest(
    modelId: String,
    promptVersion: String,
    system: String,
    user: String,
    maxOutputTokens: Int,
    temperature: Double
)

/**
 * The text a model returned and its token usage when the service reports it (Bedrock Converse
 * `usage.inputTokens` and `usage.outputTokens`). Non-text content blocks (for example reasoning
 * content) are never read, stored or returned.
 */
final case class ModelReply(
    text: String,
    inputTokens: Option[Int],
    outputTokens: Option[Int],
    stopReason: Option[String]
)

sealed abstract class ModelFailure(val code: String, val retryable: Boolean)
    extends Product
    with Serializable {
  def message: String
}

object ModelFailure {

  /** Throttling, 5xx, model timeouts, network failures: may be retried within the bound. */
  final case class Transient(message: String) extends ModelFailure("MODEL_TRANSIENT", true)

  /** Validation, access, unknown model: retrying cannot help. */
  final case class Permanent(message: String) extends ModelFailure("MODEL_PERMANENT", false)

  def fromEmbed(f: EmbedFailure): ModelFailure = f match {
    case EmbedFailure.Transient(m) => Transient(m)
    case EmbedFailure.Permanent(m) => Permanent(m)
  }
}

/** The model port of the workflow. Offline tests use deterministic fakes. */
trait ModelClient {
  def complete(request: ModelRequest): Either[ModelFailure, ModelReply]
}

/**
 * The single Bedrock call the synthesis model makes; the SDK adapter is [[BedrockConversePort]].
 */
trait ConversePort {
  def converse(request: br.ConverseRequest): br.ConverseResponse
}

final class BedrockConversePort(client: BedrockRuntimeClient) extends ConversePort {
  def converse(request: br.ConverseRequest): br.ConverseResponse = client.converse(request)
}

/**
 * [[ModelClient]] over Bedrock Runtime Converse (`POST /model/{modelId}/converse`; request fields
 * `system`, `messages`, `inferenceConfig.maxTokens` (>= 1) and `temperature` ([0, 1]); response
 * `output.message.content`, `stopReason`, `usage.inputTokens` and `usage.outputTokens`; read from
 * https://docs.aws.amazon.com/bedrock/latest/APIReference/API_runtime_Converse.html,
 * API_runtime_InferenceConfiguration.html and API_runtime_TokenUsage.html on 2026-11-03). Errors
 * are classified as for InvokeModel ([[BedrockErrors]]; Converse documents the same exception set).
 * SDK retries are disabled on the client (see `BedrockInvokePort.client`); the caller bounds
 * retries. Only text content blocks are read.
 */
final class BedrockConverseModel(port: ConversePort) extends ModelClient {

  def request(r: ModelRequest): br.ConverseRequest =
    br.ConverseRequest
      .builder()
      .modelId(r.modelId)
      .system(br.SystemContentBlock.fromText(r.system))
      .messages(
        br.Message
          .builder()
          .role(br.ConversationRole.USER)
          .content(br.ContentBlock.fromText(r.user))
          .build()
      )
      .inferenceConfig(
        br.InferenceConfiguration
          .builder()
          .maxTokens(Integer.valueOf(r.maxOutputTokens))
          .temperature(java.lang.Float.valueOf(r.temperature.toFloat))
          .build()
      )
      .build()

  def complete(r: ModelRequest): Either[ModelFailure, ModelReply] =
    try {
      val resp = port.converse(request(r))
      val blocks = Option(resp.output()).flatMap(o => Option(o.message())).toVector
        .flatMap(m => m.content().asScala.toVector)
      val text = blocks.flatMap(b => Option(b.text())).mkString
      val usage = Option(resp.usage())
      Right(
        ModelReply(
          text,
          usage.flatMap(u => Option(u.inputTokens())).map(_.intValue),
          usage.flatMap(u => Option(u.outputTokens())).map(_.intValue),
          Option(resp.stopReasonAsString())
        )
      )
    } catch {
      case NonFatal(e) => Left(ModelFailure.fromEmbed(BedrockErrors.classify(e)))
    }
}

/** A successful structured call: the decoded value and every attempt it took. */
final case class Structured[A](value: A, attempts: Vector[ModelAttempt])

/** A failed structured call: why, and every attempt (fail closed). */
final case class StructuredFailure(reason: String, attempts: Vector[ModelAttempt])

/**
 * Bounded structured-output calls. A reply is used only after it passes, in order: the output token
 * bound (reported usage, or the `token-estimate-v1` estimate when usage is absent), a `max_tokens`
 * stop reason check, strict JSON parsing of the whole reply (no prose, no code fences), the
 * versioned JSON Schema ([[JsonSchemaSubset]]), and the typed decoder `decode` (which applies
 * semantic checks). A failing reply is retried, with only the violation codes appended to the user
 * message (never the failing output), at most `maxAttempts` times in total
 * (`operations.maxWorkflowRetries` + 1), and never once `deadlinePassed()` holds (the workflow
 * deadline, `operations.synchronousDeadlineMs`); transient model failures use the same budget,
 * permanent ones stop at once. Then the call fails closed. Every attempt is recorded as a `core`
 * ModelAttempt (model ID, attempt number, outcome, reported token counts, monotonic latency); no
 * model text is kept.
 */
final class StructuredCaller(model: ModelClient, clock: WorkflowClock) {

  def call[A](
      request: ModelRequest,
      schema: ujson.Value,
      maxAttempts: Int,
      decode: ujson.Value => Either[Vector[String], A],
      deadlinePassed: () => Boolean
  ): Either[StructuredFailure, Structured[A]] = {
    require(maxAttempts >= 1, "maxAttempts must be >= 1")
    val attempts = Vector.newBuilder[ModelAttempt]
    var n = 0
    var result: Option[Either[String, A]] = None
    var feedback: Vector[String] = Vector.empty
    while (result.isEmpty) {
      n += 1
      val started = clock.monotonicNanos()
      val req =
        if (feedback.isEmpty) request
        else
          request.copy(user =
            request.user + "\n<previous_output_rejected>" +
              feedback.take(10).map(_.take(160)).mkString("; ") +
              "</previous_output_rejected>\nReturn only one JSON object that satisfies the schema."
          )
      val replied = model.complete(req)
      val latency = math.max(0L, (clock.monotonicNanos() - started) / 1000000L)
      def attempt(o: ModelAttemptOutcome, in: Option[Int], out: Option[Int]): ModelAttempt =
        ModelAttempt(request.modelId, n, o, in.filter(_ >= 0), out.filter(_ >= 0), latency)
      def outOfTime: Option[String] =
        if (n < maxAttempts && deadlinePassed())
          Some(s"DEADLINE_EXCEEDED: no retry after attempt $n (workflow deadline passed)")
        else None
      replied match {
        case Left(f) =>
          attempts += attempt(ModelAttemptOutcome.ModelFailure, None, None)
          if (!f.retryable || n >= maxAttempts)
            result = Some(Left(s"${f.code}: ${f.message.take(200)}"))
          else outOfTime.foreach(why => result = Some(Left(s"$why; ${f.code}")))
        case Right(reply) =>
          checkReply(reply, request.maxOutputTokens, schema, decode) match {
            case Right(a) =>
              attempts += attempt(ModelAttemptOutcome.Valid, reply.inputTokens, reply.outputTokens)
              result = Some(Right(a))
            case Left(errs) =>
              attempts += attempt(
                ModelAttemptOutcome.InvalidOutput,
                reply.inputTokens,
                reply.outputTokens
              )
              feedback = errs
              if (n >= maxAttempts) result = Some(Left(errs.mkString("; ")))
              else outOfTime.foreach(why => result = Some(Left(s"$why; ${errs.mkString("; ")}")))
          }
      }
    }
    val all = attempts.result()
    result.get match {
      case Right(a) => Right(Structured(a, all))
      case Left(why) => Left(StructuredFailure(why, all))
    }
  }

  private def checkReply[A](
      reply: ModelReply,
      maxOutputTokens: Int,
      schema: ujson.Value,
      decode: ujson.Value => Either[Vector[String], A]
  ): Either[Vector[String], A] = {
    val used = reply.outputTokens.getOrElse(TokenEstimate.of(reply.text))
    if (used > maxOutputTokens)
      Left(Vector(s"OUTPUT_BUDGET_EXCEEDED: $used tokens > $maxOutputTokens"))
    else if (reply.stopReason.contains("max_tokens")) Left(Vector("OUTPUT_TRUNCATED: max_tokens"))
    else {
      val trimmed = reply.text.trim
      if (!trimmed.startsWith("{") || !trimmed.endsWith("}"))
        Left(Vector("NOT_A_JSON_OBJECT: the reply must be exactly one JSON object"))
      else {
        val parsed =
          try Right(ujson.read(trimmed))
          catch { case NonFatal(_) => Left(Vector("MALFORMED_JSON")) }
        parsed.flatMap { v =>
          JsonSchemaSubset.validate(schema, v) match {
            case Vector() => decode(v)
            case errs => Left(errs.take(20).map("SCHEMA: " + _))
          }
        }
      }
    }
  }
}

/**
 * A JSON Schema (draft 2020-12) subset validator, enough for the versioned output schemas under
 * `prompts/`: type (including type lists), const, enum, required, properties, additionalProperties
 * false, items, minItems, maxItems, minLength, maxLength, minimum, maximum, pattern (anchored by
 * the schema itself), oneOf and local `$ref`. Unsupported keywords make a schema unusable: the
 * prompt registry test fails on any keyword outside [[Keywords]].
 */
object JsonSchemaSubset {

  val Keywords: Set[String] = Set(
    "$schema",
    "$id",
    "$ref",
    "$defs",
    "title",
    "description",
    "type",
    "const",
    "enum",
    "required",
    "properties",
    "additionalProperties",
    "items",
    "minItems",
    "maxItems",
    "minLength",
    "maxLength",
    "minimum",
    "maximum",
    "pattern",
    "oneOf"
  )

  /** Every keyword used anywhere in a schema (for the registry test). */
  def keywords(schema: ujson.Value): Set[String] = schema match {
    case o: ujson.Obj =>
      o.value.toVector.flatMap {
        case ("properties", ps: ujson.Obj) =>
          Vector("properties") ++ ps.value.values.flatMap(keywords)
        case ("$defs", ds: ujson.Obj) => Vector("$defs") ++ ds.value.values.flatMap(keywords)
        case (k, v: ujson.Obj) => Vector(k) ++ keywords(v)
        case (k, v: ujson.Arr) if k == "oneOf" => Vector(k) ++ v.value.flatMap(keywords)
        case (k, _) => Vector(k)
      }.toSet
    case _ => Set.empty
  }

  def validate(schema: ujson.Value, v: ujson.Value): Vector[String] = check(schema, v, schema, "$")

  private def codePoints(s: String): Int = s.codePointCount(0, s.length)

  private def check(
      schema: ujson.Value,
      v: ujson.Value,
      root: ujson.Value,
      path: String
  ): Vector[String] = {
    val s = schema.obj
    s.get("$ref") match {
      case Some(ref) =>
        val target = ref.str.stripPrefix("#/").split("/").foldLeft(root)((acc, k) => acc(k))
        check(target, v, root, path)
      case None =>
        val errs = Vector.newBuilder[String]
        def typeOk(t: String): Boolean = t match {
          case "object" => v.objOpt.isDefined
          case "array" => v.arrOpt.isDefined
          case "string" => v.strOpt.isDefined
          case "boolean" => v.boolOpt.isDefined
          case "null" => v.isNull
          case "integer" => v.numOpt.exists(d => !d.isInfinite && d == math.rint(d))
          case "number" => v.numOpt.exists(d => !d.isNaN && !d.isInfinite)
          case _ => false
        }
        val typed = s.get("type") match {
          case Some(ujson.Str(t)) => typeOk(t)
          case Some(ujson.Arr(ts)) => ts.exists(t => typeOk(t.str))
          case _ => true
        }
        if (!typed) errs += s"$path: wrong type"
        else {
          s.get("const").foreach(c => if (c != v) errs += s"$path: not the constant")
          s.get("enum").foreach(e => if (!e.arr.contains(v)) errs += s"$path: not an allowed value")
          s.get("oneOf").foreach { alts =>
            val ok = alts.arr.count(a => check(a, v, root, path).isEmpty)
            if (ok != 1) errs += s"$path: matches $ok alternatives, expected 1"
          }
          v.strOpt.foreach { str =>
            s.get("minLength").foreach(m =>
              if (codePoints(str) < m.num) errs += s"$path: too short"
            )
            s.get("maxLength").foreach(m => if (codePoints(str) > m.num) errs += s"$path: too long")
            s.get("pattern").foreach(p =>
              if (p.str.r.findFirstIn(str).isEmpty) errs += s"$path: does not match its pattern"
            )
          }
          v.numOpt.foreach { n =>
            s.get("minimum").foreach(m => if (n < m.num) errs += s"$path: below minimum")
            s.get("maximum").foreach(m => if (n > m.num) errs += s"$path: above maximum")
          }
          v.objOpt.foreach { o =>
            s.get("required").foreach(_.arr.foreach(k =>
              if (!o.contains(k.str)) errs += s"$path: missing ${k.str}"
            ))
            val props = s.get("properties").map(_.obj.toMap).getOrElse(Map.empty)
            if (s.get("additionalProperties").contains(ujson.False))
              o.keys.filterNot(props.contains).toVector.sorted.foreach(k =>
                errs += s"$path: unexpected field ${k.take(40)}"
              )
            o.foreach { case (k, x) =>
              props.get(k).foreach(ps => errs ++= check(ps, x, root, s"$path.$k"))
            }
          }
          v.arrOpt.foreach { a =>
            s.get("minItems").foreach(m => if (a.size < m.num) errs += s"$path: too few items")
            s.get("maxItems").foreach(m => if (a.size > m.num) errs += s"$path: too many items")
            s.get("items").foreach(is =>
              a.zipWithIndex.foreach { case (x, i) => errs ++= check(is, x, root, s"$path[$i]") }
            )
          }
        }
        errs.result()
    }
  }
}

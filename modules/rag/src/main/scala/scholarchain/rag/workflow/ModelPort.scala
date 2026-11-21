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
 *
 * The reply contract is part of the versioned prompt (for answer synthesis,
 * `Prompts.ReplyFormatVersion`): with `prefillObjectBrace` the object's opening brace
 * ([[ReplyShape.ObjectPrefill]]) is sent as a trailing assistant message that the model continues,
 * so [[ModelReply.text]] is the continuation only and [[ReplyShape.reassemble]] puts the brace back
 * before any check; `acceptFencedJson` lets exactly one json (or bare) code fence around exactly
 * one JSON object through ([[ReplyShape.FencedJson]]); `acceptResearcherIdAlias` rewrites the one
 * accepted alias of answer-synthesis output ([[OutputAliases]], `output-alias-v1`) before schema
 * validation. All three default to the strict contract: no prefill, no fence, no alias.
 */
final case class ModelRequest(
    modelId: String,
    promptVersion: String,
    system: String,
    user: String,
    maxOutputTokens: Int,
    temperature: Double,
    prefillObjectBrace: Boolean = false,
    acceptFencedJson: Boolean = false,
    acceptResearcherIdAlias: Boolean = false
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
 * retries. Only text content blocks are read. A request with `prefillObjectBrace` sends a second,
 * final message with role `assistant` holding one text block `{` (a prefill; it has no trailing
 * whitespace, which Anthropic models reject in a final assistant turn), and the reply text is the
 * model's continuation of it. No tool configuration is sent.
 */
final class BedrockConverseModel(port: ConversePort) extends ModelClient {

  def request(r: ModelRequest): br.ConverseRequest = {
    val user = br.Message
      .builder()
      .role(br.ConversationRole.USER)
      .content(br.ContentBlock.fromText(r.user))
      .build()
    val prefill = Option.when(r.prefillObjectBrace)(
      br.Message.builder().role(br.ConversationRole.ASSISTANT)
        .content(br.ContentBlock.fromText(ReplyShape.ObjectPrefill)).build()
    )
    br.ConverseRequest
      .builder()
      .modelId(r.modelId)
      .system(br.SystemContentBlock.fromText(r.system))
      .messages((user +: prefill.toVector).asJava)
      .inferenceConfig(
        br.InferenceConfiguration
          .builder()
          .maxTokens(Integer.valueOf(r.maxOutputTokens))
          .temperature(java.lang.Float.valueOf(r.temperature.toFloat))
          .build()
      )
      .build()
  }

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

/**
 * A successful structured call: the decoded value, every attempt it took, and the [[ReplyShape]]
 * class of every reply that reached the shape check, as (attempt number, shape code) pairs (codes
 * only, never reply text). `aliasRewrites` are the (attempt number, count) of the researcherId
 * alias rewrites ([[OutputAliases]]) of every parsed reply that had any; `rejections` are the
 * (attempt number, [[OutputViolations.contentCodes]]) of every reply rejected by the schema or the
 * decoder (codes and JSON paths only).
 */
final case class Structured[A](
    value: A,
    attempts: Vector[ModelAttempt],
    replyShapes: Vector[(Int, String)] = Vector.empty,
    aliasRewrites: Vector[(Int, Int)] = Vector.empty,
    rejections: Vector[(Int, Vector[String])] = Vector.empty
)

/**
 * A failed structured call (fail closed): why (`reason`: the de-duplicated violation digest of
 * [[OutputViolations.texts]] first, then the deadline note, or the failure text), every attempt,
 * and for diagnosis the [[AbstentionReason]] code of the last attempt, its stop reason (safe token
 * only) and reported output tokens, whether the workflow deadline stopped retries, the
 * [[ReplyShape]] class of the last attempt's reply when that reply was rejected for its shape
 * (`NOT_A_JSON_OBJECT`), the shape of every reply that reached the shape check, the alias rewrites
 * and rejections as in [[Structured]], and `violationCodes`, the schema and decoder violation codes
 * of the last attempt's reply when that reply was rejected ([[OutputViolations.contentCodes]]).
 */
final case class StructuredFailure(
    reason: String,
    attempts: Vector[ModelAttempt],
    code: String = AbstentionReason.OutputInvalid,
    stopReason: Option[String] = None,
    outputTokens: Option[Int] = None,
    retriesStoppedByDeadline: Boolean = false,
    replyShape: Option[String] = None,
    replyShapes: Vector[(Int, String)] = Vector.empty,
    aliasRewrites: Vector[(Int, Int)] = Vector.empty,
    rejections: Vector[(Int, Vector[String])] = Vector.empty,
    violationCodes: Vector[String] = Vector.empty
)

/**
 * The one accepted alias of answer-synthesis output (`output-alias-v1`), applied only to requests
 * with `ModelRequest.acceptResearcherIdAlias` (the synthesis path), after strict JSON parsing and
 * before schema validation. An assertion object (`$.claims[*].assertions[*]`) that has the field
 * `researcherId` holding one string that satisfies the `core` researcher ID grammar
 * (`ResearcherId.isValid`) and has no `researcherIds` field at all is rewritten to `researcherIds`
 * holding that one ID. Nothing else is touched: a `researcherId` beside `researcherIds` (even a
 * null one), a value that is not a string, or a string that is not a researcher ID stays as
 * written, so the schema rejects it as an unexpected field. The rewritten output is then checked
 * exactly as any other (schema, decoder, claim verifier: a researcher ID that is in no evidence is
 * still MISSING), and every rewrite is counted for the audit (ALIAS_RESEARCHER_ID).
 */
object OutputAliases {
  val Version = "output-alias-v1"

  /** The audit issue code of a reply in which the alias was rewritten. */
  val ResearcherIdIssue = "ALIAS_RESEARCHER_ID"

  /** The output with every accepted `researcherId` alias rewritten, and how many were rewritten. */
  def researcherIds(v: ujson.Value): (ujson.Value, Int) = {
    var n = 0
    def assertion(a: ujson.Value): ujson.Value = a match {
      case o: ujson.Obj if !o.value.contains("researcherIds") =>
        o.value.get("researcherId") match {
          case Some(ujson.Str(id)) if scholarchain.core.ids.ResearcherId.isValid(id) =>
            n += 1
            ujson.Obj.from(o.value.toVector.map {
              case ("researcherId", _) => "researcherIds" -> ujson.Arr(ujson.Str(id))
              case kv => kv
            })
          case _ => a
        }
      case _ => a
    }
    def claim(c: ujson.Value): ujson.Value = c match {
      case o: ujson.Obj =>
        o.value.get("assertions") match {
          case Some(as: ujson.Arr) =>
            ujson.Obj.from(o.value.toVector.map {
              case ("assertions", _) => "assertions" -> ujson.Arr.from(as.value.map(assertion))
              case kv => kv
            })
          case _ => c
        }
      case _ => c
    }
    val out = v match {
      case o: ujson.Obj =>
        o.value.get("claims") match {
          case Some(cs: ujson.Arr) =>
            ujson.Obj.from(o.value.toVector.map {
              case ("claims", _) => "claims" -> ujson.Arr.from(cs.value.map(claim))
              case kv => kv
            })
          case _ => v
        }
      case _ => v
    }
    (out, n)
  }
}

/**
 * De-duplicated, safe digests of the violations of a rejected model reply (`output-violations-v1`).
 * Violations of the same kind at paths that differ only in array indices are one kind
 * (`$.claims[*].assertions[*]`), counted, in first-seen order, so the first instance of every
 * distinct kind survives any later truncation and five identical violations cost one line.
 *   - [[texts]]: one readable line per kind (the violation with indices as `[*]` and ` (xN)` when
 *     it occurred N > 1 times), at most [[MaxKinds]] lines and a `+N more violation kinds` line.
 *     Used for the failure reason and the retry feedback.
 *   - [[codes]]: one code per kind, `CODE[:detail]@path[xN]`, for example
 *     `SCHEMA_UNEXPECTED_FIELD:researcherId@$.claims[*].assertions[*]x5`, made of schema keywords,
 *     assertion kinds, schema field names and JSON paths only. A field name in a violation (an
 *     unexpected or missing field, or a decoder detail) is kept only when it is on the fixed
 *     allowlist [[KnownFieldNames]]; any other name, identifier-shaped or not, is replaced by
 *     [[OtherField]], so no name the model invented (a person's name, an instruction, reply text)
 *     can reach a code, a readable line, the retry feedback, a log line or the audit. The raw
 *     [[JsonSchemaSubset]] messages never leave the caller; only these digests do.
 *   - [[contentCodes]]: the codes of schema and decoder violations only (the reply shape, a cut-off
 *     reply and the output budget have their own fields).
 */
object OutputViolations {
  val Version = "output-violations-v1"

  /** The audit issue code of a reply rejected by the schema or the decoder. */
  val Issue = "OUTPUT_VIOLATIONS"

  val MaxKinds = 8
  val MaxLineChars = 160

  /**
   * One violation kind: its readable line (indices as `[*]`), its code, and how often it occurred.
   */
  final case class Kind(line: String, code: String, count: Int) {
    def text: String = if (count > 1) s"$line (x$count)" else line
    def codeText: String = if (count > 1) s"${code}x$count" else code
  }

  private val IndexRe = "\\[[0-9]+\\]".r

  /**
   * The field names a violation may name: every property name of answer-synthesis-output-v2 (at
   * every level), and the graph-evidence field names the synthesis prompt maps to output fields (a
   * model that copies one writes it as an unexpected field), including the camelCase measure names
   * of metric records, and `reasoning`, the one extra field the prompt itself forbids by name (a
   * known failure mode; naming it in the retry feedback tells the model what to remove). Fixed:
   * FieldNameSuite checks it covers the schema. Decoder details need no allowlist entry of their
   * own: the decoder names only these fixed schema fields.
   */
  val KnownFieldNames: Set[String] = Set(
    // answer-synthesis-output-v2
    "schemaVersion",
    "abstain",
    "summary",
    "claims",
    "missingEvidence",
    "claimId",
    "text",
    "evidenceIds",
    "assertions",
    "kind",
    "researcherIds",
    "metric",
    "window",
    "value",
    "rank",
    "path",
    "workId",
    "title",
    "startYear",
    "endYear",
    // graph-evidence names the prompt maps
    "researcherId",
    "evidenceId",
    "researcherA",
    "researcherB",
    "jointPublicationCount",
    "researcherPath",
    "hops",
    "year",
    "evidenceType",
    "fact",
    // metric-record measure names
    "publicationCount",
    "distinctCoauthorCount",
    "totalCoauthorOccurrences",
    "averageCoauthorsPerPaper",
    "maximumCoauthorsOnOnePaper",
    "weightedDegree",
    "bridgeScore",
    "coreness",
    // the field the prompt forbids by name
    "reasoning"
  )

  /** What a field name that is not on [[KnownFieldNames]] is shown as. */
  val OtherField = "<other-field>"
  private val SafeCode =
    "[A-Z][A-Z0-9_]{0,63}(?::[A-Za-z0-9_.<>-]{1,100})?(?:@[$A-Za-z0-9_.\\[\\]*]{1,160})?(?:x[0-9]{1,5})?"
  private val PathRe = "\\$[A-Za-z0-9_.\\[\\]*]*"
  private val OutputPathRe = "claims[A-Za-z0-9_.\\[\\]*]*"
  private val KindRe = "([A-Z][A-Z_]{1,40}) (.*)".r

  private def generalise(path: String): String = IndexRe.replaceAllIn(path, "[*]")

  private def safeField(f: String): String = if (KnownFieldNames.contains(f)) f else OtherField

  /** The schema keyword code of a [[JsonSchemaSubset]] message, and its field detail if any. */
  private def schemaCode(msg: String): (String, String, Option[String]) = msg match {
    case m if m.startsWith("unexpected field ") =>
      val f = safeField(m.stripPrefix("unexpected field "))
      ("UNEXPECTED_FIELD", s"unexpected field $f", Some(f))
    case m if m.startsWith("missing ") =>
      val f = safeField(m.stripPrefix("missing "))
      ("MISSING_FIELD", s"missing $f", Some(f))
    case "wrong type" => ("WRONG_TYPE", msg, None)
    case "not the constant" => ("NOT_CONSTANT", msg, None)
    case "not an allowed value" => ("NOT_ALLOWED_VALUE", msg, None)
    case m if m.startsWith("matches ") && m.endsWith("alternatives, expected 1") =>
      ("ONE_OF", m, None)
    case "too short" => ("TOO_SHORT", msg, None)
    case "too long" => ("TOO_LONG", msg, None)
    case "does not match its pattern" => ("PATTERN", msg, None)
    case "below minimum" => ("BELOW_MINIMUM", msg, None)
    case "above maximum" => ("ABOVE_MAXIMUM", msg, None)
    case "too few items" => ("TOO_FEW_ITEMS", msg, None)
    case "too many items" => ("TOO_MANY_ITEMS", msg, None)
    case _ => ("OTHER", "other schema violation", None)
  }

  /** The decoder code of an [[AnswerSynthesisAgent.decode]] assertion message. */
  private def assertionCode(msg: String): (String, Option[String]) = msg match {
    case KindRe(kind, detail) =>
      if (detail.contains("researcherIds")) ("DECODE_RESEARCHER_IDS", Some(kind))
      else if (detail.startsWith("needs a path")) ("DECODE_PATH_LENGTH", Some(kind))
      else if (detail == "window start after end") ("DECODE_WINDOW_ORDER", Some(kind))
      else if (detail.startsWith("needs "))
        ("DECODE_MISSING", Some(s"$kind.${safeField(detail.stripPrefix("needs "))}"))
      else if (detail.startsWith("does not use "))
        (
          "DECODE_UNUSED",
          Some(s"$kind.${safeField(detail.stripPrefix("does not use ").takeWhile(_ != ' '))}")
        )
      else ("DECODE_OTHER", Some(kind))
    case _ => ("DECODE_OTHER", None)
  }

  private def code(c: String, detail: Option[String], path: String): String =
    c + detail.map(":" + _).getOrElse("") + "@" + path

  /** The (readable line, code) of one raw violation. */
  def classify(v: String): (String, String) =
    if (v.startsWith(ReplyShape.NotAJsonObject))
      (
        v.take(MaxLineChars),
        ReplyShape.ofViolation(v).map(s => s"${ReplyShape.NotAJsonObject}:$s")
          .getOrElse(ReplyShape.NotAJsonObject)
      )
    else if (v.startsWith("MALFORMED_JSON")) ("MALFORMED_JSON", "MALFORMED_JSON")
    else if (v.startsWith(AbstentionReason.OutputTruncated))
      (v.take(MaxLineChars), AbstentionReason.OutputTruncated)
    else if (v.startsWith(AbstentionReason.OutputBudgetExceeded))
      (v.take(MaxLineChars), AbstentionReason.OutputBudgetExceeded)
    else if (v.startsWith("SCHEMA: ")) {
      val rest = v.stripPrefix("SCHEMA: ")
      val i = rest.indexOf(": ")
      val (rawPath, msg) = if (i < 0) ("$", rest) else (rest.take(i), rest.drop(i + 2))
      val path = if (rawPath.matches(PathRe)) generalise(rawPath) else "$"
      val (c, safeMsg, field) = schemaCode(msg)
      (s"SCHEMA: $path: $safeMsg".take(MaxLineChars), code(s"SCHEMA_$c", field, path))
    } else if (v.startsWith("OUTPUT: ")) {
      val rest = v.stripPrefix("OUTPUT: ")
      val line = ("OUTPUT: " + generalise(rest)).take(MaxLineChars)
      val i = rest.indexOf(": ")
      val head = if (i < 0) "" else rest.take(i)
      val c =
        if (head.matches(OutputPathRe)) {
          val path = "$." + generalise(head)
          if (head.contains(".assertions[")) {
            val (ac, detail) = assertionCode(rest.drop(i + 2))
            code(ac, detail, path)
          } else code("DECODE_CLAIM_SHAPE", None, path)
        } else if (rest.matches("claims\\[[0-9]+\\]\\.text is blank"))
          code("DECODE_BLANK_TEXT", None, "$.claims[*].text")
        else if (rest == "summary is blank") code("DECODE_BLANK_SUMMARY", None, "$.summary")
        else if (rest.startsWith("more than ") && rest.endsWith(" claims"))
          code("DECODE_TOO_MANY_CLAIMS", None, "$.claims")
        else if (rest == "claim IDs are not distinct")
          code("DECODE_DUPLICATE_CLAIM_ID", None, "$.claims")
        else if (rest == "a non-abstaining answer needs a claim")
          code("DECODE_NO_CLAIM", None, "$.claims")
        else code("DECODE_OTHER", None, "$")
      (line, c)
    } else (v.take(MaxLineChars), "OTHER")

  /** The violation kinds of one rejected reply, in first-seen order, with their counts. */
  def kinds(errs: Vector[String]): Vector[Kind] = {
    val seen = scala.collection.mutable.LinkedHashMap.empty[String, Kind]
    errs.foreach { v =>
      val (line, c) = classify(v)
      seen.update(line, seen.get(line).fold(Kind(line, c, 1))(k => k.copy(count = k.count + 1)))
    }
    seen.values.toVector
  }

  /** One readable line per kind (at most [[MaxKinds]], then a `+N more` line). */
  def texts(errs: Vector[String]): Vector[String] = {
    val ks = kinds(errs)
    ks.take(MaxKinds).map(_.text) ++
      (if (ks.size > MaxKinds) Vector(s"+${ks.size - MaxKinds} more violation kinds")
       else Vector.empty)
  }

  /** One safe code per kind; a code that does not have the safe form is replaced by `OTHER`. */
  def codes(errs: Vector[String]): Vector[String] =
    kinds(errs).map(_.codeText).map(c => if (c.matches(SafeCode)) c else "OTHER").distinct

  /** The codes of the schema and decoder violations only (see the object description). */
  def contentCodes(errs: Vector[String]): Vector[String] =
    codes(errs).filter(c =>
      c.startsWith("SCHEMA_") || c.startsWith("DECODE_") || c == "MALFORMED_JSON" || c == "OTHER"
    )

  /** True when `c` has the safe code form (what [[codes]] produces). */
  def isSafeCode(c: String): Boolean = c.matches(SafeCode)

  /**
   * Whole codes joined with ", " within `maxChars`, then ` +N more` for the codes left out, so a
   * bounded message never ends inside a code.
   */
  def fit(codes: Vector[String], maxChars: Int): String = {
    def more(n: Int): String = if (n > 0) s" +$n more" else ""
    // The longest prefix (first-seen order) that fits together with its "+N more" tail.
    val n = (codes.size to 0 by -1).find { k =>
      (codes.take(k).mkString(", ") + more(codes.size - k)).trim.length <= maxChars
    }.getOrElse(0)
    (codes.take(n).mkString(", ") + more(codes.size - n)).trim
  }
}

/**
 * The outer shape of a model reply (`reply-shape-v1`), decided before any JSON parsing, as a code
 * that is safe to log (it never carries reply text). A reply is trimmed first; then:
 *   - REPLY_JSON_OBJECT: it starts with `{` and the brace that closes that object (braces inside
 *     JSON strings and escapes are skipped) is its last character. Accepted.
 *   - REPLY_FENCED_JSON: one code fence (three backticks, then an optional info string that must be
 *     `json` in any case, then the content, then three closing backticks that end the reply) whose
 *     trimmed content is one REPLY_JSON_OBJECT, with nothing before or after the fence. Accepted
 *     only when the request allows it (`ModelRequest.acceptFencedJson`); the content is used.
 *   - Rejected (`NOT_A_JSON_OBJECT`): REPLY_EMPTY (nothing but whitespace); REPLY_LEADING_PROSE
 *     (text before the object, no fence); REPLY_NOT_AN_OBJECT (a JSON array); REPLY_TRAILING_TEXT
 *     (text after the object's closing brace); REPLY_MULTIPLE_OBJECTS (a second object after the
 *     first); REPLY_UNTERMINATED_OBJECT (the first object never closes, for example a cut-off
 *     reply); REPLY_FENCED_WITH_PROSE (a fence with text before or after it, or more than one
 *     fence); REPLY_FENCE_UNCLOSED (an opening fence that never closes); REPLY_FENCE_NOT_JSON (a
 *     fence with another info string, or whose content is not exactly one JSON object).
 * A shape that passes is still parsed strictly, validated against the versioned schema and decoded;
 * none of those checks changes.
 */
object ReplyShape {
  val Version = "reply-shape-v1"

  val JsonObject = "REPLY_JSON_OBJECT"
  val FencedJson = "REPLY_FENCED_JSON"
  val Empty = "REPLY_EMPTY"
  val LeadingProse = "REPLY_LEADING_PROSE"
  val NotAnObject = "REPLY_NOT_AN_OBJECT"
  val TrailingText = "REPLY_TRAILING_TEXT"
  val MultipleObjects = "REPLY_MULTIPLE_OBJECTS"
  val UnterminatedObject = "REPLY_UNTERMINATED_OBJECT"
  val FencedWithProse = "REPLY_FENCED_WITH_PROSE"
  val FenceUnclosed = "REPLY_FENCE_UNCLOSED"
  val FenceNotJson = "REPLY_FENCE_NOT_JSON"

  val values: Vector[String] = Vector(
    JsonObject,
    FencedJson,
    Empty,
    LeadingProse,
    NotAnObject,
    TrailingText,
    MultipleObjects,
    UnterminatedObject,
    FencedWithProse,
    FenceUnclosed,
    FenceNotJson
  )

  /** The violation prefix of a reply whose shape is rejected (also the retry feedback code). */
  val NotAJsonObject = "NOT_A_JSON_OBJECT"

  /** A classified reply: its shape code and, for the two object shapes, the object text. */
  final case class Classified(shape: String, json: Option[String])

  private val Fence = "```"
  private val FenceRe = "(?s)\\A```[ \\t]*([A-Za-z0-9_+.-]*)[ \\t]*\\r?\\n?(.*)```\\z".r

  /** The assistant prefill of a request with `prefillObjectBrace`: an object's opening brace. */
  val ObjectPrefill = "{"

  /**
   * The whole reply of a request with `prefillObjectBrace`. In valid JSON the first token after an
   * object's `{` is a member name (`"`) or the closing `}`, so a continuation that starts (after
   * whitespace) with either continues the prefilled object, and the reply is `{` followed by it.
   * Any other continuation is not a continuation of the object (the model repeated the brace,
   * opened a code fence, wrote prose, or nothing) and is judged on its own, so its shape class
   * names what the model wrote. Without the prefill the reply text is unchanged.
   */
  def reassemble(r: ModelRequest, text: String): String =
    if (!r.prefillObjectBrace) text
    else {
      val cont = text.dropWhile(_.isWhitespace)
      if (cont.startsWith("\"") || cont.startsWith("}")) ObjectPrefill + text else text
    }

  /**
   * The index of the brace that closes the object starting at `start` (which must hold `{`), or
   * None when it never closes. Braces inside JSON strings, and escaped quotes, are skipped.
   */
  private def objectEnd(s: String, start: Int): Option[Int] = {
    var i = start
    var depth = 0
    var inString = false
    var escaped = false
    var end: Option[Int] = None
    while (end.isEmpty && i < s.length) {
      val c = s.charAt(i)
      if (inString) {
        if (escaped) escaped = false
        else if (c == '\\') escaped = true
        else if (c == '"') inString = false
      } else if (c == '"') inString = true
      else if (c == '{') depth += 1
      else if (c == '}') {
        depth -= 1
        if (depth == 0) end = Some(i)
      }
      i += 1
    }
    end
  }

  /** The shape of a trimmed text that starts with `{`. */
  private def objectShape(t: String): Classified = objectEnd(t, 0) match {
    case None => Classified(UnterminatedObject, None)
    case Some(e) if e == t.length - 1 => Classified(JsonObject, Some(t))
    case Some(e) =>
      if (t.substring(e + 1).trim.startsWith("{")) Classified(MultipleObjects, None)
      else Classified(TrailingText, None)
  }

  /** The shape of a trimmed text that starts with a fence. */
  private def fenceShape(t: String): Classified = t match {
    case FenceRe(info, content) =>
      if (!(info.isEmpty || info.equalsIgnoreCase("json"))) Classified(FenceNotJson, None)
      else if (content.contains(Fence)) Classified(FencedWithProse, None)
      else {
        val inner = content.trim
        if (inner.startsWith("{") && objectShape(inner).shape == JsonObject)
          Classified(FencedJson, Some(inner))
        else Classified(FenceNotJson, None)
      }
    case _ =>
      if (t.indexOf(Fence, Fence.length) < 0) Classified(FenceUnclosed, None)
      else Classified(FencedWithProse, None)
  }

  def classify(text: String): Classified = {
    val t = text.trim
    if (t.isEmpty) Classified(Empty, None)
    else if (t.startsWith("{")) objectShape(t)
    else if (t.startsWith(Fence)) fenceShape(t)
    else if (t.contains(Fence)) Classified(FencedWithProse, None)
    else if (t.startsWith("[")) Classified(NotAnObject, None)
    else Classified(LeadingProse, None)
  }

  /** The violation text of a rejected shape: the code and the shape class, never reply text. */
  def violation(shape: String): String =
    s"$NotAJsonObject ($shape): the reply must be exactly one JSON object"

  /** The shape class of a `NOT_A_JSON_OBJECT` violation made by [[violation]]. */
  def ofViolation(v: String): Option[String] =
    if (!v.startsWith(NotAJsonObject + " (")) None
    else Some(v.drop(NotAJsonObject.length + 2).takeWhile(_ != ')')).filter(values.contains)
}

/**
 * Bounded structured-output calls. A reply is used only after it passes, in order: the output token
 * bound (reported usage, or the `token-estimate-v1` estimate when usage is absent), a `max_tokens`
 * stop reason check, the reply shape ([[ReplyShape]], on the reply with the request's assistant
 * prefill put back: exactly one JSON object, or, when the request allows it, exactly one json code
 * fence around exactly one object; any prose before or after is rejected as `NOT_A_JSON_OBJECT`
 * with its shape class), strict JSON parsing of that object, the versioned JSON Schema
 * ([[JsonSchemaSubset]]), and the typed decoder `decode` (which applies semantic checks). The shape
 * class of every checked reply is returned as a code (never the reply text). A failing reply is
 * retried, with only the de-duplicated violation digest ([[OutputViolations.texts]]: one line per
 * violation kind, field names reduced to identifiers) appended to the user message (never the
 * failing output), at most `maxAttempts` times in total (`operations.maxWorkflowRetries` + 1), and
 * never once `deadlinePassed()` holds (the workflow deadline, `operations.synchronousDeadlineMs`)
 * or once `remainingMs()` reports less time left before that deadline than the attempt just made
 * took (a retry of the same request would end after the deadline, where its output is discarded
 * anyway); transient model failures use the same budget, permanent ones stop at once. Then the call
 * fails closed, with the code of the last attempt ([[AbstentionReason]]). Every attempt is recorded
 * as a `core` ModelAttempt (model ID, attempt number, outcome, reported token counts, monotonic
 * latency of the invocation itself, without any wait for a permit); no model text is kept.
 *
 * Every invocation holds one permit of `limiter` ([[ModelCallLimiter]], `model-call-limit-v1`,
 * `operations.maxConcurrentLlmCalls`) for exactly its own duration. The wait for a permit is
 * bounded by `remainingMs()` (or, when unknown, by `deadlinePassed()`); for a retry it is bounded
 * by `remainingMs()` less the latency of the attempt just made, so the retry rule above still holds
 * when the retry starts, not only when it is decided. A permit obtained by waiting is used only if
 * the deadline has not passed, the time left is above zero and, for a retry, still at least that
 * latency; otherwise it is returned unused. An attempt that gets no usable permit in time makes no
 * invocation and is not recorded as an attempt; the call then fails closed with
 * `retriesStoppedByDeadline` set and a `DEADLINE_EXCEEDED: no model permit ...` note in the reason.
 * Its code is DEADLINE_EXCEEDED when no attempt was made, and otherwise the code of the last
 * attempt, as for any retry the deadline stops.
 */
final class StructuredCaller(model: ModelClient, clock: WorkflowClock, limiter: ModelCallLimiter) {

  /**
   * For cross-module tests and smoke checks only; never use it in main code. It gives the caller
   * its own limiter of one permit: it never runs unbounded, but it shares no permits with anything,
   * so `operations.maxConcurrentLlmCalls` does not apply to it. The runtime workflow always passes
   * its configured, shared limiter (`modelCallLimiter` of [[CollaborationWorkflow]]). Not marked
   * `@deprecated`: the build makes every warning fatal, and `tests/adversarial` uses it.
   */
  def this(model: ModelClient, clock: WorkflowClock) =
    this(model, clock, new ModelCallLimiter(1))

  def call[A](
      request: ModelRequest,
      schema: ujson.Value,
      maxAttempts: Int,
      decode: ujson.Value => Either[Vector[String], A],
      deadlinePassed: () => Boolean,
      remainingMs: () => Option[Long] = () => None
  ): Either[StructuredFailure, Structured[A]] = {
    require(maxAttempts >= 1, "maxAttempts must be >= 1")
    val attempts = Vector.newBuilder[ModelAttempt]
    var n = 0
    var result: Option[Either[String, A]] = None
    var feedback: Vector[String] = Vector.empty
    var lastCode: String = AbstentionReason.OutputInvalid
    var lastStop: Option[String] = None
    var lastOut: Option[Int] = None
    var stoppedByDeadline = false
    var lastShape: Option[String] = None
    var lastViolations: Vector[String] = Vector.empty
    val shapes = Vector.newBuilder[(Int, String)]
    val aliases = Vector.newBuilder[(Int, Int)]
    val rejections = Vector.newBuilder[(Int, Vector[String])]
    // The reason the call would fail with after the last attempt (for the no-permit note).
    var lastReason: Option[String] = None
    // The latency of the last attempt: a retry must still have at least this much time left when
    // it starts (the retry rule), so it is reserved from the wait for the retry's permit.
    var lastLatency = 0L
    // One invocation's outcome: records the attempt, sets `result` when the call ends, and returns
    // the reason the call fails with if the next attempt gets no permit.
    def outcome(
        n: Int,
        req: ModelRequest,
        replied: Either[ModelFailure, ModelReply],
        latency: Long
    ): Option[String] = {
      def attempt(o: ModelAttemptOutcome, in: Option[Int], out: Option[Int]): ModelAttempt =
        ModelAttempt(request.modelId, n, o, in.filter(_ >= 0), out.filter(_ >= 0), latency)
      def outOfTime: Option[String] = {
        val why =
          if (n >= maxAttempts) None
          else if (deadlinePassed())
            Some(s"DEADLINE_EXCEEDED: no retry after attempt $n (workflow deadline passed)")
          else
            remainingMs().filter(_ < latency).map(left =>
              s"DEADLINE_EXCEEDED: no retry after attempt $n (${math.max(0L, left)} ms left " +
                s"before the workflow deadline, the attempt took $latency ms)"
            )
        if (why.isDefined) stoppedByDeadline = true
        why
      }
      replied match {
        case Left(f) =>
          attempts += attempt(ModelAttemptOutcome.ModelFailure, None, None)
          lastCode = f.code
          lastStop = None
          lastOut = None
          lastShape = None
          lastViolations = Vector.empty
          if (!f.retryable || n >= maxAttempts)
            result = Some(Left(s"${f.code}: ${f.message.take(200)}"))
          else outOfTime.foreach(why => result = Some(Left(s"$why; ${f.code}")))
          Some(f.code)
        case Right(reply) =>
          val (shape, rewrites, checked) = checkReply(req, reply, schema, decode)
          shape.foreach(s => shapes += n -> s)
          if (rewrites > 0) aliases += n -> rewrites
          checked match {
            case Right(a) =>
              attempts += attempt(ModelAttemptOutcome.Valid, reply.inputTokens, reply.outputTokens)
              result = Some(Right(a))
              None
            case Left(errs) =>
              attempts += attempt(
                ModelAttemptOutcome.InvalidOutput,
                reply.inputTokens,
                reply.outputTokens
              )
              lastCode = AbstentionReason.ofViolations(errs)
              lastStop = AbstentionReason.safeStopReason(reply.stopReason)
              lastOut = reply.outputTokens.filter(_ >= 0)
              lastShape = errs.headOption.flatMap(ReplyShape.ofViolation)
              lastViolations = OutputViolations.contentCodes(errs)
              lastViolations.headOption.foreach(_ => rejections += n -> lastViolations)
              // The digest: one line per violation kind, first instance first, so repeated
              // violations neither crowd out the feedback nor hide other kinds in the reason.
              val digest = OutputViolations.texts(errs)
              feedback = digest
              if (n >= maxAttempts) result = Some(Left(digest.mkString("; ")))
              else outOfTime.foreach(why => result = Some(Left(s"${digest.mkString("; ")}; $why")))
              Some(digest.mkString("; "))
          }
      }
    }
    while (result.isEmpty) {
      n += 1
      val req =
        if (feedback.isEmpty) request
        else
          request.copy(user =
            request.user + "\n<previous_output_rejected>" +
              feedback.take(10).map(_.take(160)).mkString("; ") +
              "</previous_output_rejected>\nReturn only one JSON object that satisfies the schema."
          )
      // One permit per invocation, held only while the model is called; the latency recorded is
      // the invocation's own, so the retry rule above compares like with like.
      val reserve = if (n == 1) 0L else lastLatency
      val invoked = limiter.withPermit(remainingMs, deadlinePassed, reserve) {
        val started = clock.monotonicNanos()
        val r = model.complete(req)
        (r, math.max(0L, (clock.monotonicNanos() - started) / 1000000L))
      }
      invoked match {
        case Left(np) =>
          // No invocation was made, so no attempt is recorded (see the class description).
          val budget = np.maxWaitMs.fold("no known time left before the workflow deadline")(b =>
            if (np.reserveMs == 0L) s"$b ms left before the workflow deadline"
            else
              s"$b ms to wait: the time left before the workflow deadline less the " +
                s"${np.reserveMs} ms the last attempt took"
          )
          val got =
            if (np.grantedTooLate)
              s"in time: one came after ${np.waitedMs} ms with too little time left before the " +
                "workflow deadline and was returned unused"
            else s"within ${np.waitedMs} ms"
          val why =
            s"${AbstentionReason.DeadlineExceeded}: no model permit for attempt $n $got " +
              s"(maxConcurrentLlmCalls ${np.limit}, $budget)"
          if (n == 1) lastCode = AbstentionReason.DeadlineExceeded
          stoppedByDeadline = true
          result = Some(Left(lastReason.fold(why)(r => s"$r; $why")))
        case Right((replied, latency)) =>
          lastLatency = latency
          lastReason = outcome(n, req, replied, latency)
      }
    }
    val all = attempts.result()
    result.get match {
      case Right(a) =>
        Right(Structured(a, all, shapes.result(), aliases.result(), rejections.result()))
      case Left(why) =>
        Left(StructuredFailure(
          why,
          all,
          lastCode,
          lastStop,
          lastOut,
          stoppedByDeadline,
          lastShape,
          shapes.result(),
          aliases.result(),
          rejections.result(),
          lastViolations
        ))
    }
  }

  /**
   * The checks of one reply, in order, the [[ReplyShape]] class of the reply when it reached the
   * shape check (None when the token bound or the stop reason rejected it first), and the number of
   * researcherId alias rewrites ([[OutputAliases]]; only with `acceptResearcherIdAlias`, after
   * parsing and before the schema).
   */
  private def checkReply[A](
      request: ModelRequest,
      reply: ModelReply,
      schema: ujson.Value,
      decode: ujson.Value => Either[Vector[String], A]
  ): (Option[String], Int, Either[Vector[String], A]) = {
    val maxOutputTokens = request.maxOutputTokens
    val used = reply.outputTokens.getOrElse(TokenEstimate.of(reply.text))
    if (used > maxOutputTokens)
      (None, 0, Left(Vector(s"OUTPUT_BUDGET_EXCEEDED: $used tokens > $maxOutputTokens")))
    else if (reply.stopReason.contains("max_tokens"))
      (None, 0, Left(Vector("OUTPUT_TRUNCATED: max_tokens")))
    else {
      val shaped = ReplyShape.classify(ReplyShape.reassemble(request, reply.text))
      val accepted = shaped.json.filter(_ =>
        shaped.shape == ReplyShape.JsonObject ||
          (shaped.shape == ReplyShape.FencedJson && request.acceptFencedJson)
      )
      accepted match {
        case None => (Some(shaped.shape), 0, Left(Vector(ReplyShape.violation(shaped.shape))))
        case Some(json) =>
          val parsed =
            try Right(ujson.read(json))
            catch { case NonFatal(_) => Left(Vector("MALFORMED_JSON")) }
          val (normalized, rewrites) = parsed match {
            case Right(v) if request.acceptResearcherIdAlias =>
              val (out, n) = OutputAliases.researcherIds(v)
              (Right(out), n)
            case other => (other, 0)
          }
          (
            Some(shaped.shape),
            rewrites,
            normalized.flatMap { v =>
              JsonSchemaSubset.validate(schema, v) match {
                case Vector() => decode(v)
                case errs => Left(errs.take(40).map("SCHEMA: " + _))
              }
            }
          )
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

package scholarchain.er.adjudication

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, StandardOpenOption}

import scala.util.control.NonFatal

import scholarchain.core.ids.{ContentHash, Hashing}
import scholarchain.core.json.MapCodecs.{sortedDoubleMapRW, sortedStringMapRW}
import scholarchain.core.model.MatchEntityKind
import upickle.default.{macroRW, read, write, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * The input of one adjudication (format `er-adjudication-request-v1`). `allowedIds` are the only
 * identifiers a response may name (the two candidate sides); `fields` are the cited input fields
 * (`a.name`, `b.workTitle`, ...), copied from source records and never written back.
 */
@allowUnknownKeys(false)
final case class AdjudicationRequest(
    schemaVersion: String,
    candidateId: String,
    entityKind: MatchEntityKind,
    policyVersion: String,
    allowedIds: Vector[String],
    fields: Map[String, String],
    features: Map[String, Double],
    score: Double
) {

  /** `sha256:` of the canonical request JSON (keys sorted by the map codecs). */
  def inputHash: String = ContentHash.ofText(write(this))
}
object AdjudicationRequest {
  val SchemaVersion = "er-adjudication-request-v1"
  implicit val rw: ReadWriter[AdjudicationRequest] = macroRW
}

/** A schema-valid adjudication response. */
final case class AdjudicationResponse(
    candidateId: String,
    decision: String,
    sourceId: String,
    targetId: String,
    confidence: Double,
    reasonCodes: Vector[String],
    citedFields: Vector[String]
)

/**
 * The strict response schema `er-adjudication-response-v1` (the JSON Schema text is the resource
 * `scholarchain/er/prompts/er-adjudication-response-v1.schema.json`; this validator is its
 * executable form and a test keeps the two in agreement).
 *
 * The response must be exactly one JSON object, with no text around it and no key repeated in any
 * object (a repeated key is refused as `DUPLICATE_KEY`, never resolved to its first or last value),
 * with exactly these keys:
 *   - `schemaVersion`: `"er-adjudication-response-v1"`
 *   - `candidateId`: the request's candidate ID
 *   - `decision`: `ACCEPT`, `REJECT`, or `ABSTAIN`
 *   - `sourceId`, `targetId`: the two allowed IDs, in either order (an LLM chooses between the
 *     provided candidates; it cannot name another identifier)
 *   - `confidence`: a number in [0, 1]
 *   - `reasonCodes`: 1 to 5 distinct values from [[AdjudicationSchema.ReasonCodes]]
 *   - `citedFields`: distinct names of request fields (at least one unless `ABSTAIN`)
 * There is no free-text field, so a response has no place to carry an invented identifier.
 */
object AdjudicationSchema {
  val ResponseSchemaVersion = "er-adjudication-response-v1"
  val Decisions: Vector[String] = Vector("ACCEPT", "REJECT", "ABSTAIN")
  val Keys: Vector[String] = Vector(
    "schemaVersion",
    "candidateId",
    "decision",
    "sourceId",
    "targetId",
    "confidence",
    "reasonCodes",
    "citedFields"
  )
  val ReasonCodes: Vector[String] = Vector(
    "NAME_COMPATIBLE",
    "NAME_INCOMPATIBLE",
    "COAUTHOR_OVERLAP",
    "NO_COAUTHOR_OVERLAP",
    "AFFILIATION_MATCH",
    "AFFILIATION_MISMATCH",
    "VENUE_OR_TOPIC_MATCH",
    "VENUE_OR_TOPIC_MISMATCH",
    "YEAR_GAP_LARGE",
    "TITLE_MATCH",
    "TITLE_MISMATCH",
    "INSUFFICIENT_EVIDENCE",
    "CONFLICTING_EVIDENCE"
  )
  val MaxReasonCodes = 5

  /** Validates raw model output against the request. Errors are stable, text-free messages. */
  def validate(
      raw: String,
      req: AdjudicationRequest
  ): Either[Vector[String], AdjudicationResponse] = {
    val parsed =
      try Right(StrictJson.read(raw))
      catch {
        case d: StrictJson.DuplicateKey => Left(Vector(s"DUPLICATE_KEY:${safe(d.key)}"))
        case NonFatal(_) => Left(Vector("NOT_A_SINGLE_JSON_DOCUMENT"))
      }
    parsed.flatMap {
      case obj: ujson.Obj =>
        val errs = Vector.newBuilder[String]
        val keys = obj.value.keys.toVector
        keys.filterNot(Keys.contains).foreach(k => errs += s"UNKNOWN_KEY:${safe(k)}")
        Keys.filterNot(keys.contains).foreach(k => errs += s"MISSING_KEY:$k")
        def str(k: String): Option[String] = obj.value.get(k) match {
          case Some(ujson.Str(s)) => Some(s)
          case Some(_) => errs += s"NOT_A_STRING:$k"; None
          case None => None
        }
        def strs(k: String): Option[Vector[String]] = obj.value.get(k) match {
          case Some(ujson.Arr(items)) =>
            val ss = items.toVector.collect { case ujson.Str(s) => s }
            if (ss.size != items.size) { errs += s"NOT_A_STRING_ARRAY:$k"; None }
            else if (ss.distinct.size != ss.size) { errs += s"DUPLICATE_VALUES:$k"; None }
            else Some(ss)
          case Some(_) => errs += s"NOT_AN_ARRAY:$k"; None
          case None => None
        }
        str("schemaVersion").foreach(v =>
          if (v != ResponseSchemaVersion) errs += "UNSUPPORTED_SCHEMA_VERSION"
        )
        val cand = str("candidateId")
        cand.foreach(c => if (c != req.candidateId) errs += "CANDIDATE_ID_MISMATCH")
        val decision = str("decision")
        decision.foreach(d => if (!Decisions.contains(d)) errs += "DECISION_NOT_IN_ENUM")
        val src = str("sourceId")
        val tgt = str("targetId")
        for (s <- src; t <- tgt) {
          if (!req.allowedIds.contains(s) || !req.allowedIds.contains(t))
            errs += "IDENTIFIER_NOT_IN_CANDIDATES"
          else if (s == t) errs += "SOURCE_EQUALS_TARGET"
        }
        val conf = obj.value.get("confidence") match {
          case Some(ujson.Num(n)) if !n.isNaN && !n.isInfinite && n >= 0.0 && n <= 1.0 => Some(n)
          case Some(_) => errs += "CONFIDENCE_NOT_IN_UNIT_INTERVAL"; None
          case None => None
        }
        val reasons = strs("reasonCodes")
        reasons.foreach { rs =>
          if (rs.isEmpty || rs.size > MaxReasonCodes) errs += "REASON_CODE_COUNT"
          if (rs.exists(r => !ReasonCodes.contains(r))) errs += "REASON_CODE_NOT_IN_ENUM"
        }
        val cited = strs("citedFields")
        cited.foreach { cs =>
          if (cs.exists(c => !req.fields.contains(c))) errs += "CITED_FIELD_NOT_IN_REQUEST"
          if (cs.isEmpty && !decision.contains("ABSTAIN")) errs += "NO_CITED_FIELD"
        }
        val es = errs.result()
        if (es.nonEmpty) Left(es.distinct)
        else
          Right(
            AdjudicationResponse(
              cand.get,
              decision.get,
              src.get,
              tgt.get,
              conf.get,
              reasons.get,
              cited.get
            )
          )
      case _ => Left(Vector("NOT_A_JSON_OBJECT"))
    }
  }

  /** Keys are echoed only when they are short identifier-like tokens (no model text in logs). */
  private def safe(k: String): String =
    if (k.length <= 40 && k.forall(c => c.isLetterOrDigit || c == '_')) k else "<redacted>"
}

/**
 * JSON parsing that refuses repeated object keys at any depth. `ujson.read` alone keeps the last
 * value of a repeated key, which would let `{"decision":"ABSTAIN",...,"decision":"ACCEPT"}`
 * validate as ACCEPT.
 */
object StrictJson {
  import upickle.core.{ArrVisitor, ObjVisitor, Visitor}

  final class DuplicateKey(val key: String)
      extends RuntimeException("duplicate JSON key", null, false, false)

  private final class Checking(inner: Visitor[ujson.Value, ujson.Value])
      extends Visitor.Delegate[ujson.Value, ujson.Value](inner) {
    self =>
    override def visitObject(
        length: Int,
        jsonableKeys: Boolean,
        index: Int
    ): ObjVisitor[ujson.Value, ujson.Value] = {
      val o = inner.visitObject(length, jsonableKeys, index)
      new ObjVisitor[ujson.Value, ujson.Value] {
        private val seen = scala.collection.mutable.HashSet.empty[String]
        def visitKey(index: Int): Visitor[?, ?] = o.visitKey(index)
        def visitKeyValue(v: Any): Unit = {
          val k = v.toString
          if (!seen.add(k)) throw new DuplicateKey(k)
          o.visitKeyValue(v)
        }
        def subVisitor: Visitor[?, ?] = self
        def visitValue(v: ujson.Value, index: Int): Unit = o.visitValue(v, index)
        def visitEnd(index: Int): ujson.Value = o.visitEnd(index)
      }
    }
    override def visitArray(length: Int, index: Int): ArrVisitor[ujson.Value, ujson.Value] = {
      val a = inner.visitArray(length, index)
      new ArrVisitor[ujson.Value, ujson.Value] {
        def subVisitor: Visitor[?, ?] = self
        def visitValue(v: ujson.Value, index: Int): Unit = a.visitValue(v, index)
        def visitEnd(index: Int): ujson.Value = a.visitEnd(index)
      }
    }
  }

  /** Parses one JSON document; throws `DuplicateKey` on a repeated key in any object. */
  def read(raw: String): ujson.Value =
    ujson.Readable.fromString(raw).transform(new Checking(ujson.Value))
}

/**
 * The adjudication port. Implementations call a model; they receive the rendered prompt (for a
 * model adapter) and the structured request (for deterministic fakes), and return the model's raw
 * text, which the caller validates. A port never sees or edits a source record.
 */
trait AdjudicatorPort {

  /** Model identifier and version recorded on every decision and in the cache key. */
  def modelVersion: String
  def complete(request: AdjudicationRequest, prompt: String): Either[String, String]
}

/**
 * Deterministic local stand-in for a model (`fake-deterministic-adjudicator-v1`). It never calls a
 * network service. Its rule reads only request features, so its output is a pure function of the
 * request:
 *   - researcher: shared coauthors on different works with compatible given names -> ACCEPT;
 *     incompatible given names -> REJECT; a shared institution -> ACCEPT; otherwise ABSTAIN.
 *   - work: title token Jaccard >= 0.9 and year gap <= 1 -> ACCEPT; otherwise ABSTAIN.
 */
final class DeterministicFakeAdjudicator extends AdjudicatorPort {
  val modelVersion: String = DeterministicFakeAdjudicator.ModelVersion
  private var calls = 0

  /** Number of `complete` calls (cache tests). */
  def callCount: Int = calls

  def complete(request: AdjudicationRequest, prompt: String): Either[String, String] = {
    calls += 1
    val f = request.features
    def has(k: String, v: Double) = f.get(k).contains(v)
    val (decision, conf, reasons, cited) = request.entityKind match {
      case MatchEntityKind.Researcher =>
        if (f.getOrElse("coauthor.overlap", 0.0) >= 1.0 && !has("name.givenCompatible", 0.0))
          (
            "ACCEPT",
            0.8,
            Vector("COAUTHOR_OVERLAP", "NAME_COMPATIBLE"),
            Vector("a.coauthors", "b.coauthors", "a.name", "b.name")
          )
        else if (has("name.fullGivenConflict", 1.0) || has("name.givenCompatible", 0.0))
          ("REJECT", 0.8, Vector("NAME_INCOMPATIBLE"), Vector("a.name", "b.name"))
        else if (f.getOrElse("affiliation.institutionOverlap", 0.0) >= 1.0)
          (
            "ACCEPT",
            0.7,
            Vector("AFFILIATION_MATCH"),
            Vector("a.institutionIds", "b.institutionIds")
          )
        else ("ABSTAIN", 0.5, Vector("INSUFFICIENT_EVIDENCE"), Vector.empty[String])
      case MatchEntityKind.Work =>
        if (f.getOrElse("title.tokenJaccard", 0.0) >= 0.9 && f.getOrElse("year.gap", 99.0) <= 1.0)
          ("ACCEPT", 0.75, Vector("TITLE_MATCH"), Vector("a.title", "b.title", "a.year", "b.year"))
        else ("ABSTAIN", 0.5, Vector("INSUFFICIENT_EVIDENCE"), Vector.empty[String])
    }
    val obj = ujson.Obj(
      "schemaVersion" -> AdjudicationSchema.ResponseSchemaVersion,
      "candidateId" -> request.candidateId,
      "decision" -> decision,
      "sourceId" -> request.allowedIds(0),
      "targetId" -> request.allowedIds(1),
      "confidence" -> conf,
      "reasonCodes" -> ujson.Arr.from(reasons.map(ujson.Str(_))),
      "citedFields" -> ujson.Arr.from(cited.filter(request.fields.contains).map(ujson.Str(_)))
    )
    Right(obj.render())
  }
}
object DeterministicFakeAdjudicator {
  val ModelVersion = "fake-deterministic-adjudicator-v1"
}

/**
 * One cached, schema-valid adjudication (format `er-adjudication-cache-v2`). v2 adds the content
 * hashes of the prompt template and the response schema; entries of other formats are skipped.
 */
@allowUnknownKeys(false)
final case class CacheEntry(
    schemaVersion: String,
    cacheKey: String,
    inputHash: String,
    promptVersion: String,
    promptTemplateHash: String,
    responseSchemaHash: String,
    modelVersion: String,
    policyVersion: String,
    response: String
)
object CacheEntry {
  val SchemaVersion = "er-adjudication-cache-v2"
  implicit val rw: ReadWriter[CacheEntry] = macroRW

  /**
   * `adj-<hex64>` over the input hash, the prompt version and the content hashes of its template
   * and response schema, the model version, and the policy version. Editing the template or the
   * schema text changes every key, even when the version label is not bumped.
   */
  def keyOf(
      inputHash: String,
      prompt: PromptBundle,
      modelVersion: String,
      policyVersion: String
  ): String =
    "adj-" + Hashing.digest(
      "scholarchain:er-adjudication-cache:v2",
      Vector(
        Hashing.str(inputHash),
        Hashing.str(prompt.version),
        Hashing.str(prompt.templateHash),
        Hashing.str(prompt.schemaHash),
        Hashing.str(modelVersion),
        Hashing.str(policyVersion)
      )
    )
}

/** Adjudication cache. Only schema-valid responses are stored. */
trait AdjudicationCache {
  def get(key: String): Option[CacheEntry]
  def put(e: CacheEntry): Unit
}

final class InMemoryAdjudicationCache extends AdjudicationCache {
  private val m = scala.collection.mutable.LinkedHashMap.empty[String, CacheEntry]
  def get(key: String): Option[CacheEntry] = m.get(key)
  def put(e: CacheEntry): Unit = m.update(e.cacheKey, e)
  def entries: Vector[CacheEntry] = m.values.toVector
}

/** A JSON Lines cache file: loaded at start, appended on every new entry. */
final class FileAdjudicationCache(path: Path) extends AdjudicationCache {
  private val mem = new InMemoryAdjudicationCache
  if (Files.exists(path))
    new String(Files.readAllBytes(path), StandardCharsets.UTF_8)
      .split('\n')
      .filter(_.trim.nonEmpty)
      .foreach { l =>
        // Entries of another cache format (v1 was keyed without content hashes) are skipped,
        // never reinterpreted.
        val version = scala.util.Try(ujson.read(l)("schemaVersion").str).toOption
        if (version.contains(CacheEntry.SchemaVersion)) mem.put(read[CacheEntry](l))
      }
  def get(key: String): Option[CacheEntry] = mem.get(key)
  def put(e: CacheEntry): Unit = {
    mem.put(e)
    Option(path.getParent).foreach(p => Files.createDirectories(p))
    Files.write(
      path,
      (write(e) + "\n").getBytes(StandardCharsets.UTF_8),
      StandardOpenOption.CREATE,
      StandardOpenOption.APPEND
    ): Unit
  }
}

/**
 * A prompt version with its exact template and response-schema text. The content hashes enter the
 * cache key, so a cached adjudication is never served for edited prompt or schema text.
 */
final case class PromptBundle(version: String, template: String, schema: String) {
  val templateHash: String = ContentHash.ofText(template)
  val schemaHash: String = ContentHash.ofText(schema)

  /** The prompt: the template with the request JSON and the response schema substituted. */
  def render(req: AdjudicationRequest): String =
    template.replace(
      "{{RESPONSE_SCHEMA}}",
      schema.trim
    ).replace("{{REQUEST_JSON}}", write(req, indent = 2))
}

/** The prompt template, versioned, read from this module's resources. */
object AdjudicationPrompt {
  val Version = "er-adjudication-prompt-v1"
  val TemplateResource = "/scholarchain/er/prompts/er-adjudication-prompt-v1.txt"
  val SchemaResource = "/scholarchain/er/prompts/er-adjudication-response-v1.schema.json"

  private def resource(name: String): String = {
    val in = getClass.getResourceAsStream(name)
    require(in != null, s"missing resource $name")
    try new String(in.readAllBytes(), StandardCharsets.UTF_8)
    finally in.close()
  }

  lazy val template: String = resource(TemplateResource)
  lazy val schema: String = resource(SchemaResource)
  lazy val bundle: PromptBundle = PromptBundle(Version, template, schema)

  def render(req: AdjudicationRequest): String = bundle.render(req)
}

/** Result of adjudicating one pair. */
final case class Adjudicated(
    cacheKey: String,
    inputHash: String,
    cacheHit: Boolean,
    response: Either[Vector[String], AdjudicationResponse]
)

/**
 * Runs adjudication for one request: cache lookup by (input hash, prompt version with the content
 * hashes of its template and schema, model version, policy version), otherwise one port call; the
 * response is validated in both cases (a cached entry is re-validated against the current request).
 * Only valid responses are cached.
 */
final class Adjudicator(
    port: AdjudicatorPort,
    cache: AdjudicationCache,
    prompt: PromptBundle = AdjudicationPrompt.bundle
) {
  def modelVersion: String = port.modelVersion
  def promptVersion: String = prompt.version
  def promptTemplateHash: String = prompt.templateHash
  def responseSchemaHash: String = prompt.schemaHash

  def adjudicate(req: AdjudicationRequest): Adjudicated = {
    val hash = req.inputHash
    val key = CacheEntry.keyOf(hash, prompt, port.modelVersion, req.policyVersion)
    cache.get(key) match {
      case Some(e) =>
        Adjudicated(key, hash, cacheHit = true, AdjudicationSchema.validate(e.response, req))
      case None =>
        val raw = port.complete(req, prompt.render(req))
        val validated =
          raw.left.map(_ => Vector("PORT_ERROR")).flatMap(AdjudicationSchema.validate(_, req))
        validated.foreach { _ =>
          cache.put(
            CacheEntry(
              CacheEntry.SchemaVersion,
              key,
              hash,
              prompt.version,
              prompt.templateHash,
              prompt.schemaHash,
              port.modelVersion,
              req.policyVersion,
              raw.toOption.get
            )
          )
        }
        Adjudicated(key, hash, cacheHit = false, validated)
    }
  }
}

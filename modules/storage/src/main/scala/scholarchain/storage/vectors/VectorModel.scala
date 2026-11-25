package scholarchain.storage.vectors

import java.nio.charset.StandardCharsets

import scholarchain.core.config.{S3VectorsConfig, VectorDistanceMetric}
import scholarchain.core.ids.{ChunkId, ContentHash, IdOrdering, RunId, VersionLabel}
import scholarchain.core.model.{SourceType, TimeWindow}
import scholarchain.storage.common.RejectCode
import scholarchain.storage.limits.ServiceLimits

/** S3 Vectors metadata value types used here: string, number, boolean, list of strings. */
sealed abstract class MetaValue extends Product with Serializable
object MetaValue {
  final case class Str(v: String) extends MetaValue
  final case class Num(v: Double) extends MetaValue
  final case class Bool(v: Boolean) extends MetaValue
  final case class StrList(v: Vector[String]) extends MetaValue

  def toJson(v: MetaValue): ujson.Value = v match {
    case Str(s) => ujson.Str(s)
    case Num(d) => ujson.Num(d)
    case Bool(b) => ujson.Bool(b)
    case StrList(xs) => ujson.Arr.from(xs.map(ujson.Str(_)))
  }

  def fromJson(v: ujson.Value): Option[MetaValue] = v match {
    case ujson.Str(s) => Some(Str(s))
    case ujson.Num(d) => Some(Num(d))
    case ujson.Bool(b) => Some(Bool(b))
    case ujson.Arr(xs) if xs.forall(_.strOpt.isDefined) => Some(StrList(xs.toVector.map(_.str)))
    case _ => None
  }
}

/**
 * Compact vector metadata. Filterable keys support the runtime filters (researcher, year window,
 * source dataset, topic, institution, community, document type, embedding model, run);
 * non-filterable keys carry the identity of the embedded text (its hash, its chunk ordinal and the
 * S3 reference to the full text) and versions. The text itself is never in metadata: it lives in
 * ordinary S3 at `textRef` (see [[scholarchain.storage.s3.SemanticTextStore.resolve]]).
 *
 * Required by the storage law: entity ID, window (for windowed document types), document type,
 * source datasets, model version, text hash, and run ID.
 *
 * `summaryVersion` is the version label of the text producer (Spark summary version or rag
 * rendering-template version) and, with `entityId`, `documentType`, `chunkOrdinal` and `textHash`,
 * is the input of the `core` ChunkId formula: the vector key is bound to its text by
 * [[VectorKeys.bindsText]].
 */
final case class VectorMetadata(
    entityId: String,
    documentType: String,
    window: Option[TimeWindow],
    sourceDatasets: Vector[String],
    modelVersion: String,
    textHash: String,
    runId: String,
    researcherIds: Vector[String],
    topicIds: Vector[String],
    institutionIds: Vector[String],
    communityId: Option[String],
    summaryVersion: String,
    metricVersion: String,
    textRef: String,
    chunkOrdinal: Option[Int] = None
) {

  def filterable: Map[String, MetaValue] =
    Map[String, MetaValue](
      "entityId" -> MetaValue.Str(entityId),
      "documentType" -> MetaValue.Str(documentType),
      "sourceDatasets" -> MetaValue.StrList(sourceDatasets),
      "modelVersion" -> MetaValue.Str(modelVersion),
      "runId" -> MetaValue.Str(runId)
    ) ++
      window.toVector.flatMap(w =>
        Vector(
          "windowStartYear" -> MetaValue.Num(w.startYear.toDouble),
          "windowEndYear" -> MetaValue.Num(w.endYear.toDouble)
        )
      ) ++
      Vector(
        "researcherIds" -> researcherIds,
        "topicIds" -> topicIds,
        "institutionIds" -> institutionIds
      ).collect { case (k, xs) if xs.nonEmpty => k -> MetaValue.StrList(xs) } ++
      communityId.map(c => "communityId" -> MetaValue.Str(c))

  def nonFilterable: Map[String, MetaValue] =
    Map[String, MetaValue](
      "textHash" -> MetaValue.Str(textHash),
      "textRef" -> MetaValue.Str(textRef),
      "summaryVersion" -> MetaValue.Str(summaryVersion),
      "metricVersion" -> MetaValue.Str(metricVersion)
    ) ++ chunkOrdinal.map(o => "chunkOrdinal" -> MetaValue.Num(o.toDouble))

  def wire: Map[String, MetaValue] = filterable ++ nonFilterable
}

object VectorMetadata {

  /**
   * Keys declared non-filterable on every index (S3 Vectors allows at most 10, each 1..63
   * characters). They are fixed at index creation; changing this list requires new index versions.
   */
  val NonFilterableKeys: Vector[String] =
    Vector("chunkOrdinal", "metricVersion", "summaryVersion", "textHash", "textRef")

  /** Self-imposed bounds that keep metadata compact (well under the service limits). */
  val MaxStringChars = 256
  val MaxListItems = 8

  val RequiredKeys: Vector[String] =
    Vector(
      "entityId",
      "documentType",
      "sourceDatasets",
      "modelVersion",
      "runId",
      "textHash",
      "textRef",
      "summaryVersion",
      "metricVersion"
    )

  /** Document types whose text describes one window; their metadata must carry the window. */
  val WindowedDocumentTypes: Set[String] =
    Set("researcher-profile", "community-summary", "collaboration-path")

  private val Forbidden = Set("text", "body", "content", "abstract", "profile")

  def jsonBytes(m: Map[String, MetaValue]): Int =
    ujson
      .write(ujson.Obj.from(m.toVector.sortBy(_._1)(IdOrdering).map { case (k, v) =>
        k -> MetaValue.toJson(v)
      }))
      .getBytes(StandardCharsets.UTF_8)
      .length

  /**
   * Validates wire metadata against the content rules and the service budget. Returns reject codes
   * with details; empty means valid.
   */
  def check(wire: Map[String, MetaValue]): Vector[(String, String)] = {
    val out = Vector.newBuilder[(String, String)]
    RequiredKeys.filterNot(wire.contains).foreach(k =>
      out += RejectCode.MetadataMissing -> s"$k missing"
    )
    wire.keys.filter(k => Forbidden.contains(k)).foreach(k =>
      out += RejectCode.MetadataTooLarge -> s"'$k' would put text in metadata"
    )
    wire.foreach {
      case (k, MetaValue.Str(s)) if s.length > MaxStringChars =>
        out += RejectCode.MetadataTooLarge -> s"$k is ${s.length} chars (max $MaxStringChars)"
      case (k, MetaValue.StrList(xs))
          if xs.size > MaxListItems || xs.exists(_.length > MaxStringChars) =>
        out +=
          RejectCode.MetadataTooLarge -> s"$k exceeds $MaxListItems items of $MaxStringChars chars"
      case (k, MetaValue.Num(d)) if d.isNaN || d.isInfinite =>
        out += RejectCode.MetadataMalformed -> s"$k is not finite"
      case _ => ()
    }
    val filterable = wire.filterNot { case (k, _) => NonFilterableKeys.contains(k) }
    if (jsonBytes(filterable) > ServiceLimits.S3VectorsFilterableMetadataBytes.value)
      out += RejectCode.MetadataTooLarge ->
        s"filterable metadata ${jsonBytes(filterable)} bytes > ${ServiceLimits.S3VectorsFilterableMetadataBytes.value}"
    if (jsonBytes(wire) > ServiceLimits.S3VectorsTotalMetadataBytes.value)
      out += RejectCode.MetadataTooLarge ->
        s"metadata ${jsonBytes(wire)} bytes > ${ServiceLimits.S3VectorsTotalMetadataBytes.value}"
    if (wire.size > ServiceLimits.S3VectorsMetadataKeysMax.value)
      out += RejectCode.MetadataTooLarge ->
        s"${wire.size} metadata keys > ${ServiceLimits.S3VectorsMetadataKeysMax.value}"
    out.result()
  }

  /** Strict decoding of stored metadata (query results, existing vectors). */
  def fromWire(wire: Map[String, MetaValue]): Either[Vector[(String, String)], VectorMetadata] = {
    val errs = Vector.newBuilder[(String, String)]
    def str(k: String, required: Boolean): Option[String] = wire.get(k) match {
      case Some(MetaValue.Str(s)) => Some(s)
      case Some(_) => errs += RejectCode.MetadataMalformed -> s"$k is not a string"; None
      case None => if (required) errs += RejectCode.MetadataMissing -> s"$k missing"; None
    }
    def int(k: String): Option[Int] = wire.get(k) match {
      case Some(MetaValue.Num(d)) if d == math.rint(d) && d >= 0 && d <= 9999 => Some(d.toInt)
      case Some(_) => errs += RejectCode.MetadataMalformed -> s"$k is not a year"; None
      case None => None
    }
    def ordinal(k: String): Option[Int] = wire.get(k) match {
      case Some(MetaValue.Num(d)) if d == math.rint(d) && d >= 0 && d <= 1000000 => Some(d.toInt)
      case Some(_) => errs += RejectCode.MetadataMalformed -> s"$k is not a chunk ordinal"; None
      case None => None
    }
    def list(k: String, required: Boolean): Vector[String] = wire.get(k) match {
      case Some(MetaValue.StrList(xs)) => xs
      case Some(_) =>
        errs += RejectCode.MetadataMalformed -> s"$k is not a list of strings"; Vector.empty
      case None => if (required) errs += RejectCode.MetadataMissing -> s"$k missing"; Vector.empty
    }
    val entity = str("entityId", true)
    val docType = str("documentType", true)
    val sources = list("sourceDatasets", true)
    val model = str("modelVersion", true)
    val hash = str("textHash", true)
    val run = str("runId", true)
    val summary = str("summaryVersion", true)
    val metric = str("metricVersion", true)
    val ref = str("textRef", true)
    val community = str("communityId", false)
    val ws = int("windowStartYear")
    val we = int("windowEndYear")
    val chunkOrdinal = ordinal("chunkOrdinal")
    val researchers = list("researcherIds", false)
    val topics = list("topicIds", false)
    val institutions = list("institutionIds", false)
    if (ws.isDefined != we.isDefined) errs +=
      RejectCode.MetadataMalformed -> "window start and end must be set together"
    for { s <- ws; e <- we } if (s > e) errs += RejectCode.MetadataMalformed -> "window start > end"
    hash.foreach(h =>
      if (!ContentHash.isValid(h)) errs +=
        RejectCode.MetadataMalformed -> "textHash is not sha256:<hex64>"
    )
    run.foreach(r =>
      if (!RunId.isValid(r)) errs += RejectCode.MetadataMalformed -> "runId malformed"
    )
    sources.foreach(s =>
      if (SourceType.fromWire(s).isEmpty) errs +=
        RejectCode.MetadataMalformed -> s"unknown source '$s'"
    )
    if (wire.contains("sourceDatasets") && sources.isEmpty) errs +=
      RejectCode.MetadataMissing -> "sourceDatasets is empty"
    ref.foreach(r =>
      if (!r.startsWith("s3://")) errs +=
        RejectCode.MetadataMalformed -> "textRef is not an s3:// URI"
    )
    docType.foreach(d =>
      if (WindowedDocumentTypes.contains(d) && ws.isEmpty) errs +=
        RejectCode.MetadataMissing -> s"$d needs a window"
    )
    errs ++= check(wire).filter(_._1 == RejectCode.MetadataTooLarge)
    val es = errs.result()
    if (es.nonEmpty) Left(es.distinct)
    else
      Right(
        VectorMetadata(
          entity.get,
          docType.get,
          ws.zip(we).map { case (s, e) => TimeWindow(s, e) },
          sources,
          model.get,
          hash.get,
          run.get,
          researchers,
          topics,
          institutions,
          community,
          summary.get,
          metric.get,
          ref.get,
          chunkOrdinal
        )
      )
  }
}

/** A vector to store: key = chunk ID (stable, content-derived), float32 data, metadata. */
final case class VectorRecord(key: String, data: Vector[Float], metadata: VectorMetadata) {

  /** Request bytes as budgeted by the writer: 4 per dimension plus key and metadata JSON. */
  def wireBytes: Long =
    4L * data.size + key.getBytes(StandardCharsets.UTF_8).length +
      VectorMetadata.jsonBytes(metadata.wire)
}

final case class VectorIndexSpec(
    indexName: String,
    dimension: Int,
    distance: VectorDistanceMetric,
    nonFilterableKeys: Vector[String]
)

object VectorIndexSpec {
  private val NameGrammar = "[a-z0-9][a-z0-9.-]*[a-z0-9]"

  def validName(n: String): Boolean =
    n != null && n.length >= ServiceLimits.S3VectorsNameMinLength.value &&
      n.length <= ServiceLimits.S3VectorsNameMaxLength.value && n.matches(NameGrammar)

  def validate(s: VectorIndexSpec): Either[String, Unit] =
    if (!validName(s.indexName)) Left(s"index name '${s.indexName}' violates the naming rules")
    else if (!VersionLabel.isValid(s.indexName))
      Left(s"index name '${s.indexName}' is not versioned (name-vN)")
    else if (
      s.dimension < ServiceLimits.S3VectorsDimensionMin.value ||
      s.dimension > ServiceLimits.S3VectorsDimensionMax.value
    )
      Left(
        s"dimension ${s.dimension} outside ${ServiceLimits.S3VectorsDimensionMin.value}..${ServiceLimits.S3VectorsDimensionMax.value}"
      )
    else if (s.nonFilterableKeys.size > ServiceLimits.S3VectorsNonFilterableKeysMax.value)
      Left("too many non-filterable keys")
    else Right(())
}

/**
 * The required vector indexes and the document types each one stores. Index names are versioned and
 * come from `core` S3VectorsConfig (logical name -> versioned name); the catalog requires one
 * configured index for each required base name. An index is bound to one embedding model and
 * dimension: changing either means a new index version, never an in-place rewrite.
 */
final case class VectorIndexCatalog(byDocumentType: Map[String, VectorIndexSpec]) {
  def indexFor(documentType: String): Option[VectorIndexSpec] = byDocumentType.get(documentType)
  def indexes: Vector[VectorIndexSpec] =
    byDocumentType.values.toVector.distinct.sortBy(_.indexName)(IdOrdering)
}

object VectorIndexCatalog {

  /**
   * Required base name -> document types stored in it: the Spark `semantic-summaries` types, plus
   * `paper-abstract` (one permitted abstract or abstract chunk, rag-engineer's chunking) and
   * `institution-summary` (rag-engineer's institution renderings). A document type maps to exactly
   * one index.
   */
  val Required: Vector[(String, Vector[String])] = Vector(
    "researcher-profile" -> Vector("researcher-profile"),
    "collaboration-community" -> Vector("community-summary"),
    "paper-abstract" -> Vector("work-summary", "paper-abstract"),
    "collaboration-path" -> Vector("collaboration-path"),
    "topic-institution-summary" -> Vector("topic-summary", "institution-summary")
  )

  /** Every document type the catalog stores. */
  val DocumentTypes: Vector[String] = Required.flatMap(_._2)

  def baseName(versioned: String): String = versioned.replaceAll("-v[1-9][0-9]*$", "")

  /**
   * The catalog of `core` S3VectorsConfig: every required index with the configured `dimension` and
   * `distanceMetric` (shared by all indexes, bound to the embedding model) and the fixed
   * non-filterable metadata keys.
   */
  def from(cfg: S3VectorsConfig): Either[String, VectorIndexCatalog] = {
    val configured = cfg.indexes.values.toVector
    val resolved = Required.map { case (base, types) =>
      configured.filter(n => baseName(n) == base) match {
        case Vector(one) => Right(types.map(_ ->
            VectorIndexSpec(
              one,
              cfg.dimension,
              cfg.distanceMetric,
              VectorMetadata.NonFilterableKeys
            )))
        case Vector() => Left(s"no configured index for $base")
        case many => Left(s"several configured indexes for $base: ${many.sorted.mkString(",")}")
      }
    }
    resolved.collectFirst { case Left(e) => e } match {
      case Some(e) => Left(e)
      case None =>
        val specs = resolved.collect { case Right(x) => x }.flatten
        specs.map(_._2).map(VectorIndexSpec.validate).collectFirst { case Left(e) => e } match {
          case Some(e) => Left(e)
          case None if !VectorIndexSpec.validName(cfg.vectorBucket) =>
            Left(s"vector bucket '${cfg.vectorBucket}' violates the naming rules")
          case None => Right(VectorIndexCatalog(specs.toMap))
        }
    }
  }
}

/** Metadata filter, rendered to the S3 Vectors filter JSON and evaluated by the fake. */
sealed abstract class VectorFilter extends Product with Serializable
object VectorFilter {
  final case class Eq(key: String, value: MetaValue) extends VectorFilter
  final case class In(key: String, values: Vector[String]) extends VectorFilter
  final case class Gte(key: String, value: Double) extends VectorFilter
  final case class Lte(key: String, value: Double) extends VectorFilter
  final case class Exists(key: String) extends VectorFilter
  final case class And(filters: Vector[VectorFilter]) extends VectorFilter
  final case class Or(filters: Vector[VectorFilter]) extends VectorFilter

  def toJson(f: VectorFilter): ujson.Value = f match {
    case Eq(k, v) => ujson.Obj(k -> ujson.Obj("$eq" -> MetaValue.toJson(v)))
    case In(k, vs) => ujson.Obj(k -> ujson.Obj("$in" -> ujson.Arr.from(vs.map(ujson.Str(_)))))
    case Gte(k, v) => ujson.Obj(k -> ujson.Obj("$gte" -> v))
    case Lte(k, v) => ujson.Obj(k -> ujson.Obj("$lte" -> v))
    case Exists(k) => ujson.Obj(k -> ujson.Obj("$exists" -> true))
    case And(fs) => ujson.Obj("$and" -> ujson.Arr.from(fs.map(toJson)))
    case Or(fs) => ujson.Obj("$or" -> ujson.Arr.from(fs.map(toJson)))
  }

  /**
   * Evaluation as used by the fake. A scalar condition on a list-valued key matches when any
   * element matches (S3 Vectors array semantics as documented for `$eq`/`$in`; unverified in this
   * session, see the report).
   */
  def matches(f: VectorFilter, m: Map[String, MetaValue]): Boolean = {
    def strings(k: String): Vector[String] = m.get(k) match {
      case Some(MetaValue.Str(s)) => Vector(s)
      case Some(MetaValue.StrList(xs)) => xs
      case _ => Vector.empty
    }
    f match {
      case Eq(k, MetaValue.Str(s)) => strings(k).contains(s)
      case Eq(k, v) => m.get(k).contains(v)
      case In(k, vs) => strings(k).exists(vs.contains)
      case Gte(k, v) => m.get(k).exists { case MetaValue.Num(d) => d >= v; case _ => false }
      case Lte(k, v) => m.get(k).exists { case MetaValue.Num(d) => d <= v; case _ => false }
      case Exists(k) => m.contains(k)
      case And(fs) => fs.forall(matches(_, m))
      case Or(fs) => fs.exists(matches(_, m))
    }
  }
}

sealed abstract class WindowMatch extends Product with Serializable
object WindowMatch {
  case object Exact extends WindowMatch
  case object Within extends WindowMatch
  case object Overlapping extends WindowMatch
}

/**
 * Typed retrieval filters; only these can be expressed, each on a filterable key.
 *
 * `modelVersion` restricts hits to vectors embedded with exactly that embedding model version label
 * (equality on the filterable `modelVersion` metadata key). Runtime readers set it to the model
 * that embedded the query, so a query vector is never compared with vectors of another model.
 */
final case class VectorQueryFilters(
    researcherId: Option[String],
    window: Option[(TimeWindow, WindowMatch)],
    sourceDatasets: Vector[String],
    topicIds: Vector[String],
    institutionIds: Vector[String],
    communityId: Option[String],
    documentTypes: Vector[String],
    runId: Option[String],
    modelVersion: Option[String] = None
) {
  def toFilter: Option[VectorFilter] = {
    import VectorFilter.*
    val parts = Vector.newBuilder[VectorFilter]
    researcherId.foreach(r =>
      parts += Or(Vector(Eq("entityId", MetaValue.Str(r)), Eq("researcherIds", MetaValue.Str(r))))
    )
    window.foreach {
      case (w, WindowMatch.Exact) =>
        parts += Eq("windowStartYear", MetaValue.Num(w.startYear.toDouble))
        parts += Eq("windowEndYear", MetaValue.Num(w.endYear.toDouble))
      case (w, WindowMatch.Within) =>
        parts += Gte("windowStartYear", w.startYear.toDouble)
        parts += Lte("windowEndYear", w.endYear.toDouble)
      case (w, WindowMatch.Overlapping) =>
        parts += Lte("windowStartYear", w.endYear.toDouble)
        parts += Gte("windowEndYear", w.startYear.toDouble)
    }
    if (sourceDatasets.nonEmpty) parts += In("sourceDatasets", sourceDatasets)
    if (topicIds.nonEmpty) parts += In("topicIds", topicIds)
    if (institutionIds.nonEmpty) parts += In("institutionIds", institutionIds)
    communityId.foreach(c => parts += Eq("communityId", MetaValue.Str(c)))
    if (documentTypes.nonEmpty) parts += In("documentType", documentTypes)
    runId.foreach(r => parts += Eq("runId", MetaValue.Str(r)))
    modelVersion.foreach(m => parts += Eq("modelVersion", MetaValue.Str(m)))
    parts.result() match {
      case Vector() => None
      case Vector(one) => Some(one)
      case many => Some(And(many))
    }
  }
}

object VectorQueryFilters {
  val none: VectorQueryFilters = VectorQueryFilters(
    None,
    None,
    Vector.empty,
    Vector.empty,
    Vector.empty,
    None,
    Vector.empty,
    None
  )
}

/**
 * Vector key rules. The key is the `core` chunk ID, within the service key length, and it is bound
 * to exactly one text: `ChunkId.of(entityId, summaryVersion, documentType, chunkOrdinal, textHash)`
 * recomputed from the vector's own metadata must equal the key. A record whose key does not hash
 * its text is refused (KEY_TEXT_MISMATCH), so one key can never name two texts; the embedding model
 * is bound per index (see [[scholarchain.storage.embedding.VectorIndexBinder]]) and per stored
 * vector (the writer's existing-key check).
 */
object VectorKeys {
  def validate(key: String): Either[String, Unit] =
    if (!ChunkId.isValid(key)) Left(s"vector key '$key' is not a chunk ID")
    else if (key.length > ServiceLimits.S3VectorsKeyMaxLength.value) Left("vector key too long")
    else Right(())

  /** The chunk ID the metadata's text identity yields. */
  def expectedKey(m: VectorMetadata): Either[String, String] =
    ChunkId.of(m.entityId, m.summaryVersion, m.documentType, m.chunkOrdinal, m.textHash)

  /** Right when `key` is the chunk ID of the metadata's text. */
  def bindsText(key: String, m: VectorMetadata): Either[String, Unit] =
    expectedKey(m) match {
      case Right(k) if k == key => Right(())
      case Right(k) => Left(s"vector key $key does not hash its text (expected $k)")
      case Left(e) => Left(s"vector key $key: text identity is malformed ($e)")
    }
}

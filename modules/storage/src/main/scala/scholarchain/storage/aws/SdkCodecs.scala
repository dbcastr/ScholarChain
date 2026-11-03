package scholarchain.storage.aws

import java.util.Base64

import scala.jdk.CollectionConverters.*

import scholarchain.core.ids.ContentHash
import scholarchain.storage.dynamodb.AttrValue
import scholarchain.storage.dynamodb.Item.Item
import scholarchain.storage.vectors.MetaValue
import software.amazon.awssdk.core.SdkNumber
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.services.dynamodb.model.AttributeValue

/**
 * Pure conversions between the SDK-free storage values and AWS SDK types. Every decoder is strict:
 * an SDK value the storage model does not represent is an error, never a silent default.
 */
object SdkCodecs {

  // ---- DynamoDB AttributeValue ----------------------------------------------------------------

  def toAttribute(v: AttrValue): AttributeValue = v match {
    case AttrValue.S(s) => AttributeValue.fromS(s)
    case AttrValue.N(n) => AttributeValue.fromN(n)
    case AttrValue.Bool(b) => AttributeValue.fromBool(java.lang.Boolean.valueOf(b))
    case AttrValue.L(vs) => AttributeValue.fromL(vs.map(toAttribute).asJava)
    case AttrValue.M(m) => AttributeValue.fromM(m.map { case (k, x) => k -> toAttribute(x) }.asJava)
    case AttrValue.SS(ss) => AttributeValue.fromSs(ss.toVector.sorted.asJava)
  }

  def toItem(item: Item): java.util.Map[String, AttributeValue] =
    item.map { case (k, v) => k -> toAttribute(v) }.asJava

  def fromAttribute(a: AttributeValue): Either[String, AttrValue] =
    if (a == null) Left("null attribute value")
    else if (a.s() != null) Right(AttrValue.S(a.s()))
    else if (a.n() != null) Right(AttrValue.N(a.n()))
    else if (a.bool() != null) Right(AttrValue.Bool(a.bool().booleanValue()))
    else if (a.hasSs()) Right(AttrValue.SS(a.ss().asScala.toSet))
    else if (a.hasL()) sequence(a.l().asScala.toVector.map(fromAttribute)).map(AttrValue.L(_))
    else if (a.hasM())
      sequence(a.m().asScala.toVector.map { case (k, x) => fromAttribute(x).map(k -> _) }).map(kv =>
        AttrValue.M(kv.toMap)
      )
    else Left(s"unsupported DynamoDB attribute type ${a.`type`()}")

  def fromItem(m: java.util.Map[String, AttributeValue]): Either[String, Item] =
    if (m == null) Right(Map.empty)
    else
      sequence(m.asScala.toVector.map { case (k, v) =>
        fromAttribute(v).left.map(e => s"$k: $e").map(k -> _)
      }).map(_.toMap)

  // ---- Document (S3 Vectors metadata and filters, Neptune results) ------------------------------

  def toDocument(v: ujson.Value): Document = v match {
    case ujson.Str(s) => Document.fromString(s)
    case ujson.Num(d) =>
      if (d == math.rint(d) && math.abs(d) < 9.007199254740992e15) Document.fromNumber(d.toLong)
      else Document.fromNumber(d)
    case ujson.Bool(b) => Document.fromBoolean(b)
    case ujson.Null => Document.fromNull()
    case ujson.Arr(xs) => Document.fromList(xs.map(toDocument).toVector.asJava)
    case ujson.Obj(kv) =>
      Document.fromMap(kv.toVector.map { case (k, x) => k -> toDocument(x) }.toMap.asJava)
  }

  private def number(n: SdkNumber): ujson.Value = {
    val bd = n.bigDecimalValue()
    val d = bd.doubleValue()
    if (d.isNaN || d.isInfinite) throw new IllegalArgumentException("non-finite number")
    ujson.Num(d)
  }

  def fromDocument(d: Document): Either[String, ujson.Value] =
    try Right(unsafeFromDocument(d))
    catch {
      case scala.util.control.NonFatal(e) =>
        Left(s"unreadable document: ${e.getClass.getSimpleName}")
    }

  private def unsafeFromDocument(d: Document): ujson.Value =
    if (d == null || d.isNull) ujson.Null
    else if (d.isString) ujson.Str(d.asString())
    else if (d.isBoolean) ujson.Bool(d.asBoolean())
    else if (d.isNumber) number(d.asNumber())
    else if (d.isList) ujson.Arr.from(d.asList().asScala.map(unsafeFromDocument))
    else if (d.isMap)
      ujson.Obj.from(d.asMap().asScala.toVector.sortBy(_._1).map { case (k, x) =>
        k -> unsafeFromDocument(x)
      })
    else throw new IllegalArgumentException("unknown document kind")

  def metadataDocument(m: Map[String, MetaValue]): Document =
    toDocument(ujson.Obj.from(m.toVector.sortBy(_._1).map { case (k, v) =>
      k -> MetaValue.toJson(v)
    }))

  /** Strict: every metadata value must be a string, finite number, boolean or list of strings. */
  def metadataFromDocument(d: Document): Either[String, Map[String, MetaValue]] =
    if (d == null || d.isNull) Right(Map.empty)
    else
      fromDocument(d).flatMap {
        case ujson.Obj(kv) =>
          sequence(kv.toVector.map { case (k, v) =>
            MetaValue.fromJson(v).toRight(s"metadata key $k has an unsupported value").map(k -> _)
          }).map(_.toMap)
        case _ => Left("vector metadata is not an object")
      }

  // ---- S3 checksums -----------------------------------------------------------------------------

  /**
   * The base64 SHA-256 S3 expects in `x-amz-checksum-sha256`, from a `sha256:<hex64>` content hash,
   * so S3 itself verifies the uploaded bytes against the hash recorded in the metadata.
   */
  def s3ChecksumSha256(contentHash: String): Either[String, String] =
    if (!ContentHash.isValid(contentHash)) Left("content hash is not sha256:<hex64>")
    else {
      val hex = contentHash.stripPrefix("sha256:")
      val bytes = hex.grouped(2).map(h => Integer.parseInt(h, 16).toByte).toArray
      Right(Base64.getEncoder.encodeToString(bytes))
    }

  def sequence[A](xs: Vector[Either[String, A]]): Either[String, Vector[A]] =
    xs.collectFirst { case Left(e) => e }.toLeft(xs.collect { case Right(a) => a })
}

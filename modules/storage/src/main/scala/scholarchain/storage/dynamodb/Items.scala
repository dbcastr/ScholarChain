package scholarchain.storage.dynamodb

import java.nio.charset.StandardCharsets

/**
 * SDK-free DynamoDB attribute values. An SDK adapter converts these one-to-one to
 * `software.amazon.awssdk.services.dynamodb.model.AttributeValue`.
 */
sealed abstract class AttrValue extends Product with Serializable
object AttrValue {
  final case class S(value: String) extends AttrValue
  final case class N(value: String) extends AttrValue
  final case class Bool(value: Boolean) extends AttrValue
  final case class L(values: Vector[AttrValue]) extends AttrValue
  final case class M(values: Map[String, AttrValue]) extends AttrValue
  final case class SS(values: Set[String]) extends AttrValue

  def n(v: Long): N = N(v.toString)
  def n(v: Int): N = N(v.toString)

  /** A finite double as a DynamoDB number (no NaN or Infinity, which DynamoDB rejects). */
  def num(v: Double): Either[String, N] =
    if (v.isNaN || v.isInfinite) Left(s"$v is not a finite number")
    else Right(N(java.math.BigDecimal.valueOf(v).toPlainString))
}

object Item {
  type Item = Map[String, AttrValue]

  def str(item: Item, name: String): Option[String] = item.get(name).collect {
    case AttrValue.S(v) => v
  }

  def long(item: Item, name: String): Option[Long] = item.get(name).collect {
    case AttrValue.N(v) if v.matches("-?[0-9]+") => v.toLong
  }

  private def utf8(s: String): Long = s.getBytes(StandardCharsets.UTF_8).length.toLong

  /**
   * Item size as DynamoDB counts it for the 400 KB limit: for each attribute, the UTF-8 length of
   * its name plus the size of its value. Strings: UTF-8 length. Numbers: about one byte per two
   * significant digits plus one. Booleans: 1. Lists and maps: 3 bytes plus 1 per element plus the
   * elements (map keys counted like names). String sets: the sum of their strings. The number rule
   * is DynamoDB's documented approximation; this computation rounds it up, so it never
   * under-estimates.
   */
  def sizeOf(item: Item): Long =
    item.iterator.map { case (k, v) => utf8(k) + valueSize(v) }.sum

  def valueSize(v: AttrValue): Long = v match {
    case AttrValue.S(s) => utf8(s)
    case AttrValue.N(n) =>
      val digits = n.count(_.isDigit).max(1)
      (digits + 1) / 2 + 1L
    case AttrValue.Bool(_) => 1L
    case AttrValue.L(vs) => 3L + vs.size + vs.iterator.map(valueSize).sum
    case AttrValue.M(m) =>
      3L + m.size + m.iterator.map { case (k, x) => utf8(k) + valueSize(x) }.sum
    case AttrValue.SS(ss) => ss.iterator.map(utf8).sum
  }

  /** UTF-8 byte length of a key attribute value, for the key length limits. */
  def keyBytes(v: AttrValue): Long = v match {
    case AttrValue.S(s) => utf8(s)
    case other => valueSize(other)
  }
}

/**
 * Write conditions. Each renders to a DynamoDB condition expression with placeholder names and
 * values; nothing from a record is ever spliced into the expression text.
 */
sealed abstract class WriteCondition extends Product with Serializable {
  def expression: String
  def names: Map[String, String]
  def values: Map[String, AttrValue]
}

object WriteCondition {

  /** Put only if no item with this primary key exists (`attribute_not_exists(#pk)`). */
  final case class NotExists(partitionKey: String) extends WriteCondition {
    def expression: String = "attribute_not_exists(#pk)"
    def names: Map[String, String] = Map("#pk" -> partitionKey)
    def values: Map[String, AttrValue] = Map.empty
  }

  /** Optimistic concurrency: replace only if the stored `attr` equals `expected`. */
  final case class VersionEquals(attr: String, expected: Long) extends WriteCondition {
    def expression: String = "#v = :expected"
    def names: Map[String, String] = Map("#v" -> attr)
    def values: Map[String, AttrValue] = Map(":expected" -> AttrValue.n(expected))
  }
}

/** Key condition of a Query: partition key equality plus an optional sort-key prefix. */
final case class KeyCondition(
    partitionKey: String,
    partitionValue: AttrValue,
    sortKey: Option[String],
    sortPrefix: Option[String]
) {
  def expression: String =
    (sortKey, sortPrefix) match {
      case (Some(_), Some(_)) => "#pk = :pk AND begins_with(#sk, :skp)"
      case _ => "#pk = :pk"
    }
}

final case class QueryPage(items: Vector[Item.Item], lastEvaluatedKey: Option[Item.Item])

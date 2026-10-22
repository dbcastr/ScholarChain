package scholarchain.core.ids

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Byte-exact hashing primitives shared by Hadoop (Scala 3), Spark (Scala 2.12), and the runtime.
 *
 * Preimage encoding (frozen by known-answer tests in HashingContractSuite):
 *   - Each field is a string. Its UTF-8 bytes are written as `<decimal byte length>:<bytes>`. There
 *     is no separator between fields: the length prefix makes the encoding unambiguous for any
 *     field content, including empty strings and strings containing ':'.
 *   - The first field is always a versioned domain tag (for example
 *     `scholarchain:coauthor-edge:v1`), so two formulas can never produce the same preimage.
 *   - A sequence field is written as one field holding its decimal element count, followed by one
 *     field per element. An optional field is a sequence of zero or one elements.
 *   - Integers are written in decimal ASCII without leading zeros or a plus sign ('-' for
 *     negatives).
 * Digest: SHA-256 over the preimage bytes, rendered as 64 lowercase hexadecimal characters.
 */
object Hashing {

  /** One preimage field. Build them with the helpers below. */
  sealed abstract class Field
  object Field {
    final case class Str(value: String) extends Field
    final case class Many(values: Vector[String]) extends Field
  }

  def str(value: String): Field = Field.Str(value)
  def int(value: Long): Field = Field.Str(value.toString)
  def seq(values: Vector[String]): Field = Field.Many(values)
  def opt(value: Option[String]): Field = Field.Many(value.toVector)

  /** The exact preimage bytes for a domain tag and fields. */
  def preimage(domainTag: String, fields: Vector[Field]): Array[Byte] = {
    val out = new java.io.ByteArrayOutputStream()
    def writeOne(s: String): Unit = {
      val bytes = s.getBytes(StandardCharsets.UTF_8)
      out.write(bytes.length.toString.getBytes(StandardCharsets.US_ASCII))
      out.write(':'.toInt)
      out.write(bytes)
    }
    writeOne(domainTag)
    fields.foreach {
      case Field.Str(v) => writeOne(v)
      case Field.Many(vs) =>
        writeOne(vs.size.toString)
        vs.foreach(writeOne)
    }
    out.toByteArray
  }

  /** SHA-256 of the given bytes as 64 lowercase hex characters. */
  def sha256Hex(bytes: Array[Byte]): String = {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val sb = new StringBuilder(64)
    digest.foreach { b =>
      sb.append(HexDigits.charAt((b >> 4) & 0x0f))
      sb.append(HexDigits.charAt(b & 0x0f))
    }
    sb.toString
  }

  /** SHA-256 hex of the canonical preimage. */
  def digest(domainTag: String, fields: Vector[Field]): String =
    sha256Hex(preimage(domainTag, fields))

  private val HexDigits = "0123456789abcdef"

  /** True when `s` is exactly 64 lowercase hex characters. */
  def isHex64(s: String): Boolean =
    s != null && s.length == 64 && s.forall(c => (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))
}

/**
 * Content hashes: `sha256:<64 lowercase hex>` over the UTF-8 bytes of the exact text (no
 * normalization, no trailing newline added).
 */
object ContentHash {
  val Prefix = "sha256:"

  def ofText(text: String): String = Prefix +
    Hashing.sha256Hex(text.getBytes(StandardCharsets.UTF_8))

  def ofBytes(bytes: Array[Byte]): String = Prefix + Hashing.sha256Hex(bytes)

  def isValid(s: String): Boolean =
    s != null && s.startsWith(Prefix) && Hashing.isHex64(s.substring(Prefix.length))
}

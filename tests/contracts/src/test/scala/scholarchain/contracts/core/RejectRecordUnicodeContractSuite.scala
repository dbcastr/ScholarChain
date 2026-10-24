package scholarchain.contracts.core

import java.nio.charset.StandardCharsets

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{RejectRecord, RejectViolation, SourceType}

/**
 * Serialization fidelity of the core RejectRecord contract for text that is not valid Unicode
 * (owner: test-engineer; contract owner: domain-engineer).
 *
 * Every producer persists contract JSON as UTF-8 (Hadoop `Text`, S3 objects, DynamoDB strings). A
 * record that `CoreJson.encode` accepts must therefore survive a UTF-8 byte round trip and decode
 * to an equal value. A Java string holding an unpaired UTF-16 surrogate is not a Unicode string and
 * has no UTF-8 encoding: either the validator rejects it (as core's identifier normalizers already
 * do) or the encoder must write it losslessly (for example as a JSON `\\uXXXX` escape). Silently
 * accepting it and then losing it on write is the failure mode under test.
 */
class RejectRecordUnicodeContractSuite extends munit.FunSuite {

  private val base = RejectRecord(
    RejectRecord.SchemaVersion,
    "normalize",
    SourceType.Dblp,
    "2026-10-03",
    "dblp/dblp.xml",
    "byte:0",
    Some("journals/adv/U1"),
    "MALFORMED_XML",
    Vector(RejectViolation("title", "MALFORMED_XML", "bad markup")),
    false,
    "<article key=\"journals/adv/U1\">",
    31L,
    "sha256:" + "a" * 64,
    "run-" + "c" * 64,
    "hadoop.dblp-normalize",
    "dblp-normalize-v1"
  )

  /** ASCII-only rendering for failure messages (a lone surrogate is not printable). */
  private def esc(s: String): String =
    s.flatMap(c => if (c >= 32 && c < 127) c.toString else f"\\u${c.toInt}%04x")

  /**
   * None when the record is either refused by `encode` or written losslessly through UTF-8;
   * otherwise a description of what was lost.
   */
  private def lossOnWrite(r: RejectRecord): Option[String] =
    CoreJson.encode(r) match {
      case Left(_) => None
      case Right(json) =>
        val onDisk = new String(json.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
        CoreJson.decode[RejectRecord](onDisk) match {
          case Right(back) if back == r => None
          case Right(back) =>
            Some(
              s"accepted by encode, changed by a UTF-8 write: rawExcerpt ${esc(r.rawExcerpt)} -> " +
                s"${esc(back.rawExcerpt)}, messages ${r.violations.map(v => esc(v.message))} -> " +
                s"${back.violations.map(v => esc(v.message))}"
            )
          case Left(e) => Some(s"accepted by encode, undecodable after a UTF-8 write: $e")
        }
    }

  test("control: a record with paired surrogates (emoji) round-trips through UTF-8") {
    val r = base.copy(rawExcerpt = "<title>🤖 robots</title>")
    assert(CoreJson.encode(r).isRight)
    assertEquals(lossOnWrite(r), None)
  }

  test("an unpaired surrogate in rawExcerpt is refused or written losslessly, never lost") {
    val cases = Vector(
      "lone high surrogate at the end" -> base.copy(rawExcerpt = "<title>cut \ud83e"),
      "lone low surrogate at the start" -> base.copy(rawExcerpt = "\udd16 tail"),
      "reversed pair" -> base.copy(rawExcerpt = "x\udd16\ud83ey")
    )
    val lost = cases.flatMap { case (label, r) => lossOnWrite(r).map(m => s"$label: $m") }
    assertEquals(lost, Vector.empty[String])
  }

  test("an unpaired surrogate in a violation message is refused or written losslessly") {
    val r =
      base.copy(violations = Vector(RejectViolation("title", "MALFORMED_XML", "quote '\ud83e'")))
    assertEquals(lossOnWrite(r).toVector, Vector.empty[String])
  }
}

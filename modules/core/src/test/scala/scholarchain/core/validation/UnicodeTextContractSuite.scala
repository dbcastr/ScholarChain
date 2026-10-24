package scholarchain.core.validation

import java.nio.charset.StandardCharsets

import scholarchain.core.Fixtures.*
import scholarchain.core.ids.UnicodeText
import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.model.*
import scholarchain.core.validation.ViolationCode.*
import upickle.default.{Reader, Writer}

/**
 * Contract: every string at any depth of every core record (fields, options, collection elements,
 * map keys and values, nested records) must be well-formed Unicode, i.e. contain no unpaired UTF-16
 * surrogate. UTF-8 cannot represent an unpaired surrogate (Java writes `?`), so such a record would
 * not survive the UTF-8 write every producer performs. Validation rejects it with
 * MALFORMED_UNICODE, short-circuiting the record-specific checks; `CoreJson.encode` therefore
 * refuses it and `CoreJson.decode` rejects a `\\uD83E`-style JSON escape that decodes to one.
 */
class UnicodeTextContractSuite extends munit.FunSuite {

  private val HighAtEnd = "<title>cut \ud83e"
  private val LowAtStart = "\udd16 tail"
  private val Reversed = "x\udd16\ud83ey"
  private val PairedEmoji = "<title>🤖 robots</title>" // U+1F916

  private def violations[A](a: A)(implicit v: Validator[A]): Vector[(String, String)] =
    v.validate(a).map(x => x.path -> x.code)

  private def roundTripsThroughUtf8[A: Reader: Writer: Validator](a: A): Boolean =
    CoreJson.encode(a) match {
      case Left(_) => false
      case Right(json) =>
        val onDisk = new String(json.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
        CoreJson.decode[A](onDisk) == Right(a)
    }

  // ---- shared helper ---------------------------------------------------------------------------

  test("UnicodeText: unpaired surrogates are found at their UTF-16 index; pairs are well-formed") {
    assertEquals(UnicodeText.firstUnpairedSurrogate(""), -1)
    assertEquals(UnicodeText.firstUnpairedSurrogate("plain ASCII"), -1)
    assertEquals(UnicodeText.firstUnpairedSurrogate("Tomasz Qüellen"), -1)
    assertEquals(UnicodeText.firstUnpairedSurrogate(PairedEmoji), -1)
    assertEquals(UnicodeText.firstUnpairedSurrogate(HighAtEnd), 11)
    assertEquals(UnicodeText.firstUnpairedSurrogate(LowAtStart), 0)
    assertEquals(UnicodeText.firstUnpairedSurrogate(Reversed), 1)
    assertEquals(UnicodeText.firstUnpairedSurrogate("\ud83e🤖"), 0)
    assert(UnicodeText.isWellFormed(PairedEmoji))
    assert(!UnicodeText.isWellFormed(Reversed))
  }

  // ---- RejectRecord (the reported defect) ------------------------------------------------------

  test("RejectRecord: an unpaired surrogate in rawExcerpt is MALFORMED_UNICODE and not encoded") {
    Vector(HighAtEnd, LowAtStart, Reversed).foreach { bad =>
      val r = Reject.copy(rawExcerpt = bad)
      assertEquals(violations(r), Vector("RejectRecord.10" -> MalformedUnicode))
      assert(CoreJson.encode(r).isLeft, s"encode accepted ${bad.length}-unit malformed excerpt")
    }
  }

  test("RejectRecord: unpaired surrogates in violation path, code, or message are rejected") {
    val bad = RejectViolation("author", "NO_AUTHORS", "quote '\ud83e'")
    assertEquals(
      violations(Reject.copy(violations = Vector(bad))),
      Vector("RejectRecord.8[0].2" -> MalformedUnicode)
    )
    assertEquals(
      violations(Reject.copy(violations = Vector(bad.copy(path = "a\udd16", message = "ok")))),
      Vector("RejectRecord.8[0].0" -> MalformedUnicode)
    )
  }

  test("RejectRecord: every other free-text field is covered (stage, inputFile, sourceRecordId)") {
    assertEquals(
      violations(Reject.copy(stage = "norm\ud83e")),
      Vector("RejectRecord.1" -> MalformedUnicode)
    )
    assertEquals(
      violations(Reject.copy(inputFile = "dblp/\udd16.xml")),
      Vector("RejectRecord.4" -> MalformedUnicode)
    )
    assertEquals(
      violations(Reject.copy(sourceRecordId = Some("journals/\ud83e"))),
      Vector("RejectRecord.6" -> MalformedUnicode)
    )
    assertEquals(
      violations(Reject.copy(producer = "p\ud83e", rawExcerpt = LowAtStart)),
      Vector("RejectRecord.10" -> MalformedUnicode, "RejectRecord.14" -> MalformedUnicode)
    )
  }

  test("RejectRecord: the violation message never quotes the malformed text") {
    val vs = Validator.validate(Reject.copy(rawExcerpt = HighAtEnd))
    assertEquals(
      vs.map(_.message),
      Vector("unpaired UTF-16 surrogate at index 11; text must be well-formed Unicode")
    )
    assert(vs.forall(v => UnicodeText.isWellFormed(v.message) && UnicodeText.isWellFormed(v.path)))
  }

  test("RejectRecord: paired surrogates (emoji) are valid and survive a UTF-8 round trip") {
    val r = Reject.copy(
      rawExcerpt = PairedEmoji,
      violations = Vector(RejectViolation("title", "MALFORMED_XML", "saw 🤖"))
    )
    assertEquals(violations(r), Vector.empty)
    assert(roundTripsThroughUtf8(r))
  }

  test("decode: a JSON \\uXXXX escape for a lone surrogate is rejected, not accepted") {
    val json = CoreJson.writeUnchecked(Reject).replace(
      "\"rawExcerpt\":\"<article",
      "\"rawExcerpt\":\"\\ud83e<article"
    )
    assert(json.contains("\\ud83e"), "fixture JSON shape changed")
    CoreJson.decode[RejectRecord](json) match {
      case Left(CodecError.Invalid(vs)) =>
        assertEquals(vs.map(v => v.path -> v.code), Vector("RejectRecord.10" -> MalformedUnicode))
      case other => fail(s"expected MALFORMED_UNICODE, got $other")
    }
  }

  // ---- the rule is record-wide, not RejectRecord-specific --------------------------------------

  test("other core records: titles, names, abstracts, claim text, nested records, and maps") {
    assertEquals(
      violations(Work.copy(title = HighAtEnd)),
      Vector("WorkRecord.5" -> MalformedUnicode)
    )
    assertEquals(
      violations(Work.copy(authors = Vector(Mention1.copy(rawName = LowAtStart)))),
      Vector("WorkRecord.14[0].6" -> MalformedUnicode)
    )
    assertEquals(
      violations(Mention1.copy(rawAffiliations = Vector("ok", Reversed))),
      Vector("AuthorMention.10[1]" -> MalformedUnicode)
    )
    assertEquals(
      violations(Researcher.copy(displayName = HighAtEnd)),
      Vector("CanonicalResearcher.2" -> MalformedUnicode)
    )
    assertEquals(
      violations(VenueRecord.copy(name = LowAtStart)),
      Vector("Venue.2" -> MalformedUnicode)
    )
    assertEquals(
      violations(Abstract.copy(text = HighAtEnd)),
      Vector("WorkAbstract.4" -> MalformedUnicode)
    )
    assertEquals(
      violations(Claim.copy(text = Reversed)),
      Vector("AnswerClaim.1" -> MalformedUnicode)
    )
    assertEquals(
      violations(Answer.copy(claims = Vector(Claim.copy(text = Reversed)))).map(_._2),
      Vector(MalformedUnicode)
    )
    assertEquals(
      violations(Manifest.copy(parameters = Manifest.parameters + ("k\ud83e" -> "v"))).map(_._2),
      Vector(MalformedUnicode)
    )
    assertEquals(
      violations(Manifest.copy(parameters = Manifest.parameters + ("k" -> "v\udd16"))).map(_._2),
      Vector(MalformedUnicode)
    )
  }

  test("every valid fixture survives a UTF-8 round trip unchanged") {
    assert(roundTripsThroughUtf8(Work))
    assert(roundTripsThroughUtf8(Mention1))
    assert(roundTripsThroughUtf8(Mention2))
    assert(roundTripsThroughUtf8(Researcher))
    assert(roundTripsThroughUtf8(Abstract))
    assert(roundTripsThroughUtf8(Reject))
    assert(roundTripsThroughUtf8(Answer))
    assert(roundTripsThroughUtf8(Manifest))
    assert(roundTripsThroughUtf8(OrcidProfile))
    assert(roundTripsThroughUtf8(Citation))
    assert(roundTripsThroughUtf8(IdGroup))
    assert(roundTripsThroughUtf8(ResearcherCandidate))
  }
}

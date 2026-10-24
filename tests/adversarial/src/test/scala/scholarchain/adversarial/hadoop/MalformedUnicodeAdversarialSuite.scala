package scholarchain.adversarial.hadoop

import java.nio.charset.StandardCharsets

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{RejectViolation, SourceType}
import scholarchain.hadoop.sources.{
  CrossrefNormalizer,
  Emission,
  NormalizeResult,
  OpenAlexNormalizer,
  OpenCitationsNormalizer,
  OrcidNormalizer
}

/**
 * Unpaired UTF-16 surrogates against core's MALFORMED_UNICODE rule (domain round 2) and the Hadoop
 * reject path (hadoop round 4, `SourceInput.reject`).
 *
 * JSON can carry a lone surrogate as an escape (`"\ud83e"`), which a JSON parser turns into an
 * unpaired UTF-16 unit. Core refuses to encode any record holding one, and UTF-8 cannot carry one.
 * The Hadoop stage must therefore never emit such a string: an accepted record with one must become
 * a reject, and every reject must itself be well-formed and round-trip byte-exact through UTF-8. A
 * source record ID is never repaired; it is withheld.
 */
class MalformedUnicodeAdversarialSuite extends munit.FunSuite {

  private val O = SourceType.OpenAlex
  private val C = SourceType.Crossref
  private val N = SourceType.OpenCitations

  /** Lone high, lone low, a reversed pair, and a high at the very end. */
  private val Poisons = Vector("\ud83e", "\udd16", "x\udd16\ud83ey", "tail \ud83e")

  /** Every emission must be a valid core record that survives UTF-8 byte-exactly. */
  private def assertAllEmissionsEncode(label: String, r: NormalizeResult): Unit = {
    def check[A](a: A, json: Either[Any, String]): Unit = json match {
      case Left(e) => fail(esc(s"$label: emitted record is not a valid core record: $e\n$a"))
      case Right(s) =>
        val back = new String(s.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
        if (back != s) fail(esc(s"$label: emitted JSON does not survive UTF-8: $s"))
        if (hasUnpairedSurrogate(s)) fail(esc(s"$label: unpaired surrogate in output: $s"))
    }
    r.emissions.foreach {
      case Emission.Work(x) => check(x, CoreJson.encode(x))
      case Emission.VenueRec(x, _) => check(x, CoreJson.encode(x))
      case Emission.InstitutionRec(x, _) => check(x, CoreJson.encode(x))
      case Emission.TopicRec(x, _) => check(x, CoreJson.encode(x))
      case Emission.Profile(x) => check(x, CoreJson.encode(x))
      case Emission.Citation(x) => check(x, CoreJson.encode(x))
      case Emission.Abstract(x) => check(x, CoreJson.encode(x))
      case Emission.Reject(x) => check(x, CoreJson.encode(x))
    }
    validRejects(r)
    ()
  }

  /** The JSON paths of every string leaf and every object key of `v`. */
  private def stringSites(v: ujson.Value, at: Vector[Any] = Vector.empty): Vector[Vector[Any]] =
    v match {
      case ujson.Str(_) => Vector(at)
      case ujson.Obj(m) => m.toVector.flatMap { case (k, x) => stringSites(x, at :+ k) }
      case ujson.Arr(xs) => xs.toVector.zipWithIndex.flatMap { case (x, i) =>
          stringSites(x, at :+ i)
        }
      case _ => Vector.empty
    }

  private def keySites(v: ujson.Value, at: Vector[Any] = Vector.empty): Vector[Vector[Any]] =
    v match {
      case ujson.Obj(m) =>
        m.toVector.flatMap { case (k, x) => (at :+ k) +: keySites(x, at :+ k) }
      case ujson.Arr(xs) => xs.toVector.zipWithIndex.flatMap { case (x, i) => keySites(x, at :+ i) }
      case _ => Vector.empty
    }

  private def at(v: ujson.Value, p: Vector[Any]): ujson.Value = p.foldLeft(v) {
    case (x, k: String) => x(k)
    case (x, i: Int) => x(i)
    case (x, _) => x
  }

  /** `base` with the string leaf at `p` replaced by `poison`, written with \\u escapes only. */
  private def withLeaf(base: String, p: Vector[Any], poison: String): String = {
    val v = ujson.read(base)
    val parent = at(v, p.init)
    p.last match {
      case k: String => parent(k) = poison
      case i: Int => parent(i) = poison
      case _ => ()
    }
    ujson.write(v, escapeUnicode = true)
  }

  /** `base` with the object key at `p` renamed to `key + poison`. */
  private def withKey(base: String, p: Vector[Any], poison: String): String = {
    val v = ujson.read(base)
    val parent = at(v, p.init).obj
    val k = p.last.asInstanceOf[String]
    val x = parent.remove(k).get
    parent(k + poison) = x
    ujson.write(v, escapeUnicode = true)
  }

  private def sweep(src: SourceType, base: String, f: String => NormalizeResult): Int = {
    val v = ujson.read(base)
    val inputs =
      stringSites(v).flatMap(p =>
        Poisons.map(x => (s"leaf ${p.mkString(".")}", withLeaf(base, p, x)))
      ) ++
        keySites(v).flatMap(p => Poisons.map(x => (s"key ${p.mkString(".")}", withKey(base, p, x))))
    inputs.foreach { case (label, json) =>
      assert(json.forall(_ < 128), s"fixture must be ASCII JSON: $label")
      val r = f(json)
      assertAccountedFor(r, src)
      assertAllEmissionsEncode(label, r)
    }
    inputs.size
  }

  private val openAlexWork =
    """{"id":"W1","doi":"10.1234/a","title":"T","type":"article","publication_year":2020,
      |"ids":{"pmid":"https://pubmed.ncbi.nlm.nih.gov/12345"},
      |"primary_location":{"source":{"id":"https://openalex.org/S1","display_name":"J","issn":["1234-5678"]}},
      |"authorships":[{"author":{"id":"https://openalex.org/A1","display_name":"Ann Lee",
      |"orcid":"https://orcid.org/0000-0002-1825-0097"},"raw_author_name":"Ann Lee",
      |"institutions":[{"id":"https://openalex.org/I1","display_name":"U","country_code":"US"}],
      |"raw_affiliation_strings":["U, X"]}],
      |"topics":[{"id":"https://openalex.org/T1","display_name":"X"}],
      |"abstract_inverted_index":{"Hello":[0],"world":[1]}}""".stripMargin

  test("OpenAlex works: a lone surrogate in any string or key never reaches the output") {
    val n = sweep(
      O,
      openAlexWork,
      j => OpenAlexNormalizer.normalize(input(O, j), OpenAlexNormalizer.Entity.Works)
    )
    assert(n > 100, n)
  }

  test("OpenAlex authors and Crossref works: the same sweep") {
    sweep(
      O,
      """{"id":"A1","display_name":"Ann Lee","orcid":"0000-0002-1825-0097",
        |"last_known_institutions":[{"id":"I1"}],"display_name_alternatives":["A. Lee"]}""".stripMargin,
      j => OpenAlexNormalizer.normalize(input(O, j), OpenAlexNormalizer.Entity.Authors)
    )
    sweep(
      C,
      """{"DOI":"10.1234/c","title":["T"],"container-title":["J"],"type":"journal-article",
        |"abstract":"<jats:p>Hello</jats:p>","issued":{"date-parts":[[2020]]},
        |"author":[{"given":"Ann","family":"Lee","ORCID":"http://orcid.org/0000-0002-1825-0097",
        |"affiliation":[{"name":"U"}]}]}""".stripMargin,
      j => CrossrefNormalizer.normalize(input(C, j), "venue-name-v1")
    )
  }

  test("OpenCitations: the same sweep; an OCI with a lone surrogate has no source record ID") {
    sweep(
      N,
      """{"oci":"1-2","citing":"omid:br/1 pmid:9","cited":"omid:br/2","creation":"2020",
        |"timespan":"P1Y","journal_sc":"no","author_sc":"yes"}""".stripMargin,
      j => OpenCitationsNormalizer.normalize(input(N, j))
    )
    val r = OpenCitationsNormalizer.normalize(
      input(N, """{"oci":"1-2\ud83e","citing":"omid:br/1","cited":"omid:br/2"}""")
    )
    assertEquals(
      validRejects(r).map(x => (x.reasonCode, x.sourceRecordId, x.recordRetained)),
      Vector(("MISSING_KEY", None, false))
    )
  }

  test("ORCID XML: a character reference to a surrogate is a valid reject, not an output") {
    for (ref <- Vector("&#xD83E;", "&#56606;", "&#xDD16;&#xD83E;")) {
      val xml =
        s"""<?xml version="1.0" encoding="UTF-8"?>
           |<record:record xmlns:common="http://www.orcid.org/ns/common" xmlns:record="http://www.orcid.org/ns/record" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details">
           |<common:orcid-identifier><common:path>0000-0002-1825-0097</common:path></common:orcid-identifier>
           |<person:person><person:name><personal-details:given-names>Jo$ref</personal-details:given-names></person:name></person:person>
           |</record:record>""".stripMargin
      val r = OrcidNormalizer.normalize(input(SourceType.Orcid, xml))
      assertAccountedFor(r, SourceType.Orcid)
      assertEquals(profiles(r), Vector.empty, ref)
      assertAllEmissionsEncode(ref, r)
    }
  }

  // ------------------------------------------------------------------------------------------
  // SourceInput.reject itself
  // ------------------------------------------------------------------------------------------

  test("SourceInput.reject: paths, messages, and excerpt repaired; a bad record ID withheld") {
    val raw = "{\"t\":\"cut \ud83e\"} and \udd16 more"
    val in = input(O, raw)
    val r = in.reject(
      OpenAlexNormalizer.Producer,
      OpenAlexNormalizer.Version,
      Some("W1\ud83e"),
      "SOME_REASON",
      Vector(RejectViolation("ids.k\udd16", "C", "value 'a\ud83e' is bad")),
      recordRetained = true
    )
    assertEquals(r.sourceRecordId, None)
    assertEquals(
      r.violations.map(v => (v.path, v.code)),
      Vector(("ids.k�", "C"), ("sourceRecordId", "MALFORMED_TEXT"))
    )
    assertEquals(r.violations.head.message, "value 'a�' is bad")
    assert(!hasUnpairedSurrogate(r.violations(1).message), esc(r.violations(1).message))
    assertEquals(r.rawExcerpt, "{\"t\":\"cut �\"} and � more")
    // Facts about the raw bytes are about the raw bytes, not about the repaired excerpt.
    assertEquals(r.rawLength, raw.getBytes(StandardCharsets.UTF_8).length.toLong)
    val json = CoreJson.encode(r).fold(e => fail(e.toString), identity)
    assertEquals(CoreJson.decode[scholarchain.core.model.RejectRecord](json), Right(r))
  }

  test("SourceInput.reject: well-formed text, including supplementary characters, is unchanged") {
    val emoji = "🤖" // U+1F916, a correctly paired surrogate
    val in = input(O, s"title $emoji end", maxExcerpt = 7)
    val r = in.reject(
      OpenAlexNormalizer.Producer,
      OpenAlexNormalizer.Version,
      Some(s"W1$emoji"),
      "SOME_REASON",
      Vector(RejectViolation(s"a.$emoji", "C", s"m $emoji"))
    )
    assertEquals(r.sourceRecordId, Some(s"W1$emoji"))
    assertEquals(r.violations, Vector(RejectViolation(s"a.$emoji", "C", s"m $emoji")))
    // The excerpt bound of 7 UTF-16 units falls inside the pair: the pair is dropped, not split.
    assertEquals(r.rawExcerpt, "title ")
    assertEquals(CoreJson.encode(r).isRight, true)
  }

  test("SourceInput.reject: a bad record ID never also appears in a violation path or code") {
    val in = input(O, "{}")
    val r = in.reject(
      OpenAlexNormalizer.Producer,
      OpenAlexNormalizer.Version,
      Some("\udd16"),
      "R",
      Vector.empty
    )
    assertEquals(r.sourceRecordId, None)
    assertEquals(
      r.violations.map(v => (v.path, v.code)),
      Vector(("sourceRecordId", "MALFORMED_TEXT"))
    )
    validRejects(NormalizeResult(Vector(Emission.Reject(r)), Vector.empty))
  }

  // ------------------------------------------------------------------------------------------
  // Referential integrity after a derived reject
  // ------------------------------------------------------------------------------------------

  test("an emitted work never references an abstract that was rejected instead of emitted") {
    // WorkRecord.abstractTextRef, when set, is the content hash of the work's WorkAbstract.text
    // (core contract). If the abstract is rejected (here: a lone surrogate, MALFORMED_UNICODE),
    // the work must not be emitted pointing at an abstract that does not exist.
    val cases = Vector(
      "crossref" -> CrossrefNormalizer.normalize(
        input(C, """{"DOI":"10.1234/c","title":["T"],"abstract":"<p>Hello \ud83e world</p>"}"""),
        "venue-name-v1"
      ),
      "openalex" -> OpenAlexNormalizer.normalize(
        input(
          O,
          """{"id":"W1","title":"T","abstract_inverted_index":{"Hello":[0],"\ud83e":[1]}}"""
        ),
        OpenAlexNormalizer.Entity.Works
      )
    )
    val dangling = cases.flatMap { case (label, r) =>
      assertAllEmissionsEncode(label, r)
      val abstracts = r.emissions.collect { case Emission.Abstract(a) => a.contentHash }.toSet
      works(r).flatMap(_.abstractTextRef).filterNot(abstracts).map { h =>
        val why =
          validRejects(r).map(x => s"${x.reasonCode}@${x.violations.map(_.path).mkString(",")}")
        s"$label: work ${works(r).map(_.workId).mkString} has abstractTextRef $h but no abstract " +
          s"was emitted (rejects: ${why.mkString("; ")})"
      }
    }
    assertEquals(dangling, Vector.empty[String])
  }
}

package scholarchain.rag.text

import scholarchain.core.model.SourceType
import scholarchain.rag.RagFixtures
import scholarchain.rag.RagFixtures.r
import scholarchain.rag.render.{NamedRef, RenderProvenance, Templates, WorkRef, WorkSummaryInput}
import scholarchain.rag.units.{SemanticUnits, UnitRejectCode}

/**
 * The exact-metric rule (layers 2 and 3: `TextBuilder` and `ExactMetricGuard.checkRendered` for
 * template text, `ExactMetricGuard.scan` for any text) and the Unicode policy
 * `text-normalization-v1` with the per-field literal bounds of the templates.
 */
class TextSuite extends munit.FunSuite {

  private def refused(f: => Any): Unit = {
    intercept[IllegalArgumentException](f)
    ()
  }

  // ---- TextBuilder (template text) ---------------------------------------------------------

  test("TextBuilder refuses every digit in template text; numbers enter only as years") {
    ('0' to '9').foreach(d => refused(new TextBuilder("t").fixed(s"Coauthors: $d")))
    refused(new TextBuilder("t").fixed("Has 12 coauthors."))
    refused(new TextBuilder("t").fixed("window 2015"))
    // The separator of a list is template text too.
    refused(new TextBuilder("t").list(Vector("a", "b"), " 1 ")(_ => ()))
    refused(new TextBuilder("t").year(999))
    refused(new TextBuilder("t").year(3000))
    assertEquals(new TextBuilder("t").year(1000).year(2999).build.text, "10002999")
  }

  test("TextBuilder refuses non-printable and non-ASCII template text and empty literals") {
    Vector("tab\there", "line\nbreak", "café", "bidi‮", "zero​width", "\u0000")
      .foreach(s => refused(new TextBuilder("t").fixed(s)))
    refused(new TextBuilder("t").literal(""))
  }

  test("TextBuilder records literal spans; templateOnly masks exactly the literals") {
    val b = new TextBuilder("t")
    b.fixed("Title: \"").literal("Top 10 bridges").fixed("\" (").year(2020).fixed(").")
    val rt = b.build
    assertEquals(rt.text, "Title: \"Top 10 bridges\" (2020).")
    assertEquals(rt.literalSpans, Vector(Span(8, 22)))
    assertEquals(rt.templateOnly, "Title: \"##############\" (2020).")
    assertEquals(rt.templateOnly.length, rt.text.length)
    assertEquals(ExactMetricGuard.checkRendered(rt), Vector.empty)
  }

  // ---- checkRendered ------------------------------------------------------------------------

  test("checkRendered: a non-year number in template text is a finding") {
    val withCount = RenderedText("t", "Researcher profile with 12 coauthors.", Vector.empty)
    val f = ExactMetricGuard.checkRendered(withCount)
    assert(f.exists(_.kind == ExactMetricGuard.NonYearNumber), f)
    assert(f.exists(_.kind == ExactMetricGuard.MetricStatement), f)
    // A bare number without any metric term is still refused in template text.
    val bare = ExactMetricGuard.checkRendered(RenderedText("t", "Profile number 7.", Vector.empty))
    assertEquals(bare.map(_.kind), Vector(ExactMetricGuard.NonYearNumber))
    assertEquals(bare.map(_.offset), Vector(15))
    // Five-digit runs and four-digit non-years are not years.
    Vector("Seen 12345 times.", "Seen 0999 times.", "Seen 3000 times.", "Seen 999 times.")
      .foreach { s =>
        assertEquals(
          ExactMetricGuard.checkRendered(RenderedText("t", s, Vector.empty)).map(_.kind),
          Vector(ExactMetricGuard.NonYearNumber),
          s
        )
      }
    // Years in template text are allowed.
    assertEquals(
      ExactMetricGuard.checkRendered(
        RenderedText("t", "Analysis window 2015 to 2026. Year: 1999.", Vector.empty)
      ),
      Vector.empty
    )
  }

  test("checkRendered masks literals: numbers in titles are source data, not claims") {
    val title = "Top 10 bridges of 3 networks with 42 coauthors"
    val text = s"Representative paper: \"$title\"."
    val start = text.indexOf(title)
    val masked = RenderedText("t", text, Vector(Span(start, start + title.length)))
    assertEquals(ExactMetricGuard.checkRendered(masked), Vector.empty)
    // The same text with the literal unmarked is refused: the mask is what makes it acceptable.
    val unmasked = ExactMetricGuard.checkRendered(RenderedText("t", text, Vector.empty))
    assert(unmasked.count(_.kind == ExactMetricGuard.NonYearNumber) == 3, unmasked)
    // But a number next to the literal, in template text, is still found.
    val after = RenderedText(
      "t",
      s"$text Coauthors: 4.",
      Vector(Span(
        start,
        start +
          title.length
      ))
    )
    assertEquals(
      ExactMetricGuard.checkRendered(after).map(_.kind).distinct.sorted,
      Vector(ExactMetricGuard.MetricStatement, ExactMetricGuard.NonYearNumber)
    )
  }

  test(
    "every fixture rendering passes checkRendered and writes digits only inside literals or years"
  ) {
    val renderings = RagFixtures.inputs.map(Templates.render(_).toOption.get)
    assertEquals(renderings.size, 40)
    renderings.foreach { rd =>
      assertEquals(ExactMetricGuard.checkRendered(rd.text), Vector.empty, rd.entityId)
      val runs = "\\d+".r.findAllIn(rd.text.templateOnly).toVector
      assert(runs.forall(ExactMetricGuard.isYear), s"${rd.entityId}: $runs")
    }
  }

  test("a rendering whose template text states a number is refused as EXACT_METRIC_IN_TEXT") {
    val rd = Templates.render(RagFixtures.inputs.head).toOption.get
    assert(SemanticUnits.fromRendering(RagFixtures.run, rd).isRight)
    val tampered = rd.copy(text =
      RenderedText(rd.text.templateId, rd.text.text + " Coauthors: 12.", rd.text.literalSpans)
    )
    val rej = SemanticUnits.fromRendering(RagFixtures.run, tampered)
    assertEquals(rej.left.map(_.code), Left(UnitRejectCode.ExactMetricInText))
    assert(rej.left.exists(_.reasons.exists(_.contains(ExactMetricGuard.NonYearNumber))), rej)
  }

  // ---- isYear -------------------------------------------------------------------------------

  test("isYear: exactly four digits within 1000..2999") {
    val years = Vector("1000", "1001", "1999", "2000", "2015", "2026", "2999")
    val notYears =
      Vector("0999", "0000", "3000", "9999", "999", "10", "1", "", "10000", "20155", "201a", "２０１５")
    years.foreach(y => assert(ExactMetricGuard.isYear(y), y))
    notYears.foreach(n => assert(!ExactMetricGuard.isYear(n), n))
  }

  // ---- scan ---------------------------------------------------------------------------------

  /** The metric sentences of Spark's semantic-summary-v1 templates, with fixture values. */
  private val sparkMetricSentences: Vector[String] = Vector(
    "Publications in window: 12.",
    "Distinct coauthors: 7.",
    "Total coauthor occurrences: 19.",
    "Average coauthors per paper: 1.58.",
    "Largest team: 4 coauthors on one paper (works openalex:W1001, openalex:W1004).",
    "Weighted degree: 10.00.",
    "Connected component component-2015-2026-main with 8 researchers.",
    "Community comm-quantum-2015-2026 with 2 researchers.",
    "Coreness (k-core): 3.",
    "Bridge measure approxBetweenness: 0.25.",
    "Most frequent coauthors: Bruno Okafor (3 joint works), Carmen Diaz (1 joint works).",
    "Researchers in community: 6.",
    "Collaborations inside the community: 9.",
    "Collaborations leaving the community: 4, reaching 2 other communities.",
    "Members with the highest weighted degree: Alice Marlowe (10.00), Bruno Okafor (9.00).",
    "Shortest collaboration path in window 2015-2026 between sc-researcher:er-v1:aa and " +
      "sc-researcher:er-v1:bb: 2 hops.",
    "Joint publications per hop: 1, 2.",
    "Depth bound of the search: 4 hops.",
    "Status: BEYOND_DEPTH_BOUND (depth bound 4 hops).",
    "Works carrying this topic in the graph: 3."
  )

  test("scan detects every metric sentence of Spark's semantic-summary-v1 templates") {
    assertEquals(sparkMetricSentences.size, 20)
    val missed = sparkMetricSentences.filter(s => ExactMetricGuard.scan(s).isEmpty)
    assertEquals(missed, Vector.empty)
    sparkMetricSentences.foreach { s =>
      assert(
        ExactMetricGuard.scan(s).forall(_.kind == ExactMetricGuard.MetricStatement),
        s
      )
    }
    // A whole Spark-style profile is detected, at the offsets of its metric sentences.
    val profile = sparkMetricSentences.take(11).mkString(" ")
    assert(ExactMetricGuard.scan(profile).size >= 11, ExactMetricGuard.scan(profile))
  }

  test("scan ignores years, windows and numbers inside identifiers") {
    val clean = Vector(
      "Researcher Alice Marlowe (sc-researcher:er-v1:2c0f1818), collaboration window 2015-2026.",
      "Collaboration community comm-quantum-2015-2026, window 2015-2026.",
      "Analysis window 2015 to 2026. Representative works: 'Lattice surgery' (2022).",
      "Papers from 2019 and 2021 on surface codes.",
      "Work openalex:W1005 is one of the works of openalex:A123 in run-0123abcd.",
      "Topic openalex:T105 in researcher-profile-v1 for path-2015-2026-alice-esther.",
      "ORCID 0000-0002-1825-0097 coauthors listed.",
      "Detection method: labelPropagation (label-propagation-v1).",
      "Collaborations since 1999 and works until 2026.",
      "No metric here: 42 is just a number."
    )
    clean.foreach(s => assertEquals(ExactMetricGuard.scan(s), Vector.empty, s))
    // Documented limitation: a count written like a year is not detected by scan (layers 1 and 2
    // still keep it out of rag renderings).
    assertEquals(ExactMetricGuard.scan("2015 publications"), Vector.empty)
    assertEquals(ExactMetricGuard.scan(null), Vector.empty)
  }

  /** Each metric term as text writes it; every MetricTerms pattern must match one of them. */
  private val termInstances: Vector[String] = Vector(
    "publication",
    "publications",
    "paper",
    "papers",
    "work",
    "works",
    "coauthor",
    "coauthors",
    "co-author",
    "co-authors",
    "collaborator",
    "collaborators",
    "collaboration",
    "collaborations",
    "occurrence",
    "occurrences",
    "team",
    "teams",
    "team size",
    "degree",
    "component",
    "components",
    "community",
    "communities",
    "researchers",
    "members",
    "bridge",
    "bridges",
    "bridging",
    "betweenness",
    "centrality",
    "coreness",
    "k-core",
    "core number",
    "hop",
    "hops",
    "path length",
    "joint",
    "edge",
    "edges",
    "neighbour",
    "neighbours",
    "neighbor",
    "neighbors",
    "rank",
    "ranked",
    "ranking",
    "score",
    "scores"
  )

  test("each metric term is detected on its own, before and after a number") {
    termInstances.foreach { t =>
      val capital = t.capitalize
      assert(ExactMetricGuard.scan(s"$capital: 42.").nonEmpty, s"'$capital: 42.'")
      assert(ExactMetricGuard.scan(s"About 42 $t.").nonEmpty, s"'About 42 $t.'")
      assert(ExactMetricGuard.scan(s"The $t value 3.5 here").nonEmpty, s"'$t value 3.5'")
      // A year next to the term is not a metric statement.
      assertEquals(ExactMetricGuard.scan(s"$capital in 2020."), Vector.empty, t)
    }
    // Spelled-out checks for the terms most likely to be dropped by accident.
    Vector("Co-authors: 5.", "Coauthors: 5.", "5 co-authors", "k-core: 5.", "5 in the k-core")
      .foreach(s => assert(ExactMetricGuard.scan(s).nonEmpty, s))
  }

  test("every MetricTerms pattern is covered by a detected term instance") {
    ExactMetricGuard.MetricTerms.foreach { pattern =>
      val re = s"(?iu)^(?:$pattern)$$".r
      assert(termInstances.exists(re.matches), s"no test instance for '$pattern'")
    }
    assertEquals(ExactMetricGuard.MetricTerms.distinct.size, ExactMetricGuard.MetricTerms.size)
  }

  // ---- TextNormalization --------------------------------------------------------------------

  private def norm(s: String): String = TextNormalization.normalize(s).fold(e => fail(e), identity)

  test("normalization: NFC first") {
    assertEquals(norm("Alíce"), "Alíce")
    assertEquals(norm("été"), "été")
    assertEquals(norm("Å"), "Å", "angstrom sign to A with ring")
  }

  test("normalization: controls, format, bidi, zero-width and separators become one space") {
    val blanks = Vector(
      "\u0000", // NUL (Cc)
      "\t",
      "\n",
      "\r",
      "\u0085", // NEL (Cc)
      "­", // soft hyphen (Cf)
      "​", // zero-width space (Cf)
      "‌", // zero-width non-joiner (Cf)
      "‍", // zero-width joiner (Cf)
      "⁠", // word joiner (Cf)
      "﻿", // byte-order mark (Cf)
      "‪", // LRE (Cf)
      "‫", // RLE (Cf)
      "‭", // LRO (Cf)
      "‮", // RLO (Cf)
      "⁦", // LRI (Cf)
      "⁩", // PDI (Cf)
      "‎", // LRM (Cf)
      " ", // line separator (Zl)
      " ", // paragraph separator (Zp)
      " ", // no-break space (Zs)
      "　" // ideographic space (Zs)
    )
    blanks.foreach { c =>
      assertEquals(norm(s"a${c}b"), "a b", f"U+${c.codePointAt(0)}%04X")
    }
  }

  test("normalization: runs collapse to one space; leading and trailing blanks are trimmed") {
    assertEquals(norm("  a \t\n​  b‮  c  "), "a b c")
    assertEquals(norm(" \t​\n"), "")
    assertEquals(norm(""), "")
    assertEquals(norm("no change"), "no change")
  }

  test("normalization: unpaired surrogates are refused, never repaired; null is refused") {
    Vector("a\ud800b", "\udc00", "end\ud83d", "\ude00start").foreach(s =>
      assert(TextNormalization.normalize(s).left.exists(_.contains("unpaired surrogate")), s)
    )
    assertEquals(norm("emoji 😀 ok"), "emoji 😀 ok")
    assert(TextNormalization.normalize(null).isLeft)
  }

  test("normalization is idempotent") {
    Vector("  Á‮ b​\tc ", "x  y", "plain").foreach { s =>
      assertEquals(TextNormalization.normalize(norm(s)), Right(norm(s)), s)
    }
  }

  test("literal: bounded in code points, cut at a code-point boundary with an ASCII ellipsis") {
    assertEquals(TextNormalization.literal("x" * 12, 12), Right("x" * 12))
    assertEquals(TextNormalization.literal("x" * 13, 12), Right("x" * 9 + "..."))
    val emoji = "😀" * 20
    val cut = TextNormalization.literal(emoji, 10).toOption.get
    assertEquals(cut, "😀" * 7 + "...")
    assertEquals(TextNormalization.codePointLength(cut), 10)
    // Trailing space before the ellipsis is removed.
    assertEquals(TextNormalization.literal("abcdef ghijkl", 10), Right("abcdef..."))
    assert(TextNormalization.literal(" ​ ", 12).left.exists(_.contains("empty")))
    assert(TextNormalization.literal("a\ud800", 12).isLeft)
    refused(TextNormalization.literal("abc", 7))
  }

  test("per-field limits of the templates: names 120, titles 300, venues 160 code points") {
    assertEquals(
      (Templates.MaxNameCodePoints, Templates.MaxTitleCodePoints, Templates.MaxVenueCodePoints),
      (120, 300, 160)
    )
    val in = WorkSummaryInput(
      WorkRef("openalex:W9", "T" * 500, Some(2020), Some("V" * 500)),
      Vector(NamedRef(r("alice").id, "N" * 500)),
      Vector.empty,
      RenderProvenance.of(SourceType.Dblp, "2026-10-01", "rec-1")
    )
    val text = Templates.work(in).toOption.get.text.text
    assertEquals(
      text,
      "Representative paper: \"" + "T" * 297 + "...\". Year: 2020. Venue: " + "V" * 157 +
        ".... Authors: " + "N" * 117 + ".... Topics: none recorded."
    )
    // At the bound exactly, nothing is cut.
    val exact = Templates.work(in.copy(
      work = WorkRef("openalex:W9", "T" * 300, Some(2020), Some("V" * 160)),
      authors = Vector(NamedRef(r("alice").id, "N" * 120))
    )).toOption.get.text.text
    assert(exact.contains("\"" + "T" * 300 + "\""), exact)
    assert(exact.contains("Venue: " + "V" * 160 + "."), exact)
    assert(exact.contains("Authors: " + "N" * 120 + "."), exact)
    assert(!exact.contains("..."), exact)
  }
}

package scholarchain.er

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import scholarchain.er.pipeline.ResolveCli
import scholarchain.er.review.{Repo, ReviewQueue, SyntheticSamples}
import scholarchain.er.text.{Normalize, PersonName}

/**
 * Sample-derived tokens that matching code must never contain, and the scan rule (review finding 4
 * of Phase 05).
 *
 * Token sources: every `datasets/samples/**/*.ids.tsv` (columns `doi`, `dblp_key`, `orcid`,
 * `openalex_id`, `oci`), every sample XML whose provenance sidecar says `synthetic: true` (author
 * and family names, `key` attributes, ORCID iDs, DOIs), and the committed review queue (raw names
 * and author lists, source record IDs, DOIs, dblp keys, ORCIDs, OpenAlex IDs).
 *
 * Scan rule:
 *   - identifiers (DOIs, dblp keys, ORCID iDs, OpenAlex IDs, OCIs, source record IDs) of at least 8
 *     characters match as case-insensitive substrings of the raw source text;
 *   - family names are the folded family tokens of `PersonName.parse` (diacritics and case
 *     removed). A token of at least 4 code points matches as a whole word of the folded source text
 *     (letters and digits are word characters), and a token of at least 7 code points also matches
 *     as a substring, so `varnquistRule` is caught. Shorter tokens (`li`, `wu`, `ng`) are not
 *     scanned: they collide with ordinary code and words, and no rule can usefully key on a two- or
 *     three-letter surname without also matching unrelated text.
 *   - `CommonWords` lists folded family tokens that are also ordinary English or code words and are
 *     therefore exempt from the whole-word rule. Each entry must appear in the token set (a test
 *     checks this), so the list cannot silently grow stale.
 */
object SampleTokens {
  val CommonWords: Set[String] = Set.empty

  private def text(p: Path, latin1: Boolean = false): String =
    new String(
      Files.readAllBytes(p),
      if (latin1) StandardCharsets.ISO_8859_1 else StandardCharsets.UTF_8
    )

  private lazy val samples: Path = Repo.root.resolve("datasets/samples")

  private def walk(root: Path): Vector[Path] =
    Files.walk(root).iterator().asScala.toVector.filter(Files.isRegularFile(_)).sortBy(_.toString)

  private val Latin1Entity = """&([A-Za-z])(uml|acute|grave|circ|tilde|cedil|ring|slash);""".r
  private val OrcidPattern = """[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]""".r
  private val DoiPattern = """10\.[0-9]{4,9}/[^\s<>"']+""".r
  private val KeyAttr = """key="([^"]+)"""".r
  private val AuthorEl = """<author[^>]*>([^<]+)</author>""".r
  private val FamilyEl = """<[A-Za-z:-]*family-name[^>]*>([^<]+)<""".r

  private def stripDoi(v: String): String =
    v.replaceFirst("^https?://(dx\\.)?doi\\.org/", "").toLowerCase

  /** Identifiers from the `*.ids.tsv` sidecars. */
  lazy val tsvIds: Set[String] =
    walk(samples).filter(_.toString.endsWith(".ids.tsv")).flatMap { f =>
      val lines = text(f).split('\n').toVector.filter(_.nonEmpty)
      val header = lines.head.split('\t').toVector
      lines.tail.flatMap { l =>
        header.zip(l.split('\t').toVector).collect {
          case ("doi", v) => stripDoi(v)
          case ("openalex_id", v) => v.substring(v.lastIndexOf('/') + 1)
          case (h, v) if Set("dblp_key", "orcid", "oci").contains(h) => v
        }
      }
    }.toSet

  private def syntheticXml: Vector[Path] =
    walk(samples).filter { p =>
      val side = p.resolveSibling(p.getFileName.toString + ".provenance.yaml")
      p.toString.endsWith(".xml") && Files.exists(side) &&
      text(side).split('\n').exists(_.trim == "synthetic: true")
    }

  /** Names and identifiers from the synthetic XML samples. */
  lazy val (xmlNames, xmlIds): (Vector[String], Set[String]) = {
    val docs =
      syntheticXml.map(p => Latin1Entity.replaceAllIn(text(p, latin1 = true), m => m.group(1)))
    val names = docs.flatMap(d =>
      AuthorEl.findAllMatchIn(d).map(_.group(1)).toVector ++
        FamilyEl.findAllMatchIn(d).map(_.group(1)).toVector
    )
    val ids = docs.flatMap(d =>
      KeyAttr.findAllMatchIn(d).map(_.group(1)).toVector ++
        OrcidPattern.findAllIn(d).toVector ++
        DoiPattern.findAllIn(d).map(_.toLowerCase).toVector
    )
    (names, ids.toSet)
  }

  /** Names and identifiers from the committed review queue. */
  lazy val (queueNames, queueIds): (Vector[String], Set[String]) = {
    val items = ReviewQueue.load(Repo.committedQueue)
    val sides = items.flatMap(i => Vector(i.a, i.b))
    val names = sides.flatMap(s => s.rawName.toVector ++ s.authorNames)
    val ids = sides.flatMap(s =>
      Vector(s.ref.sourceRecordId) ++ s.doi.map(_.toLowerCase) ++ s.dblpKey ++ s.orcid ++
        s.openAlexAuthorId ++ s.openAlexWorkId
    )
    (names, ids.toSet)
  }

  /** Every identifier token (at least 8 characters), lower-cased. */
  lazy val identifiers: Set[String] =
    (tsvIds ++ xmlIds ++ queueIds ++ SyntheticSamples.sourceRecordIds(samples))
      .map(_.trim.toLowerCase).filter(_.length >= 8)

  /** Every folded family-name token of at least 4 code points. */
  lazy val familyTokens: Set[String] = (xmlNames ++ queueNames).flatMap(n =>
    PersonName.parse(n).family
  ).toSet
    .filter(t => Normalize.codePointLength(t) >= 4)

  /** Violations of the scan rule in one source text. */
  def violations(source: String): Vector[String] = {
    val raw = source.toLowerCase
    val folded = Normalize.fold(source)
    def wholeWord(t: String) =
      ("(?<![\\p{L}\\p{N}])" + java.util.regex.Pattern.quote(t) + "(?![\\p{L}\\p{N}])").r
        .findFirstIn(folded).isDefined
    val ids = identifiers.toVector.sorted.filter(raw.contains).map("identifier " + _)
    val names = familyTokens.toVector.sorted.filter { t =>
      (Normalize.codePointLength(t) >= 7 && folded.contains(t)) ||
      (!CommonWords.contains(t) && wholeWord(t))
    }.map("family name " + _)
    ids ++ names
  }
}

/**
 * Evaluation-label and sample leakage guards. The matching code path (model, input, text, ids,
 * features, policy, adjudication, resolve, pipeline) cannot reach labels, the review queue, or
 * synthetic flags, and contains no family name or identifier from the samples or the queue. Only
 * `scholarchain.er.evaluation` reads labels; only it and `scholarchain.er.review` touch the queue.
 */
class LeakageSuite extends munit.FunSuite {
  private val mainScala = Repo.module.resolve("src/main/scala/scholarchain/er")
  private val mainResources = Repo.module.resolve("src/main/resources")

  private def files(root: Path): Vector[Path] =
    if (!Files.exists(root)) Vector.empty
    else Files.walk(root).iterator().asScala.toVector.filter(Files.isRegularFile(_))

  private def text(p: Path) = new String(Files.readAllBytes(p), StandardCharsets.UTF_8)

  private val MatchingPackages =
    Vector(
      "model",
      "input",
      "text",
      "ids",
      "features",
      "policy",
      "adjudication",
      "resolve",
      "pipeline"
    )
  private def inPackage(f: Path, pkgs: Vector[String]) =
    pkgs.exists(p => f.startsWith(mainScala.resolve(p)))

  private val all = files(mainScala)
  private val matching = all.filter(inPackage(_, MatchingPackages))
  private val outsideEvaluation = all.filterNot(inPackage(_, Vector("evaluation")))
  private val outsideReviewAndEvaluation =
    all.filterNot(inPackage(_, Vector("evaluation", "review")))

  test("every main source file is in a known package") {
    val known = MatchingPackages ++ Vector("review", "evaluation")
    all.foreach(f => assert(inPackage(f, known), s"${Repo.module.relativize(f)}: unknown package"))
    assert(matching.size >= 12, matching.toString)
  }

  test(
    "no source outside evaluation refers to the evaluation package, label types, or label files"
  ) {
    val forbidden =
      Vector(
        "scholarchain.er.evaluation",
        "GoldLabel",
        "gold/labels",
        "labelSource",
        "er-gold-label"
      )
    for (f <- outsideEvaluation; t = text(f); w <- forbidden)
      assert(!t.contains(w), s"${Repo.module.relativize(f)} mentions '$w'")
  }

  test("no source outside review and evaluation reaches the review queue or synthetic flags") {
    val forbidden = Vector(
      "scholarchain.er.review",
      "syntheticSourceRecord",
      "SyntheticSamples",
      "ReviewItem",
      "ReviewQueue",
      "review-queue",
      "provenance.yaml"
    )
    for (f <- outsideReviewAndEvaluation; t = text(f); w <- forbidden)
      assert(!t.contains(w), s"${Repo.module.relativize(f)} mentions '$w'")
  }

  test("the sample token set is populated from every required source") {
    assert(SampleTokens.tsvIds.size >= 100, SampleTokens.tsvIds.size.toString)
    assert(SampleTokens.xmlNames.size >= 10, SampleTokens.xmlNames.toString)
    assert(SampleTokens.xmlIds.exists(_.startsWith("journals/scholarchain-synthetic/")))
    assert(SampleTokens.queueNames.nonEmpty && SampleTokens.queueIds.nonEmpty)
    assert(SampleTokens.familyTokens.contains("varnquist"), SampleTokens.familyTokens.toString)
    assert(SampleTokens.familyTokens.contains("okonkwo"))
    assert(SampleTokens.identifiers.contains("0000-0000-0000-001x"))
    assert(SampleTokens.identifiers.contains("10.5555/scholarchain-synthetic.0001"))
    SampleTokens.CommonWords.foreach(w =>
      assert(SampleTokens.familyTokens.contains(w), s"stale CommonWords entry '$w'")
    )
  }

  test("the scan rule catches planted leaks and ignores ordinary code") {
    val planted = Vector(
      """if (name.familyKey == "varnquist") accept""",
      """val varnquistRule = 1""",
      """if (n.contains("Okonkwo")) x""",
      """doi == "10.5555/SCHOLARCHAIN-SYNTHETIC.0001"""",
      """orcid == "0000-0000-0000-001X"""",
      """key == "journals/scholarchain-synthetic/VarnquistQO21""""
    )
    planted.foreach(p => assert(SampleTokens.violations(p).nonEmpty, s"not caught: $p"))
    val ordinary =
      """val name = PersonName.parse(raw); if (x.familyKey == y.familyKey) 1.0 else 0.0"""
    assertEquals(SampleTokens.violations(ordinary), Vector.empty)
  }

  test("matching code and prompts contain no family name or identifier from the samples or queue") {
    val scanned = matching ++ files(mainResources)
    assert(scanned.nonEmpty)
    val found = scanned.flatMap(f =>
      SampleTokens.violations(text(f)).map(v => s"${Repo.module.relativize(f)}: $v")
    )
    assertEquals(found, Vector.empty)
  }

  test("no main source anywhere contains an identifier from the samples or queue") {
    val found = all.flatMap { f =>
      val raw = text(f).toLowerCase
      SampleTokens.identifiers.toVector.sorted.filter(raw.contains).map(i =>
        s"${Repo.module.relativize(f)}: $i"
      )
    }
    assertEquals(found, Vector.empty)
  }

  test("no label file or gold directory is on the main classpath") {
    files(mainResources).foreach { f =>
      val name = f.getFileName.toString.toLowerCase
      assert(!name.contains("label") && !name.contains("gold"), s"$f looks like a label file")
      assert(!text(f).contains("\"labelSource\""), s"$f contains label records")
    }
    assertEquals(getClass.getResource("/gold"), null)
    assertEquals(getClass.getResource("/labels"), null)
  }

  test("the label directory lives outside every source and resource tree") {
    val gold = Repo.module.resolve("gold")
    assert(Files.isDirectory(gold))
    assert(!gold.startsWith(Repo.module.resolve("src")))
  }

  test("the resolver command refuses any option that could supply labels or the queue") {
    val r = ResolveCli.run(Array("--labels", "x", "--export", "y"), Map.empty)
    assert(r.left.exists(_.contains("unknown option(s): --labels")), r.toString)
    assert(!ResolveCli.Options.exists(o =>
      o.contains("label") || o.contains("queue") || o.contains("sample")
    ))
  }
}

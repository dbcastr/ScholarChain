package scholarchain.er

import scholarchain.core.model.{MatchCandidate, SourceType, WorkRecord}
import scholarchain.er.Fx.Au
import scholarchain.er.input.ExportInputs

/**
 * SYNTHETIC FIXTURE, NOT GOLD DATA. A generated population of researcher candidate pairs with a
 * known truth, used only to exercise the evaluation harness and to show the shape of its report.
 * Every name, DOI (prefix 10.5555), dblp key (`journals/er-synthetic/...`), ORCID (`0000-0000-...`,
 * a range ORCID does not issue), and institution ID is invented. Its labels carry
 * `labelSource = SYNTHETIC_FIXTURE` and never count toward gold metrics.
 */
object SyntheticWorld {
  import SourceType.*

  final case class Pair(category: String, isMatch: Boolean, candidate: MatchCandidate)

  /** Fourteen categories; the matcher is expected to get some of them wrong (FP and FN cases). */
  val Categories: Vector[(String, Boolean)] = Vector(
    "SAME_WORK_CROSS_SOURCE" -> true,
    "SHARED_COAUTHORS" -> true,
    "NO_SHARED_EVIDENCE" -> true,
    "HOMONYM_SHARED_COAUTHOR" -> false,
    "DIFFERENT_FIRST_NAME" -> false,
    "ORCID_CONFLICT" -> false,
    "ORCID_EQUAL_NAME_VARIANT" -> true,
    "INITIAL_VARIANT_SHARED_COAUTHORS" -> true,
    "DBLP_HOMONYM" -> false,
    "SAME_INSTITUTION" -> true,
    "NAME_ONLY_DIFFERENT_PEOPLE" -> false,
    "VARIANT_NO_EVIDENCE" -> true,
    "HOMONYM_SAME_INSTITUTION" -> false,
    "FAMILY_NAME_CHANGED" -> true
  )

  private val Givens = Vector("Ada", "Bram", "Cleo", "Dara", "Eskil", "Fenna", "Gaute", "Hedda")

  private def alpha(n: Int): String = {
    var k = n
    val sb = new StringBuilder
    while ({ sb.append(('a' + k % 26).toChar); k = k / 26 - 1; k >= 0 }) ()
    sb.reverse.toString.capitalize
  }

  /** A synthetic ORCID iD with a valid check character in the unissued 0000-0000 block. */
  def orcid(n: Int): String = {
    val digits = f"00000000$n%07d"
    val base = digits.take(15)
    val c = scholarchain.core.ids.Orcid.checkCharacter(base)
    val s = base + c
    s"${s.substring(0, 4)}-${s.substring(4, 8)}-${s.substring(8, 12)}-${s.substring(12, 16)}"
  }

  def build(perCategory: Int): (ExportInputs, Vector[Pair]) = {
    val works = Vector.newBuilder[WorkRecord]
    val pairs = Vector.newBuilder[Pair]
    var n = 0
    for ((cat, truth) <- Categories; i <- 0 until perCategory) {
      n += 1
      val fam = "Synth" + alpha(n).toLowerCase
      val giv = Givens(n % Givens.size)
      val other = Givens((n + 3) % Givens.size)
      val full = s"$giv $fam"
      def co(k: Int) = Au(s"${Givens((n + k) % Givens.size)} Co${alpha(n * 7 + k).toLowerCase}")
      val shared = Vector(co(1), co(2))
      val disjointA = Vector(co(3), co(4))
      val disjointB = Vector(co(5), co(6))
      val key = s"journals/er-synthetic/S${n}"
      def dblp(
          k: String,
          year: Int,
          venue: String,
          authors: Vector[Au],
          doi: Option[String] = None
      ) =
        Fx.work(
          Dblp,
          s"$key$k",
          s"Synthetic study $n $k",
          Some(year),
          Some(venue),
          authors,
          doi = doi
        )
      def crossref(k: String, year: Int, venue: String, authors: Vector[Au]) =
        Fx.work(
          Crossref,
          s"10.5555/er-synthetic.s$n.$k",
          s"Synthetic study $n $k",
          Some(year),
          Some(venue),
          authors
        )
      val inst = Vector(s"ror:0synth${n}x")
      val (a, b) = cat match {
        case "SAME_WORK_CROSS_SOURCE" =>
          val d = s"10.5555/er-synthetic.s$n.a"
          (
            dblp("a", 2020, "Venue A", Au(full) +: shared, Some(d)),
            crossref("a", 2020, "Venue A", Au(s"$fam, ${giv.head}.") +: shared)
          )
        case "SHARED_COAUTHORS" =>
          (
            dblp("a", 2018, "Venue A", Au(full) +: shared),
            dblp("b", 2021, "Venue B", Au(full) +: shared)
          )
        case "NO_SHARED_EVIDENCE" =>
          (
            dblp("a", 2012, "Venue A", Au(full) +: disjointA),
            dblp("b", 2016, "Venue B", Au(full) +: disjointB)
          )
        case "HOMONYM_SHARED_COAUTHOR" =>
          (
            dblp("a", 2015, "Venue A", Au(full) +: Vector(co(1), co(3))),
            dblp("b", 2019, "Venue B", Au(full) +: Vector(co(1), co(5)))
          )
        case "DIFFERENT_FIRST_NAME" =>
          (
            dblp("a", 2015, "Venue A", Au(full) +: disjointA),
            dblp("b", 2016, "Venue A", Au(s"$other $fam") +: disjointB)
          )
        case "ORCID_CONFLICT" =>
          (
            dblp("a", 2015, "Venue A", Au(full, Some(orcid(2 * n))) +: shared),
            dblp("b", 2016, "Venue A", Au(full, Some(orcid(2 * n + 1))) +: shared)
          )
        case "ORCID_EQUAL_NAME_VARIANT" =>
          (
            dblp("a", 2015, "Venue A", Au(full, Some(orcid(2 * n))) +: disjointA),
            crossref(
              "b",
              2022,
              "Venue B",
              Au(s"${giv.head}. $fam", Some(orcid(2 * n))) +: disjointB
            )
          )
        case "INITIAL_VARIANT_SHARED_COAUTHORS" =>
          (
            dblp("a", 2017, "Venue A", Au(full) +: shared),
            crossref("b", 2018, "Venue A", Au(s"${giv.head}. $fam") +: shared)
          )
        case "DBLP_HOMONYM" =>
          (
            dblp("a", 2015, "Venue A", Au(s"$full 0001") +: shared),
            dblp("b", 2016, "Venue A", Au(s"$full 0002") +: shared)
          )
        case "SAME_INSTITUTION" =>
          (
            dblp("a", 2014, "Venue A", Au(full, institutions = inst) +: disjointA),
            dblp("b", 2017, "Venue B", Au(full, institutions = inst) +: disjointB)
          )
        case "NAME_ONLY_DIFFERENT_PEOPLE" =>
          (
            dblp("a", 2013, "Venue A", Au(full) +: disjointA),
            dblp("b", 2017, "Venue B", Au(full) +: disjointB)
          )
        case "VARIANT_NO_EVIDENCE" =>
          (
            dblp("a", 2005, "Venue A", Au(full) +: disjointA),
            crossref("b", 2021, "Venue B", Au(s"$fam, ${giv.head}.") +: disjointB)
          )
        case "HOMONYM_SAME_INSTITUTION" =>
          (
            dblp("a", 2010, "Venue A", Au(full, institutions = inst) +: disjointA),
            dblp("b", 2020, "Venue B", Au(full, institutions = inst) +: disjointB)
          )
        case "FAMILY_NAME_CHANGED" =>
          (
            dblp("a", 2011, "Venue A", Au(full) +: disjointA),
            dblp("b", 2019, "Venue B", Au(s"$giv $fam-Lindqvist") +: disjointB)
          )
        case other => throw new IllegalArgumentException(other)
      }
      works += a
      works += b
      pairs += Pair(cat, truth, Fx.rc(a.authors.head, b.authors.head))
    }
    val ws = works.result()
    val ps = pairs.result()
    (Fx.inputs(ws, ps.map(_.candidate)), ps)
  }
}

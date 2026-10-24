package scholarchain.hadoop.features

import scholarchain.core.model.{SourceType, WorkRecord}
import scholarchain.core.model.CandidateRef
import scholarchain.hadoop.text.TextNormalization
import upickle.default.{macroRW, ReadWriter}

/**
 * A record inside a blocking group (format `block-member-v1`, internal to the blocking and
 * candidate jobs). `kind` is `R` (an author mention) or `W` (a work record).
 */
final case class BlockMember(
    kind: String,
    id: String,
    source: SourceType,
    snapshot: String,
    sourceRecordId: String,
    workId: String,
    normalizedName: String,
    homonymSuffix: Option[String],
    orcid: Option[String],
    openAlexAuthorId: Option[String],
    coauthors: Vector[String],
    institutionIds: Vector[String],
    normalizedTitle: String,
    year: Option[Int],
    normalizedVenue: String,
    doi: Option[String],
    authorSurnames: Vector[String],
    authorCount: Int
) {
  def ref: CandidateRef = CandidateRef(id, source, sourceRecordId, workId)
  def sortKey: String = CandidateRef.key(ref)
}

object BlockMember {
  implicit val rw: ReadWriter[BlockMember] = macroRW

  private def surname(normalizedName: String): String =
    normalizedName.split(' ').lastOption.getOrElse("")

  /** Members for one work: one `W` member and one `R` member per author mention. */
  def ofWork(w: WorkRecord, snapshot: String, maxCoauthors: Int): Vector[BlockMember] = {
    val names = w.authors.map(_.normalizedName)
    val venue = TextNormalization.title(w.venueName.getOrElse(""))
    val surnames = names.map(surname).filter(_.nonEmpty)
    val work = BlockMember(
      "W",
      w.workId,
      w.source,
      snapshot,
      w.sourceRecordId,
      w.workId,
      "",
      None,
      None,
      None,
      Vector.empty,
      Vector.empty,
      w.normalizedTitle,
      w.year,
      venue,
      w.doi,
      surnames.take(maxCoauthors),
      w.authors.size
    )
    val mentions = w.authors.map { m =>
      BlockMember(
        "R",
        m.mentionId,
        m.source,
        snapshot,
        m.sourceRecordId,
        m.workId,
        m.normalizedName,
        if (m.source == SourceType.Dblp) TextNormalization.homonymSuffix(m.rawName) else None,
        m.orcid,
        m.openAlexAuthorId,
        w.authors.filter(_.mentionId != m.mentionId).map(_.normalizedName).take(maxCoauthors),
        m.institutionIds,
        w.normalizedTitle,
        w.year,
        venue,
        w.doi,
        Vector.empty,
        w.authors.size
      )
    }
    work +: mentions
  }
}

/**
 * Blocking keys, policy `blocking-v1`.
 *
 *   - Researcher (mention) keys: for a normalized name with tokens `t1 .. tn` (n >= 2),
 *     `R|<tn>|<first code point of t1>` and `R|<t1>|<first code point of tn>`, so a swapped name
 *     order (family name first) shares a block with the usual order. A one-token name gives
 *     `R|<t1>|`. Empty names give no key.
 *   - Work keys: `W|` plus the first `titleKeyTokens` title tokens that are not stop words, joined
 *     by `_` (fewer when the title is shorter). A title with no such token gives no key.
 */
object BlockingKeys {
  def researcher(normalizedName: String): Vector[String] = {
    val t = normalizedName.split(' ').toVector.filter(_.nonEmpty)
    if (t.isEmpty) Vector.empty
    else if (t.size == 1) Vector(s"R|${t.head}|")
    else {
      val first = TextNormalization.firstCodePoint
      Vector(s"R|${t.last}|${first(t.head)}", s"R|${t.head}|${first(t.last)}").distinct
    }
  }

  def work(normalizedTitle: String, titleKeyTokens: Int): Vector[String] = {
    val t = TextNormalization
      .titleTokens(normalizedTitle)
      .filterNot(TextNormalization.TitleStopWords.contains)
      .take(titleKeyTokens)
    if (t.isEmpty) Vector.empty else Vector("W|" + t.mkString("_"))
  }

  def of(m: BlockMember, titleKeyTokens: Int): Vector[String] =
    if (m.kind == "R") researcher(m.normalizedName) else work(m.normalizedTitle, titleKeyTokens)
}

/**
 * Deterministic match features, policy `match-features-v1`. Every value is a finite Double; a
 * feature whose inputs are missing on either side is omitted rather than defaulted.
 *
 * Researcher pairs: `nameExact`, `nameTokenJaccard`, `surnameEqual`, `firstInitialEqual`,
 * `firstNameEqual`, `orcidEqual`/`orcidConflict` (both present), `openAlexAuthorEqual`/
 * `openAlexAuthorConflict` (both present), `homonymSuffixConflict` (both dblp mentions with
 * different suffixes), `sameSourceRecord`, `sameSource`, `sameWork`, `coauthorOverlap` (count),
 * `coauthorJaccard`, `institutionOverlap` (count, both non-empty), `yearGap` (both known),
 * `venueEqual` (both non-empty), `titleTokenJaccard`.
 *
 * Work pairs: `titleExact`, `titleTokenJaccard`, `yearEqual`/`yearGap` (both known),
 * `venueTokenJaccard` (both non-empty), `authorCountEqual`, `authorCountDiff`,
 * `authorSurnameJaccard`, `doiConflict` (both DOIs present and different), `sameSource`.
 */
object MatchFeatures {
  val PolicyVersion = "match-features-v1"

  def jaccard(a: Set[String], b: Set[String]): Double =
    if (a.isEmpty && b.isEmpty) 0.0 else (a intersect b).size.toDouble / (a union b).size.toDouble

  private def b(x: Boolean): Double = if (x) 1.0 else 0.0

  def researcher(x: BlockMember, y: BlockMember): Map[String, Double] = {
    val tx = TextNormalization.nameTokens(x.normalizedName)
    val ty = TextNormalization.nameTokens(y.normalizedName)
    val sx = x.normalizedName.split(' ').toVector.filter(_.nonEmpty)
    val sy = y.normalizedName.split(' ').toVector.filter(_.nonEmpty)
    val f = Map.newBuilder[String, Double]
    f += "nameExact" -> b(x.normalizedName == y.normalizedName)
    f += "nameTokenJaccard" -> jaccard(tx.toSet, ty.toSet)
    if (sx.nonEmpty && sy.nonEmpty) {
      f += "surnameEqual" -> b(sx.last == sy.last)
      val first = TextNormalization.firstCodePoint
      val len = TextNormalization.codePointLength
      f += "firstInitialEqual" -> b(first(sx.head) == first(sy.head))
      if (sx.size > 1 && sy.size > 1 && len(sx.head) > 1 && len(sy.head) > 1)
        f += "firstNameEqual" -> b(sx.head == sy.head)
    }
    for (a <- x.orcid; c <- y.orcid) {
      f += "orcidEqual" -> b(a == c)
      f += "orcidConflict" -> b(a != c)
    }
    for (a <- x.openAlexAuthorId; c <- y.openAlexAuthorId) {
      f += "openAlexAuthorEqual" -> b(a == c)
      f += "openAlexAuthorConflict" -> b(a != c)
    }
    for (a <- x.homonymSuffix; c <- y.homonymSuffix)
      if (x.source == SourceType.Dblp && y.source == SourceType.Dblp)
        f += "homonymSuffixConflict" -> b(a != c)
    f += "sameSourceRecord" -> b(x.source == y.source && x.sourceRecordId == y.sourceRecordId)
    f += "sameSource" -> b(x.source == y.source)
    f += "sameWork" -> b(x.workId == y.workId)
    val cx = x.coauthors.toSet
    val cy = y.coauthors.toSet
    f += "coauthorOverlap" -> (cx intersect cy).size.toDouble
    f += "coauthorJaccard" -> jaccard(cx, cy)
    if (x.institutionIds.nonEmpty && y.institutionIds.nonEmpty)
      f += "institutionOverlap" ->
        (x.institutionIds.toSet intersect y.institutionIds.toSet).size.toDouble
    for (a <- x.year; c <- y.year) f += "yearGap" -> math.abs(a - c).toDouble
    if (x.normalizedVenue.nonEmpty && y.normalizedVenue.nonEmpty)
      f += "venueEqual" -> b(x.normalizedVenue == y.normalizedVenue)
    f += "titleTokenJaccard" -> jaccard(
      TextNormalization.titleTokens(x.normalizedTitle).toSet,
      TextNormalization.titleTokens(y.normalizedTitle).toSet
    )
    f.result()
  }

  def work(x: BlockMember, y: BlockMember): Map[String, Double] = {
    val f = Map.newBuilder[String, Double]
    f += "titleExact" -> b(x.normalizedTitle == y.normalizedTitle)
    f += "titleTokenJaccard" -> jaccard(
      TextNormalization.titleTokens(x.normalizedTitle).toSet,
      TextNormalization.titleTokens(y.normalizedTitle).toSet
    )
    for (a <- x.year; c <- y.year) {
      f += "yearEqual" -> b(a == c)
      f += "yearGap" -> math.abs(a - c).toDouble
    }
    if (x.normalizedVenue.nonEmpty && y.normalizedVenue.nonEmpty)
      f += "venueTokenJaccard" -> jaccard(
        TextNormalization.titleTokens(x.normalizedVenue).toSet,
        TextNormalization.titleTokens(y.normalizedVenue).toSet
      )
    f += "authorCountEqual" -> b(x.authorCount == y.authorCount)
    f += "authorCountDiff" -> math.abs(x.authorCount - y.authorCount).toDouble
    f += "authorSurnameJaccard" -> jaccard(x.authorSurnames.toSet, y.authorSurnames.toSet)
    for (a <- x.doi; c <- y.doi) f += "doiConflict" -> b(a != c)
    f += "sameSource" -> b(x.source == y.source)
    f.result()
  }

  def of(x: BlockMember, y: BlockMember): Map[String, Double] =
    if (x.kind == "R") researcher(x, y) else work(x, y)
}

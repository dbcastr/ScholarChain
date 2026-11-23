package scholarchain.er.features

import scholarchain.core.model.SourceType
import scholarchain.er.ids.ExactIds
import scholarchain.er.ids.ExactIds.{Agreement, Scheme}
import scholarchain.er.input.{MatchContext, MentionView, WorkView}
import scholarchain.er.text.{NameVariants, Normalize, PersonName, Similarity}

/**
 * Source reliability priors (part of feature policy `er-features-v1`), in [0, 1]: how much a
 * source's author lists and identifiers are curated. dblp and ORCID are curated or owner-asserted;
 * Crossref is publisher-deposited; OpenAlex is algorithmically assembled; OpenCitations carries no
 * author data. These are priors, not evaluated values.
 */
object SourceReliability {
  val Version = "source-reliability-v1"
  val table: Map[SourceType, Double] = Map(
    SourceType.Dblp -> 0.95,
    SourceType.Orcid -> 0.95,
    SourceType.Crossref -> 0.85,
    SourceType.OpenAlex -> 0.75,
    SourceType.OpenCitations -> 0.6
  )
  def of(s: SourceType): Double = table(s)
}

/**
 * Feature names of policy `er-features-v2`. A feature whose inputs are missing on either side is
 * omitted, never defaulted; booleans are 0 or 1.
 *
 * v2 (Phase 05 repair) adds `name.variantCompatible` (rule `NameVariants`, `er-name-compat-v1`);
 * every v1 feature keeps its definition.
 */
object F {
  val PolicyVersion = "er-features-v2"

  // Researcher-name similarity and initials
  val NameExact = "name.exact"
  val NameTokenJaccard = "name.tokenJaccard"
  val NameJaroWinkler = "name.jaroWinkler"
  val FamilyEqual = "name.familyEqual"
  val GivenCompatible = "name.givenCompatible"
  val InitialsEqual = "name.initialsEqual"
  val FullGivenConflict = "name.fullGivenConflict"
  val OrderSwapped = "name.orderSwapped"
  val NameVariantCompatible = "name.variantCompatible"
  // Author order (same work only)
  val PositionEqual = "order.positionEqual"
  val RelativePositionGap = "order.relativePositionGap"
  val CounterpartsOnOtherRecord = "order.counterpartsOnOtherRecord"
  val CounterpartElsewhere = "order.counterpartElsewhere"
  // Coauthor overlap
  val CoauthorOverlap = "coauthor.overlap"
  val CoauthorJaccard = "coauthor.jaccard"
  // Affiliation compatibility
  val InstitutionOverlap = "affiliation.institutionOverlap"
  val InstitutionDisjoint = "affiliation.institutionDisjoint"
  // ORCID and external identifiers
  val OrcidEqual = "id.orcidEqual"
  val OrcidConflict = "id.orcidConflict"
  val OpenAlexAuthorEqual = "id.openAlexAuthorEqual"
  val OpenAlexAuthorConflict = "id.openAlexAuthorConflict"
  val DblpHomonymEqual = "id.dblpHomonymEqual"
  val DblpHomonymConflict = "id.dblpHomonymConflict"
  val OrcidProfileSharedClaim = "id.orcidProfileSharedClaim"
  val OrcidProfileDistinctClaims = "id.orcidProfileDistinctClaims"
  // Record structure
  val SameWork = "work.sameWork"
  val SameSourceRecord = "work.sameSourceRecord"
  val SameSource = "work.sameSource"
  // Title, year, venue
  val TitleExact = "title.exact"
  val TitleTokenJaccard = "title.tokenJaccard"
  val TitleJaroWinkler = "title.jaroWinkler"
  val YearGap = "year.gap"
  val YearEqual = "year.equal"
  val VenueEqual = "venue.equal"
  val VenueTokenJaccard = "venue.tokenJaccard"
  // Citation neighbourhood
  val CitationLinked = "citation.linked"
  val CitationNeighbourJaccard = "citation.neighbourJaccard"
  // Source reliability
  val SourceReliabilityMin = "source.reliabilityMin"
  // Work-only
  val AuthorSurnameJaccard = "authors.surnameJaccard"
  val AuthorCountGap = "authors.countGap"
  val AuthorSequenceEqual = "authors.sequenceEqual"
  def idEqual(s: Scheme): String = s"id.${s.key}Equal"
  def idConflict(s: Scheme): String = s"id.${s.key}Conflict"
}

/** Deterministic feature functions. Pure: inputs are read-only views. */
object Features {
  private def b(x: Boolean): Double = if (x) 1.0 else 0.0

  private val ZeroBox: AnyRef = java.lang.Double.valueOf(0.0)
  private val OneBox: AnyRef = java.lang.Double.valueOf(1.0)

  /**
   * The same feature map with every +0.0 and 1.0 value held by one shared box. Keys, values and
   * equality are unchanged. A decision keeps its feature map until the run ends and most values are
   * 0/1 flags, so sharing the boxes saves memory at the 10K and 50K scales.
   */
  private def sharedBoxes(m: Map[String, Double]): Map[String, Double] =
    m.map { case (k, v) =>
      (
        k,
        if (v == 1.0) OneBox
        else if (java.lang.Double.doubleToRawLongBits(v) == 0L) ZeroBox
        else java.lang.Double.valueOf(v)
      )
    }.asInstanceOf[Map[String, Double]]

  /**
   * Coauthor overlap: the size of a greedy one-to-one matching between the two coauthor lists in
   * which matched names are compatible (`J. Doe` matches `Jane Doe`). Exact names are matched first
   * so an initial cannot take an exact name's partner.
   */
  def coauthorMatches(xs: Vector[PersonName], ys: Vector[PersonName]): Int = {
    val free = scala.collection.mutable.ArrayBuffer.from(ys)
    var n = 0
    val (exact, rest) = xs.partition(x => ys.exists(_.normalized == x.normalized))
    (exact ++ rest).foreach { x =>
      val i = {
        val e = free.indexWhere(_.normalized == x.normalized)
        if (e >= 0) e else free.indexWhere(y => PersonName.compatible(x, y))
      }
      if (i >= 0) {
        free.remove(i)
        n += 1
      }
    }
    n
  }

  /** Number of names on a record compatible with `n`, and their 1-based positions. */
  private def compatiblePositions(n: PersonName, names: Vector[PersonName]): Vector[Int] =
    names.zipWithIndex.collect { case (o, i) if PersonName.compatible(n, o) => i + 1 }

  private def workCommon(
      f: scala.collection.mutable.Builder[(String, Double), Map[String, Double]],
      x: WorkView,
      y: WorkView,
      ctx: MatchContext
  ): Unit = {
    f += F.TitleTokenJaccard -> Similarity.jaccard(x.titleTokens, y.titleTokens)
    if (x.normalizedTitle.nonEmpty && y.normalizedTitle.nonEmpty) {
      f += F.TitleExact -> b(x.normalizedTitle == y.normalizedTitle)
      f += F.TitleJaroWinkler -> Similarity.jaroWinkler(x.normalizedTitle, y.normalizedTitle)
    }
    for (p <- x.record.year; q <- y.record.year) {
      f += F.YearGap -> math.abs(p - q).toDouble
      f += F.YearEqual -> b(p == q)
    }
    if (x.normalizedVenue.nonEmpty && y.normalizedVenue.nonEmpty) {
      f += F.VenueEqual -> b(x.normalizedVenue == y.normalizedVenue)
      f += F.VenueTokenJaccard -> Similarity.jaccard(
        Normalize.contentTokens(x.normalizedVenue).toSet,
        Normalize.contentTokens(y.normalizedVenue).toSet
      )
    }
    if (ctx.hasCitations) {
      val nx = ctx.citationNeighbours.getOrElse(x.record.workId, Set.empty)
      val ny = ctx.citationNeighbours.getOrElse(y.record.workId, Set.empty)
      if (nx.nonEmpty || ny.nonEmpty) {
        f += F.CitationLinked -> b(nx.contains(y.record.workId) || ny.contains(x.record.workId))
        f += F.CitationNeighbourJaccard -> Similarity.jaccard(nx, ny)
      }
    }
    f += F.SourceReliabilityMin ->
      math.min(SourceReliability.of(x.record.source), SourceReliability.of(y.record.source))
    f += F.SameSource -> b(x.record.source == y.record.source)
    ()
  }

  /** Researcher-pair features over two joined mentions. */
  def researcher(x: MentionView, y: MentionView, ctx: MatchContext): Map[String, Double] = {
    val f = Map.newBuilder[String, Double]
    val nx = x.name
    val ny = y.name
    if (!nx.isEmpty && !ny.isEmpty) {
      f += F.NameExact -> b(nx.normalized == ny.normalized)
      f += F.NameTokenJaccard -> Similarity.jaccard(nx.tokens.toSet, ny.tokens.toSet)
      f += F.NameJaroWinkler -> Similarity.jaroWinkler(nx.normalized, ny.normalized)
      f += F.FamilyEqual -> b(nx.familyKey == ny.familyKey)
      f += F.OrderSwapped -> b(PersonName.sameTokensReordered(nx, ny))
      f += F.NameVariantCompatible -> b(NameVariants.compatible(nx, ny))
      PersonName.givenCompatible(nx, ny).foreach(c => f += F.GivenCompatible -> b(c))
      if (nx.givenNames.nonEmpty && ny.givenNames.nonEmpty) {
        f += F.InitialsEqual -> b(nx.initials == ny.initials)
        f += F.FullGivenConflict -> b(PersonName.fullGivenConflict(nx, ny))
      }
    }
    val mx = x.mention
    val my = y.mention
    val sameRecord = mx.source == my.source && mx.sourceRecordId == my.sourceRecordId
    val sameWork = mx.workId == my.workId
    f += F.SameSourceRecord -> b(sameRecord)
    f += F.SameWork -> b(sameWork)
    if (sameWork && !sameRecord) {
      val nxAuthors = x.work.authorNames.size.max(1).toDouble
      val nyAuthors = y.work.authorNames.size.max(1).toDouble
      f += F.PositionEqual -> b(mx.position == my.position)
      f += F.RelativePositionGap ->
        math.abs((mx.position - 1) / nxAuthors - (my.position - 1) / nyAuthors)
      val onY = compatiblePositions(nx, y.work.authorNames)
      val onX = compatiblePositions(ny, x.work.authorNames)
      f += F.CounterpartsOnOtherRecord -> math.max(onY.size, onX.size).toDouble
      val elsewhere = (onY.size == 1 && onY.head != my.position) ||
        (onX.size == 1 && onX.head != mx.position)
      f += F.CounterpartElsewhere -> b(elsewhere)
    }
    val cx = x.coauthors.filterNot(_.isEmpty).distinctBy(_.normalized)
    val cy = y.coauthors.filterNot(_.isEmpty).distinctBy(_.normalized)
    if (cx.nonEmpty && cy.nonEmpty) {
      // Coauthors shared by two mentions of one work are the work's own author list, not
      // independent evidence; the overlap is still recorded, and the policy discounts it.
      val shared = coauthorMatches(cx, cy)
      f += F.CoauthorOverlap -> shared.toDouble
      f += F.CoauthorJaccard -> shared.toDouble / (cx.size + cy.size - shared).toDouble
    }
    if (mx.institutionIds.nonEmpty && my.institutionIds.nonEmpty) {
      val overlap = (mx.institutionIds.toSet intersect my.institutionIds.toSet).size
      f += F.InstitutionOverlap -> overlap.toDouble
      f += F.InstitutionDisjoint -> b(overlap == 0)
    }
    for (p <- mx.orcid; q <- my.orcid) {
      f += F.OrcidEqual -> b(p == q)
      f += F.OrcidConflict -> b(p != q)
    }
    for (p <- mx.openAlexAuthorId; q <- my.openAlexAuthorId) {
      f += F.OpenAlexAuthorEqual -> b(p == q)
      f += F.OpenAlexAuthorConflict -> b(p != q)
    }
    if (mx.source == SourceType.Dblp && my.source == SourceType.Dblp)
      for (p <- nx.homonymSuffix; q <- ny.homonymSuffix) {
        f += F.DblpHomonymEqual -> b(p == q)
        f += F.DblpHomonymConflict -> b(p != q)
      }
    if (x.orcidProfileClaims.nonEmpty && y.orcidProfileClaims.nonEmpty) {
      val shared = (x.orcidProfileClaims intersect y.orcidProfileClaims).nonEmpty
      f += F.OrcidProfileSharedClaim -> b(shared)
      f += F.OrcidProfileDistinctClaims -> b(!shared)
    }
    workCommon(f, x.work, y.work, ctx)
    sharedBoxes(f.result())
  }

  /** Work-pair features over two work views. */
  def work(x: WorkView, y: WorkView, ctx: MatchContext): Map[String, Double] = {
    val f = Map.newBuilder[String, Double]
    (ExactIds.Scheme.authoritative :+ ExactIds.Scheme.DblpKey).foreach { s =>
      ExactIds.compare(
        x.exactIds.getOrElse(s, Set.empty),
        y.exactIds.getOrElse(s, Set.empty)
      ) match {
        case Agreement.Equal =>
          f += F.idEqual(s) -> 1.0
          f += F.idConflict(s) -> 0.0
        case Agreement.Disagree =>
          f += F.idEqual(s) -> 0.0
          f += F.idConflict(s) -> 1.0
        case Agreement.Absent => ()
      }
    }
    val sx = x.authorNames.map(_.familyKey).filter(_.nonEmpty)
    val sy = y.authorNames.map(_.familyKey).filter(_.nonEmpty)
    if (sx.nonEmpty && sy.nonEmpty) {
      f += F.AuthorSurnameJaccard -> Similarity.jaccard(sx.toSet, sy.toSet)
      f += F.AuthorSequenceEqual -> b(sx == sy)
    }
    f += F.AuthorCountGap -> math.abs(x.authorNames.size - y.authorNames.size).toDouble
    workCommon(f, x, y, ctx)
    sharedBoxes(f.result())
  }
}

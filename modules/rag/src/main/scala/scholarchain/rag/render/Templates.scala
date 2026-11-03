package scholarchain.rag.render

import scholarchain.core.ids.{
  CoauthorEdgeId, IdOrdering, InstitutionId, ResearcherId, TopicId, WorkId
}
import scholarchain.core.model.TimeWindow
import scholarchain.rag.text.{ExactMetricGuard, RenderedText, TextBuilder, TextNormalization}

/** A versioned template: its ID (the unit's `summaryVersion`) and the document type it renders. */
final case class TemplateSpec(templateId: String, documentType: String)

/**
 * One rendered semantic document, ready to become a storage `TextUnit`: identity, window,
 * community, evidence references (the IDs actually rendered, which also feed the vector metadata
 * facets), the rendered text with its literal spans, the input provenance, and the lists that were
 * cut to the template bounds.
 */
final case class Rendering(
    template: TemplateSpec,
    entityId: String,
    window: Option[TimeWindow],
    communityId: Option[String],
    metricVersion: String,
    evidenceRefs: Vector[String],
    text: RenderedText,
    provenance: RenderProvenance,
    truncatedLists: Vector[String]
)

/**
 * Deterministic rendering templates (template set `rag-templates-v1`).
 *
 * Determinism rules, all tested:
 *   - Same input, byte-identical output. Inputs are canonicalized first, so a permutation of any
 *     input list renders the same bytes.
 *   - Every source string passes [[TextNormalization.literal]] (`text-normalization-v1`: NFC,
 *     controls and format characters to spaces, whitespace collapsed) with a fixed code-point bound
 *     per field; double quotes inside titles become single quotes, so a title cannot close its
 *     quotation.
 *   - Lists are deduplicated by ID (the smallest normalized name wins on a duplicate ID), sorted
 *     (names: by normalized name, then ID, under the core IdOrdering; works: year descending with
 *     unknown years last, then title, then ID), and cut to the template bound; the cut is reported
 *     in [[Rendering.truncatedLists]].
 *   - Template text is ASCII without digits; numbers appear only as years.
 *   - Inputs carry no metric values, and every rendering passes [[ExactMetricGuard.checkRendered]];
 *     collaboration renderings end with a fixed sentence that points exact values to the graph and
 *     metric stores.
 *   - The rendered text is at most [[MaxRenderedCodePoints]] code points, far below the embedding
 *     model's 50,000-character input limit, so renderings are never chunked.
 */
object Templates {
  val TemplateSetVersion = "rag-templates-v1"

  val ResearcherProfile = TemplateSpec("researcher-profile-template-v1", "researcher-profile")
  val CommunityProfile = TemplateSpec("community-profile-template-v1", "community-summary")
  val CollaborationPath = TemplateSpec("collaboration-path-template-v1", "collaboration-path")
  val WorkSummary = TemplateSpec("work-summary-template-v1", "work-summary")
  val TopicSummary = TemplateSpec("topic-summary-template-v1", "topic-summary")
  val InstitutionSummary = TemplateSpec("institution-summary-template-v1", "institution-summary")

  val All: Vector[TemplateSpec] = Vector(
    ResearcherProfile,
    CommunityProfile,
    CollaborationPath,
    WorkSummary,
    TopicSummary,
    InstitutionSummary
  )

  /** `metricVersion` of renderings that rely on no metric record at all. */
  val NoMetrics = "no-metrics"

  val MaxNameCodePoints = 120
  val MaxTitleCodePoints = 300
  val MaxVenueCodePoints = 160
  val MaxIdCodePoints = 200
  val MaxCountryCodePoints = 16
  val MaxTopics = 8
  val MaxInstitutions = 6
  val MaxWorks = 5
  val MaxCoauthors = 8
  val MaxMembers = 10
  val MaxResearchers = 8
  val MaxPathHops = 10
  val MaxRenderedCodePoints = 8000

  val CollaborationAuthority =
    "Descriptive context only. Exact counts, paths, components, communities, bridge and k-core " +
      "values are in the graph and metric stores."
  val CommunityAuthority =
    "Descriptive context only. Membership, size, internal and cross-community links, bridge and " +
      "k-core values are in the graph and metric stores."
  val PathAuthority =
    "Descriptive rendering of a verified path. The authoritative path, its length and its edges " +
      "are in the graph store."

  private val VersionToken = "[A-Za-z0-9][A-Za-z0-9._:-]{0,63}"

  private def isLocalId(s: String): Boolean =
    s != null && s.nonEmpty && s.length <= 256 && !s.exists(c => c.isWhitespace || c.isControl)

  // ---- canonicalized literals --------------------------------------------------------------

  private final case class Name(id: String, text: String)
  private final case class Work(id: String, title: String, year: Option[Int], venue: Option[String])

  private final class Errors {
    private val b = Vector.newBuilder[String]
    def add(e: String): Unit = { b += e; () }
    def result: Vector[String] = b.result()
  }

  private def lit(errs: Errors, path: String, raw: String, max: Int): Option[String] =
    TextNormalization.literal(raw, max) match {
      case Right(v) => Some(v)
      case Left(e) => errs.add(s"$path: $e"); None
    }

  private def checkYear(errs: Errors, path: String, y: Int): Unit =
    if (y < 1000 || y > 2999) errs.add(s"$path: year $y outside 1000..2999")

  private def checkWindow(errs: Errors, w: TimeWindow): Unit =
    if (w == null) errs.add("window missing")
    else {
      checkYear(errs, "window.startYear", w.startYear)
      checkYear(errs, "window.endYear", w.endYear)
      if (w.startYear > w.endYear) errs.add("window start year exceeds end year")
    }

  private def names(
      errs: Errors,
      path: String,
      refs: Vector[NamedRef],
      valid: String => Boolean,
      max: Int,
      truncated: scala.collection.mutable.Builder[String, Vector[String]]
  ): Vector[Name] =
    if (refs == null) { errs.add(s"$path missing"); Vector.empty }
    else {
      val parsed = refs.zipWithIndex.flatMap { case (r, i) =>
        if (r == null) { errs.add(s"$path[$i] missing"); None }
        else if (!valid(r.id)) { errs.add(s"$path[$i]: malformed ID '${r.id}'"); None }
        else lit(errs, s"$path[$i].name", r.name, MaxNameCodePoints).map(Name(r.id, _))
      }
      val byId = parsed.groupBy(_.id).values.map(_.minBy(_.text)(IdOrdering)).toVector
      val sorted = byId.sortBy(n => (n.text, n.id))(Ordering.Tuple2(IdOrdering, IdOrdering))
      if (sorted.size > max) truncated += s"$path: ${sorted.size} -> $max"
      sorted.take(max)
    }

  private def quoteSafe(s: String): String = s.replace('"', '\'')

  private def workRef(errs: Errors, path: String, w: WorkRef): Option[Work] =
    if (w == null) { errs.add(s"$path missing"); None }
    else if (!WorkId.isValid(w.workId)) {
      errs.add(s"$path: malformed work ID '${w.workId}'"); None
    } else if (w.year == null || w.venue == null) { errs.add(s"$path: use None, not null"); None }
    else {
      w.year.foreach(checkYear(errs, s"$path.year", _))
      val title = lit(errs, s"$path.title", w.title, MaxTitleCodePoints).map(quoteSafe)
      val venue = w.venue.map(v => lit(errs, s"$path.venue", v, MaxVenueCodePoints))
      title.flatMap(t =>
        if (venue.exists(_.isEmpty)) None else Some(Work(w.workId, t, w.year, venue.flatten))
      )
    }

  private val workOrdering: Ordering[Work] = new Ordering[Work] {
    def compare(a: Work, b: Work): Int = {
      val ya = a.year.map(-_).getOrElse(Int.MaxValue)
      val yb = b.year.map(-_).getOrElse(Int.MaxValue)
      if (ya != yb) Integer.compare(ya, yb)
      else {
        val t = IdOrdering.compare(a.title, b.title)
        if (t != 0) t else IdOrdering.compare(a.id, b.id)
      }
    }
  }

  private def works(
      errs: Errors,
      path: String,
      refs: Vector[WorkRef],
      truncated: scala.collection.mutable.Builder[String, Vector[String]]
  ): Vector[Work] =
    if (refs == null) { errs.add(s"$path missing"); Vector.empty }
    else {
      val parsed = refs.zipWithIndex.flatMap { case (w, i) => workRef(errs, s"$path[$i]", w) }
      val byId = parsed.groupBy(_.id).values.map(_.min(workOrdering)).toVector
      val sorted = byId.sorted(workOrdering)
      if (sorted.size > MaxWorks) truncated += s"$path: ${sorted.size} -> $MaxWorks"
      sorted.take(MaxWorks)
    }

  // ---- shared sentences ----------------------------------------------------------------------

  private def nameList(b: TextBuilder, label: String, xs: Vector[Name], none: String): Unit =
    if (xs.isEmpty) { b.fixed(s" $label: $none."); () }
    else {
      b.fixed(s" $label: ")
      b.list(xs, "; ")(n => { b.literal(n.text); () })
      b.fixed(".")
      ()
    }

  private def workList(b: TextBuilder, label: String, xs: Vector[Work]): Unit =
    if (xs.isEmpty) { b.fixed(s" $label: none recorded."); () }
    else {
      b.fixed(s" $label: ")
      b.list(xs, "; ") { w =>
        b.fixed("\"").literal(w.title).fixed("\"")
        (w.year, w.venue) match {
          case (Some(y), Some(v)) => b.fixed(" (").year(y).fixed(", ").literal(v).fixed(")")
          case (Some(y), None) => b.fixed(" (").year(y).fixed(")")
          case (None, Some(v)) => b.fixed(" (").literal(v).fixed(")")
          case (None, None) => ()
        }
        ()
      }
      b.fixed(".")
      ()
    }

  private def window(b: TextBuilder, w: TimeWindow): Unit = {
    b.fixed(" Analysis window ").year(w.startYear).fixed(" to ").year(w.endYear).fixed(".")
    ()
  }

  private def checkVersion(errs: Errors, v: String): Unit =
    if (v == null || !v.matches(VersionToken)) errs.add(s"metricVersion '$v' is not a token")

  private def finish(
      errs: Errors,
      template: TemplateSpec,
      entityId: String,
      windowOpt: Option[TimeWindow],
      communityId: Option[String],
      metricVersion: String,
      refs: Vector[String],
      provenance: RenderProvenance,
      truncated: Vector[String]
  )(text: => RenderedText): Either[Vector[String], Rendering] = {
    RenderProvenance.validate(provenance).foreach(errs.add)
    if (errs.result.nonEmpty) Left(errs.result)
    else {
      val r = text
      val length = TextNormalization.codePointLength(r.text)
      val findings = ExactMetricGuard.checkRendered(r)
      if (length > MaxRenderedCodePoints)
        Left(Vector(s"rendered text has $length code points (max $MaxRenderedCodePoints)"))
      else if (findings.nonEmpty)
        Left(findings.map(f => s"exact-metric guard: ${f.kind} near '${f.excerpt}'"))
      else
        Right(
          Rendering(
            template,
            entityId,
            windowOpt,
            communityId,
            metricVersion,
            IdOrdering.canonicalSet(refs),
            r,
            provenance,
            truncated
          )
        )
    }
  }

  // ---- templates -----------------------------------------------------------------------------

  def render(input: RenderInput): Either[Vector[String], Rendering] = input match {
    case i: ResearcherProfileInput => researcher(i)
    case i: CommunityProfileInput => community(i)
    case i: CollaborationPathInput => path(i)
    case i: WorkSummaryInput => work(i)
    case i: TopicSummaryInput => topic(i)
    case i: InstitutionSummaryInput => institution(i)
  }

  /** `researcher-profile-template-v1`. */
  def researcher(in: ResearcherProfileInput): Either[Vector[String], Rendering] = {
    val errs = new Errors
    val cut = Vector.newBuilder[String]
    if (!ResearcherId.isValid(in.researcherId))
      errs.add(s"researcherId '${in.researcherId}' is malformed")
    checkWindow(errs, in.window)
    checkVersion(errs, in.metricVersion)
    if (in.communityId == null || in.communityId.exists(c => !isLocalId(c)))
      errs.add("communityId must be None or an ID without whitespace")
    val display = lit(
      errs,
      "displayName",
      Option(in.displayName).flatten.getOrElse(in.researcherId),
      MaxNameCodePoints
    )
    val id = lit(errs, "researcherId", in.researcherId, MaxIdCodePoints)
    val topics = names(errs, "topics", in.topics, TopicId.isValid, MaxTopics, cut)
    val insts =
      names(errs, "institutions", in.institutions, InstitutionId.isValid, MaxInstitutions, cut)
    val ws = works(errs, "works", in.works, cut)
    val coauthors =
      names(errs, "coauthors", in.coauthors, ResearcherId.isValid, MaxCoauthors, cut)
        .filterNot(_.id == in.researcherId)
    finish(
      errs,
      ResearcherProfile,
      in.researcherId,
      Option(in.window),
      Option(in.communityId).flatten,
      in.metricVersion,
      Vector(in.researcherId) ++ topics.map(_.id) ++ insts.map(_.id) ++ ws.map(_.id),
      in.provenance,
      cut.result()
    ) {
      val b = new TextBuilder(ResearcherProfile.templateId)
      b.fixed("Researcher profile: ").literal(display.get).fixed(" (").literal(id.get).fixed(").")
      window(b, in.window)
      nameList(b, "Research topics", topics, "none recorded")
      nameList(b, "Institutions", insts, "none recorded")
      workList(b, "Representative works", ws)
      nameList(b, "Example coauthors in this window", coauthors, "none recorded")
      b.fixed(" ").fixed(CollaborationAuthority)
      b.build
    }
  }

  /** `community-profile-template-v1`. */
  def community(in: CommunityProfileInput): Either[Vector[String], Rendering] = {
    val errs = new Errors
    val cut = Vector.newBuilder[String]
    if (!isLocalId(in.communityId)) errs.add(s"communityId '${in.communityId}' is malformed")
    checkWindow(errs, in.window)
    checkVersion(errs, in.metricVersion)
    val id = lit(errs, "communityId", in.communityId, MaxIdCodePoints)
    val members = names(errs, "members", in.members, ResearcherId.isValid, MaxMembers, cut)
    val topics = names(errs, "topics", in.topics, TopicId.isValid, MaxTopics, cut)
    val insts =
      names(errs, "institutions", in.institutions, InstitutionId.isValid, MaxInstitutions, cut)
    val ws = works(errs, "works", in.works, cut)
    finish(
      errs,
      CommunityProfile,
      in.communityId,
      Option(in.window),
      Option(in.communityId),
      in.metricVersion,
      Vector(in.communityId) ++ members.map(_.id) ++ topics.map(_.id) ++ insts.map(_.id) ++
        ws.map(_.id),
      in.provenance,
      cut.result()
    ) {
      val b = new TextBuilder(CommunityProfile.templateId)
      b.fixed("Collaboration community profile: ").literal(id.get).fixed(".")
      window(b, in.window)
      nameList(b, "Example members", members, "none recorded")
      nameList(b, "Topics among members", topics, "none recorded")
      nameList(b, "Institutions among members", insts, "none recorded")
      workList(b, "Representative works", ws)
      b.fixed(" ").fixed(CommunityAuthority)
      b.build
    }
  }

  /** `collaboration-path-template-v1`. Path order is kept: it is the path. */
  def path(in: CollaborationPathInput): Either[Vector[String], Rendering] = {
    val errs = new Errors
    if (!isLocalId(in.pathId)) errs.add(s"pathId '${in.pathId}' is malformed")
    checkWindow(errs, in.window)
    checkVersion(errs, in.metricVersion)
    val rs = Option(in.researchers).getOrElse(Vector.empty)
    val hs = Option(in.hops).getOrElse(Vector.empty)
    if (rs.size < 2) errs.add("a path needs at least two researchers")
    if (hs.size != rs.size - 1) errs.add(s"${hs.size} hops for ${rs.size} researchers")
    if (hs.size > MaxPathHops) errs.add(s"${hs.size} hops exceed the template bound $MaxPathHops")
    if (rs.map(r => Option(r).map(_.id)).distinct.size != rs.size)
      errs.add("a path visits each researcher once")
    val pathNames = rs.zipWithIndex.flatMap { case (r, i) =>
      if (r == null || !ResearcherId.isValid(r.id)) {
        errs.add(s"researchers[$i]: malformed researcher ID"); None
      } else lit(errs, s"researchers[$i].name", r.name, MaxNameCodePoints).map(Name(r.id, _))
    }
    val hopWorks = hs.zipWithIndex.map { case (h, i) =>
      if (h == null || !CoauthorEdgeId.isValid(h.edgeId)) {
        errs.add(s"hops[$i]: malformed coauthor edge ID"); None
      } else if (h.supportingWork == null) {
        errs.add(s"hops[$i].supportingWork: use None, not null"); None
      } else h.supportingWork.flatMap(w => workRef(errs, s"hops[$i].supportingWork", w))
    }
    val pid = lit(errs, "pathId", in.pathId, MaxIdCodePoints)
    finish(
      errs,
      CollaborationPath,
      in.pathId,
      Option(in.window),
      None,
      in.metricVersion,
      Vector(in.pathId) ++ rs.map(_.id) ++ hs.map(_.edgeId) ++ hopWorks.flatten.map(_.id),
      in.provenance,
      Vector.empty
    ) {
      val b = new TextBuilder(CollaborationPath.templateId)
      b.fixed("Collaboration path (").literal(pid.get).fixed(") from ")
      b.literal(pathNames.head.text).fixed(" to ").literal(pathNames.last.text).fixed(".")
      window(b, in.window)
      b.fixed(" Route: ")
      b.list(pathNames, " -> ")(n => { b.literal(n.text); () })
      b.fixed(". Links: ")
      b.list(pathNames.zip(pathNames.tail).zip(hopWorks), "; ") { case ((a, z), w) =>
        b.literal(a.text).fixed(" and ").literal(z.text)
        w match {
          case Some(work) =>
            b.fixed(" coauthored \"").literal(work.title).fixed("\"")
            work.year.foreach(y => b.fixed(" (").year(y).fixed(")"))
          case None => b.fixed(" share a recorded coauthorship")
        }
        ()
      }
      b.fixed(". ").fixed(PathAuthority)
      b.build
    }
  }

  /** `work-summary-template-v1` (representative-paper summary). */
  def work(in: WorkSummaryInput): Either[Vector[String], Rendering] = {
    val errs = new Errors
    val cut = Vector.newBuilder[String]
    val w = workRef(errs, "work", in.work)
    val authors = names(errs, "authors", in.authors, ResearcherId.isValid, MaxResearchers, cut)
    val topics = names(errs, "topics", in.topics, TopicId.isValid, MaxTopics, cut)
    finish(
      errs,
      WorkSummary,
      Option(in.work).map(_.workId).orNull,
      None,
      None,
      NoMetrics,
      Option(in.work).map(_.workId).toVector ++ authors.map(_.id) ++ topics.map(_.id),
      in.provenance,
      cut.result()
    ) {
      val work = w.get
      val b = new TextBuilder(WorkSummary.templateId)
      b.fixed("Representative paper: \"").literal(work.title).fixed("\".")
      work.year match {
        case Some(y) => b.fixed(" Year: ").year(y).fixed(".")
        case None => b.fixed(" Year: not recorded.")
      }
      work.venue match {
        case Some(v) => b.fixed(" Venue: ").literal(v).fixed(".")
        case None => b.fixed(" Venue: not recorded.")
      }
      nameList(b, "Authors", authors, "none resolved")
      nameList(b, "Topics", topics, "none recorded")
      b.build
    }
  }

  /** `topic-summary-template-v1`. */
  def topic(in: TopicSummaryInput): Either[Vector[String], Rendering] = {
    val errs = new Errors
    val cut = Vector.newBuilder[String]
    val t = Option(in.topic)
    if (!t.exists(x => TopicId.isValid(x.id))) errs.add("topic: malformed topic ID")
    val name = t.flatMap(x => lit(errs, "topic.name", x.name, MaxNameCodePoints))
    val ws = works(errs, "works", in.works, cut)
    val rs = names(errs, "researchers", in.researchers, ResearcherId.isValid, MaxResearchers, cut)
    val insts =
      names(errs, "institutions", in.institutions, InstitutionId.isValid, MaxInstitutions, cut)
    finish(
      errs,
      TopicSummary,
      t.map(_.id).orNull,
      None,
      None,
      NoMetrics,
      t.map(_.id).toVector ++ ws.map(_.id) ++ rs.map(_.id) ++ insts.map(_.id),
      in.provenance,
      cut.result()
    ) {
      val b = new TextBuilder(TopicSummary.templateId)
      b.fixed("Topic: ").literal(name.get).fixed(".")
      workList(b, "Example works", ws)
      nameList(b, "Researchers working on this topic", rs, "none recorded")
      nameList(b, "Institutions active in this topic", insts, "none recorded")
      b.build
    }
  }

  /** `institution-summary-template-v1`. */
  def institution(in: InstitutionSummaryInput): Either[Vector[String], Rendering] = {
    val errs = new Errors
    val cut = Vector.newBuilder[String]
    val inst = Option(in.institution)
    if (!inst.exists(x => InstitutionId.isValid(x.id))) errs.add("institution: malformed ID")
    val name = inst.flatMap(x => lit(errs, "institution.name", x.name, MaxNameCodePoints))
    val country =
      if (in.countryCode == null) { errs.add("countryCode: use None, not null"); None }
      else in.countryCode.flatMap(c => lit(errs, "countryCode", c, MaxCountryCodePoints))
    val topics = names(errs, "topics", in.topics, TopicId.isValid, MaxTopics, cut)
    val rs = names(errs, "researchers", in.researchers, ResearcherId.isValid, MaxResearchers, cut)
    val ws = works(errs, "works", in.works, cut)
    finish(
      errs,
      InstitutionSummary,
      inst.map(_.id).orNull,
      None,
      None,
      NoMetrics,
      inst.map(_.id).toVector ++ topics.map(_.id) ++ rs.map(_.id) ++ ws.map(_.id),
      in.provenance,
      cut.result()
    ) {
      val b = new TextBuilder(InstitutionSummary.templateId)
      b.fixed("Institution: ").literal(name.get)
      country.foreach(c => b.fixed(" (").literal(c).fixed(")"))
      b.fixed(".")
      nameList(b, "Research topics of affiliated researchers", topics, "none recorded")
      nameList(b, "Affiliated researchers (examples)", rs, "none recorded")
      workList(b, "Representative works", ws)
      b.build
    }
  }
}

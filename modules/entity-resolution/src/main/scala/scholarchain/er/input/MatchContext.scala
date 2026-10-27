package scholarchain.er.input

import scholarchain.core.model.{
  AuthorMention,
  SourceType,
  WorkRecord
}
import scholarchain.er.ids.ExactIds
import scholarchain.er.text.{Normalize, PersonName}

/** A work as one source record describes it, with its comparison keys precomputed. */
final case class WorkView(
    record: WorkRecord,
    normalizedTitle: String,
    titleTokens: Set[String],
    normalizedVenue: String,
    exactIds: Map[ExactIds.Scheme, Set[String]],
    authorNames: Vector[PersonName]
)

/** One author mention with its work and the evidence joined to it. */
final case class MentionView(
    mention: AuthorMention,
    name: PersonName,
    work: WorkView,
    /** Other authors' names on the same source record (folded, in author order). */
    coauthors: Vector[PersonName],
    /** ORCID profiles that list this mention's work DOI and have a compatible name. */
    orcidProfileClaims: Set[String]
)

/**
 * Read-only indexes over one run's inputs, used by the feature functions. Built once; the resolver
 * never mutates source records.
 */
final class MatchContext(inputs: ExportInputs) {

  private def view(w: WorkRecord): WorkView =
    WorkView(
      w,
      Normalize.title(w.title),
      Normalize.contentTokens(Normalize.title(w.title)).toSet,
      Normalize.title(w.venueName.getOrElse("")),
      ExactIds.ofWork(w),
      w.authors.sortBy(_.position).map(m => PersonName.parse(m.rawName))
    )

  /** Works keyed by `(source, sourceRecordId)`: one view per source record. */
  val worksByRecord: Map[(SourceType, String), WorkView] =
    inputs.works.map(w => (w.source, w.sourceRecordId) -> view(w)).toMap

  /** ORCID profiles: (orcid, names) per work DOI they list. */
  private val orcidProfilesByDoi: Map[String, Vector[(String, Vector[PersonName])]] =
    inputs.profiles
      .filter(p => p.source == SourceType.Orcid && p.orcid.isDefined)
      .flatMap { p =>
        val names = (p.displayName +: p.nameVariants).map(PersonName.parse).filterNot(_.isEmpty)
        p.workDois.map(d => d -> (p.orcid.get, names))
      }
      .groupMap(_._1)(_._2)

  private def profileClaims(name: PersonName, w: WorkView): Set[String] =
    w.record.doi.toVector
      .flatMap(d => orcidProfilesByDoi.getOrElse(d, Vector.empty))
      .collect { case (orcid, names) if names.exists(PersonName.compatible(_, name)) => orcid }
      .toSet

  val mentions: Map[String, MentionView] = {
    val all = inputs.mentions.flatMap { m =>
      worksByRecord.get((m.source, m.sourceRecordId)).map { w =>
        val name = PersonName.parse(m.rawName)
        val others = w.record.authors.sortBy(_.position).filter(_.mentionId != m.mentionId)
          .map(o => PersonName.parse(o.rawName))
        m.mentionId -> MentionView(m, name, w, others, profileClaims(name, w))
      }
    }
    all.toMap
  }

  /** Mentions that have no work record in the run (excluded and reported). */
  val orphanMentions: Vector[String] =
    inputs.mentions.map(_.mentionId).filterNot(mentions.contains).sorted

  /** Citation neighbours of a work ID: the work IDs it cites and the work IDs citing it. */
  val citationNeighbours: Map[String, Set[String]] = {
    val pairs = inputs.citations.flatMap { c =>
      for {
        x <- c.citing.workId
        y <- c.cited.workId
        if x != y
      } yield Vector(x -> y, y -> x)
    }.flatten
    pairs.groupMap(_._1)(_._2).map { case (k, v) => k -> v.toSet }
  }

  /** True when citation data was supplied for this run at all. */
  val hasCitations: Boolean = inputs.citations.nonEmpty

  /** Sources of the mentions, for reporting. */
  def sourcesOf(ids: Vector[String]): Vector[SourceType] =
    ids.flatMap(mentions.get).map(_.mention.source).distinct
}

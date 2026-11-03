package scholarchain.rag.render

import scholarchain.core.ids.{IdOrdering, SnapshotDate}
import scholarchain.core.model.{SourceSnapshot, SourceType, TimeWindow}

/**
 * The upstream records a rendering derives from: the source datasets and snapshots, and the IDs of
 * the immediate upstream records (graph nodes, metric records, edges, works). Both must be
 * non-empty; a rendering input without provenance is rejected, never defaulted. The rendered unit's
 * `core` Provenance is built from this plus the rag run ID and the template ID.
 */
final case class RenderProvenance(sources: Vector[SourceSnapshot], sourceRecordIds: Vector[String])

object RenderProvenance {

  /** Every violation; empty means usable. */
  def validate(p: RenderProvenance): Vector[String] =
    if (p == null) Vector("provenance missing")
    else {
      val errs = Vector.newBuilder[String]
      if (p.sources == null || p.sources.isEmpty) errs += "provenance has no source dataset"
      else
        p.sources.foreach(s =>
          if (s == null || s.source == null || !SnapshotDate.isValid(s.snapshot))
            errs += s"provenance source snapshot '${Option(s).map(_.snapshot).orNull}' is malformed"
        )
      if (p.sourceRecordIds == null || p.sourceRecordIds.isEmpty)
        errs += "provenance has no source record ID"
      else if (p.sourceRecordIds.exists(r => r == null || r.trim.isEmpty))
        errs += "provenance has a blank source record ID"
      errs.result()
    }

  /** Union of several provenances (canonical order is applied when the unit is built). */
  def merge(ps: Vector[RenderProvenance]): RenderProvenance =
    RenderProvenance(
      ps.flatMap(_.sources).distinct,
      IdOrdering.canonicalSet(ps.flatMap(_.sourceRecordIds))
    )

  def of(source: SourceType, snapshot: String, recordIds: String*): RenderProvenance =
    RenderProvenance(Vector(SourceSnapshot(source, snapshot)), recordIds.toVector)
}

/** An entity mentioned by name: its ID (kept in evidence references) and its display name. */
final case class NamedRef(id: String, name: String)

/** A work mentioned in a rendering: title, publication year and venue name when recorded. */
final case class WorkRef(workId: String, title: String, year: Option[Int], venue: Option[String])

/**
 * Inputs of the six templates. None of them has a field for a count, size, score, rank, path
 * length, component or k-core value: the exact-metric rule starts here. `metricVersion` is only a
 * pointer to the metric store version the selection was made from (it becomes the unit's
 * `metricVersion`), never a value printed as a measure.
 */
sealed abstract class RenderInput extends Product with Serializable {
  def provenance: RenderProvenance
}

/** A researcher in one analysis window (from a researcher-metrics row and the graph records). */
final case class ResearcherProfileInput(
    researcherId: String,
    displayName: Option[String],
    window: TimeWindow,
    metricVersion: String,
    communityId: Option[String],
    topics: Vector[NamedRef],
    institutions: Vector[NamedRef],
    works: Vector[WorkRef],
    coauthors: Vector[NamedRef],
    provenance: RenderProvenance
) extends RenderInput

/** A collaboration community in one window. */
final case class CommunityProfileInput(
    communityId: String,
    window: TimeWindow,
    metricVersion: String,
    members: Vector[NamedRef],
    topics: Vector[NamedRef],
    institutions: Vector[NamedRef],
    works: Vector[WorkRef],
    provenance: RenderProvenance
) extends RenderInput

/** One hop of a verified path: the coauthor edge and one supporting work of that edge. */
final case class PathHop(edgeId: String, supportingWork: Option[WorkRef])

/**
 * A verified coauthor path in one window: `researchers` in path order and one hop per consecutive
 * pair (`hops.size == researchers.size - 1`).
 */
final case class CollaborationPathInput(
    pathId: String,
    window: TimeWindow,
    metricVersion: String,
    researchers: Vector[NamedRef],
    hops: Vector[PathHop],
    provenance: RenderProvenance
) extends RenderInput

/** A representative-paper summary (document type `work-summary`, index `paper-abstract-v1`). */
final case class WorkSummaryInput(
    work: WorkRef,
    authors: Vector[NamedRef],
    topics: Vector[NamedRef],
    provenance: RenderProvenance
) extends RenderInput

/** A topic summary (document type `topic-summary`, index `topic-institution-summary-v1`). */
final case class TopicSummaryInput(
    topic: NamedRef,
    works: Vector[WorkRef],
    researchers: Vector[NamedRef],
    institutions: Vector[NamedRef],
    provenance: RenderProvenance
) extends RenderInput

/** An institution summary (document type `institution-summary`). */
final case class InstitutionSummaryInput(
    institution: NamedRef,
    countryCode: Option[String],
    topics: Vector[NamedRef],
    researchers: Vector[NamedRef],
    works: Vector[WorkRef],
    provenance: RenderProvenance
) extends RenderInput

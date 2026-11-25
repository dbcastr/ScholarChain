package scholarchain.storage.neptune

import scholarchain.core.ids.AuthorMentionId
import scholarchain.core.model.{GraphNode, GraphNodeType, SourceType}
import scholarchain.storage.StorageFixtures

/**
 * Real planned Neptune CSV rows for the loader-error privacy tests (Phase 15 work order 63): an
 * AuthorMention node and a Researcher node with the property sets the Spark canonical graph writes
 * (CanonicalGraph.scala), turned into rows by [[NeptuneLoadPlanner.nodeRow]] and
 * [[OpenCypherCsv.nodes]], the same path the planner uses. Column order is therefore the real one
 * (`:ID`, `:LABEL`, then the sorted property columns), which puts the personal names early.
 */
object PlannedRowFixture {

  /** Distinctive personal names that must never reach a log line. */
  val MentionNormalizedName = "zelinda quarrington"
  val MentionRawName = "Zelinda Quarrington-Vey"
  val ResearcherDisplayName = "Octavia Brumblewick"
  val Names: Vector[String] =
    Vector(
      MentionNormalizedName,
      MentionRawName,
      ResearcherDisplayName,
      "Quarrington",
      "Brumblewick"
    )

  val WorkId = "dblp:conf/x/Quarrington20"
  val MentionId: String = AuthorMentionId.of(SourceType.Dblp, "conf/x/Quarrington20", 2)
    .fold(e => throw new IllegalStateException(e), identity)
  val ResearcherId: String = StorageFixtures.r(0)

  val mentionNode: GraphNode = StorageFixtures.node(
    MentionId,
    GraphNodeType.AuthorMention,
    Map(
      "normalizedName" -> MentionNormalizedName,
      "rawName" -> MentionRawName,
      "source" -> "dblp",
      "workId" -> WorkId,
      "position" -> "2",
      "resolutionStatus" -> "RESOLVED",
      "researcherId" -> ResearcherId
    )
  )

  val researcherNode: GraphNode = StorageFixtures.node(
    ResearcherId,
    GraphNodeType.Researcher,
    Map(
      "displayName" -> ResearcherDisplayName,
      "mentionCount" -> "4",
      "nameVariantCount" -> "2",
      "institutionCount" -> "1",
      "resolutionPolicyVersion" -> "er-v1",
      "identityAnchor" -> "cluster"
    )
  )

  /** One planned data row: the CSV header, the raw CSV line and its unquoted field values. */
  final case class PlannedRow(header: Vector[String], line: String, fields: Vector[String]) {

    /** Field values with at least `min` code points, excluding the `:LABEL` value. */
    def distinctiveValues(min: Int): Vector[String] =
      fields.zip(header).collect {
        case (v, h) if h != ":LABEL" && v.codePointCount(0, v.length) >= min => v
      }
  }

  def planned(n: GraphNode): PlannedRow = {
    val row = NeptuneLoadPlanner.nodeRow(n).fold(e => throw new IllegalStateException(e), identity)
    val csv =
      OpenCypherCsv.nodes(Vector(row)).fold(e => throw new IllegalStateException(e), identity)
    val lines = csv.split("\n").toVector
    val parsed = OpenCypherCsv.parse(csv)
    require(lines.size == 2 && parsed.size == 2, s"one header and one row expected: $csv")
    PlannedRow(parsed(0), lines(1), parsed(1))
  }

  lazy val mention: PlannedRow = planned(mentionNode)
  lazy val researcher: PlannedRow = planned(researcherNode)

  /** Code-point offset of `s` in `line`, or -1. */
  def codePointOffset(line: String, s: String): Int = {
    val i = line.indexOf(s)
    if (i < 0) -1 else line.codePointCount(0, i)
  }
}

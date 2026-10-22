package scholarchain.core.json

import scholarchain.core.Fixtures.*
import scholarchain.core.TestResources
import scholarchain.core.model.*
import scholarchain.core.validation.{Validator, ViolationCode}
import upickle.default.ReadWriter

/**
 * Frozen JSON wire examples (src/test/resources/scholarchain/core/wire/<schemaVersion>.json). The
 * encoder must reproduce each file byte for byte and the decoder must read it back to the same
 * record, under both Scala 3 and Scala 2.12.
 */
class WireContractSuite extends munit.FunSuite {

  private def frozen[A: ReadWriter: Validator](schemaVersion: String, record: A): Unit =
    test(s"wire example $schemaVersion is frozen and round-trips") {
      val expected = TestResources.text(s"/scholarchain/core/wire/$schemaVersion.json")
      assertEquals(CoreJson.encode(record), Right(expected))
      assertEquals(CoreJson.decode[A](expected), Right(record))
    }

  frozen(WorkRecord.SchemaVersion, Work)
  frozen(CanonicalResearcher.SchemaVersion, Researcher)
  frozen(AuthorshipRecord.SchemaVersion, Authorship)
  frozen(PublicationTeam.SchemaVersion, Team)
  frozen(CoauthorPairCandidate.SchemaVersion, PairCandidate)
  frozen(CoauthorEdge.SchemaVersion, Edge)
  frozen(ResearcherMetrics.SchemaVersion, Metrics)
  frozen(Venue.SchemaVersion, VenueRecord)
  frozen(Institution.SchemaVersion, InstitutionRecord)
  frozen(Topic.SchemaVersion, TopicRecord)
  frozen(MatchDecision.SchemaVersion, Decision)
  frozen(GraphNode.SchemaVersion, Node)
  frozen(GraphEdge.SchemaVersion, CoauthorGraphEdge)
  frozen(EvidenceItem.SchemaVersion, MetricEvidence)
  frozen(EvidenceBundle.SchemaVersion, Bundle)
  frozen(QueryPlan.SchemaVersion, Plan)
  frozen(AnswerResponse.SchemaVersion, Answer)
  frozen(RunManifest.SchemaVersion, Manifest)

  private val workJson = TestResources.text("/scholarchain/core/wire/work-v1.json")
  private def workObj = ujson.read(workJson).obj

  private def codes(e: Either[CodecError, ?]): Vector[String] =
    e.fold(_.violations.map(_.code), _ => Vector.empty)

  test("an author mention embedded in a work decodes on its own") {
    val m = ujson.write(ujson.read(workJson)("authors")(0))
    assertEquals(CoreJson.decode[AuthorMention](m), Right(Mention1))
  }

  test("map fields are written with sorted keys regardless of insertion order") {
    val d = Decision.copy(features = Map("z" -> 1.0, "m" -> 0.5, "a" -> 0.25))
    val json = CoreJson.writeUnchecked(d)
    assert(json.contains("\"features\":{\"a\":0.25,\"m\":0.5,\"z\":1}"), json)
  }

  test("whole-number doubles are written without a fraction and read back equal") {
    assert(workJson.nonEmpty)
    val json = TestResources.text("/scholarchain/core/wire/researcher-metrics-v1.json")
    assert(json.contains("\"weightedDegree\":6,"), json)
    assertEquals(CoreJson.decode[ResearcherMetrics](json).map(_.weightedDegree), Right(6.0))
  }

  test("None is written as an explicit null") {
    assert(workJson.contains("\"venueId\":null"))
    assert(workJson.contains("\"abstractTextRef\":null"))
  }

  test("an absent optional key is rejected: nullability is explicit") {
    val o = workObj
    o.remove("venueId")
    assert(CoreJson.decode[WorkRecord](ujson.write(o)).isLeft)
  }

  test("unknown keys are rejected") {
    val o = workObj
    o("unexpected") = ujson.Str("x")
    val r = CoreJson.decode[WorkRecord](ujson.write(o))
    assert(r.isLeft)
    assertEquals(codes(r), Vector("MALFORMED_JSON"))
  }

  test("a record without a provenance key is rejected") {
    val o = workObj
    o.remove("provenance")
    val r = CoreJson.decode[WorkRecord](ujson.write(o))
    assertEquals(codes(r), Vector("MALFORMED_JSON"))
    assert(r.swap.exists(_.violations.head.message.contains("provenance")), r.toString)
  }

  test("a null provenance is rejected as MISSING_PROVENANCE") {
    val o = workObj
    o("provenance") = ujson.Null
    assertEquals(
      codes(CoreJson.decode[WorkRecord](ujson.write(o))),
      Vector(ViolationCode.MissingProvenance)
    )
  }

  test("an empty provenance (no sources, no record IDs, no run) is rejected") {
    val o = workObj
    o("provenance")("sources") = ujson.Arr()
    o("provenance")("sourceRecordIds") = ujson.Arr()
    o("provenance")("runId") = ujson.Str("")
    val r = CoreJson.decode[WorkRecord](ujson.write(o))
    val vs = r.fold(_.violations, _ => Vector.empty)
    // Three structural failures plus the two own-source failures (dblp source, own record ID).
    assertEquals(
      vs.filter(_.code == ViolationCode.MissingProvenance).map(_.path),
      Vector(
        "provenance.sources",
        "provenance.sourceRecordIds",
        "provenance.runId",
        "provenance.sources",
        "provenance.sourceRecordIds"
      ),
      vs.toString
    )
  }

  test("null in a required string field is rejected as NULL_FIELD") {
    val o = workObj
    o("title") = ujson.Null
    assertEquals(
      codes(CoreJson.decode[WorkRecord](ujson.write(o))),
      Vector(ViolationCode.NullField)
    )
  }

  test("an unsupported schema version is reported as such before the typed read") {
    val o = workObj
    o("schemaVersion") = ujson.Str("work-v2")
    o("someFutureField") = ujson.Num(1)
    assertEquals(
      codes(CoreJson.decode[WorkRecord](ujson.write(o))),
      Vector(ViolationCode.UnsupportedSchemaVersion)
    )
    val missing = workObj
    missing.remove("schemaVersion")
    assertEquals(codes(CoreJson.decode[WorkRecord](ujson.write(missing))), Vector("MALFORMED_JSON"))
  }

  test("a nested author mention with an unsupported schema version is rejected") {
    val o = workObj
    o("authors")(0)("schemaVersion") = ujson.Str("author-mention-v9")
    assert(codes(
      CoreJson.decode[WorkRecord](ujson.write(o))
    ).contains(ViolationCode.UnsupportedSchemaVersion))
  }

  test("unknown enum values are rejected") {
    val o = workObj
    o("source") = ujson.Str("arxiv")
    assertEquals(codes(CoreJson.decode[WorkRecord](ujson.write(o))), Vector("MALFORMED_JSON"))
  }

  test("invalid JSON text is Malformed") {
    assertEquals(codes(CoreJson.decode[WorkRecord]("{not json")), Vector("MALFORMED_JSON"))
  }

  test("encode refuses to write an invalid record") {
    val r = CoreJson.encode(Work.copy(provenance = null))
    assertEquals(codes(r), Vector(ViolationCode.MissingProvenance))
  }

  test("enum wire strings are frozen") {
    assertEquals(
      SourceType.values.map(_.wire),
      Vector("dblp", "openalex", "orcid", "crossref", "opencitations")
    )
    assertEquals(
      MatchOutcome.values.map(_.wire),
      Vector("ACCEPTED", "REJECTED", "UNRESOLVED", "CONFLICT")
    )
    assertEquals(MatchEntityKind.values.map(_.wire), Vector("RESEARCHER", "WORK"))
    assertEquals(
      EvidenceType.values.map(e => e.wire -> e.deterministic),
      Vector(
        "METRIC_RECORD" -> true,
        "COAUTHOR_EDGE" -> true,
        "GRAPH_PATH" -> true,
        "PUBLICATION" -> true,
        "COMMUNITY_RECORD" -> true,
        "IDENTITY_RESOLUTION" -> true,
        "TEXT_CHUNK" -> false,
        "RESEARCHER_PROFILE" -> false,
        "COMMUNITY_SUMMARY" -> false,
        "PATH_SUMMARY" -> false,
        "TOPIC_INSTITUTION_SUMMARY" -> false
      )
    )
    assertEquals(
      CollaborationMetric.values.map(_.wire),
      Vector(
        "PUBLICATION_COUNT",
        "DISTINCT_COAUTHOR_COUNT",
        "TOTAL_COAUTHOR_OCCURRENCES",
        "AVERAGE_COAUTHORS_PER_PAPER",
        "MAXIMUM_COAUTHORS_ON_ONE_PAPER",
        "WEIGHTED_DEGREE",
        "BRIDGE_SCORE",
        "CORENESS"
      )
    )
    assertEquals(
      QueryOperation.values.map(_.wire),
      Vector(
        "RESEARCHER_RANKING",
        "MAXIMUM_TEAM_SIZE",
        "DIRECT_COAUTHORS",
        "SHORTEST_PATH",
        "COMPONENT_LOOKUP",
        "COMMUNITY_COMPARISON",
        "BRIDGE_RANKING",
        "TEMPORAL_COMPARISON",
        "TOPIC_FILTER",
        "INSTITUTION_FILTER",
        "SEMANTIC_EXPLANATION"
      )
    )
    assertEquals(
      VerificationStatus.values.map(_.wire),
      Vector("VERIFIED", "PARTIALLY_SUPPORTED", "UNSUPPORTED", "CONFLICTING")
    )
    assertEquals(
      GraphNodeType.values.map(_.wire),
      Vector(
        "Researcher",
        "AuthorMention",
        "Work",
        "Venue",
        "Institution",
        "Topic",
        "TextChunk",
        "DatasetSnapshot"
      )
    )
    assertEquals(
      GraphEdgeType.values.map(e => e.wire -> e.undirected),
      Vector(
        "AUTHORED" -> false,
        "RESOLVES_TO" -> false,
        "COAUTHORED_WITH" -> true,
        "PUBLISHED_IN" -> false,
        "AFFILIATED_WITH" -> false,
        "HAS_TOPIC" -> false,
        "DERIVED_FROM" -> false,
        "SUPPORTED_BY" -> false
      )
    )
  }

  test("every versioned record declares exactly its own schema version as supported") {
    val declared = Vector(
      WorkRecord.SupportedSchemaVersions -> "work-v1",
      AuthorMention.SupportedSchemaVersions -> "author-mention-v1",
      CanonicalResearcher.SupportedSchemaVersions -> "canonical-researcher-v1",
      AuthorshipRecord.SupportedSchemaVersions -> "authorship-v1",
      PublicationTeam.SupportedSchemaVersions -> "publication-team-v1",
      CoauthorPairCandidate.SupportedSchemaVersions -> "coauthor-pair-candidate-v1",
      CoauthorEdge.SupportedSchemaVersions -> "coauthor-edge-v1",
      ResearcherMetrics.SupportedSchemaVersions -> "researcher-metrics-v1",
      Venue.SupportedSchemaVersions -> "venue-v1",
      Institution.SupportedSchemaVersions -> "institution-v1",
      Topic.SupportedSchemaVersions -> "topic-v1",
      MatchDecision.SupportedSchemaVersions -> "match-decision-v1",
      GraphNode.SupportedSchemaVersions -> "graph-node-v1",
      GraphEdge.SupportedSchemaVersions -> "graph-edge-v1",
      EvidenceItem.SupportedSchemaVersions -> "evidence-v1",
      EvidenceBundle.SupportedSchemaVersions -> "evidence-bundle-v1",
      QueryPlan.SupportedSchemaVersions -> "query-plan-v1",
      AnswerResponse.SupportedSchemaVersions -> "answer-response-v1",
      RunManifest.SupportedSchemaVersions -> "run-manifest-v1"
    )
    declared.foreach { case (set, v) => assertEquals(set, Set(v)) }
  }
}

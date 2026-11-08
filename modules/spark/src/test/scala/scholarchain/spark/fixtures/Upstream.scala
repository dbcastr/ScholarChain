package scholarchain.spark.fixtures

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scholarchain.core.ids.{AuthorMentionId, IdOrdering, ResearcherId, VenueId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  AuthorMention,
  AuthorshipRecord,
  CanonicalResearcher,
  CoauthorPairCandidate,
  Institution,
  MatchDecision,
  MatchEntityKind,
  MatchOutcome,
  Provenance,
  PublicationTeam,
  RunManifest,
  SourceSnapshot,
  SourceType,
  Topic,
  Venue,
  WorkRecord
}
import scholarchain.core.validation.Validator
import scholarchain.spark.input.OversizeTeamRecord
import upickle.default.Writer

/** One synthetic dblp work: its key, year, and the author names in position order. */
final case class WorkSpec(key: String, year: Option[Int], authors: Vector[String])

/**
 * Builds a complete, contract-valid pair of upstream runs (one Hadoop graph export and one
 * entity-resolution run) from a list of work specifications, and writes them exactly as the
 * upstream stages do.
 *
 * Why this exists: the Spark stage reads other owners' outputs only through their committed data
 * contracts. The pipeline tests therefore read real JSON Lines files with real stable IDs, real
 * provenance and a real `graph-export-manifest-v1`, built with the `core` constructors and
 * validated with the `core` validators, rather than in-memory objects that could drift from the
 * contract.
 */
object Upstream {
  val DblpSnapshot = "2026-10-03"
  val ErPolicyVersion = "er-policy-v2"
  val HadoopCodeVersion: String = "a" * 40
  val ErCodeVersion: String = "b" * 40
  val HadoopConfigHash: String = "sha256:" + "c" * 64
  val ErConfigHash: String = "sha256:" + "d" * 64
  val VenuePolicyVersion = "venue-name-v1"
  val TopicId = "openalex:T10001"
  val InstitutionId = "ror:01abc2345"
  val Snapshots: Vector[SourceSnapshot] = Vector(SourceSnapshot(SourceType.Dblp, DblpSnapshot))

  /** `hadoop.teams.maxPairExpansionTeamSize` of modules/hadoop/config/hadoop-local-bounded.yaml. */
  val DefaultPairExpansionLimit = 100

  def workId(key: String): String = s"dblp:$key"

  def mentionId(key: String, position: Int): String =
    AuthorMentionId.of(SourceType.Dblp, key, position).fold(e => sys.error(e), identity)

  private def provenance(
      sourceRecordId: String,
      runId: String,
      producer: String,
      producerVersion: String
  ): Provenance =
    Provenance.canonical(
      Snapshots,
      Vector(sourceRecordId),
      runId,
      producer,
      producerVersion,
      None
    )

  final case class Built(
      hadoopRunId: String,
      erRunId: String,
      hadoopManifest: RunManifest,
      erManifest: RunManifest,
      works: Vector[WorkRecord],
      mentions: Vector[AuthorMention],
      teams: Vector[PublicationTeam],
      authorships: Vector[AuthorshipRecord],
      pairs: Vector[CoauthorPairCandidate],
      oversizeTeams: Vector[OversizeTeamRecord],
      venues: Vector[Venue],
      institutions: Vector[Institution],
      topics: Vector[Topic],
      researchers: Vector[CanonicalResearcher],
      assignments: Vector[MatchDecision],
      accepted: Vector[MatchDecision],
      researcherIds: Map[String, String]
  ) {

    /** The researcher ID of a fixture person name. */
    def researcher(name: String): String =
      researcherIds.getOrElse(name, sys.error(s"unknown fixture person '$name'"))
  }

  /**
   * @param specs
   *   the works
   * @param unresolvedPeople
   *   people whose mentions get no accepted assignment, so they stay unresolved author mentions
   * @param topicIdsOfWork
   *   extra topic IDs per work key; a topic ID with no Topic record exercises the dangling-endpoint
   *   integrity check
   * @param worksWithoutAuthorships
   *   work keys for which the upstream run emits no `AuthorshipRecord`, as happens for real when a
   *   source dataset yields author mentions but no authorship rows. The works, their mentions and
   *   their pair candidates still exist, so a researcher whose every mention sits on such a work is
   *   canonical and resolved yet has no resolved publication in any window: exactly the case that
   *   must be reported instead of silently disappearing from `researcher-metrics`.
   * @param pairExpansionLimit
   *   the Hadoop `hadoop.teams.maxPairExpansionTeamSize` (100 in
   *   `modules/hadoop/config/hadoop-local-bounded.yaml`): exactly as `TeamJob` does, a work with
   *   more authors gets its team and authorships but no pair candidates, and one `oversize-teams`
   *   record instead
   */
  def build(
      specs: Vector[WorkSpec],
      unresolvedPeople: Set[String] = Set.empty,
      topicIdsOfWork: Map[String, Vector[String]] = Map.empty,
      knownTopicIds: Vector[String] = Vector(TopicId),
      fixture: String = "collaboration-v1",
      acceptedWorkLinks: Vector[(String, String)] = Vector.empty,
      worksWithoutAuthorships: Set[String] = Set.empty,
      pairExpansionLimit: Int = DefaultPairExpansionLimit
  ): Built = {
    val hadoopManifest = RunManifest
      .create(
        "hadoop",
        HadoopCodeVersion,
        HadoopConfigHash,
        Snapshots,
        Vector.empty,
        Map("stages" -> "normalize,identifiers,blocking,candidates,teams", "fixture" -> fixture),
        1
      )
      .fold(e => sys.error(e), identity)
    val hadoopRunId = hadoopManifest.runId
    val erManifest = RunManifest
      .create(
        "entity-resolution",
        ErCodeVersion,
        ErConfigHash,
        Snapshots,
        Vector(hadoopRunId),
        Map("policyVersion" -> ErPolicyVersion),
        1
      )
      .fold(e => sys.error(e), identity)
    val erRunId = erManifest.runId

    val venueId = VenueId
      .fromNormalizedName(VenuePolicyVersion, "fixture venue")
      .fold(e => sys.error(e), identity)

    val mentionsOfPerson: Map[String, Vector[String]] = specs
      .flatMap(s => s.authors.zipWithIndex.map { case (p, i) => (p, mentionId(s.key, i + 1)) })
      .groupBy(_._1)
      .map { case (p, v) => (p, IdOrdering.canonicalSet(v.map(_._2))) }
    val researcherIds: Map[String, String] = mentionsOfPerson.map { case (person, mentions) =>
      person ->
        ResearcherId
          .forCluster(ErPolicyVersion, mentions)
          .fold(e => sys.error(e), identity)
    }

    val mentions = specs.flatMap { spec =>
      spec.authors.zipWithIndex.map { case (person, i) =>
        val position = i + 1
        AuthorMention(
          AuthorMention.SchemaVersion,
          mentionId(spec.key, position),
          workId(spec.key),
          SourceType.Dblp,
          spec.key,
          position,
          person,
          person.toLowerCase(java.util.Locale.ROOT),
          None,
          None,
          Vector.empty,
          Vector(InstitutionId),
          provenance(spec.key, hadoopRunId, "hadoop.dblp-extract", "dblp-extract-v1")
        )
      }
    }
    val mentionsByWork = mentions.groupBy(_.workId)

    val works = specs.map { spec =>
      WorkRecord(
        WorkRecord.SchemaVersion,
        workId(spec.key),
        SourceType.Dblp,
        spec.key,
        Some("inproceedings"),
        s"Fixture work ${spec.key}",
        s"fixture work ${spec.key}",
        spec.year,
        Some(venueId),
        Some("Fixture Venue"),
        None,
        Some(spec.key),
        None,
        None,
        mentionsByWork.getOrElse(workId(spec.key), Vector.empty).sortBy(_.position),
        topicIdsOfWork.getOrElse(spec.key, Vector(TopicId)),
        None,
        provenance(spec.key, hadoopRunId, "hadoop.dblp-extract", "dblp-extract-v1")
      )
    }

    val teams = specs.map { spec =>
      PublicationTeam(
        PublicationTeam.SchemaVersion,
        workId(spec.key),
        spec.year,
        spec.authors.indices.toVector.map(i => mentionId(spec.key, i + 1)),
        spec.authors.size,
        provenance(spec.key, hadoopRunId, "hadoop.teams", "teams-v1")
      )
    }

    val authorships = specs.filterNot(s => worksWithoutAuthorships.contains(s.key)).flatMap {
      spec =>
        spec.authors.zipWithIndex.map { case (_, i) =>
          AuthorshipRecord(
            AuthorshipRecord.SchemaVersion,
            workId(spec.key),
            mentionId(spec.key, i + 1),
            None,
            i + 1,
            spec.year,
            None,
            provenance(spec.key, hadoopRunId, "hadoop.teams", "teams-v1")
          )
        }
    }

    val oversizeTeams = specs.filter(_.authors.size > pairExpansionLimit).map { spec =>
      val n = spec.authors.size
      OversizeTeamRecord(
        OversizeTeamRecord.SchemaVersion,
        workId(spec.key),
        SourceType.Dblp,
        spec.key,
        spec.year,
        n,
        pairExpansionLimit,
        n.toLong * (n.toLong - 1L) / 2L,
        OversizeTeamRecord.PairsNotExpanded,
        provenance(spec.key, hadoopRunId, "hadoop.teams", "teams-v1")
      )
    }

    val pairs = specs.flatMap { spec =>
      val ids = spec.authors.indices.toVector.map(i => (mentionId(spec.key, i + 1), i + 1))
      if (ids.size < 2 || ids.size > pairExpansionLimit) Vector.empty
      else
        ids
          .combinations(2)
          .collect { case Vector(x, y) =>
            val ordered = if (IdOrdering.compare(x._1, y._1) <= 0) (x, y) else (y, x)
            CoauthorPairCandidate(
              CoauthorPairCandidate.SchemaVersion,
              workId(spec.key),
              spec.year,
              ordered._1._1,
              ordered._1._2,
              ordered._2._1,
              ordered._2._2,
              spec.authors.size,
              provenance(spec.key, hadoopRunId, "hadoop.teams", "teams-v1")
            )
          }
          .toVector
    }

    val venues = Vector(
      Venue(
        Venue.SchemaVersion,
        venueId,
        "Fixture Venue",
        Some("conference"),
        Vector.empty,
        provenance("fixture-venue", hadoopRunId, "hadoop.dblp-extract", "dblp-extract-v1")
      )
    )
    val institutions = Vector(
      Institution(
        Institution.SchemaVersion,
        InstitutionId,
        "Fixture Institute",
        Some("01abc2345"),
        Some("DE"),
        provenance("fixture-institution", hadoopRunId, "hadoop.dblp-extract", "dblp-extract-v1")
      )
    )
    val topics = knownTopicIds.map { id =>
      Topic(
        Topic.SchemaVersion,
        id,
        s"Fixture topic $id",
        None,
        provenance("fixture-topic", hadoopRunId, "hadoop.dblp-extract", "dblp-extract-v1")
      )
    }

    val resolvedPeople = researcherIds.keySet.diff(unresolvedPeople)
    val researchers = resolvedPeople.toVector.sorted.map { person =>
      val mentionIds = mentionsOfPerson(person)
      CanonicalResearcher(
        CanonicalResearcher.SchemaVersion,
        researcherIds(person),
        person,
        None,
        Vector.empty,
        Vector(person),
        Vector(InstitutionId),
        mentionIds.size.toLong,
        ErPolicyVersion,
        Provenance.canonical(
          Snapshots,
          mentionIds,
          erRunId,
          "entity-resolution.resolve",
          ErPolicyVersion,
          None
        )
      )
    }

    val assignments = resolvedPeople.toVector.sorted.flatMap { person =>
      mentionsOfPerson(person).map { mention =>
        decision(mention, researcherIds(person), MatchOutcome.Accepted, erRunId)
      }
    }
    val unresolvedAssignments = unresolvedPeople.toVector.sorted.flatMap { person =>
      mentionsOfPerson
        .getOrElse(person, Vector.empty)
        .map { mention =>
          decision(mention, researcherIds(person), MatchOutcome.Conflict, erRunId)
        }
    }

    val workLinkDecisions = acceptedWorkLinks.map { case (left, right) =>
      workDecision(left, right, erRunId)
    }

    Built(
      hadoopRunId,
      erRunId,
      hadoopManifest,
      erManifest,
      works,
      mentions,
      teams,
      authorships,
      pairs,
      oversizeTeams,
      venues,
      institutions,
      topics,
      researchers,
      assignments ++ unresolvedAssignments,
      assignments ++ workLinkDecisions,
      researcherIds
    )
  }

  private def decision(
      mentionId: String,
      researcherId: String,
      outcome: MatchOutcome,
      runId: String
  ): MatchDecision =
    MatchDecision(
      MatchDecision.SchemaVersion,
      MatchEntityKind.Researcher,
      mentionId,
      researcherId,
      Map("cluster.size" -> 1.0),
      Vector("CLUSTER_ASSIGNMENT"),
      outcome,
      1.0,
      Vector(if (outcome == MatchOutcome.Accepted) "LINKED_CLUSTER" else "ORCID_GROUP_CONTESTED"),
      ErPolicyVersion,
      None,
      None,
      "2026-10-24T00:00:00Z",
      runId,
      Provenance.canonical(
        Snapshots,
        Vector(mentionId),
        runId,
        "entity-resolution.resolve",
        ErPolicyVersion,
        None
      )
    )

  /** One accepted WORK entity link, as `decisions/accepted` carries it. */
  private def workDecision(left: String, right: String, runId: String): MatchDecision =
    MatchDecision(
      MatchDecision.SchemaVersion,
      MatchEntityKind.Work,
      left,
      right,
      Map("title.exact" -> 1.0),
      Vector("EXACT_TITLE_AND_YEAR"),
      MatchOutcome.Accepted,
      1.0,
      Vector("DETERMINISTIC_BIBLIOGRAPHIC"),
      ErPolicyVersion,
      None,
      None,
      "2026-10-24T00:00:00Z",
      runId,
      Provenance.canonical(
        Snapshots,
        Vector(left, right),
        runId,
        "entity-resolution.resolve",
        ErPolicyVersion,
        None
      )
    )

  private def encode[A](a: A)(implicit w: Writer[A], v: Validator[A]): String =
    CoreJson.encode(a).fold(e => sys.error(s"invalid fixture record: $e"), identity)

  private def writeLines(path: Path, lines: Vector[String]): Unit = {
    Option(path.getParent).foreach(p => Files.createDirectories(p))
    val _ = Files.write(path, lines.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8))
  }

  /** Writes the Hadoop run exactly as `PipelineDriver` does, and returns the run directory. */
  def writeHadoopRun(root: Path, b: Built): Path = {
    val runDir = root.resolve(s"run=${b.hadoopRunId}").resolve("snapshot=dblp-" + DblpSnapshot)
    val datasets = Vector(
      ("works", "normalize/works", WorkRecord.SchemaVersion, b.works.map(encode(_))),
      (
        "author-mentions",
        "normalize/mentions",
        AuthorMention.SchemaVersion,
        b.mentions.map(encode(_))
      ),
      ("venues", "normalize/venues", Venue.SchemaVersion, b.venues.map(encode(_))),
      (
        "institutions",
        "normalize/institutions",
        Institution.SchemaVersion,
        b.institutions.map(encode(_))
      ),
      ("topics", "normalize/topics", Topic.SchemaVersion, b.topics.map(encode(_))),
      (
        "publication-teams",
        "teams/teams",
        PublicationTeam.SchemaVersion,
        b.teams.map(encode(_))
      ),
      (
        "authorships",
        "teams/authorships",
        AuthorshipRecord.SchemaVersion,
        b.authorships.map(encode(_))
      ),
      (
        "coauthor-pair-candidates",
        "teams/pairs",
        CoauthorPairCandidate.SchemaVersion,
        b.pairs.map(encode(_))
      ),
      (
        "oversize-teams",
        "teams/oversize-teams",
        OversizeTeamRecord.SchemaVersion,
        b.oversizeTeams.map(encode(_))
      )
    )
    // Hadoop lists the part files it finds, and a named output with no record writes no file: the
    // normal case for oversize-teams.
    def filesOf(name: String, lines: Vector[String]): Vector[String] =
      if (name == "oversize-teams" && lines.isEmpty) Vector.empty else Vector("part-r-00000")
    datasets.foreach { case (name, path, _, lines) =>
      filesOf(name, lines).foreach(f => writeLines(runDir.resolve(path).resolve(f), lines))
    }
    val manifest = ujson.Obj(
      "schemaVersion" -> "graph-export-manifest-v1",
      "runId" -> b.hadoopRunId,
      "partitionPolicy" -> "partition-sha256-v1",
      "partitionKeySyntax" -> "partition-key-template-v1",
      "format" -> "JSON Lines (UTF-8), one record per line, files part-r-NNNNN",
      "datasets" -> ujson.Arr.from(datasets.map { case (name, path, schema, lines) =>
        ujson.Obj(
          "name" -> name,
          "path" -> path,
          "schemaVersion" -> schema,
          "partitionKey" -> "{workId}",
          "reducers" -> 1,
          "files" -> ujson.Arr.from(filesOf(name, lines).map(ujson.Str(_)))
        )
      })
    )
    writeLines(
      runDir.resolve("graph-export-manifest.json"),
      Vector(ujson.write(manifest, indent = 2))
    )
    writeLines(runDir.resolve("run-manifest.json"), Vector(encode(b.hadoopManifest)))
    runDir
  }

  /** Writes the entity-resolution run exactly as `ResolveCli` does, and returns the directory. */
  def writeErRun(root: Path, b: Built): Path = {
    val runDir = root.resolve(s"run=${b.erRunId}")
    writeLines(runDir.resolve("run-manifest.json"), Vector(encode(b.erManifest)))
    writeLines(
      runDir.resolve("assignments/part-00000.jsonl"),
      b.assignments.map(encode(_))
    )
    writeLines(
      runDir.resolve("researchers/part-00000.jsonl"),
      b.researchers.map(encode(_))
    )
    writeLines(
      runDir.resolve("decisions/accepted/part-00000.jsonl"),
      b.accepted.map(encode(_))
    )
    runDir
  }
}

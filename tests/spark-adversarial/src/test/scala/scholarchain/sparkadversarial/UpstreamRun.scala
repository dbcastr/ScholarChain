package scholarchain.sparkadversarial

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
import upickle.default.{writeJs, Writer}

/**
 * One dblp paper of a known graph: its dblp key, year, and the author labels in byline order. A
 * label is one person; the same label twice on one paper is two author mentions of one person (two
 * byline positions that entity resolution assigns to the same researcher).
 */
final case class Paper(key: String, year: Int, authors: Vector[String])

/**
 * Writes a contract-valid pair of upstream runs for the Spark job, in the layout the upstream jobs
 * write and the versioned schemas they declare, from a list of papers:
 *   - a Hadoop run directory: `graph-export-manifest.json` (graph-export-manifest-v1), the Hadoop
 *     `run-manifest.json`, and one JSON Lines part file per dataset (works, author-mentions,
 *     publication-teams, authorships, coauthor-pair-candidates, oversize-teams, venues,
 *     institutions, topics);
 *   - an entity-resolution run directory: `run-manifest.json` (with `policyVersion`),
 *     `assignments/` (one ACCEPTED researcher assignment per mention), `researchers/` and
 *     `decisions/accepted/`.
 *
 * The Hadoop team rule is applied here as the Hadoop team job applies it: a paper with at most
 * `pairExpansionLimit` authors gets n(n-1)/2 coauthor pair candidates; a larger one gets its team
 * and authorships but no pair, and one `oversize-team-v1` record instead. The oversize record is
 * written field by field in the Hadoop contract's names (modules/hadoop
 * contracts/HadoopRecords.scala `OversizeTeam`), not with the Spark reader's codec, so a drift
 * between the two would fail here.
 *
 * Every other record is built with the `core` constructors and encoded with `CoreJson.encode`,
 * which validates it. Nothing of the Spark job is used to build the inputs.
 */
object UpstreamRun {
  val Snapshot = "2026-10-03"
  val ErPolicy = "er-policy-v2"
  val Sources: Vector[SourceSnapshot] = Vector(SourceSnapshot(SourceType.Dblp, Snapshot))
  val InstitutionId = "ror:05adv0001"
  val TopicId = "openalex:T77001"

  def workId(key: String): String = s"dblp:$key"

  def mentionId(key: String, position: Int): String =
    AuthorMentionId.of(SourceType.Dblp, key, position).fold(e => sys.error(e), identity)

  private def prov(record: String, run: String, producer: String, version: String): Provenance =
    Provenance.canonical(Sources, Vector(record), run, producer, version, None)

  private def enc[A: Writer: Validator](a: A): String =
    CoreJson.encode(a).fold(e => sys.error(s"fixture record is not contract-valid: $e"), identity)

  /** The written runs plus the researcher ID of every person label. */
  final case class Written(
      hadoopRunDirectory: Path,
      erRunDirectory: Path,
      hadoopRunId: String,
      erRunId: String,
      researcher: Map[String, String]
  ) {
    def id(label: String): String =
      researcher.getOrElse(label, sys.error(s"unknown person label '$label'"))
  }

  /**
   * @param duplicatePairLinesOf
   *   paper keys whose pair-candidate lines are written twice (a duplicated upstream record)
   */
  def write(
      root: Path,
      papers: Vector[Paper],
      pairExpansionLimit: Int,
      fixture: String,
      duplicatePairLinesOf: Set[String] = Set.empty
  ): Written = {
    val hadoopManifest = RunManifest
      .create(
        "hadoop",
        "1" * 40,
        "sha256:" + "2" * 64,
        Sources,
        Vector.empty,
        Map("fixture" -> fixture, "maxPairExpansionTeamSize" -> pairExpansionLimit.toString),
        1
      )
      .fold(e => sys.error(e), identity)
    val hadoopRun = hadoopManifest.runId
    val erManifest = RunManifest
      .create(
        "entity-resolution",
        "3" * 40,
        "sha256:" + "4" * 64,
        Sources,
        Vector(hadoopRun),
        Map("policyVersion" -> ErPolicy, "fixture" -> fixture),
        1
      )
      .fold(e => sys.error(e), identity)
    val erRun = erManifest.runId
    val venueId =
      VenueId.fromNormalizedName("venue-name-v1", "adversarial venue").fold(sys.error, identity)

    // Mentions of every person, in canonical order, and the cluster researcher ID they form.
    val mentionsOf: Map[String, Vector[String]] = papers
      .flatMap(p => p.authors.zipWithIndex.map { case (a, i) => a -> mentionId(p.key, i + 1) })
      .groupBy(_._1)
      .map { case (a, ms) => a -> IdOrdering.canonicalSet(ms.map(_._2)) }
    val researcher: Map[String, String] = mentionsOf.map { case (a, ms) =>
      a -> ResearcherId.forCluster(ErPolicy, ms).fold(e => sys.error(e), identity)
    }
    def hadoopProv(key: String, producer: String) = prov(key, hadoopRun, producer, "adv-v1")

    val mentions: Vector[AuthorMention] = papers.flatMap { p =>
      p.authors.zipWithIndex.map { case (a, i) =>
        AuthorMention(
          AuthorMention.SchemaVersion,
          mentionId(p.key, i + 1),
          workId(p.key),
          SourceType.Dblp,
          p.key,
          i + 1,
          s"Person $a",
          s"person $a".toLowerCase(java.util.Locale.ROOT),
          None,
          None,
          Vector.empty,
          Vector(InstitutionId),
          hadoopProv(p.key, "hadoop.dblp-extract")
        )
      }
    }
    val works = papers.map { p =>
      WorkRecord(
        WorkRecord.SchemaVersion,
        workId(p.key),
        SourceType.Dblp,
        p.key,
        Some("article"),
        s"Adversarial paper ${p.key}",
        s"adversarial paper ${p.key}",
        Some(p.year),
        Some(venueId),
        Some("Adversarial Venue"),
        None,
        Some(p.key),
        None,
        None,
        mentions.filter(_.workId == workId(p.key)).sortBy(_.position),
        Vector(TopicId),
        None,
        hadoopProv(p.key, "hadoop.dblp-extract")
      )
    }
    val teams = papers.map { p =>
      PublicationTeam(
        PublicationTeam.SchemaVersion,
        workId(p.key),
        Some(p.year),
        p.authors.indices.toVector.map(i => mentionId(p.key, i + 1)),
        p.authors.size,
        hadoopProv(p.key, "hadoop.teams")
      )
    }
    val authorships = papers.flatMap { p =>
      p.authors.indices.toVector.map { i =>
        AuthorshipRecord(
          AuthorshipRecord.SchemaVersion,
          workId(p.key),
          mentionId(p.key, i + 1),
          None,
          i + 1,
          Some(p.year),
          None,
          hadoopProv(p.key, "hadoop.teams")
        )
      }
    }
    val pairLines: Vector[String] = papers.flatMap { p =>
      val n = p.authors.size
      if (n < 2 || n > pairExpansionLimit) Vector.empty
      else {
        val lines = (for {
          i <- 1 to n
          j <- (i + 1) to n
        } yield {
          val (x, y) = (mentionId(p.key, i) -> i, mentionId(p.key, j) -> j)
          val (lo, hi) = if (IdOrdering.compare(x._1, y._1) < 0) (x, y) else (y, x)
          enc(
            CoauthorPairCandidate(
              CoauthorPairCandidate.SchemaVersion,
              workId(p.key),
              Some(p.year),
              lo._1,
              lo._2,
              hi._1,
              hi._2,
              n,
              hadoopProv(p.key, "hadoop.teams")
            )
          )
        }).toVector
        if (duplicatePairLinesOf.contains(p.key)) lines ++ lines else lines
      }
    }
    val oversizeLines: Vector[String] = papers.filter(_.authors.size > pairExpansionLimit).map {
      p =>
        val n = p.authors.size.toLong
        ujson.write(
          ujson.Obj(
            "schemaVersion" -> "oversize-team-v1",
            "workId" -> workId(p.key),
            "source" -> writeJs[SourceType](SourceType.Dblp),
            "sourceRecordId" -> p.key,
            "year" -> p.year,
            "teamSize" -> p.authors.size,
            "limit" -> pairExpansionLimit,
            "potentialPairs" -> n * (n - 1L) / 2L,
            "disposition" -> "PAIRS_NOT_EXPANDED",
            "provenance" -> writeJs[Provenance](hadoopProv(p.key, "hadoop.teams"))
          )
        )
    }
    val venue = Venue(
      Venue.SchemaVersion,
      venueId,
      "Adversarial Venue",
      Some("journal"),
      Vector.empty,
      hadoopProv("venue", "hadoop.dblp-extract")
    )
    val institution = Institution(
      Institution.SchemaVersion,
      InstitutionId,
      "Adversarial Institute",
      Some("05adv0001"),
      Some("DE"),
      hadoopProv("institution", "hadoop.dblp-extract")
    )
    val topic =
      Topic(Topic.SchemaVersion, TopicId, "Adversarial topic", None, hadoopProv("t", "hadoop"))

    val hadoopDir = root.resolve("hadoop").resolve(s"run=$hadoopRun")
    val datasets: Vector[(String, String, String, Vector[String])] = Vector(
      ("works", "normalize/works", WorkRecord.SchemaVersion, works.map(enc(_))),
      ("author-mentions", "normalize/mentions", AuthorMention.SchemaVersion, mentions.map(enc(_))),
      ("venues", "normalize/venues", Venue.SchemaVersion, Vector(enc(venue))),
      (
        "institutions",
        "normalize/institutions",
        Institution.SchemaVersion,
        Vector(enc(institution))
      ),
      ("topics", "normalize/topics", Topic.SchemaVersion, Vector(enc(topic))),
      ("publication-teams", "teams/teams", PublicationTeam.SchemaVersion, teams.map(enc(_))),
      ("authorships", "teams/authorships", AuthorshipRecord.SchemaVersion, authorships.map(enc(_))),
      ("coauthor-pair-candidates", "teams/pairs", CoauthorPairCandidate.SchemaVersion, pairLines),
      ("oversize-teams", "teams/oversize-teams", "oversize-team-v1", oversizeLines)
    )
    // Hadoop lists the part files it wrote; an empty named output writes no file.
    def files(lines: Vector[String]): Vector[String] =
      if (lines.isEmpty) Vector.empty else Vector("part-r-00000")
    datasets.foreach { case (_, path, _, lines) =>
      files(lines).foreach(f => writeLines(hadoopDir.resolve(path).resolve(f), lines))
    }
    writeLines(
      hadoopDir.resolve("graph-export-manifest.json"),
      Vector(ujson.write(ujson.Obj(
        "schemaVersion" -> "graph-export-manifest-v1",
        "runId" -> hadoopRun,
        "partitionPolicy" -> "partition-sha256-v1",
        "partitionKeySyntax" -> "partition-key-template-v1",
        "datasets" -> ujson.Arr.from(datasets.map { case (name, path, schema, lines) =>
          ujson.Obj(
            "name" -> name,
            "path" -> path,
            "schemaVersion" -> schema,
            "partitionKey" -> "{workId}",
            "reducers" -> 1,
            "files" -> ujson.Arr.from(files(lines).map(ujson.Str(_)))
          )
        })
      )))
    )
    writeLines(hadoopDir.resolve("run-manifest.json"), Vector(enc(hadoopManifest)))

    // Entity resolution: every person is one ACCEPTED cluster of all of its mentions.
    def erProv(records: Vector[String]) =
      Provenance.canonical(Sources, records, erRun, "entity-resolution.resolve", ErPolicy, None)
    val people = researcher.keys.toVector.sorted
    val researchers = people.map { a =>
      CanonicalResearcher(
        CanonicalResearcher.SchemaVersion,
        researcher(a),
        s"Person $a",
        None,
        Vector.empty,
        Vector(s"Person $a"),
        Vector(InstitutionId),
        mentionsOf(a).size.toLong,
        ErPolicy,
        erProv(mentionsOf(a))
      )
    }
    val assignments = people.flatMap(a =>
      mentionsOf(a).map { m =>
        MatchDecision(
          MatchDecision.SchemaVersion,
          MatchEntityKind.Researcher,
          m,
          researcher(a),
          Map("cluster.size" -> mentionsOf(a).size.toDouble),
          Vector("CLUSTER_ASSIGNMENT"),
          MatchOutcome.Accepted,
          1.0,
          Vector("LINKED_CLUSTER"),
          ErPolicy,
          None,
          None,
          "2026-11-07T00:00:00Z",
          erRun,
          erProv(Vector(m))
        )
      }
    )
    val erDir = root.resolve("er").resolve(s"run=$erRun")
    writeLines(erDir.resolve("run-manifest.json"), Vector(enc(erManifest)))
    writeLines(erDir.resolve("assignments/part-00000.jsonl"), assignments.map(enc(_)))
    writeLines(erDir.resolve("researchers/part-00000.jsonl"), researchers.map(enc(_)))
    writeLines(erDir.resolve("decisions/accepted/part-00000.jsonl"), Vector.empty)
    Written(hadoopDir, erDir, hadoopRun, erRun, researcher)
  }

  private def writeLines(path: Path, lines: Vector[String]): Unit = {
    Files.createDirectories(path.getParent)
    val _ = Files.write(path, lines.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8))
  }
}

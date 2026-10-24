package scholarchain.hadoop.jobs

import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{LongWritable, NullWritable, Text}
import org.apache.hadoop.mapreduce.{Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, TextInputFormat}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{Provenance, SourceType, WorkRecord}
import scholarchain.hadoop.contracts.{ConflictRecord, OversizeTeam, StatEntry}
import scholarchain.hadoop.mr.{CompositeKey, ConfKeys, Counters, NamedOutputs}
import scholarchain.hadoop.teams.PairExpansion
import upickle.default.{read, write}

/**
 * Job 5, `teams` (MapReduce): publication teams, author-paper records, and coauthor pair
 * candidates.
 *
 * Map (works from `normalize`): works whose source is in `hadoop.teams.sources` are emitted with
 * key `<workId>\u0000<source>|<sourceRecordId>`; value: the work JSON. Others are counted
 * (`SKIPPED_NON_TEAM_SOURCE`). Partition: StablePartition over the work ID; reducers =
 * `hadoop.partitions.teams`.
 *
 * Reduce (per work ID): the first record in `<source>|<sourceRecordId>` order is the team basis
 * (policy `team-basis-smallest-source-record-v1`). Every other record with the same work ID (for
 * example two dblp keys with one DOI) is written to `conflicts` as NOT_SELECTED and counted as
 * `DUPLICATE` (same normalized author sequence) or `CONFLICT` (different sequence), so one paper
 * never contributes its pairs twice. For the basis the reducer writes the team, n authorships, and
 * either n * (n - 1) / 2 pairs or, above `maxPairExpansionTeamSize`, an `oversize-teams` record.
 * Counters: `TEAMS`, `AUTHORSHIPS`, `EMITTED_PAIR`, `LARGE_AUTHOR_TEAM`, `OVERSIZE_AUTHOR_TEAM`,
 * `SINGLE_AUTHOR_TEAM`, and team-size buckets `TEAM_SIZE_<range>`.
 */
object TeamJob {
  val Stage = "teams"
  val BasisPolicy = "team-basis-smallest-source-record-v1"

  def configure(job: Job, works: Path, reducers: Int): Unit = {
    job.setJobName(s"scholarchain-$Stage")
    job.setJarByClass(classOf[TeamReducer])
    FileInputFormat.addInputPath(job, works)
    job.setInputFormatClass(classOf[TextInputFormat])
    job.setMapperClass(classOf[TeamMapper])
    JobWiring.shuffle(job, reducers)
    job.setReducerClass(classOf[TeamReducer])
  }

  def sizeBucket(n: Int): String =
    if (n <= 1) "1"
    else if (n == 2) "2"
    else if (n <= 5) "3-5"
    else if (n <= 10) "6-10"
    else if (n <= 20) "11-20"
    else if (n <= 50) "21-50"
    else if (n <= 100) "51-100"
    else if (n <= 500) "101-500"
    else "501+"
}

class TeamMapper extends Mapper[LongWritable, Text, Text, Text] {
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  private var sources = Set.empty[SourceType]
  private val group = Counters.group(TeamJob.Stage)

  override def setup(context: Ctx): Unit =
    sources = ConfKeys
      .reqStrings(context.getConfiguration, ConfKeys.TeamSources)
      .flatMap(SourceType.fromWire)
      .toSet

  override def map(key: LongWritable, value: Text, context: Ctx): Unit = {
    val w = read[WorkRecord](value.toString)
    context.getCounter(group, Counters.Input).increment(1L)
    if (!sources.contains(w.source))
      context.getCounter(group, "SKIPPED_NON_TEAM_SOURCE").increment(1L)
    else context.write(CompositeKey.of(w.workId, s"${w.source.wire}|${w.sourceRecordId}"), value)
  }
}

class TeamReducer extends Reducer[Text, Text, NullWritable, Text] {
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private var out: NamedOutputs = scala.compiletime.uninitialized
  private var runId = ""
  private var large = 0
  private var maxExpand = 0
  private var maxTeam = StatEntry("maxTeamSize", 0L, "")
  private var maxPairs = StatEntry("largestPairExpansion", 0L, "")
  private var maxPotential = StatEntry("largestPotentialPairExpansion", 0L, "")
  private val group = Counters.group(TeamJob.Stage)

  override def setup(context: Ctx): Unit = {
    val conf = context.getConfiguration
    out = new NamedOutputs(context)
    runId = ConfKeys.req(conf, ConfKeys.RunId)
    large = ConfKeys.reqInt(conf, ConfKeys.LargeTeamThreshold)
    maxExpand = ConfKeys.reqInt(conf, ConfKeys.MaxPairExpansionTeamSize)
  }

  override def cleanup(context: Ctx): Unit = {
    Vector(maxTeam, maxPairs, maxPotential).filter(_.value > 0).foreach(s =>
      out.write("stats", write(s))
    )
    out.close()
  }

  private def count(context: Ctx, name: String, n: Long = 1L): Unit =
    context.getCounter(group, name).increment(n)

  private def encode[A: upickle.default.Writer: scholarchain.core.validation.Validator](a: A)
      : String =
    CoreJson.encode(a).fold(
      e => throw new IllegalStateException(s"invalid team output: $e"),
      identity
    )

  override def reduce(key: Text, values: java.lang.Iterable[Text], context: Ctx): Unit = {
    var basis: WorkRecord = null
    values.forEach { v =>
      val w = read[WorkRecord](v.toString)
      if (basis == null) basis = w
      else {
        val same = w.authors.map(_.normalizedName) == basis.authors.map(_.normalizedName)
        count(context, if (same) Counters.Duplicate else Counters.Conflict)
        out.write(
          "conflicts",
          encode(
            ConflictRecord(
              ConflictRecord.SchemaVersion,
              TeamJob.Stage,
              "work",
              w.workId,
              if (same) "WORK_ID_SHARED_SAME_AUTHORS" else "WORK_ID_SHARED_DIFFERENT_AUTHORS",
              "NOT_SELECTED",
              1L,
              v.toString,
              Provenance.canonical(
                w.provenance.sources,
                Vector(w.sourceRecordId),
                runId,
                PairExpansion.Producer,
                PairExpansion.Version,
                w.provenance.contentHash
              )
            )
          )
        )
      }
    }
    emitTeam(context, basis)
  }

  private def emitTeam(context: Ctx, w: WorkRecord): Unit = {
    val n = w.authors.size
    out.write("teams", encode(PairExpansion.team(w, runId)))
    count(context, "TEAMS")
    count(context, s"TEAM_SIZE_${TeamJob.sizeBucket(n)}")
    PairExpansion.authorships(w, runId).foreach { a =>
      out.write("authorships", encode(a))
      count(context, "AUTHORSHIPS")
    }
    maxTeam = StatEntry.better(maxTeam, StatEntry("maxTeamSize", n.toLong, w.workId))
    val potential = PairExpansion.pairCount(n)
    maxPotential = StatEntry.better(
      maxPotential,
      StatEntry("largestPotentialPairExpansion", potential, w.workId)
    )
    if (n > large) count(context, Counters.LargeAuthorTeam)
    if (n == 1) count(context, "SINGLE_AUTHOR_TEAM")
    if (n > maxExpand) {
      count(context, Counters.OversizeAuthorTeam)
      count(context, "PAIRS_NOT_EXPANDED", potential)
      out.write(
        "oversize-teams",
        encode(
          OversizeTeam(
            OversizeTeam.SchemaVersion,
            w.workId,
            w.source,
            w.sourceRecordId,
            w.year,
            n,
            maxExpand,
            potential,
            "PAIRS_NOT_EXPANDED",
            PairExpansion.provenance(w, runId)
          )
        )
      )
    } else {
      var emitted = 0L
      PairExpansion.pairs(w, runId).foreach { p =>
        out.write("pairs", encode(p))
        emitted += 1
      }
      count(context, Counters.EmittedPair, emitted)
      maxPairs = StatEntry.better(maxPairs, StatEntry("largestPairExpansion", emitted, w.workId))
    }
  }
}

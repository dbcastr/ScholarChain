package scholarchain.hadoop.mr

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.io.{NullWritable, Text}
import org.apache.hadoop.mapreduce.TaskInputOutputContext
import org.apache.hadoop.mapreduce.lib.output.MultipleOutputs
import scholarchain.core.model.SourceType
import scholarchain.core.config.HadoopConfig

/** Counter names. Each job uses group `scholarchain.<stage>`; names may be prefixed by dataset. */
object Counters {
  val Input = "INPUT_RECORDS"
  val Accepted = "ACCEPTED"
  val Rejected = "REJECTED"
  val Duplicate = "DUPLICATE"
  val Conflict = "CONFLICT"
  val OversizeBlock = "OVERSIZE_BLOCK"
  val OversizeAuthorTeam = "OVERSIZE_AUTHOR_TEAM"
  val LargeAuthorTeam = "LARGE_AUTHOR_TEAM"
  val EmittedPair = "EMITTED_PAIR"
  val MissingKey = "MISSING_KEY"
  val SchemaFailure = "SCHEMA_FAILURE"
  val UnsupportedRecord = "UNSUPPORTED_RECORD"
  val OutOfScope = "OUT_OF_SCOPE"
  val MissingRequiredField = "MISSING_REQUIRED_FIELD"
  val InvalidIdentifier = "INVALID_IDENTIFIER"

  /** A present field of the wrong JSON type or shape inside a retained record (value reject). */
  val InvalidValue = "INVALID_VALUE"

  /** A derived entity (venue, institution, topic, abstract) that fails its core contract. */
  val DerivedRejected = "DERIVED_REJECTED"
  val TruncatedRecord = "TRUNCATED_RECORD"

  def group(stage: String): String = s"scholarchain.$stage"
}

/** Configuration keys that carry run settings from the driver to every task. */
object ConfKeys {
  val RunId = "scholarchain.run.id"
  val InputRoot = "scholarchain.input.root"
  def snapshot(s: SourceType): String = s"scholarchain.snapshot.${s.wire}"
  val DblpDtdPath = "scholarchain.dblp.dtd.path"
  val DblpEncoding = "scholarchain.dblp.encoding"
  val DblpRecordElements = "scholarchain.dblp.recordElements"
  val DblpRetainedTypes = "scholarchain.dblp.retainedRecordTypes"
  val DblpYearStart = "scholarchain.dblp.yearStart"
  val DblpYearEnd = "scholarchain.dblp.yearEnd"
  val DblpMaxRecordBytes = "scholarchain.dblp.maxRecordBytes"
  val VenuePolicyVersion = "scholarchain.venuePolicyVersion"
  val TeamSources = "scholarchain.teams.sources"
  val LargeTeamThreshold = "scholarchain.teams.largeTeamThreshold"
  val MaxPairExpansionTeamSize = "scholarchain.teams.maxPairExpansionTeamSize"
  val MaxBlockSize = "scholarchain.blocking.maxBlockSize"
  val OversizeSampleMembers = "scholarchain.blocking.oversizeSampleMembers"
  val TitleKeyTokens = "scholarchain.blocking.titleKeyTokens"
  val MaxCoauthorContext = "scholarchain.blocking.maxCoauthorContext"
  val BlockingPolicyVersion = "scholarchain.blocking.policyVersion"
  val FeaturePolicyVersion = "scholarchain.blocking.featurePolicyVersion"
  val MaxIdGroupMembers = "scholarchain.identifiers.maxGroupMembers"
  val MaxProvenanceIds = "scholarchain.provenance.maxSourceRecordIds"
  val MaxRejectExcerptChars = "scholarchain.rejects.maxExcerptChars"

  /** Copies every task-relevant value of the configuration section into a Hadoop configuration. */
  def write(conf: Configuration, runId: String, c: HadoopConfig): Unit = {
    conf.set(RunId, runId)
    conf.set(InputRoot, c.inputRoot)
    c.snapshots.foreach { case (s, d) => conf.set(snapshot(s), d) }
    conf.setStrings(DblpRecordElements, c.dblp.recordElements*)
    conf.setStrings(DblpRetainedTypes, c.dblp.retainedRecordTypes*)
    conf.setInt(DblpYearStart, c.dblp.yearStart)
    conf.setInt(DblpYearEnd, c.dblp.yearEnd)
    conf.setInt(DblpMaxRecordBytes, c.dblp.maxRecordBytes)
    conf.set(VenuePolicyVersion, c.venuePolicyVersion)
    conf.setStrings(TeamSources, c.teams.sources.map(_.wire)*)
    conf.setInt(LargeTeamThreshold, c.teams.largeTeamThreshold)
    conf.setInt(MaxPairExpansionTeamSize, c.teams.maxPairExpansionTeamSize)
    conf.setInt(MaxBlockSize, c.blocking.maxBlockSize)
    conf.setInt(OversizeSampleMembers, c.blocking.oversizeSampleMembers)
    conf.setInt(TitleKeyTokens, c.blocking.titleKeyTokens)
    conf.setInt(MaxCoauthorContext, c.blocking.maxCoauthorContext)
    conf.set(BlockingPolicyVersion, c.blocking.blockingPolicyVersion)
    conf.set(FeaturePolicyVersion, c.blocking.featurePolicyVersion)
    conf.setInt(MaxIdGroupMembers, c.maxIdGroupMembers)
    conf.setInt(MaxProvenanceIds, c.maxProvenanceIds)
    conf.setInt(MaxRejectExcerptChars, c.maxRejectExcerptChars)
  }

  /** A required string; tasks fail fast rather than default. */
  def req(conf: Configuration, key: String): String = {
    val v = conf.get(key)
    if (v == null || v.trim.isEmpty)
      throw new IllegalStateException(s"missing job configuration '$key' (set by the driver)")
    v
  }

  def reqInt(conf: Configuration, key: String): Int = req(conf, key).trim.toInt

  def reqStrings(conf: Configuration, key: String): Vector[String] =
    req(conf, key).split(',').toVector.map(_.trim).filter(_.nonEmpty)

  def snapshotOf(conf: Configuration, s: SourceType): String = req(conf, snapshot(s))
}

/** Writes JSON lines to named output directories through MultipleOutputs. */
final class NamedOutputs(ctx: TaskInputOutputContext[?, ?, NullWritable, Text]) {
  private val mos = new MultipleOutputs[NullWritable, Text](ctx)
  private val line = new Text()

  /** Writes one line under `<job output>/<dataset>/part-<m|r>-NNNNN`. */
  def write(dataset: String, json: String): Unit = {
    line.set(json)
    mos.write(NullWritable.get(), line, s"$dataset/part")
  }

  def close(): Unit = mos.close()
}

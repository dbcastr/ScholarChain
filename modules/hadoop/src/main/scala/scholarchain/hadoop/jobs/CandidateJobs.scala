package scholarchain.hadoop.jobs

import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{LongWritable, NullWritable, Text}
import org.apache.hadoop.mapreduce.{Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, TextInputFormat}
import scholarchain.core.json.CoreJson
import scholarchain.core.json.MapCodecs.sortedDoubleMapRW
import scholarchain.core.ids.IdOrdering
import scholarchain.core.model.{MatchEntityKind, Provenance, SourceSnapshot, SourceType, WorkRecord}
import scholarchain.core.model.{CandidateRef, MatchCandidate}
import scholarchain.hadoop.contracts.{OversizeBlock, StatEntry}
import scholarchain.hadoop.features.{BlockMember, BlockingKeys, MatchFeatures}
import scholarchain.hadoop.mr.{CompositeKey, ConfKeys, Counters, NamedOutputs}
import upickle.default.{macroRW, read, write, ReadWriter}

/** A candidate pair from one block (format `candidate-draft-v1`, internal to jobs 3 and 4). */
final case class CandidateDraft(
    entityKind: MatchEntityKind,
    a: CandidateRef,
    b: CandidateRef,
    features: Map[String, Double],
    blockKey: String,
    sources: Vector[SourceSnapshot]
)
object CandidateDraft {
  implicit val rw: ReadWriter[CandidateDraft] = macroRW
}

/**
 * Job 3, `blocking` (MapReduce): bounded researcher and work blocking with feature construction.
 *
 * Map (works from `normalize`): every work gives one `W` member and one `R` member per author
 * mention ([[BlockMember]]); each member is emitted once per blocking key ([[BlockingKeys]]). Key
 * `<blockKey>\u0000<member sort key>`; value: member JSON. Partition: StablePartition over the
 * block key; reducers = `hadoop.partitions.blocking`.
 *
 * Reduce (per block, members in sort-key order): at most `maxBlockSize` members are buffered. A
 * larger block produces no pairs: it is counted (`OVERSIZE_BLOCK`) and written to `oversize-blocks`
 * with its exact size, the first members (sample size from configuration), and provenance (every
 * member's dataset and snapshot, the smallest `maxSourceRecordIds` source record IDs), so a
 * pathological common name or title cannot overwhelm a reducer (memory O(maxBlockSize), pairs
 * O(maxBlockSize^2)). A bounded block emits every member pair i < j as a [[CandidateDraft]] with
 * [[MatchFeatures]], except work pairs that already share a work ID (exact identifier,
 * `EXACT_ID_PAIR_SKIPPED`).
 */
object BlockingJob {
  val Stage = "blocking"
  val Producer = "hadoop.blocking"

  def configure(job: Job, works: Path, reducers: Int): Unit = {
    job.setJobName(s"scholarchain-$Stage")
    job.setJarByClass(classOf[BlockingReducer])
    FileInputFormat.addInputPath(job, works)
    job.setInputFormatClass(classOf[TextInputFormat])
    job.setMapperClass(classOf[BlockingMapper])
    JobWiring.shuffle(job, reducers)
    job.setReducerClass(classOf[BlockingReducer])
  }
}

class BlockingMapper extends Mapper[LongWritable, Text, Text, Text] {
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  private var maxCoauthors = 0
  private var titleTokens = 0
  private val group = Counters.group(BlockingJob.Stage)

  override def setup(context: Ctx): Unit = {
    maxCoauthors = ConfKeys.reqInt(context.getConfiguration, ConfKeys.MaxCoauthorContext)
    titleTokens = ConfKeys.reqInt(context.getConfiguration, ConfKeys.TitleKeyTokens)
  }

  override def map(key: LongWritable, value: Text, context: Ctx): Unit = {
    val w = read[WorkRecord](value.toString)
    context.getCounter(group, Counters.Input).increment(1L)
    if (w.authors.size > maxCoauthors)
      context.getCounter(group, "COAUTHOR_CONTEXT_CAPPED").increment(1L)
    val snapshot = ConfKeys.snapshotOf(context.getConfiguration, w.source)
    BlockMember.ofWork(w, snapshot, maxCoauthors).foreach { m =>
      val keys = BlockingKeys.of(m, titleTokens)
      if (keys.isEmpty) context.getCounter(group, s"${m.kind}.${Counters.MissingKey}").increment(1L)
      val json = write(m)
      keys.foreach(k => context.write(CompositeKey.of(k, m.sortKey), new Text(json)))
    }
  }
}

class BlockingReducer extends Reducer[Text, Text, NullWritable, Text] {
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private var out: NamedOutputs = scala.compiletime.uninitialized
  private var maxBlock = 0
  private var runId = ""
  private var blockingPolicy = ""
  private var largest = StatEntry("largestBlock", 0L, "")
  private var largestExpanded = StatEntry("largestExpandedBlock", 0L, "")
  private val group = Counters.group(BlockingJob.Stage)
  private var sampleSize = 0
  private var maxProvIds = 0
  private var snapshots = Map.empty[SourceType, String]

  override def setup(context: Ctx): Unit = {
    val conf = context.getConfiguration
    out = new NamedOutputs(context)
    maxBlock = ConfKeys.reqInt(conf, ConfKeys.MaxBlockSize)
    runId = ConfKeys.req(conf, ConfKeys.RunId)
    blockingPolicy = ConfKeys.req(conf, ConfKeys.BlockingPolicyVersion)
    sampleSize = ConfKeys.reqInt(conf, ConfKeys.OversizeSampleMembers)
    maxProvIds = ConfKeys.reqInt(conf, ConfKeys.MaxProvenanceIds)
    snapshots =
      SourceType.values.flatMap(s => Option(conf.get(ConfKeys.snapshot(s))).map(s -> _)).toMap
  }

  override def cleanup(context: Ctx): Unit = {
    if (largest.value > 0) out.write("stats", write(largest))
    if (largestExpanded.value > 0) out.write("stats", write(largestExpanded))
    out.close()
  }

  private def count(context: Ctx, name: String, n: Long = 1L): Unit =
    context.getCounter(group, name).increment(n)

  override def reduce(key: Text, values: java.lang.Iterable[Text], context: Ctx): Unit = {
    val blockKey = CompositeKey.group(key)
    val buffer = scala.collection.mutable.ArrayBuffer.empty[BlockMember]
    // Provenance of an oversize block, in bounded memory: every member's dataset (a handful) and
    // the smallest maxSourceRecordIds + 1 source record IDs (the extra one detects the cap).
    val sources = scala.collection.mutable.TreeSet.empty[String]
    val srids = scala.collection.mutable.TreeSet.empty[String](using IdOrdering)
    def note(m: BlockMember): Unit = {
      sources += m.source.wire
      srids += m.sourceRecordId
      if (srids.size > maxProvIds + 1) srids -= srids.last
    }
    var n = 0L
    values.forEach { v =>
      n += 1
      if (n <= maxBlock) buffer += read[BlockMember](v.toString)
      else note(read[BlockMember](v.toString))
    }
    count(context, "BLOCKS")
    largest = StatEntry.better(largest, StatEntry("largestBlock", n, blockKey))
    val kind = if (blockKey.startsWith("R|")) MatchEntityKind.Researcher else MatchEntityKind.Work
    if (n > maxBlock) {
      count(context, Counters.OversizeBlock)
      count(context, "OVERSIZE_BLOCK_MEMBERS", n)
      buffer.foreach(note)
      val capped = srids.size > maxProvIds
      if (capped) count(context, "OVERSIZE_BLOCK_PROVENANCE_CAPPED")
      val report = OversizeBlock(
        OversizeBlock.SchemaVersion,
        blockKey,
        kind,
        n,
        maxBlock,
        buffer.take(sampleSize).map(_.id).toVector,
        "NO_CANDIDATES_GENERATED",
        blockingPolicy,
        capped,
        Provenance.canonical(
          sources.toVector.flatMap(SourceType.fromWire).map(s => SourceSnapshot(s, snapshots(s))),
          srids.toVector.take(maxProvIds),
          runId,
          BlockingJob.Producer,
          blockingPolicy,
          None
        )
      )
      out.write(
        "oversize-blocks",
        CoreJson.encode(report).fold(e => throw new IllegalStateException(e.toString), identity)
      )
    } else if (n >= 2) {
      largestExpanded =
        StatEntry.better(largestExpanded, StatEntry("largestExpandedBlock", n, blockKey))
      var i = 0
      while (i < buffer.size) {
        var j = i + 1
        while (j < buffer.size) {
          val x = buffer(i)
          val y = buffer(j)
          if (x.sortKey == y.sortKey) count(context, "REPEATED_MEMBER")
          else if (x.kind == "W" && x.workId == y.workId) count(context, "EXACT_ID_PAIR_SKIPPED")
          else {
            val draft = CandidateDraft(
              kind,
              x.ref,
              y.ref,
              MatchFeatures.of(x, y),
              blockKey,
              Provenance.canonicalSources(Vector(
                SourceSnapshot(x.source, x.snapshot),
                SourceSnapshot(y.source, y.snapshot)
              ))
            )
            out.write("drafts", write(draft))
            count(context, "CANDIDATE_DRAFTS")
          }
          j += 1
        }
        i += 1
      }
    } else count(context, "SINGLETON_BLOCK")
  }
}

/**
 * Job 4, `candidates` (MapReduce): consolidates candidate drafts from all blocks into one
 * [[MatchCandidate]] per record pair.
 *
 * Map (drafts from `blocking`): key `<entityKind>|<key(a)>|<key(b)>\u0000<blockKey>`, sides in
 * canonical order ([[CandidateJob.pairKey]]); value: the draft. Partition: StablePartition over the
 * pair; reducers = `hadoop.partitions.candidates`. Reduce: block keys are merged (canonical set); a
 * pair seen in several blocks is counted as `DUPLICATE`; drafts whose features differ (impossible
 * for deterministic features; checked) are counted as `CONFLICT` and the first in block-key order
 * is kept.
 */
object CandidateJob {
  val Stage = "candidates"
  val Producer = "hadoop.candidates"
  val Version = "candidates-v1"

  /**
   * Group (and partition) key of a draft: `<entityKind>|<key(a)>|<key(b)>` with the sides in the
   * canonical MatchCandidate order (`key(a) <= key(b)` under IdOrdering), so the key can be
   * recomputed from a written MatchCandidate's `entityKind`, `a`, and `b`.
   */
  def pairKey(d: CandidateDraft): String = {
    val (x, y) = (CandidateRef.key(d.a), CandidateRef.key(d.b))
    val (lo, hi) = if (IdOrdering.compare(x, y) <= 0) (x, y) else (y, x)
    s"${d.entityKind.wire}|$lo|$hi"
  }

  def configure(job: Job, drafts: Path, reducers: Int): Unit = {
    job.setJobName(s"scholarchain-$Stage")
    job.setJarByClass(classOf[CandidateReducer])
    FileInputFormat.addInputPath(job, drafts)
    job.setInputFormatClass(classOf[TextInputFormat])
    job.setMapperClass(classOf[CandidateMapper])
    JobWiring.shuffle(job, reducers)
    job.setReducerClass(classOf[CandidateReducer])
  }
}

class CandidateMapper extends Mapper[LongWritable, Text, Text, Text] {
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  override def map(key: LongWritable, value: Text, context: Ctx): Unit = {
    val d = read[CandidateDraft](value.toString)
    context.getCounter(Counters.group(CandidateJob.Stage), Counters.Input).increment(1L)
    context.write(CompositeKey.of(CandidateJob.pairKey(d), d.blockKey), value)
  }
}

class CandidateReducer extends Reducer[Text, Text, NullWritable, Text] {
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private var out: NamedOutputs = scala.compiletime.uninitialized
  private var runId = ""
  private var blockingPolicy = ""
  private var featurePolicy = ""
  private val group = Counters.group(CandidateJob.Stage)

  override def setup(context: Ctx): Unit = {
    val conf = context.getConfiguration
    out = new NamedOutputs(context)
    runId = ConfKeys.req(conf, ConfKeys.RunId)
    blockingPolicy = ConfKeys.req(conf, ConfKeys.BlockingPolicyVersion)
    featurePolicy = ConfKeys.req(conf, ConfKeys.FeaturePolicyVersion)
  }

  override def cleanup(context: Ctx): Unit = out.close()

  override def reduce(key: Text, values: java.lang.Iterable[Text], context: Ctx): Unit = {
    var first: CandidateDraft = null
    val blocks = Vector.newBuilder[String]
    var n = 0
    values.forEach { v =>
      val d = read[CandidateDraft](v.toString)
      n += 1
      if (first == null) first = d
      else if (d.features != first.features)
        context.getCounter(group, Counters.Conflict).increment(1L)
      blocks += d.blockKey
    }
    if (n > 1) context.getCounter(group, Counters.Duplicate).increment((n - 1).toLong)
    // MatchCandidate.create orders the sides, canonicalizes the block keys, and computes the ID.
    // Drafts are distinct members of one block, so a Left (self-pair, bad policy version) is a
    // defect: fail the task rather than drop the pair.
    val c = MatchCandidate
      .create(
        first.entityKind,
        first.a,
        first.b,
        first.features,
        blocks.result(),
        blockingPolicy,
        featurePolicy,
        Provenance.canonical(
          first.sources,
          Vector(first.a.sourceRecordId, first.b.sourceRecordId),
          runId,
          CandidateJob.Producer,
          CandidateJob.Version,
          None
        )
      )
      .fold(e => throw new IllegalStateException(s"invalid candidate $key: $e"), identity)
    out.write(
      "match-candidates",
      CoreJson.encode(c).fold(
        e => throw new IllegalStateException(s"invalid candidate: $e"),
        identity
      )
    )
    context.getCounter(group, s"${first.entityKind.wire}.MATCH_CANDIDATES").increment(1L)
  }
}

package scholarchain.hadoop.jobs

import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{LongWritable, NullWritable, Text}
import org.apache.hadoop.mapreduce.{Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{MultipleInputs, TextInputFormat}
import scholarchain.core.ids.IdOrdering
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{Provenance, SourceSnapshot, SourceType, WorkRecord}
import scholarchain.core.model.{
  CitationEndpoint,
  CitationLink,
  ExactIdGroup,
  ExternalId,
  IdMember,
  ResearcherProfileEvidence
}
import scholarchain.hadoop.contracts.StatEntry
import scholarchain.hadoop.mr.{CompositeKey, ConfKeys, Counters, NamedOutputs}
import upickle.default.{read, write}

/**
 * Job 2, `identifiers` (MapReduce): exact identifier extraction and join preparation.
 *
 * Map (works, profiles, citations from `normalize`): one output per exact identifier a record
 * carries. Key `<idKey>\u0000<member ref>\t<sourceRecordId>`; value: [[IdMember]] JSON. The source
 * record ID in the sort key makes the member kept for a repeated ref (for example one citation
 * endpoint cited by many citations) the one with the smallest source record ID, a choice that
 * depends on content only, never on map-task or merge order. ID keys: `doi:<doi>`, `dblp:<key>`,
 * `openalex:W..`, `omid:br/..` (work level); `orcid:<iD>`, `openalex:A..` (person level). Member
 * refs: `work:<source>:<sourceRecordId>`, the mention ID, `profile:<source>:<id>`,
 * `profile-claim:<source>:<id>`, `citation-endpoint:<sorted ids>`. Partition:
 * [[scholarchain.hadoop.mr.StablePartition]] over the ID key.
 *
 * Reduce (per ID key, members in ref order, repeated refs collapsed): emits an [[ExactIdGroup]] for
 * every key held by two or more distinct members (`SINGLETON_KEY` otherwise). Counters: `DUPLICATE`
 * (a work-level key carried by two or more distinct work records of one source), `CONFLICT`
 * (members disagree on another exact identifier type of the same level), `OVERSIZE_ID_GROUP`
 * (members beyond `maxGroupMembers` are counted but not listed).
 */
object IdentifierJob {
  val Stage = "identifiers"
  val Producer = "hadoop.identifiers"
  val Version = "identifiers-v1"
  val WorkTypes: Vector[String] = Vector("doi", "dblp", "openalex-work", "omid")
  val PersonTypes: Vector[String] = Vector("orcid", "openalex-author")

  def configure(
      job: Job,
      works: Option[Path],
      profiles: Option[Path],
      citations: Option[Path],
      reducers: Int
  ): Unit = {
    job.setJobName(s"scholarchain-$Stage")
    job.setJarByClass(classOf[IdentifierReducer])
    works.foreach(MultipleInputs.addInputPath(
      job,
      _,
      classOf[TextInputFormat],
      classOf[WorkIdMapper]
    ))
    profiles.foreach(MultipleInputs.addInputPath(
      job,
      _,
      classOf[TextInputFormat],
      classOf[ProfileIdMapper]
    ))
    citations.foreach(MultipleInputs.addInputPath(
      job,
      _,
      classOf[TextInputFormat],
      classOf[CitationIdMapper]
    ))
    JobWiring.shuffle(job, reducers)
    job.setReducerClass(classOf[IdentifierReducer])
  }

  /**
   * The group key of a member identifier, by core's `ExactIdGroup.keyOf`. Inputs are this run's
   * normalized outputs, which already passed the core validators, so an unknown type or invalid
   * value is a contract defect: the task fails loudly instead of dropping the identifier.
   */
  def idKey(idType: String, value: String): String =
    ExactIdGroup
      .keyOf(idType, value)
      .getOrElse(
        throw new IllegalArgumentException(s"no exact-ID group key for $idType '$value'")
      )

  /** (idKey, member) pairs for one work record and its mentions. */
  def ofWork(w: WorkRecord): Vector[(String, IdMember)] = {
    val ids = Vector(
      w.doi.map(ExternalId("doi", _)),
      w.dblpKey.map(ExternalId("dblp", _)),
      w.openAlexWorkId.map(ExternalId("openalex-work", _)),
      w.omid.map(ExternalId("omid", _))
    ).flatten
    val member = IdMember(
      s"work:${w.source.wire}:${w.sourceRecordId}",
      "work",
      w.source,
      w.sourceRecordId,
      Some(w.workId),
      None,
      ids
    )
    val mentions = w.authors.flatMap { m =>
      val mids = Vector(
        m.orcid.map(ExternalId("orcid", _)),
        m.openAlexAuthorId.map(ExternalId("openalex-author", _))
      ).flatten
      val mm = IdMember(
        m.mentionId,
        "mention",
        m.source,
        m.sourceRecordId,
        Some(m.workId),
        Some(m.mentionId),
        mids
      )
      mids.map(i => idKey(i.idType, i.value) -> mm)
    }
    ids.map(i => idKey(i.idType, i.value) -> member) ++ mentions
  }

  def ofProfile(p: ResearcherProfileEvidence): Vector[(String, IdMember)] = {
    val ids = Vector(
      p.orcid.map(ExternalId("orcid", _)),
      p.openAlexAuthorId.map(ExternalId("openalex-author", _))
    ).flatten
    val member = IdMember(
      s"profile:${p.source.wire}:${p.sourceRecordId}",
      "profile",
      p.source,
      p.sourceRecordId,
      None,
      None,
      ids
    )
    val claim = IdMember(
      s"profile-claim:${p.source.wire}:${p.sourceRecordId}",
      "profile-claim",
      p.source,
      p.sourceRecordId,
      None,
      None,
      ids
    )
    ids.map(i => idKey(i.idType, i.value) -> member) ++
      p.workDois.map(d => idKey("doi", d) -> claim)
  }

  def ofCitation(c: CitationLink): Vector[(String, IdMember)] =
    Vector(c.citing, c.cited).flatMap { e =>
      val ids = endpointIds(e)
      val ref = "citation-endpoint:" +
        ids.map(i => idKey(i.idType, i.value)).sorted(IdOrdering).mkString(",")
      val member =
        IdMember(ref, "citation-endpoint", SourceType.OpenCitations, c.oci, e.workId, None, ids)
      ids.map(i => idKey(i.idType, i.value) -> member)
    }

  private def endpointIds(e: CitationEndpoint): Vector[ExternalId] =
    e.dois.map(ExternalId("doi", _)) ++ e.openAlexWorkIds.map(ExternalId("openalex-work", _)) ++
      e.omids.map(ExternalId("omid", _))

  /** Sort key of a member: its ref, a tab, its source record ID (neither contains a tab). */
  def sortKeyOf(m: IdMember): String = s"${m.ref}\t${m.sourceRecordId}"

  /** The member ref of a sort key built by [[sortKeyOf]]. */
  def refOf(sortKey: String): String = {
    val i = sortKey.indexOf('\t')
    if (i < 0) sortKey else sortKey.substring(0, i)
  }

  /** The identifier level of a key: work-level or person-level types it is compared on. */
  def levelOf(idKey: String): Vector[String] =
    if (idKey.startsWith("orcid:") || idKey.startsWith("openalex:A")) PersonTypes else WorkTypes
}

abstract class IdMapperBase extends Mapper[LongWritable, Text, Text, Text] {
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  protected def members(json: String): Vector[(String, IdMember)]
  override def map(key: LongWritable, value: Text, context: Ctx): Unit = {
    context.getCounter(Counters.group(IdentifierJob.Stage), Counters.Input).increment(1L)
    members(value.toString).foreach { case (k, m) =>
      context.write(CompositeKey.of(k, IdentifierJob.sortKeyOf(m)), new Text(write(m)))
    }
  }
}
class WorkIdMapper extends IdMapperBase {
  protected def members(json: String) = IdentifierJob.ofWork(read[WorkRecord](json))
}
class ProfileIdMapper extends IdMapperBase {
  protected def members(json: String) =
    IdentifierJob.ofProfile(read[ResearcherProfileEvidence](json))
}
class CitationIdMapper extends IdMapperBase {
  protected def members(json: String) = IdentifierJob.ofCitation(read[CitationLink](json))
}

class IdentifierReducer extends Reducer[Text, Text, NullWritable, Text] {
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private var out: NamedOutputs = scala.compiletime.uninitialized
  private var runId = ""
  private var maxMembers = 0
  private var maxProvIds = 0
  private var snapshots = Map.empty[SourceType, String]
  private var largest = StatEntry("largestIdGroup", 0L, "")
  private val group = Counters.group(IdentifierJob.Stage)

  override def setup(context: Ctx): Unit = {
    val conf = context.getConfiguration
    out = new NamedOutputs(context)
    runId = ConfKeys.req(conf, ConfKeys.RunId)
    maxMembers = ConfKeys.reqInt(conf, ConfKeys.MaxIdGroupMembers)
    maxProvIds = ConfKeys.reqInt(conf, ConfKeys.MaxProvenanceIds)
    snapshots =
      SourceType.values.flatMap(s => Option(conf.get(ConfKeys.snapshot(s))).map(s -> _)).toMap
  }

  override def cleanup(context: Ctx): Unit = {
    if (largest.value > 0) out.write("stats", write(largest))
    out.close()
  }

  private def count(context: Ctx, name: String, n: Long = 1L): Unit =
    context.getCounter(group, name).increment(n)

  override def reduce(key: Text, values: java.lang.Iterable[Text], context: Ctx): Unit = {
    val idKey = CompositeKey.group(key)
    val level = IdentifierJob.levelOf(idKey)
    var lastRef = ""
    var n = 0L
    val listed = Vector.newBuilder[IdMember]
    val sources = scala.collection.mutable.TreeSet.empty[String]
    val workRefsBySource = scala.collection.mutable.Map.empty[SourceType, Int]
    val firstValue = scala.collection.mutable.Map.empty[String, String]
    val conflicting = scala.collection.mutable.TreeSet.empty[String]
    val provIds = scala.collection.mutable.TreeSet.empty[String](using IdOrdering)
    values.forEach { v =>
      val ref = IdentifierJob.refOf(CompositeKey.sort(key))
      if (ref == lastRef) count(context, "REPEATED_MEMBER")
      else {
        lastRef = ref
        n += 1
        val m = read[IdMember](v.toString)
        if (n <= maxMembers) listed += m
        sources += m.source.wire
        if (provIds.size < maxProvIds) provIds += m.sourceRecordId
        if (m.recordKind == "work")
          workRefsBySource.update(m.source, workRefsBySource.getOrElse(m.source, 0) + 1)
        val comparable =
          if (level eq IdentifierJob.PersonTypes) m.recordKind == "mention" ||
          m.recordKind == "profile"
          else m.recordKind == "work" || m.recordKind == "citation-endpoint"
        if (comparable)
          m.ids.filter(i => level.contains(i.idType)).foreach { i =>
            firstValue.get(i.idType) match {
              case None => firstValue.update(i.idType, i.value)
              case Some(f) => if (f != i.value) conflicting += i.idType
            }
          }
      }
    }
    if (n < 2) count(context, "SINGLETON_KEY")
    else {
      val duplicate = workRefsBySource.values.exists(_ > 1)
      if (duplicate) count(context, Counters.Duplicate)
      if (conflicting.nonEmpty) count(context, Counters.Conflict)
      if (n > maxMembers) count(context, "OVERSIZE_ID_GROUP")
      largest = StatEntry.better(largest, StatEntry("largestIdGroup", n, idKey))
      val prov = Provenance.canonical(
        sources.toVector.flatMap(w => SourceType.fromWire(w)).map(s =>
          SourceSnapshot(s, snapshots(s))
        ),
        provIds.toVector,
        runId,
        IdentifierJob.Producer,
        IdentifierJob.Version,
        None
      )
      val g = ExactIdGroup(
        ExactIdGroup.SchemaVersion,
        idKey,
        idKey.takeWhile(_ != ':'),
        n,
        listed.result(),
        n > maxMembers,
        sources.toVector.sorted(IdOrdering),
        duplicate,
        conflicting.toVector.sorted(IdOrdering),
        prov
      )
      out.write(
        "groups",
        CoreJson.encode(g).fold(e => throw new IllegalStateException(e.toString), identity)
      )
      count(context, "GROUPS")
    }
  }
}

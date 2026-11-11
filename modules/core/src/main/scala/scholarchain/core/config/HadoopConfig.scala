package scholarchain.core.config

import scholarchain.core.ids.SnapshotDate
import scholarchain.core.model.SourceType

import Collect.*

/**
 * `hadoop`: the Hadoop MapReduce stage section of `scholarchain-config-v1`.
 *
 * Every value is required; there are no defaults. The input root, output root, and DTD directory
 * are environment-specific and must each be exactly one `${SCHOLARCHAIN_...}` placeholder. All
 * thresholds, bounds, reducer counts, policy versions, and the dataset subset are read from the
 * file, never from code.
 *
 * Raw layout (`raw-layout-v1`, the dataset manifest's `raw_prefix_pattern`): `inputRoot` is the
 * raw-zone root (`s3://<raw-bucket>/`; locally an absolute directory laid out the same way); input
 * globs are relative to each dataset's snapshot prefix
 * `<inputRoot>/<dataset_id>/snapshot_date=<snapshots[dataset_id]>/`; `dblpDtdDirectory` is the dblp
 * snapshot prefix. A glob therefore never names a dataset directory or a `snapshot_date=` segment:
 * the snapshot comes from `snapshots` only. Checks that need a file system (the input root's shape,
 * the files a glob expands to, the DTD location) are made by the Hadoop stage.
 *
 * Cross-field rules: every dataset with a non-empty input list and every team source has a
 * snapshot; retained DBLP record types are a non-empty subset of the record elements; the DBLP year
 * window satisfies start year <= end year; `largeTeamThreshold <= maxPairExpansionTeamSize`.
 */
final case class HadoopConfig(
    inputRoot: String,
    outputRoot: String,
    dblpDtdDirectory: String,
    snapshots: Map[SourceType, String],
    inputs: HadoopInputPaths,
    dblp: HadoopDblpConfig,
    venuePolicyVersion: String,
    teams: HadoopTeamConfig,
    blocking: HadoopBlockingConfig,
    maxIdGroupMembers: Int,
    maxProvenanceIds: Int,
    maxRejectExcerptChars: Int,
    partitions: HadoopPartitionConfig,
    intermediateCompressionCodec: String,
    outputCompressionCodec: Option[String]
)

/**
 * `hadoop.inputs`: input globs per dataset entity, relative to the dataset's snapshot prefix
 * `<inputRoot>/<dataset_id>/snapshot_date=<snapshot>/`; empty means unused.
 */
final case class HadoopInputPaths(
    dblp: Vector[String],
    openalexWorks: Vector[String],
    openalexAuthors: Vector[String],
    openalexInstitutions: Vector[String],
    openalexSources: Vector[String],
    openalexTopics: Vector[String],
    crossrefWorks: Vector[String],
    orcidSummaries: Vector[String],
    opencitations: Vector[String]
) {

  /** (config key, dataset, globs) in a fixed order. */
  def all: Vector[(String, SourceType, Vector[String])] = Vector(
    ("dblp", SourceType.Dblp, dblp),
    ("openalexWorks", SourceType.OpenAlex, openalexWorks),
    ("openalexAuthors", SourceType.OpenAlex, openalexAuthors),
    ("openalexInstitutions", SourceType.OpenAlex, openalexInstitutions),
    ("openalexSources", SourceType.OpenAlex, openalexSources),
    ("openalexTopics", SourceType.OpenAlex, openalexTopics),
    ("crossrefWorks", SourceType.Crossref, crossrefWorks),
    ("orcidSummaries", SourceType.Orcid, orcidSummaries),
    ("opencitations", SourceType.OpenCitations, opencitations)
  )
}

/**
 * `hadoop.dblp`: `recordElements` are the DTD record element names that delimit records;
 * `retainedRecordTypes` is the subset normalized into works; records with a year outside
 * `[yearStart, yearEnd]` are rejected; `maxRecordBytes` bounds one raw record.
 */
final case class HadoopDblpConfig(
    recordElements: Vector[String],
    retainedRecordTypes: Vector[String],
    yearStart: Int,
    yearEnd: Int,
    maxRecordBytes: Int
)

/**
 * `hadoop.teams`: `sources` are the datasets whose works define publication teams. Teams larger
 * than `largeTeamThreshold` are counted as large (still expanded); teams larger than
 * `maxPairExpansionTeamSize` are reported as oversize and not expanded into pairs.
 */
final case class HadoopTeamConfig(
    sources: Vector[SourceType],
    largeTeamThreshold: Int,
    maxPairExpansionTeamSize: Int
)

/**
 * `hadoop.blocking`: candidate blocking bounds and the policy versions stamped on candidates.
 * Blocks larger than `maxBlockSize` are reported as oversize and not expanded into candidates; each
 * oversize-block record carries a sample of `oversizeSampleMembers` members, where
 * `1 <= oversizeSampleMembers <= maxBlockSize`.
 */
final case class HadoopBlockingConfig(
    maxBlockSize: Int,
    oversizeSampleMembers: Int,
    titleKeyTokens: Int,
    maxCoauthorContext: Int,
    blockingPolicyVersion: String,
    featurePolicyVersion: String
)

/** `hadoop.partitions`: reducer count per job (the modulus of the explicit partitioner). */
final case class HadoopPartitionConfig(
    normalize: Int,
    identifiers: Int,
    blocking: Int,
    candidates: Int,
    teams: Int
)

object HadoopConfig {
  private val P = "hadoop"
  private val JavaClassName = """[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)+""".r
  private val RecordElement = """[a-z]+""".r

  /** The `hadoop.mapreduce.outputCompressionCodec` value meaning "no output compression". */
  val NoCompression = "none"

  def from(doc: ConfigDocument): R[HadoopConfig] = {
    val inputRoot = doc.envString(s"$P.inputRoot")
    val outputRoot = doc.envString(s"$P.outputRoot")
    val dtdDir = doc.envString(s"$P.dblpDtdDirectory")
    val snapshots = readSnapshots(doc)
    val inputs = readInputs(doc)
    val dblp = readDblp(doc)
    val venuePolicy = version(doc, s"$P.venuePolicyVersion")
    val teams = readTeams(doc)
    val blocking = readBlocking(doc)
    val maxId = positiveInt(doc, s"$P.identifiers.maxGroupMembers")
    val maxProv = positiveInt(doc, s"$P.provenance.maxSourceRecordIds")
    val maxExcerpt = positiveInt(doc, s"$P.rejects.maxExcerptChars")
    val partitions = readPartitions(doc)
    val interCodec = codec(doc, s"$P.mapreduce.intermediateCompressionCodec")
    val outCodec = doc.string(s"$P.mapreduce.outputCompressionCodec").flatMap { s =>
      if (s == NoCompression) Right(None)
      else if (JavaClassName.pattern.matcher(s).matches()) Right(Some(s))
      else
        Left(
          Vector(
            ConfigError(
              s"$P.mapreduce.outputCompressionCodec",
              "expected \"none\" or a fully qualified codec class name"
            )
          )
        )
    }
    build(
      inputRoot,
      outputRoot,
      dtdDir,
      snapshots,
      inputs,
      dblp,
      venuePolicy,
      teams,
      blocking,
      maxId,
      maxProv,
      maxExcerpt,
      partitions,
      interCodec,
      outCodec
    )(()).flatMap { _ =>
      val snap = get(snapshots)
      val inputsCovered = get(inputs).all.collect {
        case (k, source, globs) if globs.nonEmpty && !snap.contains(source) =>
          ConfigError(s"$P.inputs.$k", s"dataset '${source.wire}' has inputs but no snapshot")
      }
      val teamsCovered = get(teams).sources.filterNot(snap.contains).map { s =>
        ConfigError(s"$P.teams.sources", s"team source '${s.wire}' has no snapshot")
      }
      val cross: R[Unit] =
        if (inputsCovered.isEmpty && teamsCovered.isEmpty) Right(())
        else Left(inputsCovered ++ teamsCovered)
      build(cross)(
        HadoopConfig(
          get(inputRoot),
          get(outputRoot),
          get(dtdDir),
          snap,
          get(inputs),
          get(dblp),
          get(venuePolicy),
          get(teams),
          get(blocking),
          get(maxId),
          get(maxProv),
          get(maxExcerpt),
          get(partitions),
          get(interCodec),
          get(outCodec)
        )
      )
    }
  }

  private def codec(doc: ConfigDocument, path: String): R[String] =
    doc.string(path).flatMap { s =>
      if (JavaClassName.pattern.matcher(s).matches()) Right(s)
      else Left(Vector(ConfigError(path, "expected a fully qualified codec class name")))
    }

  private def readSnapshots(doc: ConfigDocument): R[Map[SourceType, String]] =
    doc.stringMap(s"$P.snapshots").flatMap { entries =>
      val parsed: Vector[R[(SourceType, String)]] = entries.map { case (k, v) =>
        val path = s"$P.snapshots.$k"
        SourceType.fromWire(k) match {
          case None =>
            Left(Vector(ConfigError(path, "unknown dataset (expected a SourceType wire value)")))
          case Some(_) if !SnapshotDate.isValid(v) =>
            Left(Vector(ConfigError(path, "expected a snapshot date YYYY-MM-DD")))
          case Some(s) => Right(s -> v)
        }
      }
      if (entries.isEmpty) Left(Vector(ConfigError(s"$P.snapshots", "at least one snapshot")))
      else build(parsed: _*)(parsed.map(get(_)).toMap)
    }

  /** The partition segment of a snapshot prefix; it comes from `hadoop.snapshots`, never a glob. */
  private val SnapshotDatePartition = "snapshot_date="

  /**
   * A glob segment that cannot traverse, escape, or alternate: non-empty, not `.`, no `..`
   * anywhere, and no `:` (scheme), backslash, brace (a Hadoop glob alternation could hide `..`),
   * whitespace, or control character. Mirrors the Hadoop stage's raw-layout-v1 segment rule.
   */
  private def isSafeSegment(s: String): Boolean =
    s.nonEmpty && s != "." && !s.contains("..") &&
      !s.exists(c =>
        Character.isWhitespace(c) || Character.isISOControl(c) || c == ':' || c == '\\' ||
          c == '{' || c == '}'
      )

  private val GlobBase =
    "input globs are relative to the dataset snapshot prefix " +
      "<inputRoot>/<dataset_id>/snapshot_date=<snapshot>/"

  /**
   * The refusal reason for one `hadoop.inputs` glob, if any. A glob is relative to its dataset's
   * snapshot prefix, so one that starts with a dataset ID (the old layout, relative to the input
   * root) or names a `snapshot_date=` segment is refused at load time, not only at job time.
   */
  private def globProblem(g: String): Option[String] = {
    val segments = g.split("/", -1).toVector
    if (g.isEmpty || g.startsWith("/") || !segments.forall(isSafeSegment))
      Some(
        s"$GlobBase (no absolute path, scheme, '..', empty or '.' segment, brace, backslash, " +
          "whitespace, or control character)"
      )
    else if (segments.exists(_.startsWith(SnapshotDatePartition)))
      Some(s"$GlobBase; the snapshot comes from hadoop.snapshots, not a snapshot_date= segment")
    else if (segments.headOption.exists(h => SourceType.fromWire(h).isDefined))
      Some(s"$GlobBase; a glob may not start with a dataset ID (raw-layout-v1)")
    else None
  }

  private def readInputs(doc: ConfigDocument): R[HadoopInputPaths] = {
    def l(k: String): R[Vector[String]] = {
      val path = s"$P.inputs.$k"
      doc.stringList(path).flatMap { gs =>
        val bad = gs.zipWithIndex.flatMap { case (g, i) =>
          globProblem(g).map(ConfigError(s"$path[$i]", _))
        }
        if (bad.isEmpty) Right(gs) else Left(bad)
      }
    }
    val d = l("dblp")
    val ow = l("openalexWorks")
    val oa = l("openalexAuthors")
    val oi = l("openalexInstitutions")
    val os = l("openalexSources")
    val ot = l("openalexTopics")
    val cw = l("crossrefWorks")
    val or = l("orcidSummaries")
    val oc = l("opencitations")
    build(d, ow, oa, oi, os, ot, cw, or, oc)(
      HadoopInputPaths(
        get(d),
        get(ow),
        get(oa),
        get(oi),
        get(os),
        get(ot),
        get(cw),
        get(or),
        get(oc)
      )
    )
  }

  private def year(doc: ConfigDocument, path: String): R[Int] =
    doc.int(path).flatMap { y =>
      if (y >= 1 && y <= 9999) Right(y) else Left(Vector(ConfigError(path, "year outside 1..9999")))
    }

  private def readDblp(doc: ConfigDocument): R[HadoopDblpConfig] = {
    val elemPath = s"$P.dblp.recordElements"
    val retPath = s"$P.dblp.retainedRecordTypes"
    val elems = doc.stringList(elemPath).flatMap { es =>
      if (es.isEmpty) Left(Vector(ConfigError(elemPath, "at least one element")))
      else if (!es.forall(e => RecordElement.pattern.matcher(e).matches()))
        Left(Vector(ConfigError(elemPath, "element names are lowercase ASCII letters")))
      else if (es.distinct.size != es.size)
        Left(Vector(ConfigError(elemPath, "duplicate element names")))
      else Right(es)
    }
    val retained = doc.stringList(retPath).flatMap { rs =>
      if (rs.isEmpty) Left(Vector(ConfigError(retPath, "at least one retained record type")))
      else Right(rs)
    }
    val ys = year(doc, s"$P.dblp.yearStart")
    val ye = year(doc, s"$P.dblp.yearEnd")
    val maxBytes = positiveInt(doc, s"$P.dblp.maxRecordBytes")
    build(elems, retained, ys, ye, maxBytes)(()).flatMap { _ =>
      val subset = require(
        get(retained).forall(get(elems).contains),
        retPath,
        "every retained record type must be one of recordElements"
      )
      val window = require(
        get(ys) <= get(ye),
        s"$P.dblp.yearStart",
        "yearStart must be <= yearEnd"
      )
      build(subset, window)(
        HadoopDblpConfig(get(elems), get(retained), get(ys), get(ye), get(maxBytes))
      )
    }
  }

  private def readTeams(doc: ConfigDocument): R[HadoopTeamConfig] = {
    val path = s"$P.teams.sources"
    val sources = doc.stringList(path).flatMap { ss =>
      val parsed: Vector[R[SourceType]] = ss.map(s =>
        SourceType.fromWire(s).toRight(Vector(ConfigError(path, s"unknown dataset '$s'")))
      )
      if (ss.isEmpty) Left(Vector(ConfigError(path, "at least one dataset")))
      else if (ss.distinct.size != ss.size) Left(Vector(ConfigError(path, "duplicate dataset")))
      else build(parsed: _*)(parsed.map(get(_)))
    }
    val large = positiveInt(doc, s"$P.teams.largeTeamThreshold")
    val max = positiveInt(doc, s"$P.teams.maxPairExpansionTeamSize")
    build(sources, large, max)(()).flatMap { _ =>
      val order = require(
        get(large) <= get(max),
        s"$P.teams.largeTeamThreshold",
        "largeTeamThreshold must be <= maxPairExpansionTeamSize"
      )
      build(order)(HadoopTeamConfig(get(sources), get(large), get(max)))
    }
  }

  private def readBlocking(doc: ConfigDocument): R[HadoopBlockingConfig] = {
    val max = doc.int(s"$P.blocking.maxBlockSize").flatMap { v =>
      if (v >= 2) Right(v)
      else Left(Vector(ConfigError(s"$P.blocking.maxBlockSize", "must be >= 2")))
    }
    val samplePath = s"$P.blocking.oversizeSampleMembers"
    val sample = positiveInt(doc, samplePath)
    val tokens = positiveInt(doc, s"$P.blocking.titleKeyTokens")
    val coauthors = positiveInt(doc, s"$P.blocking.maxCoauthorContext")
    val bpv = version(doc, s"$P.blocking.blockingPolicyVersion")
    val fpv = version(doc, s"$P.blocking.featurePolicyVersion")
    build(max, sample, tokens, coauthors, bpv, fpv)(()).flatMap { _ =>
      val bounded = require(
        get(sample) <= get(max),
        samplePath,
        "oversizeSampleMembers must be <= maxBlockSize"
      )
      build(bounded)(
        HadoopBlockingConfig(
          get(max),
          get(sample),
          get(tokens),
          get(coauthors),
          get(bpv),
          get(fpv)
        )
      )
    }
  }

  private def readPartitions(doc: ConfigDocument): R[HadoopPartitionConfig] = {
    def p(k: String) = positiveInt(doc, s"$P.partitions.$k")
    val n = p("normalize")
    val i = p("identifiers")
    val b = p("blocking")
    val c = p("candidates")
    val t = p("teams")
    build(n, i, b, c, t)(HadoopPartitionConfig(get(n), get(i), get(b), get(c), get(t)))
  }
}

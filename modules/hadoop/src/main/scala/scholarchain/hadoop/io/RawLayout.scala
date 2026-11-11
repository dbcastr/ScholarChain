package scholarchain.hadoop.io

import org.apache.hadoop.fs.Path
import scholarchain.core.config.HadoopConfig
import scholarchain.core.ids.SnapshotDate
import scholarchain.core.model.SourceType

/**
 * The canonical raw-zone layout the Hadoop stage reads (decision D2, policy `raw-layout-v1`).
 *
 * The dataset manifest's `raw_prefix_pattern` is canonical: every dataset snapshot lives under
 *
 * {{{
 *   <hadoop.inputRoot>/<dataset_id>/snapshot_date=<hadoop.snapshots[dataset_id]>/
 * }}}
 *
 * Resolution is done here, in Hadoop code (option A), so the configured snapshot date is the only
 * source of truth and an input path cannot name another snapshot:
 *   - `hadoop.inputRoot` is the raw-zone root: the raw bucket root on S3 (`s3://<raw-bucket>/`, no
 *     key prefix) or an absolute local directory laid out the same way;
 *   - each `hadoop.inputs` glob is relative to its dataset's snapshot prefix (for example `*.xml`
 *     for dblp) and may not itself name a `snapshot_date=` segment or leave the prefix;
 *   - `hadoop.dblpDtdDirectory` must be exactly the dblp snapshot prefix: the DOCTYPE system ID is
 *     resolved there (manifest `resolution_rule`), never over the network;
 *   - every expanded input file must lie under its snapshot prefix, and every record a mapper reads
 *     must come from a file under `<its dataset>/snapshot_date=<its provenance snapshot>/`
 *     ([[checkProvenance]]); a mismatch fails the run, it is never defaulted.
 *
 * Dataset IDs follow the manifest grammar (`[a-z][a-z0-9]*`) and must be one of the manifest's
 * selected datasets (the `core` SourceType wire values). Snapshot dates are real ISO dates. Path
 * segments are non-empty, never `.` or `..`, and carry no whitespace, control character, backslash,
 * or brace (a Hadoop glob alternation could otherwise hide a `..`).
 */
object RawLayout {
  val PolicyVersion = "raw-layout-v1"
  val SnapshotDatePartition = "snapshot_date="

  private val DatasetIdGrammar = """[a-z][a-z0-9]*""".r
  private val ObjectStoreSchemes = Set("s3", "s3a")
  private val LocalSchemes = Set("file")

  /** A dataset ID of the manifest grammar that names a selected dataset. */
  def requireDatasetId(id: String): Either[String, SourceType] =
    if (id == null || !DatasetIdGrammar.pattern.matcher(id).matches())
      Left(s"dataset ID '$id' does not match the manifest grammar [a-z][a-z0-9]*")
    else
      SourceType
        .fromWire(id)
        .toRight(
          s"dataset ID '$id' is not a manifest dataset ID " +
            SourceType.values.map(_.wire).mkString("(", ", ", ")")
        )

  /** A real ISO calendar date `YYYY-MM-DD`. */
  def requireSnapshotDate(date: String): Either[String, String] =
    Either.cond(
      SnapshotDate.isValid(date),
      date,
      s"snapshot date '$date' is not a real ISO date YYYY-MM-DD"
    )

  /** A path segment that cannot traverse, escape, or alternate. */
  def isSafeSegment(s: String): Boolean =
    s.nonEmpty && s != "." && s != ".." && !s.contains("..") &&
      !s.exists(c =>
        Character.isWhitespace(c) || Character.isISOControl(c) || c == '\\' || c == '{' ||
          c == '}' || c == ':'
      )

  /** `<dataset_id>/snapshot_date=<date>`: the snapshot prefix relative to the input root. */
  def relativePrefix(source: SourceType, date: String): Either[String, String] =
    for {
      s <- requireDatasetId(Option(source).map(_.wire).orNull)
      d <- requireSnapshotDate(date)
    } yield s"${s.wire}/$SnapshotDatePartition$d"

  /**
   * Checks the input root: an object-store root must be a bucket root (`s3://<bucket>/`, no key
   * prefix, matching the manifest pattern); a local root is an absolute path. No traversal, query,
   * or fragment.
   */
  def checkInputRoot(root: String): Either[String, Path] = {
    val uri =
      try Right(new java.net.URI(root))
      catch {
        case e: java.net.URISyntaxException => Left(s"input root is not a URI: ${e.getReason}")
      }
    uri.flatMap { u =>
      val scheme = Option(u.getScheme).map(_.toLowerCase(java.util.Locale.ROOT))
      val path = Option(u.getRawPath).getOrElse("")
      val segments = path.split('/').toVector.filter(_.nonEmpty)
      if (u.getRawQuery != null || u.getRawFragment != null)
        Left(s"input root '$root' has a query or fragment")
      else if (!segments.forall(isSafeSegment))
        Left(s"input root '$root' has an unsafe segment (traversal, whitespace, or control)")
      else
        scheme match {
          case Some(s) if ObjectStoreSchemes.contains(s) =>
            if (u.getAuthority == null || u.getAuthority.isEmpty)
              Left(s"input root '$root' names no bucket")
            else if (segments.nonEmpty)
              Left(
                s"input root '$root' must be the raw bucket root ($s://<bucket>/): the canonical " +
                  "layout is <bucket>/<dataset_id>/snapshot_date=YYYY-MM-DD/"
              )
            else Right(new Path(s"$s://${u.getAuthority}/"))
          case Some(s) if LocalSchemes.contains(s) =>
            if (!path.startsWith("/")) Left(s"local input root '$root' is not absolute")
            else Right(new Path(root))
          case None =>
            if (!path.startsWith("/")) Left(s"local input root '$root' is not absolute")
            else Right(new Path(root))
          case Some(s) =>
            Left(s"input root '$root' has an unsupported scheme '$s' (s3, s3a, file, or none)")
        }
    }
  }

  /** `<inputRoot>/<dataset_id>/snapshot_date=<date>` as a Hadoop path. */
  def snapshotPrefix(inputRoot: String, source: SourceType, date: String): Either[String, Path] =
    for {
      root <- checkInputRoot(inputRoot)
      rel <- relativePrefix(source, date)
    } yield new Path(root, rel)

  /**
   * Checks one `hadoop.inputs` glob: relative to the snapshot prefix, safe segments only, no
   * `snapshot_date=` segment (the snapshot comes from `hadoop.snapshots`, never from the glob).
   */
  def checkGlob(key: String, glob: String): Either[String, String] = {
    val segments = Option(glob).map(_.split("/", -1).toVector).getOrElse(Vector.empty)
    if (glob == null || glob.isEmpty || glob.startsWith("/"))
      Left(s"hadoop.inputs.$key glob '$glob' must be relative to the snapshot prefix")
    else if (!segments.forall(isSafeSegment))
      Left(
        s"hadoop.inputs.$key glob '$glob' has an unsafe segment (empty, '.', '..', scheme, brace, " +
          "backslash, whitespace, or control)"
      )
    else if (segments.exists(_.startsWith(SnapshotDatePartition)))
      Left(
        s"hadoop.inputs.$key glob '$glob' names a snapshot_date= segment; globs are relative to " +
          "<inputRoot>/<dataset_id>/snapshot_date=<hadoop.snapshots[dataset_id]>/"
      )
    else if (segments.headOption.exists(h => SourceType.fromWire(h).isDefined))
      Left(
        s"hadoop.inputs.$key glob '$glob' starts with a dataset ID; globs are relative to the " +
          "dataset's snapshot prefix (raw-layout-v1), not to the input root"
      )
    else Right(glob)
  }

  private def comparable(p: Path): (String, String, String) = {
    val u = p.toUri
    (
      Option(u.getScheme).map(_.toLowerCase(java.util.Locale.ROOT)).getOrElse("file"),
      Option(u.getAuthority).getOrElse(""),
      Option(u.getPath).getOrElse("").stripSuffix("/")
    )
  }

  /** True when `file` is strictly below `prefix` (same scheme, authority, and path boundary). */
  def isUnder(file: Path, prefix: Path): Boolean = {
    val (fs, fa, fp) = comparable(file)
    val (ps, pa, pp) = comparable(prefix)
    fs == ps && fa == pa && fp.startsWith(pp + "/") && fp.length > pp.length + 1
  }

  /** True when both paths name the same location (trailing slash and default scheme ignored). */
  def sameLocation(a: Path, b: Path): Boolean = comparable(a) == comparable(b)

  /**
   * The DTD named by the DOCTYPE system ID, inside the dblp snapshot prefix. The system ID must be
   * a plain file name (no scheme, directory, or traversal), so it never resolves to the network.
   */
  def dtdPath(dtdDirectory: Path, systemId: String): Either[String, Path] =
    if (systemId == null || !isSafeSegment(systemId) || systemId.contains('/'))
      Left(s"DOCTYPE system ID '$systemId' is not a plain file name in the dblp snapshot prefix")
    else {
      val p = new Path(dtdDirectory, systemId)
      Either.cond(
        isUnder(p, dtdDirectory) && p.getParent != null && sameLocation(p.getParent, dtdDirectory),
        p,
        s"DOCTYPE system ID '$systemId' does not resolve inside $dtdDirectory"
      )
    }

  /**
   * Record-level provenance check: `relativeFile` (the input path relative to the input root, as
   * the mappers see it) must be `<source>/snapshot_date=<snapshot>/<safe segments>`. The snapshot
   * written on the record must be the one in the path actually read.
   */
  def checkProvenance(
      source: SourceType,
      snapshot: String,
      relativeFile: String
  ): Either[String, Unit] =
    for {
      prefix <- relativePrefix(source, snapshot)
      rest <- Either.cond(
        relativeFile != null && relativeFile.startsWith(prefix + "/"),
        relativeFile.substring(prefix.length + 1),
        s"provenance mismatch: record of ${source.wire} snapshot $snapshot read from '$relativeFile', " +
          s"which is not under $prefix/"
      )
      _ <- Either.cond(
        rest.split("/", -1).forall(s => s.nonEmpty && s != "." && s != ".."),
        (),
        s"provenance mismatch: '$relativeFile' has an unsafe segment below $prefix/"
      )
    } yield ()

  /** One configured input: the config key, dataset, snapshot prefix, and globs. */
  final case class ResolvedInput(
      key: String,
      source: SourceType,
      prefix: Path,
      globs: Vector[String]
  )

  /** The validated layout of a configuration. */
  final case class Resolved(
      inputRoot: Path,
      prefixes: Map[SourceType, Path],
      inputs: Vector[ResolvedInput],
      dblpDtdDirectory: Option[Path]
  )

  /**
   * Validates the whole layout of a configuration (every error is reported): input root, every
   * snapshot prefix, every glob, and the dblp DTD directory (which must equal the dblp snapshot
   * prefix whenever dblp has a snapshot).
   */
  def resolve(cfg: HadoopConfig): Either[String, Resolved] = {
    val root = checkInputRoot(cfg.inputRoot)
    val prefixes: Vector[Either[String, (SourceType, Path)]] = root match {
      case Left(_) => Vector.empty
      case Right(r) =>
        cfg.snapshots.toVector.sortBy(_._1.wire).map { case (s, d) =>
          relativePrefix(s, d)
            .map(rel => s -> new Path(r, rel))
            .left
            .map(e => s"hadoop.snapshots.${s.wire}: $e")
        }
    }
    val globs: Vector[String] = cfg.inputs.all.flatMap { case (key, _, gs) =>
      gs.flatMap(g => checkGlob(key, g).left.toOption)
    }
    val errors = root.left.toOption.map(e => s"hadoop.inputRoot: $e").toVector ++
      prefixes.flatMap(_.left.toOption) ++ globs
    if (errors.nonEmpty) Left(errors.mkString("; "))
    else {
      val pm = prefixes.flatMap(_.toOption).toMap
      val inputs = cfg.inputs.all.collect {
        case (key, source, gs) if gs.nonEmpty =>
          pm.get(source)
            .toRight(s"hadoop.inputs.$key: dataset '${source.wire}' has inputs but no snapshot")
            .map(p => ResolvedInput(key, source, p, gs))
      }
      val dtd: Either[String, Option[Path]] = pm.get(SourceType.Dblp) match {
        case None => Right(None)
        case Some(prefix) =>
          val dir = scala.util.Try(new Path(cfg.dblpDtdDirectory)).toOption
          Either.cond(
            dir.exists(sameLocation(_, prefix)),
            Some(prefix),
            s"hadoop.dblpDtdDirectory '${cfg.dblpDtdDirectory}' must be the dblp snapshot prefix " +
              s"$prefix (the DOCTYPE system ID is resolved there, never over the network)"
          )
      }
      val all = inputs.flatMap(_.left.toOption) ++ dtd.left.toOption
      if (all.nonEmpty) Left(all.mkString("; "))
      else
        Right(Resolved(root.toOption.get, pm, inputs.flatMap(_.toOption), dtd.toOption.flatten))
    }
  }
}

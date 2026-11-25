package scholarchain.storage.neptune

/**
 * One entry of the loader's `errors.errorLogs` page, sanitized best-effort before logging:
 * `errorMessage` is [[LoadDiagnostics.messageText]] (one line; no quoted span; no text after a
 * record marker; S3 URIs, URLs, ARNs and 12-digit numbers redacted; at most
 * [[LoadDiagnostics.MaxMessageChars]] code points; an unquoted value with no marker before it can
 * still appear); `file` is the last two path segments of the S3 object (for example
 * `nodes/AuthorMention-00000.csv`), never the bucket. `errorCode`, `file` and `recordNum` locate
 * the failing row offline in the planned CSV files.
 */
final case class LoaderErrorEntry(
    errorCode: String,
    errorMessage: String,
    file: String,
    recordNum: Option[Long]
)

/** One feed (S3 object) the loader reports as failed: its file tail and status. */
final case class FailedFeed(file: String, status: String)

/**
 * The loader's own account of a load job (`GET /loader/<loadId>?details=true&errors=true&page=1&
 * errorsPerPage=n`): the overall status and counters, the per-status feed counts, the failed feeds,
 * and the first page of row errors (Phase 15 work order 61). Built only from the fields the loader
 * returns; a missing counter is None, never a default.
 *
 * Bounded by construction, privacy-preserving best-effort: at most
 * [[LoadDiagnostics.MaxErrorsPerPage]] error entries and [[LoadDiagnostics.MaxFailedFeeds]] failed
 * feeds are kept. Truncation alone is not a privacy bound: planned rows put personal names within
 * the first few dozen code points (an AuthorMention row is `:ID`, `:LABEL`, then its sorted columns
 * `normalizedName`, `position`, `rawName`, ...; a Researcher row has `displayName` third), and
 * AuthorMention IDs are short (`mention:<source>:<recordId>#<n>`). So each message (Phase 15 work
 * order 63) keeps no quoted span and no text after a record marker (`:`, `=`, or a comma directly
 * followed by a non-space); S3 URIs, URLs, ARNs and 12-digit numbers are redacted; and it is at
 * most [[LoadDiagnostics.MaxMessageChars]] code points. This is best-effort, not a guarantee: an
 * unquoted value with no marker before it (for example `Unexpected value <name> for column
 * displayName`) can still appear, up to that bound.
 */
final case class LoadDiagnostics(
    loadId: String,
    status: String,
    totalRecords: Option[Long],
    totalTimeSpent: Option[Double],
    insertErrors: Option[Long],
    parsingErrors: Option[Long],
    datatypeMismatchErrors: Option[Long],
    retryNumber: Option[Long],
    totalDuplicates: Option[Long],
    feedCounts: Vector[(String, Long)],
    failedFeeds: Vector[FailedFeed],
    errorLogs: Vector[LoaderErrorEntry]
) {

  /** Distinct error codes of the fetched page, sorted. */
  def errorCodes: Vector[String] = errorLogs.map(_.errorCode).distinct.sorted

  private def num(o: Option[Long]): String = o.fold("?")(_.toString)

  /** The log lines: one summary line, then one line per failed feed and per error entry. */
  def logLines: Vector[String] = {
    val head =
      s"neptune-load: load $loadId status=$status totalRecords=${num(totalRecords)} " +
        s"totalTimeSpent=${totalTimeSpent.fold("?")(LoadDiagnostics.plainNumber)} " +
        s"insertErrors=${num(insertErrors)} parsingErrors=${num(parsingErrors)} " +
        s"datatypeMismatchErrors=${num(datatypeMismatchErrors)} retryNumber=${num(retryNumber)} " +
        s"totalDuplicates=${num(totalDuplicates)} " +
        s"feedCount=${feedCounts.map { case (s, n) => s"$s:$n" }.mkString(",")} " +
        s"errorCodes=${if (errorCodes.isEmpty) "-" else errorCodes.mkString(",")}"
    val feeds =
      failedFeeds.map(f => s"neptune-load: load $loadId failed feed ${f.file} ${f.status}")
    val errs = errorLogs.zipWithIndex.map { case (e, i) =>
      s"neptune-load: load $loadId error ${i + 1}/${errorLogs.size} code=${e.errorCode} " +
        s"file=${e.file} record=${e.recordNum.fold("?")(_.toString)} " +
        s"message=${ujson.Str(e.errorMessage).render()}"
    }
    head +: (feeds ++ errs)
  }

  def toJson: ujson.Obj = {
    def opt(o: Option[Long]): ujson.Value =
      o.fold[ujson.Value](ujson.Null)(v => ujson.Num(v.toDouble))
    ujson.Obj(
      "loadId" -> loadId,
      "status" -> status,
      "totalRecords" -> opt(totalRecords),
      "totalTimeSpent" -> totalTimeSpent.fold[ujson.Value](ujson.Null)(ujson.Num(_)),
      "insertErrors" -> opt(insertErrors),
      "parsingErrors" -> opt(parsingErrors),
      "datatypeMismatchErrors" -> opt(datatypeMismatchErrors),
      "retryNumber" -> opt(retryNumber),
      "totalDuplicates" -> opt(totalDuplicates),
      "feedCount" -> ujson.Obj.from(feedCounts.map { case (s, n) => s -> ujson.Num(n.toDouble) }),
      "failedFeeds" -> ujson.Arr.from(failedFeeds.map(f =>
        ujson.Obj("file" -> f.file, "status" -> f.status)
      )),
      "errorCodes" -> ujson.Arr.from(errorCodes.map(ujson.Str(_))),
      "errorLogs" -> ujson.Arr.from(errorLogs.map(e =>
        ujson.Obj(
          "errorCode" -> e.errorCode,
          "errorMessage" -> e.errorMessage,
          "file" -> e.file,
          "recordNum" -> e.recordNum.fold[ujson.Value](ujson.Null)(n => ujson.Num(n.toDouble))
        )
      ))
    )
  }
}

object LoadDiagnostics {

  /** Upper bound of `errorsPerPage` this code ever requests or keeps. */
  val MaxErrorsPerPage = 10

  /** Failed feeds kept (the planner writes 17 files at the 10K scale). */
  val MaxFailedFeeds = 20

  /**
   * Code points kept of one error description ([[messageText]]). It is applied after quoted spans
   * and the text after a record marker are removed, so it bounds the line length, not the privacy.
   */
  val MaxMessageChars = 120

  /** Code points kept of an error code, a status or a file tail. */
  val MaxTokenChars = 80

  private val S3Uri = """s3://[^/\s"']+/?""".r

  /** An ARN; it never swallows a trailing `:`, which may mark the start of record text. */
  private val Arn = """arn:aws[a-z-]*:[^\s"',;()]*[^\s"',;():]""".r

  /**
   * Any http(s) URL; virtual-hosted and path-style S3 URLs both name a bucket. It never ends in
   * `:`, `,`, `;`, `.` or `)`, so a record-text marker right after the URL survives.
   */
  private val HttpUrl = """(?i)\bhttps?://[^\s"'<>]*[^\s"'<>:,;.)]""".r

  /** A bare 12-digit number: an AWS account ID. */
  private val AccountId = """\b\d{12}\b""".r

  /** A double-quoted span (CSV doubles an embedded quote, which splits it into two spans). */
  private val DoubleQuoted = "\"[^\"]*\"".r

  /** A single-quoted span; an apostrophe inside a word (`can't`) neither opens nor closes one. */
  private val SingleQuoted = """(?<![\p{L}\p{N}])'[^']*'(?![\p{L}\p{N}])""".r

  /** A single quote that could open a span (one left over has no closing quote). */
  private val SingleOpen = """(?<![\p{L}\p{N}])'""".r

  /**
   * Where record text starts once quoted spans are gone: a `:` (`... record:`, `... at line 3:`),
   * an `=` (`value=...`), or a comma directly followed by a non-space (a CSV field separator).
   */
  private val RecordMarker = """[:=]|,(?=\S)""".r

  /** Separators and openers left dangling at the end of a cut description. */
  private val DanglingTail = """[\s,;(\[{-]+$""".r

  private val Placeholder = "<quoted>"

  private def oneLine(s: String): String =
    Option(s).getOrElse("").map(c => if (Character.isISOControl(c)) ' ' else c)

  /** S3 URIs, http(s) URLs, ARNs and 12-digit account IDs replaced by placeholders. */
  private def redact(s: String): String = {
    val noS3 = S3Uri.replaceAllIn(s, "s3://<bucket>/")
    val noUrl = HttpUrl.replaceAllIn(noS3, "<url>")
    AccountId.replaceAllIn(Arn.replaceAllIn(noUrl, "<arn>"), "<account>")
  }

  private def truncate(s: String, max: Int): String = {
    val cps = s.codePointCount(0, s.length)
    if (cps <= max) s
    else s.substring(0, s.offsetByCodePoints(0, max)) + "..."
  }

  /**
   * One line, with S3 bucket names, http(s) URLs, ARNs and 12-digit account IDs redacted (a bucket
   * name embeds the account ID), at most `max` code points, then `...` when cut.
   */
  def sanitize(s: String, max: Int): String = truncate(redact(oneLine(s)), max)

  /**
   * The error description of a loader `errorMessage`, sanitized best-effort (Phase 15 work order
   * 63): no quoted span, no text after a record marker, S3 URIs, URLs, ARNs and 12-digit numbers
   * redacted, at most [[MaxMessageChars]] code points (and at most [[MaxErrorsPerPage]] entries per
   * job, in [[fromPayload]]). An unquoted value with no marker before it (for example `Unexpected
   * value <name> for column displayName`) is not detected and can still appear, up to
   * [[MaxMessageChars]] code points. In order: one line; S3 URIs, URLs, ARNs and account IDs
   * redacted; every double- and single-quoted span replaced by `<quoted>`, and an unclosed quote
   * cuts the text there; then the text is cut at the first record-text marker (`:`, `=`, or a comma
   * followed by a non-space), dangling separators are trimmed, and the result is truncated to
   * [[MaxMessageChars]]. A row quoted after the description is dropped whole; errorCode, file tail
   * and recordNum still locate it offline.
   */
  def messageText(s: String): String = {
    val base = redact(oneLine(s))
    val dq = DoubleQuoted.replaceAllIn(base, Placeholder)
    val dqCut = dq.indexOf('"') match {
      case -1 => dq
      case i => dq.substring(0, i)
    }
    val sq = SingleQuoted.replaceAllIn(dqCut, Placeholder)
    val sqCut = SingleOpen.findFirstMatchIn(sq).fold(sq)(m => sq.substring(0, m.start))
    val described =
      RecordMarker.findFirstMatchIn(sqCut).fold(sqCut)(m => sqCut.substring(0, m.start))
    truncate(DanglingTail.replaceAllIn(described, ""), MaxMessageChars)
  }

  /** The last two path segments of an S3 URI or key; never the bucket. */
  def fileTail(uri: String): String = {
    val s = Option(uri).getOrElse("")
    val path = if (s.startsWith("s3://")) s.drop(5).dropWhile(_ != '/') else s
    sanitize(path.split('/').filter(_.nonEmpty).takeRight(2).mkString("/"), MaxTokenChars)
  }

  private[neptune] def plainNumber(d: Double): String =
    if (d.isNaN || d.isInfinite) "?" else java.math.BigDecimal.valueOf(d).toPlainString

  /** A status without loader details (fakes and loaders that cannot fetch details). */
  def statusOnly(loadId: String, status: LoadStatus): LoadDiagnostics =
    LoadDiagnostics(
      loadId,
      status match {
        case LoadStatus.Failed(d) => sanitize(d, MaxTokenChars)
        case other => other.wire
      },
      None,
      None,
      None,
      None,
      None,
      None,
      None,
      Vector.empty,
      Vector.empty,
      Vector.empty
    )

  private def long(v: Option[ujson.Value]): Option[Long] = v.flatMap {
    case ujson.Num(n) if !n.isNaN && !n.isInfinite && n == math.rint(n) => Some(n.toLong)
    case ujson.Str(s) => s.trim.toLongOption
    case _ => None
  }

  private def double(v: Option[ujson.Value]): Option[Double] = v.flatMap {
    case ujson.Num(n) if !n.isNaN && !n.isInfinite => Some(n)
    case ujson.Str(s) => s.trim.toDoubleOption.filter(d => !d.isNaN && !d.isInfinite)
    case _ => None
  }

  private def str(v: Option[ujson.Value]): Option[String] = v.flatMap(_.strOpt)

  /**
   * Reads the loader status payload (the `payload` object of GetLoaderJobStatus). Requires
   * `overallStatus.status`; every other field is optional. Keeps at most `maxErrors` error entries
   * (itself capped at [[MaxErrorsPerPage]]).
   */
  def fromPayload(
      loadId: String,
      payload: ujson.Value,
      maxErrors: Int
  ): Either[String, LoadDiagnostics] = {
    val keep = math.max(0, math.min(maxErrors, MaxErrorsPerPage))
    val root = payload.objOpt
    val overall = root.flatMap(_.get("overallStatus")).flatMap(_.objOpt)
    overall.flatMap(o => str(o.get("status"))) match {
      case None => Left(s"load $loadId: status payload has no overallStatus.status")
      case Some(status) =>
        val o = overall.get
        val feedCounts = root
          .flatMap(_.get("feedCount"))
          .flatMap(_.arrOpt)
          .map(_.toVector.flatMap(_.objOpt.toVector.flatMap(_.toVector)).flatMap { case (k, v) =>
            long(Some(v)).map(n => sanitize(k, MaxTokenChars) -> n)
          })
          .getOrElse(Vector.empty)
          .sortBy(_._1)
        val failedFeeds = root
          .flatMap(_.get("failedFeeds"))
          .flatMap(_.arrOpt)
          .map(_.toVector.flatMap(_.objOpt).take(MaxFailedFeeds).map { f =>
            FailedFeed(
              fileTail(str(f.get("fullUri")).getOrElse("")),
              sanitize(str(f.get("status")).getOrElse("?"), MaxTokenChars)
            )
          })
          .getOrElse(Vector.empty)
        val errorLogs = root
          .flatMap(_.get("errors"))
          .flatMap(_.objOpt)
          .flatMap(_.get("errorLogs"))
          .flatMap(_.arrOpt)
          .map(_.toVector.flatMap(_.objOpt).take(keep).map { e =>
            LoaderErrorEntry(
              sanitize(str(e.get("errorCode")).getOrElse("?"), MaxTokenChars),
              messageText(str(e.get("errorMessage")).getOrElse("")),
              fileTail(str(e.get("fileName")).getOrElse("")),
              long(e.get("recordNum"))
            )
          })
          .getOrElse(Vector.empty)
        Right(
          LoadDiagnostics(
            loadId,
            sanitize(status, MaxTokenChars),
            long(o.get("totalRecords")),
            double(o.get("totalTimeSpent")),
            long(o.get("insertErrors")),
            long(o.get("parsingErrors")),
            long(o.get("datatypeMismatchErrors")),
            long(o.get("retryNumber")),
            long(o.get("totalDuplicates")),
            feedCounts,
            failedFeeds,
            errorLogs
          )
        )
    }
  }
}

package scholarchain.storage.neptune

/**
 * Loader details of a failed bulk load (Phase 15 work orders 61 and 63): parsed from the documented
 * GetLoaderJobStatus payload with `details=true&errors=true`, bounded, and safe to log (no bucket
 * name, URL, account ID or ARN, and no field value of a data row).
 */
class LoadDiagnosticsSuite extends munit.FunSuite {
  import PlannedRowFixture.{
    codePointOffset,
    mention,
    researcher,
    MentionRawName,
    Names,
    ResearcherDisplayName
  }

  val Account = "577638354140"
  val Bucket = s"scholarchain-course-graph-$Account"
  val Prefix = s"s3://$Bucket/graph/neptune-load/run=run-x/plan=y"
  val TwelveDigits = """\b\d{12}\b""".r

  /**
   * Loader error messages that quote real planned rows (AuthorMention and Researcher), with the
   * description each one must reduce to.
   */
  val messages: Vector[(String, String)] = Vector(
    s"Error parsing record\nwith role arn:aws:iam::$Account:role/loader: ${mention.line}" ->
      "Error parsing record with role <arn>",
    (s"Unable to load record at line 3 of https://$Bucket.s3.us-east-1.amazonaws.com/graph/n.csv " +
      s"(account $Account): ${researcher.line}") ->
      "Unable to load record at line 3 of <url> (account <account>)",
    (s"Invalid value \"$MentionRawName\" for property rawName in " +
      s"https://s3.us-east-1.amazonaws.com/$Bucket/graph/n.csv") ->
      "Invalid value <quoted> for property rawName in <url>",
    s"Datatype mismatch in row ${researcher.fields.mkString(",")}" ->
      "Datatype mismatch in row sc-researcher",
    s"Bad record=${mention.line}" -> "Bad record",
    s"Unexpected token '$ResearcherDisplayName' near ${mention.line}" ->
      "Unexpected token <quoted> near <quoted>"
  )

  def payload(errors: Int): ujson.Obj = ujson.Obj(
    "feedCount" -> ujson.Arr(ujson.Obj("LOAD_FAILED" -> 1), ujson.Obj("LOAD_COMPLETED" -> 2)),
    "overallStatus" -> ujson.Obj(
      "fullUri" -> s"$Prefix/nodes/",
      "runNumber" -> 1,
      "retryNumber" -> 0,
      "status" -> "LOAD_CANCELLED_DUE_TO_ERRORS",
      "totalTimeSpent" -> 29,
      "startTime" -> 1764098138,
      "totalRecords" -> 139941,
      "totalDuplicates" -> 0,
      "parsingErrors" -> 1,
      "datatypeMismatchErrors" -> 0,
      "insertErrors" -> 0
    ),
    "failedFeeds" -> ujson.Arr(ujson.Obj(
      "fullUri" -> s"$Prefix/nodes/AuthorMention-00000.csv",
      "status" -> "LOAD_FAILED",
      "totalRecords" -> 4242
    )),
    "errors" -> ujson.Obj(
      "startIndex" -> 1,
      "endIndex" -> errors,
      "loadId" -> "cb882447",
      "errorLogs" -> ujson.Arr.from((1 to errors).map(i =>
        ujson.Obj(
          "errorCode" -> (if (i == 1) "PARSING_ERROR" else "DATATYPE_MISMATCH"),
          "errorMessage" -> messages((i - 1) % messages.size)._1,
          "fileName" -> s"$Prefix/nodes/AuthorMention-00000.csv",
          "recordNum" -> (4241 + i)
        )
      ))
    )
  )

  test("the documented payload maps to codes, counters, failed feeds and error entries") {
    val d = LoadDiagnostics.fromPayload("cb882447", payload(2), 10).fold(e => fail(e), identity)
    assertEquals(d.status, "LOAD_CANCELLED_DUE_TO_ERRORS")
    assertEquals(
      (d.totalRecords, d.totalTimeSpent, d.insertErrors, d.parsingErrors),
      (Some(139941L), Some(29.0), Some(0L), Some(1L))
    )
    assertEquals(
      (d.datatypeMismatchErrors, d.retryNumber, d.totalDuplicates),
      (Some(0L), Some(0L), Some(0L))
    )
    assertEquals(d.feedCounts, Vector("LOAD_COMPLETED" -> 2L, "LOAD_FAILED" -> 1L))
    assertEquals(d.failedFeeds, Vector(FailedFeed("nodes/AuthorMention-00000.csv", "LOAD_FAILED")))
    assertEquals(d.errorCodes, Vector("DATATYPE_MISMATCH", "PARSING_ERROR"))
    assertEquals(
      d.errorLogs.map(e => (e.errorCode, e.file, e.recordNum)),
      Vector(
        ("PARSING_ERROR", "nodes/AuthorMention-00000.csv", Some(4242L)),
        ("DATATYPE_MISMATCH", "nodes/AuthorMention-00000.csv", Some(4243L))
      )
    )
    val lines = d.logLines
    assertEquals(lines.size, 1 + 1 + 2)
    assert(
      lines.head.contains("status=LOAD_CANCELLED_DUE_TO_ERRORS totalRecords=139941"),
      lines.head
    )
    assert(
      lines.head.contains("parsingErrors=1 datatypeMismatchErrors=0 retryNumber=0"),
      lines.head
    )
    assert(lines.head.contains("errorCodes=DATATYPE_MISMATCH,PARSING_ERROR"), lines.head)
    assert(lines(2).contains("code=PARSING_ERROR file=nodes/AuthorMention-00000.csv record=4242"))
  }

  test("the real planned rows put the personal names early, so truncation alone cannot hide them") {
    // Column order is :ID, :LABEL, then sorted properties (OpenCypherCsv.columns).
    assertEquals(
      mention.header.take(5),
      Vector(
        ":ID",
        ":LABEL",
        "normalizedName:String",
        "position:String",
        "rawName:String"
      )
    )
    assertEquals(researcher.header.take(3), Vector(":ID", ":LABEL", "displayName:String"))
    Seq(
      mention.line -> PlannedRowFixture.MentionNormalizedName,
      mention.line -> MentionRawName,
      researcher.line -> ResearcherDisplayName
    ).foreach { case (line, name) =>
      val at = codePointOffset(line, name)
      assert(at >= 0 && at < LoadDiagnostics.MaxMessageChars, s"$name at $at")
    }
    val raw = codePointOffset(mention.line, MentionRawName)
    assert(raw + MentionRawName.length < 110, s"both mention names within 110 code points: $raw")
    // AuthorMention IDs are short and not hashes: mention:<source>:<recordId>#<n>.
    assert(mention.fields.head.startsWith("mention:dblp:conf/x/Quarrington20#2"), mention.line)
  }

  test(
    "an error message keeps only the description: no name, field value, account, bucket, URL or ARN"
  ) {
    val n = messages.size
    val d = LoadDiagnostics.fromPayload("cb882447", payload(n), 10).fold(e => fail(e), identity)
    assertEquals(d.errorLogs.map(_.errorMessage), messages.map(_._2))
    val text = (d.logLines :+ d.toJson.render()).mkString("\n")
    Names.foreach(name => assert(!text.contains(name), s"name '$name' logged: $text"))
    (mention.distinctiveValues(4) ++ researcher.distinctiveValues(4)).foreach { v =>
      assert(!text.contains(v), s"field value '$v' logged: $text")
    }
    val anyValue = (mention.fields ++ researcher.fields).filter(_.length >= 2).distinct
    d.errorLogs.foreach { e =>
      anyValue.foreach(v => assert(!e.errorMessage.contains(v), s"'$v' in ${e.errorMessage}"))
      assert(!e.errorMessage.exists(Character.isISOControl), e.errorMessage)
      assert(e.errorMessage.codePointCount(0, e.errorMessage.length) <=
        LoadDiagnostics.MaxMessageChars + 3)
    }
    assert(!text.contains(Bucket), "bucket name embeds the account ID")
    assertEquals(TwelveDigits.findFirstIn(text), None, text)
    assert(!text.contains("arn:aws"), text)
    assert(!text.contains("https://"), text)
    assert(!text.contains("amazonaws"), text)
    // What locates the row offline survives: code, file tail, record number.
    d.logLines.drop(2).zipWithIndex.foreach { case (l, i) =>
      assert(!l.contains("\n"))
      assert(l.contains(s"file=nodes/AuthorMention-00000.csv record=${4242 + i} message="), l)
      assert(l.contains(if (i == 0) "code=PARSING_ERROR" else "code=DATATYPE_MISMATCH"), l)
    }
  }

  test("messageText removes quoted spans and cuts at record markers; then it truncates") {
    import LoadDiagnostics.messageText
    assertEquals(messageText("can't parse 'x y' here"), "can't parse <quoted> here")
    assertEquals(messageText("Expected '<', found: |"), "Expected <quoted>, found")
    assertEquals(messageText("Bad value \"Zelinda Quarr"), "Bad value")
    assertEquals(messageText("Bad value 'Zelinda Quarr"), "Bad value")
    assertEquals(messageText("Bad row (a,b"), "Bad row (a")
    assertEquals(
      messageText("Header column count mismatch, expected 12"),
      "Header column count mismatch, expected 12"
    )
    assertEquals(
      messageText("bucket https://my-bucket.s3.amazonaws.com/k.csv denied"),
      "bucket <url> denied"
    )
    // A marker right after a URL or an ARN is kept, so the row text after it is still cut.
    assertEquals(
      messageText("Bad row in https://my-bucket.s3.amazonaws.com/k.csv: Zelinda Quarrington"),
      "Bad row in <url>"
    )
    assertEquals(
      messageText("Bad row (role arn:aws:iam::577638354140:role/x): Zelinda Quarrington"),
      "Bad row (role <arn>)"
    )
    assertEquals(messageText(null), "")
    val long = "word " * 60
    assertEquals(
      messageText(long).codePointCount(0, messageText(long).length),
      LoadDiagnostics.MaxMessageChars + 3
    )
  }

  test("the error page is bounded: at most maxErrors, never more than MaxErrorsPerPage") {
    def kept(n: Int, max: Int) =
      LoadDiagnostics.fromPayload("x", payload(n), max).toOption.get.errorLogs.size
    assertEquals(kept(15, 10), 10)
    assertEquals(kept(15, 50), LoadDiagnostics.MaxErrorsPerPage)
    assertEquals(kept(15, 3), 3)
    assertEquals(kept(2, 10), 2)
  }

  test("a payload without overallStatus.status is refused; other fields are optional") {
    assert(LoadDiagnostics.fromPayload("x", ujson.Obj("feedCount" -> ujson.Arr()), 10).isLeft)
    assert(LoadDiagnostics.fromPayload("x", ujson.Str("nope"), 10).isLeft)
    val bare = LoadDiagnostics
      .fromPayload("x", ujson.Obj("overallStatus" -> ujson.Obj("status" -> "LOAD_FAILED")), 10)
      .fold(e => fail(e), identity)
    assertEquals(
      (bare.totalRecords, bare.errorLogs, bare.errorCodes),
      (None, Vector.empty, Vector.empty)
    )
    assert(bare.logLines.head.contains("totalRecords=? "), bare.logLines.head)
    assert(bare.logLines.head.endsWith("errorCodes=-"), bare.logLines.head)
  }

  test("sanitize cuts on code points and fileTail never keeps the bucket") {
    assertEquals(LoadDiagnostics.sanitize("𝔉𝔉𝔉𝔉", 2), "𝔉𝔉...")
    assertEquals(LoadDiagnostics.sanitize("a\r\nb\u0000c", 10), "a  b c")
    assertEquals(
      LoadDiagnostics.sanitize("see s3://my-bucket-123/k/x.csv", 80),
      "see s3://<bucket>/k/x.csv"
    )
    assertEquals(
      LoadDiagnostics.sanitize(
        "acct 577638354140 at https://s3.us-east-1.amazonaws.com/b-1/k and 1234567890123",
        120
      ),
      "acct <account> at <url> and 1234567890123"
    )
    assertEquals(
      LoadDiagnostics.fileTail(s"$Prefix/relationships/AUTHORED-00000.csv"),
      "relationships/AUTHORED-00000.csv"
    )
    assertEquals(LoadDiagnostics.fileTail(s"s3://$Bucket/x.csv"), "x.csv")
    assertEquals(LoadDiagnostics.fileTail(""), "")
  }

  test("statusOnly carries the status string and no invented counters") {
    val d = LoadDiagnostics.statusOnly(
      "load-2",
      LoadStatus.Failed("LOAD_FAILED_BECAUSE_DEPENDENCY_NOT_SATISFIED")
    )
    assertEquals(d.status, "LOAD_FAILED_BECAUSE_DEPENDENCY_NOT_SATISFIED")
    assertEquals((d.totalRecords, d.insertErrors, d.errorLogs), (None, None, Vector.empty))
  }
}

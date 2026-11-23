package scholarchain.er.pipeline

import java.io.{BufferedWriter, OutputStreamWriter}
import java.nio.charset.{CharsetEncoder, CodingErrorAction, StandardCharsets}
import java.nio.file.{Files, Path, Paths}
import java.time.Instant

import scholarchain.core.config.{ConfigLoader, EntityResolutionConfig}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{MatchEntityKind, MatchOutcome, RunManifest}
import scholarchain.er.adjudication.{
  AdjudicationPrompt,
  Adjudicator,
  DeterministicFakeAdjudicator,
  FileAdjudicationCache,
  InMemoryAdjudicationCache
}
import scholarchain.er.features.F
import scholarchain.er.ids.ExactIds
import scholarchain.er.input.{ExportInputs, ExportReader}
import scholarchain.er.model.{MatchPath, PairDecision}
import scholarchain.er.policy.MatchPolicy
import scholarchain.er.resolve.{ResolutionResult, Resolver, ResolverSettings}
import scholarchain.er.text.{NameVariants, Normalize}
import upickle.default.write

/** Minimal `--key value` argument parsing shared by the command-line tools. */
object Args {

  /** Parses `--key value` pairs; any key outside `allowed` is an error (no silent options). */
  def parse(args: Array[String], allowed: Set[String]): Either[String, Map[String, String]] = {
    val pairs = args.toVector.grouped(2).toVector
    if (args.length % 2 != 0 || pairs.exists(p => !p.head.startsWith("--")))
      Left("arguments must be --key value pairs")
    else {
      val m = pairs.map(p => p(0).stripPrefix("--") -> p(1)).toMap
      val unknown = m.keySet.diff(allowed).toVector.sorted
      if (unknown.nonEmpty) Left(s"unknown option(s): ${unknown.map("--" + _).mkString(", ")}")
      else Right(m)
    }
  }

}

/**
 * Small file helpers for JSON Lines outputs (`er-output-io-v1`). Lines are streamed to the file
 * (each followed by `\n`, UTF-8), never concatenated into one string first, so an output larger
 * than the JVM's 2 GiB string limit is written like any other and the write phase holds one line at
 * a time beyond the records themselves.
 *
 * The bytes written are those of `lines.map(_ + "\n").mkString.getBytes(UTF_8)`, the previous
 * implementation, for every input. That includes malformed UTF-16 (an unpaired surrogate): like
 * `String.getBytes`, the encoder replaces each malformed or unmappable character with the UTF-8
 * encoder's replacement byte `?` instead of failing part-way through a file
 * (`Files.newBufferedWriter` would report it and throw `MalformedInputException`).
 */
object Out {
  private def encoder: CharsetEncoder =
    StandardCharsets.UTF_8
      .newEncoder()
      .onMalformedInput(CodingErrorAction.REPLACE)
      .onUnmappableCharacter(CodingErrorAction.REPLACE)

  def writeLines(p: Path, lines: IterableOnce[String]): Unit = {
    Option(p.getParent).foreach(d => Files.createDirectories(d))
    val w = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(p), encoder), 1 << 16)
    try lines.iterator.foreach { l => w.write(l); w.write('\n') }
    finally w.close()
  }
  def writeText(p: Path, text: String): Unit = writeLines(p, Vector(text))
}

/**
 * Entity-resolution run report (`er-run-report-v1`): counts by entity kind, outcome, and match
 * path, the unresolved rate, adjudication and clustering statistics, and every input problem.
 */
object RunReport {
  val SchemaVersion = "er-run-report-v1"

  def of(
      manifest: RunManifest,
      cfg: EntityResolutionConfig,
      inputs: ExportInputs,
      r: ResolutionResult,
      adjudicatorModel: Option[String]
  ): ujson.Value = {
    def kindBlock(kind: MatchEntityKind): ujson.Value = {
      val ds = r.pairDecisions.filter(_.entityKind == kind)
      val byOutcome = ujson.Obj.from(MatchOutcome.values.map(o =>
        o.wire -> ujson.Num(ds.count(_.outcome == o).toDouble)
      ))
      val byPath = ujson.Obj.from(MatchPath.values.map { p =>
        p.wire -> ujson.Obj.from(MatchOutcome.values.map(o =>
          o.wire -> ujson.Num(ds.count(d => d.matchPath == p && d.outcome == o).toDouble)
        ))
      })
      val unresolved = ds.count(_.outcome == MatchOutcome.Unresolved)
      ujson.Obj(
        "candidates" -> ds.size,
        "byOutcome" -> byOutcome,
        "byPathAndOutcome" -> byPath,
        "unresolvedRate" ->
          (if (ds.isEmpty) ujson.Null else ujson.Num(unresolved.toDouble / ds.size)),
        "inAdjudicationBand" ->
          ds.count(d => d.score.exists(cfgBand(cfg)) && d.rulesFired.contains("WEIGHTED_SCORE"))
      )
    }
    val adjudicated = r.pairDecisions.flatMap(_.adjudication)
    val clusterSizes = r.researchers.map(_.mentionCount)
    ujson.Obj(
      "schemaVersion" -> SchemaVersion,
      "runId" -> manifest.runId,
      "inputRunId" -> inputs.hadoopRunId,
      "policyVersion" -> cfg.policyVersion,
      "featurePolicyVersion" -> F.PolicyVersion,
      "normalizationPolicyVersion" -> Normalize.PolicyVersion,
      "exactIdPolicyVersion" -> ExactIds.PolicyVersion,
      "nameCompatibilityVersion" -> NameVariants.Version,
      "thresholds" -> ujson.Obj(
        "acceptThreshold" -> cfg.acceptThreshold,
        "rejectThreshold" -> cfg.rejectThreshold,
        "llmBandMin" -> cfg.llmBandMin,
        "llmBandMax" -> cfg.llmBandMax,
        "source" -> "configuration (entityResolution.*)",
        "configHash" -> manifest.configHash
      ),
      "adjudication" -> ujson.Obj(
        "modelVersion" -> adjudicatorModel.map(ujson.Str(_)).getOrElse(ujson.Null),
        "promptVersion" -> AdjudicationPrompt.Version,
        "promptTemplateHash" -> AdjudicationPrompt.bundle.templateHash,
        "responseSchemaHash" -> AdjudicationPrompt.bundle.schemaHash,
        "requests" -> r.adjudicationRequests.size,
        "cacheHits" -> adjudicated.count(_.cacheHit),
        "byOutcome" -> ujson.Obj.from(Vector("ACCEPT", "REJECT", "ABSTAIN", "INVALID").map(o =>
          o -> ujson.Num(adjudicated.count(_.outcome == o).toDouble)
        ))
      ),
      "researcher" -> kindBlock(MatchEntityKind.Researcher),
      "work" -> kindBlock(MatchEntityKind.Work),
      "clustering" -> ujson.Obj(
        "mentions" -> r.assignments.size,
        "researchers" -> r.researchers.size,
        "singletons" -> clusterSizes.count(_ == 1L),
        "maxClusterSize" -> (if (clusterSizes.isEmpty) 0.0 else clusterSizes.max.toDouble),
        "orcidResearchers" -> r.researchers.count(_.orcid.isDefined),
        "transitiveConflicts" -> r.transitiveConflicts,
        "contestedOrcidGroups" -> r.contestedOrcidGroups,
        "clustersWithInternalConflict" -> r.clustersWithInternalConflict,
        "assignmentsByOutcome" -> ujson.Obj.from(MatchOutcome.values.map(o =>
          o.wire -> ujson.Num(r.assignments.count(_.decision == o).toDouble)
        )),
        "assignmentsCappedByUnresolvedLink" ->
          r.assignments.count(_.rulesFired.contains(Resolver.UnresolvedLinkCapRule)),
        "acceptedAssignmentsBelowAcceptThreshold" -> r.assignments.count(d =>
          d.decision == MatchOutcome.Accepted && d.confidence < cfg.acceptThreshold
        )
      ),
      "inputs" -> ujson.Obj(
        "recordCounts" -> ujson.Obj.from(inputs.recordCounts.toVector.sortBy(_._1).map {
          case (k, v) => k -> ujson.Num(v.toDouble)
        }),
        "invalidRecords" -> inputs.rejects.size,
        "invalidRecordsByDataset" ->
          ujson.Obj.from(inputs.rejects.groupBy(_.dataset).toVector.sortBy(_._1).map {
            case (k, v) => k -> ujson.Num(v.size.toDouble)
          }),
        "candidatesNotEvaluated" -> r.candidateRejects.size,
        "candidatesNotEvaluatedByReason" ->
          ujson.Obj.from(r.candidateRejects.groupBy(_.reason).toVector.sortBy(_._1).map {
            case (k, v) => k -> ujson.Num(v.size.toDouble)
          }),
        "mentionsWithoutWork" -> r.orphanMentions.size
      )
    )
  }

  private def cfgBand(cfg: EntityResolutionConfig)(s: Double): Boolean =
    s >= cfg.llmBandMin && s <= cfg.llmBandMax
}

/**
 * Entity-resolution job (local or EMR master): reads one Hadoop run's graph export, resolves
 * researcher and work candidates, and writes core MatchDecision and CanonicalResearcher records
 * plus the audit outputs.
 *
 * {{{
 * --export <dir>             Hadoop run directory holding graph-export-manifest.json
 * --config <file>            configuration file (only the entityResolution section is read)
 * --out <dir>                output root; results go to <out>/run=<runId>/
 * --code-version <sha>       40-hex Git SHA of the code
 * --attempt <n>              run attempt (>= 1)
 * --adjudicator none|fake    none: band pairs stay UNRESOLVED; fake: the deterministic local fake
 * --adjudication-cache <f>   optional JSON Lines adjudication cache file
 * --decided-at <instant>     optional ISO-8601 decision timestamp (default: now)
 * --memory-preflight enforce|warn
 *                            enforce (default): refuse the run, before decoding, when the JVM
 *                            maximum heap is below the live-heap floor of MemoryPreflight; warn:
 *                            report the verdict and proceed. The verdict goes to standard error.
 * }}}
 * There is no option for evaluation labels: the matcher cannot read them.
 */
object ResolveCli {
  val Stage = "entity-resolution"

  /** Accepted options. There is deliberately no option that names evaluation labels. */
  val Options: Set[String] = Set(
    "export",
    "config",
    "out",
    "code-version",
    "attempt",
    "adjudicator",
    "adjudication-cache",
    "decided-at",
    "memory-preflight"
  )

  def main(args: Array[String]): Unit =
    run(args, sys.env) match {
      case Right(summary) => println(summary)
      case Left(err) =>
        System.err.println(s"entity-resolution: $err")
        sys.exit(2)
    }

  def run(args: Array[String], env: Map[String, String]): Either[String, String] =
    run(args, env, Runtime.getRuntime.maxMemory)

  /** As `run`, with the maximum heap the memory preflight compares with (tests pass their own). */
  def run(
      args: Array[String],
      env: Map[String, String],
      maxHeapBytes: Long
  ): Either[String, String] =
    for {
      a <- Args.parse(args, Options)
      exportDir <- a.get("export").map(Paths.get(_)).toRight("--export is required")
      configPath <- a.get("config").map(Paths.get(_)).toRight("--config is required")
      out <- a.get("out").map(Paths.get(_)).toRight("--out is required")
      code <- a.get("code-version").toRight("--code-version is required")
      attempt <- a.get(
        "attempt"
      ).flatMap(_.toIntOption).filter(_ >= 1).toRight("--attempt must be an integer >= 1")
      adjName <- Right(a.getOrElse("adjudicator", "none"))
      _ <- if (Set("none", "fake").contains(adjName)) Right(())
      else Left("--adjudicator must be none or fake")
      decidedAt <- {
        val s = a.getOrElse("decided-at", Instant.now().toString)
        scala.util.Try(
          Instant.parse(s)
        ).toOption.map(_.toString).toRight("--decided-at must be an ISO-8601 instant")
      }
      doc <- ConfigLoader.load(env, Some(configPath)).left.map(_.mkString("; "))
      cfg <- EntityResolutionConfig.from(doc).left.map(_.mkString("; "))
      policy <- MatchPolicy.fromConfig(cfg)
      preflightMode <- Right(a.getOrElse("memory-preflight", "enforce"))
      _ <- if (MemoryPreflight.Modes.contains(preflightMode)) Right(())
      else Left("--memory-preflight must be enforce or warn")
      counts <- ExportReader.preflightCounts(exportDir)
      estimate = MemoryPreflight.evaluate(counts._1, counts._2, maxHeapBytes)
      _ = System.err.println(estimate.line)
      _ <-
        if (estimate.verdict == MemoryPreflight.Verdict.Insufficient && preflightMode == "enforce")
          Left(estimate.refusal)
        else Right(())
      readStart = System.nanoTime()
      inputs <- ExportReader.read(exportDir)
      readMs = (System.nanoTime() - readStart) / 1000000
      adjudicator = adjName match {
        case "fake" =>
          val cache = a.get("adjudication-cache").map(p =>
            new FileAdjudicationCache(Paths.get(p))
          ).getOrElse(new InMemoryAdjudicationCache)
          Some(new Adjudicator(new DeterministicFakeAdjudicator, cache))
        case _ => None
      }
      snapshots =
        (inputs.candidates.flatMap(_.provenance.sources) ++
          inputs.mentions.flatMap(_.provenance.sources)).distinct
      manifest <- RunManifest.create(
        Stage,
        code,
        doc.canonicalHash,
        snapshots,
        Vector(inputs.hadoopRunId),
        Map(
          "policyVersion" -> policy.version,
          "featurePolicyVersion" -> F.PolicyVersion,
          "adjudicator" -> adjudicator.map(_.modelVersion).getOrElse("none"),
          "promptVersion" -> AdjudicationPrompt.Version,
          "promptTemplateHash" -> AdjudicationPrompt.bundle.templateHash,
          "responseSchemaHash" -> AdjudicationPrompt.bundle.schemaHash,
          "nameCompatibilityVersion" -> NameVariants.Version
        ),
        attempt
      )
      _ <- CoreJson.encode(manifest).left.map(e => s"invalid run manifest: $e")
    } yield {
      val resolveStart = System.nanoTime()
      val result =
        Resolver.run(inputs, ResolverSettings(policy, manifest.runId, decidedAt, adjudicator))
      val writeStart = System.nanoTime()
      val dir = out.resolve(s"run=${manifest.runId}")
      writeAll(dir, manifest, cfg, inputs, result, adjudicator.map(_.modelVersion))
      val end = System.nanoTime()
      // Machine-dependent timings go to the step log only, never into a run output.
      System.err.println(
        s"entity-resolution: resources candidates=${inputs.candidates.size} " +
          s"mentions=${inputs.mentions.size} readMs=$readMs " +
          s"resolveMs=${(writeStart - resolveStart) / 1000000} " +
          s"writeMs=${(end - writeStart) / 1000000} maxHeapBytes=$maxHeapBytes"
      )
      val report = RunReport.of(manifest, cfg, inputs, result, adjudicator.map(_.modelVersion))
      s"entity-resolution run ${manifest.runId} -> $dir\n" + report.render(indent = 2)
    }

  private def enc[A](a: A)(implicit
      w: upickle.default.Writer[A],
      v: scholarchain.core.validation.Validator[A]
  ): String =
    CoreJson.encode(a).fold(e => throw new IllegalStateException(e.toString), identity)

  def writeAll(
      dir: Path,
      manifest: RunManifest,
      cfg: EntityResolutionConfig,
      inputs: ExportInputs,
      r: ResolutionResult,
      model: Option[String]
  ): Unit = {
    Out.writeText(dir.resolve("run-manifest.json"), enc(manifest))
    Out.writeLines(
      dir.resolve("pair-decisions/part-00000.jsonl"),
      r.pairDecisions.iterator.map(d => write[PairDecision](d))
    )
    MatchOutcome.values.foreach { o =>
      Out.writeLines(
        dir.resolve(s"decisions/${o.wire.toLowerCase}/part-00000.jsonl"),
        r.pairMatchDecisions.iterator.filter(_.decision == o).map(enc(_))
      )
    }
    Out.writeLines(dir.resolve("assignments/part-00000.jsonl"), r.assignments.iterator.map(enc(_)))
    Out.writeLines(dir.resolve("researchers/part-00000.jsonl"), r.researchers.iterator.map(enc(_)))
    Out.writeLines(
      dir.resolve("adjudication/requests.jsonl"),
      r.adjudicationRequests.iterator.map(write(_))
    )
    Out.writeLines(
      dir.resolve("rejects/candidates.jsonl"),
      r.candidateRejects.iterator.map(c =>
        ujson.Obj("candidateId" -> c.candidateId, "reason" -> c.reason).render()
      )
    )
    Out.writeLines(
      dir.resolve("rejects/inputs.jsonl"),
      inputs.rejects.map(x =>
        ujson.Obj(
          "dataset" -> x.dataset,
          "file" -> x.file,
          "line" -> x.line,
          "codes" -> ujson.Arr.from(x.codes.map(ujson.Str(_)))
        ).render()
      )
    )
    Out.writeText(
      dir.resolve("reports/er-run-report.json"),
      RunReport.of(manifest, cfg, inputs, r, model).render(indent = 2)
    )
  }
}

import java.io.{ByteArrayOutputStream, File, FileOutputStream, IOException, InputStream}
import java.util.concurrent.TimeUnit
import java.util.jar.{Attributes, JarFile, JarOutputStream, Manifest}

import scala.collection.JavaConverters._

import sbt.{MessageOnlyException, Package, PackageOption}

/**
 * Provenance stamp of the EMR job jars built by `sbt packageJobs`. Owner: build-engineer.
 *
 * Each job assembly (hadoop, entityResolution, sparkAnalytics) carries three main-section
 * attributes in META-INF/MANIFEST.MF:
 *   - ScholarChain-Git-Sha: the 40 lowercase hex digits of `git rev-parse HEAD`;
 *   - ScholarChain-Git-Dirty: `true` when `git status --porcelain --untracked-files=normal` prints
 *     anything, otherwise `false`;
 *   - ScholarChain-Job: the sbt project id of the job.
 * scripts/lib/provenance.sh (owner: infra-engineer; sc_jar_manifest_attr, sc_verify_job_jar) reads
 * them and refuses a jar that was not built from the clean approved commit.
 *
 * Git is read when the assembly task runs (build.sbt `jobGitProvenance`, a task), never at load
 * time, so a long-running sbt session cannot stamp a stale commit. The manifest is part of
 * sbt-assembly's cache key, so a new commit or a dirty-flag change rebuilds the jar.
 *
 * When git cannot answer (no `git` on PATH, not a repository, no commit yet, a repository whose top
 * level is not this build's root, an unsafe-directory refusal, a non-SHA-1 object format, or any
 * non-zero exit), readGit FAILS the task with a MessageOnlyException. It never stamps a placeholder
 * or a plausible-looking value: a jar is either stamped with what git reported for this build's own
 * repository or not built at all.
 *
 * git runs with every GIT_* environment variable removed (GIT_DIR, GIT_WORK_TREE, GIT_INDEX_FILE,
 * GIT_CONFIG_*, ...), so the stamp depends on the repository at the build root only, not on
 * undocumented environment input. `status` runs with --no-optional-locks so that it never writes
 * the index.
 */
object JobProvenance {

  val ShaAttr = "ScholarChain-Git-Sha"
  val DirtyAttr = "ScholarChain-Git-Dirty"
  val JobAttr = "ScholarChain-Job"
  val attributeNames: Seq[String] = Seq(ShaAttr, DirtyAttr, JobAttr)

  /** What git reported for the build root when the task ran. */
  final case class Git(sha: String, dirty: Boolean)

  private val Sha1Hex = "^[0-9a-f]{40}$".r

  def isSha(s: String): Boolean = Sha1Hex.pattern.matcher(s).matches()

  private val GitTimeoutSeconds = 60L

  private def drain(in: InputStream): String = {
    val out = new ByteArrayOutputStream
    val buf = new Array[Byte](8192)
    var n = in.read(buf)
    while (n >= 0) {
      out.write(buf, 0, n)
      n = in.read(buf)
    }
    out.toString("UTF-8")
  }

  /** stdout of `git <args>` run in `root` without GIT_* variables; fails on any error. */
  private def git(root: File, args: String*): String = {
    val cmd = ("git" +: args).toVector
    val shown = cmd.mkString(" ")
    val pb = new ProcessBuilder(cmd.asJava).directory(root).redirectErrorStream(false)
    val env = pb.environment()
    env.keySet.asScala.toVector.filter(_.startsWith("GIT_")).foreach(env.remove)
    val proc =
      try pb.start()
      catch {
        case e: IOException =>
          throw new MessageOnlyException(
            s"job jar provenance: cannot run '$shown' (${e.getMessage}); the git executable must be on PATH"
          )
      }
    proc.getOutputStream.close()
    // Read stderr on a helper thread so that neither pipe can fill and block git. join() orders
    // the helper's write of `err` before the read below.
    val err = new java.util.concurrent.atomic.AtomicReference[String]("")
    val errReader = new Thread(() => err.set(drain(proc.getErrorStream)))
    errReader.setDaemon(true)
    errReader.start()
    val out = drain(proc.getInputStream)
    if (!proc.waitFor(GitTimeoutSeconds, TimeUnit.SECONDS)) {
      proc.destroyForcibly()
      throw new MessageOnlyException(
        s"job jar provenance: '$shown' did not finish within $GitTimeoutSeconds s"
      )
    }
    errReader.join(5000)
    val exit = proc.exitValue()
    if (exit != 0)
      throw new MessageOnlyException(
        s"job jar provenance: '$shown' failed with exit code $exit: ${err.get.trim.take(500)}"
      )
    out
  }

  /**
   * HEAD and the dirty flag of the repository whose top level is `root`. Fails (never guesses) if
   * git is unavailable, `root` is not the top level of a git work tree, or HEAD is not a SHA-1.
   */
  def readGit(root: File): Git = {
    val top = git(root, "rev-parse", "--show-toplevel").trim
    val canonicalRoot = root.getCanonicalFile
    if (top.isEmpty || new File(top).getCanonicalFile != canonicalRoot)
      throw new MessageOnlyException(
        s"job jar provenance: the git top level is '$top', not the build root $canonicalRoot; refusing to stamp another repository's commit"
      )
    val sha = git(root, "rev-parse", "--verify", "HEAD^{commit}").trim
    if (!isSha(sha))
      throw new MessageOnlyException(
        s"job jar provenance: git rev-parse HEAD returned '${sha.take(80)}', not 40 lowercase hex digits"
      )
    val status =
      git(root, "--no-optional-locks", "status", "--porcelain", "--untracked-files=normal")
    Git(sha, status.trim.nonEmpty)
  }

  /** The three manifest attributes of job `job`, in a fixed order. */
  def attributes(job: String, g: Git): Seq[(String, String)] =
    Seq(ShaAttr -> g.sha, DirtyAttr -> g.dirty.toString, JobAttr -> job)

  /**
   * Well-formedness of the three attributes for job `job` (one of `jobs`): a 40-hex SHA, a dirty
   * flag of exactly `true` or `false`, and the job's own sbt project id. `where` names the source
   * in messages.
   */
  def validate(
      where: String,
      job: String,
      jobs: Set[String],
      attrs: Map[String, String]
  ): Seq[String] = {
    val errors = Seq.newBuilder[String]
    if (!jobs.contains(job)) errors +=
      s"$where: '$job' is not a job module (${jobs.toSeq.sorted.mkString(", ")})"
    attrs.get(ShaAttr) match {
      case None => errors += s"$where: manifest attribute $ShaAttr is missing"
      case Some(v) if !isSha(v) =>
        errors += s"$where: $ShaAttr '${v.take(80)}' is not 40 lowercase hex digits"
      case _ => ()
    }
    attrs.get(DirtyAttr) match {
      case None => errors += s"$where: manifest attribute $DirtyAttr is missing"
      case Some(v) if v != "true" && v != "false" =>
        errors += s"$where: $DirtyAttr '${v.take(80)}' must be exactly true or false"
      case _ => ()
    }
    attrs.get(JobAttr) match {
      case None => errors += s"$where: manifest attribute $JobAttr is missing"
      case Some(v) if v != job => errors += s"$where: $JobAttr is '${v.take(80)}', expected '$job'"
      case _ => ()
    }
    errors.result()
  }

  /**
   * The main-section attributes that sbt-assembly 2.x writes for these package options: it starts
   * from an empty manifest and applies each option in order (JarManifest merges its main
   * attributes, ManifestAttributes puts its pairs; a later value replaces an earlier one), as in
   * sbtassembly.Assembly.createManifest. Only the provenance attributes are returned.
   */
  def effectiveAttributes(options: Seq[PackageOption]): Map[String, String] = {
    val wanted = attributeNames.toSet
    options.foldLeft(Map.empty[String, String]) {
      case (acc, Package.ManifestAttributes(attrs @ _*)) =>
        acc ++ attrs.map { case (k, v) => k.toString -> v }.filter(kv => wanted(kv._1))
      case (acc, Package.JarManifest(m)) =>
        acc ++
          m.getMainAttributes.asScala.toSeq
            .map { case (k, v) => k.toString -> String.valueOf(v) }
            .filter(kv => wanted(kv._1))
      case (acc, _) => acc
    }
  }

  /**
   * The assembly configuration of job `job` stamps well-formed provenance attributes (judged on the
   * effective manifest of `options`, the job's `assembly / packageOptions`) and sbt-assembly's
   * merge strategy discards the manifests of bundled jars (`manifestStrategy`: the name of the
   * strategy chosen for META-INF/MANIFEST.MF), so the generated manifest is the one in the jar.
   */
  def checkAssemblyConfig(
      job: String,
      jobs: Set[String],
      options: Seq[PackageOption],
      manifestStrategy: String,
      discardName: String
  ): Seq[String] = {
    val where = s"$job/assembly/packageOptions"
    val stamp = validate(where, job, jobs, effectiveAttributes(options))
    val merge =
      if (manifestStrategy == discardName) Nil
      else
        Seq(
          s"$job/assembly/assemblyMergeStrategy keeps META-INF/MANIFEST.MF of bundled jars ('$manifestStrategy'); it must be '$discardName' so the stamped manifest is the jar's"
        )
    stamp ++ merge
  }

  /** Main-section attributes of a jar's META-INF/MANIFEST.MF (empty if it has none). */
  def jarMainAttributes(jar: File): Map[String, String] = {
    val jf = new JarFile(jar)
    try
      Option(jf.getManifest).toSeq
        .flatMap(_.getMainAttributes.asScala.toSeq)
        .map { case (k, v) => k.toString -> String.valueOf(v) }
        .toMap
    finally jf.close()
  }

  /**
   * A built job jar: well-formed provenance attributes, and exactly the values computed for this
   * build (`expected`), so neither a dropped nor a stale manifest passes `verifyJobJar`.
   */
  def checkJar(
      jar: File,
      job: String,
      jobs: Set[String],
      expected: Seq[(String, String)]
  ): Seq[String] = {
    val actual = jarMainAttributes(jar)
    val where = s"${jar.getName} META-INF/MANIFEST.MF"
    val formed = validate(where, job, jobs, actual)
    val mismatched = expected.collect {
      case (k, v) if actual.get(k).exists(_ != v) =>
        s"$where: $k is '${actual(k).take(80)}', but this build computed '$v'"
    }
    formed ++ mismatched
  }

  /**
   * Self-test of the provenance rules on synthetic inputs, run by checkBuildPolicy: one error per
   * case whose verdict is wrong. Writes small jars under `scratch` (a target directory).
   */
  def selfTest(jobs: Set[String], scratch: File): Seq[String] = {
    val sha = "0123456789abcdef0123456789abcdef01234567"
    val good = attributes("hadoop", Git(sha, dirty = false))
    def opts(pairs: (String, String)*): Seq[PackageOption] =
      Seq(Package.ManifestAttributes(pairs: _*))
    val optionCases: Seq[(String, Seq[PackageOption], Boolean)] = Seq(
      ("well-formed stamp", opts(good: _*), true),
      ("dirty stamp", opts(attributes("hadoop", Git(sha, dirty = true)): _*), true),
      ("no stamp", Seq(Package.ManifestAttributes("Implementation-Title" -> "x")), false),
      ("no sha", opts(good.filterNot(_._1 == ShaAttr): _*), false),
      ("no dirty flag", opts(good.filterNot(_._1 == DirtyAttr): _*), false),
      ("no job", opts(good.filterNot(_._1 == JobAttr): _*), false),
      (
        "sha 'unknown'",
        opts(good.map(kv => if (kv._1 == ShaAttr) ShaAttr -> "unknown" else kv): _*),
        false
      ),
      (
        "uppercase sha",
        opts(good.map(kv => if (kv._1 == ShaAttr) ShaAttr -> sha.toUpperCase else kv): _*),
        false
      ),
      (
        "short sha",
        opts(good.map(kv => if (kv._1 == ShaAttr) ShaAttr -> sha.take(12) else kv): _*),
        false
      ),
      (
        "dirty 'yes'",
        opts(good.map(kv => if (kv._1 == DirtyAttr) DirtyAttr -> "yes" else kv): _*),
        false
      ),
      (
        "other job's name",
        opts(good.map(kv => if (kv._1 == JobAttr) JobAttr -> "sparkAnalytics" else kv): _*),
        false
      ),
      (
        "stamp overridden by a later option",
        opts(good: _*) :+ Package.ManifestAttributes(ShaAttr -> "HEAD"),
        false
      )
    )
    val optionErrors = optionCases.collect {
      case (label, o, accept)
          if checkAssemblyConfig("hadoop", jobs, o, "Discard", "Discard").isEmpty != accept =>
        s"job provenance self-test: checkAssemblyConfig ${if (accept) "rejected" else "accepted"} '$label'"
    }
    val mergeErrors =
      if (checkAssemblyConfig("hadoop", jobs, opts(good: _*), "First", "Discard").isEmpty)
        Seq("job provenance self-test: checkAssemblyConfig accepted a kept dependency manifest")
      else Nil
    scratch.mkdirs()
    def jarWith(name: String, pairs: Seq[(String, String)]): File = {
      val f = new File(scratch, name)
      val m = new Manifest
      m.getMainAttributes.put(Attributes.Name.MANIFEST_VERSION, "1.0")
      pairs.foreach { case (k, v) => m.getMainAttributes.putValue(k, v) }
      val out = new JarOutputStream(new FileOutputStream(f), m)
      out.close()
      f
    }
    val jarCases: Seq[(String, Seq[(String, String)], Boolean)] = Seq(
      ("jar with the computed stamp", good, true),
      ("jar without a stamp", Nil, false),
      (
        "jar with a stale sha",
        good.map(kv => if (kv._1 == ShaAttr) ShaAttr -> ("f" * 40) else kv),
        false
      ),
      (
        "jar with a different dirty flag",
        good.map(kv => if (kv._1 == DirtyAttr) DirtyAttr -> "true" else kv),
        false
      )
    )
    val jarErrors = jarCases.zipWithIndex.collect {
      case ((label, pairs, accept), i)
          if checkJar(jarWith(s"selftest-$i.jar", pairs), "hadoop", jobs, good).isEmpty != accept =>
        s"job provenance self-test: checkJar ${if (accept) "rejected" else "accepted"} '$label'"
    }
    optionErrors ++ mergeErrors ++ jarErrors
  }
}

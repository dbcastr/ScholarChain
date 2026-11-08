package scholarchain.adversarial.config

import scholarchain.adversarial.support.RepoConfig
import scholarchain.core.config.{ConfigError, HadoopConfig, ServicesConfig}
import scholarchain.core.model.{SourceSnapshot, SourceType}
import scholarchain.rag.workflow.{GraphBinding, WorkflowConfig}
import scholarchain.services.resilience.BreakerPolicy
import scholarchain.storage.common.RetryPolicy
import scholarchain.storage.neptune.GraphQueryBounds
import scholarchain.storage.vectors.VectorIndexCatalog

/**
 * Configuration omissions, swept over the whole contract example: every scalar key the typed
 * readers consume is removed one at a time, and every environment placeholder is unset one at a
 * time. The defended rule (CLAUDE.md: "environment-specific values ... are externalized
 * configuration, never hardcoded"; ConfigLoader: "there are no defaults") is that each omission is
 * an error naming its key or variable, never a silent default.
 */
class ConfigOmissionAdversarialSuite extends munit.FunSuite {

  private val KeyLine = """^( *)([A-Za-z][A-Za-z0-9_]*):(.*)$""".r

  /** (line index, dotted path, has an hasValue value) for every mapping key line of the example. */
  private lazy val keys: Vector[(Int, String, Boolean)] = {
    val lines = RepoConfig.exampleText.split("\n", -1).toVector
    var stack = List.empty[(Int, String)]
    lines.zipWithIndex.flatMap { case (line, i) =>
      line match {
        case KeyLine(ind, key, rest) =>
          val indent = ind.length
          stack = stack.dropWhile(_._1 >= indent)
          val path = (stack.reverse.map(_._2) :+ key).mkString(".")
          val value = rest.trim
          val hasValue = value.nonEmpty && !value.startsWith("#")
          if (!hasValue) stack = (indent, key) :: stack
          Vector((i, path, hasValue))
        case _ => Vector.empty
      }
    }
  }

  private def without(lineIndex: Int): String =
    RepoConfig.exampleText.split("\n", -1).toVector.patch(lineIndex, Nil, 1).mkString("\n")

  private def errorsFor(text: String, read: String): Vector[ConfigError] = {
    val doc = RepoConfig.doc(text)
    val result = read match {
      case "hadoop" => doc.flatMap(HadoopConfig.from).map(_ => ())
      case _ => doc.flatMap(ServicesConfig.from).map(_ => ())
    }
    result.left.getOrElse(Vector.empty)
  }

  test("control: the unmodified example loads into ServicesConfig and HadoopConfig") {
    assertEquals(errorsFor(RepoConfig.exampleText, "services"), Vector.empty)
    assertEquals(errorsFor(RepoConfig.exampleText, "hadoop"), Vector.empty)
    assert(keys.count(_._3) > 150, s"sweep found only ${keys.count(_._3)} scalar keys")
  }

  /**
   * The composition-time rejection of a document: the typed `core` readers, plus storage's vector
   * index catalog (the only consumer that requires every logical index; `core` keeps
   * `s3Vectors.indexes` an open, non-empty map of versioned names).
   */
  private def rejected(text: String, read: String): Vector[String] =
    errorsFor(text, read).map(e => s"${e.path}: ${e.message}") match {
      case Vector() if read == "services" =>
        RepoConfig.doc(text).flatMap(ServicesConfig.from).toOption
          .flatMap(c => VectorIndexCatalog.from(c.scholarChain.s3Vectors).left.toOption)
          .map(e => s"catalog: $e").toVector
      case errs => errs
    }

  test("every omitted scalar key is refused at composition (no silent defaults)") {
    // Algorithm parameter maps are free-form by contract (the Spark job validates them).
    val leaves = keys.filter { case (_, p, hasValue) => hasValue && !p.contains(".parameters.") }
    val silent = leaves.flatMap { case (i, path, _) =>
      val reader = if (path.startsWith("hadoop.")) "hadoop" else "services"
      if (rejected(without(i), reader).nonEmpty) None else Some(s"$path: LOADED (silent default)")
    }
    assertEquals(silent, Vector.empty, silent.mkString("\n"))
  }

  test("an omitted key inside a section with siblings is reported at that key's own path") {
    val leaves = keys.filter { case (i, p, hasValue) =>
      val parent = p.split('.').init.mkString(".")
      hasValue && !p.contains(".parameters.") && p.contains(".") &&
      keys.count { case (_, q, _) =>
        q.startsWith(parent + ".") && q.count(_ == '.') == p.count(_ == '.')
      } > 1
    }
    val misplaced = leaves.flatMap { case (i, path, _) =>
      val reader = if (path.startsWith("hadoop.")) "hadoop" else "services"
      val errs = errorsFor(without(i), reader)
      if (errs.isEmpty || errs.exists(e => e.path == path || e.path.startsWith(path + "."))) None
      else Some(s"$path -> ${errs.map(e => s"${e.path}: ${e.message}").mkString(" | ")}")
    }
    // Reported elsewhere is acceptable only when the error names the omitted key's dataset
    // (hadoop.snapshots.<source> is required by hadoop.inputs.<dataset of that source>).
    val unexplained = misplaced.filterNot(_.startsWith("hadoop.snapshots."))
    assertEquals(unexplained, Vector.empty, unexplained.mkString("\n"))
  }

  test("every omitted section is an error naming the section (or a key inside it)") {
    val sections = keys.filter { case (_, p, hasValue) => !hasValue && !p.contains(".") }
    val lines = RepoConfig.exampleText.split("\n", -1).toVector
    val silent = sections.flatMap { case (start, path, _) =>
      // The section runs until the next top-level key (or the end of the file).
      val end = keys.collectFirst { case (j, p, _) if j > start && !p.contains(".") => j }
        .getOrElse(lines.size)
      val text = lines.patch(start, Nil, end - start).mkString("\n")
      val reader = if (path == "hadoop") "hadoop" else "services"
      val errs = errorsFor(text, reader)
      if (errs.exists(e => e.path == path || e.path.startsWith(path + "."))) None
      else Some(s"$path -> ${errs.map(_.path).mkString(",")}")
    }
    assertEquals(silent, Vector.empty, silent.mkString("\n"))
  }

  test("every unset environment placeholder is an error naming the variable and no value") {
    val names = RepoConfig.Env.keys.toVector.sorted
    assertEquals(names.size, 33)
    val problems = names.flatMap { n =>
      RepoConfig.doc(env = RepoConfig.Env - n) match {
        case Right(_) => Some(s"$n: loaded without the variable")
        case Left(errs) =>
          val text = errs.map(e => s"${e.path} ${e.message}").mkString("; ")
          val leaked = RepoConfig.Env.values.filter(v => v.length > 6 && text.contains(v))
          if (!text.contains(n)) Some(s"$n: error does not name the variable: $text")
          else if (leaked.nonEmpty) Some(s"$n: error echoes values ${leaked.mkString(",")}")
          else None
      }
    }
    assertEquals(problems, Vector.empty, problems.mkString("\n"))
  }

  test("a blank or whitespace-only environment value counts as unset") {
    Vector("", "   ").foreach { blank =>
      val r = RepoConfig.doc(env = RepoConfig.Env.updated("SCHOLARCHAIN_NEPTUNE_ENDPOINT", blank))
        .flatMap(ServicesConfig.from)
      assert(r.isLeft, s"'$blank' accepted as an endpoint")
      assert(r.left.exists(_.exists(_.path == "neptune.endpoint")), r.toString)
    }
  }

  test("runtime components refuse missing or zero bounds instead of defaulting them") {
    assert(GraphQueryBounds.of(0, 3, 1000).isLeft)
    assert(GraphQueryBounds.of(10, 0, 1000).isLeft)
    assert(GraphQueryBounds.of(10, 3, 0).isLeft)
    assert(GraphQueryBounds.of(10, 7, 1000).isLeft, "depth above the hard cap")
    assert(RetryPolicy.of(0, 100, 1000, 1000).isLeft)
    assert(RetryPolicy.of(11, 100, 1000, 1000).isLeft, "attempts above the hard cap")
    assert(RetryPolicy.of(3, 100, 1000, 0).isLeft)
    assert(BreakerPolicy.of(0, 30000, 1).isLeft)
    assert(BreakerPolicy.of(3, 0, 1).isLeft)
    assert(BreakerPolicy.of(3, 30000, 0).isLeft)
  }

  test("the workflow refuses a graph binding without run, policy, metric version or snapshots") {
    val src = Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03"))
    val run = "run-" + "a" * 64
    val gp = RepoConfig.graphPolicyVersion
    val mv = RepoConfig.metricVersion
    assert(GraphBinding.of("", gp, mv, src).isLeft)
    assert(GraphBinding.of(run, "", mv, src).isLeft)
    assert(GraphBinding.of(run, gp, "", src).isLeft)
    assert(GraphBinding.of(run, gp, mv, Vector.empty).isLeft)
    val binding = GraphBinding.of(run, gp, mv, src).toOption.get
    assert(WorkflowConfig.from(RepoConfig.services.scholarChain, binding).isRight)
    val noWindows = RepoConfig.services.scholarChain.copy(graph =
      RepoConfig.services.scholarChain.graph.copy(windows = Vector.empty)
    )
    assert(WorkflowConfig.from(noWindows, binding).isLeft, "an empty window list is not defaulted")
    val blankModel = RepoConfig.services.scholarChain.copy(models =
      RepoConfig.services.scholarChain.models.copy(synthesisModel = " ")
    )
    assert(WorkflowConfig.from(blankModel, binding).isLeft, "a blank model ID is not defaulted")
  }
}

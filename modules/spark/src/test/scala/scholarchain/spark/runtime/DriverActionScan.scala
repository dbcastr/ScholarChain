package scholarchain.spark.runtime

import scala.util.matching.Regex

/**
 * What the scan knows about the production tree as a whole: the names of distributed members
 * (`RDD`/`Dataset` fields and parameterless `def`s, as `x.name` can reach them) and the names of
 * the types that hold such members, so that `cfg.spark.paths` (a `PathConfig` field of a
 * configuration record) is not confused with `outputs.paths` (an `RDD[PathEvidenceRow]`).
 */
final case class ScanContext(members: Set[String], holdingTypes: Set[String])

/**
 * A static scan for driver actions on distributed values.
 *
 * Why it is shaped this way: a list of receiver names ("rdd", "labels", "edges", ...) is the wrong
 * shape for this check. The set of distributed values is whatever the code happens to call them
 * today, so a scan that knows seven names waves through `degree.take(10)` the moment someone adds
 * an eighth. This scan therefore derives what is distributed from the sources' own type
 * annotations, and then forbids every row-returning driver action on it:
 *
 *   1. a name is distributed if its file annotates it with a type that contains `RDD[...]` or
 *      `Dataset[...]` (a `val`, a `var`, a field, a parameter, or a `def` result type). The
 *      distributed type may be nested inside the annotation, so `levels: ArrayBuffer[RDD[(Long,
 *      Long)]]` and `violations: Builder[RDD[V], Vector[RDD[V]]]` are distributed too: an RDD held
 *      in a collection is still an RDD, and `levels(i).collect()` moves exactly as many rows as
 *      `level.collect()`;
 *   2. a name is distributed if it is defined from an expression that mentions a distributed value
 *      (iterated to a fixed point, so `val a: RDD[X] = ...; val b = a.map(f); val c = b.filter(g)`
 *      makes `c` distributed too), or from an expression that applies `RDD[...]`/`Dataset[...]` as
 *      a type argument (`val levels = ArrayBuffer.empty[RDD[X]]`, `Vector.newBuilder[RDD[X]]`),
 *      which is how an unannotated collection of RDDs enters the fixed point - except when the
 *      expression starts at `Bounded`, which is the sanctioned crossing from a distributed value to
 *      a bounded driver-side collection;
 *   3. a member access `x.name` is distributed if `name` is an `RDD`/`Dataset` field or
 *      parameterless `def` anywhere in the tree, and `x` is not annotated with a type that holds no
 *      such member. That is how `graph.adjacency` and `outputs.metrics` are caught without naming
 *      them here, while `cfg.spark.paths` is not mistaken for one;
 *   4. every action in [[DriverActionScan.ForbiddenActions]] on such an expression is an offender.
 *      The list includes `fold`, `reduce`, `aggregate`, `treeReduce` and `treeAggregate`, which
 *      carry no bound of their own and can return rows (`rdd.fold(Vector.empty)(_ ++ _)`), and
 *      `lookup`, `show`, `first` and `head`, which the previous version of this guard missed.
 *
 * Legitimate scalar reductions are permitted explicitly rather than by omission: they go through
 * `Bounded.foldScalar`, whose result type is constrained by the `Scalar` type class, so a reduction
 * that accumulates rows does not compile. `count`, `isEmpty` and the metadata accessors are
 * permitted because they return a scalar by construction, and they are listed in
 * [[DriverActionScan.PermittedActions]] so that the decision is written down rather than implied.
 *
 * The scan is syntactic and therefore conservative: it can flag an action on a local value whose
 * defining expression mentions a distributed one. That is a false positive to be fixed by naming an
 * intermediate value, never a reason to weaken the scan.
 *
 * Known blind spots, written down because an undocumented gap in a guard is worse than a documented
 * one. None of them occurs in the production tree today, and the dynamic `Bounded` bound check in
 * `PipelineSuite` still covers every run:
 *
 *   - an action whose receiver chain begins at a lambda-bound variable (`rdds.foreach(r =>
 *     r.collect())`): the parameter is bound by the lambda, not by an annotated definition, so the
 *     scan does not know it is distributed;
 *   - a member access rooted at a value explicitly annotated with a type that holds no `RDD` member
 *     (rule 3's own escape hatch): a record that gains an `RDD` member without the scan seeing its
 *     declaration would be waved through;
 *   - a collection of RDDs that is neither annotated nor built with an `RDD[...]` type argument,
 *     for instance one returned by a helper whose result type the call site does not restate (`val
 *     levels = buildLevels(graph)`). Rule 2 covers it only if the call mentions another distributed
 *     name. Annotate such a value;
 *   - [[DriverActionScan.strip]] treats the character literal `'"'` as the start of a string
 *     literal and therefore blanks source text up to the next double quote, which could hide an
 *     offender behind it. No production source contains that literal; a proper lexer is the fix if
 *     one ever needs it.
 */
object DriverActionScan {

  /**
   * Actions that return rows (or an unbounded number of them) to the driver. Only
   * `scholarchain.spark.runtime.Bounded` may call them, and only under a configured bound.
   */
  val ForbiddenActions: Set[String] = Set(
    "collect",
    "collectAsync",
    "collectAsList",
    "collectAsMap",
    "toLocalIterator",
    "take",
    "takeAsync",
    "takeOrdered",
    "takeSample",
    "top",
    "first",
    "head",
    "lookup",
    "show",
    "countByKey",
    "countByValue",
    "countByValueApprox",
    "reduce",
    "treeReduce",
    "fold",
    "aggregate",
    "treeAggregate",
    "max",
    "min",
    "sum",
    "mean",
    "stats",
    "histogram",
    "reduceByKeyLocally"
  )

  /**
   * Actions on a distributed value whose result is a scalar by construction, and the reason each is
   * allowed. The suite asserts that this map and [[DriverActionScan.ForbiddenActions]] are
   * disjoint, so nothing is permitted and forbidden at once.
   */
  val PermittedActions: Map[String, String] = Map(
    "count" -> "one Long",
    "countApprox" -> "one approximate Long",
    "isEmpty" -> "one Boolean",
    "getNumPartitions" -> "one Int of metadata",
    "foldScalar" -> "Bounded.foldScalar, whose result type is constrained to fixed-width values"
  )

  /**
   * `name: T` where `T` contains `RDD[` or `Dataset[`, possibly nested inside generic wrappers:
   * `name: RDD[X]`, `name: ArrayBuffer[RDD[X]]`, `name: Builder[RDD[X], Vector[RDD[X]]]`.
   *
   * The wrapper prefix is a chain of `Identifier[` and `Identifier,` tokens, which cannot cross a
   * parameter boundary: in `(a: Int, rows: RDD[X])` the chain would have to consume `Int,` and then
   * `rows`, which is followed by `:` rather than `[` or `,`, so `a` is not matched. That keeps the
   * widening from turning every neighbouring parameter or case-class field into a graph.
   */
  private val distributedType =
    """([A-Za-z_][A-Za-z0-9_]*)\s*:\s*(?:[A-Za-z_][A-Za-z0-9_.]*\s*[\[,]\s*)*(?:org\.apache\.spark\.(?:rdd|sql)\.)?(?:RDD|Dataset)\[""".r

  /** `RDD[`/`Dataset[` applied as a type argument, as in `ArrayBuffer.empty[RDD[X]]`. */
  private val distributedTypeArgument =
    """(?<![A-Za-z0-9_])(?:org\.apache\.spark\.(?:rdd|sql)\.)?(?:RDD|Dataset)\[""".r
  private val anyType = """([A-Za-z_][A-Za-z0-9_]*)\s*:\s*([A-Za-z_][A-Za-z0-9_.]*)""".r
  private val valOrVar = """(?:^|\n)(\s*)(?:val|var|lazy val)\s+([A-Za-z_][A-Za-z0-9_]*)""".r
  private val identifier = """[A-Za-z_][A-Za-z0-9_]*""".r
  private val classHead =
    """(?:case\s+)?class\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?:\[[^\]]*\])?\s*\(""".r
  private val parameterlessDef =
    """def\s+([A-Za-z_][A-Za-z0-9_]*)\s*:\s*(?:org\.apache\.spark\.(?:rdd|sql)\.)?(?:RDD|Dataset)\[""".r
  private val actionCall: Regex = """\.([A-Za-z_][A-Za-z0-9_]*)""".r

  /** Comments removed and string contents blanked, so no match can come from prose. */
  def strip(text: String): String = {
    val out = new StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
      val c = text.charAt(i)
      def peek(n: Int): Char = if (i + n < text.length) text.charAt(i + n) else '\u0000'
      if (c == '/' && peek(1) == '/') {
        while (i < text.length && text.charAt(i) != '\n') i += 1
      } else if (c == '/' && peek(1) == '*') {
        i += 2
        while (i < text.length && !(text.charAt(i) == '*' && peek(1) == '/')) {
          if (text.charAt(i) == '\n') out.append('\n')
          i += 1
        }
        i = math.min(i + 2, text.length)
      } else if (c == '"' && peek(1) == '"' && peek(2) == '"') {
        i += 3
        out.append("\"\"")
        while (i < text.length && !(text.charAt(i) == '"' && peek(1) == '"' && peek(2) == '"')) {
          if (text.charAt(i) == '\n') out.append('\n')
          i += 1
        }
        i = math.min(i + 3, text.length)
        out.append("\"\"")
      } else if (c == '"') {
        i += 1
        out.append("\"\"")
        while (i < text.length && text.charAt(i) != '"') {
          if (text.charAt(i) == '\\') i += 1
          i += 1
        }
        i += 1
      } else {
        out.append(c)
        i += 1
      }
    }
    out.toString
  }

  /** Names this file annotates as distributed. */
  def annotatedNames(stripped: String): Set[String] =
    distributedType.findAllMatchIn(stripped).map(_.group(1)).toSet

  /** Name to annotated type (last segment), for every annotation in this file. */
  def annotatedTypes(stripped: String): Map[String, Set[String]] =
    anyType
      .findAllMatchIn(stripped)
      .toVector
      .groupBy(_.group(1))
      .map { case (name, matches) =>
        (name, matches.map(m => m.group(2).split('.').last).toSet)
      }

  /**
   * Distributed members, as `x.name` can reach them: `RDD`/`Dataset` class fields and parameterless
   * `def`s. Parameters of a `def` with arguments are deliberately excluded, so that
   * `def of(values: RDD[Double])` does not turn every `.values` in the tree into a graph.
   */
  def distributedMembers(stripped: String): Set[String] =
    classParameterLists(
      stripped
    ).flatMap(distributedType.findAllMatchIn(_).map(_.group(1))).toSet ++
      parameterlessDef.findAllMatchIn(stripped).map(_.group(1)).toSet

  /** Types declared in this file that hold at least one distributed member. */
  def holdingTypes(stripped: String): Set[String] =
    classHead
      .findAllMatchIn(stripped)
      .flatMap { m =>
        val body = stripped.substring(m.end - 1, matchingParen(stripped, m.end - 1))
        if (distributedType.findFirstIn(body).isDefined) Some(m.group(1)) else None
      }
      .toSet

  private def classParameterLists(stripped: String): Vector[String] =
    classHead
      .findAllMatchIn(stripped)
      .map(m => stripped.substring(m.end - 1, matchingParen(stripped, m.end - 1)))
      .toVector

  private def matchingParen(text: String, open: Int): Int = {
    var depth = 0
    var i = open
    var result = text.length
    while (i < text.length && result == text.length) {
      val c = text.charAt(i)
      if (c == '(') depth += 1
      else if (c == ')') {
        depth -= 1
        if (depth == 0) result = i
      }
      i += 1
    }
    result
  }

  /**
   * Names of this file that hold a distributed value: the annotated ones, plus every `val`/`var`
   * whose definition mentions one, to a fixed point.
   *
   * A definition is the `val` line plus the following more deeply indented lines, which is what
   * scalafmt produces for a multi-line right-hand side.
   */
  def distributedNames(stripped: String, context: ScanContext): Set[String] = {
    val lines = stripped.linesIterator.toVector
    val types = annotatedTypes(stripped)
    val definitions: Vector[(String, String)] = valOrVar
      .findAllMatchIn(stripped)
      .map { m =>
        val name = m.group(2)
        val lineIndex = stripped.substring(0, m.start(2)).count(_ == '\n')
        val indent = lines(lineIndex).takeWhile(_ == ' ').length
        val block = lines
          .drop(lineIndex + 1)
          .takeWhile(l => l.trim.isEmpty || l.takeWhile(_ == ' ').length > indent)
        (name, (lines(lineIndex) +: block).mkString("\n"))
      }
      .toVector
      .filterNot { case (_, block) => startsAtBounded(block) }
    // Seeds: the annotated names, plus every definition that constructs something over an
    // `RDD[...]` type argument, which is what makes an unannotated collection of RDDs
    // (`val levels = ArrayBuffer.empty[RDD[X]]`) a distributed name that rule 2 can propagate from.
    var known = annotatedNames(stripped) ++
      definitions.collect {
        case (name, block) if distributedTypeArgument.findFirstIn(block).isDefined => name
      }
    var changed = true
    while (changed) {
      changed = false
      definitions.foreach { case (name, block) =>
        if (!known.contains(name) && mentionsDistributed(block, known, types, context)) {
          known = known + name
          changed = true
        }
      }
    }
    known
  }

  private def startsAtBounded(block: String): Boolean = {
    val equals = block.indexOf('=')
    if (equals < 0) false
    else identifier.findFirstIn(block.substring(equals + 1)).contains("Bounded")
  }

  /** True when any identifier of `fragment` denotes a distributed value. */
  private def mentionsDistributed(
      fragment: String,
      known: Set[String],
      types: Map[String, Set[String]],
      context: ScanContext
  ): Boolean =
    identifier.findAllMatchIn(fragment).exists { m =>
      val before = fragment.lastIndexWhere(c => !c.isWhitespace, m.start - 1)
      val afterDot = before >= 0 && fragment.charAt(before) == '.'
      if (!afterDot) known.contains(m.group(0))
      else if (!context.members.contains(m.group(0))) false
      else {
        // `x.name`: reject the match when `x` is annotated with a type that holds no RDD.
        val root = identifier.findFirstIn(receiverOf(fragment, before)).getOrElse("")
        types.get(root).forall(ts => ts.exists(context.holdingTypes.contains))
      }
    }

  /**
   * The receiver expression immediately before `dotIndex`, walked backwards over balanced brackets,
   * identifiers, dots and whitespace.
   */
  private def receiverOf(text: String, dotIndex: Int): String = {
    var i = dotIndex - 1
    var continue = true
    while (continue && i >= 0) {
      val c = text.charAt(i)
      if (c.isWhitespace) i -= 1
      else if (c == ')' || c == ']' || c == '}') {
        val closing = c
        val opening = if (closing == ')') '(' else if (closing == ']') '[' else '{'
        var depth = 0
        var done = false
        while (!done && i >= 0) {
          val d = text.charAt(i)
          if (d == closing) depth += 1
          else if (d == opening) {
            depth -= 1
            if (depth == 0) done = true
          }
          i -= 1
        }
      } else if (c.isLetterOrDigit || c == '_' || c == '.' || c == '$') i -= 1
      else continue = false
    }
    text.substring(i + 1, dotIndex)
  }

  /** Offenders of one source file, as `path:line: receiver.action`. */
  def offenders(path: String, text: String, context: ScanContext): Vector[String] = {
    val stripped = strip(text)
    val known = distributedNames(stripped, context)
    val types = annotatedTypes(stripped)
    actionCall
      .findAllMatchIn(stripped)
      .flatMap { m =>
        val action = m.group(1)
        if (!ForbiddenActions.contains(action)) None
        else {
          val receiver = receiverOf(stripped, m.start)
          if (!mentionsDistributed(receiver, known, types, context)) None
          else {
            val line = stripped.substring(0, m.start).count(_ == '\n') + 1
            Some(s"$path:$line: ${receiver.trim.replaceAll("\\s+", " ")}.$action")
          }
        }
      }
      .toVector
  }

  /** The context of a whole source tree. */
  def contextOf(strippedSources: Vector[String]): ScanContext =
    ScanContext(
      strippedSources.flatMap(distributedMembers).toSet,
      strippedSources.flatMap(holdingTypes).toSet
    )
}

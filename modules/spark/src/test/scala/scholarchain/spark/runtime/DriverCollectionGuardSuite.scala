package scholarchain.spark.runtime

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scala.jdk.CollectionConverters.*

import scholarchain.spark.SparkFixture

/**
 * Enforces the no-driver-collection law by test, not by inspection.
 *
 * Three independent checks:
 *   1. a static scan ([[DriverActionScan]]) of every production source for a row-returning driver
 *      action on a distributed value, where "distributed" is derived from the sources' own type
 *      annotations rather than from a list of receiver names, so a future stage that adds
 *      `degree.take(10)`, `metricRows.collect()` or `rdd.fold(Vector.empty)(_ ++ _)` fails here;
 *   2. the same scan applied to deliberately planted offenders and to deliberately legitimate code,
 *      which is what proves the scan has teeth instead of merely reporting zero;
 *   3. dynamic checks that `Bounded` refuses an unbounded result and records what it moved.
 * The fourth check lives in `PipelineSuite`, which asserts after a full run that the largest single
 * driver materialization stayed inside the configured bound and that the driver saw far fewer rows
 * than the run exported.
 */
class DriverCollectionGuardSuite extends munit.FunSuite {

  private def mainSources: Vector[Path] = {
    val root = Vector(
      Paths.get("src/main/scala/scholarchain/spark"),
      Paths.get("modules/spark/src/main/scala/scholarchain/spark")
    ).find(Files.isDirectory(_))
      .getOrElse(
        throw new IllegalStateException(
          s"production sources not found from ${Paths.get(".").toAbsolutePath}"
        )
      )
    Files
      .walk(root)
      .iterator()
      .asScala
      .toVector
      .filter(p => Files.isRegularFile(p) && p.toString.endsWith(".scala"))
      .sorted
  }

  private def read(path: Path): String =
    new String(Files.readAllBytes(path), StandardCharsets.UTF_8)

  /** What the scan derives from the whole production tree. */
  private lazy val context: ScanContext =
    DriverActionScan.contextOf(mainSources.map(p => DriverActionScan.strip(read(p))))

  test("the scan derives the distributed members and holders of the production tree") {
    assert(
      Set("adjacency", "vertices", "labels", "metrics", "rows", "violations", "paths")
        .subsetOf(context.members),
      s"the derived member set looks wrong: ${context.members.toVector.sorted.mkString(", ")}"
    )
    assert(
      !context.members.contains("values"),
      "a `def of(values: RDD[Double])` parameter must not make every `.values` distributed"
    )
    assert(
      Set("GraphIndex", "Groups", "Tables", "Outputs").subsetOf(context.holdingTypes),
      s"the holder set looks wrong: ${context.holdingTypes.toVector.sorted.mkString(", ")}"
    )
    assert(
      !context.holdingTypes.contains("GraphAnalyticsConfig"),
      "a configuration record holds no RDD, so cfg.spark.paths is not a graph"
    )
  }

  test("no production source calls a row-returning driver action outside Bounded") {
    val sources = mainSources
    assert(sources.size > 20, s"expected the whole production tree, found ${sources.size} files")
    val offenders = sources
      .filterNot(_.endsWith("runtime/Bounded.scala"))
      .flatMap(path => DriverActionScan.offenders(path.toString, read(path), context))
    assertEquals(
      offenders,
      Vector.empty[String],
      "driver actions must go through scholarchain.spark.runtime.Bounded"
    )
  }

  test("the scan covers the load export and the graph invariants, and has teeth there") {
    val sources = mainSources
    val names = sources.map(p => p.getParent.getFileName.toString + "/" + p.getFileName).toSet
    assert(
      Set(
        "exports/LoadExport.scala",
        "exports/LoadJson.scala",
        "exports/Exporter.scala",
        "graph/GraphInvariants.scala"
      ).subsetOf(names),
      s"the scan must read the load-export sources: ${names.toVector.sorted.mkString(", ")}"
    )
    def source(suffix: String): String =
      read(sources.find(_.toString.endsWith(suffix)).getOrElse(fail(s"$suffix not found")))
    val loadExport = source("exports/LoadExport.scala")
    assert(
      Set("rows", "encoded", "failures", "keyed", "sorted", "written").subsetOf(
        DriverActionScan.distributedNames(DriverActionScan.strip(loadExport), context)
      ),
      "every RDD of the load-export writer is a distributed name to the scan"
    )
    // The writer with its bounded file-entry collection replaced by a plain collect, and the
    // invariant with its bounded sample replaced by a take, are both caught.
    val bounded = "Bounded.take(written, files, s\"load-export files of $name\")"
    assert(loadExport.contains(bounded), "precondition: the writer collects through Bounded.take")
    val collecting = loadExport.replace(bounded, "written.collect().toVector")
    assert(
      DriverActionScan.offenders("LoadExport.scala", collecting, context)
        .exists(_.endsWith("written.collect")),
      "a load-export writer that collects to the driver must be caught"
    )
    val invariants = source("graph/GraphInvariants.scala")
    val sampling = invariants.replace("val shown = Bounded.topK(", "val shown = collisions.take(")
    assert(sampling != invariants, "precondition: the invariant samples through Bounded.topK")
    assert(
      DriverActionScan.offenders("GraphInvariants.scala", sampling, context)
        .exists(_.endsWith("collisions.take")),
      "an invariant that takes its collisions unbounded must be caught"
    )
  }

  test("the scan catches every planted offender") {
    val planted =
      """package scholarchain.spark.planted
        |
        |import org.apache.spark.rdd.RDD
        |
        |object Planted {
        |  def run(degree: RDD[(String, Long)], graph: GraphIndex, cfg: GraphAnalyticsConfig) = {
        |    // An RDD held in a collection is still an RDD, annotated or not.
        |    val annotatedLevels: scala.collection.mutable.ArrayBuffer[RDD[(String, Long)]] =
        |      scala.collection.mutable.ArrayBuffer.empty
        |    val builtLevels = scala.collection.mutable.ArrayBuffer.empty[RDD[(String, Long)]]
        |    val oneLevel = builtLevels(0)
        |    val levelRows = oneLevel.collect()
        |    val peeked = annotatedLevels.head
        |    val sampledLevel = builtLevels(1).take(4)
        |    val metricRows = degree.map(x => x).filter(_ => true)
        |    val sample = metricRows.take(10)
        |    val everything = metricRows.collect()
        |    val mapped = degree.collectAsMap()
        |    val merged = degree.fold((("", 0L)))((a, b) => a)
        |    val reduced = metricRows.reduce((a, b) => a)
        |    val tree = metricRows.treeAggregate("")((a, b) => a, (a, b) => a)
        |    val got = degree.lookup("x")
        |    val adjacent = graph.adjacency.take(5)
        |    val iterated = metricRows.toLocalIterator
        |    val biggest = degree.max()
        |    metricRows.show(3)
        |    // A configuration record is not a graph: these two must not be flagged.
        |    val depth = cfg.spark.paths.maxDepth
        |    val heaviest = cfg.graph.windows.take(2)
        |  }
        |}
        |""".stripMargin
    val offenders = DriverActionScan.offenders("Planted.scala", planted, context)
    val actions = offenders.map(_.split('.').last).toSet
    val expected = Set(
      "take",
      "collect",
      "collectAsMap",
      "fold",
      "reduce",
      "treeAggregate",
      "lookup",
      "toLocalIterator",
      "max",
      "show"
    )
    assertEquals(
      expected.diff(actions),
      Set.empty[String],
      s"the scan missed offenders; it found ${offenders.mkString("; ")}"
    )
    assertEquals(
      offenders.count(_.contains("graph.adjacency.take")),
      1,
      s"an action on a distributed member must be caught: ${offenders.mkString("; ")}"
    )
    assertEquals(
      offenders.count(_.contains("metricRows")),
      6,
      s"a value derived from a distributed one is distributed: ${offenders.mkString("; ")}"
    )
    // An RDD held in a collection, and anything extracted from it, is distributed: an unannotated
    // buffer built with an `RDD[...]` type argument, an annotated one, and the element extraction.
    Vector(
      "oneLevel.collect",
      "annotatedLevels.head",
      "builtLevels(1).take"
    ).foreach { shape =>
      assertEquals(
        offenders.count(_.contains(shape)),
        1,
        s"a collection-held RDD must not hide $shape: ${offenders.mkString("; ")}"
      )
    }
  }

  test("an annotated collection of RDDs is a distributed name, a neighbouring parameter is not") {
    val stripped = DriverActionScan.strip(
      """object Shapes {
        |  def run(
        |      limit: Int,
        |      labels: Map[String, Long],
        |      levels: scala.collection.mutable.ArrayBuffer[RDD[(Long, Long)]],
        |      acc: scala.collection.mutable.Builder[RDD[Long], Vector[RDD[Long]]],
        |      edges: RDD[(String, Long)]
        |  ): Long = 0L
        |}
        |""".stripMargin
    )
    val names = DriverActionScan.annotatedNames(stripped)
    assertEquals(
      names,
      Set("levels", "acc", "edges"),
      "the nested-type widening must not bleed across a parameter boundary"
    )
  }

  test("the scan permits scalar aggregates, bounded materializations and local collections") {
    val legitimate =
      """package scholarchain.spark.legitimate
        |
        |import org.apache.spark.rdd.RDD
        |import scholarchain.spark.runtime.Bounded
        |
        |object Legitimate {
        |  def run(edges: RDD[(String, Long)]): Long = {
        |    val rowCount = edges.count()
        |    val empty = edges.isEmpty
        |    val partitions = edges.getNumPartitions
        |    val weight = Bounded.foldScalar(edges.map(_._2), 0L)(_ + _)
        |    val biggest = Bounded.topK(edges, 4, 100, "four heaviest")
        |    val bounded = Bounded.take(edges, 100, "a bounded sample")
        |    val names = bounded.map(_._1).sorted.take(3)
        |    val total = names.size.toLong + biggest.size.toLong
        |    // A comment naming edges.collect() must not count, nor must "edges.collect()".
        |    rowCount + weight + total + partitions.toLong + (if (empty) 1L else 0L)
        |  }
        |
        |  // A driver-side map declared beside a distributed parameter stays driver-side.
        |  def summarize(limit: Int, labels: Map[String, Long], rows: RDD[Long]): Int = {
        |    val top = labels.take(3)
        |    limit + top.size + rows.getNumPartitions
        |  }
        |}
        |""".stripMargin
    assertEquals(
      DriverActionScan.offenders("Legitimate.scala", legitimate, context),
      Vector.empty[String]
    )
  }

  test("the forbidden and permitted action lists are disjoint and cover the dangerous shapes") {
    val dangerous = Set(
      "collect",
      "take",
      "takeOrdered",
      "takeSample",
      "toLocalIterator",
      "collectAsMap",
      "countByKey",
      "countByValue",
      "lookup",
      "show",
      "first",
      "head",
      "fold",
      "reduce",
      "treeReduce",
      "aggregate",
      "treeAggregate"
    )
    assertEquals(dangerous.diff(DriverActionScan.ForbiddenActions), Set.empty[String])
    assertEquals(
      DriverActionScan.ForbiddenActions.intersect(DriverActionScan.PermittedActions.keySet),
      Set.empty[String],
      "no action may be both permitted and forbidden"
    )
    assert(DriverActionScan.PermittedActions.values.forall(_.nonEmpty))
  }

  test("Bounded.take refuses a result larger than its bound") {
    val rdd = SparkFixture.spark.sparkContext.parallelize(1 to 50, 2)
    Bounded.reset()
    val error = intercept[DriverBoundExceeded](Bounded.take(rdd, 10, "fifty integers"))
    assertEquals(error.cap, 10)
    assert(error.getMessage.contains("fifty integers"))
    assertEquals(Bounded.maxSingleMaterialization, 0L, "nothing is recorded for a refused action")
  }

  test("Bounded.take and Bounded.topK record what they moved") {
    val rdd = SparkFixture.spark.sparkContext.parallelize(1 to 20, 2)
    Bounded.reset()
    assertEquals(Bounded.take(rdd.filter(_ <= 3), 10, "three integers").sorted, Vector(1, 2, 3))
    assertEquals(Bounded.maxSingleMaterialization, 3L)
    assertEquals(Bounded.rowsAtDriver, 3L)
    assertEquals(Bounded.topK(rdd, 4, 10, "four smallest"), Vector(1, 2, 3, 4))
    assertEquals(Bounded.maxSingleMaterialization, 4L)
    assertEquals(Bounded.rowsAtDriver, 7L)
    assertEquals(Bounded.driverActions, 2L)
    intercept[DriverBoundExceeded](Bounded.topK(rdd, 11, 10, "too many"))
    Bounded.reset()
    assertEquals(Bounded.rowsAtDriver, 0L)
  }

  test("Bounded.count and Bounded.foldScalar move a scalar, never a row") {
    val rdd = SparkFixture.spark.sparkContext.parallelize(1 to 1000, 4)
    Bounded.reset()
    assertEquals(Bounded.count(rdd), 1000L)
    assertEquals(Bounded.foldScalar(rdd, 0)(_ + _), 500500)
    assertEquals(Bounded.foldScalar(rdd.map(_.toLong), 0L)(math.max), 1000L)
    assertEquals(
      Bounded.foldScalar(rdd.map(i => (1L, i.toDouble)), (0L, 0.0)) { (a, b) =>
        (a._1 + b._1, a._2 + b._2)
      },
      (1000L, 500500.0)
    )
    assertEquals(Bounded.rowsAtDriver, 0L)
    assertEquals(Bounded.driverActions, 0L)
  }
}

package scholarchain.spark.algorithms

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel

/**
 * Sampled-source, depth-bounded betweenness centrality (a Brandes accumulation over a bounded set
 * of source vertices).
 *
 * Method: for each sampled source `s`, a level-synchronous BFS computes the distance and the number
 * of shortest paths `sigma` for every reached vertex. The levels are then walked backwards and the
 * dependency `delta` is accumulated exactly as in Brandes' algorithm:
 * `delta[w] += sigma[w]/sigma[v] * (1 + delta[v])` for every `w` one level above `v`. Every source
 * is expanded in the same iteration, so the cost is O(rounds) Spark stages rather than O(sources)
 * BFS runs.
 *
 * `rawDependency` is the sum of dependencies over the sampled sources. `estimate` rescales it to
 * the whole vertex set and halves it, because an undirected graph counts every unordered pair
 * twice: `estimate = raw * (n / k) / 2`. With `k = n` sampled sources and a depth bound at least
 * the graph diameter, `estimate` is the exact betweenness centrality of the graph.
 *
 * Stated limitations (written with every bridge output):
 *   - it is an estimate from `k` sampled sources, so a researcher whose brokerage lies on paths
 *     between unsampled sources is undercounted; the sample size and seed are recorded;
 *   - the depth bound truncates shortest paths longer than `maxDepth`, which systematically
 *     undercounts brokers on long chains; the bound and whether truncation occurred are recorded;
 *   - it ignores edge weights (joint publication counts): distances are hop counts, which is the
 *     standard definition of betweenness on an unweighted collaboration graph;
 *   - values from different runs are comparable only when the sample size, the seed, the depth
 *     bound and the graph window are identical.
 */
object Betweenness {
  val Algorithm = "sampled-brandes-v1"

  final case class Result(
      scores: RDD[(Long, Double)],
      sampledSources: Int,
      maxDepth: Int,
      rounds: Int,
      truncated: Boolean
  )

  def compute(
      graph: GraphIndex,
      sources: Set[Long],
      maxDepth: Int,
      checkpointInterval: Int
  ): Result = {
    val part = graph.partitioner
    val sc = graph.vertices.sparkContext
    if (sources.isEmpty || graph.numVertices == 0L)
      Result(sc.emptyRDD[(Long, Double)], 0, maxDepth, 0, truncated = false)
    else {
      val broadcastSources = sc.broadcast(sources)
      // ---- forward phase: distances and shortest-path counts, one level at a time -------------
      // Level state is keyed by vertex, holding (source, sigma), so it joins the co-partitioned
      // adjacency list without reshuffling the graph.
      var level: RDD[(Long, (Long, Long))] = graph.vertices
        .flatMap { case (vid, _) =>
          if (broadcastSources.value.contains(vid)) Some((vid, (vid, 1L))) else None
        }
        .partitionBy(part)
      level = Iterate.step(level, 0, checkpointInterval)
      var reached: RDD[(Long, Long)] = level
        .map { case (vid, (source, _)) => (vid, source) }
        .partitionBy(part)
      reached = Iterate.step(reached, 0, checkpointInterval)
      // Annotated, so the per-level states a driver action could reach are visible as RDDs to
      // the reader and to the no-driver-collection scan (`DriverActionScan`, rule 1).
      val levels: scala.collection.mutable.ArrayBuffer[RDD[(Long, (Long, Long))]] =
        scala.collection.mutable.ArrayBuffer.empty
      levels += level
      var round = 0
      var size = level.count()
      while (size > 0L && round < maxDepth) {
        round += 1
        val candidates = level
          .join(graph.adjacency, part)
          .map { case (_, ((source, sigma), (to, _))) => ((to, source), sigma) }
          .reduceByKey(_ + _)
          .map { case ((to, source), sigma) => (to, (source, sigma)) }
          .partitionBy(part)
        val next = candidates
          .cogroup(reached, part)
          .flatMap { case (vid, (incoming, already)) =>
            val seen = already.toSet
            incoming.iterator.filterNot { case (source, _) => seen.contains(source) }.map(x =>
              (vid, x)
            )
          }
          .partitionBy(part)
        val nextLevel = Iterate.step(next, round, checkpointInterval)
        size = nextLevel.count()
        if (size > 0L) {
          levels += nextLevel
          val nextReached = Iterate.step(
            reached
              .union(nextLevel.map { case (vid, (source, _)) => (vid, source) }.partitionBy(part))
              .partitionBy(part),
            round,
            checkpointInterval
          )
          Iterate.force(nextReached)
          Iterate.release(reached)
          reached = nextReached
        }
        level = nextLevel
      }
      // ---- backward phase: Brandes dependency accumulation ------------------------------------
      val contributions: scala.collection.mutable.ArrayBuffer[RDD[(Long, Double)]] =
        scala.collection.mutable.ArrayBuffer.empty
      // delta keyed by (vertex, source) for the level currently being consumed.
      var delta: RDD[((Long, Long), Double)] = sc.emptyRDD[((Long, Long), Double)]
      var i = levels.size - 1
      while (i >= 1) {
        val deeper: RDD[(Long, (Long, Long))] = levels(i)
        val shallower: RDD[(Long, (Long, Long))] = levels(i - 1)
        val deeperKeyed = deeper
          .map { case (vid, (source, sigma)) => ((vid, source), sigma) }
          .partitionBy(part)
        val withDelta = deeperKeyed
          .leftOuterJoin(delta.partitionBy(part), part)
          .map { case ((vid, source), (sigma, d)) => (vid, (source, sigma, d.getOrElse(0.0))) }
          .partitionBy(part)
        val messages = withDelta
          .join(graph.adjacency, part)
          .map { case (_, ((source, sigma, d), (to, _))) => ((to, source), (sigma, d)) }
        val shallowerKeyed = shallower
          .map { case (vid, (source, sigma)) => ((vid, source), sigma) }
          .partitionBy(part)
        val nextDelta = messages
          .join(shallowerKeyed)
          .map { case ((vid, source), ((sigmaDeeper, deltaDeeper), sigmaShallower)) =>
            (
              (vid, source),
              sigmaShallower.toDouble / sigmaDeeper.toDouble * (1.0 + deltaDeeper)
            )
          }
          .reduceByKey(_ + _)
          .persist(StorageLevel.MEMORY_AND_DISK)
        Iterate.force(nextDelta)
        // Brandes: every vertex other than the source accumulates its final dependency.
        contributions += nextDelta.flatMap { case ((vid, source), d) =>
          if (vid == source) None else Some((vid, d))
        }
        delta = nextDelta
        i -= 1
      }
      val scores = (
        if (contributions.isEmpty) sc.emptyRDD[(Long, Double)]
        else sc.union(contributions.toVector)
      )
        .reduceByKey(part, _ + _)
        .persist(StorageLevel.MEMORY_AND_DISK)
      Iterate.force(scores)
      // The per-level states and dependencies are only needed until the scores are materialized.
      levels.foreach(Iterate.release)
      Iterate.release(reached)
      Result(scores, sources.size, maxDepth, round, size > 0L)
    }
  }

  /** Rescales a sampled raw dependency sum to an estimate of undirected betweenness centrality. */
  def estimate(raw: Double, numVertices: Long, sampledSources: Int): Double =
    if (sampledSources <= 0) 0.0
    else raw * (numVertices.toDouble / sampledSources.toDouble) / 2.0
}

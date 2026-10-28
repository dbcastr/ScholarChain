package scholarchain.spark.algorithms

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner

/**
 * One reached (source, vertex) state of the bounded multi-source BFS: the hop distance and the
 * predecessor on one shortest path back to the source (`-1` at the source itself).
 */
final case class BfsState(source: Long, vertex: Long, distance: Int, predecessor: Long)

/** One materialized shortest path between two researcher vertices. */
final case class VertexPath(source: Long, target: Long, distance: Int, vertices: Vector[Long])

/**
 * Bounded shortest paths and the sampled distance estimate.
 *
 * Shortest paths are computed by a level-synchronous multi-source BFS: the state is keyed by
 * (source, vertex), every round expands the current frontier along the adjacency list, and a vertex
 * keeps the first distance at which it is reached (BFS on an unweighted graph, so the first
 * distance is the shortest). The predecessor kept for a vertex is the smallest predecessor index at
 * distance - 1, which makes the materialized path a deterministic function of the graph.
 *
 * Bounds, and what they mean for an answer:
 *   - `maxDepth` bounds the number of rounds. A pair not reached within `maxDepth` hops is reported
 *     as `BEYOND_DEPTH_BOUND`, which is not the same statement as "not connected": connectivity is
 *     answered by the component table, which is exact.
 *   - the sources are a bounded set chosen by the caller, so the work is O(|sources| x edges) and
 *     never O(V^2). All-pairs shortest paths are never computed and the graph is never collected on
 *     the driver.
 *
 * Distance estimate: with roots sampled per component and a fixed seed, the reached (root, vertex)
 * distances give an unbiased estimate of the mean distance from a uniformly random root, and the
 * `q`-quantile of those distances is the effective diameter. Both are estimates from a sample of
 * roots, truncated at `maxDepth`; the seed, the truncation, the reached pair count and the number
 * of roots that were *actually* sampled in that component (see [[BoundedPaths.rootCounts]], which
 * is what [[BoundedPaths.sampleRoots]] produced, not what the configuration asked for) are written
 * with every estimate, so the sampling bias is computable from the row alone.
 */
object BoundedPaths {
  val Algorithm = "bounded-multi-source-bfs-v1"

  final case class Result(states: RDD[BfsState], rounds: Int, truncated: Boolean)

  /**
   * Multi-source BFS from `sources` (a bounded, broadcast set of vertex indices).
   *
   * @param maxDepth
   *   hop bound; `truncated` is true when the frontier was still non-empty at the bound.
   */
  def bfs(
      graph: GraphIndex,
      sources: Set[Long],
      maxDepth: Int,
      checkpointInterval: Int
  ): Result = {
    val part = graph.partitioner
    val sc = graph.vertices.sparkContext
    if (sources.isEmpty)
      Result(sc.emptyRDD[BfsState], 0, truncated = false)
    else {
      val broadcastSources = sc.broadcast(sources)
      // State keyed by vertex so it joins the adjacency list without reshuffling it.
      var visited: RDD[(Long, (Long, Int, Long))] = graph.vertices
        .flatMap { case (vid, _) =>
          if (broadcastSources.value.contains(vid)) Some((vid, (vid, 0, -1L))) else None
        }
        .partitionBy(part)
      visited = Iterate.step(visited, 0, checkpointInterval)
      var frontier: RDD[(Long, (Long, Int, Long))] = visited
      var round = 0
      var frontierSize = frontier.count()
      while (frontierSize > 0L && round < maxDepth) {
        round += 1
        val depth = round
        // One shuffle per round: the frontier joins the co-partitioned adjacency list without a
        // shuffle, and the cogroup that filters already-reached (vertex, source) pairs and picks
        // the smallest predecessor is the only exchange.
        val messages = frontier
          .join(graph.adjacency, part)
          .map { case (from, ((source, _, _), (to, _))) => (to, (source, depth, from)) }
        val newStates = messages
          .cogroup(visited, part)
          .flatMap { case (vid, (incoming, existing)) =>
            val reached = existing.map(_._1).toSet
            incoming.iterator
              .filterNot { case (source, _, _) => reached.contains(source) }
              .toVector
              .groupBy(_._1)
              .toVector
              .sortBy(_._1)
              .map { case (_, candidates) => (vid, candidates.minBy(c => (c._2, c._3))) }
          }
        val nextFrontier = Iterate.step(newStates.partitionBy(part), round, checkpointInterval)
        frontierSize = nextFrontier.count()
        val nextVisited =
          Iterate.step(visited.union(nextFrontier).partitionBy(part), round, checkpointInterval)
        Iterate.force(nextVisited)
        Iterate.release(frontier)
        if (frontier ne visited) Iterate.release(visited)
        visited = nextVisited
        frontier = nextFrontier
      }
      Result(
        visited.map { case (vid, (source, distance, predecessor)) =>
          BfsState(source, vid, distance, predecessor)
        },
        round,
        frontierSize > 0L
      )
    }
  }

  /**
   * Reconstructs one shortest path per requested (source, target) pair by walking the BFS
   * predecessors backwards. The walk is bounded by `maxDepth` joins of a bounded in-progress RDD
   * (at most one row per pair) against the state, so nothing graph-scale moves.
   */
  def reconstruct(
      states: RDD[BfsState],
      pairs: Set[(Long, Long)],
      maxDepth: Int,
      partitions: Int
  ): RDD[VertexPath] = {
    val part = new HashPartitioner(partitions)
    val sc = states.sparkContext
    if (pairs.isEmpty) sc.emptyRDD[VertexPath]
    else {
      val keyed: RDD[((Long, Long), (Int, Long))] = states
        .map(s => ((s.source, s.vertex), (s.distance, s.predecessor)))
        .partitionBy(part)
        .persist(StorageLevel.MEMORY_AND_DISK)
      val wanted = sc.broadcast(pairs)
      // (source, head) -> (target, distance, path from head to target)
      var inProgress: RDD[((Long, Long), (Long, Int, Vector[Long]))] = keyed
        .flatMap { case ((source, vertex), (distance, _)) =>
          if (wanted.value.contains((source, vertex)))
            Some(((source, vertex), (vertex, distance, Vector(vertex))))
          else None
        }
        .partitionBy(part)
      val done = Vector.newBuilder[RDD[VertexPath]]
      var step = 0
      var remaining = inProgress.count()
      while (remaining > 0L && step <= maxDepth + 1) {
        step += 1
        val joined = inProgress
          .join(keyed, part)
          .map { case ((source, head), ((target, distance, path), (_, predecessor))) =>
            (source, head, target, distance, path, predecessor)
          }
        val finished = joined.flatMap {
          case (source, _, target, distance, path, predecessor) =>
            if (predecessor < 0L) Some(VertexPath(source, target, distance, path)) else None
        }
        done += finished
        val continuing = joined
          .flatMap { case (source, _, target, distance, path, predecessor) =>
            if (predecessor < 0L) None
            else Some(((source, predecessor), (target, distance, predecessor +: path)))
          }
          .partitionBy(part)
        val next = Iterate.step(continuing, step, 0)
        remaining = next.count()
        Iterate.release(inProgress)
        inProgress = next
      }
      sc.union(done.result())
    }
  }

  /**
   * Deterministic root sample: up to `perComponent` vertices of each selected component, chosen by
   * the smallest value of a seeded hash of the vertex index. Memory per component is bounded by
   * `perComponent`, so nothing is grouped without a bound.
   */
  def sampleRoots(
      labels: RDD[(Long, Long)],
      selectedComponents: Set[Long],
      perComponent: Int,
      seed: Long,
      partitions: Int
  ): RDD[(Long, Long)] = {
    val part = new HashPartitioner(partitions)
    labels
      .flatMap { case (vid, component) =>
        if (selectedComponents.contains(component))
          Some((component, Vector((hash(vid, seed), vid))))
        else None
      }
      .reduceByKey(
        part,
        (a, b) => (a ++ b).sortBy(x => (x._1, x._2)).take(perComponent)
      )
      .flatMap { case (component, roots) => roots.map { case (_, vid) => (component, vid) } }
  }

  /**
   * The number of roots the sample actually produced per component.
   *
   * [[BoundedPaths.sampleRoots]] keeps at most `perComponent` roots, so a component smaller than
   * `perComponent` yields fewer: a component of 5 researchers can never have 8 roots. This count,
   * not the configured bound, is the sample size of that component's estimate.
   */
  def rootCounts(roots: RDD[(Long, Long)], partitions: Int): RDD[(Long, Int)] =
    roots
      .map { case (component, _) => (component, 1) }
      .reduceByKey(new HashPartitioner(partitions), _ + _)

  /** A seeded 64-bit mix of a vertex index; the sample is reproducible from the seed alone. */
  def hash(vid: Long, seed: Long): Long = {
    var x = vid * 0x9e3779b97f4a7c15L + seed
    x ^= x >>> 30
    x *= 0xbf58476d1ce4e5b9L
    x ^= x >>> 27
    x *= 0x94d049bb133111ebL
    x ^= x >>> 31
    x
  }
}

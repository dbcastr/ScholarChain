package scholarchain.spark.algorithms

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner

/**
 * One undirected weighted edge between two stable IDs. The index below is generic over the ID
 * space: the coauthorship analytics index researchers, and the work-identity job indexes works.
 */
final case class UndirectedEdge(researcherA: String, researcherB: String, weight: Long)

/**
 * A researcher graph prepared for iterative distributed algorithms.
 *
 * Why an integer index: every iterative algorithm shuffles its vertex state once per iteration. A
 * researcher ID is a 20 to 80 byte string, a `Long` is 8 bytes, so indexing the vertices cuts the
 * shuffled bytes of components, label propagation, k-core, BFS, and betweenness by roughly an order
 * of magnitude.
 *
 * The index is `zipWithIndex` over the sorted distinct vertices, so vertex 0 is the smallest
 * researcher ID and the dictionary does not depend on the partition count. That matters beyond
 * tidiness: label propagation and min-label components start from the vertex index, so a dictionary
 * that depended on partitioning would make their output depend on it too. The dictionary is joined
 * back only at the end of the analytics, so no stage ever needs it on the driver.
 *
 * Partitioning: `vertices`, `adjacency`, and every vertex state RDD in this package use the same
 * [[HashPartitioner]], so the per-iteration `join` of state against adjacency does not reshuffle
 * the adjacency list; only the message aggregation (`reduceByKey`) shuffles. `adjacency` holds both
 * directions of every undirected edge exactly once (`(a,b)` and `(b,a)`).
 */
final case class GraphIndex(
    vertexIndex: RDD[(String, Long)],
    vertexById: RDD[(Long, String)],
    vertices: RDD[(Long, Unit)],
    adjacency: RDD[(Long, (Long, Long))],
    numVertices: Long,
    numEdges: Long,
    partitions: Int
) {
  def partitioner: HashPartitioner = new HashPartitioner(partitions)

  /** Weighted degree and distinct degree per vertex, in one shuffle. */
  def degrees: RDD[(Long, (Long, Long))] =
    adjacency
      .map { case (from, (_, weight)) => (from, (1L, weight)) }
      .reduceByKey(partitioner, (a, b) => (a._1 + b._1, a._2 + b._2))

  def unpersist(): Unit = {
    val _ = vertexIndex.unpersist(false)
    val _ = vertexById.unpersist(false)
    val _ = vertices.unpersist(false)
    val _ = adjacency.unpersist(false)
  }
}

object GraphIndex {

  /**
   * Builds the index from the researcher vertices (including isolated researchers, which must keep
   * their own singleton component) and the canonical undirected edges.
   */
  def build(
      researcherIds: RDD[String],
      edges: RDD[UndirectedEdge],
      partitions: Int
  ): GraphIndex = {
    val part = new HashPartitioner(partitions)
    val allVertices = researcherIds
      .union(edges.flatMap(e => Vector(e.researcherA, e.researcherB)))
      .map(id => (id, ()))
      .reduceByKey(part, (_, _) => ())
      .keys
      .sortBy(identity, ascending = true, numPartitions = partitions)
    val index = allVertices
      .zipWithIndex()
      .partitionBy(part)
      .persist(StorageLevel.MEMORY_AND_DISK)
    val byId = index
      .map { case (id, vid) => (vid, id) }
      .partitionBy(part)
      .persist(StorageLevel.MEMORY_AND_DISK)
    val vertices = index
      .map { case (_, vid) => (vid, ()) }
      .partitionBy(part)
      .persist(StorageLevel.MEMORY_AND_DISK)
    val indexed = edges
      .map(e => (e.researcherA, (e.researcherB, e.weight)))
      .join(index, part)
      .map { case (_, ((b, weight), vidA)) => (b, (vidA, weight)) }
      .join(index, part)
      .map { case (_, ((vidA, weight), vidB)) => (vidA, vidB, weight) }
    val adjacency = indexed
      .flatMap { case (a, b, weight) => Vector((a, (b, weight)), (b, (a, weight))) }
      .partitionBy(part)
      .persist(StorageLevel.MEMORY_AND_DISK)
    GraphIndex(
      index,
      byId,
      vertices,
      adjacency,
      vertices.count(),
      adjacency.count() / 2L,
      partitions
    )
  }
}

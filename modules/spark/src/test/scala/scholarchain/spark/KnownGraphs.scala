package scholarchain.spark

import scholarchain.spark.algorithms.{GraphIndex, UndirectedEdge}

/**
 * Hand-checkable graphs. Every expected value asserted against these fixtures is derived on paper
 * in the comment next to the graph, not from a previous run of the code.
 */
object KnownGraphs {

  /** Builds an index from `(a, b, weight)` edges plus any isolated vertices. */
  def index(
      edges: Vector[(String, String, Long)],
      isolated: Vector[String] = Vector.empty,
      partitions: Int = 2
  ): GraphIndex = {
    val sc = SparkFixture.spark.sparkContext
    GraphIndex.build(
      sc.parallelize(isolated ++ edges.flatMap(e => Vector(e._1, e._2)), partitions),
      sc.parallelize(edges.map { case (a, b, w) => UndirectedEdge(a, b, w) }, partitions),
      partitions
    )
  }

  /**
   * {{{
   *   a - b - c - d          a path of four vertices
   * }}}
   * Coreness: every vertex 1 (no vertex is in a 2-core). Betweenness (undirected, exact): a 0, b 2
   * (pairs a-c, a-d), c 2 (pairs a-d, b-d), d 0. Components: one, size 4. Distance a..d: 3 hops.
   */
  val Path4: Vector[(String, String, Long)] =
    Vector(("a", "b", 1L), ("b", "c", 1L), ("c", "d", 1L))

  /**
   * {{{
   *   x
   *    \
   *     c - z                 a star with centre c
   *    /
   *   y
   * }}}
   * Coreness: all 1. Betweenness (exact): c 3 (pairs x-y, x-z, y-z), leaves 0.
   */
  val Star4: Vector[(String, String, Long)] =
    Vector(("c", "x", 1L), ("c", "y", 1L), ("c", "z", 1L))

  /**
   * {{{
   *   p - q
   *   | \ |                   K4 on p, q, r, s
   *   s - r
   * }}}
   * Every vertex has degree 3 and the whole graph is a 3-core: coreness 3 everywhere. Betweenness:
   * 0 everywhere (every pair is adjacent).
   */
  val Complete4: Vector[(String, String, Long)] = Vector(
    ("p", "q", 1L),
    ("p", "r", 1L),
    ("p", "s", 1L),
    ("q", "r", 1L),
    ("q", "s", 1L),
    ("r", "s", 1L)
  )

  /**
   * {{{
   *   t1 - t2
   *     \  |                  a triangle with a pendant vertex
   *      t3 - w
   * }}}
   * Coreness: t1, t2, t3 are 2 (the triangle is a 2-core); w is 1.
   */
  val TrianglePendant: Vector[(String, String, Long)] = Vector(
    ("t1", "t2", 1L),
    ("t2", "t3", 1L),
    ("t1", "t3", 1L),
    ("t3", "w", 1L)
  )

  /**
   * {{{
   *   c2 - c3
   *    \   /                  a triangle with a two-vertex tail on c1
   *     c1 - v - w
   * }}}
   * Edges: the triangle `c1-c2`, `c2-c3`, `c1-c3`, plus `c1-v` and `v-w`.
   *
   * Coreness, by peeling: `w` has degree 1 and leaves, which drops `v` to degree 1, so `v` leaves
   * too; the remaining triangle has minimum degree 2. Hence `c1 = c2 = c3 = 2`, `v = 1`, `w = 1`.
   *
   * This graph exists to discriminate: it is the smallest fixture here in which a vertex (`v`) has
   * two neighbours with *unequal* coreness estimates (`c1` at 3 then 2, `w` at 1). Feeding every
   * edge twice and counting the duplicates in the h-index histogram converges to `v = 2`: round 1
   * `v` sees `{3->2, 1->2}` (h-index 2, capped by its own 2), round 2 it sees `{2->2, 1->2}`
   * (h-index 2 again, because two neighbours report at least 2), and 2 is wrong. Deduplicating
   * first, `v` sees `{2->1, 1->1}`, whose h-index is 1. Graphs whose duplicated neighbours all
   * report the same estimate (`TrianglePendant`, `Path4`, `Complete4`) cannot tell the two
   * implementations apart, because doubling a histogram whose keys are equal doubles `seen` for
   * every key at once and `min(value, seen)` is still pinned by `value`.
   */
  val TriangleTail: Vector[(String, String, Long)] = Vector(
    ("c1", "c2", 1L),
    ("c2", "c3", 1L),
    ("c1", "c3", 1L),
    ("c1", "v", 1L),
    ("v", "w", 1L)
  )

  /**
   * Two disjoint triangles, so the components and the communities must both be exactly the two
   * triangles: components 2 of size 3, communities 2 of size 3, no cross-community edge.
   */
  val TwoTriangles: Vector[(String, String, Long)] = Vector(
    ("a1", "a2", 1L),
    ("a2", "a3", 1L),
    ("a1", "a3", 1L),
    ("b1", "b2", 1L),
    ("b2", "b3", 1L),
    ("b1", "b3", 1L)
  )

  /**
   * Two triangles joined by one edge (`a3 - b1`).
   *
   * Label propagation (weights all 1, ties broken by the smallest label) converges in four rounds
   * to exactly the two triangles, so:
   *   - communities: 2, each of size 3;
   *   - cross-community edges: 1 (the joining edge);
   *   - cross-community degree: `a3` and `b1` each touch 1 other community with 1 crossing edge,
   *     every other vertex touches 0.
   * Coreness: all six vertices are 2 (both triangles are 2-cores; the joining edge adds nothing).
   */
  val BridgedTriangles: Vector[(String, String, Long)] = Vector(
    ("a1", "a2", 1L),
    ("a2", "a3", 1L),
    ("a1", "a3", 1L),
    ("b1", "b2", 1L),
    ("b2", "b3", 1L),
    ("b1", "b3", 1L),
    ("a3", "b1", 1L)
  )

  /**
   * A single edge. Synchronous label propagation swaps the two labels every round and never
   * converges, which is the documented oscillation limitation of the method.
   */
  val SingleEdge: Vector[(String, String, Long)] = Vector(("u", "v", 1L))

  /**
   * The collaboration fixture used by the pipeline tests, as a graph: two triangles joined through
   * a broker `d`, plus an isolated researcher `h`.
   *
   * {{{
   *   a - b          e - f
   *    \ /            \ /
   *     c ---- d ----- g'      (c - d - e is the broker chain)
   *   h (isolated)
   * }}}
   * Edge weights are joint publication counts: a-b 3, every other edge 1. Components:
   * {a,b,c,d,e,f,g} size 7 and {h} size 1, so 2 components and the largest holds 7/8 of the
   * researchers. Coreness: a..g are 2 (the seven-vertex subgraph has minimum degree 2), h 0.
   * Shortest path a..g: 4 hops (a-c-d-e-g).
   */
  val Collaboration: Vector[(String, String, Long)] = Vector(
    ("a", "b", 3L),
    ("a", "c", 1L),
    ("b", "c", 1L),
    ("c", "d", 1L),
    ("d", "e", 1L),
    ("e", "f", 1L),
    ("e", "g", 1L),
    ("f", "g", 1L)
  )

  val CollaborationIsolated: Vector[String] = Vector("h")
}

package scholarchain.spark.algorithms

import scholarchain.spark.{KnownGraphs, SparkFixture}
import scholarchain.spark.analytics.{Bridges, Paths}

/**
 * Known-graph tests of the four iterative algorithms and the bounded BFS. Every expected value is
 * the hand-derived one documented in [[KnownGraphs]].
 */
class AlgorithmSuite extends munit.FunSuite {
  private val interval = 2

  private def byId(graph: GraphIndex, labels: org.apache.spark.rdd.RDD[(Long, Long)]) =
    labels
      .join(graph.vertexById, graph.partitioner)
      .map { case (_, (label, id)) => (id, label) }
      .collect()
      .toMap

  // ---- connected components ------------------------------------------------------------------

  test("connected components: two disjoint triangles are two components of size three") {
    val graph = KnownGraphs.index(KnownGraphs.TwoTriangles)
    val result = ConnectedComponents.compute(graph, 20, interval)
    val labels = byId(graph, result.labels)
    assertEquals(labels.size, 6)
    assertEquals(labels.values.toSet.size, 2)
    assertEquals(labels("a1"), labels("a2"))
    assertEquals(labels("a1"), labels("a3"))
    assertEquals(labels("b1"), labels("b2"))
    assert(labels("a1") != labels("b1"))
    val sizes = ConnectedComponents.sizes(result.labels, 2).collect().map(_._2).sorted
    assertEquals(sizes.toVector, Vector(3L, 3L))
    assert(result.convergence.converged)
  }

  test("connected components: the collaboration fixture is one component of 7 plus a singleton") {
    val graph =
      KnownGraphs.index(KnownGraphs.Collaboration, KnownGraphs.CollaborationIsolated)
    val result = ConnectedComponents.compute(graph, 20, interval)
    val labels = byId(graph, result.labels)
    assertEquals(graph.numVertices, 8L)
    assertEquals(graph.numEdges, 8L)
    assertEquals(labels.values.toSet.size, 2)
    assertEquals(
      Vector("a", "b", "c", "d", "e", "f", "g").map(labels).distinct.size,
      1
    )
    assert(labels("h") != labels("a"))
    val sizes = ConnectedComponents.sizes(result.labels, 2).collect().map(_._2).sorted
    assertEquals(sizes.toVector, Vector(1L, 7L))
  }

  // ---- label propagation ---------------------------------------------------------------------

  test("label propagation: disjoint triangles give exactly two communities") {
    val graph = KnownGraphs.index(KnownGraphs.TwoTriangles)
    val result = LabelPropagation.compute(graph, 10, interval, preferCurrentLabel = true)
    val labels = byId(graph, result.labels)
    assertEquals(labels.values.toSet.size, 2)
    assertEquals(labels("a1"), labels("a3"))
    assertEquals(labels("b1"), labels("b3"))
    assert(labels("a1") != labels("b1"))
    assert(result.convergence.converged)
  }

  test("label propagation: two triangles joined by one edge stay two communities") {
    val graph = KnownGraphs.index(KnownGraphs.BridgedTriangles)
    val result = LabelPropagation.compute(graph, 10, interval, preferCurrentLabel = true)
    val labels = byId(graph, result.labels)
    assertEquals(labels.values.toSet.size, 2)
    assertEquals(Vector("a1", "a2", "a3").map(labels).distinct.size, 1)
    assertEquals(Vector("b1", "b2", "b3").map(labels).distinct.size, 1)
    assert(labels("a3") != labels("b1"))
    assert(result.convergence.converged)
    assert(result.convergence.iterations <= 10)
    // The plain smallest-label rule reaches the same two communities on this graph.
    val plain = LabelPropagation.compute(graph, 10, interval, preferCurrentLabel = false)
    val plainLabels = byId(graph, plain.labels)
    assertEquals(plainLabels.values.toSet.size, 2)
    assertEquals(Vector("a1", "a2", "a3").map(plainLabels).distinct.size, 1)
  }

  test("label propagation: a single edge oscillates and is reported as not converged") {
    val graph = KnownGraphs.index(KnownGraphs.SingleEdge)
    Vector(true, false).foreach { preferCurrent =>
      val result = LabelPropagation.compute(graph, 5, interval, preferCurrent)
      assertEquals(result.convergence.iterations, 5)
      assert(
        !result.convergence.converged,
        s"the documented oscillation must be reported (preferCurrentLabel=$preferCurrent)"
      )
    }
  }

  test("label propagation is a deterministic function of the graph and the tie-break rule") {
    val graph = KnownGraphs.index(KnownGraphs.Collaboration, KnownGraphs.CollaborationIsolated)
    Vector(true, false).foreach { preferCurrent =>
      val first = byId(graph, LabelPropagation.compute(graph, 10, interval, preferCurrent).labels)
      val second = byId(graph, LabelPropagation.compute(graph, 10, interval, preferCurrent).labels)
      assertEquals(first, second, s"preferCurrentLabel=$preferCurrent must be reproducible")
      assertEquals(first.size, 8)
      // The isolated researcher is always a community of one.
      assertEquals(first.count { case (_, label) => label == first("h") }, 1)
    }
  }

  // ---- k-core ---------------------------------------------------------------------------------

  test("k-core h-index: the 4-clique has coreness 3 everywhere") {
    val graph = KnownGraphs.index(KnownGraphs.Complete4)
    val result = KCore.compute(graph, 20, interval)
    val coreness = result.coreness
      .join(graph.vertexById, graph.partitioner)
      .map { case (_, (k, id)) => (id, k) }
      .collect()
      .toMap
    assertEquals(coreness, Map("p" -> 3, "q" -> 3, "r" -> 3, "s" -> 3))
    assert(result.convergence.converged)
  }

  test("k-core h-index: a path has coreness 1 and a triangle with a pendant 2 and 1") {
    val path = KnownGraphs.index(KnownGraphs.Path4)
    val pathCoreness = KCore
      .compute(path, 20, interval)
      .coreness
      .join(path.vertexById, path.partitioner)
      .map { case (_, (k, id)) => (id, k) }
      .collect()
      .toMap
    assertEquals(pathCoreness, Map("a" -> 1, "b" -> 1, "c" -> 1, "d" -> 1))

    val pendant = KnownGraphs.index(KnownGraphs.TrianglePendant)
    val pendantCoreness = KCore
      .compute(pendant, 20, interval)
      .coreness
      .join(pendant.vertexById, pendant.partitioner)
      .map { case (_, (k, id)) => (id, k) }
      .collect()
      .toMap
    assertEquals(pendantCoreness, Map("t1" -> 2, "t2" -> 2, "t3" -> 2, "w" -> 1))
  }

  test("k-core h-index: an isolated researcher has coreness 0 and the broker chain 2") {
    val graph =
      KnownGraphs.index(KnownGraphs.Collaboration, KnownGraphs.CollaborationIsolated)
    val coreness = KCore
      .compute(graph, 20, interval)
      .coreness
      .join(graph.vertexById, graph.partitioner)
      .map { case (_, (k, id)) => (id, k) }
      .collect()
      .toMap
    assertEquals(coreness("h"), 0)
    Vector("a", "b", "c", "d", "e", "f", "g").foreach(id => assertEquals(coreness(id), 2))
  }

  test("k-core h-index: a duplicated undirected pair cannot change coreness") {
    // Coreness is defined on the simple graph. The histogram is built from the deduplicated
    // neighbour list, so feeding every edge twice must give exactly the same decomposition.
    //
    // The fixture is chosen to discriminate, which `TrianglePendant` does not: `v` has two
    // neighbours whose estimates differ, so counting the duplicates in the histogram converges to
    // `v = 2` instead of the true coreness 1 (the derivation is in `KnownGraphs.TriangleTail`).
    val simple = KnownGraphs.index(KnownGraphs.TriangleTail)
    val doubled = KnownGraphs.index(KnownGraphs.TriangleTail ++ KnownGraphs.TriangleTail)
    assertEquals(doubled.numVertices, simple.numVertices)
    assertEquals(
      doubled.adjacency.count(),
      2 * simple.adjacency.count(),
      "the duplicated input really does carry each direction twice"
    )
    def coreness(graph: GraphIndex) = KCore
      .compute(graph, 20, interval)
      .coreness
      .join(graph.vertexById, graph.partitioner)
      .map { case (_, (k, id)) => (id, k) }
      .collect()
      .toMap
    val expected = Map("c1" -> 2, "c2" -> 2, "c3" -> 2, "v" -> 1, "w" -> 1)
    assertEquals(coreness(simple), expected, "the simple graph's hand-peeled coreness")
    assertEquals(
      coreness(doubled),
      expected,
      "a duplicated undirected pair must not raise any coreness; v stays 1, not 2"
    )
  }

  test("k-core h-index helper: the h-index of a neighbour histogram") {
    assertEquals(KCore.hIndex(Map.empty), 0)
    assertEquals(KCore.hIndex(Map(3 -> 3)), 3)
    assertEquals(KCore.hIndex(Map(1 -> 5)), 1)
    assertEquals(KCore.hIndex(Map(5 -> 1, 1 -> 4)), 1)
    assertEquals(KCore.hIndex(Map(2 -> 2, 1 -> 1)), 2)
  }

  // ---- bounded shortest paths ------------------------------------------------------------------

  test("bounded BFS: distances and a reconstructed path on the collaboration fixture") {
    val graph =
      KnownGraphs.index(KnownGraphs.Collaboration, KnownGraphs.CollaborationIsolated)
    val vids = graph.vertexIndex.collect().toMap
    val result = BoundedPaths.bfs(graph, Set(vids("a")), 6, interval)
    val distances = result.states
      .map(s => (s.vertex, s.distance))
      .join(graph.vertexById, graph.partitioner)
      .map { case (_, (d, id)) => (id, d) }
      .collect()
      .toMap
    // a-b and a-c are direct; d is 2 hops (a-c-d); e 3; f and g 4; h is unreachable.
    assertEquals(distances("a"), 0)
    assertEquals(distances("b"), 1)
    assertEquals(distances("c"), 1)
    assertEquals(distances("d"), 2)
    assertEquals(distances("e"), 3)
    assertEquals(distances("f"), 4)
    assertEquals(distances("g"), 4)
    assert(distances.get("h").isEmpty, "the isolated researcher is unreachable")

    val paths = BoundedPaths
      .reconstruct(result.states, Set((vids("a"), vids("g"))), 6, 2)
    val named = Paths.namePaths(paths, graph.vertexById, 2).collect().toVector
    assertEquals(named.size, 1)
    assertEquals(named.head.hops, 4)
    assertEquals(named.head.researcherPath, Vector("a", "c", "d", "e", "g"))
    assertEquals(named.head.sourceResearcherId, "a")
    assertEquals(named.head.targetResearcherId, "g")
  }

  test("bounded BFS: the depth bound truncates instead of reporting a disconnection") {
    val graph =
      KnownGraphs.index(KnownGraphs.Collaboration, KnownGraphs.CollaborationIsolated)
    val vids = graph.vertexIndex.collect().toMap
    val result = BoundedPaths.bfs(graph, Set(vids("a")), 2, interval)
    val reached = result.states
      .map(s => (s.vertex, s.distance))
      .join(graph.vertexById, graph.partitioner)
      .map { case (_, (_, id)) => id }
      .collect()
      .toSet
    assertEquals(reached, Set("a", "b", "c", "d"))
    assert(result.truncated, "the BFS stopped at the depth bound with a non-empty frontier")
    assertEquals(
      BoundedPaths.reconstruct(result.states, Set((vids("a"), vids("g"))), 2, 2).count(),
      0L
    )
  }

  test("sampled roots are reproducible from the seed alone") {
    val graph = KnownGraphs.index(KnownGraphs.Collaboration)
    val labels = ConnectedComponents.compute(graph, 20, interval).labels
    val components = labels.map(_._2).distinct().collect().toSet
    val first = BoundedPaths.sampleRoots(labels, components, 3, 42L, 2).collect().toVector.sorted
    val second = BoundedPaths.sampleRoots(labels, components, 3, 42L, 2).collect().toVector.sorted
    val other = BoundedPaths.sampleRoots(labels, components, 3, 43L, 2).collect().toVector.sorted
    assertEquals(first, second)
    assertEquals(first.size, 3)
    assert(first != other || graph.numVertices <= 3L)
  }

  test("distance statistics: mean distance and effective diameter of a path of four") {
    val graph = KnownGraphs.index(KnownGraphs.Path4)
    val vids = graph.vertexIndex.collect().toMap
    val labels = ConnectedComponents.compute(graph, 20, interval).labels
    val bfs = BoundedPaths.bfs(graph, Set(vids("a")), 6, interval)
    val componentOfA = labels.filter { case (vid, _) => vid == vids("a") }.values.collect().head
    val rootCounts = SparkFixture.spark.sparkContext.parallelize(Vector((componentOfA, 1)), 1)
    val stats = Paths.distanceStats(bfs.states, labels, rootCounts, 0.9, 2).collect().toVector
    assertEquals(stats.size, 1)
    // From a: b at 1, c at 2, d at 3 -> 3 reached pairs, mean 2.0, 0.9-quantile distance 3.
    assertEquals(stats.head.sampledRoots, 1, "one root was drawn, and one is recorded")
    assertEquals(stats.head.reachedPairs, 3L)
    assertEquals(stats.head.meanDistance, 2.0)
    assertEquals(stats.head.effectiveDiameter, 3)
    assertEquals(stats.head.maxObservedDistance, 3)
  }

  test("the recorded sample size is what the sample drew, never the configured bound") {
    // The collaboration graph has a component of 7 researchers and the singleton h. Asking for 8
    // roots per component can therefore draw at most 7 in the first and exactly 1 in the second,
    // and those two numbers, not the configured 8, must be what the statistics record.
    val graph =
      KnownGraphs.index(KnownGraphs.Collaboration, KnownGraphs.CollaborationIsolated)
    val labels = ConnectedComponents.compute(graph, 20, interval).labels
    val components = labels.map(_._2).distinct().collect().toSet
    assertEquals(components.size, 2)
    val roots = BoundedPaths.sampleRoots(labels, components, 8, 7L, 2)
    val counts = BoundedPaths.rootCounts(roots, 2)
    assertEquals(
      counts.collect().map(_._2).sorted.toVector,
      Vector(1, 7),
      "a component of 5 can never yield 8 roots, and neither can one of 7"
    )
    val sources = roots.map(_._2).collect().toSet
    assertEquals(sources.size, 8, "all eight researchers are roots of their own component")
    val bfs = BoundedPaths.bfs(graph, sources, 6, interval)
    val stats = Paths
      .distanceStats(bfs.states, labels, counts, 0.9, 2)
      .collect()
      .toVector
      .sortBy(-_.reachedPairs)
    assertEquals(stats.size, 2, "both sampled components are reported")
    // All 7 x 6 = 42 ordered pairs of the large component are reached; the hand-derived distance
    // histogram is 16 pairs at 1 hop, 10 at 2, 8 at 3 and 8 at 4, so the sum of distances is 92
    // and the 0.9-quantile falls in the last bucket.
    assertEquals(stats.head.sampledRoots, 7)
    assertEquals(stats.head.reachedPairs, 42L)
    assertEquals(stats.head.meanDistance, 92.0 / 42.0)
    assertEquals(stats.head.effectiveDiameter, 4)
    assertEquals(stats.head.maxObservedDistance, 4)
    // The singleton's root reaches nobody, and that is reported rather than omitted.
    assertEquals(stats.last.sampledRoots, 1)
    assertEquals(stats.last.reachedPairs, 0L)
    assertEquals(stats.last.meanDistance, 0.0)
    assertEquals(stats.last.maxObservedDistance, 0)
  }

  // ---- betweenness ------------------------------------------------------------------------------

  test("sampled Brandes with every source is exact on a path of four") {
    val graph = KnownGraphs.index(KnownGraphs.Path4)
    val sources = graph.vertexIndex.values.collect().toSet
    val result = Betweenness.compute(graph, sources, 10, interval)
    val scores = result.scores
      .join(graph.vertexById, graph.partitioner)
      .map { case (_, (raw, id)) =>
        (id, Betweenness.estimate(raw, graph.numVertices, result.sampledSources))
      }
      .collect()
      .toMap
    assertEquals(scores.getOrElse("a", 0.0), 0.0)
    assertEquals(scores("b"), 2.0)
    assertEquals(scores("c"), 2.0)
    assertEquals(scores.getOrElse("d", 0.0), 0.0)
  }

  test("sampled Brandes with every source is exact on a star and on a clique") {
    val star = KnownGraphs.index(KnownGraphs.Star4)
    val starSources = star.vertexIndex.values.collect().toSet
    val starResult = Betweenness.compute(star, starSources, 10, interval)
    val starScores = starResult.scores
      .join(star.vertexById, star.partitioner)
      .map { case (_, (raw, id)) =>
        (id, Betweenness.estimate(raw, star.numVertices, starResult.sampledSources))
      }
      .collect()
      .toMap
    assertEquals(starScores("c"), 3.0)
    Vector("x", "y", "z").foreach(id => assertEquals(starScores.getOrElse(id, 0.0), 0.0))

    val clique = KnownGraphs.index(KnownGraphs.Complete4)
    val cliqueSources = clique.vertexIndex.values.collect().toSet
    val cliqueResult = Betweenness.compute(clique, cliqueSources, 10, interval)
    val cliqueScores = cliqueResult.scores
      .join(clique.vertexById, clique.partitioner)
      .map { case (_, (raw, id)) =>
        (id, Betweenness.estimate(raw, clique.numVertices, cliqueResult.sampledSources))
      }
      .collect()
      .toMap
    Vector("p", "q", "r", "s").foreach(id => assertEquals(cliqueScores.getOrElse(id, 0.0), 0.0))
  }

  // ---- cross-community bridge measure -----------------------------------------------------------

  test("cross-community degree on two triangles joined by one edge") {
    val graph = KnownGraphs.index(KnownGraphs.BridgedTriangles)
    val communities = LabelPropagation.compute(graph, 10, interval, true).labels
    val structure = Bridges.communityStructure(graph, communities, 2)
    val perVertex = structure.perVertex
      .join(graph.vertexById, graph.partitioner)
      .map { case (_, (bridge, id)) => (id, bridge) }
      .collect()
      .toMap
    assertEquals(perVertex("a3").distinctNeighbourCommunities, 1L)
    assertEquals(perVertex("a3").crossCommunityEdges, 1L)
    assertEquals(perVertex("b1").distinctNeighbourCommunities, 1L)
    assertEquals(perVertex("b1").crossCommunityEdges, 1L)
    Vector("a1", "a2", "b2", "b3").foreach(id =>
      assert(perVertex.get(id).isEmpty, s"$id has no edge leaving its community")
    )
    val pairs = structure.communityPairs.collect().toVector
    assertEquals(pairs.size, 1)
    assertEquals(pairs.head._2, (1L, 1L))
    val stats = structure.perCommunityLabel.collect().toMap
    assertEquals(stats.size, 2)
    stats.values.foreach { s =>
      assertEquals(s.internalEdges, 3L)
      assertEquals(s.crossCommunityEdges, 1L)
      assertEquals(s.distinctNeighbourCommunities, 1L)
    }
  }

  test("cross-community degree is zero when the communities are disconnected") {
    val graph = KnownGraphs.index(KnownGraphs.TwoTriangles)
    val communities = LabelPropagation.compute(graph, 10, interval, true).labels
    val structure = Bridges.communityStructure(graph, communities, 2)
    assertEquals(structure.perVertex.count(), 0L)
    assertEquals(structure.communityPairs.count(), 0L)
    val stats = structure.perCommunityLabel.collect().toMap
    assertEquals(stats.size, 2)
    stats.values.foreach { s =>
      assertEquals(s.internalEdges, 3L)
      assertEquals(s.crossCommunityEdges, 0L)
      assertEquals(s.distinctNeighbourCommunities, 0L)
    }
  }
}

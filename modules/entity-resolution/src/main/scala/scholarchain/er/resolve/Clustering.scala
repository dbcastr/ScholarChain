package scholarchain.er.resolve

import scholarchain.core.ids.IdOrdering

/**
 * Researcher clustering with cannot-link constraints (over-merge control).
 *
 *   1. Mentions that carry the same validated ORCID are seeded into one cluster (ORCID is the
 *      authoritative researcher identifier), unless the ORCID is contested (`OrcidGroupGuard`): a
 *      contested group is not seeded, and the resolver cannot-links all of its pairs.
 *   2. Every REJECTED or CONFLICT pair is a cannot-link constraint, and two clusters that carry
 *      different ORCIDs can never merge.
 *   3. Accepted links are applied in a deterministic order (evidence tier, then confidence
 *      descending, then candidate ID). A link whose merge would violate a constraint is not applied
 *      and is reported as a transitive conflict: accepted pairwise evidence never silently
 *      overrides a rejection or an authoritative identifier.
 */
final class Clustering(mentionIds: Vector[String], orcidOf: String => Option[String]) {
  private val ids: Vector[String] = mentionIds.distinct.sorted(IdOrdering)
  private val index: Map[String, Int] = ids.zipWithIndex.toMap
  private val parent: Array[Int] = Array.tabulate(ids.size)(identity)
  private val members = scala.collection.mutable.Map.empty[Int, Set[Int]]
  private val orcids = scala.collection.mutable.Map.empty[Int, Set[String]]
  private val cannot = scala.collection.mutable.Map.empty[Int, Set[Int]]

  ids.indices.foreach { i =>
    members(i) = Set(i)
    orcids(i) = orcidOf(ids(i)).toSet
    cannot(i) = Set.empty
  }

  private def find(i: Int): Int = {
    var r = i
    while (parent(r) != r) r = parent(r)
    var c = i
    while (parent(c) != r) {
      val n = parent(c)
      parent(c) = r
      c = n
    }
    r
  }

  def contains(id: String): Boolean = index.contains(id)

  private def union(ra: Int, rb: Int): Unit = {
    val (keep, drop) = if (members(ra).size >= members(rb).size) (ra, rb) else (rb, ra)
    parent(drop) = keep
    members(keep) = members(keep) ++ members(drop)
    orcids(keep) = orcids(keep) ++ orcids(drop)
    cannot(keep) = cannot(keep) ++ cannot(drop)
    members.remove(drop)
    orcids.remove(drop)
    cannot.remove(drop)
    ()
  }

  /**
   * Seeds ORCID groups: every set of mentions sharing one uncontested ORCID becomes one cluster.
   * Groups whose ORCID is in `contested` are left unmerged.
   */
  def seedOrcids(contested: Set[String]): Unit =
    ids.indices.groupBy(i => orcidOf(ids(i))).foreach {
      case (Some(o), group) if group.size > 1 && !contested.contains(o) =>
        group.tail.foreach { j =>
          val (ra, rb) = (find(group.head), find(j))
          if (ra != rb) union(ra, rb)
        }
      case _ => ()
    }

  /** Records a cannot-link between two mentions (both directions). */
  def cannotLink(a: String, b: String): Unit =
    for (i <- index.get(a); j <- index.get(b)) {
      cannot(find(i)) = cannot(find(i)) + j
      cannot(find(j)) = cannot(find(j)) + i
    }

  /** Why a merge of the clusters of `a` and `b` is not allowed, if it is not. */
  def blocker(a: String, b: String): Option[String] =
    (index.get(a), index.get(b)) match {
      case (Some(i), Some(j)) =>
        val (ra, rb) = (find(i), find(j))
        if (ra == rb) None
        else if (orcids(ra).nonEmpty && orcids(rb).nonEmpty && orcids(ra) != orcids(rb))
          Some("TRANSITIVE_ORCID_CONFLICT")
        else if (members(ra).exists(cannot(rb).contains) || members(rb).exists(cannot(ra).contains))
          Some("TRANSITIVE_CANNOT_LINK")
        else None
      case _ => Some("MENTION_NOT_CLUSTERED")
    }

  /** Merges the clusters of `a` and `b` unless blocked; returns the blocker if any. */
  def link(a: String, b: String): Option[String] =
    blocker(a, b) match {
      case some @ Some(_) => some
      case None =>
        val (ra, rb) = (find(index(a)), find(index(b)))
        if (ra != rb) union(ra, rb)
        None
    }

  /** True when the cluster of `a` holds a pair with a cannot-link (an invariant violation). */
  def internallyConflicted(a: String): Boolean =
    index.get(a).exists { i =>
      val r = find(i)
      members(r).exists(cannot(r).contains)
    }

  def sameCluster(a: String, b: String): Boolean =
    (index.get(a), index.get(b)) match {
      case (Some(i), Some(j)) => find(i) == find(j)
      case _ => false
    }

  /** Clusters as sorted member mention IDs, in IdOrdering of their first member. */
  def clusters: Vector[Vector[String]] =
    members.values.toVector.map(_.toVector.map(ids).sorted(IdOrdering)).sortBy(_.head)(IdOrdering)
}

package scholarchain.er.scale

import java.util.SplittableRandom

import scholarchain.core.model.*
import scholarchain.er.{Fx, SyntheticWorld}
import scholarchain.er.Fx.Au
import scholarchain.er.input.ExportInputs

/**
 * SYNTHETIC SCALE FIXTURE, NOT GOLD DATA. A generated bibliography with a skewed name and
 * productivity distribution, used only to measure the resolver's memory and time at the candidate
 * volumes the 10K and 50K runs are expected to produce. Every name, DOI (prefix 10.5555), dblp key
 * (`journals/er-scale/...`), OpenAlex ID (leading 9), and ORCID (the unissued `0000-0000-...`
 * block) is invented.
 *
 * Shape (each a parameter; the defaults follow the Phase 15 estimates, agent-report-18 section 1):
 *   - a work has 1 to 8 authors (mean about 3.6), drawn from `researchersPerWork * works`
 *     researchers with Zipf(`productivityExponent`) productivity, so a few researchers are
 *     prolific;
 *   - names: family name Zipf(`surnameExponent`) over `surnamePool` names, given name
 *     Zipf(`givenExponent`) over `givenPool` names, so common names collide (homonyms) as in dblp;
 *   - every work is a dblp record; with probability `doiShare` it has a DOI, and a DOI work is also
 *     a Crossref record (`crossrefShare`, half of its names written `Family, G.`) and an OpenAlex
 *     record (`openAlexShare`, with OpenAlex author IDs). So a researcher has up to three mentions
 *     per work, which is what makes researcher blocks large;
 *   - ORCID: `orcidShare` of the researchers have one; dblp mentions carry it with probability
 *     `dblpOrcidShare`, OpenAlex mentions with `openAlexOrcidShare`, Crossref mentions never;
 *   - candidates follow Hadoop `blocking-v1`: researcher keys `R|<last>|<first initial>` and
 *     `R|<first>|<last initial>`, work keys from the first three title tokens; a block larger than
 *     `maxBlockSize` emits no pair (Hadoop `OVERSIZE_BLOCK`), a smaller one emits every pair once;
 *     WORK pairs of one work ID are skipped (`EXACT_ID_PAIR_SKIPPED`). Each candidate carries the
 *     15 Hadoop `match-features-v1` values, as a real export does.
 */
object ScaleWorld {

  final case class Params(
      works: Int,
      seed: Long = 15L,
      researchersPerWork: Double = 2.0,
      productivityExponent: Double = 0.5,
      surnamePool: Int = 50000,
      surnameExponent: Double = 0.75,
      givenPool: Int = 5000,
      givenExponent: Double = 0.8,
      doiShare: Double = 0.9,
      crossrefShare: Double = 0.95,
      openAlexShare: Double = 0.95,
      orcidShare: Double = 0.55,
      dblpOrcidShare: Double = 0.55,
      openAlexOrcidShare: Double = 0.9,
      maxBlockSize: Int = 50
  )

  final case class World(inputs: ExportInputs, stats: Vector[(String, Long)])

  /** Zipf sampler over ranks 0 until n (rank 0 most frequent). */
  final class Zipf(n: Int, s: Double) {
    private val cdf: Array[Double] = {
      val w = Array.tabulate(n)(k => math.pow(k + 1.0, -s))
      val total = w.sum
      var acc = 0.0
      w.map { x => acc += x / total; acc }
    }
    def sample(r: SplittableRandom): Int = {
      val u = r.nextDouble()
      val i = java.util.Arrays.binarySearch(cdf, u)
      math.min(n - 1, if (i >= 0) i else -i - 1)
    }
  }

  private def alpha(n: Int): String = {
    var k = n
    val sb = new StringBuilder
    while ({ sb.append(('a' + k % 26).toChar); k = k / 26 - 1; k >= 0 }) ()
    sb.reverse.toString
  }

  // Generated tokens are a capital letter, then "q" (given names "z"), then letters: every first
  // letter occurs (blocking keys use first initials), and no token is a name particle such as
  // "van" or "de".
  private val Initials = "ABCDEFGHJKLMNPRSTWXY"
  private def surname(i: Int): String =
    s"${Initials((i * 7) % Initials.length)}q${alpha(i / Initials.length)}"
  private def givenName(i: Int): String =
    s"${Initials(i % Initials.length)}z${alpha(i / Initials.length)}"

  private val TeamSizes = Vector(
    1 -> 0.08,
    2 -> 0.17,
    3 -> 0.22,
    4 -> 0.2,
    5 -> 0.14,
    6 -> 0.1,
    7 -> 0.05,
    8 -> 0.04
  )

  private def teamSize(r: SplittableRandom): Int = {
    val u = r.nextDouble()
    var acc = 0.0
    TeamSizes.find { case (_, p) => acc += p; u < acc }.map(_._1).getOrElse(8)
  }

  private val HadoopResearcherFeatures = Vector(
    "nameExact",
    "nameTokenJaccard",
    "surnameEqual",
    "firstInitialEqual",
    "firstNameEqual",
    "sameSourceRecord",
    "sameSource",
    "sameWork",
    "coauthorOverlap",
    "coauthorJaccard",
    "yearGap",
    "venueEqual",
    "titleTokenJaccard",
    "openAlexAuthorEqual",
    "openAlexAuthorConflict"
  )
  private val HadoopWorkFeatures = Vector(
    "titleExact",
    "titleTokenJaccard",
    "yearEqual",
    "yearGap",
    "venueTokenJaccard",
    "authorCountEqual",
    "authorCountDiff",
    "authorSurnameJaccard",
    "sameSource"
  )

  private def candidate(
      kind: MatchEntityKind,
      x: CandidateRef,
      y: CandidateRef,
      blockKeys: Vector[String],
      r: SplittableRandom
  ): MatchCandidate = {
    val names =
      if (kind == MatchEntityKind.Researcher) HadoopResearcherFeatures else HadoopWorkFeatures
    val features = names.map(n => n -> (if (n.endsWith("Jaccard")) r.nextDouble() else 1.0)).toMap
    MatchCandidate
      .create(
        kind,
        x,
        y,
        features,
        blockKeys,
        "blocking-v1",
        "match-features-v1",
        Provenance.canonical(
          Vector(Fx.snap(x.source), Fx.snap(y.source)),
          Vector(x.sourceRecordId, y.sourceRecordId),
          Fx.RunId,
          "hadoop.candidates",
          "candidates-v1",
          None
        )
      )
      .fold(e => throw new AssertionError(e), identity)
  }

  def build(p: Params): World = {
    import SourceType.*
    val rnd = new SplittableRandom(p.seed)
    val researchers = math.max(2, (p.works * p.researchersPerWork).toInt)
    val sz = new Zipf(p.surnamePool, p.surnameExponent)
    val gz = new Zipf(p.givenPool, p.givenExponent)
    val pz = new Zipf(researchers, p.productivityExponent)
    val words = new Zipf(3000, 1.0)
    // Researcher identity: (given, family, orcid?, openAlex author ID)
    val fam = Array.fill(researchers)(surname(sz.sample(rnd)))
    val giv = Array.fill(researchers)(givenName(gz.sample(rnd)))
    val orc = Array.tabulate(researchers)(i =>
      if (rnd.nextDouble() < p.orcidShare) Some(SyntheticWorld.orcid(i + 1)) else None
    )
    val works = Vector.newBuilder[WorkRecord]
    for (w <- 0 until p.works) {
      val k = teamSize(rnd)
      val team = scala.collection.mutable.LinkedHashSet.empty[Int]
      while (team.size < k) team += pz.sample(rnd)
      val title = Vector.fill(6 + rnd.nextInt(5))("t" + alpha(words.sample(rnd))).mkString(" ")
      val year = 2010 + rnd.nextInt(17)
      val venue = s"Venue ${alpha(rnd.nextInt(400))}"
      val doi = if (rnd.nextDouble() < p.doiShare) Some(s"10.5555/er-scale.$w") else None
      val full = (i: Int) => s"${giv(i)} ${fam(i)}"
      works += Fx.work(
        Dblp,
        s"journals/er-scale/W$w",
        title,
        Some(year),
        Some(venue),
        team.toVector.map(i =>
          Au(full(i), orcid = orc(i).filter(_ => rnd.nextDouble() < p.dblpOrcidShare))
        ),
        doi = doi
      )
      doi.foreach { d =>
        if (rnd.nextDouble() < p.crossrefShare)
          works += Fx.work(
            Crossref,
            d,
            title,
            Some(year),
            Some(venue),
            team.toVector.map(i =>
              Au(if (rnd.nextBoolean()) s"${fam(i)}, ${giv(i).head}." else full(i))
            )
          )
        if (rnd.nextDouble() < p.openAlexShare)
          works += Fx.work(
            OpenAlex,
            s"W9$w",
            title,
            Some(year),
            Some(venue),
            team.toVector.map(i =>
              Au(
                full(i),
                orcid = orc(i).filter(_ => rnd.nextDouble() < p.openAlexOrcidShare),
                openAlex = Some(s"A9$i")
              )
            ),
            doi = Some(d)
          )
      }
    }
    val ws = works.result()
    val mentions = ws.flatMap(_.authors)

    // Hadoop blocking-v1 emulation.
    def first(s: String): String = s.take(1)
    val blocks =
      scala.collection.mutable.HashMap.empty[String, scala.collection.mutable.ArrayBuffer[Int]]
    mentions.indices.foreach { i =>
      val t = mentions(i).normalizedName.split(' ').filter(_.nonEmpty)
      val keys =
        if (t.isEmpty) Vector.empty
        else if (t.length == 1) Vector(s"R|${t.head}|")
        else Vector(s"R|${t.last}|${first(t.head)}", s"R|${t.head}|${first(t.last)}").distinct
      keys.foreach(key =>
        blocks.getOrElseUpdate(key, scala.collection.mutable.ArrayBuffer.empty) += i
      )
    }
    val pairKeys = scala.collection.mutable.HashMap.empty[Long, Vector[String]]
    var oversize = 0L
    var oversizeMembers = 0L
    var singletons = 0L
    var largest = 0L
    blocks.foreach { case (key, ms) =>
      largest = math.max(largest, ms.size.toLong)
      if (ms.size == 1) singletons += 1
      else if (ms.size > p.maxBlockSize) { oversize += 1; oversizeMembers += ms.size }
      else
        for (a <- ms.indices; b <- a + 1 until ms.size) {
          val (x, y) = (math.min(ms(a), ms(b)), math.max(ms(a), ms(b)))
          val id = (x.toLong << 32) | y.toLong
          pairKeys(id) = pairKeys.getOrElse(id, Vector.empty) :+ key
        }
    }
    val researcherCandidates = pairKeys.toVector.sortBy(_._1).map { case (id, keys) =>
      candidate(
        MatchEntityKind.Researcher,
        Fx.ref(mentions((id >>> 32).toInt)),
        Fx.ref(mentions((id & 0xffffffffL).toInt)),
        keys,
        rnd
      )
    }
    pairKeys.clear()
    val workBlocks = ws.indices.groupBy(i => "W|" + ws(i).title.split(' ').take(3).mkString("_"))
    val workCandidates = workBlocks.toVector.sortBy(_._1).flatMap { case (key, is) =>
      if (is.size > p.maxBlockSize) Vector.empty
      else
        for {
          a <- is.indices.toVector
          b <- (a + 1 until is.size).toVector
          if ws(is(a)).workId != ws(is(b)).workId
        } yield candidate(
          MatchEntityKind.Work,
          Fx.ref(ws(is(a))),
          Fx.ref(ws(is(b))),
          Vector(key),
          rnd
        )
    }
    val candidates = researcherCandidates ++ workCandidates
    val stats = Vector(
      "works" -> p.works.toLong,
      "workRecords" -> ws.size.toLong,
      "mentions" -> mentions.size.toLong,
      "researchersDrawn" -> researchers.toLong,
      "distinctNormalizedNames" -> mentions.map(_.normalizedName).distinct.size.toLong,
      "researcherBlocks" -> blocks.size.toLong,
      "singletonBlocks" -> singletons,
      "oversizeBlocks" -> oversize,
      "oversizeBlockMembers" -> oversizeMembers,
      "largestBlock" -> largest,
      "researcherCandidates" -> researcherCandidates.size.toLong,
      "workCandidates" -> workCandidates.size.toLong,
      "candidates" -> candidates.size.toLong
    )
    World(Fx.inputs(ws, candidates), stats)
  }
}

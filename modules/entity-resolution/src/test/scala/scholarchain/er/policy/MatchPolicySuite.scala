package scholarchain.er.policy

import scholarchain.core.config.{ConfigLoader, EntityResolutionConfig}
import scholarchain.core.model.MatchOutcome
import scholarchain.er.features.F
import scholarchain.er.ids.ExactIds.Scheme
import scholarchain.er.model.MatchPath

object PolicyFixtures {
  def config(
      accept: Double = 0.9,
      reject: Double = 0.15,
      lo: Double = 0.35,
      hi: Double = 0.85,
      version: String = "er-policy-v2"
  ) =
    EntityResolutionConfig(version, accept, reject, lo, hi)

  val policy: MatchPolicy = MatchPolicy.fromConfig(config()).toOption.get

  /** Two mentions with an exact, compatible name on different works and no other evidence. */
  val nameOnly: Map[String, Double] = Map(
    F.NameExact -> 1.0,
    F.NameJaroWinkler -> 1.0,
    F.FamilyEqual -> 1.0,
    F.GivenCompatible -> 1.0,
    F.InitialsEqual -> 1.0,
    F.FullGivenConflict -> 0.0,
    F.OrderSwapped -> 0.0,
    F.SameWork -> 0.0,
    F.SameSourceRecord -> 0.0,
    F.SameSource -> 1.0,
    F.CoauthorOverlap -> 0.0,
    F.CoauthorJaccard -> 0.0,
    F.TitleTokenJaccard -> 0.1,
    F.YearGap -> 3.0,
    F.SourceReliabilityMin -> 0.95
  )
}

class MatchPolicySuite extends munit.FunSuite {
  import PolicyFixtures.*

  private def ruled(f: Map[String, Double]): Verdict.Ruled = policy.researcher(f) match {
    case r: Verdict.Ruled => r
    case other => fail(s"expected a rule, got $other")
  }
  private def scored(f: Map[String, Double]): Verdict.Scored = policy.researcher(f) match {
    case s: Verdict.Scored => s
    case other => fail(s"expected a score, got $other")
  }

  test("thresholds come from configuration; an unknown policy version is refused") {
    val p =
      MatchPolicy.fromConfig(config(accept = 0.97, reject = 0.05, lo = 0.2, hi = 0.9)).toOption.get
    assertEquals(p.thresholds, Thresholds(0.97, 0.05, 0.2, 0.9))
    assert(MatchPolicy.fromConfig(config(version = "er-policy-v9")).isLeft)
  }

  test("the committed local config loads through core and names an implemented policy") {
    val root = {
      var p = java.nio.file.Paths.get("").toAbsolutePath
      while (
        p != null &&
        !java.nio.file.Files.exists(p.resolve("modules/entity-resolution/config/er-local.yaml"))
      ) p = p.getParent
      p
    }
    val doc = ConfigLoader.load(
      Map.empty,
      Some(root.resolve("modules/entity-resolution/config/er-local.yaml"))
    ).toOption.get
    val cfg = EntityResolutionConfig.from(doc).toOption.get
    assert(MatchPolicy.Known.contains(cfg.policyVersion))
    assert(MatchPolicy.fromConfig(cfg).isRight)
  }

  test("exact-ID conflict: differing ORCIDs are CONFLICT even with every other feature agreeing") {
    val f = nameOnly ++
      Map(F.OrcidConflict -> 1.0, F.OrcidEqual -> 0.0, F.CoauthorOverlap -> 3.0, F.SameWork -> 1.0)
    val r = ruled(f)
    assertEquals(r.outcome, MatchOutcome.Conflict)
    assertEquals(r.path, MatchPath.ExactId)
    assertEquals(r.rulesFired, Vector("ORCID_DISAGREE"))
  }

  test("equal ORCIDs with different dblp homonym numbers are CONFLICT, not a merge") {
    val r = ruled(nameOnly ++
      Map(F.OrcidEqual -> 1.0, F.OrcidConflict -> 0.0, F.DblpHomonymConflict -> 1.0))
    assertEquals(r.outcome, MatchOutcome.Conflict)
  }

  test("equal ORCIDs accept on the exact-ID path") {
    val r = ruled(Map(F.OrcidEqual -> 1.0, F.OrcidConflict -> 0.0, F.NameExact -> 0.0))
    assertEquals((r.outcome, r.path), (MatchOutcome.Accepted, MatchPath.ExactId))
  }

  // Review finding 2. The feature key is spelled out so the test reads the same on every version.
  private val NameVariantCompatible = "name.variantCompatible"

  test("equal ORCIDs with incompatible names are CONFLICT (misattributed iD), not ACCEPTED") {
    val r = ruled(nameOnly ++ Map(
      F.OrcidEqual -> 1.0,
      F.OrcidConflict -> 0.0,
      F.NameExact -> 0.0,
      F.NameJaroWinkler -> 0.4,
      F.FamilyEqual -> 0.0,
      F.GivenCompatible -> 0.0,
      F.FullGivenConflict -> 1.0,
      NameVariantCompatible -> 0.0
    ))
    assertEquals((r.outcome, r.path), (MatchOutcome.Conflict, MatchPath.ExactId))
    assertEquals(r.rulesFired, Vector("ORCID_EQUAL_NAME_INCOMPATIBLE"))
  }

  test("equal ORCIDs with a compatible name variant still accept") {
    val r = ruled(nameOnly ++ Map(
      F.OrcidEqual -> 1.0,
      F.OrcidConflict -> 0.0,
      F.NameExact -> 0.0,
      F.FamilyEqual -> 0.0,
      NameVariantCompatible -> 1.0
    ))
    assertEquals((r.outcome, r.rulesFired), (MatchOutcome.Accepted, Vector("ORCID_EQUAL")))
  }

  test("equal ORCIDs on two positions of one record are CONFLICT, not a plain rejection") {
    val r = ruled(nameOnly ++ Map(
      F.SameSourceRecord -> 1.0,
      F.SameWork -> 1.0,
      F.OrcidEqual -> 1.0,
      F.OrcidConflict -> 0.0
    ))
    assertEquals(
      (r.outcome, r.rulesFired),
      (MatchOutcome.Conflict, Vector("SAME_RECORD_ORCID_EQUAL"))
    )
  }

  test("dblp homonym numbers that differ reject; two positions of one record reject") {
    assertEquals(ruled(nameOnly + (F.DblpHomonymConflict -> 1.0)).outcome, MatchOutcome.Rejected)
    val same = ruled(nameOnly ++ Map(F.SameSourceRecord -> 1.0, F.SameWork -> 1.0))
    assertEquals((same.outcome, same.rulesFired), (MatchOutcome.Rejected, Vector("SAME_RECORD")))
  }

  test("same work in two sources: unique compatible name accepts; counterpart elsewhere rejects") {
    val base = nameOnly ++ Map(
      F.SameWork -> 1.0,
      F.SameSource -> 0.0,
      F.PositionEqual -> 0.0,
      F.CounterpartElsewhere -> 0.0
    )
    val ok = ruled(base + (F.CounterpartsOnOtherRecord -> 1.0))
    assertEquals(
      (ok.outcome, ok.path),
      (MatchOutcome.Accepted, MatchPath.DeterministicBibliographic)
    )
    assert(ok.reasonCodes.contains("AUTHOR_POSITION_DIFFERS"))
    val ambiguous = policy.researcher(base + (F.CounterpartsOnOtherRecord -> 2.0))
    assert(
      ambiguous.isInstanceOf[Verdict.Scored],
      "two compatible names on the other record: no rule"
    )
    val elsewhere =
      ruled(base ++ Map(F.CounterpartsOnOtherRecord -> 1.0, F.CounterpartElsewhere -> 1.0))
    assertEquals(elsewhere.outcome, MatchOutcome.Rejected)
    val oaConflict = policy.researcher(base ++
      Map(F.CounterpartsOnOtherRecord -> 1.0, F.OpenAlexAuthorConflict -> 1.0))
    assert(
      oaConflict.isInstanceOf[Verdict.Scored],
      "OpenAlex disagreement blocks the deterministic rule"
    )
  }

  test("a name match alone is not identity: it lands in the adjudication band, not ACCEPTED") {
    val s = scored(nameOnly)
    assertEquals(s.outcome, MatchOutcome.Unresolved)
    assert(s.inBand, s"score ${s.score}")
  }

  test(
    "score is monotone in coauthor overlap and crosses the accept threshold with shared coauthors"
  ) {
    val s0 = scored(nameOnly).score
    val s1 = scored(nameOnly ++ Map(F.CoauthorOverlap -> 1.0, F.CoauthorJaccard -> 0.25)).score
    val s2 = scored(nameOnly ++ Map(F.CoauthorOverlap -> 2.0, F.CoauthorJaccard -> 0.5)).score
    assert(s0 < s1 && s1 < s2)
    assertEquals(policy.outcomeAt(s2, policy.thresholds), MatchOutcome.Accepted)
  }

  test("different full first names reject") {
    val s = scored(nameOnly ++ Map(
      F.NameExact -> 0.0,
      F.NameJaroWinkler -> 0.88,
      F.GivenCompatible -> 0.0,
      F.FullGivenConflict -> 1.0
    ))
    assertEquals(s.outcome, MatchOutcome.Rejected)
  }

  test(
    "separate thresholds: the same score is ACCEPTED, UNRESOLVED, or REJECTED by configuration"
  ) {
    val score = scored(nameOnly).score
    assertEquals(policy.outcomeAt(score, Thresholds(score, 0.1, 0.2, 0.3)), MatchOutcome.Accepted)
    assertEquals(
      policy.outcomeAt(score, Thresholds(0.99, score + 0.001, score + 0.001, 0.99)),
      MatchOutcome.Rejected
    )
    assertEquals(
      policy.outcomeAt(score, Thresholds(0.99, 0.01, 0.02, 0.98)),
      MatchOutcome.Unresolved
    )
    val outside =
      MatchPolicy.fromConfig(config(lo = 0.2, hi = 0.25)).toOption.get.researcher(nameOnly)
    assert(
      !outside.asInstanceOf[Verdict.Scored].inBand,
      "unresolved outside the band is not sent to an LLM"
    )
  }

  test("work rules: agreeing and disagreeing exact IDs conflict; DOI disagreement alone rejects") {
    val both = policy.work(Map(F.idEqual(Scheme.Arxiv) -> 1.0, F.idConflict(Scheme.Doi) -> 1.0))
    assertEquals(both.asInstanceOf[Verdict.Ruled].outcome, MatchOutcome.Conflict)
    val doiOnly = policy.work(Map(F.idConflict(Scheme.Doi) -> 1.0, F.TitleExact -> 1.0))
    assertEquals(doiOnly.asInstanceOf[Verdict.Ruled].outcome, MatchOutcome.Rejected)
    val doiVsBib = policy.work(Map(
      F.idConflict(Scheme.Doi) -> 1.0,
      F.TitleExact -> 1.0,
      F.YearEqual -> 1.0,
      F.AuthorSequenceEqual -> 1.0
    ))
    assertEquals(doiVsBib.asInstanceOf[Verdict.Ruled].outcome, MatchOutcome.Conflict)
    val repo = policy.work(Map(F.idEqual(Scheme.RepositoryUrl) -> 1.0))
    assertEquals(repo.asInstanceOf[Verdict.Ruled].path, MatchPath.ExactId)
    val bib =
      policy.work(Map(F.TitleExact -> 1.0, F.YearEqual -> 1.0, F.AuthorSequenceEqual -> 1.0))
    assertEquals(bib.asInstanceOf[Verdict.Ruled].path, MatchPath.DeterministicBibliographic)
  }
}

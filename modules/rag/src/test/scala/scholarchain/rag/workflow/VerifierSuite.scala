package scholarchain.rag.workflow

import scholarchain.core.model.{CollaborationMetric, TimeWindow, VerificationStatus}
import scholarchain.core.validation.Validator

/** ClaimVerificationAgent statuses and the answer policy, against real bundles of the fixture. */
class VerifierSuite extends munit.FunSuite {
  import WorkflowWorld.*
  import VerificationStatus.*

  private lazy val pathRun: WorkflowResult = WorkflowHarness.build().workflow
    .run(
      "qry-verify-path",
      "What is the shortest path between Bruno Okafor and Esther Nakamura?",
      WorkflowHarness.Principal
    )
    .fold(e => fail(e.toString), identity)
  private lazy val bundle = pathRun.bundle
  private lazy val facts = EvidenceBuilder.facts(bundle)

  private def evOf(p: PartialFunction[Fact, Boolean]): String =
    facts.collectFirst { case (id, f) if p.applyOrElse(f, (_: Fact) => false) => id }.get

  private lazy val brunoMetric = evOf { case m: MetricFact => m.researcherId == id("bruno") }
  private lazy val estherMetric = evOf { case m: MetricFact => m.researcherId == id("esther") }
  private lazy val pathEv = evOf { case _: PathFact => true }
  private lazy val edgeAB = evOf { case e: EdgeFact =>
    e.endpoints == Set(id("alice"), id("bruno"))
  }
  private lazy val pubW1001 = evOf { case p: PublicationFact => p.workId == "openalex:W1001" }
  private lazy val identityBruno = evOf { case i: IdentityFact => i.researcherId == id("bruno") }
  private lazy val semantic = bundle.semanticContext.head.evidenceId

  private val W = Some(TimeWindow(2015, 2026))
  private def a(
      kind: String,
      ids: Vector[String] = Vector.empty,
      metric: Option[CollaborationMetric] = None,
      window: Option[TimeWindow] = W,
      value: Option[Double] = None,
      rank: Option[Int] = None,
      path: Option[Vector[String]] = None,
      workId: Option[String] = None,
      title: Option[String] = None
  ) = SynthAssertion(
    kind,
    ids,
    metric,
    // PUBLICATION and IDENTITY do not use a window: it must be null (requirements).
    if (kind == "PUBLICATION" || kind == "IDENTITY") None else window,
    value,
    rank,
    path,
    workId,
    title
  )
  private def c(text: String, ev: Vector[String], as: SynthAssertion*) =
    SynthClaim("claim-x", text, ev, as.toVector)
  private def verify(cl: SynthClaim): ClaimVerdict = ClaimVerifier.verify(bundle, Vector(cl)).head

  private val Distinct = Some(CollaborationMetric.DistinctCoauthorCount)
  private def bruno = id("bruno")
  private def brunoDistinct = metric("bruno").distinctCoauthorCount.toDouble

  test("VERIFIED: every assertion matches the cited deterministic evidence") {
    val cases = Vector(
      c(
        s"$bruno has 1 distinct coauthor in 2015-2026.",
        Vector(brunoMetric),
        a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct))
      ),
      c(
        "The path has 3 hops.",
        Vector(pathEv),
        a(
          "PATH",
          path = Some(Vector("bruno", "alice", "carmen", "esther").map(id)),
          value = Some(3)
        )
      ),
      c(
        "The same path read backwards has 3 hops.",
        Vector(pathEv),
        a(
          "PATH",
          path = Some(Vector("esther", "carmen", "alice", "bruno").map(id)),
          value = Some(3)
        )
      ),
      c(
        "They share 1 joint publication.",
        // An exact joint count cites the endpoint record that shows it exact (R2-2).
        Vector(edgeAB, brunoMetric),
        a("COAUTHOR_EDGE", Vector(id("alice"), bruno), value = Some(1))
      ),
      c(
        "\"Fault tolerant surface code decoding with neural decoders\" appeared in 2019.",
        Vector(pubW1001),
        a(
          "PUBLICATION",
          workId = Some("openalex:W1001"),
          title = Some("Fault tolerant surface code decoding with neural decoders"),
          value = Some(2019)
        )
      ),
      c(s"The name resolves to $bruno.", Vector(identityBruno), a("IDENTITY", Vector(bruno))),
      c(
        "They are in the same component.",
        Vector(brunoMetric, estherMetric),
        a("SAME_COMPONENT", Vector(bruno, id("esther")))
      ),
      c(
        "Bruno Okafor is in a component of 7 researchers.",
        Vector(brunoMetric),
        a("COMPONENT_SIZE", Vector(bruno), value = Some(7))
      )
    )
    cases.foreach(cl =>
      assertEquals(verify(cl).status, Verified, s"${cl.text}: ${verify(cl).reasons}")
    )
  }

  test(
    "PARTIALLY_SUPPORTED: a missing assertion, a descriptive claim, or a removed fabricated ID"
  ) {
    val missingRank = verify(c(
      s"$bruno has 1 distinct coauthor.",
      Vector(brunoMetric),
      a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct)),
      a("RANK_POSITION", Vector(bruno), Distinct, rank = Some(1))
    ))
    assertEquals(missingRank.status, PartiallySupported)
    assert(missingRank.reasons.exists(_.contains("no stored DISTINCT_COAUTHOR_COUNT rank")))
    // Stating the rank needs a verified rank: the equal count value no longer backs it (N1).
    val statedRank = verify(c(
      s"$bruno has 1 distinct coauthor and ranks 1.",
      Vector(brunoMetric),
      a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct)),
      a("RANK_POSITION", Vector(bruno), Distinct, rank = Some(1))
    ))
    assertEquals(statedRank.status, Unsupported, statedRank.reasons.toString)
    assert(statedRank.reasons.exists(_.contains("1 (as a rank)")), statedRank.reasons.toString)
    val descriptive =
      verify(c("The cited profile describes quantum error correction.", Vector(semantic)))
    assertEquals(descriptive.status, PartiallySupported)
    val fabricated = "ev-" + "b" * 64
    val withFake = verify(c(
      s"$bruno has 1 distinct coauthor.",
      Vector(brunoMetric, fabricated),
      a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct))
    ))
    assertEquals(withFake.status, PartiallySupported)
    assertEquals(withFake.evidenceIds, Vector(brunoMetric))
    assertEquals(withFake.rejectedEvidenceIds, Vector(fabricated))
  }

  test(
    "UNSUPPORTED: fabricated IDs, vector-only evidence for graph facts, unbacked numbers or names"
  ) {
    val fabricated = verify(c(
      s"$bruno has 1 distinct coauthor.",
      Vector("ev-" + "c" * 64),
      a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct))
    ))
    assertEquals(fabricated.status, Unsupported)
    assertEquals(fabricated.evidenceIds, Vector.empty)
    val vectorOnly = verify(c(
      s"$bruno has 1 distinct coauthor.",
      Vector(semantic),
      a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct))
    ))
    assertEquals(vectorOnly.status, Unsupported)
    assert(vectorOnly.reasons.exists(_.contains("vector-similarity")), vectorOnly.reasons.toString)
    val vectorPath = verify(c(
      "Bruno Okafor and Esther Nakamura are connected.",
      Vector(semantic),
      a("PATH", path = Some(Vector(bruno, id("esther"))))
    ))
    assertEquals(vectorPath.status, Unsupported)
    val relational =
      verify(c("Bruno Okafor collaborated with Esther Nakamura directly.", Vector(semantic)))
    assertEquals(relational.status, Unsupported)
    val unbacked = verify(c(
      s"$bruno has 7 distinct coauthors.",
      Vector(brunoMetric),
      a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct))
    ))
    assertEquals(unbacked.status, Unsupported)
    assert(unbacked.reasons.exists(_.contains("7")))
    val otherName = verify(c(
      "Carmen Diaz has 1 distinct coauthor.",
      Vector(brunoMetric),
      a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct))
    ))
    assertEquals(otherName.status, Unsupported)
    val title = verify(c(
      "They wrote \"A paper that does not exist at all\" together.",
      Vector(edgeAB),
      a("COAUTHOR_EDGE", Vector(id("alice"), bruno))
    ))
    assertEquals(title.status, Unsupported)
    val nothing = verify(c("Something happened.", Vector.empty))
    assertEquals(nothing.status, Unsupported)
  }

  test("CONFLICTING: altered numbers, wrong windows, wrong hops, wrong records") {
    val cases = Vector(
      "altered value" -> c(
        s"$bruno has 5 distinct coauthors.",
        Vector(brunoMetric),
        a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(5))
      ),
      "wrong window" -> c(
        s"$bruno has 1 distinct coauthor in 2020-2026.",
        Vector(brunoMetric),
        a(
          "METRIC_VALUE",
          Vector(bruno),
          Distinct,
          window = Some(TimeWindow(2020, 2026)),
          value = Some(brunoDistinct)
        )
      ),
      "wrong hops" -> c(
        "The path has 2 hops.",
        Vector(pathEv),
        a("PATH", path = Some(Vector("bruno", "carmen", "esther").map(id)), value = Some(2))
      ),
      "wrong hop count" -> c(
        "The path has 2 hops.",
        Vector(pathEv),
        a(
          "PATH",
          path = Some(Vector("bruno", "alice", "carmen", "esther").map(id)),
          value = Some(2)
        )
      ),
      "wrong joint count" -> c(
        "They share 3 joint publications.",
        Vector(edgeAB),
        a("COAUTHOR_EDGE", Vector(id("alice"), bruno), value = Some(3))
      ),
      "wrong year" -> c(
        "It appeared in 2018.",
        Vector(pubW1001),
        a("PUBLICATION", workId = Some("openalex:W1001"), value = Some(2018))
      ),
      "wrong component claim" -> c(
        "They are in different components.",
        Vector(brunoMetric, estherMetric),
        a("DIFFERENT_COMPONENT", Vector(bruno, id("esther")))
      ),
      "wrong component size" -> c(
        "Bruno Okafor is in a component of 3 researchers.",
        Vector(brunoMetric),
        a("COMPONENT_SIZE", Vector(bruno), value = Some(3))
      )
    )
    cases.foreach { case (name, cl) =>
      val v = verify(cl)
      assertEquals(v.status, Conflicting, s"$name: ${v.reasons}")
      assert(v.evidenceIds.nonEmpty)
    }
  }

  test("an ambiguous identity cited as resolved conflicts") {
    val amb =
      WorkflowHarness.build().workflow.run(
        "qry-verify-amb",
        "Who are the coauthors of Wei Zhang?",
        WorkflowHarness.Principal
      )
        .fold(e => fail(e.toString), identity).bundle
    val ev = amb.graphEvidence.head.evidenceId
    val v = ClaimVerifier.verify(
      amb,
      Vector(c(
        "The name is resolved.",
        Vector(ev),
        a("IDENTITY", Vector(amb.graphEvidence.head.researcherIds.head))
      ))
    ).head
    assertEquals(v.status, Conflicting)
  }

  test("verification is a function of the persisted bundle; tampered fact text is not evidence") {
    val stored = WorkflowWorld.shared.env.storage.evidenceBundles.get(bundle.bundleId)
      .fold(e => fail(e.toString), identity).get
    assertEquals(stored, bundle)
    val claims = Vector(
      c(
        s"$bruno has 1 distinct coauthor.",
        Vector(brunoMetric),
        a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct))
      ),
      c(
        "The path has 3 hops.",
        Vector(pathEv),
        a(
          "PATH",
          path = Some(Vector("bruno", "alice", "carmen", "esther").map(id)),
          value = Some(3)
        )
      )
    )
    assertEquals(ClaimVerifier.verify(stored, claims), ClaimVerifier.verify(bundle, claims))
    val tampered = bundle.copy(graphEvidence =
      bundle.graphEvidence.map(e =>
        if (e.evidenceId == pathEv) e.copy(text = e.text.map(_.replace("\"hops\":3", "\"hops\":2")))
        else e
      )
    )
    val v = ClaimVerifier.verify(
      tampered,
      Vector(c(
        "The path has 2 hops.",
        Vector(pathEv),
        a(
          "PATH",
          path = Some(Vector("bruno", "alice", "carmen", "esther").map(id)),
          value = Some(2)
        )
      ))
    ).head
    assertEquals(v.status, Unsupported)
  }

  test("the answer policy labels, weakens and removes: summary only from verified claims") {
    val claims = Vector(
      c(
        s"$bruno has 1 distinct coauthor.",
        Vector(brunoMetric),
        a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(brunoDistinct))
      ).copy(claimId = "claim-1"),
      c(
        s"$bruno has 5 distinct coauthors.",
        Vector(brunoMetric),
        a("METRIC_VALUE", Vector(bruno), Distinct, value = Some(5))
      ).copy(claimId = "claim-2"),
      c("Bruno has 42 secret coauthors.", Vector(semantic)).copy(claimId = "claim-3")
    )
    val verdicts = ClaimVerifier.verify(bundle, claims)
    val out =
      SynthesisOutput(false, "Bruno Okafor has 42 coauthors.", claims, Vector("community sizes"))
    val answer = AnswerPolicy.compose(
      "qry-verify-path",
      pathRun.planned.get,
      bundle,
      verdicts,
      out,
      Vector.empty,
      Vector(Prompts.AnswerSynthesis.id),
      Vector("synth-test")
    )
    assertEquals(Validator.validate(answer), Vector.empty)
    assertEquals(
      answer.claims.map(_.verificationStatus),
      Vector(Verified, Conflicting, Unsupported)
    )
    assertEquals(answer.claims(0).uncertainty, None)
    assert(answer.claims(1).uncertainty.exists(_.startsWith("CONFLICTS")))
    assert(answer.claims(2).uncertainty.exists(_.startsWith("UNSUPPORTED")))
    assert(!answer.summary.contains("42 coauthors"), "an unbacked model summary is replaced")
    assert(answer.summary.startsWith("Verified: "))
    val cleanWording = AnswerPolicy.compose(
      "qry-verify-path",
      pathRun.planned.get,
      bundle,
      verdicts,
      out.copy(summary = "A careful collaboration analysis."),
      Vector.empty,
      Vector(Prompts.AnswerSynthesis.id),
      Vector("synth-test")
    )
    assert(
      cleanWording.summary.startsWith("Verified: "),
      "with labelled claims present the model summary is never used, however it is worded"
    )
    val allVerified = AnswerPolicy.compose(
      "qry-verify-path",
      pathRun.planned.get,
      bundle,
      verdicts.take(1),
      out.copy(summary = "A careful collaboration analysis.", claims = claims.take(1)),
      Vector.empty,
      Vector(Prompts.AnswerSynthesis.id),
      Vector("synth-test")
    )
    assert(
      allVerified.summary.startsWith(s"Verified: $bruno has 1 distinct coauthor."),
      "the summary is built from verified claims even when every claim is verified"
    )
    assert(!allVerified.summary.contains("A careful collaboration analysis."))
    assert(answer.summary.contains("2 statement(s) could not be verified"))
    assert(
      !answer.summary.contains("community sizes"),
      "the model's missingEvidence text is unverified and never shown"
    )
    assert(!answer.abstained)
    assertEquals(
      answer.provenance.answerHash,
      AnswerPolicy.answerHash(
        answer.queryId,
        answer.abstained,
        answer.summary,
        answer.claims,
        answer.evidenceBundleId,
        answer.evidenceIds
      )
    )
    val none = AnswerPolicy.compose(
      "qry-verify-path",
      pathRun.planned.get,
      bundle,
      verdicts.drop(1),
      out.copy(claims = claims.drop(1)),
      Vector.empty,
      Vector(Prompts.AnswerSynthesis.id),
      Vector("synth-test")
    )
    assert(none.abstained, "nothing verified or partially supported: the answer abstains")
  }
}

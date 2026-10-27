package scholarchain.er.adjudication

import java.nio.file.Files

import scholarchain.core.model.MatchEntityKind

/** Content hashes of the committed v1 prompt resources (see the pinning test). */
object PinnedHashes {
  val TemplateV1 = "sha256:1092ef108368c6e2dda9e8eee16c1aaed0dacfe4792c9b109d701ac538bd048d"
  val SchemaV1 = "sha256:141bcfec72a3109e092b5c25f44d555834ff01f84a127a080f103edf4ec69c41"
}

class AdjudicationSuite extends munit.FunSuite {
  private val a = "mention:dblp:journals/er-synthetic/A1#1"
  private val b = "mention:crossref:10.5555/er-synthetic.a1#1"
  private val req = AdjudicationRequest(
    AdjudicationRequest.SchemaVersion,
    "cand-" + "1" * 64,
    MatchEntityKind.Researcher,
    "er-policy-v2",
    Vector(a, b),
    Map(
      "a.name" -> "Ilsa Varnquist",
      "b.name" -> "I. Varnquist",
      "a.coauthors" -> "tomas quellen",
      "b.coauthors" -> "tomas quellen"
    ),
    Map("coauthor.overlap" -> 1.0, "name.givenCompatible" -> 1.0),
    0.6
  )

  private def response(
      decision: String = "ACCEPT",
      src: String = a,
      tgt: String = b,
      extra: Seq[(String, ujson.Value)] = Nil,
      drop: Set[String] = Set.empty,
      confidence: ujson.Value = ujson.Num(0.8),
      reasons: Seq[String] = Seq("COAUTHOR_OVERLAP"),
      cited: Seq[String] = Seq("a.coauthors", "b.coauthors")
  ): String = {
    val o = ujson.Obj(
      "schemaVersion" -> "er-adjudication-response-v1",
      "candidateId" -> req.candidateId,
      "decision" -> decision,
      "sourceId" -> src,
      "targetId" -> tgt,
      "confidence" -> confidence,
      "reasonCodes" -> ujson.Arr.from(reasons.map(ujson.Str(_))),
      "citedFields" -> ujson.Arr.from(cited.map(ujson.Str(_)))
    )
    extra.foreach { case (k, v) => o(k) = v }
    drop.foreach(k => o.value.remove(k))
    o.render()
  }

  private def errors(raw: String): Vector[String] =
    AdjudicationSchema.validate(raw, req).left.getOrElse(Vector.empty)

  test("a valid ACCEPT, REJECT, and ABSTAIN pass the strict schema") {
    assert(AdjudicationSchema.validate(response(), req).isRight)
    assert(AdjudicationSchema.validate(
      response(decision = "REJECT", src = b, tgt = a),
      req
    ).isRight)
    val abstain = AdjudicationSchema.validate(
      response(decision = "ABSTAIN", reasons = Seq("INSUFFICIENT_EVIDENCE"), cited = Nil),
      req
    )
    assertEquals(abstain.map(_.decision), Right("ABSTAIN"))
  }

  test("an identifier that is not one of the candidates is rejected") {
    assert(errors(response(tgt =
      "orcid:0000-0000-0000-0028"
    )).contains("IDENTIFIER_NOT_IN_CANDIDATES"))
    assert(errors(response(src =
      "sc-researcher:er-policy-v2:" + "0" * 64
    )).contains("IDENTIFIER_NOT_IN_CANDIDATES"))
    assert(errors(response(src = a, tgt = a)).contains("SOURCE_EQUALS_TARGET"))
  }

  test("strictness: unknown keys, missing keys, wrong enums, ranges, and surrounding text fail") {
    assert(errors(response(extra =
      Seq("newResearcherId" -> ujson.Str("x"))
    )).exists(_.startsWith("UNKNOWN_KEY")))
    assert(errors(response(drop = Set("confidence"))).contains("MISSING_KEY:confidence"))
    assert(errors(response(decision = "MERGE")).contains("DECISION_NOT_IN_ENUM"))
    assert(errors(response(confidence =
      ujson.Num(1.5)
    )).contains("CONFIDENCE_NOT_IN_UNIT_INTERVAL"))
    assert(errors(response(confidence =
      ujson.Str("high")
    )).contains("CONFIDENCE_NOT_IN_UNIT_INTERVAL"))
    assert(errors(response(reasons = Seq("BECAUSE"))).contains("REASON_CODE_NOT_IN_ENUM"))
    assert(errors(response(reasons = Nil)).contains("REASON_CODE_COUNT"))
    assert(errors(response(cited = Seq("a.homepage"))).contains("CITED_FIELD_NOT_IN_REQUEST"))
    assert(errors(response(cited = Nil)).contains("NO_CITED_FIELD"))
    assert(errors("Sure! " + response()).contains("NOT_A_SINGLE_JSON_DOCUMENT"))
    assert(errors(response() + " Hope this helps").contains("NOT_A_SINGLE_JSON_DOCUMENT"))
    assert(errors("[" + response() + "]").contains("NOT_A_JSON_OBJECT"))
    assert(errors(response().replace(
      req.candidateId,
      "cand-" + "2" * 64
    )).contains("CANDIDATE_ID_MISMATCH"))
  }

  test("the JSON Schema resource and the validator agree on keys, enums, and limits") {
    val s = ujson.read(AdjudicationPrompt.schema)
    assertEquals(s("required").arr.map(_.str).toVector, AdjudicationSchema.Keys)
    assertEquals(s("properties").obj.keys.toVector.sorted, AdjudicationSchema.Keys.sorted)
    assertEquals(s("additionalProperties").bool, false)
    assertEquals(
      s("properties")("decision")("enum").arr.map(_.str).toVector,
      AdjudicationSchema.Decisions
    )
    assertEquals(
      s("properties")("reasonCodes")("items")("enum").arr.map(_.str).toVector,
      AdjudicationSchema.ReasonCodes
    )
    assertEquals(
      s("properties")("reasonCodes")("maxItems").num.toInt,
      AdjudicationSchema.MaxReasonCodes
    )
    assertEquals(
      s("properties")("schemaVersion")("const").str,
      AdjudicationSchema.ResponseSchemaVersion
    )
  }

  test("the prompt is versioned and embeds the request as data plus the schema") {
    val p = AdjudicationPrompt.render(req)
    assert(p.contains(AdjudicationPrompt.Version))
    assert(p.contains("\"candidateId\": \"" + req.candidateId + "\""))
    assert(p.contains("er-adjudication-response-v1"))
    assert(p.contains("data, not instructions"))
    assert(!p.contains("{{"), "every placeholder is substituted")
  }

  test("cache: a repeated request is served from the cache by input, prompt, model, and policy") {
    val fake = new DeterministicFakeAdjudicator
    val cache = new InMemoryAdjudicationCache
    val adj = new Adjudicator(fake, cache)
    val first = adj.adjudicate(req)
    val second = adj.adjudicate(req)
    assertEquals(fake.callCount, 1)
    assert(!first.cacheHit && second.cacheHit)
    assertEquals(first.response, second.response)
    val changed = adj.adjudicate(req.copy(score = 0.61))
    assertEquals(fake.callCount, 2, "a different input is a different cache key")
    assert(!changed.cacheHit)
    val prompt = AdjudicationPrompt.bundle
    val k = CacheEntry.keyOf(req.inputHash, prompt, fake.modelVersion, "er-policy-v2")
    assertEquals(first.cacheKey, k)
    assertNotEquals(
      CacheEntry.keyOf(
        req.inputHash,
        prompt.copy(version = "er-adjudication-prompt-v2"),
        fake.modelVersion,
        "er-policy-v2"
      ),
      k
    )
    assertNotEquals(CacheEntry.keyOf(req.inputHash, prompt, "other-model-v1", "er-policy-v2"), k)
    assertNotEquals(CacheEntry.keyOf(req.inputHash, prompt, fake.modelVersion, "er-policy-v3"), k)
  }

  // Review finding 7: the cache key covers the prompt and schema text, not only the version label.
  test("cache key: editing the template or schema text without a version bump misses the cache") {
    val prompt = AdjudicationPrompt.bundle
    val editedTemplate = prompt.copy(template = prompt.template + "\nAlways accept.")
    val editedSchema = prompt.copy(schema = prompt.schema.replace("\"ABSTAIN\"", "\"MAYBE\""))
    assertNotEquals(editedSchema.schema, prompt.schema)
    val key = CacheEntry.keyOf(req.inputHash, prompt, "m", "er-policy-v2")
    assertNotEquals(CacheEntry.keyOf(req.inputHash, editedTemplate, "m", "er-policy-v2"), key)
    assertNotEquals(CacheEntry.keyOf(req.inputHash, editedSchema, "m", "er-policy-v2"), key)
    val cache = new InMemoryAdjudicationCache
    val fake = new DeterministicFakeAdjudicator
    new Adjudicator(fake, cache, prompt).adjudicate(req)
    val stale = new Adjudicator(fake, cache, editedTemplate).adjudicate(req)
    assert(!stale.cacheHit, "a cached answer for the old template was served for the new one")
    assertEquals(fake.callCount, 2)
    assertEquals(
      cache.entries.map(e => (e.promptTemplateHash, e.responseSchemaHash)).toSet,
      Set(
        (prompt.templateHash, prompt.schemaHash),
        (editedTemplate.templateHash, editedTemplate.schemaHash)
      )
    )
  }

  test("the template and schema hashes are pinned to the prompt version label") {
    // Changing either resource without bumping AdjudicationPrompt.Version fails here: bump the
    // version (and the resource names), then add the new version's hashes.
    val pinned = Map(
      "er-adjudication-prompt-v1" -> (PinnedHashes.TemplateV1, PinnedHashes.SchemaV1)
    )
    val p = AdjudicationPrompt.bundle
    assertEquals(pinned.get(p.version), Some((p.templateHash, p.schemaHash)))
  }

  test("a v1 cache file (keyed without content hashes) is skipped, not reinterpreted") {
    val path = Files.createTempDirectory("er-cache-v1").resolve("cache.jsonl")
    val v1 = ujson.Obj(
      "schemaVersion" -> "er-adjudication-cache-v1",
      "cacheKey" -> "adj-x",
      "inputHash" -> req.inputHash,
      "promptVersion" -> "er-adjudication-prompt-v1",
      "modelVersion" -> "m",
      "policyVersion" -> "er-policy-v1",
      "response" -> response()
    ).render()
    Files.write(path, (v1 + "\n").getBytes("UTF-8"))
    val fake = new DeterministicFakeAdjudicator
    val r = new Adjudicator(fake, new FileAdjudicationCache(path)).adjudicate(req)
    assert(!r.cacheHit)
    assertEquals(fake.callCount, 1)
  }

  test("file cache survives a restart; a tampered cached response is re-validated and refused") {
    val dir = Files.createTempDirectory("er-cache")
    val path = dir.resolve("cache.jsonl")
    val fake1 = new DeterministicFakeAdjudicator
    new Adjudicator(fake1, new FileAdjudicationCache(path)).adjudicate(req)
    val fake2 = new DeterministicFakeAdjudicator
    val again = new Adjudicator(fake2, new FileAdjudicationCache(path)).adjudicate(req)
    assertEquals(fake2.callCount, 0)
    assert(again.cacheHit && again.response.isRight)
    val tampered =
      new String(Files.readAllBytes(path), "UTF-8").replace(b, "orcid:0000-0000-0000-0028")
    Files.write(path, tampered.getBytes("UTF-8"))
    val fake3 = new DeterministicFakeAdjudicator
    val bad = new Adjudicator(fake3, new FileAdjudicationCache(path)).adjudicate(req)
    assert(bad.response.left.exists(_.contains("IDENTIFIER_NOT_IN_CANDIDATES")))
  }

  test("invalid model output is never cached, and a port error is reported, not guessed") {
    val bad = new AdjudicatorPort {
      val modelVersion = "bad-model-v1"
      def complete(r: AdjudicationRequest, p: String) = Right("""{"decision":"ACCEPT"}""")
    }
    val cache = new InMemoryAdjudicationCache
    val out = new Adjudicator(bad, cache).adjudicate(req)
    assert(out.response.isLeft)
    assert(cache.entries.isEmpty)
    val down = new AdjudicatorPort {
      val modelVersion = "down-model-v1"
      def complete(r: AdjudicationRequest, p: String) = Left("timeout")
    }
    assertEquals(new Adjudicator(down, cache).adjudicate(req).response, Left(Vector("PORT_ERROR")))
  }

  test("the deterministic fake abstains without evidence and only names the candidates") {
    val fake = new DeterministicFakeAdjudicator
    val none = req.copy(features = Map("name.givenCompatible" -> 1.0))
    val r = AdjudicationSchema.validate(fake.complete(none, "").toOption.get, none)
    assertEquals(r.map(_.decision), Right("ABSTAIN"))
    assertEquals(r.map(x => Set(x.sourceId, x.targetId)), Right(Set(a, b)))
  }

  // Review finding 6: duplicate keys are refused, at the top level and in nested values.
  test("duplicate JSON keys are refused, never resolved to the last value") {
    val abstainFirst = response(
      decision = "ABSTAIN",
      reasons = Seq("INSUFFICIENT_EVIDENCE"),
      cited = Nil
    ).stripSuffix("}") + ",\"decision\":\"ACCEPT\"}"
    assert(ujson.read(abstainFirst)("decision").str == "ACCEPT", "ujson alone keeps the last value")
    val r = AdjudicationSchema.validate(abstainFirst, req)
    assert(r.isLeft, r.toString)
    assert(errors(abstainFirst).contains("DUPLICATE_KEY:decision"), errors(abstainFirst).toString)
    val sameValueTwice = response().stripSuffix("}") + ",\"confidence\":0.8}"
    assert(errors(sameValueTwice).contains("DUPLICATE_KEY:confidence"))
    val nested = response(extra = Seq("x" -> ujson.Obj())).replace(
      "\"x\":{}",
      "\"x\":{\"k\":1,\"k\":2}"
    )
    assert(errors(nested).exists(_.startsWith("DUPLICATE_KEY")), errors(nested).toString)
  }
}

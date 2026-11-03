package scholarchain.rag.units

import scholarchain.core.ids.{ContentHash, IdOrdering, RunId}
import scholarchain.core.model.{SourceSnapshot, SourceType}
import scholarchain.rag.RagFixtures
import scholarchain.rag.chunk.{AbstractPermission, ChunkingPolicy}
import scholarchain.rag.render.{RenderProvenance, ResearcherProfileInput, Templates}
import scholarchain.storage.embedding.TextUnit

class ChunkingSuite extends munit.FunSuite {
  private val policy = ChunkingPolicy.of("test-chunking-v1", 200, 100, 30, 50).toOption.get

  private val longText: String = (1 to 40).map(i =>
    s"Sentence number $i describes surface code decoding experiments in detail."
  ).mkString(" ")

  test("chunks are bounded, ordered by ordinal, overlapping and cover every word") {
    val chunks = policy.chunk(longText).toOption.get
    assert(chunks.size > 5)
    assertEquals(chunks.map(_.ordinal), chunks.indices.toVector)
    chunks.foreach(c => assert(c.text.codePointCount(0, c.text.length) <= 200, c))
    chunks.zip(chunks.tail).foreach { case (a, b) =>
      assert(b.startCodePoint < a.endCodePoint, s"no overlap between ${a.ordinal} and ${b.ordinal}")
      assert(b.startCodePoint > a.startCodePoint)
    }
    val words = longText.split(" ").toSet
    val covered = chunks.flatMap(_.text.split(" ")).toSet
    assert(words.subsetOf(covered), (words -- covered).take(5))
  }

  test("chunks prefer sentence ends, then spaces; never split a surrogate pair") {
    val chunks = policy.chunk(longText).toOption.get
    chunks.init.foreach(c => assert(c.text.endsWith("."), c.text))
    val emoji = "😀" * 300
    val hard = policy.chunk(emoji).toOption.get
    hard.foreach(c => assert(scholarchain.core.ids.UnicodeText.isWellFormed(c.text)))
    assertEquals(hard.head.text.codePointCount(0, hard.head.text.length), 200)
  }

  test("chunking is deterministic, and a short text is one chunk with ordinal 0") {
    assertEquals(policy.chunk(longText), policy.chunk(longText))
    assertEquals(policy.chunk("A short abstract.").toOption.get.map(_.ordinal), Vector(0))
  }

  test("a text needing more than maxChunks is refused, never cut") {
    val tiny = ChunkingPolicy.of("tiny-chunking-v1", 40, 20, 5, 3).toOption.get
    assert(tiny.chunk(longText).left.exists(_.contains("more than 3 chunks")))
  }

  test("policy parameters are validated; the abstract policy is versioned") {
    assert(ChunkingPolicy.of("Bad", 200, 100, 30, 5).isLeft)
    assert(ChunkingPolicy.of("x-v1", 200, 100, 100, 5).isLeft, "overlap must be < minChars")
    assert(ChunkingPolicy.of("x-v1", 200, 300, 30, 5).isLeft)
    assertEquals(ChunkingPolicy.AbstractV1.policyVersion, "abstract-chunking-v1")
    assertEquals(ChunkingPolicy.AbstractV1.maxChars, 1200)
  }

  test("abstracts are refused while no source is permitted (dataset question DQ-05 open)") {
    val in = AbstractInput(
      "openalex:W1001",
      SourceType.OpenAlex,
      longText,
      RenderProvenance.of(SourceType.OpenAlex, "2026-10-01", "openalex:W1001")
    )
    val out = SemanticUnits.abstractChunks(
      RagFixtures.run,
      in,
      ChunkingPolicy.AbstractV1,
      AbstractPermission.Current
    )
    assertEquals(out.left.map(_.code), Left(UnitRejectCode.AbstractNotPermitted))
  }

  test("permitted abstract chunks become paper-abstract units with ordinals and chunk provenance") {
    val permit = AbstractPermission("test-permission-v1", Set(SourceType.OpenAlex))
    val in = AbstractInput(
      "openalex:W1001",
      SourceType.OpenAlex,
      longText,
      RenderProvenance.of(SourceType.OpenAlex, "2026-10-01", "openalex:W1001")
    )
    val units =
      SemanticUnits.abstractChunks(RagFixtures.run, in, policy, permit).toOption.get.map(_.unit)
    assertEquals(units.map(_.chunkOrdinal), units.indices.toVector.map(Some(_)))
    assertEquals(units.map(_.chunkId).distinct.size, units.size)
    units.foreach { u =>
      assertEquals(u.documentType, "paper-abstract")
      assertEquals(u.summaryVersion, "test-chunking-v1")
      assertEquals(u.provenance.producer, SemanticUnits.ChunkProducer)
      assertEquals(TextUnit.validate(u), Vector.empty)
    }
  }
}

class SemanticUnitsSuite extends munit.FunSuite {

  test("rendered units carry full provenance: sources, records, rag run, template, text hash") {
    val (units, _) = RagFixtures.prepared()
    units.map(_.unit).foreach { u =>
      assertEquals(u.runId, RagFixtures.run.runId)
      assertEquals(u.provenance.runId, RagFixtures.run.runId)
      assertEquals(u.provenance.producer, SemanticUnits.RenderProducer)
      assertEquals(u.provenance.producerVersion, u.summaryVersion)
      assert(Templates.All.exists(_.templateId == u.summaryVersion))
      assertEquals(u.provenance.contentHash, Some(ContentHash.ofText(u.text)))
      assert(u.provenance.sources.nonEmpty && u.provenance.sourceRecordIds.nonEmpty)
      assertEquals(
        u.provenance.sourceRecordIds,
        IdOrdering.canonicalSet(u.provenance.sourceRecordIds)
      )
      assertEquals(TextUnit.validate(u), Vector.empty)
    }
  }

  test("an input without provenance is rejected as MISSING_PROVENANCE") {
    val alice = RagFixtures.inputs.collect { case i: ResearcherProfileInput => i }.head
    val bad = Vector(
      alice.copy(provenance = RenderProvenance(Vector.empty, Vector("x"))),
      alice.copy(provenance =
        RenderProvenance(Vector(SourceSnapshot(SourceType.Dblp, "2026-13-45")), Vector("x"))
      ),
      alice.copy(provenance =
        RenderProvenance(Vector(SourceSnapshot(SourceType.Dblp, "2026-10-01")), Vector(" "))
      )
    )
    bad.foreach(i =>
      assertEquals(
        SemanticUnits.render(RagFixtures.run, i).left.map(_.code),
        Left(UnitRejectCode.MissingProvenance)
      )
    )
  }

  test("Spark summaries that state exact metrics are refused; rag renders those types itself") {
    val sparkPath = RagFixtures.records.pathSummaries.head
    val out = SemanticUnits.fromSparkSummary(sparkPath, None)
    assertEquals(out.left.map(_.code), Left(UnitRejectCode.ExactMetricInText))
  }

  test("the rag run ID is a core run ID pinned to the graph run and the model version") {
    val a = RagFixtures.run
    assert(RunId.isValid(a.runId))
    assertEquals(a.graphRunId, RagFixtures.GraphRunId)
    val again = RagRun.of(
      RagFixtures.CodeVersion,
      RagFixtures.ConfigHash,
      RagFixtures.GraphRunId,
      Vector(SourceType.Dblp -> "2026-10-01", SourceType.OpenAlex -> "2026-10-01"),
      RagFixtures.modelVersion.label,
      1
    )
    assertEquals(again.map(_.runId), Right(a.runId))
    val otherModel = RagRun.of(
      RagFixtures.CodeVersion,
      RagFixtures.ConfigHash,
      RagFixtures.GraphRunId,
      Vector(SourceType.Dblp -> "2026-10-01"),
      "other-model",
      1
    )
    assert(otherModel.exists(_.runId != a.runId))
    assert(RagRun.of(
      RagFixtures.CodeVersion,
      RagFixtures.ConfigHash,
      "not-a-run",
      Vector.empty,
      "m",
      1
    ).isLeft)
  }
}

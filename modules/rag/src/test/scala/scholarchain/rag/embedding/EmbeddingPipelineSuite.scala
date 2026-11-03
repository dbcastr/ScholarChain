package scholarchain.rag.embedding

import java.util.concurrent.atomic.AtomicInteger

import scholarchain.rag.{
  CountingEmbedder, HashedBagOfWords, ManualClock, RagFixtures, RendezvousEmbedder
}
import scholarchain.rag.RagFixtures.r
import scholarchain.rag.render.ResearcherProfileInput
import scholarchain.rag.units.{PreparedUnit, RagRun, SemanticUnits}
import scholarchain.storage.{StorageComponents, StoragePorts}
import scholarchain.storage.common.{Clock, CollectingRejectSink, RejectCode, Sleeper, StorageError}
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.embedding.{EmbedFailure, TextEmbedder}
import scholarchain.storage.queue.InMemoryMessageQueue
import scholarchain.storage.vectors.{
  VectorFilter,
  VectorIndexSpec,
  VectorMetadata,
  VectorQueryFilters,
  VectorRecord,
  VectorStore
}

class EmbeddingPipelineSuite extends munit.FunSuite {
  import RagFixtures.{Env, run}

  private val ExpectedCounts = Map(
    "researcher-profile-v1" -> 8,
    "collaboration-community-v1" -> 4,
    "collaboration-path-v1" -> 2,
    "paper-abstract-v1" -> 14,
    "topic-institution-summary-v1" -> 12
  )

  private def units: Vector[PreparedUnit] = RagFixtures.prepared()._1
  private def bounds(env: Env) = DirectEmbeddingBounds.fromConfig(env.config)
  private def direct(
      env: Env,
      us: Vector[PreparedUnit] = units,
      e: TextEmbedder = null,
      sink: CollectingRejectSink = new CollectingRejectSink
  ) =
    env.pipeline.runDirect(run.runId, us, Option(e).getOrElse(env.embedder), bounds(env), sink)

  private def unitOf(us: Vector[PreparedUnit], documentType: String, entity: String): PreparedUnit =
    us.find(p => p.unit.documentType == documentType && p.unit.entityId == entity).get

  test(
    "direct path: every fixture unit is embedded and stored in its index with model version and S3 pointer"
  ) {
    val env = new Env()
    val report = direct(env).toOption.get
    assertEquals(report.rejected, Vector.empty)
    assertEquals(report.written, 40)
    assertEquals(report.embedCalls, 40)
    assertEquals(report.perIndex.map(c => c.indexName -> c.written).toMap, ExpectedCounts)
    ExpectedCounts.foreach { case (index, n) => assertEquals(env.count(index), n, index) }

    val alice = unitOf(units, "researcher-profile", r("alice").id)
    val spec = env.spec("researcher-profile")
    val stored = env.vectors.getVectors(
      env.config.s3Vectors.vectorBucket,
      spec.indexName,
      Vector(alice.unit.chunkId)
    ).toOption.get.head
    val meta = VectorMetadata.fromWire(stored.metadata).toOption.get
    assertEquals(meta.modelVersion, env.version.label)
    assertEquals(meta.textHash, alice.unit.textHash)
    assertEquals(meta.summaryVersion, "researcher-profile-template-v1")
    assertEquals(meta.metricVersion, "researcher-metrics-v1")
    assertEquals(meta.researcherIds, Vector(r("alice").id))
    assert(meta.topicIds.contains("openalex:T101"))
    assertEquals(meta.communityId, Some("comm-quantum-2015-2026"))
    assert(
      meta.textRef.startsWith("s3://rag-bucket/semantic-context/researcher-profile-v1/"),
      meta.textRef
    )
    val doc = env.storage.semanticRetrieval.fetchText(spec, alice.unit.chunkId, meta).toOption.get
    assertEquals(doc.text, alice.unit.text)
    assertEquals(doc.provenance, alice.unit.provenance)
  }

  test("rerun: unchanged units are skipped by text hash and model version; no model call") {
    val env = new Env()
    direct(env).toOption.get
    val again = direct(env).toOption.get
    assertEquals(again.skippedUnchanged, 40)
    assertEquals(again.embedCalls, 0)
    assertEquals(again.written, 0)
  }

  test("changed text gets a new key; the old vector stays, never overwritten") {
    val env = new Env()
    direct(env).toOption.get
    val aliceIn = RagFixtures.inputs.collect {
      case i: ResearcherProfileInput if i.researcherId == r("alice").id => i
    }.head
    val changed = SemanticUnits.render(
      run,
      aliceIn.copy(institutions = aliceIn.institutions.take(0))
    ).toOption.get
    val old = unitOf(units, "researcher-profile", r("alice").id)
    assertNotEquals(changed.unit.chunkId, old.unit.chunkId)
    val report = direct(env, Vector(changed)).toOption.get
    assertEquals(report.written, 1)
    assertEquals(env.count("researcher-profile-v1"), 9)
    val kept = env.vectors.getVectors(
      env.config.s3Vectors.vectorBucket,
      "researcher-profile-v1",
      Vector(old.unit.chunkId)
    ).toOption.get
    assertEquals(
      kept.map(v => VectorMetadata.fromWire(v.metadata).toOption.get.textHash),
      Vector(old.unit.textHash)
    )
  }

  private val OtherModel =
    EmbeddingModelVersion.of("us.amazon.titan-embed-text-v2:0", 256).toOption.get

  private def aliceInput: ResearcherProfileInput =
    RagFixtures.inputs.collect {
      case i: ResearcherProfileInput if i.researcherId == r("alice").id => i
    }.head

  test(
    "binding first: an index bound to model A refuses model B before any model call or write"
  ) {
    val env = new Env()
    val spec = env.spec("researcher-profile")
    // Bound to model A (the configured model) without any vector stored yet.
    assert(env.storage.indexBinder.bind(spec, env.version.label, run.runId).isRight)
    val writesBefore = (env.vectors.vectorWriteCount, env.rawObjects.writeCount)
    val probe = new CountingEmbedder(OtherModel.label, 256)
    val pipelineB = new EmbeddingPipeline(env.storage, OtherModel, Clock.system)
    val profiles = units.filter(_.unit.documentType == "researcher-profile")
    val sink = new CollectingRejectSink
    val refused = pipelineB.runDirect(run.runId, profiles, probe.embedder, bounds(env), sink)
    assert(refused.left.exists(_.isInstanceOf[StorageError.Conflict]), refused)
    assert(refused.left.exists(_.message.contains("bound to")), refused)
    assertEquals(probe.calls.get(), 0, "no model call before the binding check")
    assertEquals((env.vectors.vectorWriteCount, env.rawObjects.writeCount), writesBefore)
    assertEquals(env.count("researcher-profile-v1"), 0)
    // After a full run under A, B is still refused whole, for new keys and existing ones alike.
    direct(env).toOption.get
    val fresh = SemanticUnits.render(run, aliceInput.copy(coauthors = Vector.empty)).toOption.get
    val again = pipelineB.runDirect(run.runId, fresh +: units, probe.embedder, bounds(env), sink)
    assert(again.left.exists(_.isInstanceOf[StorageError.Conflict]), again)
    assertEquals(probe.calls.get(), 0)
    assertEquals(env.count("researcher-profile-v1"), 8)
    assertEquals(sink.all, Vector.empty)
  }

  test("existing keys under another model are EXISTING_CONFLICT even without a binding record") {
    val env = new Env()
    direct(env).toOption.get
    // The same vectors and texts, but a registry that holds no binding (for example a lost item).
    val storageB = StorageComponents
      .from(
        env.config,
        StoragePorts(env.objects, new InMemoryDynamoStore, env.vectors),
        Clock.system,
        new Sleeper { def sleep(millis: Long): Unit = () },
        () => 0.5
      )
      .toOption
      .get
    val probe = new CountingEmbedder(OtherModel.label, 256)
    val sink = new CollectingRejectSink
    val report = new EmbeddingPipeline(storageB, OtherModel, Clock.system)
      .runDirect(run.runId, units, probe.embedder, bounds(env), sink)
      .toOption
      .get
    assertEquals(report.rejected.map(_.code).distinct, Vector(RejectCode.ExistingConflict))
    assertEquals(report.rejected.size, 40)
    assertEquals((report.embedCalls, probe.calls.get()), (0, 0))
    assertEquals(sink.all.size, 40)
    ExpectedCounts.foreach { case (index, n) => assertEquals(env.count(index), n, index) }
  }

  test(
    "second run, identical text, changed communityId: metadata refreshed, filters fresh, no model call"
  ) {
    val env = new Env()
    assertEquals(direct(env).toOption.get.written, 40)
    val run2 = RagRun.of(
      RagFixtures.CodeVersion,
      RagFixtures.ConfigHash,
      RagFixtures.GraphRunId,
      Vector.empty,
      env.version.label,
      2
    ).toOption.get
    val newCommunity = "comm-quantum-v2-2015-2026"
    val inputs2 = RagFixtures.inputs.map {
      case i: ResearcherProfileInput if i.researcherId == r("alice").id =>
        i.copy(communityId = Some(newCommunity))
      case other => other
    }
    val units2 = inputs2.map(SemanticUnits.render(run2, _).toOption.get)
    val alice1 = unitOf(units, "researcher-profile", r("alice").id).unit
    val alice2 = unitOf(units2, "researcher-profile", r("alice").id).unit
    assertEquals(alice2.text, alice1.text, "the rendered text does not contain the community")
    assertEquals(alice2.chunkId, alice1.chunkId)
    assertEquals(alice2.communityId, Some(newCommunity))

    val probe = new CountingEmbedder(env.version.label, 256)
    val sink = new CollectingRejectSink
    val report = env.pipeline.runDirect(run2.runId, units2, probe.embedder, bounds(env), sink)
      .toOption.get
    assertEquals((report.embedCalls, probe.calls.get()), (0, 0))
    assertEquals(report.skippedUnchanged, 40)
    assertEquals(report.metadataRefreshed, 40, "run ID and text pointer differ for every key")
    assertEquals(report.written, 0)
    assertEquals(report.rejected, Vector.empty)
    assertEquals(
      report.perIndex.map(c => c.indexName -> c.metadataRefreshed).toMap,
      ExpectedCounts
    )
    ExpectedCounts.foreach { case (index, n) => assertEquals(env.count(index), n, index) }

    val spec = env.spec("researcher-profile")
    val query = HashedBagOfWords.vector(alice1.text, 256)
    def hits(f: VectorQueryFilters) =
      env.storage.semanticRetrieval.search(spec, query, 10, f).toOption.get
    val fresh = hits(VectorQueryFilters.none.copy(communityId = Some(newCommunity)))
    assertEquals(fresh.hits.map(_.key), Vector(alice1.chunkId))
    assertEquals(fresh.unresolved, Vector.empty)
    val hit = fresh.hits.head
    assertEquals(hit.metadata.runId, run2.runId)
    assertEquals(hit.metadata.communityId, Some(newCommunity))
    assertEquals(hit.document.runId, run2.runId, "the text document of the current run")
    assertEquals(hit.document.text, alice1.text)
    val stale = hits(VectorQueryFilters.none.copy(communityId = Some("comm-quantum-2015-2026")))
    assertEquals(
      stale.hits.map(_.key),
      Vector(unitOf(units, "researcher-profile", r("bruno").id)
        .unit.chunkId)
    )
    assertEquals(hits(VectorQueryFilters.none.copy(runId = Some(run.runId))).hits, Vector.empty)
    assertEquals(hits(VectorQueryFilters.none.copy(runId = Some(run2.runId))).hits.size, 8)
    // The first run's document still resolves (evidence citing it stays valid).
    val oldLoc = env.storage.semanticTexts.location(spec.indexName, run.runId, alice1.chunkId)
    assertEquals(
      oldLoc.flatMap(env.storage.semanticTexts.get).map(_.runId),
      Right(run.runId)
    )
    // A rerun of run 2 changes nothing.
    val rerun = env.pipeline.runDirect(run2.runId, units2, probe.embedder, bounds(env), sink)
      .toOption.get
    assertEquals((rerun.skippedUnchanged, rerun.metadataRefreshed, rerun.embedCalls), (40, 0, 0))
    assertEquals(probe.calls.get(), 0)
  }

  test("a vector that vanishes between the check and the refresh is embedded, not lost") {
    val env = new Env()
    direct(env).toOption.get
    val alice = unitOf(units, "researcher-profile", r("alice").id).unit
    val bucket = env.config.s3Vectors.vectorBucket
    // Deletes Alice's vector right after the skip-unchanged check read it as present.
    val racing = new VectorStore {
      private val armed = new java.util.concurrent.atomic.AtomicBoolean(true)
      def vectorBucketExists(b: String) = env.vectors.vectorBucketExists(b)
      def createIndex(b: String, s: VectorIndexSpec) = env.vectors.createIndex(b, s)
      def getIndex(b: String, i: String) = env.vectors.getIndex(b, i)
      def putVectors(b: String, i: String, vs: Vector[VectorRecord]) =
        env.vectors.putVectors(b, i, vs)
      def getVectors(b: String, i: String, ks: Vector[String]) = env.vectors.getVectors(b, i, ks)
      override def getMetadata(b: String, i: String, ks: Vector[String]) = {
        val out = env.vectors.getMetadata(b, i, ks)
        if (ks.contains(alice.chunkId) && armed.getAndSet(false))
          assertEquals(env.vectors.deleteVectors(bucket, i, Vector(alice.chunkId)), Right(()))
        out
      }
      def queryVectors(b: String, i: String, q: Vector[Float], k: Int, f: Option[VectorFilter]) =
        env.vectors.queryVectors(b, i, q, k, f)
      def deleteVectors(b: String, i: String, ks: Vector[String]) =
        env.vectors.deleteVectors(b, i, ks)
    }
    val composed = DirectStorage.compose(
      env.config,
      env.storage.retrier,
      Clock.system,
      env.storage.vectorCatalog,
      env.storage.semanticTexts,
      racing,
      env.dynamo
    )
    val pipeline = new EmbeddingPipeline(env.storage, env.version, Clock.system, composed)
    val probe = new CountingEmbedder(env.version.label, 256)
    val sink = new CollectingRejectSink
    val report = pipeline.runDirect(run.runId, units, probe.embedder, bounds(env), sink)
      .toOption.get
    assertEquals(probe.calls.get(), 1)
    assertEquals(report.embedded, 1)
    assertEquals(report.written, 1)
    assertEquals(report.skippedUnchanged, 39)
    assertEquals(report.rejected, Vector.empty)
    assertEquals(sink.all, Vector.empty, "VECTOR_MISSING is handled, not reported")
    assertEquals(env.count("researcher-profile-v1"), 8)
  }

  test("startup check refuses an embedder whose dimension or model version differs") {
    val env = new Env()
    val calls = new AtomicInteger
    val wrongDim = TextEmbedder.of(env.version.label, 512) { _ =>
      calls.incrementAndGet(); Right(Vector.fill(512)(0.1f))
    }
    assert(direct(env, units, wrongDim).left.exists(_.isInstanceOf[StorageError.Invalid]))
    val wrongLabel =
      HashedBagOfWords.embedder("amazon.titan-embed-text-v2:0/x-v1/dim-256/norm/float", 256)
    assert(direct(env, units, wrongLabel).isLeft)
    assertEquals(calls.get(), 0)
    assertEquals(env.count("researcher-profile-v1"), 0)
  }

  test("an input larger than embeddingQueue.maxEnqueuePerRun is refused whole") {
    val env = new Env(RagFixtures.configWith(
      RagFixtures.env,
      _.replace("maxEnqueuePerRun: 6000", "maxEnqueuePerRun: 39")
    ))
    assert(direct(env).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assertEquals(env.vectors.vectorWriteCount, 0)
  }

  test("embeddingWorker.maxMessages bounds model calls; a rerun resumes the deferred units") {
    val cfg =
      RagFixtures.configWith(RagFixtures.env, _.replace("maxMessages: 6000", "maxMessages: 5"))
    val env = new Env(cfg)
    val first = direct(env).toOption.get
    assertEquals(first.stoppedBy, "max-embed-calls")
    assertEquals(first.embedded, 5)
    assertEquals(first.deferred, 35)
    assertEquals(first.written, 5)
    val second = direct(env).toOption.get
    assertEquals(second.skippedUnchanged, 5)
    assertEquals(second.embedded, 5)
  }

  test("embeddingWorker.maxDurationMs: no model call starts after the session duration") {
    val cfg = RagFixtures.configWith(
      RagFixtures.env,
      _.replace(
        "maxDurationMs: 600000",
        "maxDurationMs: 2500"
      ).replace("concurrency: 4", "concurrency: 1")
    )
    val clock = new ManualClock(1000000L)
    val env = new Env(cfg, clock)
    val slow = TextEmbedder.of(env.version.label, 256) { in =>
      clock.advance(1000); Right(HashedBagOfWords.vector(in.text, 256))
    }
    val report = direct(env, units, slow).toOption.get
    assertEquals(report.stoppedBy, "max-duration")
    assertEquals(report.embedded, 3)
    assertEquals(report.deferred, 37)
  }

  test("embeddingWorker.concurrency bounds parallel model calls (deterministic rendezvous)") {
    def probeWith(concurrency: Int): RendezvousEmbedder = {
      val cfg = RagFixtures.configWith(
        RagFixtures.env,
        _.replace("concurrency: 4", s"concurrency: $concurrency")
      )
      val env = new Env(cfg)
      val probe = new RendezvousEmbedder(env.version.label, 256, concurrency, total = 40)
      assertEquals(direct(env, units, probe.embedder).toOption.get.written, 40)
      assertEquals(probe.calls, 40)
      assertEquals(probe.failures.get(), 0, s"bound $concurrency was not reached")
      probe
    }
    // concurrency 4 (the fixture): 10 generations of 4 calls meet at their barrier.
    val four = probeWith(4)
    assertEquals((four.peak.get(), four.threads.size), (4, 4))
    // concurrency 3: generations of 3, the last one of 1 (40 = 13 * 3 + 1).
    val three = probeWith(3)
    assertEquals((three.peak.get(), three.threads.size), (3, 3))
  }

  test(
    "transient failures are retried under storageRuntime.retry; permanent and exhausted ones are rejected"
  ) {
    val env = new Env()
    val us = units
    val alice = unitOf(us, "researcher-profile", r("alice").id).unit.chunkId
    val bruno = unitOf(us, "researcher-profile", r("bruno").id).unit.chunkId
    val carmen = unitOf(us, "researcher-profile", r("carmen").id).unit.chunkId
    val aliceCalls = new AtomicInteger
    val e = TextEmbedder.of(env.version.label, 256) { in =>
      if (in.chunkId == alice && aliceCalls.incrementAndGet() <= 2)
        Left(EmbedFailure.Transient("throttled"))
      else if (in.chunkId == bruno) Left(EmbedFailure.Permanent("filtered"))
      else if (in.chunkId == carmen) Left(EmbedFailure.Transient("throttled"))
      else Right(HashedBagOfWords.vector(in.text, 256))
    }
    val sink = new CollectingRejectSink
    val report = direct(env, us, e, sink).toOption.get
    assertEquals(report.written, 38)
    assertEquals(
      report.rejected.map(x => x.key -> x.code).toMap,
      Map(bruno -> RejectCode.EmbedRejected, carmen -> RejectCode.RetriesExhausted)
    )
    assertEquals(report.embedCalls, 37 + 3 + 1 + env.config.storageRuntime.retry.maxAttempts)
    assertEquals(
      sink.all.map(_.codes.head).sorted,
      Vector(RejectCode.EmbedRejected, RejectCode.RetriesExhausted)
    )
  }

  test("wrong-size or non-finite vectors are rejected before storage") {
    val env = new Env()
    val e = TextEmbedder.of(env.version.label, 256)(in =>
      if (in.documentType == "collaboration-path") Right(Vector.fill(255)(0.1f))
      else if (in.documentType == "community-summary") Right(Vector.fill(256)(Float.NaN))
      else Right(HashedBagOfWords.vector(in.text, 256))
    )
    val report = direct(env, units, e).toOption.get
    assertEquals(report.permanentFailures, 6)
    assertEquals(env.count("collaboration-path-v1"), 0)
    assertEquals(env.count("collaboration-community-v1"), 0)
    assertEquals(report.written, 34)
  }

  test("units of another run are rejected; identical duplicates collapse") {
    val env = new Env()
    val otherRun = RagRun.of(
      RagFixtures.CodeVersion,
      RagFixtures.ConfigHash,
      RagFixtures.GraphRunId,
      Vector.empty,
      env.version.label,
      2
    ).toOption.get
    val foreign = RagFixtures.prepared(otherRun)._1
    val report = direct(env, units ++ units ++ foreign.take(3)).toOption.get
    assertEquals(report.duplicatesCollapsed, 40)
    assertEquals(report.rejected.map(_.code), Vector.fill(3)(RejectCode.RunMismatch))
    assertEquals(report.written, 40)
  }

  test(
    "queued path: storage's enqueuer and worker with the Bedrock embedder over a fake InvokeModel"
  ) {
    val env = new Env()
    val queue = new InMemoryMessageQueue(env.clock)
    val vis = env.config.embeddingQueue.visibilityTimeoutSeconds
    queue.createQueue(RagFixtures.DlqUrl, vis, 1209600, 1048576, None)
    queue.createQueue(RagFixtures.QueueUrl, vis, 345600, 1048576, Some(RagFixtures.DlqUrl -> 11))
    assertEquals(env.storage.verifyEmbeddingQueue(queue), Right(()))
    val sink = new CollectingRejectSink
    val enq = env.pipeline.enqueue(run.runId, units, queue, sink).toOption.get
    assertEquals(enq.enqueue.map(_.enqueued), Some(40))
    val fake = new FakeBedrock(256)
    val bedrock = new BedrockEmbedder(fake, env.version)
    val worked = env.pipeline.work(queue, bedrock, sink).toOption.get.worker.get
    assertEquals(worked.written, 40)
    assertEquals(worked.deadLetteredMoved, 0)
    assertEquals(fake.calls.get(), 40)
    ExpectedCounts.foreach { case (index, n) => assertEquals(env.count(index), n, index) }
    assertEquals(sink.all, Vector.empty)
    val again = env.pipeline.enqueue(run.runId, units, queue, sink).toOption.get.enqueue.get
    assertEquals(again.sendRequests, 0)
  }
}

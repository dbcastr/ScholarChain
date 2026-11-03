package scholarchain.storage.embedding

import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{RejectCode, StorageError}
import scholarchain.storage.dynamodb.{DeadLetterRoute, EmbeddingOutcome}
import scholarchain.storage.queue.OutgoingMessage
import scholarchain.storage.vectors.{VectorMetadata, VectorQueryFilters, VectorReader, VectorWriter}

/**
 * The bounded embedding path end to end against the fakes: enqueue -> SQS fake -> worker -> S3
 * Vectors fake, with RunLedger records in the DynamoDB fake. Duplicates, poison messages, transient
 * failures, redrive, model and dimension checks, bounds and the read path.
 */
class EmbeddingPipelineSuite extends munit.FunSuite {
  import EmbeddingFixtures.*
  import StorageFixtures.{GraphRun, OtherRun, r, vectorBucket}

  private def spec(env: Env) = env.catalog.indexFor("researcher-profile").get

  private def drain(env: Env, worker: EmbeddingWorker, embedder: TextEmbedder): WorkerReport =
    worker.run(embedder).fold(e => fail(e.toString), identity)

  test(
    "enqueue -> worker -> vector: text in S3, pointer and model version in metadata, ledger complete"
  ) {
    val env = new Env
    val units = profiles(12)
    val rep = env.enqueuer.enqueue(GraphRun, Model, units).fold(e => fail(e.toString), identity)
    assertEquals((rep.enqueued, rep.rejected, rep.sendRequests), (12, 0, 2))
    // Messages are pointers: no text and no embedding, well under the body bound.
    val bodies = env.queue.contents(QueueUrl).map(_._2)
    assertEquals(bodies.size, 12)
    bodies.foreach { b =>
      assert(b.getBytes("UTF-8").length <= EmbeddingWorkMessage.MaxBodyBytes)
      assert(!units.exists(u => b.contains(u.text)))
      assertEquals(ujson.read(b).obj.keySet.toSet, EmbeddingWorkMessage.Keys.toSet)
    }
    val report = drain(env, env.worker(), env.embedder())
    assertEquals((report.written, report.received, report.embedCalls), (12, 12, 12))
    assertEquals(report.stoppedBy, "queue-drained")
    assertEquals(env.queue.contents(QueueUrl), Vector.empty)
    assertEquals(env.vectors.size(vectorBucket, spec(env).indexName), 12)
    val stored = env.vectors.getVectors(vectorBucket, spec(env).indexName, Vector(units(3).chunkId))
      .toOption.get.head
    val m = VectorMetadata.fromWire(stored.metadata).toOption.get
    assertEquals((m.modelVersion, m.textHash, m.runId), (Model, units(3).textHash, GraphRun))
    assertEquals(
      m.textRef,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$GraphRun/${units(3).chunkId}.json"
    )
    val summary = env.ledger.summary(GraphRun, 1000).fold(e => fail(e.toString), identity)
    assertEquals((summary.claimed, summary.sent, summary.doneTotal), (12, 12, 12))
    assertEquals(summary.done, Map(EmbeddingOutcome.Written -> 12))
    assertEquals((summary.failedAttempts, summary.deadLettered), (0, Map.empty[String, Int]))
    assertEquals((summary.budgetReserved, summary.budgetCap), (12L, 1000L))
  }

  test("the read path: a query result fetches its full text through the ordinary-S3 pointer") {
    val env = new Env
    val units = profiles(6)
    env.enqueuer.enqueue(GraphRun, Model, units)
    drain(env, env.worker(), env.embedder())
    val retrieval =
      new SemanticRetrieval(new VectorReader(env.vectors, vectorBucket, 10), env.texts)
    val target = units(4)
    val res = retrieval.search(spec(env), hashVector(target.text, Dim), 3, VectorQueryFilters.none)
      .fold(e => fail(e.toString), identity)
    assertEquals(res.hits.head.key, target.chunkId)
    assertEquals(res.hits.head.document.text, target.text)
    assertEquals(res.hits.head.document.provenance, target.provenance)
    assertEquals((res.malformed, res.unresolved), (Vector.empty, Vector.empty))
    // A hit whose text object is gone is reported, not dropped and not invented.
    env.objects.corruptForTest(
      scholarchain.storage.s3.S3Location.parse(res.hits.head.metadata.textRef).toOption.get,
      "{}".getBytes("UTF-8")
    )
    val again =
      retrieval.search(spec(env), hashVector(target.text, Dim), 3, VectorQueryFilters.none)
        .fold(e => fail(e.toString), identity)
    assertEquals(again.unresolved.map(_._1), Vector(target.chunkId))
    assert(again.unresolved.head._2.isInstanceOf[StorageError.Corrupt])
  }

  test(
    "enqueue is idempotent per (run, unit, text hash, model): no second message, no re-embedding"
  ) {
    val env = new Env
    val units = profiles(5)
    env.enqueuer.enqueue(GraphRun, Model, units)
    val sends = env.queue.sendRequests
    val again = env.enqueuer.enqueue(GraphRun, Model, units).fold(e => fail(e.toString), identity)
    assertEquals((again.enqueued, again.alreadyEnqueued, again.sendRequests), (0, 5, 0))
    assertEquals(env.queue.sendRequests, sends)
    assertEquals(env.queue.contents(QueueUrl).size, 5)
    drain(env, env.worker(), env.embedder())
    // Unchanged text under the same model is skipped before any embedding call.
    val later = env.enqueuer.enqueue(GraphRun, Model, units).fold(e => fail(e.toString), identity)
    assertEquals((later.skippedUnchanged, later.enqueued), (5, 0))
    // The same texts in a later run: same keys and model, so nothing is re-embedded or enqueued;
    // the vectors' run-scoped metadata is refreshed to the later run instead.
    val nextRun = profiles(5, OtherRun)
    val calls = env.embedCalls.get()
    val next = env.enqueuer.enqueue(OtherRun, Model, nextRun).fold(e => fail(e.toString), identity)
    assertEquals((next.skippedUnchanged, next.metadataRefreshed, next.enqueued), (0, 5, 0))
    assertEquals(env.embedCalls.get(), calls)
    assertEquals(env.queue.contents(QueueUrl), Vector.empty)
    // Identical duplicates collapse; changed text gets a new key and is enqueued. The unchanged
    // unit's vector was last refreshed to OtherRun, so enqueueing it for GraphRun again refreshes
    // it back (the last refresh wins; storage has no notion of which run is newer).
    val changed = units.head.copy() // same unit
    val fresh = unit(r(0), "researcher-profile", "A changed profile.", Vector(r(0)))
    val mixed = env.enqueuer.enqueue(GraphRun, Model, Vector(changed, changed, fresh))
      .fold(e => fail(e.toString), identity)
    assertEquals(
      (mixed.duplicatesCollapsed, mixed.skippedUnchanged, mixed.metadataRefreshed, mixed.enqueued),
      (1, 0, 1, 1)
    )
    assertEquals(env.storedMeta(changed.chunkId).runId, GraphRun)
    assertEquals(env.embedCalls.get(), calls)
  }

  test("the skip-unchanged check rag calls before embedding: Absent, Unchanged, Conflict") {
    val env = new Env
    val units = profiles(3)
    env.enqueuer.enqueue(GraphRun, Model, units.take(2))
    drain(env, env.worker(), env.embedder())
    val keys = units.map(u => UnitKey(u.chunkId, u.textHash, Model)) :+
      UnitKey(units(0).chunkId, units(0).textHash, "other-model-v9")
    val states = env.state.check(spec(env), keys).fold(e => fail(e.toString), identity)
    assertEquals(states(units(1).chunkId), UnitState.Unchanged)
    assertEquals(states(units(2).chunkId), UnitState.Absent)
    // The later entry for units(0) (another model) wins in the map: a Conflict, never re-embedded.
    assert(states(units(0).chunkId).isInstanceOf[UnitState.Conflict])
  }

  test("an index bound to one model refuses another model: enqueue fails before any message") {
    val env = new Env
    env.enqueuer.enqueue(GraphRun, Model, profiles(2))
    drain(env, env.worker(), env.embedder())
    val sends = env.queue.sendRequests
    val res = env.enqueuer.enqueue(GraphRun, "cohere.embed-v4:0", profiles(3))
    assert(res.left.exists(_.isInstanceOf[StorageError.Conflict]), res.toString)
    assertEquals(env.queue.sendRequests, sends)
    // Even a direct write under the other model cannot overwrite a stored key.
    val u = profiles(1).head
    val doc = scholarchain.storage.s3.SemanticTextDocument.of("researcher-profile-v1", u)
    val meta = scholarchain.storage.loaders.VectorFacets.metadata(
      doc.unit,
      "cohere.embed-v4:0",
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$GraphRun/${u.chunkId}.json"
    )
    val w: VectorWriter = env.writer(spec(env))
    val out = w.writeDetailed(Vector(scholarchain.storage.vectors.VectorRecord(
      u.chunkId,
      hashVector("x", Dim),
      meta
    ))).fold(e => fail(e.toString), identity)
    assertEquals(
      out.outcomes(u.chunkId).asInstanceOf[scholarchain.storage.vectors.KeyOutcome.Rejected].code,
      RejectCode.ExistingConflict
    )
  }

  test("backlog bound: a call above maxEnqueuePerRun is refused whole; the run budget is shared") {
    val env = new Env(maxEnqueue = 5)
    assert(env.enqueuer.enqueue(GraphRun, Model, profiles(6)).left.exists(
      _.isInstanceOf[StorageError.LimitExceeded]
    ))
    assertEquals(env.queue.sendRequests, 0)
    val first =
      env.enqueuer.enqueue(GraphRun, Model, profiles(4)).fold(e => fail(e.toString), identity)
    assertEquals(first.enqueued, 4)
    val more = (10 until 13).toVector.map(i =>
      unit(r(1), "researcher-profile", s"Extra $i.", Vector(r(1)))
    )
    val second = env.enqueuer.enqueue(GraphRun, Model, more).fold(e => fail(e.toString), identity)
    assertEquals((second.enqueued, second.budgetRefused), (0, 3))
    assert(env.rejects.all.count(_.codes == Vector(RejectCode.BudgetExhausted)) == 3)
    val last =
      env.enqueuer.enqueue(GraphRun, Model, more.take(1)).fold(e => fail(e.toString), identity)
    assertEquals(last.enqueued, 1)
    assertEquals(env.ledger.budget(GraphRun), Right(Some((5L, 5L))))
    assertEquals(env.queue.contents(QueueUrl).size, 5)
  }

  test("units without provenance, of another run, of unknown types, or conflicting are rejected") {
    val env = new Env
    val good = profiles(1).head
    val noProv = good.copy(provenance = null)
    val foreign = profiles(1, OtherRun).head
    val unknownType = unit(r(2), "free-text", "Free text.", Vector(r(2)))
    val badHash = good.copy(text = good.text + " tampered")
    val a = unit(r(3), "researcher-profile", "Same key A.", Vector(r(3)))
    val conflicting =
      a.copy(evidenceRefs = Vector(r(3), r(4)).sorted(scholarchain.core.ids.IdOrdering))
    val rep = env.enqueuer.enqueue(
      GraphRun,
      Model,
      Vector(noProv, foreign, unknownType, badHash, a, conflicting)
    )
      .fold(e => fail(e.toString), identity)
    assertEquals((rep.enqueued, rep.rejected), (0, 6))
    assertEquals(
      env.rejects.all.map(_.codes.head),
      Vector(
        RejectCode.MissingProvenance,
        RejectCode.RunMismatch,
        RejectCode.ContractViolation,
        RejectCode.ContractViolation,
        RejectCode.ConflictingDuplicate,
        RejectCode.ConflictingDuplicate
      )
    )
    assertEquals(env.objects.writeCount, 0)
    assert(env.enqueuer.enqueue(GraphRun, "bad model", Vector(good)).isLeft)
  }

  test("at-least-once delivery: duplicate deliveries and lost deletes never re-embed or rewrite") {
    val env = new Env
    val units = profiles(4)
    env.enqueuer.enqueue(GraphRun, Model, units)
    // A resend after an enqueuer crash: a second SQS message with the same work.
    val firstBody = env.queue.contents(QueueUrl).head._2
    env.queue.sendBatch(QueueUrl, Vector(OutgoingMessage("dup", firstBody)))
    // A concurrent consumer receives one message, which SQS delivers again (it stays visible).
    env.queue.injectDuplicateDeliveries(1)
    val rogue = env.queue.receive(QueueUrl, 1, 0, VisibilitySeconds).toOption.get.head
    // One successful delete leaves a copy that comes back after its visibility timeout.
    env.queue.injectLostDeletes(1)
    val first = drain(env, env.worker(), env.embedder())
    assertEquals((first.received, first.written, first.embedCalls), (5, 4, 4))
    // The resent copy is processed once and deleted once its work finished.
    assertEquals((first.duplicates, first.deleted), (1, 5))
    // The concurrent consumer's handle is stale now: its delete succeeds and deletes nothing more.
    assertEquals(
      env.queue.deleteBatch(QueueUrl, Vector("r0" -> rogue.receiptHandle)).map(_.deleted),
      Right(Set("r0"))
    )
    // The surviving copy reappears once its visibility timeout passes.
    env.clock.now += (VisibilitySeconds + 1) * 1000L
    assertEquals(env.queue.contents(QueueUrl).size, 1)
    val second = drain(env, env.worker(), env.embedder())
    assertEquals(
      (second.received, second.duplicates, second.embedCalls, second.deleted),
      (1, 1, 0, 1)
    )
    assertEquals(env.vectors.vectorWriteCount, 4)
    assertEquals(env.queue.contents(QueueUrl), Vector.empty)
    val summary = env.ledger.summary(GraphRun, 1000).toOption.get
    assertEquals(summary.done, Map(EmbeddingOutcome.Written -> 4))
  }

  test("poison messages go to the dead-letter queue at once and are recorded") {
    val env = new Env
    val units = profiles(2)
    env.enqueuer.enqueue(GraphRun, Model, units)
    val good = EmbeddingWorkMessage.decode(env.queue.contents(QueueUrl).head._2).toOption.get
    val missingText = EmbeddingWorkMessage.of(
      GraphRun,
      good.indexName,
      good.documentType,
      unit(r(5), "researcher-profile", "Never stored.", Vector(r(5))).chunkId,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/never.json",
      scholarchain.core.ids.ContentHash.ofText("Never stored."),
      Model
    ).toOption.get
    // A valid message whose document type is not stored in the index it names.
    val misrouted = EmbeddingWorkMessage.of(
      GraphRun,
      "paper-abstract-v1",
      good.documentType,
      good.chunkId,
      good.textRef,
      good.textHash,
      Model
    ).toOption.get
    val wrongModel = EmbeddingWorkMessage.of(
      GraphRun,
      good.indexName,
      good.documentType,
      good.chunkId,
      good.textRef,
      good.textHash,
      "other.model-v1"
    ).toOption.get
    env.queue.sendBatch(
      QueueUrl,
      Vector(
        OutgoingMessage("p0", "not json at all"),
        OutgoingMessage("p1", s"""{"runId":"$GraphRun","schemaVersion":"embedding-work-v1"}"""),
        OutgoingMessage("p2", EmbeddingWorkMessage.encode(missingText)),
        OutgoingMessage("p3", EmbeddingWorkMessage.encode(misrouted)),
        OutgoingMessage("p4", EmbeddingWorkMessage.encode(wrongModel))
      )
    )
    val report = drain(env, env.worker(), env.embedder())
    assertEquals(report.written, 2)
    assertEquals(report.deadLetteredMoved, 5)
    assertEquals(env.queue.contents(QueueUrl), Vector.empty)
    assertEquals(env.queue.contents(DlqUrl).size, 5)
    val codes = env.rejects.all.map(_.codes.head)
    assertEquals(
      codes.toSet,
      Set(
        RejectCode.MalformedMessage,
        RejectCode.TextMismatch,
        RejectCode.ContractViolation,
        RejectCode.ModelMismatch
      )
    )
    // Everything with a readable run ID is in that run's ledger; the unparseable body is not.
    val summary = env.ledger.summary(GraphRun, 1000).toOption.get
    assertEquals(summary.deadLettered, Map(DeadLetterRoute.Moved -> 4))
  }

  test("a missing text object is TEXT_MISSING and dead-lettered") {
    val env = new Env
    val u = profiles(1).head
    env.enqueuer.enqueue(GraphRun, Model, Vector(u))
    val m = EmbeddingWorkMessage.decode(env.queue.contents(QueueUrl).head._2).toOption.get
    val other = profiles(2).last
    // The exact location of another chunk's document in this run, which was never stored.
    val moved = EmbeddingWorkMessage.of(
      GraphRun,
      m.indexName,
      m.documentType,
      other.chunkId,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$GraphRun/${other.chunkId}.json",
      other.textHash,
      Model
    ).toOption.get
    env.queue.sendBatch(QueueUrl, Vector(OutgoingMessage("x", EmbeddingWorkMessage.encode(moved))))
    drain(env, env.worker(), env.embedder())
    assert(
      env.rejects.all.exists(_.codes == Vector(RejectCode.TextMissing)),
      env.rejects.all.toString
    )
  }

  test(
    "transient failures leave the message: retries are recorded, then SQS redrives it to the DLQ"
  ) {
    val env = new Env
    val u = profiles(1).head
    env.enqueuer.enqueue(GraphRun, Model, Vector(u))
    val flaky =
      TextEmbedder.of(Model, Dim)(_ => Left(EmbedFailure.Transient("ThrottlingException")))
    (1 to MaxReceives).foreach { i =>
      val rep = drain(env, env.worker(), flaky)
      assertEquals((rep.received, rep.retriedLater, rep.deleted), (1, 1, 0), s"receive $i")
      assertEquals(rep.deadLetteredRedrive, if (i == MaxReceives) 1 else 0)
      env.clock.now += (VisibilitySeconds + 1) * 1000L
    }
    // The next receive exceeds maxReceiveCount: the fake (as SQS) moves it to the DLQ.
    val after = drain(env, env.worker(), env.embedder())
    assertEquals((after.received, after.written), (0, 0))
    assertEquals(env.queue.contents(QueueUrl), Vector.empty)
    assertEquals(env.queue.contents(DlqUrl).map(_._3), Vector(MaxReceives))
    val work = EmbeddingWorkId.of(GraphRun, "researcher-profile-v1", u.chunkId, u.textHash, Model)
    assertEquals(
      env.ledger.attempts(GraphRun, work, 10),
      Right((1 to MaxReceives).toVector.map(i => (i, RejectCode.TransientFailure, true)))
    )
    val summary = env.ledger.summary(GraphRun, 1000).toOption.get
    assertEquals((summary.failedAttempts, summary.retryableAttempts), (MaxReceives, MaxReceives))
    assertEquals(summary.deadLettered, Map(DeadLetterRoute.Redrive -> 1))
    assertEquals(env.vectors.vectorWriteCount, 0)
  }

  test("a transient failure followed by success: one retry recorded, vector written once") {
    val env = new Env
    env.enqueuer.enqueue(GraphRun, Model, profiles(3))
    env.vectors.injectFailures(Vector.fill(4)(StorageError.Throttled("SlowDown"))*)
    val first = drain(env, env.worker(), env.embedder())
    assertEquals((first.written, first.retriedLater), (0, 3))
    env.clock.now += (VisibilitySeconds + 1) * 1000L
    val second = drain(env, env.worker(), env.embedder())
    assertEquals(second.written, 3)
    val summary = env.ledger.summary(GraphRun, 1000).toOption.get
    assertEquals((summary.retryableAttempts, summary.doneTotal), (3, 3))
  }

  test(
    "the embedder's dimension is checked against the index before receiving; wrong vectors are dead-lettered"
  ) {
    val env = new Env
    env.enqueuer.enqueue(GraphRun, Model, profiles(2))
    val wide = env.worker().run(env.embedder(dims = 8))
    assert(wide.left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.queue.receiveRequests, 0)
    val liar = TextEmbedder.of(Model, Dim)(in => Right(hashVector(in.text, Dim + 1)))
    val rep = drain(env, env.worker(), liar)
    assertEquals((rep.deadLetteredMoved, rep.written), (2, 0))
    assert(env.rejects.all.forall(_.codes == Vector(RejectCode.DimensionMismatch)))
    val refusing = TextEmbedder.of(Model, Dim)(_ => Left(EmbedFailure.Permanent("input too long")))
    env.enqueuer.enqueue(
      GraphRun,
      Model,
      Vector(unit(r(1), "researcher-profile", "Long.", Vector(r(1))))
    )
    assertEquals(drain(env, env.worker(), refusing).deadLetteredMoved, 1)
    assert(env.rejects.all.exists(_.codes == Vector(RejectCode.EmbedRejected)))
  }

  test(
    "worker bounds: max messages, max duration, and at most `concurrency` embedding calls at once"
  ) {
    val env = new Env(receiveBatch = 10)
    env.enqueuer.enqueue(GraphRun, Model, profiles(25))
    val capped = drain(env, env.worker(maxMessages = 7), env.embedder())
    assertEquals((capped.received, capped.written, capped.stoppedBy), (7, 7, "max-messages"))
    // Each embedding call advances the clock by 1 s; the session stops receiving after 2.5 s.
    val slowClock = TextEmbedder.of(Model, Dim) { in =>
      env.clock.synchronized(env.clock.now += 1000L)
      Right(hashVector(in.text, Dim))
    }
    val timed = drain(env, env.worker(maxDurationMs = 2500L, concurrency = 1), slowClock)
    assertEquals(timed.stoppedBy, "max-duration")
    assertEquals(timed.received, 10)
    // Concurrency: the remaining 8 messages arrive in one receive; with concurrency 3 their embed
    // calls run in generations of 3, 3 and 2 that are each fully in flight at once (bound reached)
    // and never more than 3 at a time (bound kept), without any timing assumption.
    val probe = new RendezvousEmbedder(Model, Dim, bound = 3, total = 8)
    val par = drain(env, env.worker(concurrency = 3), probe.embedder)
    assertEquals((par.written, par.receiveRequests, probe.calls), (8, 2, 8))
    assertEquals(probe.failures.get(), 0)
    assertEquals(probe.peak.get(), 3)
    assertEquals(probe.threads.size, 3)
    assertEquals(env.vectors.size(vectorBucket, "researcher-profile-v1"), 25)
  }

  test("queue verification: the redrive policy and DLQ retention must match the bounds") {
    val env = new Env
    assertEquals(EmbeddingQueueVerification.verify(env.queue, env.bounds), Right(()))
    val wrongMax = queueBounds(queueConfig(maxReceives = MaxReceives + 1))
    assert(EmbeddingQueueVerification.verify(env.queue, wrongMax).left.exists(
      _.isInstanceOf[StorageError.Conflict]
    ))
    val q = new scholarchain.storage.queue.InMemoryMessageQueue(env.clock)
    q.createQueue(DlqUrl, 60, 3600, 1048576, None)
    q.createQueue(QueueUrl, 60, 345600, 1048576, Some(DlqUrl -> MaxReceives))
    assert(EmbeddingQueueVerification.verify(q, env.bounds).left.exists(
      _.message.contains("dead-letter retention")
    ))
  }

  test("metadata carries community, window, facets and the chunk ordinal of chunked text") {
    val env = new Env
    val profile = unit(
      r(1),
      "researcher-profile",
      "Profile with community.",
      Vector(r(0), r(1), "openalex:T10"),
      community = Some("community:x")
    )
    val abstractChunk =
      unit(
        "dblp:conf/test/p1",
        "paper-abstract",
        "First abstract chunk.",
        Vector(r(2)),
        window = None,
        ordinal = Some(0)
      )
    env.enqueuer.enqueue(GraphRun, Model, Vector(profile, abstractChunk))
    drain(env, env.worker(), env.embedder())
    val pm = VectorMetadata.fromWire(
      env.vectors.getVectors(
        vectorBucket,
        "researcher-profile-v1",
        Vector(profile.chunkId)
      ).toOption.get.head.metadata
    ).toOption.get
    assertEquals(pm.communityId, Some("community:x"))
    assertEquals(pm.topicIds, Vector("openalex:T10"))
    assertEquals(pm.window, Some(StorageFixtures.Window))
    val am = VectorMetadata.fromWire(
      env.vectors.getVectors(
        vectorBucket,
        "paper-abstract-v1",
        Vector(abstractChunk.chunkId)
      ).toOption.get.head.metadata
    ).toOption.get
    assertEquals((am.chunkOrdinal, am.documentType, am.window), (Some(0), "paper-abstract", None))
  }

  // ---- queue verification on the worker path (finding 5) ---------------------------------------

  /** A queue pair like the fixture's, with a chosen redrive and DLQ retention. */
  private def queuesWith(
      env: Env,
      redrive: Option[(String, Int)],
      dlqRetention: Int = 1209600
  ): scholarchain.storage.queue.InMemoryMessageQueue = {
    val q = new scholarchain.storage.queue.InMemoryMessageQueue(env.clock)
    val otherDlq = "https://sqs.us-east-1.amazonaws.com/123456789012/sc-other-dlq"
    q.createQueue(DlqUrl, VisibilitySeconds, dlqRetention, 1048576, None)
    q.createQueue(otherDlq, VisibilitySeconds, 1209600, 1048576, None)
    q.createQueue(QueueUrl, VisibilitySeconds, 345600, 1048576, redrive)
    // The same work messages the enqueuer put on the fixture queue.
    val bodies = env.queue.contents(QueueUrl).map(_._2)
    q.sendBatch(QueueUrl, bodies.zipWithIndex.map { case (b, i) => OutgoingMessage(s"m$i", b) })
    q
  }

  test("the worker verifies the queues before its first receive and refuses to run on a mismatch") {
    val env = new Env
    env.enqueuer.enqueue(GraphRun, Model, profiles(2))
    val otherDlq = "https://sqs.us-east-1.amazonaws.com/123456789012/sc-other-dlq"
    Vector(
      "maxReceiveCount differs from embeddingQueue.maxReceiveCount" ->
        queuesWith(env, Some(DlqUrl -> (MaxReceives + 1))),
      "no redrive policy" -> queuesWith(env, None),
      "redrive to another dead-letter queue" -> queuesWith(env, Some(otherDlq -> MaxReceives)),
      "dead-letter retention not longer than the queue's" ->
        queuesWith(env, Some(DlqUrl -> MaxReceives), dlqRetention = 345600)
    ).foreach { case (what, q) =>
      val res = env.worker(on = q).run(env.embedder())
      assert(res.left.exists(_.isInstanceOf[StorageError.Conflict]), s"$what: $res")
      // Nothing was received, embedded, written or deleted.
      assertEquals(q.receiveRequests, 0, what)
      assertEquals(q.contents(QueueUrl).map(_._3), Vector(0, 0), what)
    }
    assertEquals(env.embedCalls.get(), 0)
    assertEquals(env.vectors.vectorWriteCount, 0)
    // A transient failure of the attribute read is retried; matching queues are then processed.
    env.queue.injectFailures(StorageError.Throttled("RequestThrottled"))
    val ok = drain(env, env.worker(), env.embedder())
    assertEquals((ok.written, ok.embedCalls), (2, 2))
  }

  // ---- run-scoped metadata of unchanged text (finding 6) ---------------------------------------

  /** Researcher profiles of one run in one community; texts and keys do not depend on either. */
  private def communityProfiles(n: Int, run: String, community: String): Vector[TextUnit] =
    (0 until n).toVector.map(i =>
      unit(
        r(i),
        "researcher-profile",
        s"Stable profile text $i.",
        Vector(r(i)),
        run = run,
        community = Some(community)
      )
    )

  private def communityFilter(community: String, run: String): VectorQueryFilters =
    VectorQueryFilters.none.copy(communityId = Some(community), runId = Some(run))

  private def search(env: Env, text: String, filters: VectorQueryFilters) =
    new SemanticRetrieval(new VectorReader(env.vectors, vectorBucket, 10), env.texts)
      .search(spec(env), hashVector(text, Dim), 10, filters)
      .fold(e => fail(e.toString), identity)

  test(
    "a later run with identical text and new community and run: metadata refreshed, zero embed calls"
  ) {
    val env = new Env
    val first = communityProfiles(4, GraphRun, "comm-a")
    env.enqueuer.enqueue(GraphRun, Model, first)
    assertEquals(drain(env, env.worker(), env.embedder()).written, 4)
    val dataBefore = first.map(u => env.storedData(u.chunkId))
    val refsBefore = first.map(u => env.storedMeta(u.chunkId).textRef)
    val calls = env.embedCalls.get()

    val second = communityProfiles(4, OtherRun, "comm-b")
    assertEquals(second.map(_.chunkId), first.map(_.chunkId))
    val rep = env.enqueuer.enqueue(OtherRun, Model, second).fold(e => fail(e.toString), identity)
    assertEquals(
      (rep.metadataRefreshed, rep.skippedUnchanged, rep.enqueued, rep.rejected),
      (4, 0, 0, 0)
    )
    // No message, no embedding call, no worker needed; the stored vectors are the same floats.
    assertEquals(env.queue.contents(QueueUrl), Vector.empty)
    assertEquals(env.embedCalls.get(), calls)
    assertEquals(second.map(u => env.storedData(u.chunkId)), dataBefore)
    second.foreach { u =>
      val m = env.storedMeta(u.chunkId)
      assertEquals(
        (m.runId, m.communityId, m.textHash, m.modelVersion),
        (
          OtherRun,
          Some("comm-b"),
          u.textHash,
          Model
        )
      )
      assertEquals(
        m.textRef,
        s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$OtherRun/${u.chunkId}.json"
      )
    }
    // Filters on the new run's facets find every vector and resolve the new run's documents.
    val fresh = search(env, second(2).text, communityFilter("comm-b", OtherRun))
    assertEquals(fresh.hits.map(_.key).toSet, second.map(_.chunkId).toSet)
    assertEquals(fresh.hits.head.key, second(2).chunkId)
    assertEquals(fresh.unresolved, Vector.empty)
    fresh.hits.foreach { h =>
      assertEquals((h.document.runId, h.document.communityId), (OtherRun, Some("comm-b")))
      assertEquals(h.document.provenance.runId, h.metadata.runId)
    }
    // The first run's facets no longer match; its documents stay and still resolve for evidence.
    assertEquals(
      search(env, second(2).text, communityFilter("comm-a", GraphRun)).hits,
      Vector.empty
    )
    first.zip(refsBefore).foreach { case (u, ref) =>
      assertEquals(
        env.texts.resolve(ref, u.chunkId, spec(env).indexName, GraphRun, u.textHash)
          .map(d => (d.runId, d.communityId)),
        Right((GraphRun, Some("comm-a")))
      )
    }
    // The RunLedger of the later run records the refreshes as a distinct outcome.
    val summary = env.ledger.summary(OtherRun, 100).fold(e => fail(e.toString), identity)
    assertEquals(summary.done, Map(EmbeddingOutcome.MetadataRefreshed -> 4))
    assertEquals((summary.claimed, summary.sent), (0, 0))
    // A rerun of the later run finds the metadata current: unchanged, nothing written.
    val writes = env.vectors.vectorWriteCount
    val again = env.enqueuer.enqueue(OtherRun, Model, second).fold(e => fail(e.toString), identity)
    assertEquals((again.skippedUnchanged, again.metadataRefreshed, again.enqueued), (4, 0, 0))
    assertEquals(env.vectors.vectorWriteCount, writes)
  }

  test(
    "a later run with changed text still gets a new key and is embedded; another model conflicts"
  ) {
    val env = new Env
    env.enqueuer.enqueue(GraphRun, Model, communityProfiles(2, GraphRun, "comm-a"))
    drain(env, env.worker(), env.embedder())
    val changed = unit(
      r(0),
      "researcher-profile",
      "Stable profile text 0, now revised.",
      Vector(r(0)),
      run = OtherRun,
      community = Some("comm-b")
    )
    val rep = env.enqueuer.enqueue(OtherRun, Model, Vector(changed))
      .fold(e => fail(e.toString), identity)
    assertEquals((rep.enqueued, rep.metadataRefreshed), (1, 0))
    val calls = env.embedCalls.get()
    assertEquals(drain(env, env.worker(), env.embedder()).written, 1)
    assertEquals(env.embedCalls.get(), calls + 1)
    assertEquals(env.vectors.size(vectorBucket, spec(env).indexName), 3)
    // The same text under another model is never refreshed: the index binding refuses it first,
    // and a direct refresh of the key under that model is EXISTING_CONFLICT.
    assert(env.enqueuer.enqueue(OtherRun, "cohere.embed-v4:0", Vector(changed)).left.exists(
      _.isInstanceOf[StorageError.Conflict]
    ))
    val m = env.storedMeta(changed.chunkId)
    val res = env.writer(spec(env)).refreshDetailed(Vector(
      changed.chunkId -> m.copy(modelVersion = "cohere.embed-v4:0", communityId = Some("comm-c"))
    )).fold(e => fail(e.toString), identity)
    assertEquals(
      res.outcomes(changed.chunkId),
      scholarchain.storage.vectors.KeyOutcome.Rejected(
        RejectCode.ExistingConflict,
        "embedding model version differs; vectors are never overwritten"
      )
    )
    assertEquals(env.storedMeta(changed.chunkId), m)
  }

  test(
    "two runs' messages for one key in one batch: embedded once, then refreshed to the later run"
  ) {
    val env = new Env
    val first = communityProfiles(3, GraphRun, "comm-a")
    val second = communityProfiles(3, OtherRun, "comm-b")
    // Both runs enqueue before any worker ran: both see Absent and send a message per unit.
    assertEquals(env.enqueuer.enqueue(GraphRun, Model, first).map(_.enqueued), Right(3))
    assertEquals(env.enqueuer.enqueue(OtherRun, Model, second).map(_.enqueued), Right(3))
    val rep = drain(env, env.worker(), env.embedder())
    assertEquals((rep.received, rep.embedCalls), (6, 3))
    assertEquals((rep.written, rep.metadataRefreshed, rep.deadLetteredMoved), (3, 3, 0))
    assertEquals(env.queue.contents(QueueUrl), Vector.empty)
    // Receive order decides: the later run's metadata is current, and its filters find the hits.
    second.foreach(u => assertEquals(env.storedMeta(u.chunkId).runId, OtherRun))
    val hits = search(env, second(1).text, communityFilter("comm-b", OtherRun)).hits
    assertEquals(hits.map(_.key).toSet, second.map(_.chunkId).toSet)
    assertEquals(
      env.ledger.summary(GraphRun, 100).map(_.done),
      Right(Map(EmbeddingOutcome.Written -> 3))
    )
    assertEquals(
      env.ledger.summary(OtherRun, 100).map(_.done),
      Right(Map(EmbeddingOutcome.MetadataRefreshed -> 3))
    )
  }
}

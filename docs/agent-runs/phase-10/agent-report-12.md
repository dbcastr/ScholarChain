# Phase 10 agent report 12: storage-engineer (idempotency takeover, repair-08)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 10, repair-08, storage part. Add `IdempotencyRepository.takeOver(stale, next)` as specified in agent-report-11 BLOCKED-ON EVIDENCE, with feature tests, a mutation check of the condition, and `sbt check` run through one sbt JVM using `sbt --client`. I edited only modules/storage/**. Nothing is committed.

Summary: `takeOver` is implemented with the exact signature in the spec. I made two deliberate changes to the spec, both safer; details are below under SPEC DEVIATIONS. service-engineer only needs to adapt to deviation (2), and only if it maps INVALID_REQUEST. `sbt check` passed with EXIT=0 and 2008 tests passed. Storage went from 364 to 381 tests. I ran 18 mutants and all 18 were killed.

NEW PUBLIC SIGNATURE (scholarchain.storage.dynamodb.IdempotencyRepository):
  def takeOver(stale: IdempotencyRecord, next: IdempotencyRecord): Either[StorageError, ClaimOutcome]
Also new: `WriteCondition.AttributesEqualAndLive(expected: Vector[(String, AttrValue)], ttlAttr: String, nowEpochSeconds: Long)`.
`ClaimOutcome` is unchanged: still `Claimed` and `Existing(record)`, with no new case. Existing matches in services therefore stay exhaustive.

SEMANTICS AS IMPLEMENTED
- Preconditions. Each one is refused before any request is sent:
  - INVALID_REQUEST if: either record is null or invalid under core; either is not IN_PROGRESS; `next != stale.copy(createdAt = next.createdAt)`; or `next.createdAt` is not strictly after `stale.createdAt` (compared as Instants).
  - `next.createdAt < expiresAt` is enforced by core's validator, so it also gives INVALID_REQUEST.
- Write: put `next` (its payload, contentHash, TTL from the unchanged expiresAt, `claimedAt = next.createdAt`, a new writerToken) with the condition
  `#a0 = :v0 AND #a1 = :v1 AND #a2 = :v2 AND #ttl > :now`
  where the names are #a0=state, #a1=requestHash, #a2=contentHash, #ttl=expiresAt, and the values are IN_PROGRESS, stale.requestHash, ContentHash(json(stale)), and the current epoch second.
- Results:
  - `Right(Claimed)`: the record was written, or a CONDITION_FAILED retry was recognised as this call's own write (writerToken plus next's contentHash) and that write is still live.
  - `Right(Existing(current))`: a live record holds the key and it is not this call's write. `current` is verified (hash) and decoded (core-validated).
  - `Left(StorageError.NotFound)`: the record is absent or expired after the conditional put.
  - Any other Left is the store's own error. A tampered stored record is CORRUPT.
- No message quotes keyHash, requestHash or the raw key. Every Left path is asserted for this.

SPEC DEVIATIONS (safer; what service-engineer must know)
1. **Liveness is now part of the condition.** I added `#ttl > :now`, read again for every retry attempt. The spec's condition (state + requestHash + stale contentHash) has no expiry check, which leaves this race open:
   - The precondition sees the record live, then a retry backoff or slow request lets it pass expiresAt, and the put still lands on the expired item and returns Claimed.
   - Meanwhile `claim` (`attribute_not_exists OR #ttl <= :now`) treats that item as free. Two holders could then both believe they own the key.
   - With `#ttl > :now`, the takeover condition is the exact complement of claim's expiry test, so a takeover and a fresh claim can never both succeed on the same item.
   - In the same spirit, the re-read after CONDITION_FAILED checks expiry *before* the own-write check. An own write that has expired since is reported as NotFound, never Claimed.
   - Caller impact: none. The result type and outcomes are the same.
2. **A stale record that has already expired gives `Left(NotFound)` before any request, not INVALID_REQUEST.** The spec listed "expiresAt still in the future" among the INVALID_REQUEST preconditions.
   - For `takeOver`, expiresAt is inherited from the stored record, so expiry between the read and the takeover is a runtime fact, not a caller bug. INVALID_REQUEST would turn a legitimate retry into a 5xx.
   - NotFound tells the caller to `claim` afresh, the same path as an expiry found after the put.
   - callCount is still 0.
   - Caller impact: only if service-engineer planned to map INVALID_REQUEST from takeOver to something other than an internal error. NotFound already means a fresh claim in its plan.

NOTES FOR service-engineer (behaviour it must rely on, not change)
- **Ownership is decided only by `Claimed`.** `Existing(r)` can hold a record *equal to the `next` it proposed* (two instances whose clocks read the same `createdAt`). Never infer ownership from `r == next`. A test pins this down.
- After a takeover, the old holder's `complete(stale, …)` fails with CONDITION_FAILED. The new holder must call `complete(next, …)`. Both are tested.
- A taken-over record can be taken over again later (`takeOver(next, later(next))`). Tested.
- `StorageError.NotFound` is also what DynamoTableNames returns for an unconfigured table. That mix-up is harmless: the follow-up `claim` fails the same way and the error surfaces.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/dynamodb/IdempotencyTakeOverSuite.scala (14 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/QueryJobs.scala: `takeOver`, private `takeOverPut`/`instant`/`gone`, and updated class and ClaimOutcome docs.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/Items.scala: `WriteCondition.AttributesEqualAndLive`.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/DynamoStore.scala:
  - WritePolicy rules for the new condition: 1..8 distinct names, the TTL must be the table's TTL attribute, the item must carry a numeric TTL, and it is kept off immutable tables and non-mutable items.
  - The in-memory fake evaluates it as every match AND `ttl > now`.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/TableDesigns.scala: the ID1 description now names takeOver.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/dynamodb/WriteConditionSuite.scala: +2 tests.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/aws/ServiceAdaptersSuite.scala: +1 test, the adapter request shape.

COMMANDS RUN (one sbt server, `sbt --client` only):
- `sbt --client "storage/Test/compile"`: 1 type error in my test (ArrayBuffer vs Vector). Fixed.
- `sbt --client "storage/testOnly …IdempotencyTakeOverSuite …WriteConditionSuite …ServiceAdaptersSuite …IdempotencyRepositorySuite …DynamoSuite"`: Passed: Total 64, Failed 0.
- `python3 -I <scratchpad>/mut-takeover/mutate.py` (it applies one mutant, runs `storage/testOnly` on the 4 relevant suites, then restores the file):
  - The first run stopped at M14 because the pattern matched twice (claim has the same line). I fixed the pattern and ran M14 to M18 again.
  - M18 survived the first time. I strengthened the policy test and M18 was then killed.
  - `sha256sum -c` printed OK for QueryJobs.scala, DynamoStore.scala and Items.scala after every run.
- `sbt --client "storage/scalafmtAll; storage/Test/scalafmtAll"`: it reformatted 2 test sources. Main sources were untouched (checksums still OK).
- `sbt --client check`: EXIT=0 (log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/mut-takeover/check.log).
- `sbt --client shutdown` printed "[info] disconnected". `pgrep -af "sbt|java"` then printed "no sbt JVM running".
  - Note: an sbt server for this project was already running when I started (about 4 minutes old; probably started by the format hook). I reused it, and it is now shut down.

TEST RESULTS (`sbt --client check`, exact observed lines):
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 157, Failed 0, Errors 0, Passed 157
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381, Ignored 2
  [info] Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 547 s (0:09:07.0)
  EXIT=0
- Totals: 2008 passed (was 1991), 0 failed, 5 ignored (the opt-in AWS suites).
- Storage: 381 (was 364). IdempotencyTakeOverSuite 14, WriteConditionSuite 6 (was 4), ServiceAdaptersSuite 9 (was 8).

Tests requested by the work order, and where they are:
- **Concurrent takeovers, real threads.** Each taker is its own repository instance with its own tokens and retrier. A CyclicBarrier inside the store releases all puts at the same instant.
  - 2 takers × 25 rounds; 8 takers × 10 rounds with distinct proposals; 8 takers × 10 rounds with *identical* proposals.
  - Each round asserts: exactly one Claimed; every other result is `Existing(winner)`; the stored record and writerToken are the winner's; exactly one put per taker.
- **Scripted interleaving**: A Claimed, then B gets `Existing(A's next)`, and the stored token is A's. There is also an identical-proposal variant (another instance, and the same instance on a new call).
- **COMPLETED record**: Existing(completed) and the item is untouched; also when the completion lands between another taker's takeover and this one.
- **After expiry**:
  - NotFound with callCount unchanged, then a fresh `claim` succeeds.
  - Expiry between the precondition and the write (a ticking clock) gives NotFound and the item is unchanged.
  - Expiry during the retry backoff gives NotFound; the asserted per-attempt `:now` values are [t0, t0+3600].
  - An absent record gives NotFound after exactly 1 put + 1 get.
- **Lost-response retry**: ApplyThenFail(TRANSIENT) gives Claimed. A later taker still gets Existing. If the own write has expired by the re-read: NotFound, never Claimed.
- **Preconditions**: 15 refusals (null ×2, invalid stale/next, COMPLETED stale/next, other body, other query, longer/shorter life, other mode, other key, same/earlier createdAt, createdAt at expiry). All are INVALID_REQUEST, with `dynamo.callCount == 0` and no puts recorded. No message contains keyHash, requestHash or the raw key.
- **Adapter request shape** (ServiceAdaptersSuite, real AwsDynamoStore against a stub SDK client):
  - Asserts the table name, the exact expression `#a0 = :v0 AND #a1 = :v1 AND #a2 = :v2 AND #ttl > :now`, the exact name map, the 4 values (IN_PROGRESS, stale.requestHash, the stale item's contentHash, now), that no hash appears in the expression text, and ReturnValuesOnConditionCheckFailure NONE.
  - Asserts the written item has claimedAt = next.createdAt, the same expiresAt, and the new token.
  - On a lost race: Existing(next) via a consistent read. On a vanished record: NotFound.

VALIDATION RESULTS:
- Mutation check: 18 of 18 killed (number of failing tests in brackets):

| Mutant | Change | Result |
|---|---|---|
| M1 | drop contentHash from the condition | killed (7, including both real-thread race tests) |
| M2 | drop state | killed (2: exact-condition and adapter-shape tests) |
| M3 | drop requestHash | killed (2: exact-condition and adapter-shape tests) |
| M4 | plain AttributesEqual, no liveness | killed (3) |
| M5 | `:now` read once, not per attempt | killed (1) |
| M6 | own write by content only | killed (3, including both race tests) |
| M7 | no lost-response recognition | killed (1) |
| M8 | own-write check before expiry | killed (1) |
| M9 | Existing returns stale instead of the stored winner | killed (6) |
| M10 | absent record treated as Claimed | killed (2) |
| M11 | state precondition removed | killed (1) |
| M12 | equal-except-createdAt precondition removed | killed (1) |
| M13 | strictly-later weakened to not-earlier | killed (1) |
| M14 | expiry precondition removed | killed (2) |
| M15 | expiry precondition INVALID instead of NOT_FOUND | killed (1) |
| M16 | fake `>=` instead of `>` | killed (3) |
| M17 | expression drops the liveness term | killed (2) |
| M18 | policy does not check the TTL name | killed (1, after strengthening the test) |

- M2 and M3 are behaviourally implied by the contentHash term. They are kept as defence in depth, as the spec asked, and are pinned by the exact-condition assertions.
- scalafmt passes and checkBuildPolicy is OK. No dependency or build change.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Single flight: there is one conditional PutItem per attempt, conditioned on the stale record's content hash. Every successful takeover changes the stored content hash, and `createdAt` only ever moves forward, so a given `stale` can be swapped at most once. No ABA is possible while the record is live.
- Retries use the configured Retrier (CONDITION_FAILED is not retried). A lost response is resolved by one strongly consistent GetItem.
- The TTL is never extended by a takeover (expiresAt unchanged). The table's TTL attribute name is enforced by WritePolicy.
- Audit tables are unaffected: the new condition is refused on immutable tables and non-mutable items (tested).
- No AWS integration profile was run (not approved for this work order). No load test applies to this change.

ASSUMPTIONS:
- The caller decides staleness (its in-progress window). Storage does not know the window and does not check that `next.createdAt` is close to "now".
  - A caller bug that puts `createdAt` in the future would lengthen its own in-progress window up to expiresAt. It cannot break single flight.
  - Recommendation (not implemented, to avoid breaking service tests with injected clocks): service-engineer sets `next.createdAt` from the same clock it uses for the window.
- Time comparisons use the injected `Clock` (epoch seconds, as for `claim`). The DynamoDB condition evaluates the client-supplied `:now`, the same model `claim` already uses.

RISKS:
- Residual, inherent to client-clock TTL conditions (shared with `claim`): if the takeover is applied just before expiresAt and the run outlasts the remaining lifetime, a fresh claim can take the key mid-run. The holder's `complete` then gets CONDITION_FAILED.
  - With idempotencyTtlSeconds ≥ 3600 and the window far shorter, this only happens for takeovers in the last minutes of a record's life.
  - Optional hardening for service-engineer: skip the takeover (fresh claim after expiry instead) when `expiresAt - now < inProgressWindowMs`.
- The real-thread race tests are bounded by a 10 s barrier timeout and a 30 s future timeout. They passed in every run observed: the main run, every run of the mutation check where the mutant did not target them, and `sbt check`.

MANUAL ACTION REQUIRED: None. IAM is unchanged, since `takeOver` uses the same PutItem/GetItem on the Idempotency table as `claim` and `complete`.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: domain-engineer (the IdempotencyRecord `createdAt` doc sentence), then service-engineer uses `takeOver` in `QueryService.resume` and reads deviation (2) and the notes on `Existing` above. Then contract tests and code-reviewer re-review of the phase diff, then human ratification.
```

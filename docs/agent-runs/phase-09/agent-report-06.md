# Phase 09 agent report 06: storage-engineer (review finding 1, index side)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE (storage side of finding 1). Storage and every module that does not depend on rag pass. `sbt -batch check` exits 1 because rag no longer compiles against the new read contract, as the work order expected. rag-engineer fixes that next.
OWNER: storage-engineer
WORK ORDER: Phase 09 review-repair, finding 1, storage side (modules/storage/** only). Researchers left out of resolvable candidacy now leave a non-resolvable marker under each of their name keys. The ResearcherNameIndex read contract changed so callers always get markers back with candidates. The fake and the DynamoDB adapter both have integrity checks, and idempotency is kept.

Design:
- **New record `ResearcherNameMarker`** (`researcher-name-marker-v1`, explicitly versioned and validated). There is one marker per (name key, subject), and each is a self-contained EL5 entry.
  - Fields: `nameKey`, `markerId`, `researcherId: Option`, `reason`, `erPolicyVersion`, `erRunId`, `sourceUri`, `provenance`.
  - It holds no display name, source IDs, affiliations or confidence. A test checks the exact JSON key set.
  - `markerId` is the researcher ID for a decoded researcher of the run. For a researcher row refused as a whole it is `row:<sha256 of the row>`, and `researcherId` is then set only if the row's ID is valid.
  - `reason` must be one of: NOT_ACCEPTED, DECISIONS_INCOMPLETE, CONFLICTING_DUPLICATE, OVERSIZE, EXISTING_CONFLICT, RUN_MISMATCH, POLICY_MISMATCH, CONTRACT_VIOLATION, MISSING_PROVENANCE, MALFORMED_ROW.
  - Provenance: `runId == erRunId`, `sourceRecordIds` contains `markerId`, `contentHash` is required, and `sources` are the excluded record's own source datasets.
- **Key layout.** Partition `N#<nameKey>`, sort key `<policy>#<erRun>#!<markerId>`, itemKind NAME_MARKER, plus `markerJson` and `contentHash`. `!` (0x21) sorts below every researcher ID (`orcid:`, `sc-researcher:`). So the single EL5 begins_with Query returns markers first and then candidates. A page that holds any candidate has therefore already returned every marker of that name.
- **Which exclusions leave markers:**
  - decided by the builder for a decoded researcher: NOT_ACCEPTED, DECISIONS_INCOMPLETE, CONFLICTING_DUPLICATE (a tainted mention, or several differing records with one ID; the keys are the union of their names), OVERSIZE, and a candidate that fails validation;
  - row markers: researcher rows of another run or policy, and rows that do not decode or validate but still have a readable `displayName` or `nameVariants`;
  - decided at write time: a candidate refused as EXISTING_CONFLICT or OVERSIZE (item limit), and a conflicting name entry.
- **What cannot produce a marker:**
  - an unreadable row, a row without a readable name, a decision for an unknown researcher (MISSING_ENDPOINT), and a name with no key or a key over 512 bytes. All of these stay counted in the reject report.
  - an excluded row whose names have keys but whose `provenance.sources` cannot be read. It gets an extra reject with the new code MARKER_UNAVAILABLE; provenance is never defaulted.
- **Key bound.** An excluded researcher with more than `NameIndexBounds.HardMaxMarkerKeys` (1000) keys makes the whole build fail with LIMIT_EXCEEDED, so no researcher is ever partly marked.
- **Write order:**
  1. build markers;
  2. candidates;
  3. markers for refused candidates;
  4. name entries.
  So no name entry is visible before the markers of its name.

FILES CREATED: none (all touched files already existed in the Phase 9 working tree)
FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/ResearcherNameIndex.scala: ResearcherNameMarker, ResearcherNameLookup, marker keys and items in NameIndexKeys, new trait contract, DynamoDB marker reads and verification, in-memory fake with markers.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/ResearcherNameIndexLoader.scala: builder markers, HardMaxMarkerKeys, NameIndexBuild.markers, NameIndexLoadReport.markersCreated/markersUnchanged, writer order and write-time markers.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/common/Rejected.scala: RejectCode.MarkerUnavailable.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/TableDesigns.scala: EL5 description (markers first, and they count toward Limit).
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/ResearcherNameIndexSuite.scala: existing tests adapted; 7 new tests (16 to 23).
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/StorageComponentsSuite.scala: one assertion adapted to the lookup result.

NEW PUBLIC SIGNATURES RAG MUST ADOPT (package scholarchain.storage.dynamodb):
trait ResearcherNameIndex {
  def erPolicyVersion: String
  def erRunId: String
  def candidatesByName(nameKey: String, limit: Int): Either[StorageError, ResearcherNameLookup]   // CHANGED
  def candidateById(researcherId: String): Either[StorageError, Option[ResearcherNameCandidate]]  // unchanged
}
final case class ResearcherNameLookup(nameKey: String, limit: Int,
    candidates: Vector[ResearcherNameCandidate], markers: Vector[ResearcherNameMarker]) {
  def entryCount: Int          // candidates.size + markers.size
  def possiblyMore: Boolean    // entryCount >= limit (markers count toward the page)
  def contested: Boolean       // markers.nonEmpty -> the name must be AMBIGUOUS
  def mayResolve: Boolean      // candidates.nonEmpty && !contested && !possiblyMore
}
final case class ResearcherNameMarker(schemaVersion: String, nameKey: String, markerId: String,
    researcherId: Option[String], reason: String, erPolicyVersion: String, erRunId: String,
    sourceUri: String, provenance: Provenance)
object ResearcherNameMarker { val SchemaVersion = "researcher-name-marker-v1"; val RowPrefix = "row:"
  val Reasons: Set[String]; def rowMarkerId(rowPayloadHash: String): String; def isRowMarkerId(id: String): Boolean
  def forCandidate(c: ResearcherNameCandidate, nameKey: String, reason: String): ResearcherNameMarker }
object InMemoryResearcherNameIndex {
  def apply(candidates: Vector[ResearcherNameCandidate], erPolicyVersion: String, erRunId: String,
      markers: Vector[ResearcherNameMarker] = Vector.empty): Either[StorageError, InMemoryResearcherNameIndex] }
// scholarchain.storage.loaders
final case class NameIndexBuild(candidates: Vector[ResearcherNameCandidate], markers: Vector[ResearcherNameMarker], rejects: Vector[RejectedRecord])
final case class NameIndexLoadReport(candidatesCreated: Int, candidatesUnchanged: Int, nameEntriesCreated: Int,
    nameEntriesUnchanged: Int, markersCreated: Int, markersUnchanged: Int, rejects: Vector[RejectedRecord])
Notes for rag:
- Treat any marker (`contested`) as AMBIGUOUS, and `possiblyMore` as a full page.
- Do not resolve unless `mayResolve` holds.
- Existing 3-argument calls to `InMemoryResearcherNameIndex(...)` still compile.

COMMANDS RUN:
- `sbt --client` against the server the format hook started: storage/compile, storage/Test/compile, storage/testOnly on ResearcherNameIndexSuite, StorageComponentsSuite and DynamoSuite (66/66 passed), then storage/scalafmtAll, storage/Test/scalafmtAll, storage/scalafmtCheckAll, storage/Test/scalafmtCheckAll and storage/Test/compile. Then `sbt --client shutdown`.
- Six mutation checks. Each was restored from a scratchpad backup, and `diff` confirmed the restore:
  - markResearcher turned off: 11 tests failed;
  - writer skips the build's markers: 9 failed;
  - DynamoDB reader drops markers: 9 failed;
  - in-memory fake sorts markers after candidates: 1 failed;
  - marker hash check skipped: 1 failed;
  - marker name-key binding skipped: 1 failed.
- `sbt -batch check`, run once and alone. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-markers.log
- check aborts at aggregate Test/compile before any test runs. To confirm the non-rag modules, I ran one separate sbt run (not a second check), alone: `sbt -batch "core/test; core2_13/test; hadoop/test; entityResolution/test; sparkAnalytics/test; storage/test"`. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-nonrag-tests.log
- No sbt or java process is running now.

TEST RESULTS:
`sbt -batch check`, exact observed output (complete apart from the sbt startup lines):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[success] Total time: 4 s, completed Nov 3, 2026, 6:47:05 PM
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] compiling 1 Scala source to /home/daniel/Projects/ScholarChain/modules/rag/target/scala-3.3.8/classes ...
[error] -- [E008] Not Found Error: /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/ResearcherResolver.scala:67:49
[error] 67 |    index.candidatesByName(nameKey, limit).map(_.map(NameIndexDirectory.toCandidate))
[error]    |value map is not a member of scholarchain.storage.dynamodb.ResearcherNameLookup
[error] one error found
[error] (rag / Compile / compileIncremental) Compilation failed
[error] Total time: 7 s, completed Nov 3, 2026, 6:47:14 PM
exit=1
markTestRun did not run, as expected.

Non-rag module tests, exact lines in command order:
core (Scala 3)     [info] Passed: Total 288, Failed 0, Errors 0, Passed 288
core2_13           [info] Passed: Total 288, Failed 0, Errors 0, Passed 288
hadoop             [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
entityResolution   [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
sparkAnalytics     [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
storage            [info] Passed: Total 291, Failed 0, Errors 0, Passed 291, Ignored 2
exit=0
Storage went from 284 to 291 tests. The 2 ignored are the opt-in AWS suites.

What fails in rag, and why:
- rag main does not compile. ResearcherResolver.scala:67 (NameIndexDirectory) still maps the result as `Vector[ResearcherNameCandidate]`, but it is now a `ResearcherNameLookup`. Only this first error showed, because compilation stopped in rag main.
- After that is fixed, these rag test sources will also need updating:
  - WorkflowWorld.scala:535-536, a wrapper that implements `candidatesByName`;
  - NameIndexDirectorySuite.scala:70, which uses the result as a Vector;
  - possibly ResearcherDirectory callers.
  The `Left`-only test doubles (ResolverGraphSuite:79, NameIndexDirectorySuite:156) should still type-check.
- `services` and the test projects under `tests/` (contractTests, adversarialTests, integrationTests, endToEndTests) depend on rag, so they could not compile or run. They were not observed.
- The known ModelOutputSuite failure (`maxWorkflowRetries` 5 against core's new range, agent-report-05) could not be observed because rag does not compile. It is still rag-engineer's.

New feature tests (ResearcherNameIndexSuite) cover:
- the mixed-homonym case: B plus a NOT_ACCEPTED marker for A, `contested`, `!mayResolve`, and A's ID sorting after B's;
- every exclusion reason that knows a name, each producing a marker under every key: CONFLICTING_DUPLICATE (differing records), OVERSIZE, RUN_MISMATCH, POLICY_MISMATCH, MISSING_PROVENANCE, CONTRACT_VIOLATION, MALFORMED_ROW, plus NOT_ACCEPTED, DECISIONS_INCOMPLETE and CONFLICTING_DUPLICATE (tainted mention) in the base world, and EXISTING_CONFLICT;
- the no-provenance row giving MARKER_UNAVAILABLE, and an unreadable row giving no marker;
- write-time OVERSIZE;
- markers counting toward the limit and the "possibly more" rule (limits 1, 2 and 3);
- the marker-bound overflow refusing the load with zero writes;
- tampering, all CORRUPT: payload changed without rehash, invalid marker rehashed, wrong nameKey, moved partition, wrong sort key, wrong item kind, foreign run, and a forged marker next to real candidates failing the whole lookup;
- a changed marker giving EXISTING_CONFLICT while the stored marker stays;
- the in-memory fake matching DynamoDB on lookups that include markers, and rejecting bad markers.

VALIDATION RESULTS: scalafmtCheckAll and scalafmtSbtCheck pass in check. checkBuildPolicy is OK. There are no new Cypher or graph templates, and `sbt check` stays AWS-free.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- A rerun of the same load reports (candidates 0/3, entries 0/5, markers 0/3 created/unchanged), writeCount does not change, and the rejects are identical.
- A rerun of the conflicting load reports markers (0 created, 5 unchanged), and writeCount does not change.
- A changed marker for an existing key gives EXISTING_CONFLICT, and the stored marker (NOT_ACCEPTED) stays.
- A changed candidate gives EXISTING_CONFLICT: the stored candidate stays, and both of its keys get EXISTING_CONFLICT markers.
- Lookup limit is 1..50, and markers count toward it.
- At most 1000 marker keys per excluded subject; more refuses the whole load.
- Inputs are still bounded by storageRuntime.load.maxRecords.
- No AWS load test was run (not approved, and no infrastructure exists).

ASSUMPTIONS:
- `researcher-name-index-v1` (the producerVersion) is not bumped, because the index was never committed or ratified. The marker schema has its own version.
- RUN_MISMATCH and POLICY_MISMATCH rows found in a run's researchers dataset are marked under that run. This fails safe: the result is ambiguity, never a silent pick.
- `candidateById` is unchanged. A marked researcher with no candidate returns None. In the EXISTING_CONFLICT case the stored candidate can be returned by ID while its names carry a marker.

RISKS:
- Fail-open residue: a named row with no readable source provenance cannot be marked. This is visible as MARKER_UNAVAILABLE in the reject report, so an operator could refuse such loads.
- Markers are permanent for a run. A later "fixed" load of the same ER run ID stays contested, by immutability.
- No BatchGetItem: a lookup still costs 1 Query plus one GetItem per candidate. Markers need no GetItem.

MANUAL ACTION REQUIRED: rag-engineer adopts the signatures above: any marker makes the name AMBIGUOUS, and only `mayResolve` allows resolving. rag-engineer also fixes the ModelOutputSuite range failure, then reruns `sbt check` for a passing markTestRun. Agents do not commit.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests and bounded load test, code review. Next comes rag-engineer (resolver side of finding 1 plus the other routed findings), then a code-reviewer re-review in a fresh context.
```

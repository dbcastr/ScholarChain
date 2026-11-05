# Phase 09 agent report 08: storage-engineer (re-review finding N4)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 09 re-review repair, finding N4 (modules/storage/** only). The researcher name-index load is now refused whenever a named exclusion cannot be marked. That covers build time (MARKER_UNAVAILABLE) and write time (any marker write that does not succeed). Nothing was written under docs/agent-runs/, and nothing in rag was edited.

Summary: N4 is fixed. If a researcher row named "Wei Zhang" cannot be marked, the whole load is now refused. The accepted homonym can no longer resolve as unique. `sbt -batch check` passed (exit 0, markTestRun touched). The storage suite went from 291 to 296 tests.

What changed:
1. Build time (`ResearcherNameIndexBuilder.mark`):
   - Some excluded records have name keys but no marker can be built for them. Either their `provenance.sources` cannot be read, or the marker does not validate.
   - Each such record still gets its MARKER_UNAVAILABLE reject, and is also collected.
   - If any were collected, `build` returns `Left(StorageError.Invalid("MARKER_UNAVAILABLE: <n> excluded record(s) have name keys but cannot be marked: <keys, at most 20>; ... (nothing was written)"))`.
   - This follows the HardMaxMarkerKeys pattern. The marker-bound overflow (LIMIT_EXCEEDED) is checked first. Either way the refusal happens before any write, so no candidate or name entry ever becomes visible.
   - Rows with no readable name, or whose names have no `name-key-v1` key, still have no keys. They stay counted as rejects and do not refuse the load.
2. Write time (`ResearcherNameIndexLoader.write`):
   - Any marker write that does not succeed now refuses the load. Before, INVALID_REQUEST was turned into a reject and the load carried on. Refusing outcomes include INVALID_REQUEST, LIMIT_EXCEEDED, ACCESS_DENIED, throttling or transient errors after retries run out, and a marker that fails encoding.
   - A marker put that hits CONFLICT stays a non-refusing EXISTING_CONFLICT reject, as before. The stored marker remains under the same name key, so that key is still marked.
   - New write order:
     1. the build's markers;
     2. candidates;
     3. the markers of refused candidates;
     4. name entries, in three passes:
        - 4a: every planned name entry is read first with GetItem. Same content counts as Unchanged and is not re-put. Different content is an EXISTING_CONFLICT and goes on the conflict-marker list.
        - 4b: the conflict markers are written.
        - 4c: the remaining name entries are written.
   - Every marker this load needs (steps 1, 3 and 4b) is therefore written before its first name entry. A marker refusal leaves no name entry from this load under any key.
   - Before this change, a name-entry conflict was discovered only after other entries had already been written. In the base fixture, r0's "wei zhang" entry was written before r1's conflict.
3. Exact report of what was written:
   - Every refusal (marker or other fatal store error) keeps its StorageError class, and so its retryable flag, via the new `ResearcherNameIndexLoader.annotate`.
   - The message ends with: "written by this load before the refusal: <mc> marker(s), <cc> candidate(s) and <nc> name entries created (<mu>, <cu> and <nu> found unchanged)".
   - A marker refusal also names the affected key, as either "no name entry of this load was written under '<k>'" or "name entries of this load already exist under '<k>'".
   - The second form can only occur if a concurrent writer creates a conflicting entry between 4a and 4c.
   - The tests check the message counts against the actual write delta in the store.
   - The `load`/`write` signatures are unchanged (`Either[StorageError, NameIndexLoadReport]`). Callers outside storage: none (checked with grep across modules/ and tests/).

FILES CREATED: none
FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/ResearcherNameIndexLoader.scala:
  - builder: `unavailable`/`unmarkable`, the refusal at the end of `assemble`, `MaxListedInError`, and the scaladoc;
  - writer: new write order with steps 4a/4b/4c, marker-failure refusal, written-so-far reporting, and scaladoc;
  - new `object ResearcherNameIndexLoader.annotate`.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/ResearcherNameIndexSuite.scala:
  - two existing tests adapted, because they had encoded the old fail-open behaviour:
    - "rows without provenance ..." now uses a row whose name has no key ("---");
    - the "Nora Null" row was removed from "every exclusion reason ...". Its case is now an N4 test.
  - a `MarkerRefusingStore` test double was added;
  - 5 new tests (listed under TEST RESULTS).

COMMANDS RUN (one sbt process at a time, all `-batch`, none left running; `pgrep` shows no java or sbt):
1. `sbt -batch "storage/scalafmtAll; storage/Test/scalafmtAll; storage/testOnly scholarchain.storage.loaders.ResearcherNameIndexSuite"`: exit 0, "Passed: Total 28, Failed 0".
2. Mutation checks, one sbt run each, restored from the scratchpad backup each time. `diff -q` confirmed every restore.
   - M1, build refusal disabled (`Option.when(false && ...)`): 1 failed ("N4 build time ..."; B was written as a candidate).
   - M2, old behaviour restored (marker INVALID_REQUEST becomes a reject): 3 failed (step 1, step 3 and step 4 write-time tests).
   - M3, the 4a GetItem pass skipped: 1 failed ("N4 write time ... (step 4)"; a name entry of this load was written under 'wei zhang'). The first attempt at M3 did not compile because of type inference in the mutant. It was rerun with a type ascription and gave the result above.
3. `sbt -batch check`, once and alone. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-n4.log

TEST RESULTS:
`sbt -batch check`, exact observed lines (filtered to summary lines; ANSI codes stripped):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[success] Total time: 0 s, completed Nov 3, 2026, 7:45:30 PM
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[success] Total time: 4 s, completed Nov 3, 2026, 7:45:34 PM
[info] scalafmt: Checking 1 Scala sources (/home/daniel/Projects/ScholarChain/modules/storage)...
[success] Total time: 1 s, completed Nov 3, 2026, 7:45:35 PM
[success] Total time: 0 s, completed Nov 3, 2026, 7:45:35 PM
[success] Total time: 0 s, completed Nov 3, 2026, 7:45:36 PM
[success] Total time: 0 s, completed Nov 3, 2026, 7:45:36 PM
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[success] Total time: 1 s, completed Nov 3, 2026, 7:45:37 PM
[success] Total time: 12 s, completed Nov 3, 2026, 7:45:49 PM
[success] Total time: 1 s, completed Nov 3, 2026, 7:45:50 PM
[success] Total time: 1 s, completed Nov 3, 2026, 7:45:50 PM
[success] Total time: 1 s, completed Nov 3, 2026, 7:45:51 PM
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 204, Failed 0, Errors 0, Passed 204, Ignored 3
[info] Passed: Total 296, Failed 0, Errors 0, Passed 296, Ignored 2
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 407 s (0:06:47.0), completed Nov 3, 2026, 7:52:38 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 1 s, completed Nov 3, 2026, 7:52:38 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 3, 2026, 7:52:38 PM
exit=0

The storage line is "Total 296 ... Ignored 2": previously 291, plus the 5 new tests. The 2 ignored are the opt-in AWS suites.

New feature tests (ResearcherNameIndexSuite):
1. "N4 build time: a named row whose sources cannot be read refuses the load; nothing written":
   - Homonym A "Wei Zhang" has unreadable provenance in four forms: provenance null, sources not a list, sources empty, and a display name that is not a string while only a name variant is named.
   - For each form, build gives Left(Invalid) starting with MARKER_UNAVAILABLE and naming A's ID; the load gives Left; `writeCount == 0`; there are no candidates or name entries; and the "wei zhang" lookup has no candidates and `!mayResolve`.
   - Control: with readable sources, B's lookup is `contested`.
2. "N4: an excluded row without any readable name is a reject only and does not block the load":
   - Two forms: a numeric display name with no variants, and names without a key ("---", "...").
   - The load succeeds, A is counted in rejects, there is no MARKER_UNAVAILABLE, and the report is (candidates 1, name entries 1, markers 0).
3. "N4 write time: a build marker write that does not succeed refuses the load (step 1)":
   - Uses INVALID_REQUEST, LIMIT_EXCEEDED, ACCESS_DENIED, THROTTLED (retries run out) and TRANSIENT.
   - For each, the load returns Left of the same class. The message names A's marker under 'wei zhang', reads "0 marker(s), 0 candidate(s) and 0 name entries created" and "no name entry of this load was written under 'wei zhang'".
   - The inner store's writeCount is 0, there are zero name entries under the key, and the lookup is not resolvable.
4. "N4 write time: a refused candidate's marker that fails refuses before any name entry (step 3)":
   - A different candidate is pre-stored for r1, so r1 is refused as EXISTING_CONFLICT. Its marker under 'zhang wei' is then refused at write time.
   - Message: "4 marker(s), 2 candidate(s) and 0 name entries created". The store's write delta is exactly 6.
   - There are zero name entries anywhere and exactly 4 markers, and neither 'wei zhang' nor 'zhang wei' is resolvable.
5. "N4 write time: a conflicting name entry's marker that fails leaves no name entry (step 4)":
   - A stale name entry is pre-stored for ('wei zhang', r1), and r1's conflict marker is refused.
   - Message: "3 marker(s), 3 candidate(s) and 0 name entries created". The write delta is exactly 6.
   - The only name entry under 'wei zhang', and in the whole table, is the pre-existing one, so r0's entry was not written.
   - Positive counterpart without the refusal: the conflict is marked (markers 4, name entries 4), and r1's EXISTING_CONFLICT marker sits under 'wei zhang'.

VALIDATION RESULTS: scalafmtCheckAll and scalafmtSbtCheck passed within check, and checkBuildPolicy is OK. There are no new graph templates. `sbt check` stays AWS-free.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- The existing rerun test still passes: the second load reports (0, 3, 0, 5, 0, 3) and writeCount is unchanged. With the GetItem pass, an Unchanged name entry is now found without a put.
- A rerun of the conflicting load still gives markers (0 created, 5 unchanged), with writeCount unchanged.
- A changed stored marker is still a non-refusing EXISTING_CONFLICT, and the stored marker stays (existing test).
- Bounds are unchanged: maxRecords per input, maxIdsPerList, HardMaxMarkerKeys 1000, lookup limit 1..50.
- A refusal message lists at most 20 records.
- No AWS load test was run: it was not approved and there is no infrastructure.

ASSUMPTIONS:
- CONFLICT on a marker put counts as "the key remains marked", so it does not refuse the load. The stored item under that exact (name key, marker ID) slot either is a valid marker or makes the reader fail closed with CORRUPT. Refusing on CONFLICT would also make any changed rerun of an ER run unloadable. If the reviewer reads "any non-success" as including CONFLICT, that is a one-line change.
- A build-time refusal uses INVALID_REQUEST, because the input itself is unusable. Retrying cannot help.
- Partial writes are reported in the error message rather than through a new result type, which keeps the public signature stable.

RISKS:
- The GetItem pass adds one read per planned name entry, roughly doubling request count on a first load. On a rerun it replaces the failed conditional put plus GetItem, so reruns are cheaper.
- There is a race window between 4a and 4c: a concurrent writer of the same ER run would have to create a conflicting name entry inside it. In that case, if the marker write also fails, the load is still refused. Entries this load already wrote under that key would remain, and the message says so explicitly ("name entries of this load already exist under '<k>'"). Loads are single-writer per run, so this needs concurrent misuse.
- Markers and candidates written before a write-time refusal stay in place, because writes are immutable and nothing is ever deleted. Markers only make names contested, and candidates without name entries are reachable only by ID. A rerun after the cause is fixed completes idempotently.
- The marker encode-failure branch at build time is covered by the same refusal code. No fixture triggers it directly.

MANUAL ACTION REQUIRED: none for storage. The human architect commits after the phase gate; agents do not commit.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests and bounded load test, code review. A code-reviewer re-review of N4 is next, alongside rag-engineer's N1-N3 and N5.
```

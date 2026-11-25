# Phase 15 review report 23: code-reviewer, storage loader-error diagnostics (work order 62, APPROVE with 2 minors)

Archived by the orchestrator on 2026-11-25, condensed from the reviewer's report.
- Scope: the uncommitted modules/storage diff against HEAD 7301ccf (agent-report-93): 5 modified and 3 new files.

VERDICT: APPROVE (minor findings only)

## Verified
1. **Observability only.**
   - Submission, claims, the lock, the planner, the CSV writer, the plan hash, stable IDs and StartLoaderJob parameters are unchanged.
   - Exit 6 is unchanged; only the message gains a suffix (LoaderCommands.scala:294).
   - A diagnostics failure is logged and skipped (:258-271).
   - The settle loop checks the max wait before every sleep and stops after 3 rounds (:241). The worst-case overrun is in-flight retries only (about 4 min at the course retry policy), inside the 900 s margin.
2. **Privacy.**
   - s3:// URIs and ARNs are redacted, and file names are reduced to 2 segments.
   - Every bound holds (errors 10, feeds 20, messages 120 code points, keys 80).
   - No complete row can be logged. Names can be (finding 1).
3. **Payload parsing** matches the documented GetLoaderJobStatus details/errors shape. It is lenient on every field except overallStatus.status.
4. **Tests:** every new test fails on the old code, and they assert real values.
5. **The rerun after exit 6 resubmits nothing:**
   - lockCluster for the same run returns Unchanged;
   - claims give AlreadySubmitted;
   - the recorded IDs are polled and diagnosed;
   - exit 6 again. Covered by LoaderCliSuite.
6. **Ownership:** only modules/storage/** changed.

## Findings (owner: storage-engineer)
1. **minor: researcher names can reach the logs.**
   - A Neptune errorMessage that quotes the record would show the first about 120 code points of a real row. AuthorMention rows put normalizedName and rawName within about 75 code points, and Researcher rows put displayName third.
   - The doc comment's "64-hex ID" premise is false: AuthorMention IDs are `mention:<source>:<recordId>#<n>` (core StableIds.scala:245-257).
   - The test fixtures use a column order the planner never writes (LoadDiagnostics.scala:27, :109-111; LoadDiagnosticsSuite.scala:13-17, :99; LoaderCliSuite.scala:596-600, :654, :661).
   - Fix: drop quoted field content or record text from errorMessage, build the test row from real OpenCypherCsv output, and correct the comment.
2. **minor: no test pins the settle bounds** (the `left <= 0` and max-wait guards at LoaderCommands.scala:241). Fix: a test with a dependent job stuck in queue, for example max wait 12 s and interval 5 s.

## Risks noted
- A bare 12-digit account ID or an https bucket URL in a message is not redacted. Suggested: a `\b\d{12}\b` redaction.
- The rerun diagnostics depend on Neptune keeping the job status for cb882447 and 951e7773. If it is gone: NotFound, a store failure, not exit 6.

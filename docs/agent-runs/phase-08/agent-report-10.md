# Phase 08 agent report 10 (build-engineer, minor finding B: stale rag comment in build.sbt), verbatim

Human instruction for this work order, verbatim: "For B, if the comment is wrong and doesn't write to production buckets, remove it."

STATUS: FAILED
`sbt -batch check` failed in rag's tests. My build.sbt comment edit did not cause it. The comment fix itself is done.

OWNER: build-engineer
WORK ORDER: Phase 08, minor finding B (docs/agent-runs/phase-08/review-report-02.md). Check the rag comment in build.sbt (around lines 496-497). If it is wrong, remove only the wrong statement. Then run `sbt -batch check` once.

What I verified (rag sources read only, not edited):
- The only AWS-tagged rag suite that writes is `AwsIngestionSuite` (modules/rag/src/test/scala/scholarchain/rag/integration/AwsSuites.scala). It writes through `BoundedIngestion.runAws` and then `runScoped` (/home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/ingest/BoundedIngestion.scala).
- Text objects can only go under `semantic-context/it-<token>/` in the rag bucket. `ScopedObjectStore` and `IntegrationScope.locate` reject anything outside that prefix or any index not starting with `it-` (/home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/ingest/IntegrationScope.scala).
- Vectors can only go to `it-*` indexes (`ScopedVectorStore`). These indexes must already exist. The run only describes them; it never creates or deletes one.
- DynamoDB is a run-local `InMemoryDynamoStore`, so the run writes no DynamoDB item.
- Cleanup deletes exactly the objects and vectors the run recorded.
- `BedrockSmokeSuite` only calls Bedrock.
- So the clause "writes to the deployment's buckets and vector indexes" was wrong, and I removed it. I kept the accurate parts: real Bedrock calls, excluded from `sbt check`, opt-in via `ragIntegration`, forwarded environment, placeholder refusal, relative path resolution. I added no new claims.

Exact result (/home/daniel/Projects/ScholarChain/build.sbt, rag settings):
```
    // `sbt check` (rag/Test) never runs the AWS-tagged suites (real Bedrock calls); ragIntegration
    // runs only them, forked, with exactly ragIntegrationForwardedEnv forwarded, after refusing a
    // configuration file whose placeholders are outside configPlaceholderEnv. Relative
    // SCHOLARCHAIN_CONFIG_FILE paths resolve against modules/rag, the forked JVM's working directory.
```
The last three lines have the original wording, re-wrapped to fit the line width after the removal. No other change to build.sbt or project/**. The rest of the uncommitted build.sbt diff was already there from earlier Phase 08 work.

FILES CREATED: none
FILES MODIFIED: /home/daniel/Projects/ScholarChain/build.sbt (comment only, rag settings, about lines 496-499)

COMMANDS RUN:
- `pgrep -af "sbt|xsbt.boot"`: no sbt process was running before the check.
- `sbt -batch check`, run once: EXIT=1. It took 413 s. Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/b019f08f-86f8-496e-84d0-7afb2cf23967/scratchpad/check.log
- Afterwards, `pgrep` showed no sbt process left running.

TEST RESULTS (exact final output of sbt check):
```
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[error] (rag / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 413 s (0:06:53.0), completed Nov 3, 2026, 11:28:01 AM
```
rag: `[error] Failed: Total 117, Failed 1, Errors 0, Passed 116, Ignored 2`. Every other module's tests that ran passed.

The failing test is `scholarchain.rag.context.PromptArtifactsSuite`, "the preamble file under prompts/ is byte-identical to the runtime copy" (SemanticContextSuite.scala:477). The runtime copy (`PromptFragments`) is one line. /home/daniel/Projects/ScholarChain/prompts/semantic-context/semantic-context-preamble-v1.txt now has the same sentences on seven separate lines. That file was last modified at 2026-11-03 11:19:22 -0600, after my edit and about 1.5 minutes before the check started (`.last-test-attempt` is 11:20:58). I did not write it. It is outside my territory, and a comment in build.sbt cannot change test results.

Markers: `.claude/.last-test-attempt` was updated (11:20:58). `.claude/.last-test-run` was not updated; it is still 2026-11-03 00:28:24, as expected after a failure.

VALIDATION RESULTS: Format check and compilation passed; the run reached the test stage. The rag test failure above is the only error.

VERSION LEDGER: unchanged (no change to project/**).
MODULE DEPENDENCY GRAPH: unchanged. core has no ScholarChain dependency. hadoop, entityResolution, sparkAnalytics and storage depend on core. rag depends on core and storage. services depends on core, storage and rag.
ENVIRONMENT INPUTS: unchanged.

ASSUMPTIONS: Keeping "real Bedrock calls" counts as keeping an accurate existing statement, not adding a new claim.

RISKS: Someone or something rewrote the prompt preamble file at 11:19 during this phase, apparently re-wrapped one sentence per line. That would happen if a formatter or editor touched `prompts/**`. If that was not intended, the cause should be found.

MANUAL ACTION REQUIRED: The human or orchestrator should find out who changed prompts/semantic-context/semantic-context-preamble-v1.txt at 11:19:22. Then send the fix to rag-engineer: either restore the single-line file to match `PromptFragments`, or deliberately change both together. After that, rerun `sbt check`.

BLOCKED-ON OWNER: rag-engineer (owns prompts/** and modules/rag/**)
BLOCKED-ON EVIDENCE: The `PromptArtifactsSuite` byte-identity failure above (obtained text has seven lines, expected text is one line; SemanticContextSuite.scala:477), and the file's modification time of 11:19:22 -0600.

NEXT GATE: sbt check and code review, then human ratification

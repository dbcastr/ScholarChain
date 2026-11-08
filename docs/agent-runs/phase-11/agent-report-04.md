# Phase 11 agent report 04: test-engineer, repair-05 (fixture alignment)

Archived verbatim by the orchestrator from the test-engineer's final report.

```text
STATUS: COMPLETE
OWNER: test-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-05.md. Six MetadataIdentityAdversarialSuite fixtures hardcoded the old ER policy label `er-v1`. They now read the configured label, and every other suite that coupled a literal to an example value was checked and fixed the same way.

The six tests pass again. `sbt check` now fails on exactly the 3 expected production-defect tests (D1 ×2, D2 ×1), which stay failing as instructed. Contract tests pass 5/5.

FILES CREATED: none

FILES MODIFIED (all under tests/; the whole tests/adversarial tree is untracked, so `git diff` shows nothing for it):
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/RepoConfig.scala: added three lazy accessors that read the example config:
  - `erPolicyVersion` (entityResolution.policyVersion)
  - `graphPolicyVersion` (graph.policyVersion)
  - `metricVersion` (servicesRuntime.binding.metricVersion)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/rag/MetadataIdentityAdversarialSuite.scala:
  - `cand(...)` now defaults `policy` to `cfg.erPolicyVersion` (was "er-v1").
  - The candidate's provenance version now follows `policy` (was "er-v1").
  - `marker(...)` erPolicyVersion is now `cfg.erPolicyVersion` (was "er-v1").
  - The `cfg` GraphBinding now uses `RepoConfig.graphPolicyVersion` and `RepoConfig.metricVersion` (was "coauthor-graph-v2" and "collaboration-metrics-v1").
  - The "er-v9" negative case is kept and made stricter:
    - new guard `assertNotEquals("er-v9", cfg.erPolicyVersion)`, so it cannot quietly become a positive case
    - still asserts `LookupFailed`
    - adds `assertEquals(other.chosen, None)`
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/GraphWorld.scala: `Policy` is now `lazy val Policy: String = RepoConfig.graphPolicyVersion` (was the literal "coauthor-graph-v2"). The resolver and the graph service read the graph under the configured policy.
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/EvidenceWorld.scala: the metric fact's metricVersion is now `RepoConfig.metricVersion` (was "collaboration-metrics-v1"), and the edge ID and edge policy are now `RepoConfig.graphPolicyVersion`.
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/QueryHarness.scala: the `answerFor` MetricRecordId uses `RepoConfig.metricVersion`.
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/rag/PromptInjectionAdversarialSuite.scala: the `workflowConfig` GraphBinding uses the configured graph policy and metric version. These versions go into the evidence block header through `cfg.binding`.
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/config/ConfigOmissionAdversarialSuite.scala: the binding-refusal test uses the configured graph policy and metric version. The blank-field and empty-snapshot assertions are unchanged.

No assertion was removed or loosened; two were added (listed above).

COMMANDS RUN:
- `sbt -batch fmt`: success. It reformatted 1 adversarial source.
- `sbt -batch check`: exit 1. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/check.log (ANSI-stripped copy: check.plain in the same directory).
- `sbt -batch contractTests/test`: exit 0. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/contracts.log

Only one sbt process ran at a time, and none is running now (checked with pgrep). Nothing was committed.

TEST RESULTS (observed):
- adversarialTests: "[error] Failed: Total 274, Failed 3, Errors 0, Passed 271". The 3 failures are exactly the expected ones:
  - GraphAdversarialSuite.scala:353 "supporting-work rows that name another researcher pair do not back the edge" (D1)
  - GraphAdversarialSuite.scala:368 "supporting-work rows of another window do not back the edge" (D1)
  - EntityResolutionAdversarialSuite.scala:456 "duplicate DOI: a contract-valid WORK candidate of two records sharing one DOI does not abort the run" (D2; actual: IllegalStateException invalid MatchDecision SELF_PAIR)
- Per-suite results in adversarialTests:

| Suite | Result |
|---|---|
| MetadataIdentityAdversarialSuite | 14/14 passed (the 6 LookupFailed tests now pass) |
| PromptInjectionAdversarialSuite | 9/9 |
| ConfigOmissionAdversarialSuite | 8/8 |
| ModelOutputAdversarialSuite | 20/20 |
| ApiAdversarialSuite | 27/27 |
| StorageAdversarialSuite | 20/20 |
| GraphAdversarialSuite | 28/30 |
| EntityResolutionAdversarialSuite | 10/11 |

- The other projects all passed. `test` runs them in parallel, so the totals below are summed per test package from the suite "finished" lines:

| Package | Result | sbt summary line |
|---|---|---|
| core | 728/0 | two summary lines of "Total 364, Failed 0" |
| er | 130/0 | "Total 130" |
| hadoop | 101/0 | "Total 101" |
| spark | 119/0 | "Total 119" |
| storage | 381 passed, 2 ignored | "Total 381 ... Ignored 2" |
| rag | 260 passed, 3 ignored | "Total 260 ... Ignored 3" |
| services | 194/0 | "Total 194" |

- contractTests (run explicitly): "[info] Passed: Total 5, Failed 0, Errors 0, Passed 5" (RejectRecordUnicodeContractSuite 3, ExampleConfigContractSuite 2). Inside `sbt check`, contract tests and markTestRun did not run, because the aggregate `test` step failed first.

VALIDATION RESULTS: the format check, checkBuildPolicy ("OK (14 projects; ...)") and Test/compile all passed inside `sbt check`. The test marker was not updated, because markTestRun runs only after every test passes. That is expected while D1 and D2 are open.

COVERAGE BY REQUIREMENT:
- The ER-policy fixtures follow the configured policy:
  - The positive resolver cases (AMBIGUOUS, LOW_CONFIDENCE, RESOLVED by institution, homonym marker, full page) depend on the candidate policy matching `cfg`, so they guard the coupling.
  - The other-policy negative case is kept, with a guard that it really differs from the configured label.
- The graph policy and metric version used in bindings and shared worlds come from the example. A future change to the example label moves the fixtures with it instead of turning them into mismatch cases.
- Bridge and community parameter keys: no test under tests/** hardcodes them. ConfigOmission skips `.parameters.` leaves by path pattern, not by key names. tests/spark-adversarial contains only `.gitkeep`. Nothing needed changing.

DEFECTS BY OWNER (unchanged, still being routed, left failing):
- D1, spark/storage graph evidence (owner as routed by the orchestrator; the storage-engineer D1 work order is open). GraphAdversarialSuite :353 and :368. Expected: supporting-work rows of another pair or window do not back the edge. Actual: comparison failure.
- D2, entity-resolution-engineer. EntityResolutionAdversarialSuite :456. Input: a WORK candidate of two records sharing one DOI. Expected: the run does not abort. Actual: IllegalStateException "invalid MatchDecision ... SELF_PAIR".
- No new defects.

ASSUMPTIONS:
- An ER candidate's provenance version equals its ER policy label, so it follows the `policy` parameter, including "er-v9" in the negative case. The rejection there is caused only by the policy mismatch.
- Render inputs and storage vector metadata that carry the literal "collaboration-metrics-v1" are not compared with any config value, so I left them alone:
  - MetadataIdentity :44 and :124 (Templates take no config)
  - StorageAdversarialSuite :72 (summaryVersion)

RISKS:
- `GraphWorld.rid` still derives researcher IDs with `ResearcherId.forCluster("er-v1", ...)`. It is only an ID-formula input, and no production code compares it with config. I left it on purpose: changing it would change every GraphWorld researcher ID, and with it the ordering behind the D1 and graph assertions. If you want it aligned, that should be its own step, done after D1 is fixed.
- GraphAdversarialSuite and ServiceHarness now load the example config through `GraphWorld.Policy`. A malformed example would show up there as an initialization error rather than a test failure.
- Two summary lines of "Total 364" are attributed to core-package suites (728 suite tests in total). The parallel output does not show which two projects printed them.

MANUAL ACTION REQUIRED: none.
BLOCKED-ON OWNER: none for this step. D1 and D2 remain with their production owners.
BLOCKED-ON EVIDENCE: n/a
NEXT GATE: the orchestrator reviews this exact pass/fail report, D1 and D2 go to their owners, then the test-engineer rerun step (bridge and k-core suites in tests/spark-adversarial), code review, and human ratification.
```

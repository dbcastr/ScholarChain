# Phase 04 agent report: hadoop-engineer, round 6 follow-up, adopt oversizeSampleMembers (verbatim)

STATUS: BLOCKED-ON
OWNER: hadoop-engineer
WORK ORDER: Phase 04 round 6, follow-up after domain-engineer added `HadoopBlockingConfig.oversizeSampleMembers` (docs/agent-runs/phase-04/agent-report-domain-03.md). I edited only modules/hadoop/**.

Summary: The hadoop module now reads the new field, and hadoop is 101/101 green. `sbt check` still fails, with 14 failures, all in AdversarialPipelineSuite (tests/**). That suite builds its own config text without `oversizeSampleMembers`, so every test in it stops with "required key is missing". I did not touch it; test-engineer needs to add one line.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/config/hadoop-local-bounded.yaml: added `oversizeSampleMembers: 20` under `hadoop.blocking`. This is the only hadoop config fixture; the tests load it through TestSupport.config.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/mr/JobSupport.scala: removed the temporary `PendingConfig` object. `ConfKeys.write` now sets `scholarchain.blocking.oversizeSampleMembers` from `c.blocking.oversizeSampleMembers`.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/pipeline/PipelineIntegrationSuite.scala: the edge-case config now sets `oversizeSampleMembers: 7`. The test asserts the R|wang|w sample has 7 entries and that no oversize block lists more than 7. This shows the value comes from config, not code.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/config/LocalConfigSuite.scala:
  - Lines 33 and 41 needed no change; the suite passes.
  - New assertion: a missing `oversizeSampleMembers` gives `Left(Vector("hadoop.blocking.oversizeSampleMembers"))`.
  - New assertion: a value of 51, above maxBlockSize 50, is rejected.

COMMANDS RUN:
- `ps` check: no other agent's sbt was running. The only sbt server was started by my own run at 10:35:24 (cwd is the repo).
- `sbt -batch "hadoop/scalafmtAll" "hadoop/testOnly scholarchain.hadoop.config.LocalConfigSuite scholarchain.hadoop.pipeline.PipelineIntegrationSuite"`: formatting succeeded, and 7/7 tests passed.
- One `sbt -batch check`, exit 1. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/check-r6c.log

TEST RESULTS (sbt check, exact filtered output; Hadoop WARN lines removed, long lines truncated):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
==> X scholarchain.adversarial.hadoop.pipeline.AdversarialPipelineSuite.mixed: every input record is accepted or rejected; rejects are valid RejectRecords 0.081s munit.FailException: tests/adversarial/src/test/scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala:242 ConfigError(hadoop.blocking.oversizeSampleMembers,required key is missing)
==> X ...mixed: XXE canaries never reach any output file (same ConfigError at :242)
==> X ...mixed: NFC, NFD, and entity spellings of one name normalize identically (same)
==> X ...mixed: duplicate and conflicting source records are deduplicated or quarantined (same)
==> X ...mixed: one DOI on two dblp works keeps one team basis and records the conflict (same)
==> X ...mixed: one ORCID on different names forms one exact-ID group without conflict (same)
==> X ...mixed: two versions of one dblp key that differ in DOI are not both emitted (same)
==> X ...scale: forced 4 KiB splits read every record once, including a 1000-author record (same)
==> X ...scale: teams at, just over, and far above the pair-expansion limit (same)
==> X ...scale: common-name blocks at, just over, and far above maxBlockSize (same)
==> X ...scale: output is byte-identical with default splits (determinism across split sizes) (same)
==> X ...identifiers: a repeated citation endpoint is represented by its smallest OCI, always (same)
==> X ...repeated: each repeated invalid value is its own reject line; counters match lines (same)
==> X ...repeated: works and mentions of a multi-source work ID sit where the manifest key says (same)
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[error] Failed: Total 135, Failed 14, Errors 0, Passed 121
[error] Failed tests:
[error] 	scholarchain.adversarial.hadoop.pipeline.AdversarialPipelineSuite
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 121 s (0:02:01.0), completed Oct 22, 2026, 10:40:05 AM
exit=1
```

| Project | Passed / total | Notes |
|---|---|---|
| core | 185/185 | |
| core2_12 | 185/185 | |
| hadoop | 101/101 | |
| adversarialTests | 121/135 | all 14 failures are AdversarialPipelineSuite.scala:242, from the missing config key |
| contractTests | not reached | the check stopped at the aggregate failure |

markTestRun did not run; markTestAttempt did.

VALIDATION RESULTS:
- The hadoop module is fully green against the new core field.
- No adversarial assertion fails on behaviour. All 14 failures come from loading the suite's own config text. That text (around AdversarialPipelineSuite.scala:201) has `maxBlockSize: 50` but no `oversizeSampleMembers`.
- I did not rerun the bounded pipeline this round. The only code change is where one config value comes from, and it is the same value (20). The two determinism runs from earlier in this round still apply. The edge-case test covers the new config path.

COUNTERS AND REJECTS: unchanged from my previous round 6 report (samples: dblp INPUT 30, ACCEPTED 21, REJECTED 9; written works 42, rejects 14; reject.EMITTED 14; EMITTED_PAIR 92).

OUTPUT PATHS: unchanged from my previous round 6 report (/tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/out-a and /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/out-b).

ASSUMPTIONS: The committed local value stays at 20, the same as the old temporary default, so sample outputs are unchanged.

RISKS: AdversarialPipelineSuite's "scale: common-name blocks" test expects 20 members per oversize-block sample (`x.sampleMemberIds.size == 20`). When test-engineer adds the key, the value must be 20 or that expectation must change too.

MANUAL ACTION REQUIRED: Route to test-engineer.

BLOCKED-ON OWNER: test-engineer

BLOCKED-ON EVIDENCE: tests/adversarial/src/test/scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala builds its own hadoop config text. The `blocking:` section near line 201 has `maxBlockSize: 50` but no `oversizeSampleMembers`. Core now requires the key (value from 1 to maxBlockSize, no default), so config loading fails at line 242 with `ConfigError(hadoop.blocking.oversizeSampleMembers,required key is missing)`, and all 14 tests in the suite fail. The fix is to add `    oversizeSampleMembers: 20` after `maxBlockSize: 50` in that text.

NEXT GATE: test-engineer adds the key; then one `sbt check` (expected fully green, with markTestRun); then code-reviewer re-reviews the round 6 repair diff.

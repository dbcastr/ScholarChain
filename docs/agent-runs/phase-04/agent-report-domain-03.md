# Phase 04 agent report: domain-engineer, round 3, oversizeSampleMembers config (verbatim)

STATUS: COMPLETE
(`sbt check` exits 1, as the work order expected. All 21 failures are in hadoop and adversarialTests, and every one is caused by the missing `hadoop.blocking.oversizeSampleMembers` key in hadoop's YAML. The hand-off is below.)
OWNER: domain-engineer
WORK ORDER: Phase 04 code-review repair, finding 3. Add the required config field `hadoop.blocking.oversizeSampleMembers` (Scala: `HadoopBlockingConfig.oversizeSampleMembers: Int`). It has no default and must satisfy 1 <= value <= `hadoop.blocking.maxBlockSize`, with the error reported at that path. Add it to the example YAML and add ConfigSuite cases.

FILES CREATED: none
FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/HadoopConfig.scala
  - New field `oversizeSampleMembers: Int` is the 2nd parameter, right after `maxBlockSize`: `HadoopBlockingConfig(maxBlockSize, oversizeSampleMembers, titleKeyTokens, maxCoauthorContext, blockingPolicyVersion, featurePolicyVersion)`.
  - The scaladoc now states the rule.
  - `readBlocking` reads the value with `positiveInt`. A missing key, a non-integer or a value <= 0 gives an error at `hadoop.blocking.oversizeSampleMembers`.
  - Once `maxBlockSize` and the sample size both parse, a cross-field check rejects `oversizeSampleMembers > maxBlockSize` at that same path, with the message "oversizeSampleMembers must be <= maxBlockSize". If `maxBlockSize` is itself missing or invalid, only the `maxBlockSize` error is reported, so the existing expectations for that path are unchanged.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml: added `oversizeSampleMembers: 20` under `hadoop.blocking`, after `maxBlockSize: 50`.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ConfigSuite.scala
  - The full-load assertion now expects `HadoopBlockingConfig(50, 20, 3, 50, "blocking-v1", "match-features-v1")`.
  - New test "hadoop: oversizeSampleMembers is required and bounded by 1..maxBlockSize":
    - Valid: 20, 1 and 50 (equal to maxBlockSize) load; 51 loads when maxBlockSize is 51.
    - Rejected, each with exactly `Vector("hadoop.blocking.oversizeSampleMembers")`: missing key, 0, -3, 51 (> maxBlockSize 50), and "twenty".

COMMANDS RUN:
1. `sbt "core/test" "core2_12/test"`
2. `sbt check`. The first attempt failed only on scalafmtCheck for HadoopConfig.scala, because I had edited it with a script.
3. `sbt core/scalafmt core/Test/scalafmt`
4. `sbt check` again (output below).

TEST RESULTS:
- core (Scala 3): `[info] Passed: Total 185, Failed 0, Errors 0, Passed 185` and `[success]`. ConfigSuite: 25/25.
- core2_12: `[info] Passed: Total 185, Failed 0, Errors 0, Passed 185` and `[success]`.
- Final `sbt check`, exit 1. Tail of the observed output:
```
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185   (core)
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185   (core2_12)
[error] Failed: Total 101, Failed 7, Errors 0, Passed 94
[error] Failed: Total 135, Failed 14, Errors 0, Passed 121
[error] Failed tests:
[error] 	scholarchain.hadoop.config.LocalConfigSuite
[error] 	scholarchain.hadoop.pipeline.PipelineIntegrationSuite
[error] Failed tests:
[error] 	scholarchain.adversarial.hadoop.pipeline.AdversarialPipelineSuite
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] (hadoop / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 18 s, completed Oct 22, 2026, 10:34:17 AM
```
- Every one of the 21 failures names the new key:
  - 4 in PipelineIntegrationSuite and 1 in LocalConfigSuite ("the committed local config loads...") fail with `ConfigError(hadoop.blocking.oversizeSampleMembers,required key is missing)`.
  - 2 in LocalConfigSuite (lines 33 and 41) are path-vector comparisons. Their result now has the extra entry `"hadoop.blocking.oversizeSampleMembers"`, because the error collection reports every error, not just the first.
  - 14 in AdversarialPipelineSuite fail at line 242 with the same missing-key error.
- No other module failed. `markTestRun` did not run, so `.claude/.last-test-run` was not updated. `markTestAttempt` did run.

VALIDATION RESULTS: scalafmtCheck passes after formatting. The code compiles on Scala 3 and 2.12.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
- `scholarchain-config-v1` gains a required key, `hadoop.blocking.oversizeSampleMembers` (Int, 1..maxBlockSize, no default).
- `HadoopBlockingConfig` gains a constructor parameter in position 2. No positional construction exists outside core; I checked with a grep of modules/ and tests/.
- Affected consumers:
  - hadoop-engineer needs to:
    - add `oversizeSampleMembers: 20` (or the chosen value) under `hadoop.blocking` in modules/hadoop/config/hadoop-local-bounded.yaml, and in any other hadoop config fixtures;
    - replace the temporary `PendingConfig.OversizeSampleMembers` with `config.blocking.oversizeSampleMembers`;
    - check the LocalConfigSuite expectations at lines 33 and 41. They should pass again once the key is present.
  - test-engineer: AdversarialPipelineSuite loads the hadoop config. It should pass once hadoop's YAML has the key; if it builds its own config text, that text needs the key too.
  - The value is now part of the config file, so it is covered by the config canonical hash and therefore by the run ID. That closes the agent-report-06 risk that it was outside the config hash.

ASSUMPTIONS:
- The upper bound is inclusive: a value equal to maxBlockSize is valid.
- When maxBlockSize is invalid, the cross-field check is skipped, so no duplicate error is reported.

RISKS: Until hadoop-engineer adds the key, `sbt check` stays red and the test marker cannot advance.

MANUAL ACTION REQUIRED: none from the human. Route the hand-off to hadoop-engineer.
BLOCKED-ON OWNER: none for this work order. The follow-up belongs to hadoop-engineer (YAML key, removal of PendingConfig, possibly the LocalConfigSuite expectations), then a re-run of `sbt check`.
BLOCKED-ON EVIDENCE: The `sbt check` output above. Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/check.log
NEXT GATE: hadoop-engineer adds the key, then a full `sbt check` (expected green), code review, human ratification.

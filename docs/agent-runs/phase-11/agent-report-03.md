# Phase 11 agent report 03: domain-engineer, repair-04 (D3)

Archived verbatim by the orchestrator from the domain-engineer's final report.

```text
STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-04.md (D3: ER policy version in the core config contract example)

Summary: D3 is fixed and `contractTests/test` now passes (5/5). The same fix breaks 6 tests in test-engineer's MetadataIdentityAdversarialSuite. Its resolver fixtures read the ER policy from the example config but hardcode the old label `"er-v1"` on their candidates and markers. With the policy corrected, the resolver turns those candidates down with LOOKUP_FAILED, as it is designed to. So `sbt check` shows 9 failures in adversarialTests where 3 were expected. Only test-engineer can fix the fixtures. I did not revert the example, because the fixtures depend on the defect that D3 removes.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml
  - `entityResolution.policyVersion`: "er-v1" -> "er-policy-v2" (D3). Added a comment: the label must be in MatchPolicy.Known, and rag turns down candidates of any other policy.
  - Same kind of drift, found in the check:
    - `graph.bridge.parameters`: `sampleSize: 256, seed: 17` -> `sampledSources: 256, maxDepth: 6, seed: 17`.
    - `graph.community.parameters`: added `weighted: true, tieBreak: "smallest-label"`.
    - Why: Spark's BridgeSettings.from and CommunitySettings.from (modules/spark/.../config/AlgorithmParams.scala) require exactly these keys and have no defaults. Before this change, a Spark job built from the example failed with "missing parameter".
  - `servicesRuntime.binding.metricVersion`: "collaboration-metrics-v1" -> "graph-metrics-v1".
    - Why: rag reads metric rows only under `binding.metricVersion` (GraphStages.scala:77, :99), and the only committed Spark config stamps "graph-metrics-v1" (modules/spark/config/spark-local-bounded.yaml, `sparkAnalytics.metricVersion`). With the old value, every metric lookup would come back empty.
    - This one is a configured value, not fixed in code. I aligned it because it fails the same way D3 does. Please confirm with spark-engineer that "graph-metrics-v1" is the intended deployment label.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ConfigSuite.scala
  - Updated the expected ER config, bridge config and community config.
  - New test "the example names the implemented ER policy, Spark's required parameters and metrics". It pins policyVersion = er-policy-v2, the exact bridge and community parameter key sets, a tieBreak value from Spark's allowed set, and binding.metricVersion = graph-metrics-v1. It also fails if `"er-v1"` or `sampleSize:` reappears in the example. The cross-module composition check stays in tests/contracts.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ServicesRuntimeConfigSuite.scala
  - Expected binding metricVersion -> "graph-metrics-v1".

Checked and unchanged (they match what is implemented):
- graph.policyVersion "coauthor-graph-v2" (matches the Spark config).
- Bridge and community names: approxBetweenness and labelPropagation are accepted Spark aliases. Spark accepts any version label for them.
- hadoop venue-name-v1, blocking-v1 and match-features-v1: they match the Hadoop configs and the code constant MatchFeatures.PolicyVersion.
- s3Vectors index names: VectorIndexCatalog accepts them (contract test 1 passes).
- fusion-v1: no consumer checks it against a fixed value.
- Models are placeholders. The example has no prompt versions.

COMMANDS RUN:
- `sbt -batch fmt`: success. Formatted 2 sources in core and core2_13.
- `sbt -batch check`: exit 1, at the adversarialTests test step only.
  - checkBuildPolicy: OK (14 projects). Format and compile passed.
  - Test totals as printed. sbt interleaves its output, so the per-project labels are inferred from the previous run's identical totals:
    - core and core 2.13: 364 / 364 passed each. Last run was 363; the +1 is my new test.
    - 130 passed
    - 381 passed, 2 ignored (storage)
    - 260 passed, 3 ignored
    - 194 passed (services)
    - 101 passed
    - 119 passed
    - adversarialTests: "Failed: Total 274, Failed 9, Errors 0, Passed 265"
- `sbt -batch contractTests/test`: exit 0, "Passed: Total 5, Failed 0, Errors 0, Passed 5". ExampleConfigContractSuite: 2/2.
- One sbt process at a time. All runs were batch mode, and no sbt process remains (checked with pgrep). Nothing committed.

TEST RESULTS:
- Expected failures, other owners, unchanged:
  - D1: GraphAdversarialSuite :353 and :368
  - D2: EntityResolutionAdversarialSuite :456
- New failures caused by fixtures tied to the old label (test-engineer). All in MetadataIdentityAdversarialSuite, each obtaining LookupFailed where Ambiguous, LowConfidence or Resolved was expected:
  - :309
  - :326
  - :333
  - :343
  - :354
  - :366
- `.claude/.last-test-run` was not updated, because check did not pass.

VALIDATION RESULTS: D3 is fixed. MatchPolicy.fromConfig(example.entityResolution) now succeeds (contract test :67-76 passes).

CONTRACT CHANGES AND AFFECTED CONSUMERS: These are values in a test fixture; no core type, codec or ID formula changed. Consumers of the example are core config tests, tests/contracts (passes) and tests/adversarial via RepoConfig (6 tests are tied to the old ER label). The graph parameter and metricVersion changes do not affect any current test outside core.

ASSUMPTIONS:
- er-policy-v2 is the only implemented ER policy (MatchPolicy.Known).
- The ER thresholds in the example (0.93/0.35/0.65/0.93) stay as placeholders. They differ from er-local.yaml (0.90/0.15/0.35/0.85), and MatchPolicy accepts them.

RISKS:
- modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml:89 and modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml:95 still set `policyVersion: "er-v1"`. These are module-local test fixtures owned by storage-engineer and rag-engineer. Nothing fails today, but they carry the same drift.
- The metricVersion change rests on the committed Spark config. If spark-engineer means "collaboration-metrics-v1" to be the deployment label, the Spark config is what should change instead.

MANUAL ACTION REQUIRED: Orchestrator routes the fixture alignment below to test-engineer, then reruns `sbt check`.

BLOCKED-ON OWNER: test-engineer

BLOCKED-ON EVIDENCE:
- File: tests/adversarial/src/test/scala/scholarchain/adversarial/rag/MetadataIdentityAdversarialSuite.scala. Its `cfg` comes from RepoConfig.services (the core example) and now carries ER policy er-policy-v2. The fixtures still name er-v1:
  - `cand(..., policy: String = "er-v1")` at :214
  - the provenance version "er-v1" at :233
  - `marker(...)` erPolicyVersion "er-v1" at :245
- ResearcherResolver.checkRecord (modules/rag/.../ResearcherResolver.scala:241) turns these candidates down as "candidate of another ER policy". The 6 tests listed under TEST RESULTS fail with LookupFailed.
- Suggested repair: set the defaults from `cfg.erPolicyVersion` (or "er-policy-v2") for candidates and markers, and keep the "er-v9" negative case at :375.
- After that, the expected `sbt check` result is exactly D1 ×2 and D2 ×1 (adversarialTests Total 274, Failed 3).

NEXT GATE: test-engineer fixture repair, then rerun `sbt check` and `contractTests/test`; code review; human ratification.
```

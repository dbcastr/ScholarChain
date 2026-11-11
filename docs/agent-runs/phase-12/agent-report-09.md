# Phase 12, agent report 09: domain-engineer (repair 07 step 4a: raw-layout-v1 config contract)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: Phase 12 (reopened), repair 07 step 4a. Bring the `core` hadoop configuration contract in line with hadoop's `raw-layout-v1`: update the wording, add load-time glob validation that matches hadoop's, update the example config, add contract tests, and check for knock-on effects.

SUMMARY:
- The core work is done. The core tests pass (381/381 in `sbt check`; 134/134 in the config suites). I checked that the new test catches a removed validation: with the two new refusals turned off, ConfigSuite failed (1 failed of 28) at the new raw-layout-v1 test. I then turned them back on.
- `sbt check` FAILS (exit 1). There are two causes:
  1. AdversarialPipelineSuite, owned by test-engineer: the 14 known failures. These were expected.
  2. **Two hadoop-module tests now fail because of my new validation.** They are in hadoop-engineer's tree, and each one feeds a deliberately invalid glob through core's config loader. Following the work order, I did not loosen the validation. This is BLOCKED-ON hadoop-engineer (exact edits below).
- No sbt process is left running. I made no edits outside `modules/core`.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/HadoopConfig.scala
  - Class Scaladoc, `HadoopInputPaths` Scaladoc, and glob validation (the former lines 13, 38, 221 and 234).
  - The old `isRelativeGlob` is replaced by `isSafeSegment` plus `globProblem`.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml
  - The header now documents the raw-layout-v1 values of SCHOLARCHAIN_HADOOP_INPUT_ROOT and SCHOLARCHAIN_DBLP_DTD_DIR.
  - The globs no longer start with a dataset directory: `*.xml`, `*-works-sample.jsonl`, `*-authors-sample.jsonl`, `*.jsonl`, `*/*.xml`, `*.jsonl`.
  - A comment above `inputs:` states the rule.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ConfigSuite.scala
  - Existing assertions updated to the new example globs.
  - New test "hadoop: input globs are relative to the dataset snapshot prefix (raw-layout-v1)".

CONTRACT (HadoopConfig, raw-layout-v1, checked at load time):
- `inputRoot` is the raw-zone root (`s3://<raw-bucket>/`, or an absolute local directory).
- Each `hadoop.inputs` glob is relative to `<inputRoot>/<dataset_id>/snapshot_date=<snapshots[dataset_id]>/`.
- `dblpDtdDirectory` is the dblp snapshot prefix.
- Each bad glob gives one `ConfigError` at `hadoop.inputs.<key>[<i>]`. Refusal rules, checked in this order:
  1. The glob is empty or starts with `/`, or a segment is unsafe. A segment is unsafe if it is empty or `.`, contains `..` anywhere, or contains `:`, `\`, `{`, `}`, whitespace or a control character. This matches hadoop's `RawLayout.isSafeSegment`.
     - My judgement call: I included braces and backslashes. Hadoop always refuses them, and a brace alternation can hide `..`.
     - This also replaces the old whole-string `trim` check.
  2. Any segment starts with `snapshot_date=`.
  3. The first segment equals a SourceType wire value (`dblp`, `openalex`, `orcid`, `crossref`, `opencitations`).
- Accepted examples: `*.xml`, `samples/*.xml`, `er-gold-v1/*.xml`, `samples/dblp/*.xml` (a dataset ID that is not the first segment), `dblpx/*.xml`, `snapshot-*-works-sample.jsonl`.
- Left to hadoop: checks that need a filesystem (input root shape, glob expansion, DTD location). No schema version changed, and no new placeholder was added.

COMMANDS RUN:
- `sbt -batch core/scalafmtAll "core/testOnly scholarchain.core.config.*"`: Passed: Total 134, Failed 0.
- Mutation check (both new refusals temporarily disabled, then restored): `sbt -batch "core/testOnly scholarchain.core.config.ConfigSuite"` gave Failed: Total 28, Failed 1. The failure was the new test, ConfigSuite.scala:259 "expected hadoop errors".
- `sbt -batch hadoop/test`: Failed: Total 116, Failed 2 (RawLayoutPipelineSuite, RawLayoutSuite).
- `sbt -batch check` (no timeout, 563 s): exit 1. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/check-4a.log

TEST RESULTS (exact `sbt check` lines):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (14 projects; ...)
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 140, Failed 0, Errors 0, Passed 140
[info] Passed: Total 422, Failed 0, Errors 0, Passed 422, Ignored 2
[info] Passed: Total 196, Failed 0, Errors 0, Passed 196
[info] Passed: Total 290, Failed 0, Errors 0, Passed 290, Ignored 3
[error] Failed: Total 116, Failed 2, Errors 0, Passed 114
[error] Failed tests:
[error] 	scholarchain.hadoop.pipeline.RawLayoutPipelineSuite
[error] 	scholarchain.hadoop.io.RawLayoutSuite
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[error] Failed: Total 285, Failed 14, Errors 0, Passed 271
[error] Failed tests:
[error] 	scholarchain.adversarial.hadoop.pipeline.AdversarialPipelineSuite
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] (hadoop / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 563 s (0:09:23.0), completed Nov 10, 2026, 7:17:13 PM

- The hadoop failures, exactly:
  - `RawLayoutPipelineSuite."the old layout (no snapshot_date segment) is refused before anything is written"`: AssertionError ConfigError(hadoop.inputs.dblp[0], "...; a glob may not start with a dataset ID (raw-layout-v1)").
  - `RawLayoutSuite."a changed snapshot date moves every path with it; the date is never taken from a glob"`: RawLayoutSuite.scala:25 ConfigError(hadoop.inputs.dblp[0], "...; the snapshot comes from hadoop.snapshots, not a snapshot_date= segment").
- The AdversarialPipelineSuite failures are the same 14 tests as in agent-report-08. Its fixtures now fail at core config load instead of at hadoop's layout check.
- `markTestRun` did not run, so `.claude/.last-test-run` was not updated.

VALIDATION RESULTS:
- The example config loads, and the new test asserts this.
- Each of the five old-style dataset-ID globs is refused, with the dataset-ID message.
- A `snapshot_date=` segment in any position is refused, with the hadoop.snapshots message.
- Traversal, scheme, brace, backslash and whitespace cases stay refused.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
- Wording: inputs are relative to the snapshot prefix, not to inputRoot.
- Stricter `hadoop.inputs` validation at load time. Configs that core now rejects:
  - **hadoop-engineer**, test code only. Main code is unaffected. Both tests send an invalid glob through `HadoopConfig.from` on purpose, to exercise `RawLayout`.
    1. /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/io/RawLayoutSuite.scala lines 90-97. `cfg(..., edit = ... "dblp: [\"dblp/snapshot_date=2026-10-03/*.xml\"]")` goes through `cfg` (line 25), which fails on the core error.
       - Exact edit: replace with
         `val base = cfg("s3://raw-bucket/"); val bad = RawLayout.resolve(base.copy(inputs = base.inputs.copy(dblp = Vector("dblp/snapshot_date=2026-10-03/*.xml"))))`
         and keep `assert(bad.left.exists(_.contains("hadoop.inputs.dblp")))`. This is the same bypass pattern the suite already uses at lines 184-191.
       - Optionally, also assert that core refuses the YAML form: `HadoopConfig.from(doc)` is `Left` with path `hadoop.inputs.dblp[0]`.
    2. /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/pipeline/RawLayoutPipelineSuite.scala line 124. `run(root, out, only("dblp", "dblp/*.xml"))` goes through `TestSupport.config`, which throws on the core error.
       - Exact edit: build `val (c, h) = TestSupport.config(root, out, only("dblp", "*.xml"))`, then call `PipelineDriver.run(...)` with `c.copy(inputs = c.inputs.copy(dblp = Vector("dblp/*.xml")))` and `h`, with the same arguments as the `run` helper.
       - Keep the assertions `contains("starts with a dataset ID")` and `!Files.exists(out)`.
       - Optionally, also assert that core load refuses `only("dblp", "dblp/*.xml")` with "may not start with a dataset ID".
  - **test-engineer**: /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala.
    - The `yaml(...)` helper (line 161; `inputs:` at line 187) is fed old-style globs from lines 416-420, 666, 769, 815 and 891-894 (for example `dblp/*.xml`, `openalex/works.jsonl`, `orcid/*.xml`).
    - The load fails at line 254 (the `run` helper), now at core config load.
    - Already routed as step 4b. The fix in agent-report-08 item 1 (drop the leading `<ds>/`) satisfies core too.
- Not affected (checked):
  - modules/hadoop/config/hadoop-local-bounded.yaml and hadoop-local-er-gold.yaml: all globs start with `samples/` or `er-gold-v1/`, so they are accepted.
  - tests/contracts/.../ExampleConfigContractSuite.scala: does not reference hadoop inputs.
  - tests/adversarial/.../ConfigOmissionAdversarialSuite.scala and RepoConfig.scala: load the example, and they pass.
  - project/BuildPolicy.scala: reads only the example's placeholders, which are unchanged. checkBuildPolicy reported OK.
  - modules/spark (Upstream.scala uses only a constant hash), entity-resolution, storage, rag, services: no `hadoop.inputs` users.
  - No frozen canonical hash of the example config exists anywhere.

ASSUMPTIONS:
- The work order asked for the validation (item 2) and for a BLOCKED-ON report instead of loosening if a module suite broke. So I left the validation in place and did not edit hadoop tests.
- A dataset ID is refused only as the first segment, matching hadoop. `samples/dblp/*.xml` stays legal.
- Refusing braces, backslashes and `..` anywhere in a segment (for example `x..xml`) matches hadoop. Any config that core accepts is therefore also accepted by hadoop's glob check.

RISKS:
- `sbt check` stays red until two things happen: hadoop-engineer applies the two test edits above, and test-engineer completes step 4b. If test-engineer runs next as planned, its `sbt check` will still show the 2 hadoop failures, so hadoop-engineer's edit should be routed before or alongside 4b.
- The fallback, if the human prefers to keep the work order's original order, is to revert only rules 2 and 3 in `globProblem`. That is a contract decision for the orchestrator and human, not something I did.

MANUAL ACTION REQUIRED: none

BLOCKED-ON OWNER: hadoop-engineer (2 test edits, listed above); test-engineer (AdversarialPipelineSuite, already routed as step 4b)

BLOCKED-ON EVIDENCE:
- `sbt check`: `[error] Failed: Total 116, Failed 2 ... scholarchain.hadoop.pipeline.RawLayoutPipelineSuite, scholarchain.hadoop.io.RawLayoutSuite` and `[error] Failed: Total 285, Failed 14 ... AdversarialPipelineSuite`.
- Failure sites: RawLayoutSuite.scala:25 (through lines 90-97) and RawLayoutPipelineSuite.scala:124 (through TestSupport.scala:84). In both, `HadoopConfig.from` now returns the raw-layout-v1 ConfigError at `hadoop.inputs.dblp[0]`. The exact edits are under CONTRACT CHANGES AND AFFECTED CONSUMERS.

NEXT GATE: hadoop-engineer applies the two test edits; test-engineer step 4b; then `sbt check` green; then contract tests, code review, human ratification
```

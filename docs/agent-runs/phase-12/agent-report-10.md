# Phase 12, agent report 10: hadoop-engineer (repair 08 step 4a-2: two raw-layout tests)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: hadoop-engineer
WORK ORDER: Phase 12 (reopened), repair 08, step 4a-2. Test-only follow-up. Core's HadoopConfig now refuses dataset-ID-first globs and `snapshot_date=` segments when a config is loaded. That broke two hadoop tests that sent such globs through the core loader. I changed them to inject the bad glob with `.copy(...)` past the loader, so hadoop's own checks are still tested, and added an assertion that core refuses the YAML form.

FILES CREATED: none

FILES MODIFIED (test code only; both files are new and untracked from earlier Phase 12 work, so `git diff` does not show them):
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/io/RawLayoutSuite.scala
  - I split the `cfg` helper. A new `load(root, dtd, edit)` returns core's `HadoopConfig.from` result as an Either. `cfg` keeps its old behaviour by failing on a Left.
  - In the test "a changed snapshot date moves every path with it; the date is never taken from a glob":
    - Core check (new): the YAML form `dblp: ["dblp/snapshot_date=2026-10-03/*.xml"]` must give a Left with a ConfigError at path `hadoop.inputs.dblp[0]` whose message contains "snapshot_date= segment". The test also asserts that the text replacement actually changed the YAML, so the case cannot pass by doing nothing.
    - Hadoop check (kept): `base.copy(inputs = base.inputs.copy(dblp = Vector(oldGlob)))` goes to `RawLayout.resolve`, and the result must still contain "hadoop.inputs.dblp". This is the same bypass pattern the suite already uses for opencitations and crossrefWorks.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/pipeline/RawLayoutPipelineSuite.scala
  - Added the import `scholarchain.core.config.{ConfigLoader, HadoopConfig}`.
  - The `run` helper gained an optional parameter `inject: HadoopConfig => HadoopConfig = identity`. It is applied to the loaded config before `PipelineDriver.run`. Every other call is unchanged.
  - In the test "the old layout (no snapshot_date segment) is refused before anything is written":
    - Core check (new): loading `only("dblp", "dblp/*.xml")` through `ConfigLoader.fromText` and `HadoopConfig.from` must give a Left with a ConfigError at `hadoop.inputs.dblp[0]` whose message contains "may not start with a dataset ID". No output root may exist afterwards.
    - Hadoop check (kept): a valid config `only("dblp", "*.xml")` is loaded, then `inject` sets dblp to `Vector("dblp/*.xml")`. The driver result must still contain "starts with a dataset ID", and the test now also asserts that `out` does not exist at that point.
    - The second half of the test (the snapshot-relative glob matches nothing outside the snapshot prefix, and the final `!Files.exists(out)`) is unchanged.
- No production code changed. No assertion was removed or loosened.

COMMANDS RUN:
- `sbt -batch hadoop/scalafmtCheckAll hadoop/test` (first try): compile error E198, unused default parameter on `load`. I removed the default.
- `sbt -batch hadoop/scalafmtCheckAll hadoop/test`: exit 0, Passed: Total 116, Failed 0.
- Mutation check: I temporarily set the injected globs to valid values (`samples/*.xml` in RawLayoutSuite, `*.xml` in RawLayoutPipelineSuite), then ran `sbt -batch "hadoop/testOnly scholarchain.hadoop.io.RawLayoutSuite scholarchain.hadoop.pipeline.RawLayoutPipelineSuite"`.
  - Result: exit 1, `Failed: Total 12, Failed 2, Errors 0, Passed 10`.
  - RawLayoutSuite.scala:110 failed on a Right result.
  - RawLayoutPipelineSuite.scala:157 failed with "matched no file", not "starts with a dataset ID".
  - So both hadoop-layer assertions catch a missing refusal. I then restored both globs.
- Final run, on the restored code: `sbt -batch hadoop/scalafmtCheckAll hadoop/test`, exit 0.
- `pgrep` for sbt processes: none left running. sbt was only run with `-batch`, so no server was started.
- The guard refused one Bash heredoc (a python3 string-replace script) as a gated-script execution. It looks like a false positive from the script's text. I did not retry a variant and made the same edits with the Edit tool.

TEST RESULTS (final run, exact lines):
- `[success] Total time: 2 s` (scalafmtCheckAll)
- `Test run scholarchain.hadoop.pipeline.RawLayoutPipelineSuite finished: 0 failed, 0 ignored, 5 total`
- `Test run scholarchain.hadoop.io.RawLayoutSuite finished: 0 failed, 0 ignored, 7 total`
- `[info] Passed: Total 116, Failed 0, Errors 0, Passed 116`
- `[success] Total time: 133 s (0:02:13.0), completed Nov 10, 2026, 7:26:02 PM`
- Logs:
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/hadoop-test-4a2-final.log
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/hadoop-mutation-4a2.log

VALIDATION RESULTS:
- Both layers are now pinned in each test. Core refuses the YAML form at the exact path, with its specific message. Hadoop (`RawLayout.resolve` and `PipelineDriver.run`) refuses the same glob injected past core, and nothing is written.
- The mutation check shows the hadoop-layer assertions fail if hadoop stopped refusing.
- `sbt check` was not run, as the work order says. It is still blocked only on test-engineer's `AdversarialPipelineSuite` (repair 08, step 4b; 14 known failures in agent-report-09). Because `markTestRun` has not run, `.claude/.last-test-run` is stale. If the Stop hook objects, that is the reason, and it is not a hadoop failure.

COUNTERS AND REJECTS: not applicable. No job behaviour changed and no pipeline run was needed for a test-only edit.

OUTPUT PATHS: none. The tests use temporary directories only.

ASSUMPTIONS:
- In RawLayoutSuite I pinned core's "snapshot_date= segment" message for `dblp/snapshot_date=...`, because core checks rule 2 before rule 3 (agent-report-09 CONTRACT).
- In the pipeline test I pinned core's "may not start with a dataset ID" message for `dblp/*.xml`.
- If domain-engineer rewords either message, these asserts will need updating.

RISKS:
- Two core message fragments are pinned in hadoop tests (see ASSUMPTIONS), so a core rewording breaks them. Both also pin the ConfigError path, which is the stable part.
- Other hadoop files show as modified or untracked in the working tree. Those are from my earlier repair (agent-report-08), not from this step.

MANUAL ACTION REQUIRED: none

BLOCKED-ON OWNER: none for this step. The repository-wide `sbt check` is still waiting on test-engineer (step 4b, AdversarialPipelineSuite).

BLOCKED-ON EVIDENCE: n/a

NEXT GATE: test-engineer step 4b, then a green `sbt check` (expect hadoop Total 116, Failed 0), then the local bounded run, deterministic output checks, code review, and human ratification.
```

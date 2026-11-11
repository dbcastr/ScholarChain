# Phase 12, test report 01: test-engineer (repair 08 step 4b: AdversarialPipelineSuite to raw-layout-v1)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: test-engineer
WORK ORDER: Phase 12 (reopened), repair 08 step 4b. Move `AdversarialPipelineSuite` to raw-layout-v1 and get `sbt check` green, without loosening, ignoring or deferring any test.

Summary: `sbt check` passes (exit 0) and `markTestRun` touched `.claude/.last-test-run`. All 14 previously failing tests now pass with their adversarial purpose intact. I added one new adversarial test for the layout itself, so adversarialTests is 286, up from 285. No production defect was found.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala (no other file was touched)

What changed in that file:
- **Fixture plumbing:**
  - A `Snapshots` map holds the snapshots from the suite's yaml: dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20, crossref 2026-10-21, opencitations 2026-09-08.
  - New helpers: `snapRel(ds)` gives `<ds>/snapshot_date=<date>`, `snapDir(root, ds)` creates it, `dtdDirOf(root)` gives the dblp snapshot prefix, and `newRoot(prefix)` makes a temporary input root with `adversarial-1.dtd` in `dblp/snapshot_date=2026-10-03/`.
  - The suite-wide `dtdDir` is removed. `SCHOLARCHAIN_DBLP_DTD_DIR` is now `<inputRoot>/dblp/snapshot_date=2026-10-03` for every run.
- **Fixture files:** mixedRoot, scaleRoot, the repeated-citation fixture (`repRun`) and the repeated-value fixture (`repeated`) now write every file under `<root>/<ds>/snapshot_date=<date>/`. Their content is unchanged.
- **Globs:** relative to the snapshot prefix, for example `*.xml`, `works.jsonl`, `*.jsonl` and `*`. None contains `snapshot_date=`, `..`, braces, `:` or a backslash.
- **`run` helper:** split into three parts with unchanged behaviour:
  - `load` (core `ConfigLoader` plus `HadoopConfig.from`, returns an Either);
  - `attempt` (returns the driver's Either, with an optional `inject: HadoopConfig => HadoopConfig` to get past core's checks);
  - `run` (fails the test on a Left, as before).
- **No assertion was removed or loosened.** No hard-coded run ID exists in the suite; run-ID comparisons stay within one fixture.
- **New `inputFile` assertions** (the suite had none before):
  - "mixed: every input record..." asserts the exact multiset of (source, snapshot, inputFile) for all 15 rejects: 10 x `dblp/snapshot_date=2026-10-03/adv.xml`, 2 x `openalex/snapshot_date=2026-10-14/works.jsonl`, 1 x `crossref/snapshot_date=2026-10-21/works.jsonl`, 1 x `orcid/snapshot_date=2025-10-20/xxe.xml` and 1 x `opencitations/snapshot_date=2026-09-08/citations.jsonl`. Each one must also exist under the input root.
  - "repeated: each repeated invalid value..." asserts the distinct (source, snapshot, inputFile) set: `dblp/snapshot_date=2026-10-03/rep.xml` and `orcid/snapshot_date=2025-10-20/rep.xml`.
- **New test** "layout: files outside the configured snapshot prefix are never read or written past" (Fixture E):
  - **Decoys:** `dblp/old.xml` and `crossref/works.jsonl` at the old location with no `snapshot_date=`, plus `dblp/snapshot_date=2026-09-01/other.xml` with its own DTD.
  - **(1)** A dblp run (`*.xml`) and a crossref run (`*.jsonl`) on the old layout are each refused with "matched no file under <snapshot prefix>", and the output root does not exist afterwards.
  - **(2)** Eight escape globs: `dblp/*.xml`, `../old.xml`, `../snapshot_date=2026-09-01/*.xml`, `snapshot_date=2026-09-01/*.xml`, `x/../../old.xml`, `{.,..}/*.xml`, an absolute path and a `file://` URI. Each is refused by core at load (error path `hadoop.inputs.dblp[0]`). Injected past core, each is also refused by hadoop's driver (`hadoop.inputs.dblp`), with nothing written.
  - **(3)** Control: `right.xml` in the correct prefix is read and nothing else is. `dblp.INPUT_RECORDS` is 1, the works are exactly `journals/adv/RIGHT` with provenance `(dblp, 2026-10-03)`, and the run manifest has `rawLayout=raw-layout-v1` and the run ID.

COMMANDS RUN:
- `pgrep -f sbt-launch`: the orchestrator's `sbt check` was running, as the coordinator said. I waited until no sbt process remained before starting my own.
- `sbt -batch adversarialTests/Test/scalafmt "adversarialTests/testOnly scholarchain.adversarial.hadoop.pipeline.AdversarialPipelineSuite"`: exit 0. "AdversarialPipelineSuite finished: 0 failed, 0 ignored, 15 total" and "Passed: Total 15, Failed 0, Errors 0, Passed 15".
- `sbt -batch check`: exit 0 in 569 s. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/check-4b.log
- The guard refused two Bash commands as fail-closed false positives. One was a shell-variable file path; the other was a sed script containing `$/d` and a `$( )` subshell. I did not retry variants: I made those edits with the Edit tool and ran sbt without a subshell.

TEST RESULTS (exact lines from the final `sbt -batch check`; the projects are matched to baselines by their distinctive totals, because sbt interleaves the output):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (14 projects; ...)
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381              core
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381              core2_13
[info] Passed: Total 140, Failed 0, Errors 0, Passed 140              entityResolution
[info] Passed: Total 422, Failed 0, Errors 0, Passed 422, Ignored 2   storage
[info] Passed: Total 196, Failed 0, Errors 0, Passed 196              services
[info] Passed: Total 290, Failed 0, Errors 0, Passed 290, Ignored 3   rag
[info] Passed: Total 116, Failed 0, Errors 0, Passed 116              hadoop
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286              adversarialTests (285 + 1 new)
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15                sparkAdversarial
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137              sparkAnalytics
[success] Total time: 569 s (0:09:29.0), completed Nov 10, 2026, 7:48:45 PM
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5                  contracts
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
Totals: 2369 passed, 0 failed, 5 ignored (storage 2 and rag 3, both pre-existing). Every project matches the expected baseline, and adversarial meets "285 or more".

VALIDATION RESULTS: scalafmt passed inside `sbt check`. No sbt process is left running; I checked with `pgrep` after the run.

COVERAGE BY REQUIREMENT:
- **Fixtures under `<ds>/snapshot_date=<date>/`:** all four fixture groups.
- **Globs relative to the snapshot prefix:** all call sites.
- **DTD per input root in the dblp snapshot prefix:** `newRoot`, with `SCHOLARCHAIN_DBLP_DTD_DIR` pointing there.
- **Reject `inputFile` expectations:** asserted exactly in the mixed and repeated tests.
- **Adversarial purposes kept:**
  - malformed XML, truncation, BOM, oversize records and entities, including the NFC/NFD case;
  - XXE canary (orcid and dblp);
  - duplicates and conflicts;
  - giant teams and common-name blocks with forced 4 KiB splits, plus determinism across split sizes;
  - repeated citation endpoints with swapped map inputs;
  - repeated invalid values and partition placement.
- **Optional layout case:** added, including a hadoop-layer check that bypasses core.

DEFECTS BY OWNER: none found.

ASSUMPTIONS:
- The new layout test's control and injection runs reuse one input root. That is safe because refused runs write nothing and the control run comes last.
- No test-side mutation run was done for the new assertions. Their discrimination rests on exact-equality checks: old relative paths would break the `inputFile` maps, and reading a decoy would make `INPUT_RECORDS` larger than 1.

RISKS:
- The suite still takes about 190 s in `sbt check`.
- The guard over-blocks some read-only and edit shell forms, as described under COMMANDS RUN. It did not affect the result.

MANUAL ACTION REQUIRED: none

BLOCKED-ON OWNER: none

BLOCKED-ON EVIDENCE: none

NEXT GATE: the orchestrator reviews this exact pass report. Phase 12 then goes to step 5 (build-engineer, D1) and step 6 (infra-engineer), followed by code-reviewer's re-review of the full Phase 12 diff, which includes this test file.
```

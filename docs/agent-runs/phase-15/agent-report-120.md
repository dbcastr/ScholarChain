# Phase 15 agent report 120: review-report-33 minor findings fixed (experiment-engineer work order 101; infra-engineer work order 102)

Archived by the orchestrator on 2026-11-26, condensed from both agents' final reports. The two work orders ran in parallel on disjoint files.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = d4224004c408703cbd1441fa6f812147b1002acf40bbd636c0fada63ed55eb89. test_derive.py: OK (47 tests per the agent).
- `git diff HEAD -- infra scripts | sha256sum` = 8a2163bdcc59b47dc95f88100a9b1b5acec909151e9ce9d023bdd10c0f6ec247.
- Untracked files:
  - test-experiment-cli-ops.sh 857a67c84c5ff546ee118bbd4e20536ee7f3b155865c5489e839714ac621d7bf;
  - fixture fb619c1a… (unchanged).
- r1 is unchanged: run-record.json 586c70ca…, summary.md 132e81f3….
- Neither agent ran scripts/check.sh; one final check follows (work order 103).

## Work order 101 (experiment-engineer, derive.py v11)
- **Finding 1:** without a usable export, these are null, each with a reason key:
  - A/B cost_estimate pairedTimestamps and timestampsSkippedOneSeriesMissing (`pairedTimestampsUnavailable`);
  - emr provisioned… and costIntegral… skipped counts (`pairedSeriesUnavailable`);
  - D perTargetPeriodsComputed/Skipped (`perTargetPeriodsUnavailable`).

  An export whose series hold no datapoints keeps measured zeros.
- **Finding 2 (removal chosen):** before writing, derive deletes only files in --out whose names are in this run's omittedOutputs (literal derive names only), and reports `REMOVED …` on stderr. A non-file under an omitted name is refused (exit 3) before any write. The r1 directory was not re-derived and is still v10.
- **Finding 3:** metrics_long.csv, series_summary.csv and metrics_timeline.csv are listed in omittedOutputs (reason cloudwatch.unavailable). neptune.svg is deliberately not listed, as the README explains.
- **Tests:** 47 OK (2 new, 2 extended); 9 mutants caught.

## Work order 102 (infra-engineer, scripts/** only)
- **Finding 4:** sc_experiment_write_through unwraps a leading `sc_retry N P`, so each attempt writes through the new sc_experiment_attempt_into into a freshly truncated `.partial`. The success and failure semantics are unchanged. All 6 retried raw reads pass sc_retry directly, and a static check enforces it. The comments are corrected.
- **Finding 5:** the policy_actions awk strips `#`, `//` and `/* */` comments (multi-line too) outside strings and template sequences. The end of an actions list is detected outside strings only. Heredocs are not modelled (none in the policy).
- **Tests:** test-experiment-cli-ops 102/0 (new cases for both findings, including a control that shows the old concatenation), test-experiment-lib 146/0, test-script-docs 100/0. bash -n and shellcheck are clean.

## Risks
- A retry hidden behind another function is not unwrapped. This is documented, and a static check covers the runner's own call sites.
- The comment stripper is best-effort; the tftest exact-set pin remains the backstop.
- Reusing one --out for different kinds can leave files that run neither writes nor omits. The README recommends a fresh --out.

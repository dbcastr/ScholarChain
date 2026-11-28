# Phase 16 repair 06: factory_metrics.py cadence and PLAN-section-1 defects (factory-metrics-v4)

Recorded by the orchestrator on 2026-11-28.

## Trigger
agent-report-17, anomalies 1-3:
1. The in_cadence regex drops 4d04d13 ("phase 5: ..."), one of the five commits PLAN 7.2 names for the human's D8 classification.
2. first_pass_proxy.csv leaves out the Wilson interval and the n<10 descriptive marker that PLAN section 1 requires.
3. The first_pass_proxy reliability label leaves out phase 16.

## Routing
- Owner: experiment-engineer, for experiments/tools/**.
- The orchestrator authorises the repair, because it brings the output back to the pre-registered PLAN. No analysis rule is chosen after seeing data.
- The raw run p16-factory-evidence-r1 stays unchanged. The run record binds offline_run.py and p16common.py, not factory_metrics.py.

## Work order
1. factory_metrics.py becomes factory-metrics-v4. The out-of-cadence list must include every commit PLAN 7.2 names (f920af1, 26e878b, 1c35480, 4d04d13, 492068c) under a rule stated in the code. It must not special-case those SHAs, and it must not drop any of the current 40 rows.
2. first_pass_proxy.csv gets a Wilson column next to Clopper-Pearson and a descriptive marker on every row with n<10.
3. The reliability label is corrected so that it covers phase 16.
4. Self-tests are added for each of the three fixes.
5. Re-derive p16-factory-evidence-r1 to the same output directory, then run every Phase 16 self-test.

A read-only code-reviewer check follows before the human commits.

## Rerun evidence: agent report 18 (experiment-engineer), condensed by the orchestrator. Values are copied exactly.

STATUS: COMPLETE. OWNER: experiment-engineer.

- **Tool files:**
  - factory_metrics.py: 8cc40c50…f896 -> beedb4d3c36416be6ad353d421ae2cfc05164f05dc74280e4b6addc9bbda6639 (factory-metrics-v4)
  - test_factory_metrics.py: 5ebf15ed…a7f0 -> 567d7a2082cbc5471626042674c969c158ac46aed9544732e7ef97b369ee0c7f
  - The diff adds 115 lines and removes 10.
- **Cadence rule:** `^(?:phase-\d{2}(?=[:\s])|human-gate:\s*phase\s+\d{2}\b)`, case-insensitive. It is exposed as CADENCE_RULE and stated in summary.md.
  - It is strictly narrower than v3, so no row is lost. No SHA is special-cased.
  - commits_outside_cadence.csv goes from 40 rows to 41. The only row added is 4d04d13 "phase 5: add human reviewed gold labels".
  - The five named commits are at data rows 37 (26e878b), 38 (f920af1), 39 (1c35480), 40 (4d04d13) and 9 (492068c).
- **first_pass_proxy.csv:** new columns wilson_low, wilson_high and descriptive. Wilson is empty when n<10, following p16common.proportion_cells, and descriptive is true for those rows. The share and the Clopper-Pearson values are identical to v3.
- **Label:** "...reliability low for phases 01-13 (items inferred from file order) to medium for phases 14-16 (explicit work-order files); intervals: Wilson (n >= 10) and Clopper-Pearson, PLAN.md section 1".
- **Tests:**
  - test_factory_metrics: 13 tests, OK. Against v3: FAILED (failures=7, errors=1). All 4 new tests fail there.
  - All 11 Phase 16 self-tests are OK, 159 tests in total.
- **Byte-identical to v3:** blocked_on, deployments, disclosure_candidates (329 rows, still unclassified), findings_by_severity, manual_interventions, manual_reading, repairs_per_phase, reports_by_agent, review_verdicts and severity_check_sample.
- **Changed:**
  - commits_outside_cadence (+1 row)
  - first_pass_proxy (new columns and label)
  - hook_block_candidates (only the version string)
  - summary.md
  - derived-manifest.json
- **Raw files unchanged:** run-record.json b7e21523…1417, plus the other three raw files.
- **Constraint slip, self-reported:** one chained `mkdir -p … && cp -p <derived>/*.csv …` with a glob. It copied the v3 outputs into the session scratchpad only, and nothing was refused. Every later command named its files explicitly.
- **Human judgement noted:** 7653bae (" phase-15 deploy-engineer: …", which has a leading space) stays outside the cadence. The human decides under D8.
- **Cost:** USD 0.

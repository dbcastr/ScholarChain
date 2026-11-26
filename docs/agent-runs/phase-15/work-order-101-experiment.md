# Phase 15 work order 101: experiment-engineer, fix review-report-33 minor findings 1-3 (derive.py v11)

Issued by the orchestrator on 2026-11-26. The human prefers fixing minor findings.

## Fixes (experiments/tools/derive.py, test_derive.py, README.md)
1. **A/B and D diagnostics:** the pairedTimestamps / timestampsSkippedOneSeriesMissing family (cost_estimate.json, emr.costIntegral…, emr.provisioned…) and queryLoad.scaling.perTargetPeriodsComputed/Skipped are null, with a reason, when the export is absent or a placeholder, consistent with C (derive.py:1786-1787). Add assertIsNone tests.
2. **Stale files on re-derive:** when deriving into an existing directory, an omitted output already present there must not survive silently. Either remove it, but only files whose names derive itself can produce, never anything else, or refuse with a clear message. Choose and justify. A test re-derives into a directory that already holds an omitted name.
   - **Do not re-derive into the committed r1 directory.** It stays the v10 output.
3. **metrics_long.csv, series_summary.csv and metrics_timeline.csv:** list them in omittedOutputs when there is no usable export, or narrow README:1089 to match the behaviour. Prefer listing them.

## Constraints
- Keep generator v11, and update the README v11 section.
- Do not touch any raw file, the r1 derived directory, scripts/** or infra/** (infra-engineer is concurrently fixing findings 4-5).
- Run test_derive.py and report its output.
- Do not run scripts/check.sh; the orchestrator sequences one final check after both work orders.
- No AWS, no gated scripts, no commit.
- Report `git diff HEAD -- experiments | sha256sum`.

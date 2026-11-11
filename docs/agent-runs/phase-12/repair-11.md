# Phase 12, repair 11: routing review-report-05 findings

Source: `review-report-05.md` (REQUEST_CHANGES, 1 major and 5 minor findings).

Orchestrator spot-check of the source:
- F1 is confirmed: `NeptuneBulkLoad.lockCluster` returns a CONFLICT for any graph run other than the lock holder, and `workflow.tf:316-318` runs NeptuneLoad before EmbedEnqueue.
- F2 is confirmed: in `EmbeddingCommands.scala` (around lines 477-504), a Left from `attributes` leaves `stoppedBy` at "queue-drained", so `drained` is true.

## Human decisions (2026-11-10, AskUserQuestion)

- **F1:** "Reorder + opt-in".
  - NeptuneLoad moves to after EmbedWork.
  - A Neptune load becomes an explicit opt-in in the per-run approval record.
  - run-bounded-pipeline refuses the opt-in when the cluster already holds a graph run.
  - The one-graph-per-cluster limit and the human-only reset are documented.
- **F2-F5 and the defensive ECS exit-code check:** "Fix now".
- **F6 (review-report-03 M2, now broader):** "Fix now". The `git diff --name-only C P` gate covers only reports/** and docs/agent-runs/**. M1 and N1-N5 stay deferred to Phase 13.

## Routing

The order avoids two sbt runs at once.

| Order | Owner | Work |
|---|---|---|
| 11a (parallel with 11b) | infra-engineer | F1 (reorder, opt-in field, pre-run lock check, README); F4 (retry wait at least the visibility timeout); F5 (poll interval at most the max wait, as a toggle guard); a defensive ExitCode check on every RunTask success; F6 (C..P diff gate). Re-plan both variants. No sbt. |
| 11b | rag-engineer | F2: counts that cannot be read mean not drained, plus a feature test. Module tests, then `sbt check`. |
| 11c (after 11b) | storage-engineer | F3: enforce --max-rejects before any metrics-load write, plus a feature test. Then `sbt check`. |
| 11d | code-reviewer | Re-review of the repairs. |

## Results so far

- **11b, rag-engineer (`agent-report-13.md`):** F2 fixed. `sbt check` passed: 2371 passed, 0 failed, 5 ignored. The marker was touched at 23:03:42.
  - The orchestrator also checked the `dim-256` label quoted in the report. It comes from the test fixture, while production derives it from the config dimension, 1024 (`EmbeddingModelVersion.scala:79`).
- **11a, infra-engineer (`agent-report-14.md`):** F1, F4, F5, F6 and the ExitCode check are done. The orchestrator re-ran, each in its own tool call:
  - `terraform fmt -check`: exit 0.
  - `terraform validate`: Success.
  - shellcheck: exit 0.
  - `bash -n` on the 10 scripts: exit 0.
  - Plan checksums (each equals `sha256sum plan.tfplan`):
    - defaults `20261111T050655Z`: 62cbee54f4a809994cda9032759676ef556dc42bbe2b0647096c001c6dd135cd
    - all-toggles `20261111T050721Z`: bd6938cb0b058ecd74693642c58f86652747856ba35a683c36414b5460f74655
  - These supersede the plans in agent-report-11.
- **Open choice for the human (agent-report-14 RISKS):** the worst case does not count the RunTask start-failure retry waits. That case could reach about 616 minutes, against a 600-minute timeout. Raising `pipeline_timeout_minutes` to 620 (and `--max-wait-minutes` to 640) was not done.

- **11c, storage-engineer (`agent-report-15.md`):** F3 fixed. It also fixed the same write-before-gate defect in vector-load, which was not requested but is in its own module and is reported for review. `sbt check` passed: 2374 passed, 0 failed, 5 ignored. The marker was touched at 23:37:00, and the orchestrator found no source newer than it.
- **Waiting without a second sbt run:** while storage-engineer's run was in progress, the orchestrator waited on its sbt process with `pgrep`. It did not start its own `sbt check`, because that would have collided with the run.
- **11d routed:** code-reviewer re-reviews F1-F6, the ExitCode check and the vector-load change.

Phase 14 first-run checks added by review-report-05:
- ECS `.sync` behaviour on a non-zero exit;
- the casing of the Cause keys;
- EMRFS `_$folder$` marker objects in run directories.

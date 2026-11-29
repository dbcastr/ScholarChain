# Phase 17 decision 01: identity placeholders, offline final state, no pipeline replay

Recorded by the orchestrator on 2026-11-28. The human architect answered three questions.

| Question | Answer |
|---|---|
| What README shows for the student name and university email | **Leave placeholders.** documentation-engineer writes `<STUDENT NAME>` and `<UNIVERSITY EMAIL>`. The human fills them in by hand before committing and discloses that as a manual edit in `human-gate.md`. |
| How to meet the cloud-facing final-gate items | **Offline, against the documented final state.** No AWS traffic and no cost in Phase 17. Terraform `fmt -check` and `validate` run locally. The documented final state is "destroyed", citing `reports/deployments/cleanup/20261127T044752Z/`. Query and evidence examples come from the archived 77/77 smoke test of b4ac442 (`reports/deployments/20261126T075813Z-b4ac4421c8a4/`). The release manifest records the last accepted deployment's image digest and plan checksum. The cleanup rehearsal is the Phase 15 cleanup evidence. |
| Whether to run `scripts/run-bounded-pipeline.sh --local` | **No.** The final-gate item "The bounded pipeline can be rerun" is recorded as **not performed in Phase 17**. The documentation states this, and the human gate records it. |

## Consequences for the work order
- No redeploy, no plan approval, no cost bound and no cleanup run.
- deploy-engineer's only Phase 17 task is the release manifest under `reports/releases/**`, written from committed evidence.
- documentation-engineer must not present the local pipeline as replayed in Phase 17. It may cite earlier committed pipeline evidence with its date and run ID.

# Phase 15 agent report 60: storage-engineer, work order 27 (name-index-load policy exclusions)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Orchestrator verification (read-only): `git diff -- modules/storage | sha256sum` = 1a2321cd98220a0f00cbe87c7c331f731d08a5760b950bbede49d6392a7781eb, as reported; 6 files under modules/storage. The entity-resolution diff was unchanged at b9754e41… when checked.

STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: work-order-27-storage.md.

## Change
- **Builder:**
  - A researcher that is untainted, has complete decisions and has at least one CONFLICT, REJECTED or UNRESOLVED decision is now a **policy exclusion**. It gets a `NameIndexExclusion` record (schema `storage-name-index-exclusion-v1`) carrying outcomes per kind, mentionCount, capped not-ACCEPTED mention IDs with the true count, markerCount, ER policy and run, sourceUri, and provenance including the sha256 of the researcher record.
  - It is not a reject. It is still not a candidate, and its markers are unchanged (reason NOT_ACCEPTED).
  - Integrity before policy: DECISIONS_INCOMPLETE is now checked before NOT_ACCEPTED, so a missing decision is never hidden as an exclusion.
- **CLI summary:** new fields `policyExclusions`, `policyExclusionsByOutcome` (researchers) and `policyExcludedAssignmentsByOutcome` (decisions), always with all three keys. `rejected` and `rejectCodes` now mean integrity rejects only.
  - Order: the exclusions report is written, then the `--max-rejects` gate, then the DynamoDB write.
  - New fail-closed guard, needing no flag: exclusions with zero candidates give exit 4 and no write.
- **Report:** `reports/storage-load/run=<erRunId>/rejects/<target>.exclusions.jsonl`, put-if-absent, deterministic bytes.
  - A separate file keeps the `storage-reject-v1` invariant: one line per reject, equal to `rejected`.
  - It sits under `rejects/` because the loader role may write only `reports/storage-load/run=*/rejects/*` (iam.tf:385), so no Terraform change is needed. This is inferred from the code and not yet seen in the cloud.
- No CLI flag added or renamed; workflow.tf:448 stays valid.

## Tests
- 3 new and 1 updated builder tests; 3 new CLI tests:
  - `--max-rejects 0` loads with exclusions, and a rerun is idempotent;
  - an integrity reject still gives exit 4 with no write;
  - zero candidates gives exit 4.
- Mutation (the old NOT_ACCEPTED reject restored): 5 tests failed.
- `sbt --client check` exit 0 (1346 s; storage 497 passed with 2 ignored, ER 159; markTestRun touched). The first attempt failed only on scalafmt in the entity-resolution files that the other agent was still editing.

## Findings
- **The 2 extra markers:** `markersBuilt` counts marker records (one per name key), not researchers. No code produces a marker without a reject. All 1963 markers belong to the 1961 NOT_ACCEPTED researchers, two extra name keys from name variants. The run report's "+2 other exclusions" inference is wrong.
- **Codes that may also be policy outcomes** (reported, not changed): OVERSIZE (`--max-ids-per-list` bound), NAME_KEY_UNAVAILABLE, METADATA_MISSING.
- **Consumers outside modules/storage:** none affected.
  - workflow.tf, variables.tf (optional documentation note), iam.tf, the rag embedding CLI, the adversarial and rag identity suites, scripts/**, experiments/** and docs/** were checked.

RISKS:
- Do not rerun NameIndexLoad alone against ER run run-83b49299…: its existing rejects report would give a put-if-absent CONFLICT (exit 8) after the DynamoDB writes. A new pipeline run at a new commit gets a new ER run ID.
- No bound on the exclusion fraction; only "all excluded" fails closed. An optional `--max-exclusion-fraction` (or a configuration value) is proposed for infra-engineer and not implemented. p15-10k-02 would be 4.6%.
- During a shared-server sbt call the agent saw "Canceling execution…" twice. The entity-resolution agent's own `sbt --client check` later passed (agent-report-59).

NEXT GATE: code review; the consumer follow-ups (work orders 29 and 30) before the next run.

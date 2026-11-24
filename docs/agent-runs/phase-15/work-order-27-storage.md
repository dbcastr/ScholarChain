# Phase 15 work order 27: storage-engineer (name-index-load: report policy exclusions separately from rejects)

Routed by the orchestrator on 2026-11-24 on the human instruction "Yes let both agents run in parallel" (decision recorded in this file and work-order-28). Runs in parallel with work-order-28 (entity-resolution-engineer, modules/entity-resolution only).

## Evidence
- p15-10k-02 failed at NameIndexLoad, exit 4 (agent-report-58; reports/deployments/pipeline-runs/20261124T065527Z-e1442f07fe82-p15-10k-02/run-report.md). Loader summary:
  `name-index-load: 1961 rejected records exceed --max-rejects 0 (codes NOT_ACCEPTED)`;
  `{"exitCode":4,"rejected":1961,"details":{"candidatesBuilt":40672,"markersBuilt":1963,"erPolicyVersion":"er-policy-v2","written":false,"rejectCodes":{"NOT_ACCEPTED":1961}}}`.
- Human decrypting read of the rejects report: all 1961 are researchers with at least one CONFLICT assignment (no REJECTED, no UNRESOLVED).
- CONFLICT comes from the ER over-merge guard: Resolver.scala:543 marks an assignment CONFLICT when the mention's ORCID is contested by OrcidGroupGuard. This is a designed policy outcome on real data; the samples never produced one.
- ResearcherNameIndexLoader.scala:123-126 and 612-618: such a researcher is not a candidate, gets a marker (`researcher-name-marker-v1`, reason NOT_ACCEPTED), and is also counted as a reject. infra/terraform/workflow.tf:448 passes `--max-rejects ${var.loader_max_rejects}` (default 0, shared by every loader).

## Task
1. In modules/storage only: make name-index-load classify NOT_ACCEPTED researchers as **policy exclusions**, not rejects.
   - They stay excluded from candidacy and keep their markers exactly as now.
   - They are reported in the summary as a separate count with a breakdown by assignment outcome (CONFLICT / REJECTED / UNRESOLVED), and stay listed in a run-scoped report with provenance (ER run ID, policy version, researcher ID, reason). Choose whether that is the existing rejects file with a kind field or a separate exclusions file; justify it against existing consumers.
   - They do not count against `--max-rejects`.
2. Keep every integrity code counting as a reject: MALFORMED_ROW, CONTRACT_VIOLATION, MISSING_PROVENANCE, RUN_MISMATCH, POLICY_MISMATCH, CONFLICTING_DUPLICATE, DECISIONS_INCOMPLETE, MISSING_ENDPOINT, OVERSIZE and the rest. If you believe any other code is also a policy outcome, do not change it; report it with reasons.
3. Explain the 2 markers that are not NOT_ACCEPTED (markersBuilt 1963 vs rejected 1961) from the code: which codes produce markers without counting as rejects today.
4. Do not add or rename a CLI flag; the state-machine invocation must stay valid unchanged. If you conclude a bound on exclusions is needed (for example failing when candidatesBuilt is 0, or an exclusion-fraction guard), you may add a fail-closed check that needs no new flag; anything needing a flag is a proposal for infra-engineer wiring, reported, not implemented.
5. Find, read-only, every consumer of the loader summary fields or the rejects report outside modules/storage (scripts, experiments, docs, tests/). Do not edit them; list each file and line and whether the change affects it, with its owner.
6. Feature tests in modules/storage/src/test/**: a run with NOT_ACCEPTED researchers and `--max-rejects 0` succeeds, writes the candidates, writes the markers, and reports the exclusion counts by outcome; an integrity reject still fails with exit 4 and writes nothing; the tests fail if the old behaviour returns.
7. `sbt check` must pass; include its exact output. Another agent edits modules/entity-resolution in parallel: use `sbt --client` for every sbt command so both agents share one sbt server. If a failure is confined to modules/entity-resolution, report it and rerun later rather than touching that module.

Constraints: write only under modules/storage/**. No AWS calls, no commits. Return the common report contract with the diff summary and `git diff -- modules/storage | sha256sum`.

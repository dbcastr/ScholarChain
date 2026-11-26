# Phase 15 agent report 110: experiment-engineer, the A, C, D and F manifests refreshed for the current 10K system (work order 86; BLOCKED-ON for D only)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = fd50d0ed3e763cc18b364124206fb2215b0f221f2d17c09835abe39998430c20. 8 files changed, 422 insertions and 85 deletions, all under experiments/.
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`: "Ran 35 tests … OK".
- course.tfvars:95-96 still bind the services to p14-sample-08: graph run run-ca9c3d30…, ER run run-19fac4e6….

STATUS: BLOCKED-ON (D only)
OWNER: experiment-engineer

## Changes
- **Manifests:** A, C, D-load, D-scaling and F. Only the notes changed; bounds are unchanged. All notes are within the schema's 2,000-character limit (offline mirror of sc_experiment_manifest_errors).
- **A:** bound to p15-10k-07.
- **C:** bound to p15-10k-05, the only run with a real embedding backlog. The runner refuses only a RUNNING source execution (run-experiment.sh:258-271, 567), so a FAILED run is accepted. The Titan text is replaced with Voyage's. Collect by 2026-12-09.
- **F:** code lines re-cited at HEAD: QueryJobQueue.scala 254-284 and 385-418; QueryWorker.scala 461-476 and 483-500.
- **derive.py v9 → v10:**
  - a PIPELINE EXECUTION <status> line opens summary.md for a source execution that is not SUCCEEDED;
  - C gains null-not-zero embedding-model series fields (no Bedrock series under Voyage);
  - the burstProjection rule text drops "m5.xlarge primary only", with the numbers unchanged.
- **test_derive.py:** 33 → 35 cases. 4 mutants were each caught.
- **README:** new sections "Current system and readiness (work order 86)" and derive v10; stale values fixed.

## Readiness finding (BLOCKED-ON infra-engineer, then a plan approval and a deploy)
- Deploy 12 serves a mixed state.
  - The graph run binding controls the run ledger, metrics and rankings, and the ER run controls name resolution (Composition.scala:434-446, GraphStages.scala:76-99, ResearcherResolver.scala:238). These still serve p14-sample-08.
  - Neptune (only the p15-10k-07 graph) and the -v2 vectors (filtered by modelVersion only) are already current.
- **Fix:** in course.tfvars, set `services_graph_run_id = "run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576"` and `services_er_run_id = "run-5ca9b969db36930b85310ead4aa0a545ed789e46e3357370bda83b2e36e59b6d"`, update the comment, then plan and deploy. Only the task-definition environment changes.
- **Not blocked:** A and C (committed runs) and F (queues and ECS recovery).

## Proposed approval fields (the manifest sha256s are for this draft; recompute after any edit)
- c-embedding-backlog: manifest_sha256 82fc90b3…, cost 0.1, outputs_sha256 1f106c8d… (deploy 8), pipeline_run_manifest_sha256 0886a49c… (p15-10k-05).
- a-pipeline-baseline: manifest_sha256 e868084c…, cost 0.25, outputs_sha256 1a5c22d1… (deploy 12), pipeline_run_manifest_sha256 6f7674d2… (p15-10k-07). Needs the p15-10k-07 evidence committed.
- f-failure-recovery: manifest_sha256 575ded2a…, cost 0.1, failure_trigger poison-message-then-stop-query-worker.
- d-query-load (3.2) and d-query-scaling (12): need the rebound deployment's outputs.

## Risks
- **Hand-computed, not measured:** A's burst projection at the 50K heap of 12 GiB is INSUFFICIENT. The floor is 17.83 GiB and the recommended heap 26.74 GiB, and the export of 5 × 1,065,082 is above 2,500,000. This affects paused work order 85.
- G3's written justification (the Titan quota bounds the drain) no longer holds under Voyage. This is for infra-engineer and the human.
- The experiment-operator role's KMS access to the Step Functions history is UNVERIFIED (G1).

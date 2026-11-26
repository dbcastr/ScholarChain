# Phase 15 work order 86: experiment-engineer, refresh the A, C, D and F manifests for the current 10K system

Issued by the orchestrator on 2026-11-26 after agent-report-109. The human decided to run the experiments before the 50K run. Work order 85 (50K infra) was stopped before any edit and is paused.

## Goal
- Update the drafts in experiments/ so the human can commit them and approve each run with an experiment approval record.
- Priority order:
  1. `d-query-load`, `d-query-scaling` and `f-failure-recovery`, which must finish before any 50K deploy (experiments/README.md:152);
  2. `a-pipeline-baseline` and `c-embedding-backlog` (collections; C's 60 s data must be collected by about 2026-12-10).
- B, b0 and E are out of scope. B waits for the 50K run; E stays blocked (G9).

## What changed since work order 14 (facts, from committed evidence)
- **Embedding:** Voyage voyage-4-lite (decision-14), no longer Titan V2. Target 10,250, max units 10,500, -v2 indexes. course.tfvars:160-163.
- **Neptune:** cluster scholarchain-course-graph-g2 on db.r8g.large, protected (deploy 12, agent-report-108). The graph was loaded by run p15-10k-07 (graph run run-ae9b974a…): 195,491 nodes and 491,875 relationships (agent-report-109). The lock is held, so no further Neptune load is possible without a reset.
- **p15-10k-07** (reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/): SUCCEEDED and the full source for A. The ER heap was 6 GiB, not 10. Partitions are as in the run manifest. It enqueued 0 messages and made 0 Voyage calls (refreshed 10,250), so it is **not** a valid source for C.
- **p15-10k-05** (reports/deployments/pipeline-runs/20261125T064433Z-1948e70bdbdb-p15-10k-05/):
  - EmbedWork session 1 wrote all 10,250 vectors in 1,918 s with 1,030 Voyage requests, 0 throttles and 0 dead letters, and exited 9 (messages-in-flight).
  - Session 2 drained.
  - The run then FAILED at NeptuneLoad (LOAD_EXPORT_OVER_LIMIT).

  This is the only run with a real embedding backlog, so it is C's source. The failure is reported, not hidden.
- **Deployed:** deploy 12, commit 7a29e24, image services:7a29e243… Services were 1/1 except graph-api at 0/0 (agent-report-107). `service_autoscaling_request_target = 4` is in course.tfvars:88 and deployed.

## Tasks
1. **D and F manifests and README sections:**
   - replace every stale value: about 9,250 vectors, Titan, "deploy 1", and the 10 GiB ER heap;
   - restate the preconditions against the current deployment;
   - keep the Haiku-quota design (decision-04) and the bounds unless a fact above changes them, and say why.
   - For F, keep the human-triggered failure plan and check that the cited code lines (QueryJobQueue.scala, QueryWorker.scala) still match at HEAD.
2. **Readiness, read-only from the code and config:** do the services serve the p15-10k-07 data (graph, metrics, name index, -v2 vectors) without a rebind or redeploy? If they need one, say so as `BLOCKED-ON <owner>` with evidence; do not work around it.
3. **A:** bind to p15-10k-07. Update the expected and observed figures (counters from its run manifest and run report). Check that derive's burstProjection still works with the 6 GiB heap and the Voyage selection.
4. **C:** bind to p15-10k-05.
   - Check in scripts/run-experiment.sh (read only) and derive.py whether a FAILED pipeline run is accepted as a collection source. If it is not, report the runner change for infra-engineer as BLOCKED-ON rather than changing scripts/.
   - Replace the Titan quota text and series (Bedrock Invocations and InvocationThrottles) with what applies to Voyage. If derive.py expects Titan series, update it and its self-test.
5. For each runnable manifest, give the exact `key: value` fields the human's experiment approval record needs, with the cost bound and the source run manifest sha256 where it applies.

## Constraints
- Write only experiments/** (and load-tests/** if needed). Do not run scripts/run-experiment.sh or any gated script; no run is approved.
- No AWS calls.
- Run `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` and report its exact output.
- Never print secrets, the client CIDR or the budget address. Do not commit.
- Return the experiment-engineer report contract, with `git diff HEAD -- experiments | sha256sum`.

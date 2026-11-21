# Phase 15 gate summary for commit C1' (assembled by the orchestrator, updated 2026-11-20)

This is not the human gate record. The human architect writes `human-gate.md` and `commit.txt`. Nothing in Phase 15 has been committed, planned on the S3 backend, applied, deployed or run in the cloud.

## Where Phase 15 stands

| Stage | What | Status |
|---|---|---|
| C1' | Neptune on, ECS autoscaling (request target 4), experiment-operator role, alarms, runner, model-call limiter (R6), manifests and derivation tools | **Ready for your review**: final review-report-06 APPROVE; repair 04 (wording) checked by the orchestrator; final check 12/12 |
| Plan | `scripts/plan.sh --env course` at C1' (S3 backend) | Next (infra-engineer, after `sbt dockerLocal`) |
| A1 | `plan-approval-15.md` committed alone | Next (human) |
| Deploy | Neptune, autoscaling, query-worker 1, new task definitions and image (limiter) | Next (deploy-engineer) |
| Pipeline | Baseline run with `neptune_load: true` (experiment A input) | After the deploy (pipeline approval record) |
| Experiments | A, b0, C, then cycle 2 (graph-api 1, rebinding), then F, d-query-load, d-query-scaling; B optional; E blocked | Per-run experiment approval records |

## What C1' contains

| Area | Owner | Orders | Reports | Reviews |
|---|---|---|---|---|
| Neptune toggle (cycle 1), query-worker 1, experiment-operator role (G1), ECS autoscaling with no-flap scale-in (G2) and course request target 4, p95 latency alarms (G4), A/B counters, Neptune metrics and scale-in tail (G5), query question from graph.windows (G8), abstention columns, quota read, plan-summary capacity flags, deploy.sh desired-count wait, check.sh G3 fix and G12 | infra-engineer | WO-01, WO-02, WO-04, repairs 01, 02, 04 | agent-report-02, -04, -07, -13, -15 | review-report-01 REQUEST_CHANGES; -02, -03, -06 APPROVE |
| Enforce operations.maxConcurrentLlmCalls (ModelCallLimiter, model-call-limit-v1) | rag-engineer | WO-03, repair 03 | agent-report-10, -11 | review-report-04 REQUEST_CHANGES; -05 APPROVE |
| Manifests A, B, b0, C, D sweep (1/2/4/8 x 8), D scaling (2 x 120, target 4), E (draft, blocked), F; derive.py v7 and 27 tests; README; deletion of example-query-load | experiment-engineer | steps 1, 1b-1f, repairs 02, 04 | agent-report-01, -03, -05, -06, -08, -09, -12, -14 | review-report-02, -03, -05, -06 APPROVE |

## Evidence

- `./scripts/check.sh`: 12/12 PASS, `target/check/20261120T010311Z-f8471f068571` (agent-report-15), finished 2026-11-20T01:27:56Z. No in-scope file is newer than the check start. It includes `sbt check` (G5), the script self-tests (G9, 22 files) and test_derive.py (G12, 27 tests).
- Local-backend review plan (not deployable, empty state): add=341 change=0 destroy=0 replace=0. Stateful deletions or replacements 0; IAM 34 creates; high-cost creations 8; capacity increase: query-api scalable target max 2. checkov: 809 passed, 0 failed, 29 skipped.

## Human decisions recorded

- decision-neptune-on.md: Neptune on this phase.
- decision-02-budget-runs.md: the infrastructure may exceed the USD 25 budget; query-worker 1; D bounds; delete example-query-load; check the quotas.
- decision-03-quota-r6.md: the Haiku quota stays; fix R6.
- decision-04-d-quota.md: adapt experiment D to the quota of 10 per minute.
- decision-05-request-target.md: query-api request target 4.
- human-env-pyyaml.md: PyYAML installed for Homebrew Python 3.15.2.

## What to check in the S3-backend plan (approval points)

| # | Point | Source |
|---|---|---|
| 1 | Neptune created (cluster, instance db.t4g.medium, subnet and parameter groups, log groups, CPU alarm). About USD 2.23/day; environment about USD 6.65/day | agent-report-02 |
| 2 | query-worker desired_count 0 -> 1, flagged under capacity increases | agent-report-02, -04 |
| 3 | `aws_ecs_service.service["query-api"]` and `["graph-api"]` "has moved to" `aws_ecs_service.scaled[...]`, no ECS service destroyed | review-report-01, -02 |
| 4 | Creates (not updates): `aws_appautoscaling_target.service["query-api"]` (min 1, max 2), `["graph-api"]` (0/0), `aws_appautoscaling_policy.requests["query-api"]` target_value **4**, `aws_appautoscaling_policy.cpu["query-api"]` target 60. New output `service_autoscaling` | review-report-06, agent-report-15 |
| 5 | New experiment_operator role: read-only, MFA trust, 7200 s session, GetServiceQuota on bedrock/L-CCA5DF70 only. Task-role, loader and pipeline_operator Neptune grants become active | agent-report-02, -04 |
| 6 | Task definitions replaced (new image with the limiter; Neptune endpoints). State machine updated (NeptuneLoad path). Five p95 latency alarms | agent-report-02, -04 |
| 7 | No stateful deletion or replacement | plan summary |
| 8 | Plan checksum, account, Region, cost bound in plan-approval-15.md | deploy gate |

## Accepted residuals

- N1 (review-report-03): the static autoscaling-policy guard is a text scan; obfuscated HCL is covered by code review.
- review-report-03 risks: v5+ treats an entirely absent Task series by the labelled fallback; G3 has no per-gate timeout; mutations a-f do not require guard exit 0; scheduled actions are not covered by the policy guard.
- review-report-05 risks:
  - the limiter does not guard against a non-interrupt exception thrown from its closures (impossible with today's closures);
  - one real-time test could be slow-machine sensitive;
  - there is no test of a sink throwing during an interrupt;
  - a first attempt with little time left is still invoked (a viability floor would need a new config value, owned by domain-engineer).
- Experiment F `(pending or 0)` in derive_failure (agent-report-08, disclosed).
- The d-query-scaling notes say "(now 10)" until the apply.
- Experiment E is blocked by G9: no retrieval-mode selector (rag-engineer, service-engineer, domain-engineer).
- G3 (embedding backlog scaling) is justified rather than implemented. G6 (the B burst selector) is design only. Spark task and shuffle metrics are not collected.
- Optional follow-ups: publish the limiter stats as metrics (service-engineer); document maxConcurrentLlmCalls in the OperationsConfig scaladoc (domain-engineer).

## Your next steps, in order

1. Review the diff (`git status`, `git diff`, the untracked files) and commit C1'. It includes infra/**, scripts/**, modules/rag/**, experiments/** (with the example-query-load deletion) and docs/agent-runs/phase-15/**. plan.sh and deploy.sh require a clean tree.
2. `sbt dockerLocal` (or `./scripts/package.sh`) from the clean C1' tree.
3. Restart Claude Code with the deployment profile and the budget address in its environment, as in Phase 14. Then ask the orchestrator to have infra-engineer run `scripts/plan.sh --env course`.
4. Check the plan summary against the points above. Write and commit only `docs/agent-runs/phase-15/plan-approval-15.md` (A1).
5. The orchestrator routes `/deploy` to deploy-engineer.

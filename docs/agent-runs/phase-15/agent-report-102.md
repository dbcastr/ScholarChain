# Phase 15 agent report 102: infra-engineer, Neptune OOM fix folded into the graph reset (work order 74)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report. The agent returned STATUS BLOCKED-ON the human architect for approvals and cost decisions only; the infra work is complete.
- **Orchestrator verification:**
  - HEAD 8157b54;
  - `git diff HEAD -- infra scripts | sha256sum` = ab8aab8714fe6ed5e771fa02c4284ed2d0a2298068cbff4cb3ac11f36fd5988d;
  - modified: README.md, environments/course.tfvars, tests/neptune_load_only.tftest.hcl, variables.tf, scripts/tests/test-terraform-neptune-load-only.sh;
  - the only non-comment course.tfvars change is `+neptune_deletion_protection = false`;
  - check log target/check/20261126T010742Z-8157b5427a17: "==> [check] RESULT PASS all 12 gates passed".

STATUS: BLOCKED-ON (human approvals only)
OWNER: infra-engineer

## Findings
- **loadParallelism = MEDIUM**, set at infra/config/scholarchain-config-course.yaml:80 and packaged into the image (packaging/services/Dockerfile:35; SCHOLARCHAIN_CONFIG_FILE at compute.tf:214).
  - The AWS loader reference says MEDIUM is vCPUs/2, so it is 1 thread on a 2-vCPU writer, and LOW cannot be fewer. Unchanged.
- **Writer class for generation 2: db.r8g.large** (2 vCPU, 16 GiB, 4× the memory per thread).
  - Orderable for 1.4.8.1 in us-east-1 (all AZs, including the data-subnet AZs); family neptune1.4, so the parameter groups are unchanged.
  - **Prices** (Price List, us-east-1, effective 2026-11-01):
    - t4g.medium USD 0.093/h;
    - r8g.large USD 0.276/h (USD 6.62/day, USD 201.48 per 730 h);
    - r7g.large USD 0.276/h, r6g.large USD 0.3287/h, r5/r6i/r7i.large USD 0.348/h;
    - x2g.large USD 0.5472/h (fallback, 32 GiB).
  - The thread-memory model for loader threads is UNVERIFIED.

## Changes
- **course.tfvars, plan A:** `neptune_deletion_protection = false`, plus the plan B lines in a comment. The instance class is unchanged in plan A.
- **variables.tf:** a `neptune_instance_class` validation allowing only db.t4g.medium and db.r8g.large, and an updated description.
- **Tests:** the tftest gets 3 runs (plan B class, scale-back class, class refused). test-terraform-neptune-load-only.sh: EXPECTED_RUNS 9, 2 static checks, mutation i.
- **README:**
  - "Replacing the graph": cost and downtime, step 0(b), the exact plan A expectation, the plan B lines, verification of the class;
  - new subsections "Writer class for generation 2" and "After the load: scaling the writer back";
  - a cost table row.

## Expected plan A (at commit C1, image tag C1)
- **Update in place (11):**
  - aws_neptune_cluster.graph[0] (deletion_protection true → false only);
  - the 6 ECS services;
  - aws_sfn_state_machine.pipeline;
  - the pipeline_operator, pipeline_states and service_rollback_states policies (routine re-reads).
- **Replace (9):** the task definitions.
- **Counts:** add 0, change 11, destroy 0, replace 9. Stateful resource actions 1 (the cluster update), stateful deletions or replacements 0, high-cost 0.
- **Stop on:** any Neptune instance change or other difference.

## Plan B lines (replacing the plan A line)
```hcl
neptune_cluster_generation  = 2
neptune_instance_class      = "db.r8g.large"
neptune_deletion_protection = true
```
- Still exactly 4 stateful replacements: the cluster, the instance (g2-0) and the audit and slowquery log groups.
- 1 high-cost creation (the instance). Downtime about 30-60 min (UNVERIFIED). A scratch tftest with these lines passed 9/9.

## Scale-back (documented, not implemented)
- Set `neptune_instance_class = "db.t4g.medium"` at generation 2: an in-place class change with 0 stateful deletions, applicable by deploy-engineer.
- With apply_immediately = false it happens in the Sunday 08:30-09:30 UTC maintenance window. r8g is billed until then.

## Validation
- fmt and validate PASS; bash -n and shellcheck PASS.
- test-terraform-neptune-load-only 22/0 (tftest 9/0; 9 mutations fail as expected).
- checkov 810 passed, 0 failed, 30 skipped.
- scripts/check.sh: `==> [check] RESULT PASS all 12 gates passed` (G5 690 s).

## Risks
- **Budget:** scholarchain-course-monthly shows USD 51.43 actual against the USD 25 limit (forecast USD 50.10, 2026-11-25T17:40Z). r8g.large adds USD 4.39/day.
- OOM may persist on r8g.large. The fallback is x2g.large, which needs another diff and another reset.
- The cluster is unprotected between plans A and B.
- The scale-back is deferred to the maintenance window.

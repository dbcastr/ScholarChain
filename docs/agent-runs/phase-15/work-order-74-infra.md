# Phase 15 work order 74: infra-engineer, Neptune OOM fix folded into the graph reset (plan A preparation, plan B specification)

Issued by the orchestrator on 2026-11-26.
- **Human decision** (2026-11-26, answering "how should we fix it"): "Bigger writer in plan B (Recommended)". That means:
  - a larger writer class as part of the plan B cluster replacement;
  - lower the loader's parallelism if it is HIGH (or OVERSUBSCRIBE).
- **Only one agent runs at a time.**

## Background
- **The root cause** (agent-report-101, diagnostics run p15-10k-06-diag-01): the vertex bulk load cb882447 ended LOAD_CANCELLED_DUE_TO_ERRORS with `OUT_OF_MEMORY_ERROR` on nodes/AuthorMention-00000.csv (139,941 rows), after 30,628 records in 6 s, with parsingErrors 0 and datatypeMismatchErrors 0.
- **The writer** is db.t4g.medium: the variables.tf:728-732 default, which course.tfvars does not override.
- **The loader** submits `parallelism` from `neptune.loadParallelism` (AwsNeptune.scala:43; core NeptuneLoadParallelism LOW/MEDIUM/HIGH/OVERSUBSCRIBE). Where the deployed value comes from (the config object, pipeline.env, task definition environment or a core default) is not yet established.
- **The graph reset procedure** is your WO66 Task B (infra/terraform/README.md "Replacing the graph: human procedure"):
  - plan A: `neptune_deletion_protection = false`, in place, 0 stateful deletions, applied by deploy-engineer;
  - plan B: `neptune_cluster_generation = 2` with protection back on, exactly 4 stateful replacements, applied by the human in their own terminal with `stateful_deletions_approved: 4`.
- **HEAD** is 60c921a plus uncommitted docs/agent-runs and diagnostics evidence (the human commits those). The deployment is deploy 10 (103690d).

## Tasks
1. **Establish the deployed loadParallelism.** Find where `neptune.loadParallelism` is set for the pipeline storage-loader task (repository, read-only) and report the effective value with file:line.
   - If it is HIGH or OVERSUBSCRIBE and the setting lives in infra/** (Terraform-rendered config or environment), lower it: MEDIUM for the larger class, unless you justify LOW from AWS docs.
   - If it lives outside infra/** (for example a core or storage default), do not edit it. Return the exact owner and change as BLOCKED-ON for that part, and finish the rest.
2. **Choose the writer class for generation 2.**
   - Requirements:
     - a memory-optimized class orderable for the cluster's engine version (1.4.8.1) and parameter group family in us-east-1;
     - suitable for bulk loading per the AWS Neptune docs (check the loader and instance-sizing guidance);
     - the cheapest that is credibly sufficient for these load sizes: about 195K vertices and about 250K edges selected; the largest vertex file has 139,941 rows.
   - Give the hourly price from the AWS Price List (or docs) next to db.t4g.medium at USD 0.093/h, and the expected monthly cost if left running.
   - State whether the parameter group, or any instance-class-dependent setting, needs a change.
3. **Plan A change (implement now):** set `neptune_deletion_protection = false` in infra/terraform/environments/course.tfvars, with a comment citing this work order and the README procedure.
   - Put the loadParallelism change here too if it is infra-owned and needs no replacement.
   - **Do not change the instance class in plan A:** modifying the generation-1 instance would cause a resize outage for an instance that plan B deletes.
   - The expected plan A: the cluster updated in place (deletion_protection true to false), plus any config or env updates, plus no task definition replacement if the image is unchanged; **0 stateful deletions or replacements**. State the expected plan exactly.
4. **Plan B specification (document; do not apply to course.tfvars yet):** give the exact course.tfvars lines that the human (or you, in a later work order) will set for plan B:
   - `neptune_cluster_generation = 2`;
   - `neptune_instance_class = "<chosen>"`;
   - protection back to true, or the line removed.

   Confirm that the instance class change does not add any stateful replacement beyond the documented 4 (the instance is already one of them), and whether plan B will flag a high-cost creation. Update the README procedure (step 2 and the cost and downtime notes) for the new class.
5. **After the load succeeds:** document whether and how to scale back to a smaller class after the 10K run (a later human decision, not now).

## Validation and limits
- terraform fmt -check, validate, and any tftest affected (add a tftest assertion if you add or validate a variable). bash -n and shellcheck if scripts change. Then `scripts/check.sh` once at the end, with its exact summary.
- Write only infra/** and scripts/**. No plan.sh, no apply, no AWS mutations (read-only aws-mcp and pricing or docs lookups are fine), no commit. Never print credentials, the client CIDR or the budget address.
- Return the common report contract with:
  - the effective loadParallelism and its source;
  - the class choice with price;
  - the exact plan A expectation;
  - the exact plan B tfvars lines;
  - `git diff HEAD -- infra scripts | sha256sum`.

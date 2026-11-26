# Phase 15 work order 95: infra-engineer, fix the experiment runner's EMR instance-group read (and audit every CLI call it makes)

Issued by the orchestrator on 2026-11-26 after agent-report-115.

## Defect
- scripts/run-experiment.sh:596 runs `sc_retry 3 10 sc_aws emr list-instance-groups --cluster-id "$cluster_id"`.
- The installed aws-cli/2.39.6 has no such operation. `aws emr help` lists list-instance-fleets and list-instances only, and the call fails client-side with "ParamValidation: Found invalid choice 'list-instance-groups'".
- Run c-p15-10k-05-r1 failed with exit 72 and never reached the CloudWatch export. Kinds A, B and C (pipeline-baseline, pipeline-burst, embedding-backlog) all pass this line.
- The source clusters are InstanceCollectionType INSTANCE_GROUP (for example j-07286721K1F509HIM3J5).

## Required
1. **Fix the instance-group read** so that A and B still get what derive.py uses for capacity: instance group IDs, types, requested and running counts, and instance types. Read experiments/tools/derive.py (emr_instance_groups and the capacity parsing) read-only to see which fields it needs.
   - Options are your call: an operation the installed CLI provides (`emr list-instances` with instance-group types, `emr describe-cluster`, which carries InstanceGroups for INSTANCE_GROUP clusters), a CLI version pin, or a combination.
   - Keep the file name and shape derive.py expects, or state exactly what changes so experiment-engineer can follow.
   - Decide per kind whether a failure is fatal (fail_run) or a recorded soft read (a collectionErrors entry). For C, EMR capacity is not essential, and the CloudWatch export must not be lost to an EMR read.
2. **Audit every AWS CLI operation** used by scripts/run-experiment.sh and scripts/lib/metrics.sh (and any lib they source) against `aws <service> help` of the installed CLI. Do it read-only and run nothing gated. Report a table of operation → present yes/no. Fix any other missing one the same way.
3. **Add or extend a scripts/tests case** that fails if the runner calls a CLI operation not in a recorded allowlist, or that covers the soft-read path. Your choice; say which and why.

## Constraints
- scripts/** only (plus tests).
- Do not touch experiments/** (experiment-engineer's) or the raw results of c-p15-10k-05-r1, which are immutable and kept as a failed run.
- Do not run scripts/run-experiment.sh.
- Run bash -n, shellcheck and scripts/check.sh, and report the exact RESULT line.
- No AWS mutation. Read-only aws-mcp is allowed if needed; never get_presigned_url.
- Never print secrets, the client CIDR or the budget address. Do not commit.
- Report `git diff HEAD -- scripts | sha256sum`.

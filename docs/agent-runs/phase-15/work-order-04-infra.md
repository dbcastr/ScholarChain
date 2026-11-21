# Phase 15 work order 04: infra-engineer, query-api request target 4

Human decision: decision-05-request-target.md. Design: agent-report-09.md; reviewed in review-report-05.md, which states the expected plan delta.

Change:
- `infra/terraform/environments/course.tfvars`: set `service_autoscaling_request_target = 4`, with a comment citing the Haiku quota of 10 per minute, experiment D (d-query-scaling) and decision-05.
- Update the prose that says the target is 10 (infra/terraform/README.md, the autoscaling.tf comments, scripts/README.md if relevant). Explain the normal-use effect: more than 4 queries per minute for 3 minutes adds a second task, maximum 2.
- Do not change the variable default (10) or any other value.

Verify, with exact output:
- terraform fmt -check and validate;
- the local-backend review plan. Its counts should match agent-report-07 apart from the target value (empty-state plan, so the target appears as a create attribute); report the target_value of aws_appautoscaling_policy.requests["query-api"] from the plan JSON;
- the scaling tftest and self-tests;
- checkov;
- a full `./scripts/check.sh`. It must pass all 12 gates on the final tree, which now also includes the modules/rag and experiments/** changes made since the last full run.
- State the expected delta against deploy 14 for the S3-backend plan, per review-report-05: one in-place update of the requests policy target 10 -> 4, plus the output change, in addition to the rest of C1'.

Constraints: write only infra/** and scripts/**. No apply, no deploy, no S3-backend plan. End with the common report contract.

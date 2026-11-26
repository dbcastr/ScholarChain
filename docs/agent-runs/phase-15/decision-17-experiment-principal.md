# Phase 15 decision 17: experiments run under the experiment-operator role; the human's broader role is a recorded fallback

Recorded by the orchestrator on 2026-11-26 from the human architect's words: "We should still keep the experiment role. I should be able to assume that role but if I'm having trouble I will just switch to the broader role."

## Context
- **r1:** experiment run c-p15-10k-05-r1 ran under the human's broader shell role, not the documented experiment-operator role (scripts/run-experiment.sh header "Principal"; infra/terraform/iam.tf experiment_operator; G1).
- **The permission gap:** review-report-32 finding 2 showed that the experiment-operator role lacks elasticmapreduce:ListBootstrapActions. The CLI's `emr describe-cluster` calls DescribeCluster, ListInstanceGroups and ListBootstrapActions, and fails if any of them fails. infra-engineer adds the grant in work order 99.

## Decision
1. **The default principal for every experiment run is the experiment-operator role,** assumed with MFA through the human's AWS CLI profile and exported as AWS_PROFILE in the session that runs Claude Code.
2. **Fallback:** if assuming the role fails, the human may switch to the broader role.
   - The run's report states which principal ran it, and the orchestrator records it in the agent report.
   - A fallback run is a recorded deviation, not a silent substitution.
3. **IAM grant before A/B:** the ListBootstrapActions grant from work order 99 must be planned, approved and deployed before A or B runs under the experiment-operator role.
   - **C** (EMR reads soft), **F** and **D** do not depend on the grant.
   - Under the operator role before the grant, C records soft EMR errors and keeps its CloudWatch export.

## Consequences
- **One extra plan and deploy before A.** The orchestrator proposes folding the Neptune scale-back (db.r8g.large → db.t4g.medium, generation 2, in place, applied in the Sunday 08:30-09:30 UTC maintenance window) into the same plan, so one deployment covers both. That is for the human to decide at plan time.
- r1's principal is recorded as the broader role (agent-report-115, review-report-32).

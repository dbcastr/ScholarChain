#!/usr/bin/env bash
# Offline self-test of the plan summary program (scripts/lib/plan-summary.jq, used by
# scripts/plan.sh) on a synthetic `terraform show -json` document. Owner: infra-engineer.
#
# Phase 15 repair 01 (review-report-01 finding 3): an S3-backend plan against the deploy 14 state
# updates query-worker from desired 0 to 1 and creates Application Auto Scaling targets; neither
# was flagged, because high_cost_creations lists creations only. high_cost_capacity_increases must
# now list both, and must not list a decrease, an unchanged count, or a target held at 0.
#
# No AWS call, no Terraform, no repository write.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp

prog="${SC_T_REPO}/scripts/lib/plan-summary.jq"
plan="${SC_T_TMP}/plan.json"
jq -n '{resource_changes: [
  {address: "aws_ecs_service.service[\"query-worker\"]", type: "aws_ecs_service",
   change: {actions: ["update"], before: {desired_count: 0}, after: {desired_count: 1}}},
  {address: "aws_ecs_service.service[\"jobs-api\"]", type: "aws_ecs_service",
   change: {actions: ["update"], before: {desired_count: 1}, after: {desired_count: 1}}},
  {address: "aws_ecs_service.service[\"explain-api\"]", type: "aws_ecs_service",
   change: {actions: ["update"], before: {desired_count: 2}, after: {desired_count: 1}}},
  {address: "aws_ecs_service.service[\"evidence-api\"]", type: "aws_ecs_service",
   change: {actions: ["create"], before: null, after: {desired_count: 1}}},
  {address: "aws_appautoscaling_target.service[\"query-api\"]", type: "aws_appautoscaling_target",
   change: {actions: ["create"], before: null, after: {min_capacity: 1, max_capacity: 2}}},
  {address: "aws_appautoscaling_target.service[\"graph-api\"]", type: "aws_appautoscaling_target",
   change: {actions: ["create"], before: null, after: {min_capacity: 0, max_capacity: 0}}},
  {address: "aws_appautoscaling_target.cycle2[\"graph-api\"]", type: "aws_appautoscaling_target",
   change: {actions: ["update"], before: {min_capacity: 0, max_capacity: 0}, after: {min_capacity: 1, max_capacity: 2}}},
  {address: "aws_neptune_cluster_instance.graph[0]", type: "aws_neptune_cluster_instance",
   change: {actions: ["create"], before: null, after: {}}},
  {address: "aws_iam_role.experiment_operator", type: "aws_iam_role",
   change: {actions: ["create"], before: null, after: {}}},
  {address: "aws_s3_bucket.raw", type: "aws_s3_bucket",
   change: {actions: ["no-op"], before: {}, after: {}}}
]}' >"$plan"

s="${SC_T_TMP}/summary.json"
if jq -f "$prog" "$plan" >"$s"; then
  sc_t_pass "the summary program runs"
else
  sc_t_fail "the summary program runs"
  sc_t_done "test-plan-summary"
  exit 1
fi

sc_t_eq "counts (no-op excluded)" "add=5 change=4 destroy=0 replace=0" \
  "$(jq -r '"add=\(.add) change=\(.change) destroy=\(.destroy) replace=\(.replace)"' "$s")"
sc_t_eq "an ECS desired-count increase on update is a capacity increase" \
  'aws_ecs_service.service["query-worker"] desired_count 0 1' \
  "$(jq -r '.high_cost_capacity_increases[] | select(.attribute == "desired_count") | "\(.address) \(.attribute) \(.before) \(.after)"' "$s")"
sc_t_eq "a new scalable target with max 2, and a 0/0 -> 1/2 update, are capacity increases (a 0/0 target is not)" \
  'aws_appautoscaling_target.cycle2["graph-api"] 0 2,aws_appautoscaling_target.service["query-api"] null 2' \
  "$(jq -r '[.high_cost_capacity_increases[] | select(.attribute == "max_capacity") | "\(.address) \(.before) \(.after)"] | sort | join(",")' "$s")"
sc_t_eq "unchanged and decreased counts are not listed; a created service stays a high-cost creation" "3" \
  "$(jq -r '.high_cost_capacity_increases | length' "$s")"
sc_t_eq "high-cost creations (unchanged rule)" \
  'aws_ecs_service.service["evidence-api"],aws_neptune_cluster_instance.graph[0]' \
  "$(jq -r '.high_cost_creations | sort | join(",")' "$s")"
sc_t_eq "IAM changes" "1" "$(jq -r '.iam_changes | length' "$s")"
sc_t_eq "stateful actions (the Neptune instance; the no-op bucket is excluded)" 'aws_neptune_cluster_instance.graph[0]' \
  "$(jq -r '[.stateful_actions[].address] | join(",")' "$s")"
sc_t_grep "plan.sh uses this program" '^sc_tf show -json "\$\{run_dir\}/plan\.tfplan" \| jq -f "\$\{SC_REPO_ROOT\}/scripts/lib/plan-summary\.jq"' \
  "${SC_T_REPO}/scripts/plan.sh"
sc_t_grep "plan.sh prints the capacity increases" '"high-cost capacity increases: ' "${SC_T_REPO}/scripts/plan.sh"

sc_t_done "test-plan-summary"

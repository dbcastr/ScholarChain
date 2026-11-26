#!/usr/bin/env bash
# Offline self-test of the plan summary program (scripts/lib/plan-summary.jq, used by
# scripts/plan.sh) on a synthetic `terraform show -json` document. Owner: infra-engineer.
#
# Phase 15 repair 01 (review-report-01 finding 3): an S3-backend plan against the deploy 14 state
# updates query-worker from desired 0 to 1 and creates Application Auto Scaling targets; neither
# was flagged, because high_cost_creations lists creations only. high_cost_capacity_increases must
# now list both, and must not list a decrease, an unchanged count, or a target held at 0.
#
# Phase 15 work order 76 (review-report-27 finding 1): an in-place instance_class change of a
# Neptune instance (db.t4g.medium -> db.r8g.large, about 3x the rate, a writer restart) was in no
# high-cost list. instance_class_changes must list it (and a scale-back), must not list an update
# that keeps the class, and the created instance must stay a high-cost creation only. Removing the
# instance_class_changes filter from the program makes the new cases fail.
#
# Phase 15 work order 79 (review-report-28 finding 1): the per-entry prints of plan.sh's "plan
# summary" step are tested, not only the headings. A source grep checks each entry print line, and
# plan.sh's jq print filter (read from plan.sh as text, never run as shell) is run with jq on the
# summary above and its entries are compared under their headings. Deleting the capacity-increase or
# the instance-class-change entry print, or dropping a field from it, fails two cases.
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
   change: {actions: ["create"], before: null, after: {instance_class: "db.r8g.large"}}},
  {address: "aws_neptune_cluster_instance.up[0]", type: "aws_neptune_cluster_instance",
   change: {actions: ["update"], before: {instance_class: "db.t4g.medium", promotion_tier: 0},
            after: {instance_class: "db.r8g.large", promotion_tier: 0}}},
  {address: "aws_neptune_cluster_instance.back[0]", type: "aws_neptune_cluster_instance",
   change: {actions: ["update"], before: {instance_class: "db.r8g.large"},
            after: {instance_class: "db.t4g.medium"}}},
  {address: "aws_neptune_cluster_instance.same[0]", type: "aws_neptune_cluster_instance",
   change: {actions: ["update"], before: {instance_class: "db.t4g.medium", tags: {a: "1"}},
            after: {instance_class: "db.t4g.medium", tags: {a: "2"}}}},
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

sc_t_eq "counts (no-op excluded)" "add=5 change=7 destroy=0 replace=0" \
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
sc_t_eq "stateful actions (the Neptune instances; the no-op bucket is excluded)" \
  'aws_neptune_cluster_instance.graph[0],aws_neptune_cluster_instance.up[0],aws_neptune_cluster_instance.back[0],aws_neptune_cluster_instance.same[0]' \
  "$(jq -r '[.stateful_actions[].address] | join(",")' "$s")"
sc_t_eq "an in-place Neptune class increase (t4g -> r8g) is an instance class change" \
  'aws_neptune_cluster_instance.up[0] instance_class db.t4g.medium db.r8g.large' \
  "$(jq -r '.instance_class_changes[]? | select(.address == "aws_neptune_cluster_instance.up[0]") | "\(.address) \(.attribute) \(.before) \(.after)"' "$s")"
sc_t_eq "instance class changes: the increase and the scale-back; not the update that keeps the class, not the created instance" \
  'aws_neptune_cluster_instance.back[0],aws_neptune_cluster_instance.up[0]' \
  "$(jq -r '[.instance_class_changes[]?.address] | sort | join(",")' "$s")"
sc_t_eq "an update that keeps the class is not listed (the list is present)" "0" \
  "$(jq -r 'if has("instance_class_changes") then [.instance_class_changes[] | select(.address == "aws_neptune_cluster_instance.same[0]")] | length else "missing" end' "$s")"
sc_t_eq "the created Neptune instance is still a high-cost creation and not a class change" "true false" \
  "$(jq -r '"\(.high_cost_creations | index("aws_neptune_cluster_instance.graph[0]") != null) \([.instance_class_changes[]?.address] | index("aws_neptune_cluster_instance.graph[0]") != null)"' "$s")"
sc_t_grep "plan.sh uses this program" '^sc_tf show -json "\$\{run_dir\}/plan\.tfplan" \| jq -f "\$\{SC_REPO_ROOT\}/scripts/lib/plan-summary\.jq"' \
  "${SC_T_REPO}/scripts/plan.sh"
sc_t_grep "plan.sh prints the capacity increases" '"high-cost capacity increases: ' "${SC_T_REPO}/scripts/plan.sh"
sc_t_grep "plan.sh prints the instance class changes" '"high-cost instance class changes \(in place; the writer restarts\): .*instance_class_changes' \
  "${SC_T_REPO}/scripts/plan.sh"

# Work order 79 (review-report-28 finding 1): the per-entry prints, not only the headings.
# Source check: plan.sh has the entry print of each list.
sc_t_grep "plan.sh has the capacity-increase entry print" \
  '^ *\(\.high_cost_capacity_increases\[\] \| "  - \\\(\.address\) \\\(\.attribute\) \\\(\.before // "none"\) -> \\\(\.after\)"\),$' \
  "${SC_T_REPO}/scripts/plan.sh"
sc_t_grep "plan.sh has the instance-class-change entry print" \
  '^ *\(\.instance_class_changes\[\] \| "  - \\\(\.address\) \\\(\.attribute\) \\\(\.before // "none"\) -> \\\(\.after // "none"\)"\)'"'"' "\$\{run_dir\}/summary\.json"$' \
  "${SC_T_REPO}/scripts/plan.sh"

# Output check: plan.sh's print filter is read (never sourced or executed as shell) from the
# "plan summary" step, from the line `jq -r '"add=...` to the line ending `' "${run_dir}/summary.json"`,
# and run with jq on this summary. The filter is a jq program only; it must hold no single quote,
# so the extracted text is exactly what plan.sh passes to jq. Deleting an entry print, or moving
# entries under another heading, fails a case below.
filter="${SC_T_TMP}/print-filter.jq"
awk '
  /^jq -r '"'"'"add=/ { on = 1; n++; sub(/^jq -r '"'"'/, "") }
  on && /'"'"' "[$][{]run_dir[}]\/summary\.json"$/ { sub(/'"'"' "[$][{]run_dir[}]\/summary\.json"$/, ""); print; on = 0; next }
  on { print }
  END { if (n != 1 || on) exit 1 }
' "${SC_T_REPO}/scripts/plan.sh" >"$filter" || : >"$filter"
printed="${SC_T_TMP}/printed.txt"
if [[ -s "$filter" ]] && ! grep -q "'" "$filter" && jq -r -f "$filter" "$s" >"$printed" 2>/dev/null; then
  sc_t_pass "plan.sh's print filter is found once and runs on the summary"
else
  sc_t_fail "plan.sh's print filter is found once and runs on the summary"
  : >"$printed"
fi

# section_entries <heading prefix>: the "  - " lines directly under the heading, sorted, joined by "|".
section_entries() {
  awk -v h="$1" '
    index($0, h) == 1 { on = 1; next }
    on && /^  - / { print; next }
    { on = 0 }
  ' "$printed" | LC_ALL=C sort | paste -sd '|' -
}
sc_t_grep "printed heading: 3 capacity increases" '^high-cost capacity increases: 3$' "$printed"
sc_t_eq "printed capacity-increase entries (before null prints as none)" \
  '  - aws_appautoscaling_target.cycle2["graph-api"] max_capacity 0 -> 2|  - aws_appautoscaling_target.service["query-api"] max_capacity none -> 2|  - aws_ecs_service.service["query-worker"] desired_count 0 -> 1' \
  "$(section_entries 'high-cost capacity increases: ')"
sc_t_grep "printed heading: 2 instance class changes" \
  '^high-cost instance class changes \(in place; the writer restarts\): 2$' "$printed"
sc_t_eq "printed instance-class-change entries (the increase and the scale-back)" \
  '  - aws_neptune_cluster_instance.back[0] instance_class db.r8g.large -> db.t4g.medium|  - aws_neptune_cluster_instance.up[0] instance_class db.t4g.medium -> db.r8g.large' \
  "$(section_entries 'high-cost instance class changes (in place; the writer restarts): ')"
sc_t_eq "printed high-cost creation entries (unchanged print)" \
  '  - aws_ecs_service.service["evidence-api"]|  - aws_neptune_cluster_instance.graph[0]' \
  "$(section_entries 'high-cost creations: ')"

sc_t_done "test-plan-summary"

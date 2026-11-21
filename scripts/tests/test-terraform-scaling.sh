#!/usr/bin/env bash
# Terraform checks of ECS autoscaling, the API latency alarms and the experiment-operator role
# (Phase 15 work order 02: G2 autoscaling.tf and compute.tf aws_ecs_service.scaled, G4
# observability.tf api_latency_p95, G1 iam.tf experiment_operator; repaired in Phase 15 repair 01).
# Owner: infra-engineer.
#
#   T1 static: aws_ecs_service.scaled ignores desired_count and aws_ecs_service.service does not;
#      both moved blocks (query-api, graph-api into .scaled) exist, so the deployed services are
#      not replaced; every scaled service has a scalable target (local.scaled_target_bounds);
#      deploy.sh waits for a desired count above 0 before services-stable (reviewer risk R-b);
#      the static policy guard (policy_guard; Phase 15 repair 02, review-report-02 finding M1):
#      the root module declares exactly the aws_appautoscaling_policy resources cpu and requests
#      (both asserted TargetTrackingScaling with scale-in enabled by the tftest), no module call
#      and no *.tf.json file, so no other policy (for example a StepScaling scale-in, which target
#      tracking cannot veto) can exist. A terraform test cannot enumerate every resource of a
#      type, which is why this rule is static and not a tftest assertion.
#   T2 rules: infra/terraform/tests/scaling_alarms_experiment.tftest.hcl, a plan with a MOCKED AWS
#      provider (no credentials, no AWS call, no state), passes with environments/course.tfvars.
#   T3 mutations, each in a private copy; on each copy the static policy guard and the tftest both
#      run, and the test must then fail (either one failing, with the expected message):
#      a. the request policy's scale-in disabled again (review-report-01 finding 1: the CPU policy
#         would then scale in alone during I/O-bound load and the service would flap);
#      b. the request metric without FILL (missing datapoints would block every scale-in);
#      c. the request policy reads another service's target group (finding 6);
#      d. graph-api's target gets [min, max] at count 0 (it would start before Neptune has a graph);
#      e. the experiment-operator role gains a write action (s3:PutObject);
#      f. the experiment-operator role uses another trust document (ECS tasks) than the MFA deployer trust;
#      g. an extra StepScaling policy (scale-in by -1) on query-api (finding M1): the tftest alone
#         still passes, the static policy guard must fail.
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials). Terraform runs in a private
# copy (lib/terraform-copy.sh: allowlisted files only, no state, plan or backend file, a private
# TF_DATA_DIR). Network: none, except the pinned provider when no cache holds it. This test
# creates and writes no repository path.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp

R="$SC_T_REPO"
TF_ROOT="${R}/infra/terraform"
TEST_FILE="tests/scaling_alarms_experiment.tftest.hcl"
EXPECTED_RUNS=6
# shellcheck source=scripts/tests/lib/terraform-copy.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/terraform-copy.sh"
sc_tf_select_cache

# block <start-regex> <file>: the lines from the first match up to the first line that is "}".
block() { awk -v s="$1" '$0 ~ s { on = 1 } on { print } on && /^}$/ { exit }' "$2"; }

# policy_guard <terraform root directory>: the static "only target-tracking policies" rule (T1).
# Terraform loads every *.tf and *.tf.json file of the root directory (not subdirectories), so the
# rule reads every *.tf file there, accepts quoted or bare block labels and leading blanks, and
# refuses any *.tf.json file and any module call (either could declare a policy it does not read).
# A commented-out declaration (`#` or `//`) is not counted; one inside a /* */ comment is (fails
# closed). Prints one line; returns 1 with a "scaling no-flap: only target-tracking policies"
# message when the rule is broken.
policy_guard() {
  local dir="$1" names mods json
  names="$(sed -nE 's/^[[:space:]]*resource[[:space:]]+"?aws_appautoscaling_policy"?[[:space:]]+"?([A-Za-z0-9_-]+)"?.*/\1/p' \
    "$dir"/*.tf | LC_ALL=C sort | paste -sd' ' -)"
  mods="$(grep -lE '^[[:space:]]*module[[:space:]]+"?[A-Za-z0-9_-]+"?[[:space:]]*[{]' "$dir"/*.tf | xargs -r -n1 basename | paste -sd' ' - || true)"
  json="$(find "$dir" -maxdepth 1 -name '*.tf.json' -printf '%f\n' | LC_ALL=C sort | paste -sd' ' -)"
  if [[ "$names" == "cpu requests" && -z "$mods" && -z "$json" ]]; then
    echo "static policy guard: OK (aws_appautoscaling_policy: ${names}; no module call; no *.tf.json)"
    return 0
  fi
  echo "scaling no-flap: only target-tracking policies: the root module must declare exactly the aws_appautoscaling_policy resources 'cpu requests' (found '${names}'), no module call (found '${mods}') and no *.tf.json file (found '${json}'); another policy, for example a StepScaling scale-in, is not vetoed by the target-tracking policies"
  return 1
}

echo "T1 static checks"
scaled="$(block '^resource "aws_ecs_service" "scaled" [{]' "${TF_ROOT}/compute.tf")"
fixed="$(block '^resource "aws_ecs_service" "service" [{]' "${TF_ROOT}/compute.tf")"
sc_t_grep "the scaled services ignore desired_count" '^[[:space:]]+ignore_changes[[:space:]]+=[[:space:]]+\[desired_count\]$' <(printf '%s\n' "$scaled")
sc_t_eq "the fixed-count services do not ignore desired_count" 0 "$(grep -c 'ignore_changes' <<<"$fixed" || true)"
for s in query-api graph-api; do
  sc_t_eq "moved block for ${s}" 1 "$(grep -A2 -Fx 'moved {' "${TF_ROOT}/compute.tf" |
    grep -cFx "  from = aws_ecs_service.service[\"${s}\"]" || true)"
done
target="$(block '^resource "aws_appautoscaling_target" "service" [{]' "${TF_ROOT}/autoscaling.tf")"
sc_t_grep "every scaled service has a scalable target (0/0 at count 0)" '^[[:space:]]+for_each[[:space:]]+=[[:space:]]+local\.scaled_target_bounds$' <(printf '%s\n' "$target")
deploy="${R}/scripts/deploy.sh"
# shellcheck disable=SC2016 # literal script text to find, not expansions
l_has="$(grep -n -F -m 1 'if ! sc_retry 30 10 service_has_tasks "$cluster" "$svc"; then' "$deploy" | cut -d: -f1 || true)"
# shellcheck disable=SC2016
l_stable="$(grep -n -F -m 1 'sc_aws ecs wait services-stable --cluster "$cluster" --services "$svc"' "$deploy" | cut -d: -f1 || true)"
if [[ -n "$l_has" && -n "$l_stable" ]] && ((l_has < l_stable)); then
  sc_t_pass "deploy.sh waits for a desired count above 0 before services-stable (lines ${l_has} < ${l_stable})"
else
  sc_t_fail "deploy.sh waits for a desired count above 0 before services-stable (lines ${l_has:-?} ${l_stable:-?})"
fi
if pg="$(policy_guard "$TF_ROOT" 2>&1)"; then
  sc_t_pass "only target-tracking policies in the root module: ${pg}"
else
  sc_t_fail "only target-tracking policies in the root module: ${pg}"
fi

echo "T2 scaling, latency and experiment-role rules (terraform test, mocked AWS provider)"
copy="$(infra_copy good)"
sc_t_grep "the allowlist includes the scaling test" '^infra/terraform/tests/scaling_alarms_experiment\.tftest\.hcl$' <(infra_files)
log="${SC_T_TMP}/test-good.log"
rc=0
tf_test "$copy" "$log" "$TEST_FILE" course.tfvars || rc=$?
if [[ "$rc" -eq 0 ]] && grep -Eq "^Success! ${EXPECTED_RUNS} passed, 0 failed\.$" "$log"; then
  sc_t_pass "scaling_alarms_experiment.tftest.hcl passes with course.tfvars: $(grep -E '^Success!' "$log")"
else
  sc_t_fail "scaling_alarms_experiment.tftest.hcl with course.tfvars (exit ${rc})"
  cat "$log"
fi

# mutate <name> <file relative to the copy's terraform/> <awk program> <check regex> <expected message>
mutate() {
  local name="$1" rel="$2" prog="$3" check="$4" msg="$5" c f l r=0 g=0
  c="$(infra_copy "$name")"
  f="${c}/terraform/${rel}"
  awk "$prog" "$f" >"${f}.new"
  mv -- "${f}.new" "$f"
  if ! grep -Eq "$check" "$f"; then
    sc_t_fail "mutation ${name} not applied (the source changed; update this test)"
    return
  fi
  l="${SC_T_TMP}/test-${name}.log"
  policy_guard "${c}/terraform" >"${l}.guard" 2>&1 || g=$?
  tf_test "$c" "$l" "$TEST_FILE" course.tfvars || r=$?
  cat "${l}.guard" >>"$l"
  if [[ "$r" -ne 99 ]] && ((g != 0 || r != 0)) && grep -Fq "$msg" "$l"; then
    sc_t_pass "mutation ${name} fails the test (static policy guard exit ${g}, terraform test exit ${r})"
  else
    sc_t_fail "mutation ${name} did not fail the test as expected (static policy guard exit ${g}, terraform test exit ${r})"
    cat "$l"
  fi
}

echo "T3 mutations"
# a. Only the request policy's line changes; the check regex sees it inside that resource.
mutate request-scale-in-off autoscaling.tf \
  '/^resource "aws_appautoscaling_policy" "requests"/ { on = 1 } on && /disable_scale_in[[:space:]]+= false/ { sub(/false/, "true"); on = 0 } { print }' \
  '^    disable_scale_in   = true$' "scaling no-flap:"
# shellcheck disable=SC2016 # awk and Terraform text, not shell expansions
mutate no-fill autoscaling.tf \
  '{ sub(/expression  = "FILL\(\$\{local\.request_metric_id\}, 0\)"/, "expression  = \"${local.request_metric_id} * 1\"") } { print }' \
  'expression  = "\$\{local\.request_metric_id\} \* 1"' "scaling policies: the request policy"
mutate other-target-group autoscaling.tf \
  '{ sub(/value = aws_lb_target_group\.api\[each\.key\]\.arn_suffix/, "value = aws_lb_target_group.api[\"jobs-api\"].arn_suffix") } { print }' \
  'value = aws_lb_target_group\.api\["jobs-api"\]\.arn_suffix' "scaling policies: the request policy"
mutate zero-not-held autoscaling.tf \
  '/^      var\.enable_ingress && lookup\(var\.service_desired_counts, s, 0\) > 0$/ { print "      var.enable_ingress"; next } { print }' \
  '^      var\.enable_ingress$' "scaling switch: graph-api at 0"
mutate write-action iam.tf \
  '/sid       = "ReadQueueDepth"/ { print; getline; sub(/\["sqs:GetQueueAttributes"\]/, "[\"sqs:GetQueueAttributes\", \"s3:PutObject\"]") } { print }' \
  '"sqs:GetQueueAttributes", "s3:PutObject"' "experiment actions:"
mutate other-trust iam.tf \
  '/^resource "aws_iam_role" "experiment_operator"/ { on = 1 } on && /assume_role_policy/ { sub(/deployer_trust/, "ecs_tasks_trust"); on = 0 } { print }' \
  'assume_role_policy   = data\.aws_iam_policy_document\.ecs_tasks_trust\.json' "experiment scope: the experiment-operator role"
# g. Review-report-02 finding M1: an extra StepScaling policy on query-api (a scale-in by one task
# whenever its alarm fires), appended to autoscaling.tf. It is valid Terraform that plans in every
# run (for_each limited to an autoscaled query-api), so only the static policy guard can catch it.
snip="${SC_T_TMP}/step-scaling.tf.snippet"
cat >"$snip" <<'EOF'

resource "aws_appautoscaling_policy" "step_in" {
  for_each = { for k, v in local.autoscaled : k => v if k == "query-api" }

  name               = "${local.prefix}-${each.key}-step-in"
  policy_type        = "StepScaling"
  service_namespace  = aws_appautoscaling_target.service[each.key].service_namespace
  scalable_dimension = aws_appautoscaling_target.service[each.key].scalable_dimension
  resource_id        = aws_appautoscaling_target.service[each.key].resource_id

  step_scaling_policy_configuration {
    adjustment_type         = "ChangeInCapacity"
    cooldown                = 60
    metric_aggregation_type = "Average"

    step_adjustment {
      metric_interval_upper_bound = 0
      scaling_adjustment          = -1
    }
  }
}
EOF
mutate step-scaling-policy autoscaling.tf \
  "{ print } END { while ((getline line < \"${snip}\") > 0) print line }" \
  '^  policy_type        = "StepScaling"$' "scaling no-flap: only target-tracking policies"

sc_t_done "test-terraform-scaling"

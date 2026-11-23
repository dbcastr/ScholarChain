#!/usr/bin/env bash
# Terraform check of the CloudWatch dashboard body (Phase 15 work order 19; observability.tf
# aws_cloudwatch_dashboard.main). Owner: infra-engineer.
#
# Deploy 1 of Phase 15 ended APPLY_FAILED: PutDashboard refused the body ("Should be array" at
# /widgets/11/properties/metrics/0..27) because the autoscaled-services widget wrapped its rows in
# flatten(), which removes every nesting level. validate and plan cannot see this (the body is a
# string to the provider), so this test checks the rendered body.
#
#   T1 rules: infra/terraform/tests/dashboard_body.tftest.hcl, a plan with a MOCKED AWS provider
#      (no credentials, no AWS call, no state), passes with environments/course.tfvars.
#   T2 mutations, each in a private copy; the tftest must then fail with the expected message:
#      a. flatten() restored on the autoscaled-services rows (the deploy 1 defect);
#      b. two Metrics Insights queries in the LLM usage widget (at most one per metrics array);
#      c. the autoscaled-services widget moved onto the API latency widget (overlap);
#      d. a rendering object with yAxis "middle" (only left or right);
#      e. a widget period of 90 s (a multiple of 60 is required).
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

TEST_FILE="tests/dashboard_body.tftest.hcl"
EXPECTED_RUNS=1
# shellcheck source=scripts/tests/lib/terraform-copy.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/terraform-copy.sh"
sc_tf_select_cache

echo "T1 dashboard body rules (terraform test, mocked AWS provider)"
copy="$(infra_copy good)"
sc_t_grep "the allowlist includes the dashboard test" '^infra/terraform/tests/dashboard_body\.tftest\.hcl$' <(infra_files)
log="${SC_T_TMP}/test-good.log"
rc=0
tf_test "$copy" "$log" "$TEST_FILE" course.tfvars || rc=$?
if [[ "$rc" -eq 0 ]] && grep -Eq "^Success! ${EXPECTED_RUNS} passed, 0 failed\.$" "$log"; then
  sc_t_pass "dashboard_body.tftest.hcl passes with course.tfvars: $(grep -E '^Success!' "$log")"
else
  sc_t_fail "dashboard_body.tftest.hcl with course.tfvars (exit ${rc})"
  cat "$log"
fi

# mutate <name> <file relative to the copy's terraform/> <awk program> <check regex> <expected message>
mutate() {
  local name="$1" rel="$2" prog="$3" check="$4" msg="$5" c f l r=0
  c="$(infra_copy "$name")"
  f="${c}/terraform/${rel}"
  awk "$prog" "$f" >"${f}.new"
  mv -- "${f}.new" "$f"
  if ! grep -Eq "$check" "$f"; then
    sc_t_fail "mutation ${name} not applied (the source changed; update this test)"
    return
  fi
  l="${SC_T_TMP}/test-${name}.log"
  tf_test "$c" "$l" "$TEST_FILE" course.tfvars || r=$?
  if [[ "$r" -ne 0 && "$r" -ne 99 ]] && grep -Fq "$msg" "$l"; then
    sc_t_pass "mutation ${name} fails the test (terraform test exit ${r})"
  else
    sc_t_fail "mutation ${name} did not fail the test as expected (terraform test exit ${r})"
    cat "$l"
  fi
}

echo "T2 mutations"
# a. The deploy 1 defect: the per-service row lists flattened completely again.
mutate flatten-restored observability.tf \
  '/^          metrics = concat\(\[\], \[$/ { print "          metrics = flatten(["; next } /^          \]\.\.\.\)$/ { print "          ])"; next } { print }' \
  '^          metrics = flatten\(\[$' "dashboard metrics:"
# b. Two Metrics Insights queries in one metrics array.
mutate two-insights-queries observability.tf \
  '/id = "tin"|id = "tout"/ { sub(/SEARCH\([^)]*\)/, "SELECT SUM(InputTokenCount) FROM SCHEMA(Bedrock, ModelId) GROUP BY ModelId") } { print }' \
  'SELECT SUM\(InputTokenCount\).*id = "tout"' "dashboard insights:"
# c. The autoscaled-services widget overlaps the API latency widget (x 0-11, y 33-38).
mutate overlap observability.tf \
  '/type = "metric", x = 12, y = 33, width = 12, height = 6/ { sub(/x = 12, y = 33/, "x = 6, y = 33") } { print }' \
  'type = "metric", x = 6, y = 33, width = 12, height = 6' "dashboard layout:"
# d. A rendering-properties object with an undocumented yAxis value.
mutate yaxis-middle observability.tf \
  '/id = "lat"/ { sub(/yAxis = "right"/, "yAxis = \"middle\"") } { print }' \
  'id = "lat".*yAxis = "middle"' "dashboard render:"
# e. A widget period that is not a multiple of 60.
mutate period-90 observability.tf \
  '/title = "Neptune"/ { sub(/period = 300/, "period = 90") } { print }' \
  'title = "Neptune".*period = 90,' "dashboard widgets:"

sc_t_done "test-terraform-dashboard"

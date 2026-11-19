#!/usr/bin/env bash
# Checks of the EMR release guard (Phase 14 repair 14; infra/terraform/workflow.tf
# local.emr_release_applications and the preconditions on aws_sfn_state_machine.pipeline and
# aws_emr_cluster.standing, tests/emr_release.tftest.hcl, tests/emr_release_guard.tftest.hcl).
# Owner: infra-engineer. Bounded pipeline run p14-sample-02 failed at CreateCluster: RunJobFlow
# refused Applications [Hadoop, Spark] on the application-specific release emr-spark-8.1.0
# ("Specified application: Hadoop is invalid."); validate, the review plans and checkov had passed.
# This test makes that class of error fail scripts/check.sh (gate G9) as well as `terraform plan`:
#
#   E1 coverage: every EMR applications assignment in infra/terraform/*.tf (the standing cluster's
#      `applications =` and the RunJobFlow `Applications =`) takes its names from
#      var.emr_applications, so the precondition judges what is really sent; a literal list in a
#      private copy is reported (the scan is mutation-checked); and the pipeline state machine's
#      definition is exactly jsonencode(local.pipeline_definition), the local the rules assert on.
#   E2 rules: tests/emr_release.tftest.hcl passes with environments/course.tfvars, and with
#      course.tfvars plus course-all-toggles.tfvars (standing cluster present).
#   E3 refusals: tests/emr_release_guard.tftest.hcl passes with course.tfvars: [Hadoop, Spark],
#      an unrecorded release label and a list without Spark are each refused.
#   E4 mutations, each in a private copy, each must fail tests/emr_release.tftest.hcl:
#      a. the default of var.emr_applications is put back to ["Hadoop", "Spark"] (the p14-sample-02
#         request): the plan fails on the state machine's "EMR release guard" precondition;
#      b. the VPC loses the for-use-with-amazon-emr-managed-policies tag: the VPC tag assertion
#         fails;
#      c. the mapred-site classification sets mapreduce.framework.name = local (Phase 14 repair
#         15): the CreateCluster mapred-site assertion fails;
#      d. the standing cluster's configurations_json keeps only spark-defaults (run with
#         course-all-toggles.tfvars, so the standing cluster exists): the standing-cluster
#         mapred-site assertion fails;
#      e. spark-defaults sets spark.driver.extraClassPath (Phase 14 repair 22: a classpath
#         classification replaces the EMR default that holds the S3A and AWS SDK v2 jars): the
#         CreateCluster classpath assertion fails.
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials, AWS config files /dev/null).
# Terraform runs in private copies of the allowlisted root-module paths with private TF_DATA_DIRs
# (lib/terraform-copy.sh: no state, saved plan or backend settings file is read or copied; network
# only for the pinned provider when no cache holds it). This test creates and writes no repository
# path.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
# shellcheck source=scripts/tests/lib/terraform-copy.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/terraform-copy.sh"
sc_tf_select_cache

RULES="tests/emr_release.tftest.hcl"
GUARD="tests/emr_release_guard.tftest.hcl"

# application_assignments <dir>: one line per EMR applications assignment in <dir>/*.tf, as
# <file>|<text> with leading whitespace removed.
application_assignments() {
  local f
  for f in "$1"/*.tf; do
    awk -v file="${f##*/}" '
      /^[[:space:]]+(applications|Applications)[[:space:]]*=/ {
        line = $0
        sub(/^[[:space:]]+/, "", line)
        printf "%s|%s\n", file, line
      }
    ' "$f"
  done
}

# application_violations <dir>: the assignments that do not take their names from var.emr_applications.
application_violations() {
  local file text
  while IFS='|' read -r file text; do
    case "$text" in
    "applications"*"= var.emr_applications") ;;
    "Applications"*"= [for a in var.emr_applications : { Name = a }]") ;;
    *) echo "LITERAL ${file}: ${text}" ;;
    esac
  done < <(application_assignments "$1")
}

echo "E1 coverage: every EMR applications assignment uses var.emr_applications"
a="$(application_assignments "$SC_TF_ROOT")"
sc_t_eq "the scan finds the two assignments (standing cluster, RunJobFlow)" "2" "$(printf '%s\n' "$a" | grep -c '|' || true)"
sc_t_grep "the scan sees the RunJobFlow Applications" '^workflow\.tf\|Applications ' <(printf '%s\n' "$a")
sc_t_grep "the scan sees the standing cluster applications" '^emr\.tf\|applications ' <(printf '%s\n' "$a")
v="$(application_violations "$SC_TF_ROOT")"
sc_t_eq "no assignment holds a literal application list" "" "$v"
[[ -z "$v" ]] || printf '%s\n' "$v"
mut="${SC_T_TMP}/coverage"
mkdir -p "$mut"
cp -- "$SC_TF_ROOT"/*.tf "$mut/"
sed -i 's|^  applications                      = var\.emr_applications$|  applications                      = ["Hadoop", "Spark"]|' "${mut}/emr.tf"
sc_t_grep "mutation: a literal standing-cluster list is reported" '^LITERAL emr\.tf: applications +=' <(application_violations "$mut")
# The rules assert on local.pipeline_definition (the rendered definition is unknown during a mocked
# plan), so the pipeline state machine must encode exactly that local.
sc_t_eq "the pipeline state machine's definition is jsonencode(local.pipeline_definition)" "1" \
  "$(awk '/^resource "aws_sfn_state_machine" "pipeline" [{]/ { inb = 1 } inb && /^}/ { inb = 0 } inb' "${SC_TF_ROOT}/workflow.tf" |
    grep -cE '^[[:space:]]+definition[[:space:]]*=[[:space:]]*jsonencode\(local\.pipeline_definition\)[[:space:]]*$' || true)"

# run_rules <label> <copy> <test file> <var files...>: the test file must pass.
run_rules() {
  local label="$1" copy="$2" file="$3" log rc=0
  shift 3
  local IFS=' ' # "$*" in the messages: the variable files separated by spaces
  log="${SC_T_TMP}/test-${label}.log"
  tf_test "$copy" "$log" "$file" "$@" || rc=$?
  if [[ "$rc" -eq 0 ]] && grep -Eq '^Success! [0-9]+ passed, 0 failed\.$' "$log"; then
    sc_t_pass "${file} passes with $*: $(grep -E '^Success!' "$log")"
  else
    sc_t_fail "${file} with $* (exit ${rc})"
    cat "$log"
  fi
}

echo "E2 EMR release rules (terraform test, mocked AWS provider)"
copy="$(infra_copy good)"
sc_t_eq "the private copy holds no state, plan or backend file" "" \
  "$(cd "${copy}/.." && find . -mindepth 1 | forbidden_paths)"
sc_t_grep "the allowlist includes the EMR release test" '^infra/terraform/tests/emr_release\.tftest\.hcl$' <(infra_files)
sc_t_grep "the allowlist includes the EMR release guard test" '^infra/terraform/tests/emr_release_guard\.tftest\.hcl$' <(infra_files)
run_rules rules-course "$copy" "$RULES" course.tfvars
run_rules rules-all-toggles "$copy" "$RULES" course.tfvars course-all-toggles.tfvars

echo "E3 EMR release guard refusals"
run_rules guard-course "$copy" "$GUARD" course.tfvars

# expect_rules_failure <label> <copy> <message fragment> [<var files...>]: tests/emr_release.tftest.hcl
# must fail (not an init error) with <message fragment> in its output; the variable files default
# to course.tfvars.
expect_rules_failure() {
  local label="$1" copy="$2" frag="$3" log rc=0
  shift 3
  local -a vf=("$@")
  [[ ${#vf[@]} -gt 0 ]] || vf=(course.tfvars)
  log="${SC_T_TMP}/test-mutated-${label}.log"
  tf_test "$copy" "$log" "$RULES" "${vf[@]}" || rc=$?
  if [[ "$rc" -ne 0 && "$rc" -ne 99 ]] && tr '\n' ' ' <"$log" | tr -s ' ' | grep -Fq -- "$frag"; then
    sc_t_pass "mutation ${label}: the test fails on \"${frag}\" (exit ${rc})"
  else
    sc_t_fail "mutation ${label}: the test did not fail on \"${frag}\" as expected (exit ${rc})"
    cat "$log"
  fi
}

echo "E4 mutations"
copy="$(infra_copy mutated-a)"
vars_tf="${copy}/terraform/variables.tf"
sed -i 's|^  default     = \["Spark"\]$|  default     = ["Hadoop", "Spark"]|' "$vars_tf"
if grep -Fxq '  default     = ["Hadoop", "Spark"]' "$vars_tf"; then
  sc_t_pass "mutation a applied: var.emr_applications defaults to [Hadoop, Spark]"
  expect_rules_failure a "$copy" "EMR release guard: release label emr-spark-8.1.0 is recorded; applications not selectable on it: [\"Hadoop\"]"
else
  sc_t_fail "mutation a not applied (the emr_applications default in variables.tf changed; update this test)"
fi

copy="$(infra_copy mutated-b)"
net_tf="${copy}/terraform/network.tf"
# shellcheck disable=SC2016 # ${local.prefix} is Terraform interpolation text, not a shell expansion
sed -i 's|^  tags = merge(local\.emr_tag, { Name = "\${local\.prefix}-vpc" })$|  tags = { Name = "${local.prefix}-vpc" }|' "$net_tf"
# shellcheck disable=SC2016 # Terraform interpolation text, as above
if grep -Fxq '  tags = { Name = "${local.prefix}-vpc" }' "$net_tf"; then
  sc_t_pass "mutation b applied: the VPC loses the managed-policy tag"
  expect_rules_failure b "$copy" "emr tags: the VPC lacks for-use-with-amazon-emr-managed-policies = true"
else
  sc_t_fail "mutation b not applied (the aws_vpc.main tags line in network.tf changed; update this test)"
fi

copy="$(infra_copy mutated-c)"
wf_tf="${copy}/terraform/workflow.tf"
sed -i 's|^        "mapreduce\.framework\.name" = "yarn"$|        "mapreduce.framework.name" = "local"|' "$wf_tf"
if grep -Fxq '        "mapreduce.framework.name" = "local"' "$wf_tf"; then
  sc_t_pass "mutation c applied: mapred-site sets mapreduce.framework.name = local"
  expect_rules_failure c "$copy" "emr mapreduce: the CreateCluster Configurations lack mapred-site mapreduce.framework.name = yarn"
else
  sc_t_fail "mutation c not applied (the mapred-site property in workflow.tf changed; update this test)"
fi

copy="$(infra_copy mutated-d)"
emr_tf="${copy}/terraform/emr.tf"
sed -i 's|^  configurations_json               = jsonencode(local\.emr_configurations)$|  configurations_json               = jsonencode([local.emr_configurations[0]])|' "$emr_tf"
if grep -Fxq '  configurations_json               = jsonencode([local.emr_configurations[0]])' "$emr_tf"; then
  sc_t_pass "mutation d applied: the standing cluster drops the mapred-site classification"
  expect_rules_failure d "$copy" "emr mapreduce: the standing cluster lacks mapred-site mapreduce.framework.name = yarn" \
    course.tfvars course-all-toggles.tfvars
else
  sc_t_fail "mutation d not applied (the standing cluster's configurations_json line in emr.tf changed; update this test)"
fi

copy="$(infra_copy mutated-e)"
wf_tf="${copy}/terraform/workflow.tf"
sed -i 's|^        "spark\.dynamicAllocation\.enabled"      = "true"$|&\n        "spark.driver.extraClassPath"          = "/opt/x/*"|' "$wf_tf"
if grep -Fxq '        "spark.driver.extraClassPath"          = "/opt/x/*"' "$wf_tf"; then
  sc_t_pass "mutation e applied: spark-defaults sets spark.driver.extraClassPath"
  expect_rules_failure e "$copy" "emr classpath: a CreateCluster classification sets a classpath property"
else
  sc_t_fail "mutation e not applied (the spark-defaults properties in workflow.tf changed; update this test)"
fi

sc_t_done "test-terraform-emr-release"

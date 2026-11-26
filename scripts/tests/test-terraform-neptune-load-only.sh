#!/usr/bin/env bash
# Terraform checks of the Neptune load-only mode and the graph-reset variables (Phase 15 work
# order 66; workflow.tf local.neptune_load_only_states, iam.tf ReadNeptuneGraphLockForLoadOnly,
# neptune.tf, variables.tf neptune_cluster_generation and neptune_deletion_protection, outputs.tf
# neptune_load_only; work order 74: variables.tf neptune_instance_class). Owner: infra-engineer.
#
#   T1 rules: infra/terraform/tests/neptune_load_only.tftest.hcl, a plan with a MOCKED AWS provider
#      (no credentials, no AWS call, no state), passes with environments/course.tfvars (9 runs: the
#      load-only states, Neptune off, generation 2, protection lifted, two refused generations, and
#      since work order 74 plan B's class, the scale-back class and a refused class).
#   T2 static: the NeptuneLoadOnly state takes its network and launch settings from
#      merge(local.ecs_run_common, ...) and its task definition, container and command from
#      local.run_task.NeptuneLoad, as the pipeline's NeptuneLoad does (the mocked plan cannot compare
#      the subnet and security group IDs); the default plan keeps the deployed identifier
#      (generation 1 is "<prefix>-graph") and the protection (local.protect &&
#      var.neptune_deletion_protection, default true); neptune_instance_class defaults to
#      db.t4g.medium and the instance takes its class from it (work order 74).
#   T3 mutations, each in a private copy; the tftest must then fail with the expected message:
#      a. the lock check is skipped (NeptuneLoadOnlyReadLock goes straight to the run directory);
#      b. the lock check accepts any run-* holder instead of exactly graphRunId;
#      c. the run directory state leads to CreateCluster (an EMR spend in the load-only mode);
#      d. the pipeline rule no longer requires the input to have no mode;
#      e. exit 6 is recorded as LOAD_COMPLETED;
#      f. the load-only task runs the metrics-load command instead of neptune-load;
#      g. the state machine's lock read may also write (dynamodb:PutItem);
#      h. generation 1 gets a suffixed identifier (the default plan would replace the cluster);
#      i. the writer ignores neptune_instance_class (plan B would recreate it on db.t4g.medium).
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials). Terraform runs in private copies
# (lib/terraform-copy.sh: allowlisted files only, no state, plan or backend file, a private
# TF_DATA_DIR). Network: none, except the pinned provider when no cache holds it. This test creates
# and writes no repository path.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp

TEST_FILE="tests/neptune_load_only.tftest.hcl"
EXPECTED_RUNS=9
# shellcheck source=scripts/tests/lib/terraform-copy.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/terraform-copy.sh"
sc_tf_select_cache

echo "T1 load-only and graph-reset rules (terraform test, mocked AWS provider)"
copy="$(infra_copy good)"
sc_t_grep "the allowlist includes the load-only test" '^infra/terraform/tests/neptune_load_only\.tftest\.hcl$' <(infra_files)
log="${SC_T_TMP}/test-good.log"
rc=0
tf_test "$copy" "$log" "$TEST_FILE" course.tfvars || rc=$?
if [[ "$rc" -eq 0 ]] && grep -Eq "^Success! ${EXPECTED_RUNS} passed, 0 failed\.$" "$log"; then
  sc_t_pass "neptune_load_only.tftest.hcl passes with course.tfvars: $(grep -E '^Success!' "$log")"
else
  sc_t_fail "neptune_load_only.tftest.hcl with course.tfvars (exit ${rc})"
  cat "$log"
fi

echo "T2 static checks"
wf="${SC_TF_ROOT}/workflow.tf"
# block <first line regex> <last line regex>: the lines of workflow.tf from the first match of the
# first regex to the next match of the second.
block() { awk -v a="$1" -v b="$2" '$0 ~ a { on = 1 } on { print } on && $0 ~ b { exit }' "$wf"; }
nlo="$(block '^    NeptuneLoadOnly = [{]$' '^      Next = "NeptuneLoadOnlyExit"$')"
loader="$(block '^  loader_states = [{]$' '^      Next       = "[$][{]name[}]Exit"$')"
sc_t_grep "NeptuneLoadOnly takes the shared RunTask settings" '^      Parameters = merge\(local\.ecs_run_common, \{$' <(printf '%s\n' "$nlo")
sc_t_grep "the pipeline's loader states take the same shared settings" '^      Parameters = merge\(local\.ecs_run_common, \{$' <(printf '%s\n' "$loader")
sc_t_grep "NeptuneLoadOnly's task definition is NeptuneLoad's" 'TaskDefinition = aws_ecs_task_definition\.pipeline\[local\.run_task\.NeptuneLoad\.task\]\.arn' <(printf '%s\n' "$nlo")
# shellcheck disable=SC2016 # literal HCL
sc_t_grep "NeptuneLoadOnly's command is NeptuneLoad's" 'Name = local\.run_task\.NeptuneLoad\.task, "Command\.\$" = "States\.Array\(\$\{local\.run_task\.NeptuneLoad\.cmd\}\)"' <(printf '%s\n' "$nlo")
sc_t_grep "NeptuneLoad is the pipeline's neptune-load command" '^    NeptuneLoad       = \{ task = "storage-loader", cmd = local\.cmd_neptune, bound = local\.task_bound\.neptune, next = "PipelineSucceeded" \}$' "$wf"
# shellcheck disable=SC2016 # literal HCL
sc_t_grep "generation 1 keeps the deployed identifier" '^  neptune_cluster_identifier += var\.neptune_cluster_generation == 1 \? "\$\{local\.prefix\}-graph" : ' "${SC_TF_ROOT}/locals.tf"
sc_t_grep "the cluster's protection is local.protect && var.neptune_deletion_protection" '^  deletion_protection += local\.protect && var\.neptune_deletion_protection$' "${SC_TF_ROOT}/neptune.tf"
sc_t_grep "neptune_deletion_protection defaults to true" '^  default     = true$' <(awk '/^variable "neptune_deletion_protection"/ { on = 1 } on { print } on && /^}/ { exit }' "${SC_TF_ROOT}/variables.tf")
sc_t_grep "neptune_cluster_generation defaults to 1" '^  default     = 1$' <(awk '/^variable "neptune_cluster_generation"/ { on = 1 } on { print } on && /^}/ { exit }' "${SC_TF_ROOT}/variables.tf")
sc_t_grep "neptune_instance_class defaults to db.t4g.medium" '^  default     = "db\.t4g\.medium"$' <(awk '/^variable "neptune_instance_class"/ { on = 1 } on { print } on && /^}/ { exit }' "${SC_TF_ROOT}/variables.tf")
sc_t_grep "the instance takes its class from neptune_instance_class" '^  instance_class += var\.neptune_serverless \? "db\.serverless" : var\.neptune_instance_class$' "${SC_TF_ROOT}/neptune.tf"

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

echo "T3 mutations"
# a. The inverse lock gate is skipped.
mutate lock-skipped workflow.tf \
  '/^      Next       = "NeptuneLoadOnlyLockHeldByRun"$/ { print "      Next       = \"NeptuneLoadOnlyRunDirectory\""; next } { print }' \
  '^      Next       = "NeptuneLoadOnlyRunDirectory"$' "load-only lock:"
# b. Any run-* holder is accepted.
mutate lock-any-holder workflow.tf \
  '/StringEqualsPath = "\$\.graphRunId"/ { sub(/StringEqualsPath = "\$\.graphRunId"/, "StringMatches = \"run-*\"") } { print }' \
  'Item\.runId\.S", StringMatches = "run-\*"' "load-only lock:"
# c. The load-only path reaches the EMR stages.
mutate reaches-emr workflow.tf \
  '/^      Next       = "NeptuneLoadOnly"$/ { print "      Next       = \"CreateCluster\""; next } { print }' \
  '^      Next       = "CreateCluster"$' "load-only isolation:"
# d. A pipeline input may carry a mode again.
mutate pipeline-mode-allowed workflow.tf \
  '/^        \{ Variable = "\$\.mode", IsPresent = false \},$/ { print "        { Variable = \"$.neptuneLoad\", IsPresent = true },"; next } { print }' \
  '^        \{ Variable = "\$\.neptuneLoad", IsPresent = true \},$' "load-only input:"
# e. Exit 6 recorded as a completed load.
mutate exit6-completed workflow.tf \
  '/exit_rules\.task\.code6, \{ Next = "NeptuneLoadOnlyErrorsRequested" \}/ { sub(/NeptuneLoadOnlyErrorsRequested/, "NeptuneLoadOnlyLoadCompleted") } { print }' \
  'exit_rules\.task\.code6, \{ Next = "NeptuneLoadOnlyLoadCompleted" \}' "load-only outcome:"
# f. Another loader command in the load-only task.
mutate other-command workflow.tf \
  '/"Command\.\$" = "States\.Array\(\$\{local\.run_task\.NeptuneLoad\.cmd\}\)"/ { sub(/run_task\.NeptuneLoad\.cmd/, "run_task.MetricsLoad.cmd") } { print }' \
  'run_task\.MetricsLoad\.cmd' "load-only command:"
# g. The state machine's lock read may also write.
mutate lock-write iam.tf \
  '/sid       = "ReadNeptuneGraphLockForLoadOnly"/ { f = 1 } f && /actions/ { sub(/\["dynamodb:GetItem"\]/, "[\"dynamodb:GetItem\", \"dynamodb:PutItem\"]"); f = 0 } { print }' \
  '"dynamodb:GetItem", "dynamodb:PutItem"' "load-only iam:"
# h. The default generation no longer keeps the deployed identifier.
mutate default-replaces locals.tf \
  '/^  neptune_cluster_identifier +=/ { sub(/neptune_cluster_generation == 1 \?/, "neptune_cluster_generation == 0 ?") } { print }' \
  'neptune_cluster_generation == 0 \?' "graph-reset default:"
# i. The writer ignores the class variable.
mutate class-ignored neptune.tf \
  '/^  instance_class += var\.neptune_serverless/ { sub(/var\.neptune_instance_class$/, "\"db.t4g.medium\"") } { print }' \
  'instance_class += var\.neptune_serverless \? "db\.serverless" : "db\.t4g\.medium"$' "graph-reset class:"

sc_t_done "test-terraform-neptune-load-only"

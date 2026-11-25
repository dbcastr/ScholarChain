#!/usr/bin/env bash
# Offline consistency checks between the scripts and the documentation claims about them. Owner:
# infra-engineer. Never executes a gated operational script. Mostly reads files (grep, awk, sed),
# with these exceptions, all under sc_t_isolate (stub aws and curl, no AWS credentials):
#   - it extracts check.sh's override-unset loop (the lines from `for v in SC_T_...; do` to the
#     first line that is exactly `done`) and runs it with `eval` in a subshell, after checking that
#     the extracted block is exactly six lines: that first line, then the expected loop body, then
#     `done`; on any mismatch (for example a `done  # comment` or an indented `done`, which would
#     make the extraction run on into the rest of check.sh) it fails without eval
#     (review-report-05 finding 1 and RISKS);
#   - in that subshell it runs `env` to count the overrides a child process would inherit;
#   - it calls the harness functions sc_t_refuse_overrides and sc_t_lib_override in subshells.
#
#   - check.sh: the header names the one repository path gate G11 creates (the provider plugin
#     cache, Phase 13 review F6), the code's default is that path, and Git ignores it;
#   - the accepted readiness limitation (human decision 2026-11-11, Phase 13 repair 01) is stated
#     in the smoke-test header and scripts/README.md, and the Terraform health check it describes
#     is still /healthz;
#   - the optional approval-record key failure_trigger that the experiment runner reads (Phase 13
#     review F8) is documented in the runner header, scripts/README.md and the record template of
#     infra/terraform/README.md;
#   - the API hostname (Phase 14 work order 01): no Terraform file creates a hosted zone or a domain
#     registration, the zone is a data source, the manual certificate-ARN input is gone, the HTTPS
#     listener takes only the validated certificate, cleanup.sh makes no direct Route 53 or ACM
#     write call and keeps its documented dry-run grammar, and both READMEs describe the change;
#   - the read-only check (review-report-01 finding 2): every Route 53, Route 53 Domains and ACM
#     call of cleanup.sh and the libraries it sources, raw `aws` or sc_aws, continuation lines
#     joined, is a list/get/describe operation. Synthetic fixtures, each holding one write call
#     (scripts/tests/fixtures/aws-write-calls/*.txt: raw aws, continuation line, global options,
#     dynamic operation, quoted command word, ...), are refused when scanned together with the
#     real cleanup.sh and its libraries; no test copies cleanup.sh (agent-report-03 approval
#     point 4, decided: synthetic fixtures; review-report-03 finding 2 for the quoted forms);
#   - the test-only override variables cannot satisfy gate G9 (review-report-03 finding 1):
#     check.sh unsets exactly the harness's list before G9, run-script-tests.sh refuses while any
#     is set, and an override prints OVERRIDE ACTIVE;
#   - deploy.sh gate 5 and cleanup.sh T6 call the library functions that
#     test-api-hostname-lib.sh tests (review-report-01 finding 1), gate 5 before any mutation;
#   - the pipeline's RecordRunManifest stage (Phase 14 work order 03) is wired between
#     CheckStageRecords and MetricsLoad with the storage interface, and the documented timing
#     figures agree with the code.
#
# SC_T_AWS_CALLS_LIB may name another copy of scripts/tests/lib/aws-calls.sh (mutation checks: a
# deliberately weakened scanner must make this test fail). It changes only which file is sourced,
# prints OVERRIDE ACTIVE (harness sc_t_lib_override), and is refused by run-script-tests.sh and
# unset by check.sh, so it never reaches gate G9.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_lib_override SC_T_AWS_CALLS_LIB "${SC_T_DIR}/lib/aws-calls.sh"
# shellcheck source=scripts/tests/lib/aws-calls.sh
source "$SC_T_LIB"
sc_t_isolate

R="$SC_T_REPO"
check="${R}/scripts/check.sh"
smoke="${R}/scripts/smoke-test.sh"
runner="${R}/scripts/run-experiment.sh"
readme="${R}/scripts/README.md"
tf_readme="${R}/infra/terraform/README.md"

# header <file>: the leading comment block (up to `set -euo pipefail`).
header() { awk '/^set -euo pipefail/ { exit } { print }' "$1"; }

echo "== check.sh: the plugin cache claim (review F6)"
sc_t_grep "the code's default cache is infra/terraform/.terraform/plugin-cache" \
  'TF_PLUGIN_CACHE_DIR="\$\{TF_PLUGIN_CACHE_DIR:-\$\{SC_TF_DIR\}/\.terraform/plugin-cache\}"' "$check"
sc_t_grep "the header names that path" 'infra/terraform/\.terraform/plugin-cache/' <(header "$check")
sc_t_nogrep "the header no longer claims .terraform/ is untouched" "the repository's .terraform/ is not touched" <(header "$check")
if git -C "$R" check-ignore -q infra/terraform/.terraform/plugin-cache/probe; then
  sc_t_pass "Git ignores the plugin cache"
else
  sc_t_fail "Git ignores the plugin cache"
fi

echo "== readiness through the ALB: the accepted limitation is documented"
sc_t_grep "the smoke-test header states the accepted limitation" 'ACCEPTED LIMITATION \(human decision 2026-11-11' <(header "$smoke")
sc_t_grep "the smoke-test header says readiness is inferred" 'readiness is INFERRED' <(header "$smoke")
sc_t_grep "scripts/README.md has the limitation section" '^## Known limitation: readiness through the ALB is inferred' "$readme"
sc_t_grep "the Terraform target-group health check is /healthz, as documented" '^[[:space:]]*path[[:space:]]*=[[:space:]]*"/healthz"' "${R}/infra/terraform/ingress.tf"

echo "== failure_trigger: read by the runner and documented (review F8)"
sc_t_grep "the runner reads failure_trigger" 'r failure_trigger' "$runner"
sc_t_grep "the runner header documents it" '^#[[:space:]]+failure_trigger: <optional; kind failure-recovery only' <(header "$runner")
# shellcheck disable=SC2016 # literal Markdown backticks, not a command substitution
sc_t_grep "scripts/README.md documents it" '`failure_trigger`' "$readme"
sc_t_grep "the record template in infra/terraform/README.md has it" '^[[:space:]]+failure_trigger: <optional; kind failure-recovery only>' "$tf_readme"

echo "== API hostname: the hosted zone and the domain are human-owned (Phase 14 work order 01)"
tf="${R}/infra/terraform"
cleanup="${R}/scripts/cleanup.sh"
if grep -Eq '^[[:space:]]*resource[[:space:]]+"aws_route53_zone"' "${tf}"/*.tf "${tf}"/bootstrap/state-backend/*.tf; then
  sc_t_fail "no Terraform file creates a Route 53 hosted zone"
else
  sc_t_pass "no Terraform file creates a Route 53 hosted zone"
fi
sc_t_nogrep "no Terraform file manages a domain registration" "aws_route53domains" "${tf}"/*.tf "${tf}"/bootstrap/state-backend/*.tf
sc_t_grep "the zone is read with a data source" '^data "aws_route53_zone" "api"' "${tf}/dns.tf"
sc_t_nogrep "the manual certificate-ARN variable is not declared" 'variable "ingress_certificate_arn"' "${tf}"/*.tf
sc_t_nogrep "the manual certificate-ARN variable is not referenced" "var.ingress_certificate_arn" "${tf}"/*.tf
sc_t_nogrep "no variable file sets the manual certificate ARN" "ingress_certificate_arn" "${tf}"/environments/*.tfvars
sc_t_grep "the HTTPS listener takes only the validated certificate" \
  'certificate_arn = one\(aws_acm_certificate_validation\.api\[\*\]\.certificate_arn\)' "${tf}/ingress.tf"
# The files whose code cleanup.sh runs: itself and every scripts/lib file it names (T6 lives in
# scripts/lib/api-hostname.sh since review-report-01 finding 1).
cleanup_files=("$cleanup")
while IFS= read -r lib; do
  cleanup_files+=("${R}/scripts/${lib}")
done < <(grep -oE 'lib/[a-z0-9-]+\.sh' "$cleanup" | LC_ALL=C sort -u)
sc_t_eq "cleanup.sh sources the API hostname library" yes \
  "$(printf '%s\n' "${cleanup_files[@]}" | grep -qx "${R}/scripts/lib/api-hostname.sh" && echo yes || echo no)"
for verb in change-resource-record-sets delete-hosted-zone delete-certificate; do
  sc_t_nogrep "cleanup.sh and its libraries make no direct ${verb} call (the destroy removes only Terraform's records)" "$verb" "${cleanup_files[@]}"
done
# Every Route 53, Route 53 Domains and ACM call of cleanup.sh and its libraries, raw `aws` or
# sc_aws, quoted or not, with continuation lines joined, is a list, get or describe operation
# (review-report-01 finding 2, review-report-03 finding 2; scanner in
# scripts/tests/lib/aws-calls.sh).
dns_services='route53|route53domains|acm'
if dns_ops="$(sc_t_aws_ops_read_only "$dns_services" "${cleanup_files[@]}")"; then
  sc_t_pass "cleanup.sh calls only read operations on Route 53, Route 53 Domains and ACM ($(tr '\n' ';' <<<"$dns_ops"))"
else
  sc_t_fail "cleanup.sh calls only read operations on Route 53, Route 53 Domains and ACM (found: $(tr '\n' ';' <<<"${dns_ops:-none}"))"
fi
sc_t_eq "the T6 read calls are all found (acm list-certificates, route53 list-hosted-zones-by-name, list-resource-record-sets)" \
  "acm list-certificates;route53 list-hosted-zones-by-name;route53 list-resource-record-sets;" "$(tr '\n' ';' <<<"$dns_ops")"
# The check itself: synthetic fixtures, each holding one write call in a form an earlier check
# missed, are scanned together with the real cleanup.sh and its libraries (no copy of cleanup.sh
# is ever made). Each fixture alone must show exactly its call, and the set must be refused with
# exactly the three T6 reads plus that call. Fixtures are .txt files (they match no gated script
# basename, docs/agents.md section 7 D4), never executable, and only ever read by awk.
fixtures="${SC_T_DIR}/fixtures"
t6_reads=$'acm list-certificates\nroute53 list-hosted-zones-by-name\nroute53 list-resource-record-sets'
declare -A expected_write=(
  [w1-raw-aws-route53domains-delete-domain.txt]='route53domains delete-domain'
  [w2-raw-aws-route53-change-tags.txt]='route53 change-tags-for-resource'
  [w3-continued-change-resource-record-sets.txt]='route53 change-resource-record-sets'
  [w4-assignment-prefix-request-certificate.txt]='acm request-certificate'
  [w5-global-options-create-hosted-zone.txt]='route53 create-hosted-zone'
  [w6-dynamic-operation.txt]='acm ?'
  [w7-operation-on-next-line.txt]='route53domains ?'
  [w8-double-quoted-aws-delete-domain.txt]='route53domains delete-domain'
  [w9-single-quoted-sc-aws-change-tags.txt]='route53 change-tags-for-resource'
)
write_fixtures=()
for f in "${fixtures}"/aws-write-calls/*; do
  [[ -e "$f" ]] && write_fixtures+=("$f")
done
sc_t_eq "there are exactly ${#expected_write[@]} write-call fixtures" "${#expected_write[@]}" "${#write_fixtures[@]}"
all_fixtures=("${write_fixtures[@]}" "${fixtures}"/aws-read-calls/*)
sc_t_eq "every fixture is a .txt file (no gated script basename)" "" \
  "$(printf '%s\n' "${all_fixtures[@]##*/}" | grep -v '\.txt$' || true)"
sc_t_eq "no fixture is executable" "" "$(find "$fixtures" -type f -perm /111 -print)"
for f in "${write_fixtures[@]}"; do
  name="${f##*/}"
  want="${expected_write[$name]:-}"
  if [[ -z "$want" ]]; then
    sc_t_fail "write-call fixture ${name} has an expected call in this test"
    continue
  fi
  sc_t_eq "fixture ${name} holds exactly one call, ${want}" "$want" "$(sc_t_aws_service_ops "$dns_services" "$f")"
  if ops="$(sc_t_aws_ops_read_only "$dns_services" "${cleanup_files[@]}" "$f")"; then
    sc_t_fail "cleanup.sh and its libraries plus ${name} are refused (found: $(tr '\n' ';' <<<"$ops"))"
  else
    sc_t_eq "cleanup.sh and its libraries plus ${name} are refused, with the three reads and ${want}" \
      "$(printf '%s\n%s\n' "$t6_reads" "$want" | LC_ALL=C sort -u)" "$ops"
  fi
done
# Positive control: a read call whose operation is on a continuation line is joined and accepted
# (without the join it would show as "?" and be refused).
read_fixture="${fixtures}/aws-read-calls/r1-continued-get-hosted-zone.txt"
if ops="$(sc_t_aws_ops_read_only "$dns_services" "${cleanup_files[@]}" "$read_fixture")"; then
  sc_t_eq "cleanup.sh and its libraries plus a read call split over a continuation line are accepted" \
    "$(printf '%s\n%s\n' "$t6_reads" 'route53 get-hosted-zone' | LC_ALL=C sort -u)" "$ops"
else
  sc_t_fail "cleanup.sh and its libraries plus a read call split over a continuation line are accepted (found: $(tr '\n' ';' <<<"${ops:-none}"))"
fi
# No self-test writes cleanup.sh's content to a file (a redirection on a line that reads $cleanup;
# a tripwire, not a proof: the review of scripts/tests/ is the control).
sc_t_eq "no self-test redirects or copies cleanup.sh's content into a file" "" \
  "$(grep -nE '[$][{]?cleanup([^_A-Za-z0-9]|$).*[>][^&/]|(cp|tee|install)[[:space:]].*[$][{]?cleanup([^_A-Za-z0-9]|$)' \
    "${SC_T_DIR}"/test-*.sh "${SC_T_DIR}"/lib/*.sh || true)"
echo "== API hostname: gate 5 and T6 run the tested library functions (review-report-01 finding 1)"
# The single-quoted patterns below match literal shell text ($plan_json, $evidence, ...).
deploy="${R}/scripts/deploy.sh"
sc_t_grep "deploy.sh sources scripts/lib/api-hostname.sh" '^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/api-hostname\.sh"$' "$deploy"
# shellcheck disable=SC2016
sc_t_grep "deploy.sh gate 5 calls sc_api_smoke_inputs on the approved plan's JSON" '^sc_api_smoke_inputs "\$plan_json"$' "$deploy"
smoke_line="$(grep -n '^sc_api_smoke_inputs ' "$deploy" | head -n 1 | cut -d: -f1)"
# shellcheck disable=SC2016
evidence_line="$(grep -n '^mkdir -p "\$evidence"' "$deploy" | head -n 1 | cut -d: -f1)"
apply_line="$(grep -n 'sc_tf apply' "$deploy" | head -n 1 | cut -d: -f1)"
if [[ -n "$smoke_line" && -n "$evidence_line" && -n "$apply_line" ]] && ((smoke_line < evidence_line && smoke_line < apply_line)); then
  sc_t_pass "gate 5 runs before the evidence directory and the apply (lines ${smoke_line} < ${evidence_line}, ${apply_line})"
else
  sc_t_fail "gate 5 runs before the evidence directory and the apply (lines ${smoke_line:-?}, ${evidence_line:-?}, ${apply_line:-?})"
fi
sc_t_nogrep "deploy.sh keeps no inline copy of the gate 5 base-URL logic" "planned_values.outputs.api_base_url" "$deploy"
# shellcheck disable=SC2016
sc_t_grep "cleanup.sh reads the hostname with sc_tfvar_dns_name from every variable file" \
  '^api_host="\$\(sc_tfvar_dns_name api_domain_name "\$env_tfvars" "\$\{extra_var_files\[@\]\}"\)"$' "$cleanup"
# shellcheck disable=SC2016
sc_t_grep "cleanup.sh reads the zone with sc_tfvar_dns_name from every variable file" \
  '^api_zone="\$\(sc_tfvar_dns_name api_hosted_zone_name "\$env_tfvars" "\$\{extra_var_files\[@\]\}"\)"$' "$cleanup"
# shellcheck disable=SC2016
sc_t_grep "cleanup.sh T6 calls sc_api_dns_inventory" '^[[:space:]]+sc_api_dns_inventory "\$api_host" "\$api_zone"$' "$cleanup"
sc_t_nogrep "cleanup.sh keeps no inline copy of the T6 queries" "CertificateSummaryList" "$cleanup"
sc_t_grep "cleanup.sh keeps its documented dry-run grammar (docs/agents.md section 7)" \
  '^#   scripts/cleanup\.sh --env course --dry-run$' <(header "$cleanup")
sc_t_grep "cleanup.sh inventories the certificate and records (T6)" '^#   T6 the API certificate' <(header "$cleanup")
sc_t_grep "infra/terraform/README.md states the domain and hosted zone prerequisite" \
  '^### Domain and hosted zone' "$tf_readme"
# shellcheck disable=SC2016 # literal Markdown backticks, not a command substitution
sc_t_grep "scripts/README.md documents the api_base_url default" '`api_base_url`' "$readme"

echo "== pipeline: RecordRunManifest between CheckStageRecords and MetricsLoad (Phase 14 work order 03)"
wf="${tf}/workflow.tf"
# block <file> <start-regex>: the lines from the first match up to the next line that is "])".
block() { awk -v s="$2" '$0 ~ s { on = 1 } on { print } on && /^[[:space:]]*\]\)[[:space:]]*$/ { exit }' "$1"; }
rrm="$(block "$wf" '^[[:space:]]*cmd_record_manifest[[:space:]]*=[[:space:]]*join')"
sc_t_grep "the command runs StorageLoaderMain record-run-manifest under the task bound" \
  "'\\\$\{local\.task_bound\.record_manifest\}'\", local\.java_prefix, local\.storage_loader, \"'record-run-manifest'\"" <(printf '%s\n' "$rrm")
sc_t_grep "the command passes the Spark record's runId and runDirectory" \
  "\"'--graph-run-id'\", local\.spark_run_id, \"'--graph-run-dir'\", local\.spark_run_dir" <(printf '%s\n' "$rrm")
sc_t_nogrep "the command has no --max-rejects (record-run-manifest would exit 2)" "max-rejects" <(printf '%s\n' "$rrm")
sc_t_grep "the task bound is record_manifest_task_timeout_seconds" '^[[:space:]]*record_manifest[[:space:]]*=[[:space:]]*var\.record_manifest_task_timeout_seconds$' "$wf"
sc_t_grep "RecordRunManifest is a storage-loader RunTask state that continues to MetricsLoad" \
  '^[[:space:]]*RecordRunManifest[[:space:]]*=[[:space:]]*\{ task = "storage-loader", cmd = local\.cmd_record_manifest, bound = local\.task_bound\.record_manifest, next = "MetricsLoad" \}$' "$wf"
check_block="$(awk '/^[[:space:]]*CheckStageRecords = \{/ { on = 1 } on { print } on && /Default = "StageRecordsInvalid"/ { exit }' "$wf")"
sc_t_grep "CheckStageRecords continues to RecordRunManifest" '^[[:space:]]*Next = "RecordRunManifest"$' <(printf '%s\n' "$check_block")
sc_t_grep "the worst case counts the extra ECS launch" '^[[:space:]]*ecs_launches_worst_case = 4 \+ \(var\.enable_neptune \? 1 : 0\) \+ var\.embed_work_max_iterations$' "$wf"
sc_t_grep "the worst case adds the stage bound and the start margin" '^[[:space:]]*\(local\.task_bound\.record_manifest \+ local\.ecs_start_margin_seconds\) \+$' "$wf"
timeout_default="$(awk '/^variable "pipeline_timeout_minutes"/ { on = 1 } on && /^[[:space:]]*default[[:space:]]*=/ { print $3; exit }' "${tf}/variables.tf")"
wait_default="$(sed -n 's/^max_wait=\([0-9][0-9]*\)$/\1/p' "${R}/scripts/run-bounded-pipeline.sh")"
sc_t_eq "pipeline_timeout_minutes defaults to 720 (covers 709 minutes with Neptune at the default wait)" 720 "$timeout_default"
# Work order 54: the course environment overrides the timeout (750, worst case 739 minutes with
# its 3600 s Neptune wait), so the script's default wait must exceed that value too.
course_timeout="$(sed -n 's/^pipeline_timeout_minutes[[:space:]]*=[[:space:]]*\([0-9][0-9]*\)[[:space:]]*$/\1/p' "${tf}/environments/course.tfvars")"
sc_t_eq "course.tfvars sets pipeline_timeout_minutes 750 (work order 54)" 750 "$course_timeout"
for t in "$timeout_default" "${course_timeout:-0}"; do
  if [[ -n "$wait_default" ]] && ((wait_default > t)); then
    sc_t_pass "run-bounded-pipeline.sh waits longer by default (${wait_default}) than the state machine timeout (${t})"
  else
    sc_t_fail "run-bounded-pipeline.sh waits longer by default (${wait_default:-?}) than the state machine timeout (${t})"
  fi
done
# shellcheck disable=SC2016 # literal Markdown backticks, not a command substitution
sc_t_grep "infra/terraform/README.md states the default and course timeouts" \
  '`pipeline_timeout_minutes` \(720 by default, 750 in `course.tfvars`\)' "$tf_readme"
sc_t_grep "infra/terraform/README.md states 656 and 709 minutes" '656 minutes with the course defaults \(7 ECS launches\), 709 with' "$tf_readme"
sc_t_grep "infra/terraform/README.md states the 739-minute course worst case" '739 minutes with the course wait of 3600 s' "$tf_readme"
# shellcheck disable=SC2016 # literal Markdown backticks, not a command substitution
sc_t_grep "infra/terraform/README.md states the default wait" '`--max-wait-minutes` \(default 770\)' "$tf_readme"
sc_t_grep "the README stage diagram has RecordRunManifest" '^-> RecordRunManifest ' "$tf_readme"

echo "== test-only overrides cannot satisfy gate G9 (review-report-03 finding 1)"
want_names="$(printf '%s\n' "${SC_T_OVERRIDE_VARS[@]}" | LC_ALL=C sort)"
used_names="$(grep -ohE 'SC_T_[A-Z_]+_LIB' "${SC_T_DIR}"/test-*.sh "${SC_T_DIR}"/lib/*.sh | LC_ALL=C sort -u)"
sc_t_eq "every SC_T_*_LIB name the self-tests use is a listed override (SC_T_OVERRIDE_VARS)" "$want_names" "$used_names"
# check.sh: its unset loop names exactly the listed variables, runs before gate G9, and, run with
# every override exported, leaves none set (in this shell or in a child), warning once for each.
ck_names="$(sed -n 's/^for v in \(SC_T_[A-Z_ ]*\); do$/\1/p' "$check" | tr ' ' '\n' | LC_ALL=C sort)"
sc_t_eq "check.sh unsets exactly the listed override variables" "$want_names" "$ck_names"
ck_loop_line="$(grep -n '^for v in SC_T_' "$check" | head -n 1 | cut -d: -f1)"
ck_g9_line="$(grep -n '^gate G9 ' "$check" | head -n 1 | cut -d: -f1)"
if [[ -n "$ck_loop_line" && -n "$ck_g9_line" ]] && ((ck_loop_line < ck_g9_line)); then
  sc_t_pass "check.sh removes the overrides before gate G9 (lines ${ck_loop_line} < ${ck_g9_line})"
else
  sc_t_fail "check.sh removes the overrides before gate G9 (lines ${ck_loop_line:-?}, ${ck_g9_line:-?})"
fi
ck_block="$(awk '/^for v in SC_T_/ { on = 1 } on { print } on && /^done$/ { exit }' "$check")"
# Bound before eval (review-report-05 RISKS): the extraction stops at the first line that is
# exactly `done`, so a `done  # comment` or an indented `done` would carry the rest of check.sh
# into it. The block is run only when it is exactly six lines: a `for v in SC_T_...; do` line (its
# names are compared with the harness list above) followed by exactly the loop body and `done`
# below. Any other block fails the test and is never run.
ck_for_re='^for v in SC_T_[A-Z_]+( SC_T_[A-Z_]+)*; do$'
# shellcheck disable=SC2016 # literal shell text of check.sh, not expansions
ck_body_want='  if [[ -n "${!v+x}" ]]; then
    sc_warn "test-only override ${v} is set; unset for this run so G9 tests the repository files"
    unset "$v"
  fi
done'
ck_first="${ck_block%%$'\n'*}"
ck_lines="$(printf '%s\n' "$ck_block" | wc -l)"
if [[ "$ck_lines" -eq 6 && "$ck_first" =~ $ck_for_re && "$ck_block" == "${ck_first}"$'\n'"${ck_body_want}" ]]; then
  sc_t_pass "check.sh's unset loop is exactly the expected six lines (bounded before eval)"
  ck_out="$(
    for v in "${SC_T_OVERRIDE_VARS[@]}"; do export "${v}=/nonexistent/override-copy.sh"; done
    # shellcheck disable=SC2329 # invoked by check.sh's loop, run through eval below
    sc_warn() { printf 'WARN %s\n' "$*"; }
    eval "$ck_block"
    for v in "${SC_T_OVERRIDE_VARS[@]}"; do [[ -z "${!v+x}" ]] || printf 'STILL SET %s\n' "$v"; done
    printf 'CHILD %s\n' "$(env | grep -c '^SC_T_[A-Z_]*_LIB=' || true)"
  )"
  sc_t_nogrep "check.sh's unset loop leaves no override set" "STILL SET" <(printf '%s\n' "$ck_out")
  sc_t_grep "check.sh's unset loop leaves no override in a child's environment" '^CHILD 0$' <(printf '%s\n' "$ck_out")
  sc_t_eq "check.sh warns once for each override it removes" "${#SC_T_OVERRIDE_VARS[@]}" "$(grep -c '^WARN test-only override SC_T_' <<<"$ck_out" || true)"
else
  sc_t_fail "check.sh's unset loop is exactly the expected six lines (bounded before eval; got ${ck_lines} lines, first line '${ck_first}'); NOT run"
  sc_t_fail "check.sh's unset loop leaves no override set (not run: the extracted block is not the expected loop)"
  sc_t_fail "check.sh's unset loop leaves no override in a child's environment (not run: the extracted block is not the expected loop)"
  sc_t_fail "check.sh warns once for each override it removes (not run: the extracted block is not the expected loop)"
fi
# run-script-tests.sh: it refuses (exit 2) before the test loop while any override is set, even
# empty.
runner_sh="${SC_T_DIR}/run-script-tests.sh"
rf_line="$(grep -n '^if ! sc_t_refuse_overrides; then$' "$runner_sh" | head -n 1 | cut -d: -f1)"
loop_line="$(grep -n '^for t in ' "$runner_sh" | head -n 1 | cut -d: -f1)"
if [[ -n "$rf_line" && -n "$loop_line" ]] && ((rf_line < loop_line)) && sed -n "$((rf_line + 1)),$((rf_line + 3))p" "$runner_sh" | grep -qx '  exit 2'; then
  sc_t_pass "run-script-tests.sh refuses with exit 2 before the test loop (lines ${rf_line} < ${loop_line})"
else
  sc_t_fail "run-script-tests.sh refuses with exit 2 before the test loop (lines ${rf_line:-?}, ${loop_line:-?})"
fi
for v in "${SC_T_OVERRIDE_VARS[@]}"; do
  for value in /nonexistent/override-copy.sh ""; do
    rf_out="$( (for u in "${SC_T_OVERRIDE_VARS[@]}"; do unset "$u"; done
      export "${v}=${value}"
      if sc_t_refuse_overrides; then echo "RC 0"; else echo "RC 1"; fi) 2>&1)"
    sc_t_grep "the runner's check refuses ${v}=${value:-(empty)}" "^REFUSED: the test-only override ${v} is set" <(printf '%s\n' "$rf_out")
    sc_t_grep "the runner's check fails for ${v}=${value:-(empty)}" '^RC 1$' <(printf '%s\n' "$rf_out")
  done
done
rf_out="$( (for u in "${SC_T_OVERRIDE_VARS[@]}"; do unset "$u"; done
  if sc_t_refuse_overrides; then echo "RC 0"; else echo "RC 1"; fi) 2>&1)"
sc_t_eq "the runner's check passes with no override set" "RC 0" "$rf_out"
# sc_t_lib_override: an override is announced at source time and in the summary line; no
# override selects the repository file silently; an unlisted variable is refused (exit 10).
ov_out="$( (SC_T_OVERRIDES_ACTIVE=""
  export SC_T_API_HOSTNAME_LIB=/nonexistent/override-copy.sh
  sc_t_lib_override SC_T_API_HOSTNAME_LIB /repo/lib.sh
  printf 'LIB %s\n' "$SC_T_LIB"
  sc_t_done probe || true) 2>&1)"
sc_t_grep "an override selects the named file" '^LIB /nonexistent/override-copy\.sh$' <(printf '%s\n' "$ov_out")
sc_t_grep "an override prints OVERRIDE ACTIVE at source time" '^!!! OVERRIDE ACTIVE: SC_T_API_HOSTNAME_LIB=/nonexistent/override-copy\.sh; this run tests that file, NOT /repo/lib\.sh' <(printf '%s\n' "$ov_out")
sc_t_grep "an override is named in the summary line" '^  probe: [0-9]+ passed, [0-9]+ failed \(OVERRIDE ACTIVE: SC_T_API_HOSTNAME_LIB=/nonexistent/override-copy\.sh; not repository evidence\)$' <(printf '%s\n' "$ov_out")
ov_out="$( (SC_T_OVERRIDES_ACTIVE=""
  unset SC_T_API_HOSTNAME_LIB
  sc_t_lib_override SC_T_API_HOSTNAME_LIB /repo/lib.sh
  printf 'LIB %s\n' "$SC_T_LIB"
  sc_t_done probe || true) 2>&1)"
sc_t_grep "no override selects the repository file" '^LIB /repo/lib\.sh$' <(printf '%s\n' "$ov_out")
sc_t_nogrep "no override prints no notice" "OVERRIDE ACTIVE" <(printf '%s\n' "$ov_out")
set +e
(sc_t_lib_override SC_T_UNLISTED_OVERRIDE /repo/lib.sh) >/dev/null 2>&1
rc=$?
set -e
sc_t_eq "an unlisted override variable is refused (exit 10)" 10 "$rc"

sc_t_done test-script-docs

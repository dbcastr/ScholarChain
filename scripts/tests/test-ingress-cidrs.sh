#!/usr/bin/env bash
# Offline self-tests of the allowed client CIDR handling (Phase 14 repair 27;
# scripts/lib/ingress.sh). Owner: infra-engineer. Sources the libraries only and reads the gated
# scripts with grep; never executes a gated script. Every CIDR below is from the RFC 5737
# documentation ranges (192.0.2.0/24, 198.51.100.0/24, 203.0.113.0/24), never a real address.
#
#   A committed files: no tracked environment variable file holds an IPv4 literal or assigns
#     ingress_allowed_cidrs, and no tracked file under infra/ or scripts/ holds an IPv4 /32
#     outside the documentation ranges (the allowed client CIDR is personal data and the
#     repository is public);
#   B sc_tfvar_bool / sc_tfvar_assigns: last assignment wins, comments, indentation, longer names;
#   C sc_ingress_preflight (plan.sh): enable_ingress true with the variable unset, empty, an empty
#     list or malformed is refused (exit 11, 11, 11, 2) with a message that names the variable
#     and never the value; a variable file that assigns it is refused (exit 2); the review
#     placeholder is TEST-NET-1 and flagged; ingress off and unset only warns; the committed
#     course.tfvars (deploy 2) requires it;
#   D sc_ingress_plan_inputs (deploy.sh gate 5): a plan with ingress and no CIDR (exit 23), the
#     variable unset or different from the plan's value (exit 11), equal in another order (pass),
#     ingress off with no CIDR (nothing required);
#   E sc_redact_ingress: the exact values and their addresses, every IPv4 literal on alb_https
#     lines and inside alb_https plan blocks (also an old value no longer in the environment, and
#     with the variable unset), other addresses untouched, line count kept;
#   F sc_ingress_leak_scan: finds the value or its address, fails closed on an unreadable file;
#     with the variable unset or different, still finds any IPv4 literal on an alb_https line, on
#     a because-key reason line, or inside an alb_https block (a wider scope than the filter's);
#     no false failure on VPC ranges, 0.0.0.0/0, prefix lists, an engine_version or outputs;
#   H scenarios with Terraform 1.17's real reason line (`  # (because key [...] is not in for_each
#     map)`): (a) a changed CIDR (old and new hidden), (b) the teardown plan with the variable
#     unset, (c) a cleanup-mode plan, refusal list and apply stream (Destroying lines) with a
#     mismatched variable; -/+ replacement openers and -no-color diagnostics;
#   I mutation: the repair-27 reset on reason lines (and a filter without the -/+ rule) leaks the
#     old CIDR, and the scan catches both mutants' output;
#   J sc_ingress_scrub_file: scrubs a file with a trace (mode and line count kept), leaves a
#     clean one alone, fails on a missing file;
#   K sc_ingress_state_match (cleanup.sh): unset or different from the state's rule, exit 11;
#   G wiring: plan.sh, deploy.sh and cleanup.sh source the library and call it where the headers
#     say (before any AWS call or mutation; every Terraform output that is printed or saved passes
#     the filter; deploy.sh scrubs apply.log; cleanup.sh's EXIT trap scrubs its evidence and it
#     checks the state before X1), plan metadata carries placeholder_ingress_cidrs, deploy.sh
#     refuses it, and no script other than the library expands the variable.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-ingress-cidrs"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/ingress.sh
source "${SC_T_REPO}/scripts/lib/ingress.sh"
unset TF_VAR_ingress_allowed_cidrs

R="$SC_T_REPO"
C1="203.0.113.45/32"
A1="203.0.113.45"
C2="198.51.100.0/24"
OLD="198.51.100.7/32"
VPC="10.40.0.0/16"

# run_fn <function> <args...>: runs the function in a subshell; sets rc and out (stdout+stderr).
run_fn() {
  set +e
  out="$( ("$@") 2>&1)"
  rc=$?
  set -e
}
# no_value <description> <text>: the text names none of the test CIDRs or addresses.
no_value() {
  if grep -Fq -e "$C1" -e "$A1" -e "$C2" -e "$OLD" <<<"$2"; then sc_t_fail "$1"; else sc_t_pass "$1"; fi
}

echo "== A committed files hold no client CIDR"
tfvars="$(git -C "$R" ls-files -- 'infra/terraform/environments/*.tfvars')"
sc_t_eq "the committed environment files are course.tfvars and course-all-toggles.tfvars" \
  $'infra/terraform/environments/course-all-toggles.tfvars\ninfra/terraform/environments/course.tfvars' "$tfvars"
hits=""
for f in $tfvars; do
  hits+="$(grep -HnE '[0-9]{1,3}(\.[0-9]{1,3}){3}' "${R}/${f}" || true)"
  hits+="$(grep -HnE '^[[:space:]]*ingress_allowed_cidrs[[:space:]]*=' "${R}/${f}" || true)"
done
sc_t_eq "no committed environment file holds an IPv4 literal or assigns ingress_allowed_cidrs" "" "$hits"
host_hits="$(git -C "$R" ls-files -z -- infra scripts | xargs -0 grep -HnoE '(^|[^0-9.])[0-9]{1,3}(\.[0-9]{1,3}){3}/32' 2>/dev/null |
  grep -vE ':[^0-9]?(192\.0\.2|198\.51\.100|203\.0\.113)\.[0-9]{1,3}/32$' || true)"
sc_t_eq "no tracked file under infra/ or scripts/ holds an IPv4 /32 outside the documentation ranges" "" "$host_hits"

echo "== B variable-file readers"
vf="${SC_T_TMP}/vars"
mkdir -p "$vf"
printf 'enable_ingress = true\nenable_ingress_extra = false\n  enable_ingress = false\n' >"${vf}/a.tfvars"
printf '# enable_ingress = false\nenable_ingress = false # off again\n' >"${vf}/b.tfvars"
printf 'enable_services = true\n' >"${vf}/c.tfvars"
printf 'ingress_allowed_cidrs = ["%s"]\n' "$C1" >"${vf}/assigns.tfvars"
printf '  ingress_allowed_cidrs=[]\n' >"${vf}/assigns-indented.tfvars"
printf 'enable_ingress = true\n' >"${vf}/on.tfvars"
printf 'enable_ingress = false\n' >"${vf}/off.tfvars"
sc_t_eq "unindented assignment counts; indented and longer names do not" true "$(sc_tfvar_bool enable_ingress "${vf}/a.tfvars")"
sc_t_eq "the last file wins, a trailing comment is allowed, a comment line is ignored" false \
  "$(sc_tfvar_bool enable_ingress "${vf}/a.tfvars" "${vf}/b.tfvars")"
sc_t_eq "a file without the variable leaves the earlier value" true "$(sc_tfvar_bool enable_ingress "${vf}/a.tfvars" "${vf}/c.tfvars")"
sc_t_eq "no file sets it: empty" "" "$(sc_tfvar_bool enable_ingress "${vf}/c.tfvars")"
if sc_tfvar_assigns ingress_allowed_cidrs "${vf}/assigns.tfvars" && sc_tfvar_assigns ingress_allowed_cidrs "${vf}/assigns-indented.tfvars" &&
  ! sc_tfvar_assigns ingress_allowed_cidrs "${vf}/c.tfvars"; then
  sc_t_pass "sc_tfvar_assigns finds plain and indented assignments only"
else
  sc_t_fail "sc_tfvar_assigns finds plain and indented assignments only"
fi
run_fn sc_tfvar_bool 'bad;name' "${vf}/a.tfvars"
sc_t_eq "an invalid variable name: exit 2" 2 "$rc"

echo "== C plan.sh preflight (sc_ingress_preflight)"
# preflight <review> <files...>: sets rc, out, and ph (SC_INGRESS_PLACEHOLDER and the value the
# function exported, as seen by the caller).
preflight() {
  set +e
  out="$( (sc_ingress_preflight "$@" && printf 'PH=%s VAL=%s\n' "$SC_INGRESS_PLACEHOLDER" "${TF_VAR_ingress_allowed_cidrs:-}") 2>&1)"
  rc=$?
  set -e
  ph="$(sed -n 's/^PH=\([a-z]*\) VAL=.*$/\1/p' <<<"$out")"
}
unset TF_VAR_ingress_allowed_cidrs
preflight false "${vf}/on.tfvars"
sc_t_eq "ingress on, variable unset: exit 11" 11 "$rc"
sc_t_grep "the refusal names the variable" 'enable_ingress is true in the variable files: export TF_VAR_ingress_allowed_cidrs' <(printf '%s\n' "$out")
TF_VAR_ingress_allowed_cidrs="" preflight false "${vf}/on.tfvars"
sc_t_eq "ingress on, variable empty: exit 11" 11 "$rc"
TF_VAR_ingress_allowed_cidrs="[]" preflight false "${vf}/on.tfvars"
sc_t_eq "ingress on, empty list: exit 11" 11 "$rc"
sc_t_grep "the refusal says the list is empty" 'TF_VAR_ingress_allowed_cidrs is an empty list' <(printf '%s\n' "$out")
TF_VAR_ingress_allowed_cidrs="$C1" preflight false "${vf}/on.tfvars"
sc_t_eq "a bare CIDR (not an HCL list): exit 2" 2 "$rc"
no_value "the malformed-value refusal does not print the value" "$out"
TF_VAR_ingress_allowed_cidrs="[\"${C1}\", \"bad\"]" preflight false "${vf}/on.tfvars"
sc_t_eq "a list with a non-CIDR element: exit 2" 2 "$rc"
no_value "that refusal does not print the value" "$out"
TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]" preflight false "${vf}/on.tfvars"
sc_t_eq "ingress on, one CIDR: passes" 0 "$rc"
sc_t_grep "it reports the count only" 'TF_VAR_ingress_allowed_cidrs: 1 CIDR block\(s\) \(values not printed\)' <(printf '%s\n' "$out")
sc_t_eq "no placeholder" false "$ph"
TF_VAR_ingress_allowed_cidrs=" [ \"${C1}\" , \"${C2}\" , ] " preflight false "${vf}/on.tfvars"
sc_t_eq "two CIDRs with spaces and a trailing comma: passes" 0 "$rc"
sc_t_grep "two blocks counted" '2 CIDR block\(s\)' <(printf '%s\n' "$out")
unset TF_VAR_ingress_allowed_cidrs
preflight true "${vf}/on.tfvars"
sc_t_eq "review placeholders, ingress on, unset: passes" 0 "$rc"
sc_t_eq "the placeholder is flagged" true "$ph"
sc_t_grep "the placeholder is TEST-NET-1" '^PH=true VAL=\["192\.0\.2\.0/24"\]$' <(printf '%s\n' "$out")
TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]" preflight true "${vf}/on.tfvars"
sc_t_eq "review placeholders with the variable set: the real value, no placeholder" false "$ph"
preflight false "${vf}/off.tfvars"
sc_t_eq "ingress off, unset: passes" 0 "$rc"
sc_t_grep "with a warning that a rule would be removed" 'removes any existing ALB client rule' <(printf '%s\n' "$out")
sc_t_eq "ingress off, unset: no placeholder" false "$ph"
preflight false "${vf}/c.tfvars"
sc_t_eq "enable_ingress not set anywhere (default false), unset: passes" 0 "$rc"
TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]" preflight false "${vf}/on.tfvars" "${vf}/assigns.tfvars"
sc_t_eq "a variable file that assigns ingress_allowed_cidrs: exit 2" 2 "$rc"
sc_t_grep "the refusal names the file and the variable" 'assigns\.tfvars assigns ingress_allowed_cidrs: the allowed client CIDRs come only from TF_VAR_ingress_allowed_cidrs' <(printf '%s\n' "$out")
no_value "that refusal does not print the value" "$out"
course="${R}/infra/terraform/environments/course.tfvars"
toggles="${R}/infra/terraform/environments/course-all-toggles.tfvars"
sc_t_eq "the committed course.tfvars turns ingress on (deploy 2)" true "$(sc_tfvar_bool enable_ingress "$course")"
preflight false "$course"
sc_t_eq "course.tfvars without the variable: exit 11" 11 "$rc"
TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]" preflight false "$course"
sc_t_eq "course.tfvars with the variable: passes" 0 "$rc"
preflight true "$course" "$toggles"
sc_t_eq "course.tfvars plus the all-toggles review file with placeholders: passes with the placeholder" "0 true" "${rc} ${ph}"

echo "== D deploy.sh gate 5 (sc_ingress_plan_inputs)"
# plan <ingress> <cidrs JSON or "absent">: a minimal `terraform show -json` document.
plan() {
  if [[ "$2" == "absent" ]]; then
    jq -nc --argjson i "$1" '{variables: {enable_ingress: {value: $i}}}'
  else
    jq -nc --argjson i "$1" --argjson c "$2" '{variables: {enable_ingress: {value: $i}, ingress_allowed_cidrs: {value: $c}}}'
  fi
}
unset TF_VAR_ingress_allowed_cidrs
run_fn sc_ingress_plan_inputs "$(plan true '[]')"
sc_t_eq "a plan with ingress and no CIDR: exit 23" 23 "$rc"
run_fn sc_ingress_plan_inputs "$(plan true absent)"
sc_t_eq "a plan with ingress whose JSON lacks the variable: exit 23 (fail closed)" 23 "$rc"
run_fn sc_ingress_plan_inputs "$(plan false '[]')"
sc_t_eq "ingress off, no CIDR, variable unset: nothing required" "0" "${rc}"
sc_t_eq "and nothing printed" "" "$out"
run_fn sc_ingress_plan_inputs "$(plan true "[\"${C1}\"]")"
sc_t_eq "the plan has CIDRs, the variable is unset: exit 11" 11 "$rc"
sc_t_grep "the refusal names the variable" 'export TF_VAR_ingress_allowed_cidrs with the same value' <(printf '%s\n' "$out")
no_value "that refusal does not print the plan's value" "$out"
TF_VAR_ingress_allowed_cidrs="[\"${C2}\"]" run_fn sc_ingress_plan_inputs "$(plan true "[\"${C1}\"]")"
sc_t_eq "the variable differs from the plan's value: exit 11" 11 "$rc"
sc_t_grep "the refusal says it differs" 'differs from the value the approved plan was made with \(values not printed\)' <(printf '%s\n' "$out")
no_value "that refusal prints neither value" "$out"
TF_VAR_ingress_allowed_cidrs="[\"${C2}\", \"${C1}\"]" run_fn sc_ingress_plan_inputs "$(plan true "[\"${C1}\", \"${C2}\"]")"
sc_t_eq "the same CIDRs in another order: passes" 0 "$rc"
sc_t_grep "it says they are equal" 'equals the approved plan.s ingress_allowed_cidrs \(values not printed\)' <(printf '%s\n' "$out")
no_value "the pass prints no value" "$out"
TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]" run_fn sc_ingress_plan_inputs "$(plan false "[\"${C1}\"]")"
sc_t_eq "ingress off but the plan keeps a CIDR, the variable equal: passes" 0 "$rc"
TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]" run_fn sc_ingress_plan_inputs '{not json'
sc_t_eq "unreadable plan JSON: exit 23" 23 "$rc"

echo "== E redaction filter (sc_redact_ingress)"
cat >"${SC_T_TMP}/plan.out" <<EOF
aws_vpc_security_group_ingress_rule.alb_https["${C1}"]: Refreshing state... [id=sgr-0123]
aws_vpc.main: Refreshing state... [id=vpc-0123]

Terraform will perform the following actions:

  # aws_vpc_security_group_ingress_rule.alb_https["${OLD}"] will be destroyed
  - resource "aws_vpc_security_group_ingress_rule" "alb_https" {
      - cidr_ipv4         = "${OLD}" -> null
      - from_port         = 443 -> null
    }

  # aws_vpc_security_group_ingress_rule.alb_https["${C1}"] will be created
  + resource "aws_vpc_security_group_ingress_rule" "alb_https" {
      + cidr_ipv4         = "${C1}"
      + description       = "HTTPS from approved client CIDR"
    }

  # aws_vpc.main will be updated in-place
  ~ resource "aws_vpc" "main" {
      ~ cidr_block = "${VPC}"
    }

Error: InvalidPermission.Duplicate: the specified rule "peer: ${C1}, TCP, from port: 443" already exists
note: client address ${A1} seen
Plan: 1 to add, 1 to change, 1 to destroy.
EOF
export TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]"
sc_redact_ingress <"${SC_T_TMP}/plan.out" >"${SC_T_TMP}/plan.red"
red="$(cat "${SC_T_TMP}/plan.red")"
no_value "no test CIDR or address survives (current value, old value in a destroy block, address)" "$red"
sc_t_eq "the line count is kept" "$(wc -l <"${SC_T_TMP}/plan.out")" "$(wc -l <"${SC_T_TMP}/plan.red")"
sc_t_grep "the refresh line is redacted" '^aws_vpc_security_group_ingress_rule\.alb_https\["\(sensitive ingress CIDR\)"\]: Refreshing state\.\.\. \[id=sgr-0123\]$' "${SC_T_TMP}/plan.red"
sc_t_grep "the old value inside its destroy block is redacted" '^      - cidr_ipv4         = "\(sensitive ingress CIDR\)" -> null$' "${SC_T_TMP}/plan.red"
sc_t_grep "an unrelated block keeps its addresses" "^      ~ cidr_block = \"${VPC//./\\.}\"$" "${SC_T_TMP}/plan.red"
sc_t_grep "the exact value in an error line is redacted" 'peer: \(sensitive ingress CIDR\), TCP' "${SC_T_TMP}/plan.red"
sc_t_grep "the bare address is redacted" '^note: client address \(sensitive ingress CIDR\) seen$' "${SC_T_TMP}/plan.red"
sc_t_grep "other lines are unchanged" '^Plan: 1 to add, 1 to change, 1 to destroy\.$' "${SC_T_TMP}/plan.red"
unset TF_VAR_ingress_allowed_cidrs
red_unset="$(sc_redact_ingress <"${SC_T_TMP}/plan.out")"
if grep -Fq -e "$OLD" <<<"$red_unset" || grep -E 'alb_https' <<<"$red_unset" | grep -Fq -e "$C1"; then
  sc_t_fail "with the variable unset, alb_https lines and blocks are still redacted (cleanup dry run)"
else
  sc_t_pass "with the variable unset, alb_https lines and blocks are still redacted (cleanup dry run)"
fi
printf 'aws_vpc_security_group_ingress_rule.alb_https["%s"]\naws_vpc.main\n' "$C1" >"${SC_T_TMP}/state.list"
sc_t_eq "a state list is redacted without the variable" \
  $'aws_vpc_security_group_ingress_rule.alb_https["(sensitive ingress CIDR)"]\naws_vpc.main' "$(sc_redact_ingress <"${SC_T_TMP}/state.list")"

echo "== F leak scan (sc_ingress_leak_scan)"
# leak <description> <expected yes|no> <files...>: runs the scan and compares its verdict.
leak() {
  local d="$1" want="$2" got
  shift 2
  if sc_ingress_leak_scan "$@" 2>/dev/null; then got=yes; else got=no; fi
  sc_t_eq "$d" "$want" "$got"
}
printf 'nothing here %s\n' "$VPC" >"${SC_T_TMP}/clean.txt"
printf 'leak %s\n' "$A1" >"${SC_T_TMP}/leak.txt"
export TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]"
leak "clean and redacted files pass" no "${SC_T_TMP}/clean.txt" "${SC_T_TMP}/plan.red"
leak "the bare address is found" yes "${SC_T_TMP}/clean.txt" "${SC_T_TMP}/leak.txt"
leak "the unredacted plan output is found" yes "${SC_T_TMP}/plan.out"
leak "an unreadable file fails closed" yes "${SC_T_TMP}/missing.txt"
unset TF_VAR_ingress_allowed_cidrs
leak "with the variable unset, a bare address outside an alb_https context is not a trace" no "${SC_T_TMP}/leak.txt"
leak "with the variable unset, the unredacted plan output is still found (alb_https context)" yes "${SC_T_TMP}/plan.out"
leak "with the variable unset, the redacted plan output passes" no "${SC_T_TMP}/plan.red"
# The context rules, each alone and with the variable unset (values not in the environment).
printf 'aws_vpc_security_group_ingress_rule.alb_https["%s"]: Destroying... [id=sgr-0aaa]\n' "$OLD" >"${SC_T_TMP}/f-line.txt"
leak "an IPv4 literal on an alb_https line is a trace" yes "${SC_T_TMP}/f-line.txt"
printf '  # aws_vpc_security_group_ingress_rule.other["x"] will be destroyed\n  # (because key ["%s"] is not in for_each map)\n' "$OLD" >"${SC_T_TMP}/f-key.txt"
leak "an IPv4 key on a because-key reason line of any resource is a trace" yes "${SC_T_TMP}/f-key.txt"
cat >"${SC_T_TMP}/f-block.txt" <<EOF
  # aws_vpc_security_group_ingress_rule.alb_https["(sensitive ingress CIDR)"] will be destroyed
  # (because key ["(sensitive ingress CIDR)"] is not in for_each map)
  - resource "aws_vpc_security_group_ingress_rule" "alb_https" {
      - cidr_ipv4 = "${OLD}" -> null
    }
EOF
leak "an IPv4 literal inside an alb_https block, below a reason line, is a trace" yes "${SC_T_TMP}/f-block.txt"
cat >"${SC_T_TMP}/f-wide.txt" <<EOF
  # aws_vpc_security_group_ingress_rule.alb_https["(sensitive ingress CIDR)"] must be replaced
-/+ resource "aws_vpc_security_group_ingress_rule" "alb_https" {
stray unindented text
      ~ cidr_ipv4 = "${OLD}" -> "(sensitive ingress CIDR)" # forces replacement
    }
EOF
leak "the scan's block scope does not end at an unindented line (wider than the filter's)" yes "${SC_T_TMP}/f-wide.txt"
# Scope: legitimate IPv4 literals elsewhere in a plan are not traces (no false failure).
cat >"${SC_T_TMP}/f-scope.txt" <<EOF
  # aws_vpc_security_group_ingress_rule.endpoint_clients["emr_service"] will be destroyed
  # (because key ["emr_service"] is not in for_each map)
  - resource "aws_vpc_security_group_ingress_rule" "endpoint_clients" {
      - cidr_ipv4 = "${VPC}" -> null
    }

  # aws_vpc_security_group_ingress_rule.alb_https["(sensitive ingress CIDR)"] will be created
  + resource "aws_vpc_security_group_ingress_rule" "alb_https" {
      + cidr_ipv4 = "(sensitive ingress CIDR)"
    }

  # aws_vpc_security_group_egress_rule.alb_to_targets will be created
  + resource "aws_vpc_security_group_egress_rule" "alb_to_targets" {
      + cidr_ipv4 = "0.0.0.0/0"
      + prefix_list_id = "pl-0123456789abcdef0"
    }

  # aws_neptune_cluster.graph[0] will be created
  + resource "aws_neptune_cluster" "graph" {
      + engine_version = "1.4.5.0"
    }

Plan: 3 to add, 0 to change, 1 to destroy.

Changes to Outputs:
  + vpc_cidr = "${VPC}"
EOF
leak "VPC ranges, 0.0.0.0/0 egress, prefix lists, an engine_version and outputs after an alb_https block are not traces" no "${SC_T_TMP}/f-scope.txt"
export TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]"
leak "the same with the variable set" no "${SC_T_TMP}/f-scope.txt"
unset TF_VAR_ingress_allowed_cidrs
sc_t_eq "the filter leaves that scope file unchanged" "$(cat "${SC_T_TMP}/f-scope.txt")" "$(sc_redact_ingress <"${SC_T_TMP}/f-scope.txt")"

echo "== H scenarios: changed CIDR (a), teardown with the variable unset (b), cleanup with a mismatched variable (c)"
# The real Terraform 1.17 reason-line form (infra/terraform/.terraform/plans/course/
# 20261117T191034Z-defaults/plan.log:3087, `  # (because key ["emr_service"] is not in for_each
# map)`), under an alb_https header whose key is the old CIDR.
# destroy_block <cidr>: the plan block of an alb_https rule being destroyed because its key left
# the for_each map.
destroy_block() {
  cat <<EOF
  # aws_vpc_security_group_ingress_rule.alb_https["$1"] will be destroyed
  # (because key ["$1"] is not in for_each map)
  - resource "aws_vpc_security_group_ingress_rule" "alb_https" {
      - arn                    = "arn:aws:ec2:us-east-1:111122223333:security-group-rule/sgr-0aaa" -> null
      - cidr_ipv4              = "$1" -> null
      - description            = "HTTPS from approved client CIDR" -> null
      - from_port              = 443 -> null
      - id                     = "sgr-0aaa" -> null
      - ip_protocol            = "tcp" -> null
      - security_group_id      = "sg-0bbb" -> null
      - tags_all               = {
          - "Project" = "scholarchain"
        } -> null
      - to_port                = 443 -> null
    }
EOF
}
create_block() {
  cat <<EOF
  # aws_vpc_security_group_ingress_rule.alb_https["$1"] will be created
  + resource "aws_vpc_security_group_ingress_rule" "alb_https" {
      + cidr_ipv4              = "$1"
      + description            = "HTTPS from approved client CIDR"
      + from_port              = 443
    }
EOF
}
# no_cidr <description> <file> <cidr>...: none of the CIDRs nor their addresses is in the file.
no_cidr() {
  local d="$1" f="$2" c hit=""
  shift 2
  for c in "$@"; do
    grep -Fq -e "$c" -e "${c%/*}" "$f" && hit=yes
  done
  if [[ -z "$hit" ]]; then sc_t_pass "$d"; else sc_t_fail "$d"; fi
}
# (a) The human's address changed: the state holds OLD, the new CIDR C1 is exported.
{
  printf 'aws_vpc_security_group_ingress_rule.alb_https["%s"]: Refreshing state... [id=sgr-0aaa]\n\n' "$OLD"
  printf 'Terraform will perform the following actions:\n\n'
  destroy_block "$OLD"
  echo
  create_block "$C1"
  echo
  printf 'Plan: 1 to add, 0 to change, 1 to destroy.\n'
} >"${SC_T_TMP}/a.out"
export TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]"
sc_redact_ingress <"${SC_T_TMP}/a.out" >"${SC_T_TMP}/a.red"
no_cidr "(a) neither the old CIDR (not in the environment) nor the new one survives" "${SC_T_TMP}/a.red" "$OLD" "$C1"
sc_t_grep "(a) the reason line is redacted and kept" '^  # \(because key \["\(sensitive ingress CIDR\)"\] is not in for_each map\)$' "${SC_T_TMP}/a.red"
sc_t_grep "(a) the old value in the destroy block below the reason line is redacted" '^      - cidr_ipv4              = "\(sensitive ingress CIDR\)" -> null$' "${SC_T_TMP}/a.red"
sc_t_eq "(a) the line count is kept" "$(wc -l <"${SC_T_TMP}/a.out")" "$(wc -l <"${SC_T_TMP}/a.red")"
leak "(a) the scan finds the old CIDR in the unredacted plan" yes "${SC_T_TMP}/a.out"
leak "(a) the redacted plan passes the scan" no "${SC_T_TMP}/a.red"
# (b) The README-recommended teardown: enable_ingress false, the variable unset.
{
  printf 'Terraform will perform the following actions:\n\n'
  destroy_block "$OLD"
  echo
  printf 'Plan: 0 to add, 0 to change, 1 to destroy.\n'
} >"${SC_T_TMP}/b.out"
unset TF_VAR_ingress_allowed_cidrs
preflight false "${vf}/off.tfvars"
sc_t_eq "(b) plan.sh's preflight only warns for the teardown (enable_ingress false, unset)" 0 "$rc"
sc_redact_ingress <"${SC_T_TMP}/b.out" >"${SC_T_TMP}/b.red"
no_cidr "(b) the deployed CIDR does not survive with the variable unset" "${SC_T_TMP}/b.red" "$OLD"
leak "(b) the scan (variable unset) finds it in the unredacted plan, so plan.sh would exit 31" yes "${SC_T_TMP}/b.out"
leak "(b) the redacted teardown plan passes the scan" no "${SC_T_TMP}/b.red"
# (c) cleanup.sh --execute with a mismatched variable: C2 exported, OLD deployed. The X2 plan,
# its refusal list, and an apply-progress stream of the same change.
{
  destroy_block "$OLD"
  echo
  create_block "$C2"
  echo
  printf 'Plan: 1 to add, 0 to change, 1 to destroy.\n'
} >"${SC_T_TMP}/c-plan.out"
printf 'aws_vpc_security_group_ingress_rule.alb_https["%s"] delete\n' "$OLD" >"${SC_T_TMP}/c-refused.out"
cat >"${SC_T_TMP}/c-apply.out" <<EOF
aws_vpc_security_group_ingress_rule.alb_https["${OLD}"]: Destroying... [id=sgr-0aaa]
aws_vpc_security_group_ingress_rule.alb_https["${OLD}"]: Still destroying... [id=sgr-0aaa, 10s elapsed]
aws_vpc_security_group_ingress_rule.alb_https["${OLD}"]: Destruction complete after 11s
aws_vpc_security_group_ingress_rule.alb_https["${C2}"]: Creating...
aws_vpc_security_group_ingress_rule.alb_https["${C2}"]: Creation complete after 1s [id=sgr-0ccc]

Apply complete! Resources: 1 added, 0 changed, 1 destroyed.
EOF
export TF_VAR_ingress_allowed_cidrs="[\"${C2}\"]"
for k in c-plan c-refused c-apply; do
  sc_redact_ingress <"${SC_T_TMP}/${k}.out" >"${SC_T_TMP}/${k}.red"
done
no_cidr "(c) the cleanup-mode plan hides the deployed CIDR and the mismatched one" "${SC_T_TMP}/c-plan.red" "$OLD" "$C2"
no_cidr "(c) the X2 refusal list hides the deployed CIDR" "${SC_T_TMP}/c-refused.red" "$OLD"
no_cidr "(c) Destroying, Still destroying, Destruction complete and Creating lines hide both" "${SC_T_TMP}/c-apply.red" "$OLD" "$C2"
leak "(c) the redacted plan, refusal list and apply stream pass the scan" no "${SC_T_TMP}/c-plan.red" "${SC_T_TMP}/c-refused.red" "${SC_T_TMP}/c-apply.red"
unset TF_VAR_ingress_allowed_cidrs
sc_redact_ingress <"${SC_T_TMP}/c-apply.out" >"${SC_T_TMP}/c-apply-unset.red"
no_cidr "(c) the apply stream is hidden with the variable unset too" "${SC_T_TMP}/c-apply-unset.red" "$OLD" "$C2"
# (c) is refused before X2 by sc_ingress_state_match (section K), so that plan is not normally
# written; the filter covers it anyway.

echo "== H2 replacement openers and diagnostics"
cat >"${SC_T_TMP}/r.out" <<EOF
  # aws_vpc_security_group_ingress_rule.alb_https["${OLD}"] must be replaced
-/+ resource "aws_vpc_security_group_ingress_rule" "alb_https" {
      ~ security_group_id      = "sg-0bbb" -> (known after apply) # forces replacement
        cidr_ipv4              = "${OLD}"
    }

Error: creating VPC Security Group Ingress Rule: InvalidPermission.Duplicate: the specified rule "peer: ${OLD}, TCP, from port: 443" already exists

  with aws_vpc_security_group_ingress_rule.alb_https["${OLD}"],
  on network.tf line 336, in resource "aws_vpc_security_group_ingress_rule" "alb_https":
 336: resource "aws_vpc_security_group_ingress_rule" "alb_https" {

the rule for ${OLD} already exists

Error: creating EC2 Subnet: InvalidSubnet.Conflict: The CIDR '${VPC}' conflicts with another subnet

  with aws_subnet.private[0],
  on network.tf line 40, in resource "aws_subnet" "private":
  40: resource "aws_subnet" "private" {

EOF
unset TF_VAR_ingress_allowed_cidrs
sc_redact_ingress <"${SC_T_TMP}/r.out" >"${SC_T_TMP}/r.red"
no_cidr "a -/+ replacement opener at column 0 keeps the alb_https block (variable unset)" "${SC_T_TMP}/r.red" "$OLD"
sc_t_grep "the alb_https diagnostic's summary line is redacted" '^Error: creating VPC Security Group Ingress Rule: .*"peer: \(sensitive ingress CIDR\), TCP' "${SC_T_TMP}/r.red"
sc_t_grep "its detail line is redacted" '^the rule for \(sensitive ingress CIDR\) already exists$' "${SC_T_TMP}/r.red"
sc_t_grep "another resource's diagnostic keeps its CIDR" "^Error: creating EC2 Subnet: InvalidSubnet.Conflict: The CIDR '${VPC//./\\.}' conflicts" "${SC_T_TMP}/r.red"
sc_t_eq "the line count is kept with held diagnostic lines" "$(wc -l <"${SC_T_TMP}/r.out")" "$(wc -l <"${SC_T_TMP}/r.red")"
printf 'Error: truncated %s\n\n' "$VPC" | sc_redact_ingress >"${SC_T_TMP}/trunc.red"
sc_t_eq "a diagnostic cut off before its with line is still printed at the end, both lines" \
  "2 Error: truncated ${VPC}" "$(wc -l <"${SC_T_TMP}/trunc.red") $(head -n 1 "${SC_T_TMP}/trunc.red")"

echo "== I mutation: the repair-27 reset on reason lines leaks the old CIDR"
# The repair-27 filter ended an alb_https block on any `^  # ` line without alb_https, which
# includes the reason line. The mutant restores that by removing the REASON-LINE branch.
src="$(declare -f sc_redact_ingress)"
keep='if (line ~ /^  # [(]/) { }'
dead='if (0) { }'
opener='else if (line ~ /^(-\/\+|\+\/-) /) { }'
mut="${src/"$keep"/"$dead"}"
mut="${mut/sc_redact_ingress/sc_redact_ingress_mutant}"
mut2="${src/"$opener"/}"
mut2="${mut2/sc_redact_ingress/sc_redact_ingress_mutant2}"
if [[ "$src" == *"$keep"* && "$src" == *"$opener"* && "$mut" != *"$keep"* && "$mut2" != *"$opener"* ]]; then
  sc_t_pass "both mutations apply to the filter's source"
else
  sc_t_fail "both mutations apply to the filter's source"
fi
eval "$mut"
export TF_VAR_ingress_allowed_cidrs="[\"${C1}\"]"
sc_redact_ingress_mutant <"${SC_T_TMP}/a.out" >"${SC_T_TMP}/a.mut"
if grep -Fq -e "$OLD" "${SC_T_TMP}/a.mut"; then
  sc_t_pass "the mutant leaks the old CIDR from the destroy block of scenario (a)"
else
  sc_t_fail "the mutant leaks the old CIDR from the destroy block of scenario (a)"
fi
leak "the leak scan catches the mutant's output although the old CIDR is not in the environment" yes "${SC_T_TMP}/a.mut"
eval "$mut2"
unset TF_VAR_ingress_allowed_cidrs
sc_redact_ingress_mutant2 <"${SC_T_TMP}/r.out" >"${SC_T_TMP}/r.mut"
if grep -Fq -e "$OLD" "${SC_T_TMP}/r.mut"; then
  sc_t_pass "a mutant without the REPLACE-OPENER branch leaks the CIDR in a -/+ block"
else
  sc_t_fail "a mutant without the REPLACE-OPENER branch leaks the CIDR in a -/+ block"
fi
leak "the leak scan catches that mutant's output too" yes "${SC_T_TMP}/r.mut"
unset -f sc_redact_ingress_mutant sc_redact_ingress_mutant2

echo "== J scrub backstop (sc_ingress_scrub_file)"
cp "${SC_T_TMP}/a.mut" "${SC_T_TMP}/scrub.log"
chmod 0644 "${SC_T_TMP}/scrub.log"
unset TF_VAR_ingress_allowed_cidrs
run_fn sc_ingress_scrub_file "${SC_T_TMP}/scrub.log"
sc_t_eq "a file with a trace is scrubbed and the function succeeds" 0 "$rc"
sc_t_grep "it warns, naming the file only" 'every IPv4 literal in it was replaced' <(printf '%s\n' "$out")
no_value "the warning prints no value" "$out"
no_cidr "no CIDR or address remains in the scrubbed file" "${SC_T_TMP}/scrub.log" "$OLD" "$C1"
sc_t_eq "the mode is kept" 644 "$(stat -c %a "${SC_T_TMP}/scrub.log")"
sc_t_eq "the line count is kept" "$(wc -l <"${SC_T_TMP}/a.mut")" "$(wc -l <"${SC_T_TMP}/scrub.log")"
cp "${SC_T_TMP}/f-scope.txt" "${SC_T_TMP}/noscrub.txt"
run_fn sc_ingress_scrub_file "${SC_T_TMP}/noscrub.txt"
sc_t_eq "a clean file is left alone (exit 0, no output)" "0 " "${rc} ${out}"
sc_t_eq "and unchanged" "$(cat "${SC_T_TMP}/f-scope.txt")" "$(cat "${SC_T_TMP}/noscrub.txt")"
run_fn sc_ingress_scrub_file "${SC_T_TMP}/missing.log"
sc_t_eq "a missing file: exit 1" 1 "$rc"

echo "== K cleanup state check (sc_ingress_state_match)"
state=$'aws_vpc.main\naws_vpc_security_group_ingress_rule.alb_https["'"$OLD"$'"]\naws_lb.api[0]'
unset TF_VAR_ingress_allowed_cidrs
run_fn sc_ingress_state_match "$state"
sc_t_eq "the state holds the rule, the variable is unset: exit 11" 11 "$rc"
no_value "that refusal prints no value" "$out"
TF_VAR_ingress_allowed_cidrs="[\"${C2}\"]" run_fn sc_ingress_state_match "$state"
sc_t_eq "(c) the variable differs from the deployed CIDR: exit 11 before any mutation" 11 "$rc"
sc_t_grep "the refusal says it differs" 'differs from the CIDRs of the ALB client rule in the state \(values not printed\)' <(printf '%s\n' "$out")
no_value "that refusal prints neither value" "$out"
TF_VAR_ingress_allowed_cidrs="[\"${OLD}\"]" run_fn sc_ingress_state_match "$state"
sc_t_eq "the variable equals the deployed CIDR: passes" 0 "$rc"
no_value "the pass prints no value" "$out"
TF_VAR_ingress_allowed_cidrs="[\"${OLD}\", \"${C1}\"]" run_fn sc_ingress_state_match "$state"
sc_t_eq "an extra CIDR in the variable: exit 11" 11 "$rc"
run_fn sc_ingress_state_match $'aws_vpc.main\naws_lb.api[0]'
sc_t_eq "no client rule in the state, variable unset: nothing required" "0 " "${rc} ${out}"

echo "== G wiring of plan.sh, deploy.sh and cleanup.sh"
# The single-quoted patterns below match literal shell text.
plan_sh="${R}/scripts/plan.sh"
deploy_sh="${R}/scripts/deploy.sh"
cleanup_sh="${R}/scripts/cleanup.sh"
src_re='^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/ingress\.sh"$'
sc_t_grep "plan.sh sources scripts/lib/ingress.sh" "$src_re" "$plan_sh"
sc_t_grep "deploy.sh sources scripts/lib/ingress.sh" "$src_re" "$deploy_sh"
sc_t_grep "cleanup.sh sources scripts/lib/ingress.sh" "$src_re" "$cleanup_sh"
# line <file> <ERE>: number of the first matching line (empty when none).
line() { grep -nE -- "$2" "$1" | head -n 1 | cut -d: -f1; }
# before <description> <a> <b>: both line numbers exist and a < b.
before() {
  if [[ -n "$2" && -n "$3" ]] && (($2 < $3)); then sc_t_pass "$1 (lines $2 < $3)"; else sc_t_fail "$1 (lines ${2:-?}, ${3:-?})"; fi
}
# shellcheck disable=SC2016
pre="$(line "$plan_sh" '^sc_ingress_preflight "\$review_placeholders" "\$\{var_files\[@\]\}"$')"
before "plan.sh runs the preflight before the target-account call" "$pre" "$(line "$plan_sh" '^sc_step "target account and Region"$')"
# shellcheck disable=SC2016
sc_t_grep "plan.sh records the placeholder flag from the preflight" '^placeholder_ingress="\$SC_INGRESS_PLACEHOLDER"$' "$plan_sh"
sc_t_grep "plan.sh redacts the plan output before printing and saving it" \
  '^sc_tf plan "\$\{plan_args\[@\]\}" 2>&1 \| sc_redact_ingress \| tee "\$\{run_dir\}/plan\.log"$' "$plan_sh"
sc_t_grep "plan.sh redacts the show output" \
  '^sc_tf show -no-color "\$\{run_dir\}/plan\.tfplan" \| sc_redact_ingress >"\$\{run_dir\}/plan\.txt"' "$plan_sh"
sc_t_grep "plan.sh scans plan.log, plan.txt and summary.json for the value" \
  '^if sc_ingress_leak_scan "\$\{run_dir\}/plan\.log" "\$\{run_dir\}/plan\.txt" "\$\{run_dir\}/summary\.json"; then$' "$plan_sh"
sc_t_grep "plan.sh fails with exit 31 on a leak" 'sc_die 31 "the allowed client CIDR appears in the plan output' "$plan_sh"
# shellcheck disable=SC2016
sc_t_grep "plan metadata carries placeholder_ingress_cidrs" '^[[:space:]]+placeholder_ingress_cidrs: \$placeholder_ingress,$' "$plan_sh"
sc_t_eq "every terraform plan or show -no-color in plan.sh passes the filter" "" \
  "$(grep -nE 'sc_tf (plan|show -no-color)' "$plan_sh" | grep -v 'sc_redact_ingress' || true)"
sc_t_grep "deploy.sh gate 2 refuses the placeholder (and metadata without the flag)" \
  '^\[\[ "\$\(m \.placeholder_ingress_cidrs\)" == "false" \]\] \|\|$' "$deploy_sh"
# shellcheck disable=SC2016
gate="$(line "$deploy_sh" '^sc_ingress_plan_inputs "\$plan_json"$')"
# shellcheck disable=SC2016
before "deploy.sh gate 5 checks the CIDRs before the evidence directory" "$gate" "$(line "$deploy_sh" '^mkdir -p "\$evidence"')"
before "deploy.sh gate 5 checks the CIDRs before the apply" "$gate" "$(line "$deploy_sh" 'sc_tf apply')"
# shellcheck disable=SC2016
sc_t_grep "deploy.sh redacts the apply output before printing and saving it" \
  '^sc_tf apply -input=false -no-color "\$plan_file" 2>&1 \| sc_redact_ingress \| tee "\$\{evidence\}/apply\.log"$' "$deploy_sh"
sc_t_grep "cleanup.sh redacts the T1 state list" '^[[:space:]]+sc_tf state list -no-color 2>&1 \| sc_redact_ingress \|\| echo' "$cleanup_sh"
sc_t_eq "cleanup.sh passes every X2/X3 plan and apply through the filter" 4 \
  "$(grep -A1 -E 'sc_tf (plan|apply) ' "$cleanup_sh" | grep -c 'sc_redact_ingress' || true)"
# shellcheck disable=SC2016
sc_t_grep "cleanup.sh redacts the X2 refusal list" '^  printf .%s\\n. "\$x2_deletes" \| sc_redact_ingress \| tee' "$cleanup_sh"
# shellcheck disable=SC2016
req="$(line "$cleanup_sh" '^sc_ingress_preflight false "\$env_tfvars" "\$\{extra_var_files\[@\]\}"$')"
before "cleanup.sh --execute checks the CIDRs before X1 (the first mutation)" "$req" "$(line "$cleanup_sh" '^sc_step "X1 ')"
# shellcheck disable=SC2016
stm="$(line "$cleanup_sh" '^sc_ingress_state_match "\$state_addrs"$')"
before "cleanup.sh compares the variable with the state's rule after the preflight" "$req" "$stm"
before "cleanup.sh compares the variable with the state's rule before X1" "$stm" "$(line "$cleanup_sh" '^sc_step "X1 ')"
before "cleanup.sh compares the variable with the state's rule before the X2 plan" "$stm" "$(line "$cleanup_sh" '^sc_tf plan -input=false')"
# shellcheck disable=SC2016
trp="$(line "$cleanup_sh" '^trap scrub_evidence EXIT$')"
# shellcheck disable=SC2016
before "cleanup.sh sets the evidence scrub trap after creating the evidence directory" \
  "$(line "$cleanup_sh" '^mkdir -p "\$evidence"$')" "$trp"
# shellcheck disable=SC2016
before "cleanup.sh sets the evidence scrub trap before the first evidence file is written" "$trp" \
  "$(line "$cleanup_sh" '^  if sc_tf init ')"
# shellcheck disable=SC2016
sc_t_grep "the trap scrubs every evidence .log and .txt file" '^  for f in "\$evidence"/\*\.log "\$evidence"/\*\.txt; do$' "$cleanup_sh"
# shellcheck disable=SC2016
scr="$(line "$deploy_sh" '^sc_ingress_scrub_file "\$\{evidence\}/apply\.log" \|\|$')"
before "deploy.sh scrubs apply.log after the apply" "$(line "$deploy_sh" 'sc_tf apply')" "$scr"
before "deploy.sh scrubs apply.log before the apply-failure exit" "$scr" "$(line "$deploy_sh" 'write_record "APPLY_FAILED"')"
# shellcheck disable=SC2016
sc_t_eq "no script other than the library expands TF_VAR_ingress_allowed_cidrs" "" \
  "$(grep -nE '\$\{?TF_VAR_ingress_allowed_cidrs' "${R}"/scripts/*.sh "${R}"/scripts/lib/*.sh | grep -v '^[^:]*/scripts/lib/ingress\.sh:' |
    grep -vE '^[^:]*:[0-9]+:[[:space:]]*#' || true)"

echo "== sc_ingress_address_locations (run-experiment.sh query-set leak scan; Phase 15 WO117, agent-report-139)"
loc_dir="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-ingress-loc.XXXXXX")"
la="${loc_dir}/a.jsonl"
lb="${loc_dir}/b.jsonl"
printf '%s\n' '{"x":"from 198.51.100.23 today"}' '{"x":"198.51.100.230 is longer"}' '{"x":"1198.51.100.23 too"}' \
  '{"x":"198.51.100.23"}' '{"x":"version 1.2.3.4"}' >"$la"
printf '%s\n' '{"x":"none"}' '{"x":"net 203.0.113.0, mask 24"}' >"$lb"
loc() { sc_ingress_address_locations "$@" | sed "s|^${loc_dir}/||" | tr '\n' ' ' | sed 's/ $//'; }
# Each block runs in a subshell (its variable stays local); its counts do not reach this shell, so
# the block's result is reported once more here by its exit code.
if (
  f0="$SC_T_FAILS"
  # shellcheck disable=SC2030 # local to this subshell on purpose
  export TF_VAR_ingress_allowed_cidrs='["198.51.100.23/32", "203.0.113.0/24"]'
  sc_t_eq "every line with a whole address of either CIDR, as file:line; longer numbers do not match" "a.jsonl:1 a.jsonl:4 b.jsonl:2" "$(loc "$la" "$lb")"
  out="$(sc_ingress_address_locations "$la" "$lb" 2>&1)"
  if grep -qE '198\.51|203\.0' <<<"$out"; then sc_t_fail "no address is printed"; else sc_t_pass "no address is printed"; fi
  sc_t_eq "no file: nothing" "" "$(loc)"
  sc_t_eq "a missing file: nothing for it (the caller fails closed on unreadable files)" "a.jsonl:1 a.jsonl:4" "$(loc "$la" "${loc_dir}/absent")"
  ((SC_T_FAILS == f0))
); then
  sc_t_pass "sc_ingress_address_locations with the variable set"
else
  sc_t_fail "sc_ingress_address_locations with the variable set (see above)"
fi
if (
  f0="$SC_T_FAILS"
  unset TF_VAR_ingress_allowed_cidrs
  sc_t_eq "unset: nothing" "" "$(loc "$la" "$lb")"
  # shellcheck disable=SC2031 # local to this subshell on purpose
  export TF_VAR_ingress_allowed_cidrs='[]'
  sc_t_eq "an empty list: nothing" "" "$(loc "$la" "$lb")"
  ((SC_T_FAILS == f0))
); then
  sc_t_pass "sc_ingress_address_locations with the variable unset or empty"
else
  sc_t_fail "sc_ingress_address_locations with the variable unset or empty (see above)"
fi
rm -rf -- "$loc_dir"

sc_t_done test-ingress-cidrs

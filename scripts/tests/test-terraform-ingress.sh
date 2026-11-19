#!/usr/bin/env bash
# Terraform checks of the allowed client CIDRs (Phase 14 repair 27; variables.tf
# ingress_allowed_cidrs, network.tf alb_https, locals.tf toggle guards). Owner: infra-engineer.
#
#   T1 static: the variable is declared sensitive; the ALB rule's for_each is
#      nonsensitive(toset(var.ingress_allowed_cidrs)) and its cidr_ipv4 is each.value (the key
#      and the attribute marks of the deployed rule); no output, local or other resource reads
#      the variable; no committed environment file assigns it.
#   T2 rules: infra/terraform/tests/ingress_cidrs.tftest.hcl, a plan with a MOCKED AWS provider
#      (no credentials, no AWS call, no state), passes with environments/course.tfvars: the
#      variable is sensitive, the rule stays keyed by the CIDR string with an unmarked cidr_ipv4,
#      the toggle guard refuses enable_ingress with an empty list, ingress off accepts it, and
#      the validation still refuses 0.0.0.0/0. Every CIDR there is an RFC 5737 documentation
#      range.
#   T3 mutation: in a private copy, cidr_ipv4 is marked sensitive (the variant that would plan a
#      sensitivity-only update of the deployed rule); the same test must then fail.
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
TEST_FILE="tests/ingress_cidrs.tftest.hcl"
# shellcheck source=scripts/tests/lib/terraform-copy.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/terraform-copy.sh"
sc_tf_select_cache

# block <file> <start-regex>: the lines from the first match up to the first line that is "}".
block() { awk -v s="$1" '$0 ~ s { on = 1 } on { print } on && /^}$/ { exit }' "$2"; }

echo "T1 static checks"
var_block="$(block '^variable "ingress_allowed_cidrs" [{]' "${TF_ROOT}/variables.tf")"
sc_t_grep "the variable is declared" '^variable "ingress_allowed_cidrs" \{' <(printf '%s\n' "$var_block")
sc_t_grep "the variable is sensitive" '^[[:space:]]+sensitive[[:space:]]+=[[:space:]]+true$' <(printf '%s\n' "$var_block")
rule_block="$(block '^resource "aws_vpc_security_group_ingress_rule" "alb_https" [{]' "${TF_ROOT}/network.tf")"
sc_t_grep "the ALB rule keys by the CIDR string (unmarked set)" \
  '^[[:space:]]+for_each[[:space:]]+=[[:space:]]+nonsensitive\(toset\(var\.ingress_allowed_cidrs\)\)$' <(printf '%s\n' "$rule_block")
sc_t_grep "the ALB rule's cidr_ipv4 is the key" '^[[:space:]]+cidr_ipv4[[:space:]]+=[[:space:]]+each\.value$' <(printf '%s\n' "$rule_block")
readers="$(grep -n 'var\.ingress_allowed_cidrs' "${TF_ROOT}"/*.tf | grep -v '^[^:]*:[0-9]*:[[:space:]]*#' |
  grep -vE '^[^:]*/(variables|network|locals)\.tf:' || true)"
sc_t_eq "no other file reads var.ingress_allowed_cidrs (no output can print it)" "" "$readers"
sc_t_eq "network.tf reads it only in the rule's for_each" 1 \
  "$(grep -v '^[[:space:]]*#' "${TF_ROOT}/network.tf" | grep -c 'var\.ingress_allowed_cidrs' || true)"
sc_t_eq "locals.tf reads it only in the toggle guard" 1 \
  "$(grep -v '^[[:space:]]*#' "${TF_ROOT}/locals.tf" | grep -c 'length(var\.ingress_allowed_cidrs) > 0' || true)"
assigns="$(git -C "$R" ls-files -- 'infra/terraform/environments/*.tfvars' | while IFS= read -r f; do
  grep -HnE '^[[:space:]]*ingress_allowed_cidrs[[:space:]]*=' "${R}/${f}" || true
done)"
sc_t_eq "no committed environment file assigns ingress_allowed_cidrs" "" "$assigns"

echo "T2 ingress CIDR rules (terraform test, mocked AWS provider)"
copy="$(infra_copy good)"
sc_t_grep "the allowlist includes the ingress test" '^infra/terraform/tests/ingress_cidrs\.tftest\.hcl$' <(infra_files)
log="${SC_T_TMP}/test-good.log"
rc=0
tf_test "$copy" "$log" "$TEST_FILE" course.tfvars || rc=$?
if [[ "$rc" -eq 0 ]] && grep -Eq '^Success! 5 passed, 0 failed\.$' "$log"; then
  sc_t_pass "ingress_cidrs.tftest.hcl passes with course.tfvars: $(grep -E '^Success!' "$log")"
else
  sc_t_fail "ingress_cidrs.tftest.hcl with course.tfvars (exit ${rc})"
  cat "$log"
fi

echo "T3 mutation: a sensitive cidr_ipv4 fails the test"
copy="$(infra_copy mutated)"
net="${copy}/terraform/network.tf"
awk '/^resource "aws_vpc_security_group_ingress_rule" "alb_https" \{/ { on = 1 }
     on && /^[[:space:]]+cidr_ipv4[[:space:]]+=[[:space:]]+each\.value$/ { sub(/each\.value$/, "sensitive(each.value)"); on = 0 }
     { print }' "$net" >"${net}.new"
mv -- "${net}.new" "$net"
if grep -Eq '^[[:space:]]+cidr_ipv4[[:space:]]+=[[:space:]]+sensitive\(each\.value\)$' "$net"; then
  sc_t_pass "mutation applied to the private copy of network.tf"
  log="${SC_T_TMP}/test-mutated.log"
  rc=0
  tf_test "$copy" "$log" "$TEST_FILE" course.tfvars || rc=$?
  if [[ "$rc" -ne 0 && "$rc" -ne 99 ]] && grep -Fq 'cidr_ipv4 must stay unmarked' "$log"; then
    sc_t_pass "the sensitive cidr_ipv4 fails the test (exit ${rc})"
  else
    sc_t_fail "the sensitive cidr_ipv4 did not fail the test as expected (exit ${rc})"
    cat "$log"
  fi
else
  sc_t_fail "mutation not applied (the rule's cidr_ipv4 line changed; update this test)"
fi

sc_t_done "test-terraform-ingress"

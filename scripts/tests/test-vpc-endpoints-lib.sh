#!/usr/bin/env bash
# Offline self-test of scripts/lib/vpc-endpoints.sh (cleanup inventory T7, Phase 14 repair 15)
# against the stub aws. Owner: infra-engineer. Sources the libraries only; never executes a gated
# script, and only reads cleanup.sh (grep) to check the wiring.
#
# Review finding 3 (repair 14): the interface endpoint that EMR creates in the stack VPC (tag
# Name = emr-service-vpce) is outside Terraform and was not in the cleanup dry-run inventory, so a
# later destroy could fail with DependencyViolation and the endpoint could keep billing. Checks:
#   V1 the stack VPC is located by its Terraform tags (Name, Project, Environment) and the
#      endpoints are read with the vpc-id filter; only ec2 describe-vpcs and describe-vpc-endpoints
#      are called;
#   V2 a Terraform-managed endpoint (ManagedBy = terraform, Project, Environment) is "terraform";
#      the EMR endpoint is NOT-TERRAFORM and EMR-CREATED; an endpoint tagged for another
#      environment is NOT-TERRAFORM; the counts and the cleanup note are printed;
#   V3 no VPC: "absent" and no endpoint call; only Terraform endpoints: no note; failed or
#      unreadable calls are reported and the function still returns 0; malformed names skip T7;
#   V4 wiring: cleanup.sh sources the library, its inventory calls sc_vpce_inventory under a T7
#      heading, its header documents T7 and keeps the dry-run grammar, and every ec2 call of
#      cleanup.sh and its libraries is a read (describe-vpcs, describe-vpc-endpoints);
#   V5 (Phase 14 repair 16, review finding 3) EMR-CREATED forces NOT-TERRAFORM whatever the tags:
#      an EMR service endpoint (aws.api.<region>.emr-service-cell01) that carries copied stack tags
#      (ManagedBy = terraform, Project, Environment) and an endpoint named emr-service-vpce with
#      those tags are both "NOT-TERRAFORM EMR-CREATED" and counted as foreign; an endpoint with the
#      stack tags but a service name outside com.amazonaws. is NOT-TERRAFORM; network.tf creates
#      only com.amazonaws.<region>.* endpoints (tripwire for the prefix rule);
#   M  mutations, each in a copy of the library: M1 ignoring the ManagedBy tag lets the endpoint
#      that has this stack's Project and Environment tags but no ManagedBy = terraform pass as
#      "terraform" (V2 bites); M2 dropping the EMR-CREATED override lets the endpoint named
#      emr-service-vpce (stack tags, com.amazonaws. service) pass as "terraform EMR-CREATED" (V5
#      bites; the aws.api. EMR endpoint stays NOT-TERRAFORM through the prefix rule as well); M3 dropping the com.amazonaws. prefix
#      rule lets the foreign-service endpoint pass as "terraform" (V5 bites).
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-vpc-endpoints-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
LIB="${SC_T_REPO}/scripts/lib/vpc-endpoints.sh"
# shellcheck source=scripts/lib/vpc-endpoints.sh
source "$LIB"
# shellcheck source=scripts/tests/lib/aws-calls.sh
source "${SC_T_DIR}/lib/aws-calls.sh"

export STUB_LOG="${SC_T_TMP}/calls.log"
export STUB_FIXTURES="${SC_T_TMP}/fixtures"
mkdir -p "$STUB_FIXTURES"

VPC="vpc-0123456789abcdef0"
tags() { jq -nc --arg p "$1" --arg e "$2" --arg m "$3" --arg n "$4" '[{Key:"Project",Value:$p},{Key:"Environment",Value:$e},{Key:"ManagedBy",Value:$m},{Key:"Name",Value:$n}] | map(select(.Value != ""))'; }
endpoints() {
  jq -nc --argjson s3 "$(tags scholarchain course terraform scholarchain-course-s3)" \
    --argjson emr '[{"Key":"Name","Value":"emr-service-vpce"},{"Key":"for-use-with-amazon-emr-managed-policies","Value":"true"}]' \
    --argjson other "$(tags scholarchain other terraform scholarchain-other-ecr.api)" \
    --argjson nomb "$(tags scholarchain course "" hand-made)" \
    --argjson emrcopy "$(tags scholarchain course terraform scholarchain-course-pipeline)" \
    --argjson emrname "$(tags scholarchain course terraform emr-service-vpce)" \
    --argjson foreign "$(tags scholarchain course terraform scholarchain-course-partner)" '
    {VpcEndpoints: [
      {VpcEndpointId:"vpce-0aaa0000000000001", VpcEndpointType:"Gateway", State:"available", ServiceName:"com.amazonaws.us-east-1.s3", Tags:$s3},
      {VpcEndpointId:"vpce-0bbb0000000000002", VpcEndpointType:"Interface", State:"available", ServiceName:"aws.api.us-east-1.emr-service-cell01", Tags:$emr},
      {VpcEndpointId:"vpce-0ccc0000000000003", VpcEndpointType:"Interface", State:"available", ServiceName:"com.amazonaws.us-east-1.ecr.api", Tags:$other},
      {VpcEndpointId:"vpce-0ddd0000000000004", VpcEndpointType:"Interface", State:"pending", ServiceName:"com.amazonaws.us-east-1.logs", Tags:$nomb},
      {VpcEndpointId:"vpce-0eee0000000000005", VpcEndpointType:"Interface", State:"available", ServiceName:"aws.api.us-east-1.emr-service-cell01", Tags:$emrcopy},
      {VpcEndpointId:"vpce-0fff0000000000006", VpcEndpointType:"Interface", State:"available", ServiceName:"com.amazonaws.us-east-1.elasticmapreduce", Tags:$emrname},
      {VpcEndpointId:"vpce-0abc0000000000007", VpcEndpointType:"Interface", State:"available", ServiceName:"com.example.vpce.us-east-1.vpce-svc-0123456789abcdef0", Tags:$foreign}
    ]}'
}
jq -nc --arg v "$VPC" '{Vpcs: [{VpcId: $v}]}' >"${STUB_FIXTURES}/ec2-describe-vpcs.json"
endpoints >"${STUB_FIXTURES}/ec2-describe-vpc-endpoints.json"

# inv <library> [project env]: runs sc_vpce_inventory from <library> in a subshell; sets rc, out.
inv() {
  local lib="$1"
  : >"$STUB_LOG"
  set +e
  out="$(
    # shellcheck source=/dev/null
    source "$lib"
    sc_vpce_inventory "${2:-scholarchain}" "${3:-course}" 2>&1
  )"
  rc=$?
  set -e
}
line_of() { grep -F "$1" <<<"$out" || true; }

echo "== V1 and V2: the stack VPC's endpoints, Terraform's and the others"
inv "$LIB"
sc_t_eq "returns 0" 0 "$rc"
sc_t_eq "the VPC is located by Name, Project and Environment tags" "1" \
  "$(grep -c "^aws --no-cli-pager --output json ec2 describe-vpcs --filters Name=tag:Name\\\\,Values=scholarchain-course-vpc Name=tag:Project\\\\,Values=scholarchain Name=tag:Environment\\\\,Values=course$" "$STUB_LOG" || true)"
sc_t_eq "the endpoints are read with the vpc-id filter" "1" \
  "$(grep -c "^aws --no-cli-pager --output json ec2 describe-vpc-endpoints --filters Name=vpc-id\\\\,Values=${VPC}$" "$STUB_LOG" || true)"
sc_t_eq "exactly two AWS calls" 2 "$(wc -l <"$STUB_LOG" | tr -d ' ')"
sc_t_grep "the VPC heading" "^### ${VPC} \\(scholarchain-course-vpc\\)$" <(printf '%s\n' "$out")
sc_t_eq "the S3 gateway endpoint is Terraform's" \
  $'vpce-0aaa0000000000001\tGateway\tavailable\tcom.amazonaws.us-east-1.s3\tName=scholarchain-course-s3\tterraform' "$(line_of vpce-0aaa)"
sc_t_eq "the EMR endpoint is NOT-TERRAFORM and EMR-CREATED" \
  $'vpce-0bbb0000000000002\tInterface\tavailable\taws.api.us-east-1.emr-service-cell01\tName=emr-service-vpce\tNOT-TERRAFORM EMR-CREATED' "$(line_of vpce-0bbb)"
sc_t_grep "an endpoint tagged for another environment is NOT-TERRAFORM" $'^vpce-0ccc0000000000003\t.*\tNOT-TERRAFORM$' <(printf '%s\n' "$out")
sc_t_grep "an endpoint without ManagedBy = terraform is NOT-TERRAFORM" $'^vpce-0ddd0000000000004\t.*\tName=hand-made\tNOT-TERRAFORM$' <(printf '%s\n' "$out")
sc_t_grep "the counts (V5 endpoints included)" '^endpoints: 7; not managed by Terraform: 6$' <(printf '%s\n' "$out")
sc_t_grep "the cleanup note names DependencyViolation and the open human decision" \
  '^NOTE: the destroy \(X3\) does not remove the NOT-TERRAFORM endpoints.*DependencyViolation.*separate human decision\.$' <(printf '%s\n' "$out")

echo "== V5: EMR-CREATED forces NOT-TERRAFORM; only com.amazonaws. services can be Terraform's"
sc_t_eq "an EMR service endpoint with copied stack tags is NOT-TERRAFORM EMR-CREATED" \
  $'vpce-0eee0000000000005\tInterface\tavailable\taws.api.us-east-1.emr-service-cell01\tName=scholarchain-course-pipeline\tNOT-TERRAFORM EMR-CREATED' "$(line_of vpce-0eee)"
sc_t_eq "an endpoint named emr-service-vpce with stack tags is NOT-TERRAFORM EMR-CREATED" \
  $'vpce-0fff0000000000006\tInterface\tavailable\tcom.amazonaws.us-east-1.elasticmapreduce\tName=emr-service-vpce\tNOT-TERRAFORM EMR-CREATED' "$(line_of vpce-0fff)"
sc_t_grep "an endpoint with stack tags but a service outside com.amazonaws. is NOT-TERRAFORM" \
  $'^vpce-0abc0000000000007\t.*\tName=scholarchain-course-partner\tNOT-TERRAFORM$' <(printf '%s\n' "$out")
sc_t_eq "no line is marked both terraform and EMR-CREATED" "" "$(grep -E $'\tterraform EMR-CREATED$' <<<"$out" || true)"
# Tripwire for the prefix rule: every service_name in network.tf is com.amazonaws.<region>.*.
NET_TF="${SC_T_REPO}/infra/terraform/network.tf"
# shellcheck disable=SC2016 # ${local.region} is Terraform interpolation text, not a shell expansion
TF_PREFIX='"com.amazonaws.${local.region}.'
sc_t_eq "network.tf has 3 service_name lines, all com.amazonaws.<region>.*" "3 0" \
  "$(grep -cE '^[[:space:]]+service_name[[:space:]]*=' "$NET_TF" || true) $(grep -E '^[[:space:]]+service_name[[:space:]]*=' "$NET_TF" | grep -cvF "$TF_PREFIX" || true)"

echo "== V3: absent, Terraform-only, failures, malformed names"
jq -nc '{Vpcs: []}' >"${STUB_FIXTURES}/ec2-describe-vpcs.json"
inv "$LIB"
sc_t_eq "no VPC: the absent line only" "scholarchain-course-vpc (absent: no VPC, so no endpoint)" "$out"
sc_t_eq "no VPC: no describe-vpc-endpoints call" 0 "$(grep -c 'describe-vpc-endpoints' "$STUB_LOG" || true)"
jq -nc --arg v "$VPC" '{Vpcs: [{VpcId: $v}]}' >"${STUB_FIXTURES}/ec2-describe-vpcs.json"
endpoints | jq -c '{VpcEndpoints: [.VpcEndpoints[0]]}' >"${STUB_FIXTURES}/ec2-describe-vpc-endpoints.json"
inv "$LIB"
sc_t_grep "only Terraform endpoints: counted" '^endpoints: 1; not managed by Terraform: 0$' <(printf '%s\n' "$out")
sc_t_nogrep "only Terraform endpoints: no note" "NOTE:" <(printf '%s\n' "$out")
STUB_FAIL_OP="ec2 describe-vpcs" inv "$LIB"
sc_t_eq "describe-vpcs fails: reported, returns 0" "0 (ec2 describe-vpcs failed)" "${rc} $(grep -v '^stub aws' <<<"$out")"
STUB_FAIL_OP="ec2 describe-vpc-endpoints" inv "$LIB"
sc_t_grep "describe-vpc-endpoints fails: reported" "^\\(ec2 describe-vpc-endpoints failed for ${VPC}\\)$" <(printf '%s\n' "$out")
sc_t_eq "describe-vpc-endpoints fails: returns 0" 0 "$rc"
printf 'not json' >"${STUB_FIXTURES}/ec2-describe-vpc-endpoints.json"
inv "$LIB"
sc_t_grep "unreadable endpoints output: reported" "^\\(ec2 describe-vpc-endpoints returned unreadable output for ${VPC}\\)$" <(printf '%s\n' "$out")
sc_t_eq "unreadable endpoints output: returns 0" 0 "$rc"
inv "$LIB" scholarchain 'Course;x'
sc_t_eq "a malformed environment name skips T7 without a call" "0 (project or environment name is malformed: T7 skipped) 0" \
  "${rc} ${out} $(wc -l <"$STUB_LOG" | tr -d ' ')"

echo "== V4: cleanup.sh wiring (read only)"
cleanup="${SC_T_REPO}/scripts/cleanup.sh"
# shellcheck disable=SC2016 # literal shell text in the patterns
sc_t_grep "cleanup.sh sources scripts/lib/vpc-endpoints.sh" '^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/vpc-endpoints\.sh"$' "$cleanup"
# shellcheck disable=SC2016
sc_t_grep "the inventory calls sc_vpce_inventory with the project and environment" '^[[:space:]]+sc_vpce_inventory "\$project" "\$env_name"$' "$cleanup"
sc_t_grep "the inventory has the T7 heading" '^[[:space:]]+echo "## T7 VPC endpoints in the stack VPC' "$cleanup"
# The awk program is kept apart from the cleanup.sh path (test-script-docs.sh copy tripwire).
in_inventory='/^inventory\(\) \{/ { on = 1 } on && /sc_vpce_inventory/ { found = 1 } on && /^  \} \| /{ print (found ? "yes" : "no"); exit }'
sc_t_eq "the T7 call is inside the inventory block (before the block's closing pipe)" "yes" \
  "$(awk "$in_inventory" "$cleanup")"
sc_t_grep "the header documents T7" '^#   T7 the VPC endpoints in the stack VPC' "$cleanup"
sc_t_grep "the header still documents the dry-run grammar" '^#   scripts/cleanup\.sh --env course --dry-run$' "$cleanup"
sc_t_grep "the header lists the two ec2 read calls" '^# list-hosted-zones-by-name and list-resource-record-sets, ec2 describe-vpcs and$' "$cleanup"
cleanup_files=("$cleanup")
while IFS= read -r lib; do
  cleanup_files+=("${SC_T_REPO}/scripts/${lib}")
done < <(grep -oE 'lib/[a-z0-9-]+\.sh' "$cleanup" | LC_ALL=C sort -u)
if ec2_ops="$(sc_t_aws_ops_read_only 'ec2' "${cleanup_files[@]}")"; then
  sc_t_eq "every ec2 call of cleanup.sh and its libraries is one of the two reads" \
    "ec2 describe-vpc-endpoints;ec2 describe-vpcs;" "$(tr '\n' ';' <<<"$ec2_ops")"
else
  sc_t_fail "every ec2 call of cleanup.sh and its libraries is a read (found: $(tr '\n' ';' <<<"${ec2_ops:-none}"))"
fi
sc_t_nogrep "the library makes no delete call" "delete-vpc-endpoints" "$LIB"

echo "== M: mutations of copies of the library"
endpoints >"${STUB_FIXTURES}/ec2-describe-vpc-endpoints.json"
mut="${SC_T_TMP}/vpc-endpoints-mutated.sh"
# shellcheck disable=SC2016 # $tags is jq text in the library, not a shell expansion
sed 's/\$tags\.ManagedBy == "terraform" and //' "$LIB" >"$mut"
if ! grep -q 'ManagedBy == "terraform"' "$mut"; then
  inv "$mut"
  if grep -Eq $'^vpce-0ddd0000000000004\t.*\tNOT-TERRAFORM$' <<<"$out"; then
    sc_t_fail "M1 without the ManagedBy check the hand-made endpoint is still NOT-TERRAFORM (the V2 check would not bite)"
  else
    sc_t_pass "M1 without the ManagedBy check the hand-made endpoint passes as terraform, so V2 bites"
  fi
else
  sc_t_fail "M1 not applied (the ManagedBy test in the library changed; update this test)"
fi

mut2="${SC_T_TMP}/vpc-endpoints-mutated-2.sh"
# shellcheck disable=SC2016 # $emr is jq text in the library, not a shell expansion
sed 's/(\$emr | not) and //' "$LIB" >"$mut2"
# shellcheck disable=SC2016 # as above
if ! grep -qF '($emr | not)' "$mut2"; then
  inv "$mut2"
  if [[ "$(line_of vpce-0fff)" == *$'\tterraform EMR-CREATED' ]]; then
    sc_t_pass "M2 without the EMR-CREATED override the emr-service-vpce endpoint with stack tags and a com.amazonaws. service passes as terraform, so V5 bites (the aws.api. EMR endpoint stays NOT-TERRAFORM through the prefix rule, defence in depth)"
  else
    sc_t_fail "M2 without the EMR-CREATED override the emr-service-vpce endpoint is still NOT-TERRAFORM (V5 would not bite): $(line_of vpce-0fff)"
  fi
else
  sc_t_fail "M2 not applied (the EMR-CREATED override in the library changed; update this test)"
fi

mut3="${SC_T_TMP}/vpc-endpoints-mutated-3.sh"
sed 's/ and ((.ServiceName \/\/ "") | startswith("com.amazonaws."))//' "$LIB" >"$mut3"
if ! grep -qF 'startswith("com.amazonaws.")' "$mut3"; then
  inv "$mut3"
  if [[ "$(line_of vpce-0abc)" == *$'\tterraform' ]]; then
    sc_t_pass "M3 without the com.amazonaws. prefix rule the foreign-service endpoint passes as terraform, so V5 bites"
  else
    sc_t_fail "M3 without the prefix rule the foreign-service endpoint is still NOT-TERRAFORM (V5 would not bite): $(line_of vpce-0abc)"
  fi
else
  sc_t_fail "M3 not applied (the com.amazonaws. prefix rule in the library changed; update this test)"
fi

sc_t_done test-vpc-endpoints-lib

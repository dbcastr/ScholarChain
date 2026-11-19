#!/usr/bin/env bash
# Offline self-tests of scripts/lib/api-hostname.sh against the stub aws. Owner: infra-engineer.
# Sources the libraries only; never executes a gated script (review-report-01 finding 1: the
# deploy gate 5 branches and the cleanup T6 inventory had no test).
#
#   - sc_api_smoke_inputs (deploy.sh gate 5): the base URL taken from the plan's api_base_url,
#     exit 23 when the output is missing, exit 11 when SCHOLARCHAIN_API_BASE_URL differs or the key
#     is missing, exit 2 for a malformed URL, nothing required with services or ingress off, and
#     the key never printed;
#   - sc_tfvar_dns_name (cleanup T6): the last assignment across the variable files wins, an
#     explicit "" clears, comments, indented lines, longer names and unsafe values do not count;
#   - sc_api_dns_inventory (cleanup T6): the certificate and record filters on stub JSON, the
#     public zone chosen over a private one of the same name, the zone ID passed without its
#     /hostedzone/ prefix, failed calls reported without stopping, and no call when unset.
#
# SC_T_API_HOSTNAME_LIB may name another copy of the library (mutation checks: a deliberately
# broken copy in a scratch directory must make this test fail). It changes only which file is
# sourced, prints OVERRIDE ACTIVE (harness sc_t_lib_override), and is refused by
# run-script-tests.sh and unset by check.sh, so it never reaches gate G9; the stub isolation of
# the harness still applies.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_lib_override SC_T_API_HOSTNAME_LIB "${SC_T_REPO}/scripts/lib/api-hostname.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-api-hostname-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/api-hostname.sh
source "$SC_T_LIB"

export STUB_LOG="${SC_T_TMP}/calls.log"
export STUB_FIXTURES="${SC_T_TMP}/fixtures"
mkdir -p "$STUB_FIXTURES"
: >"$STUB_LOG"

KEY="StubSmokeKey_0123456789abcdefghijklmnopqrstuvwxyz"
URL="https://api.example.org"

# plan <services> <ingress> [api_base_url]: a minimal `terraform show -json` document.
plan() {
  jq -nc --argjson s "$1" --argjson i "$2" --arg u "${3:-}" '
    {variables: {enable_services: {value: $s}, enable_ingress: {value: $i}},
     planned_values: {outputs: (if $u == "" then {} else {api_base_url: {value: $u, sensitive: false}} end)}}'
}

# smoke <plan-json>: runs sc_api_smoke_inputs in a subshell; sets rc, out (stdout and stderr) and
# ok (the URL named by the success message "smoke-test inputs present (... base URL <url> from the
# plan)", empty when there is none). The function sets no variable (review-report-03 finding 3).
smoke() {
  set +e
  out="$( (sc_api_smoke_inputs "$1") 2>&1)"
  rc=$?
  set -e
  ok="$(sed -n 's/^    \[test-api-hostname-lib\] smoke-test inputs present (API key value not printed; base URL \(.*\) from the plan)$/\1/p' <<<"$out")"
}

echo "== deploy gate 5: smoke-test inputs from the approved plan (sc_api_smoke_inputs)"
export SCHOLARCHAIN_SMOKE_API_KEY="$KEY"
unset SCHOLARCHAIN_API_BASE_URL
smoke "$(plan true true "$URL")"
sc_t_eq "services and ingress on: passes" 0 "$rc"
sc_t_eq "the success message names the plan's api_base_url output" "$URL" "$ok"
sc_t_eq "the success message is the only output" 1 "$(wc -l <<<"$out" | tr -d ' ')"
sc_t_nogrep "the API key is never printed" "$KEY" <(printf '%s' "$out")

SCHOLARCHAIN_API_BASE_URL="$URL" smoke "$(plan true true "$URL")"
sc_t_eq "SCHOLARCHAIN_API_BASE_URL equal to the output: passes" 0 "$rc"

SCHOLARCHAIN_API_BASE_URL="https://api.other.example" smoke "$(plan true true "$URL")"
sc_t_eq "SCHOLARCHAIN_API_BASE_URL different from the output: exit 11" 11 "$rc"
sc_t_grep "the refusal names both URLs" 'api\.other\.example.*differs from the plan.s api_base_url \(https://api\.example\.org\)' <(printf '%s\n' "$out")

smoke "$(plan true true)"
sc_t_eq "services and ingress on, no api_base_url output: exit 23" 23 "$rc"
sc_t_grep "the refusal says the output is missing" 'has no api_base_url output' <(printf '%s\n' "$out")

smoke "$(plan true true "http://api.example.org")"
sc_t_eq "a malformed api_base_url output (http): exit 2" 2 "$rc"
smoke "$(plan true true "https://api.example.org/v1")"
sc_t_eq "a malformed api_base_url output (path): exit 2" 2 "$rc"

SCHOLARCHAIN_SMOKE_API_KEY="" smoke "$(plan true true "$URL")"
sc_t_eq "services and ingress on, no API key: exit 11" 11 "$rc"
SCHOLARCHAIN_SMOKE_API_KEY="short" smoke "$(plan true true "$URL")"
sc_t_eq "services and ingress on, malformed API key: exit 11" 11 "$rc"

SCHOLARCHAIN_SMOKE_API_KEY="" SCHOLARCHAIN_API_BASE_URL="https://x.example" smoke "$(plan true false)"
sc_t_eq "ingress off: nothing is required (exit 0)" 0 "$rc"
sc_t_eq "ingress off: nothing is printed (no success message)" "" "$out"
SCHOLARCHAIN_SMOKE_API_KEY="" smoke "$(plan false true "$URL")"
sc_t_eq "services off: nothing is required (exit 0)" 0 "$rc"
sc_t_eq "services off: nothing is printed (no success message)" "" "$out"
smoke '{"variables":'
sc_t_eq "unreadable plan JSON: exit 23" 23 "$rc"
sc_t_eq "gate 5 makes no AWS call" 0 "$(wc -l <"$STUB_LOG" | tr -d ' ')"

echo "== cleanup T6: names from the variable files (sc_tfvar_dns_name)"
v1="${SC_T_TMP}/course.tfvars"
v2="${SC_T_TMP}/extra.tfvars"
v3="${SC_T_TMP}/clear.tfvars"
v4="${SC_T_TMP}/unsafe.tfvars"
cat >"$v1" <<'EOF'
# api_domain_name = "commented.example.org"
api_hosted_zone_name="example.org"
api_domain_name      = "api.example.org"
api_domain_name_extra = "longer-name.example.org"
  api_domain_name = "indented.example.org"
EOF
printf 'api_domain_name = "api2.example.org" # a trailing comment\n' >"$v2"
printf 'api_domain_name = ""\n' >"$v3"
printf 'api_domain_name = "API.Example.org"\napi_hosted_zone_name = "a b"\n' >"$v4"
sc_t_eq "one file: the unindented assignment" "api.example.org" "$(sc_tfvar_dns_name api_domain_name "$v1")"
sc_t_eq "one file: the zone without spaces around =" "example.org" "$(sc_tfvar_dns_name api_hosted_zone_name "$v1")"
sc_t_eq "a later file wins (trailing comment allowed)" "api2.example.org" "$(sc_tfvar_dns_name api_domain_name "$v1" "$v2")"
sc_t_eq "a later explicit empty value clears it, as in Terraform" "" "$(sc_tfvar_dns_name api_domain_name "$v1" "$v2" "$v3")"
sc_t_eq "a later file without the variable keeps the value" "example.org" "$(sc_tfvar_dns_name api_hosted_zone_name "$v1" "$v2")"
sc_t_eq "an unsafe value is ignored (the earlier value stands)" "api.example.org" "$(sc_tfvar_dns_name api_domain_name "$v1" "$v4")"
sc_t_eq "an unsafe zone value is ignored" "example.org" "$(sc_tfvar_dns_name api_hosted_zone_name "$v1" "$v4")"
sc_t_eq "unset: empty" "" "$(sc_tfvar_dns_name region "$v1" "$v2")"
v5="${SC_T_TMP}/twice.tfvars"
printf 'api_domain_name = "first.example.org"\napi_domain_name = "second.example.org"\n' >"$v5"
sc_t_eq "two assignments in one file: the last one (Terraform itself refuses the file)" "second.example.org" "$(sc_tfvar_dns_name api_domain_name "$v5")"
sc_t_eq "an earlier file does not override a later one" "api.example.org" "$(sc_tfvar_dns_name api_domain_name "$v2" "$v1")"
set +e
(sc_tfvar_dns_name 'api.*' "$v1") >/dev/null 2>&1
rc=$?
set -e
sc_t_eq "a variable name outside [a-z0-9_]: exit 2" 2 "$rc"
set +e
(sc_tfvar_dns_name api_domain_name "${SC_T_TMP}/missing.tfvars") >/dev/null 2>&1
rc=$?
set -e
sc_t_eq "a missing variable file: exit 11" 11 "$rc"

echo "== cleanup T6: certificate and records inventory (sc_api_dns_inventory)"
cat >"${STUB_FIXTURES}/acm-list-certificates.json" <<'EOF'
{"CertificateSummaryList": [
  {"CertificateArn": "arn:aws:acm:us-east-1:111111111111:certificate/aaa", "DomainName": "api.example.org", "Status": "ISSUED", "InUse": true},
  {"CertificateArn": "arn:aws:acm:us-east-1:111111111111:certificate/bbb", "DomainName": "other.example.org", "Status": "ISSUED", "InUse": false},
  {"CertificateArn": "arn:aws:acm:us-east-1:111111111111:certificate/ccc", "DomainName": "api.example.org", "Status": "PENDING_VALIDATION", "InUse": false},
  {"CertificateArn": "arn:aws:acm:us-east-1:111111111111:certificate/ddd", "DomainName": "xapi.example.org", "Status": "ISSUED", "InUse": true}
]}
EOF
cat >"${STUB_FIXTURES}/route53-list-hosted-zones-by-name.json" <<'EOF'
{"HostedZones": [
  {"Id": "/hostedzone/ZPRIVATE0001", "Name": "example.org.", "Config": {"PrivateZone": true}},
  {"Id": "/hostedzone/ZPUBLIC00001", "Name": "example.org.", "Config": {"PrivateZone": false}},
  {"Id": "/hostedzone/ZNOTEXAMPLE1", "Name": "notexample.org.", "Config": {"PrivateZone": false}}
], "DNSName": "example.org", "IsTruncated": false, "MaxItems": "100"}
EOF
cat >"${STUB_FIXTURES}/route53-list-resource-record-sets.json" <<'EOF'
{"ResourceRecordSets": [
  {"Name": "example.org.", "Type": "NS"},
  {"Name": "example.org.", "Type": "SOA"},
  {"Name": "api.example.org.", "Type": "A", "AliasTarget": {"DNSName": "stub-alb.us-east-1.elb.amazonaws.com.", "EvaluateTargetHealth": true}},
  {"Name": "_0123abcd.api.example.org.", "Type": "CNAME"},
  {"Name": "xapi.example.org.", "Type": "A"},
  {"Name": "www.example.org.", "Type": "CNAME"}
]}
EOF
TAB=$'\t'
inv="${SC_T_TMP}/t6.txt"
: >"$STUB_LOG"
sc_api_dns_inventory api.example.org example.org >"$inv" 2>&1
sc_t_grep "the hostname and the kept zone are named" '^hostname api\.example\.org; zone example\.org \(human-owned' "$inv"
sc_t_grep "certificate aaa (ISSUED, in use) is listed" "^arn:aws:acm:us-east-1:111111111111:certificate/aaa${TAB}ISSUED${TAB}true$" "$inv"
sc_t_grep "certificate ccc (PENDING_VALIDATION) is listed" "^arn:aws:acm:us-east-1:111111111111:certificate/ccc${TAB}PENDING_VALIDATION${TAB}false$" "$inv"
sc_t_eq "only the certificates of the hostname are listed" 2 "$(grep -c '^arn:aws:acm:' "$inv")"
sc_t_grep "the public zone is chosen over the private one" '^zone id ZPUBLIC00001 \(kept\)$' "$inv"
sc_t_grep "the alias A record is listed" "^api\.example\.org\.${TAB}A$" "$inv"
sc_t_grep "the validation CNAME is listed" "^_0123abcd\.api\.example\.org\.${TAB}CNAME$" "$inv"
sc_t_eq "only the hostname's records are listed (not the apex, xapi or www)" 2 "$(grep -cE "${TAB}(A|CNAME|NS|SOA)$" "$inv")"
sc_t_grep "the zone lookup names the zone" 'route53 list-hosted-zones-by-name --dns-name example\.org$' "$STUB_LOG"
sc_t_grep "the record listing gets the bare zone ID" 'route53 list-resource-record-sets --hosted-zone-id ZPUBLIC00001$' "$STUB_LOG"
sc_t_grep "the certificate listing includes every status" 'acm list-certificates --certificate-statuses PENDING_VALIDATION ISSUED INACTIVE EXPIRED VALIDATION_TIMED_OUT REVOKED FAILED$' "$STUB_LOG"
if grep -vE '^aws --no-cli-pager --output json (acm list-certificates|route53 list-hosted-zones-by-name|route53 list-resource-record-sets) ' "$STUB_LOG" | grep -q .; then
  sc_t_fail "T6 makes only the three read calls"
else
  sc_t_pass "T6 makes only the three read calls"
fi

: >"$STUB_LOG"
STUB_FAIL_OP="acm list-certificates" sc_api_dns_inventory api.example.org example.org >"$inv" 2>&1
rc=$?
sc_t_eq "a failed certificate listing does not stop T6 (returns 0)" 0 "$rc"
sc_t_grep "the failed certificate listing is reported" '^\(acm list-certificates failed\)$' "$inv"
sc_t_grep "the records are still listed after it" "^api\.example\.org\.${TAB}A$" "$inv"

STUB_FAIL_OP="route53 list-resource-record-sets" sc_api_dns_inventory api.example.org example.org >"$inv" 2>&1
sc_t_grep "a failed record listing is reported" '^\(route53 list-resource-record-sets failed\)$' "$inv"
STUB_FAIL_OP="route53 list-hosted-zones-by-name" sc_api_dns_inventory api.example.org example.org >"$inv" 2>&1
sc_t_grep "a failed zone lookup is reported" '^\(route53 list-hosted-zones-by-name failed\)$' "$inv"

jq '.HostedZones |= map(select(.Config.PrivateZone))' "${STUB_FIXTURES}/route53-list-hosted-zones-by-name.json" >"${SC_T_TMP}/private-only.json"
cp "${SC_T_TMP}/private-only.json" "${STUB_FIXTURES}/route53-list-hosted-zones-by-name.json"
: >"$STUB_LOG"
sc_api_dns_inventory api.example.org example.org >"$inv" 2>&1
sc_t_grep "only a private zone of that name: no public zone found" '^\(no public hosted zone named example\.org found\)$' "$inv"
sc_t_nogrep "and no record listing is made" "list-resource-record-sets" "$STUB_LOG"

: >"$STUB_LOG"
sc_api_dns_inventory "" example.org >"$inv" 2>&1
sc_t_grep "hostname unset: nothing is managed" '^\(api_domain_name or api_hosted_zone_name is not set' "$inv"
sc_api_dns_inventory "api.example.org'" example.org >"$inv" 2>&1
sc_t_grep "a hostname outside [a-z0-9.-]: T6 skipped" 'is not a lowercase DNS name: T6 skipped' "$inv"
sc_t_eq "unset or unsafe names make no AWS call" 0 "$(wc -l <"$STUB_LOG" | tr -d ' ')"

sc_t_done test-api-hostname-lib

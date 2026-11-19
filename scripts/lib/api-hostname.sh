# shellcheck shell=bash
# API hostname helpers (Phase 14). Owner: infra-engineer. Sourced after scripts/lib/common.sh,
# never executed.
#
#   sc_api_smoke_inputs   the smoke-test inputs of a services+ingress plan (deploy.sh gate 5)
#   sc_tfvar_dns_name     a DNS-name string variable from Terraform variable files (cleanup T6)
#   sc_api_dns_inventory  the API certificate and DNS records, read-only (cleanup T6)
#
# They were inline in deploy.sh and cleanup.sh. They live here so the offline self-tests
# (scripts/tests/test-api-hostname-lib.sh) can run them against the stub aws without executing a
# gated script (review-report-01 finding 1).

# sc_api_smoke_inputs <plan-json>: deploy.sh gate 5, before any mutation. <plan-json> is
# `terraform show -json` of the approved plan. When the plan enables both services and ingress,
# the smoke test's HTTP checks run after the apply, so their inputs must exist now (a missing key
# would otherwise fail verification and trigger a rollback):
#   - SCHOLARCHAIN_SMOKE_API_KEY holds a well-formed API key (exit 11; the value is never printed);
#   - the plan has the api_base_url output (https://<api_domain_name>, the host the
#     Terraform-managed certificate names; exit 23 when missing), well formed (exit 2);
#   - SCHOLARCHAIN_API_BASE_URL, when set, equals that output (exit 11).
# When all hold it prints "smoke-test inputs present (... base URL <url> from the plan)" and
# returns 0. When services or ingress is off nothing is required: it prints nothing and returns
# 0. An unreadable plan JSON exits 23. It sets no variable: deploy.sh only needs the gate, and
# smoke-test.sh reads the base URL from the apply's outputs.json (review-report-03 finding 3).
sc_api_smoke_inputs() {
  local plan_json="$1" flags url
  flags="$(jq -r '[(.variables.enable_services.value // false), (.variables.enable_ingress.value // false)] | map(tostring) | join(",")' <<<"$plan_json")" ||
    sc_die 23 "the approved plan's JSON could not be read"
  [[ "$flags" == "true,true" ]] || return 0
  sc_api_key_ok SCHOLARCHAIN_SMOKE_API_KEY ||
    sc_die 11 "the plan enables services and ingress: SCHOLARCHAIN_SMOKE_API_KEY must hold a well-formed API key (32-512 b64token characters; value not printed)"
  url="$(jq -r '.planned_values.outputs.api_base_url.value // empty' <<<"$plan_json")" ||
    sc_die 23 "the approved plan's JSON could not be read"
  [[ -n "$url" ]] ||
    sc_die 23 "the plan enables services and ingress but has no api_base_url output (set api_domain_name and api_hosted_zone_name, then re-plan)"
  sc_https_base_url "$url"
  if [[ -n "${SCHOLARCHAIN_API_BASE_URL:-}" && "$SCHOLARCHAIN_API_BASE_URL" != "$url" ]]; then
    sc_die 11 "SCHOLARCHAIN_API_BASE_URL (${SCHOLARCHAIN_API_BASE_URL}) differs from the plan's api_base_url (${url}); unset it or make it equal"
  fi
  sc_info "smoke-test inputs present (API key value not printed; base URL ${url} from the plan)"
}

# sc_tfvar_dns_name <variable> <file>...: the value of the string variable <variable> in the
# Terraform variable files, in order; the last assignment wins, as in Terraform (an explicit ""
# in a later file clears an earlier value). Only unindented `name = "value"` lines count (a
# trailing comment is allowed), and only values of [a-z0-9.-] (DNS names as the variable
# validations require them); a line with any other value is ignored. Prints the value (empty when
# unset). Exit 2 for a variable name outside [a-z0-9_], 11 for a missing file.
sc_tfvar_dns_name() {
  local name="$1" f v value=""
  shift
  [[ "$name" =~ ^[a-z][a-z0-9_]*$ ]] || sc_die 2 "sc_tfvar_dns_name: invalid variable name: ${name}"
  for f in "$@"; do
    [[ -f "$f" ]] || sc_die 11 "variable file not found: ${f}"
    # "=" marks a match, so an explicit empty value is told apart from no assignment.
    v="$(sed -n "s/^${name}[[:space:]]*=[[:space:]]*\"\([a-z0-9.-]*\)\"[[:space:]]*\(#.*\)\{0,1\}$/=\1/p" "$f" | tail -n 1)"
    [[ -z "$v" ]] || value="${v#=}"
  done
  printf '%s' "$value"
}

# sc_api_dns_inventory <hostname> <zone>: cleanup inventory T6 (read calls only: acm
# list-certificates, route53 list-hosted-zones-by-name and list-resource-record-sets). Prints the
# ACM certificates whose DomainName is <hostname> (ARN, status, in use), and the records of that
# hostname in the human-owned public zone <zone>: the alias A record (enable_ingress) and the ACM
# validation CNAME (a name ending in .<hostname>.). The zone is only located, never changed.
# Filtering is done with jq on the JSON responses (names passed with --arg, never spliced into a
# query). A failed call prints a "(... failed)" line and the inventory continues; it returns 0.
sc_api_dns_inventory() {
  local host="$1" zone="$2" json zone_id
  if [[ -z "$host" || -z "$zone" ]]; then
    echo "(api_domain_name or api_hosted_zone_name is not set in the variable files: no certificate or DNS record is managed)"
    return 0
  fi
  if [[ ! "$host" =~ ^[a-z0-9.-]{1,253}$ || ! "$zone" =~ ^[a-z0-9.-]{1,253}$ ]]; then
    echo "(api_domain_name or api_hosted_zone_name is not a lowercase DNS name: T6 skipped)"
    return 0
  fi
  echo "hostname ${host}; zone ${zone} (human-owned, outside Terraform: kept)"
  echo "### ACM certificates for ${host} (ARN, status, in use)"
  if json="$(sc_aws acm list-certificates \
    --certificate-statuses PENDING_VALIDATION ISSUED INACTIVE EXPIRED VALIDATION_TIMED_OUT REVOKED FAILED)"; then
    jq -r --arg h "$host" '.CertificateSummaryList[]? | select(.DomainName == $h)
      | [.CertificateArn, .Status, (if .InUse == null then "unknown" else (.InUse | tostring) end)] | @tsv' <<<"$json" ||
      echo "(acm list-certificates returned unreadable output)"
  else
    echo "(acm list-certificates failed)"
  fi
  echo "### records of ${host} in ${zone} (name, type)"
  if ! json="$(sc_aws route53 list-hosted-zones-by-name --dns-name "$zone")"; then
    echo "(route53 list-hosted-zones-by-name failed)"
    return 0
  fi
  zone_id="$(jq -r --arg z "${zone}." 'first(.HostedZones[]? | select(.Name == $z and .Config.PrivateZone == false) | .Id) // empty' <<<"$json")" ||
    zone_id=""
  zone_id="${zone_id##*/}"
  if [[ ! "$zone_id" =~ ^[A-Z0-9]{1,32}$ ]]; then
    echo "(no public hosted zone named ${zone} found)"
    return 0
  fi
  echo "zone id ${zone_id} (kept)"
  if json="$(sc_aws route53 list-resource-record-sets --hosted-zone-id "$zone_id")"; then
    jq -r --arg h "${host}." '.ResourceRecordSets[]? | select(.Name == $h or (.Name | endswith("." + $h)))
      | [.Name, .Type] | @tsv' <<<"$json" ||
      echo "(route53 list-resource-record-sets returned unreadable output)"
  else
    echo "(route53 list-resource-record-sets failed)"
  fi
}

# shellcheck shell=bash
# Allowed client CIDRs of the ALB (Phase 14 repair 27). Owner: infra-engineer. Sourced after
# scripts/lib/common.sh, never executed.
#
# The allowed client CIDR is personal data (the operator's address) and the repository is public,
# so no committed file holds it. Terraform reads it only from the environment variable
# TF_VAR_ingress_allowed_cidrs, an HCL list of quoted IPv4 CIDR strings such as
# '["<address>/32"]' (infra/terraform/variables.tf ingress_allowed_cidrs, sensitive = true).
# The ALB rule keys its instances by the CIDR string (network.tf), so Terraform prints the value in
# the instance address. These helpers keep it out of every file the scripts write:
#
#   sc_tfvar_bool <name> <file>...        the last unindented `name = true|false` of the files
#   sc_tfvar_assigns <name> <file>        true when the file assigns the variable at all
#   sc_ingress_cidr_list                  the CIDRs of TF_VAR_ingress_allowed_cidrs, one per line
#   sc_ingress_validate_env <ingress>     format and count of TF_VAR_ingress_allowed_cidrs
#   sc_ingress_preflight <review> <file>...   plan.sh: refusals before planning; sets
#                                         SC_INGRESS_PLACEHOLDER
#   sc_ingress_plan_inputs <plan-json>    deploy.sh gate 5: the environment value equals the plan's
#   sc_redact_ingress                     filter (stdin to stdout) that redacts the value, and
#                                         every IPv4 literal in alb_https contexts (old values too)
#   sc_ingress_leak_scan <file>...        true (0) when a file still holds a trace of a value
#   sc_ingress_scrub_file <file>          backstop for written evidence: replaces every IPv4
#                                         literal of a file in which the scan finds a trace
#   sc_ingress_state_match <state list>   cleanup.sh: the variable equals the deployed rule's CIDRs
#   sc_ingress_address_locations <file>...  run-experiment.sh query-set leak scan: <file>:<line> of
#                                         every line holding an address of the variable
#
# No function prints a CIDR. Messages name the variable only. Exit codes (scripts/lib/common.sh):
# 2 malformed value or a variable file that assigns it; 11 required value missing, empty or
# different from the plan's; 23 plan JSON unreadable or a plan that enables ingress with no CIDR.

# The review placeholder: TEST-NET-1, a documentation range (RFC 5737) that routes nowhere. Used
# only by `plan.sh --review-placeholders`, recorded as placeholder_ingress_cidrs in the plan
# metadata, and refused by deploy.sh.
SC_INGRESS_REVIEW_PLACEHOLDER="192.0.2.0/24"
SC_INGRESS_REDACTED="(sensitive ingress CIDR)"

# sc_tfvar_bool <name> <file>...: "true" or "false" from the last unindented `name = true|false`
# line across the files in order (a trailing comment is allowed), as Terraform applies variable
# files; empty when no file sets it (the caller applies the variables.tf default). Exit 2 for a
# variable name outside [a-z0-9_], 11 for a missing file.
sc_tfvar_bool() {
  local name="$1" f v value=""
  shift
  [[ "$name" =~ ^[a-z][a-z0-9_]*$ ]] || sc_die 2 "sc_tfvar_bool: invalid variable name: ${name}"
  for f in "$@"; do
    [[ -f "$f" ]] || sc_die 11 "variable file not found: ${f}"
    v="$(sed -nE "s/^${name}[[:space:]]*=[[:space:]]*(true|false)[[:space:]]*(#.*)?$/\1/p" "$f" | tail -n 1)"
    [[ -z "$v" ]] || value="$v"
  done
  printf '%s' "$value"
}

# sc_tfvar_assigns <name> <file>: true (0) when the file has a line `name =` (indented or not).
sc_tfvar_assigns() {
  [[ "$1" =~ ^[a-z][a-z0-9_]*$ ]] || sc_die 2 "sc_tfvar_assigns: invalid variable name: $1"
  grep -Eq "^[[:space:]]*${1}[[:space:]]*=" "$2"
}

# sc_ingress_cidr_list: the CIDR strings of TF_VAR_ingress_allowed_cidrs, one per line (nothing
# when it is unset or empty). Callers capture it; it is never shown.
sc_ingress_cidr_list() {
  [[ -n "${TF_VAR_ingress_allowed_cidrs:-}" ]] || return 0
  grep -oE '[0-9]{1,3}(\.[0-9]{1,3}){3}/[0-9]{1,2}' <<<"$TF_VAR_ingress_allowed_cidrs" || true
}

# sc_ingress_validate_env <ingress true|false>: TF_VAR_ingress_allowed_cidrs is an HCL list of
# quoted IPv4 CIDR strings (exit 2 otherwise), and is not empty when ingress is on (exit 11).
# Terraform's own validation (variables.tf) then checks each block (canonical, /16 or narrower,
# at most 8). Prints the number of blocks only.
sc_ingress_validate_env() {
  local ingress="$1" item re n
  item='"[0-9]{1,3}(\.[0-9]{1,3}){3}/[0-9]{1,2}"'
  re="^[[:space:]]*\[[[:space:]]*(${item}[[:space:]]*(,[[:space:]]*${item}[[:space:]]*)*(,[[:space:]]*)?)?\][[:space:]]*$"
  [[ "${TF_VAR_ingress_allowed_cidrs:-}" =~ $re ]] ||
    sc_die 2 "TF_VAR_ingress_allowed_cidrs must be an HCL list of quoted IPv4 CIDR strings, for example '[\"<address>/32\"]' (value not printed)"
  n="$(sc_ingress_cidr_list | grep -c . || true)"
  if [[ "$ingress" == "true" && "$n" -eq 0 ]]; then
    sc_die 11 "enable_ingress is true but TF_VAR_ingress_allowed_cidrs is an empty list: no client could reach the ALB (value not printed)"
  fi
  sc_info "TF_VAR_ingress_allowed_cidrs: ${n} CIDR block(s) (values not printed)"
}

# sc_ingress_preflight <review-placeholders true|false> <var file>...: plan.sh, before planning.
#   - a variable file that assigns ingress_allowed_cidrs is refused (exit 2): the value must not
#     be committed, and a variable file would override the environment;
#   - enable_ingress true (the last value in the files) with TF_VAR_ingress_allowed_cidrs unset or
#     empty: refused (exit 11), or, with review placeholders, the TEST-NET-1 placeholder is used
#     and SC_INGRESS_PLACEHOLDER=true;
#   - enable_ingress false and unset: a warning (the list is [] and the plan removes any existing
#     client rule);
#   - otherwise sc_ingress_validate_env.
# Sets SC_INGRESS_PLACEHOLDER (true|false) and exports TF_VAR_ingress_allowed_cidrs when it
# supplies the placeholder.
sc_ingress_preflight() {
  local review="$1" ingress f
  shift
  # shellcheck disable=SC2034 # read by the caller (plan.sh)
  SC_INGRESS_PLACEHOLDER=false
  for f in "$@"; do
    [[ -f "$f" ]] || sc_die 11 "variable file not found: ${f}"
    if sc_tfvar_assigns ingress_allowed_cidrs "$f"; then
      sc_die 2 "${f#"${SC_REPO_ROOT}"/} assigns ingress_allowed_cidrs: the allowed client CIDRs come only from TF_VAR_ingress_allowed_cidrs (remove the line; never commit the value)"
    fi
  done
  ingress="$(sc_tfvar_bool enable_ingress "$@")"
  [[ -n "$ingress" ]] || ingress=false
  if [[ -z "${TF_VAR_ingress_allowed_cidrs:-}" ]]; then
    if [[ "$ingress" != "true" ]]; then
      sc_warn "TF_VAR_ingress_allowed_cidrs is not set and enable_ingress is false: ingress_allowed_cidrs is [], so the plan removes any existing ALB client rule"
      return 0
    fi
    if [[ "$review" == "true" ]]; then
      export TF_VAR_ingress_allowed_cidrs="[\"${SC_INGRESS_REVIEW_PLACEHOLDER}\"]"
      # shellcheck disable=SC2034 # read by the caller (plan.sh)
      SC_INGRESS_PLACEHOLDER=true
      sc_warn "TF_VAR_ingress_allowed_cidrs unset: using the review placeholder TEST-NET-1 (RFC 5737; deploy.sh refuses this plan)"
    else
      sc_die 11 "enable_ingress is true in the variable files: export TF_VAR_ingress_allowed_cidrs with the allowed client CIDR list, for example '[\"<address>/32\"]' (value never printed), or pass --review-placeholders for a review plan"
    fi
  fi
  sc_ingress_validate_env "$ingress"
}

# sc_ingress_plan_inputs <plan-json>: deploy.sh gate 5, before any mutation. <plan-json> is
# `terraform show -json` of the approved plan, whose variables carry the value the plan was made
# with. When the plan's ingress_allowed_cidrs is empty: refused (exit 23) if the plan enables
# ingress, else nothing is required. When it is not empty: TF_VAR_ingress_allowed_cidrs must be
# set (exit 11), well formed (exit 2) and hold the same CIDRs (exit 11), so the apply.log redaction
# knows the value. Nothing is printed but the number of blocks.
sc_ingress_plan_inputs() {
  local plan_json="$1" ingress plan_cidrs env_cidrs
  ingress="$(jq -r '.variables.enable_ingress.value // false | tostring' <<<"$plan_json")" ||
    sc_die 23 "the approved plan's JSON could not be read"
  plan_cidrs="$(jq -c '.variables.ingress_allowed_cidrs.value // [] | sort' <<<"$plan_json")" ||
    sc_die 23 "the approved plan's JSON could not be read"
  if [[ "$plan_cidrs" == "[]" ]]; then
    [[ "$ingress" != "true" ]] ||
      sc_die 23 "the plan enables ingress with an empty ingress_allowed_cidrs (no client could reach the ALB); re-plan with TF_VAR_ingress_allowed_cidrs exported"
    return 0
  fi
  [[ -n "${TF_VAR_ingress_allowed_cidrs:-}" ]] ||
    sc_die 11 "the plan sets ingress_allowed_cidrs: export TF_VAR_ingress_allowed_cidrs with the same value (apply.log redaction needs it; value never printed)"
  sc_ingress_validate_env "$ingress"
  env_cidrs="$(sc_ingress_cidr_list | jq -R . | jq -sc 'sort')" ||
    sc_die 2 "TF_VAR_ingress_allowed_cidrs could not be read"
  [[ "$env_cidrs" == "$plan_cidrs" ]] ||
    sc_die 11 "TF_VAR_ingress_allowed_cidrs differs from the value the approved plan was made with (values not printed); export the same value"
  sc_info "TF_VAR_ingress_allowed_cidrs equals the approved plan's ingress_allowed_cidrs (values not printed)"
}

# sc_redact_ingress: copies stdin to stdout line by line (flushed, so progress still streams; a
# diagnostic's first lines are held until its `with` line, at most 8 lines) and replaces with
# "(sensitive ingress CIDR)":
#   1. every occurrence of each CIDR of TF_VAR_ingress_allowed_cidrs and of its address part, on
#      any line;
#   2. whatever the environment holds (also unset), every IPv4 literal, with or without a /prefix:
#      a. on a line that names alb_https (refresh, progress and apply lines such as
#         `...alb_https["<cidr>"]: Destroying...`, plan headers, `with` lines, state lists, the X2
#         refusal list) and on any `# (because key [...]` reason line;
#      b. inside a plan block whose header (`  # <address> ...`) names alb_https: the block goes on
#         through Terraform's reason lines directly under the header, for example
#         `  # (because key ["<old cidr>"] is not in for_each map)`, and through a `-/+ ` or `+/- `
#         replacement opener at column 0, up to the next header or other unindented line;
#      c. in a -no-color diagnostic (`Error:` or `Warning:`) whose `with` line names alb_https,
#         from its summary line up to the next diagnostic, header or Terraform section line.
# Rule 2 hides a value that is no longer in the environment, for example an old CIDR being
# destroyed after the address changed, or the deployed CIDR in a teardown or cleanup plan made
# with the variable unset or different. IPv4 literals elsewhere (VPC ranges, 0.0.0.0/0, version
# strings such as a Neptune engine_version) are kept. The value is read from the environment
# inside awk, never from a command line.
sc_redact_ingress() {
  awk -v R="$SC_INGRESS_REDACTED" '
    function cut(s, t,    p, out) {
      out = ""
      while ((p = index(s, t)) > 0) { out = out substr(s, 1, p - 1) R; s = substr(s, p + length(t)) }
      return out s
    }
    function named(l) { return index(l, "alb_https") > 0 || l ~ /# \(because key \[/ }
    function emit(l, ctx,    i) {
      if (ctx) gsub(/[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+(\/[0-9]+)?/, R, l)
      for (i = 1; i <= n; i++) if (v[i] != "") l = cut(l, v[i])
      print l
      fflush()
    }
    function release(ctx,    j) { for (j = 1; j <= nh; j++) emit(h[j], ctx || named(h[j])); nh = 0 }
    BEGIN {
      s = ENVIRON["TF_VAR_ingress_allowed_cidrs"]; n = 0; nh = 0
      while (match(s, /[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+\/[0-9]+/)) {
        v[++n] = substr(s, RSTART, RLENGTH); s = substr(s, RSTART + RLENGTH)
      }
      m = n
      for (i = 1; i <= m; i++) { a = v[i]; sub(/\/.*/, "", a); v[++n] = a }
    }
    {
      line = $0
      # Plan block scope (rule 2b).
      if (line ~ /^  # [(]/) { }                       # REASON-LINE: the block goes on
      else if (line ~ /^  # /) blk = (index(line, "alb_https") > 0)
      else if (line ~ /^(-\/\+|\+\/-) /) { }            # REPLACE-OPENER: the block goes on
      else if (line ~ /^[^ ]/) blk = 0
      # Diagnostics (rule 2c): the summary is held until the `with` line names the resource.
      if (line ~ /^(│ )?(Error|Warning): /) { release(0); dg = 0; h[++nh] = line; next }
      if (nh > 0) {
        h[++nh] = line
        if (line ~ /^(│ )? *with /) { dg = (index(line, "alb_https") > 0); release(dg) }
        else if (nh >= 8) release(0)
        next
      }
      if (dg && (line ~ /^  # / || line ~ /^(Terraform |Plan: |Apply complete|Destroy complete|No changes|Changes to Outputs)/ ||
        line ~ /^[a-z][a-z0-9_]*\.[^ ]+: /)) dg = 0
      emit(line, blk || dg || named(line))
    }
    END { release(0) }'
}

# sc_ingress_leak_scan <file>...: true (0) when any file still holds a trace of an allowed client
# CIDR, or cannot be read (fail closed); false (1) otherwise. A trace is:
#   - a CIDR of TF_VAR_ingress_allowed_cidrs or its address part, anywhere (when the variable is
#     set; the patterns reach grep through a file descriptor, never a command line);
#   - whatever the environment holds, an IPv4 literal on a line that names alb_https, on a
#     `(because key ["<IPv4>...` reason line of any resource, or inside a plan block whose header
#     names alb_https. This scope is written independently of sc_redact_ingress and is wider: a
#     block ends only at the next resource header or a Terraform section line (`Plan:`,
#     `Changes to Outputs:`, `Terraform ...`, `Apply complete`, `Destroy complete`,
#     `No changes`), not at any unindented line. It catches a value that is not in the
#     environment (an old CIDR) when the filter missed it.
# IPv4 literals outside that scope (VPC ranges, 0.0.0.0/0 egress, a Neptune engine_version such as
# 1.4.5.0) are not traces. Prints nothing but a warning when a file cannot be read.
sc_ingress_leak_scan() {
  local pats f rc=0
  for f in "$@"; do
    if [[ ! -f "$f" || ! -r "$f" ]]; then
      sc_warn "ingress CIDR scan could not read ${f#"${SC_REPO_ROOT:-}"/}; treated as a leak (fail closed)"
      return 0
    fi
  done
  pats="$(sc_ingress_cidr_list | awk '{ print; a = $0; sub(/\/.*/, "", a); print a }')"
  if [[ -n "$pats" ]]; then
    grep -Fqa -f <(printf '%s\n' "$pats") -- "$@" 2>/dev/null || rc=$?
    case "$rc" in
      0) return 0 ;;
      1) ;;
      *)
        sc_warn "ingress CIDR scan could not read every file (grep exit ${rc}); treated as a leak (fail closed)"
        return 0
        ;;
    esac
  fi
  rc=0
  LC_ALL=C awk '
    FNR == 1 { inb = 0 }
    /^  # [a-z]/ { inb = (index($0, "alb_https") > 0) }
    /^(Plan: |Changes to Outputs:|Terraform |Apply complete|Destroy complete|No changes)/ { inb = 0 }
    /[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+/ {
      if (inb || index($0, "alb_https") > 0 || $0 ~ /\(because key \["[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+/) { found = 1; exit }
    }
    END { exit(found ? 3 : 0) }' "$@" 2>/dev/null || rc=$?
  case "$rc" in
    0) return 1 ;;
    3) return 0 ;;
    *)
      sc_warn "ingress CIDR scan failed (awk exit ${rc}); treated as a leak (fail closed)"
      return 0
      ;;
  esac
}

# sc_ingress_scrub_file <file>: a backstop for evidence files that have already been written
# through sc_redact_ingress (the deployment's apply.log, the cleanup logs and inventories). When
# sc_ingress_leak_scan still finds a trace, every IPv4 literal in the file is replaced with
# "(sensitive ingress CIDR)" (rewritten in place, so the mode is kept) and a warning names the
# file only. Returns 1 when a trace remains afterwards (for example an unwritable file), else 0.
# The terminal copy of the stream was printed before this runs: it protects the file, not the
# screen.
sc_ingress_scrub_file() {
  local f="$1" tmp
  sc_ingress_leak_scan "$f" 2>/dev/null || return 0
  if [[ ! -f "$f" || ! -r "$f" || ! -w "$f" ]]; then
    sc_warn "ingress CIDR scrub: ${f#"${SC_REPO_ROOT:-}"/} cannot be read or written"
    return 1
  fi
  tmp="$(mktemp "${f}.scrub.XXXXXX")" || return 1
  if sed -E "s#[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+(/[0-9]+)?#${SC_INGRESS_REDACTED}#g" -- "$f" >"$tmp" && cat -- "$tmp" >"$f"; then
    rm -f -- "$tmp"
  else
    rm -f -- "$tmp"
    sc_warn "ingress CIDR scrub of ${f#"${SC_REPO_ROOT:-}"/} failed"
    return 1
  fi
  sc_warn "an allowed client CIDR trace remained in ${f#"${SC_REPO_ROOT:-}"/}: every IPv4 literal in it was replaced with ${SC_INGRESS_REDACTED} (value not printed)"
  ! sc_ingress_leak_scan "$f" 2>/dev/null
}

# sc_ingress_state_match <state list>: cleanup.sh --execute, before any mutation and after
# sc_ingress_preflight. <state list> is `terraform state list` output, captured and never printed.
# When it holds ALB client rule instances (aws_vpc_security_group_ingress_rule.alb_https["<cidr>"]),
# TF_VAR_ingress_allowed_cidrs must be set and hold exactly those CIDRs (exit 11 otherwise):
# a different value would make the cleanup-mode plan (X2) destroy and re-create the rule and write
# both values to its log before the X2 gate refuses. Prints nothing but the result.
sc_ingress_state_match() {
  local state_cidrs env_cidrs
  state_cidrs="$(sed -n 's/^aws_vpc_security_group_ingress_rule\.alb_https\["\([^"]*\)"\]$/\1/p' <<<"$1" | LC_ALL=C sort -u)"
  [[ -n "$state_cidrs" ]] || return 0
  [[ -n "${TF_VAR_ingress_allowed_cidrs:-}" ]] ||
    sc_die 11 "the state holds the ALB client rule: export TF_VAR_ingress_allowed_cidrs with the deployed value (value never printed), or the cleanup-mode plan (X2) would delete the rule and refuse"
  env_cidrs="$(sc_ingress_cidr_list | LC_ALL=C sort -u)"
  [[ "$env_cidrs" == "$state_cidrs" ]] ||
    sc_die 11 "TF_VAR_ingress_allowed_cidrs differs from the CIDRs of the ALB client rule in the state (values not printed); export the deployed value, or the cleanup-mode plan (X2) would destroy and re-create the rule"
  sc_info "TF_VAR_ingress_allowed_cidrs equals the ALB client rule's CIDRs in the state (values not printed)"
}

# sc_ingress_address_locations <file>...: for the query-set leak scan of run-experiment.sh
# (scripts/lib/experiment.sh sc_qs_leaks; Phase 15 work order 117, agent-report-139), one
# "<file>:<line>" per line of the files that holds an address of TF_VAR_ingress_allowed_cidrs
# (the a.b.c.d of each CIDR) as a whole dotted quad, never as part of a longer number or address
# (198.51.100.23 does not match 198.51.100.230 or 1198.51.100.23). Nothing when the variable is
# unset or empty, or no line matches. Never prints an address: the patterns reach grep through a
# process substitution, never as an argument, and only the file and line number are kept. An
# unreadable file is not reported here (the caller fails closed on it).
sc_ingress_address_locations() {
  local addrs
  (($# > 0)) || return 0
  addrs="$(sc_ingress_cidr_list | sed 's|/.*$||' | LC_ALL=C sort -u)"
  [[ -n "$addrs" ]] || return 0
  grep -EHna -f <(sed -e 's/\./\\./g' -e 's/^/(^|[^0-9.])/' -e 's/$/([^0-9]|$)/' <<<"$addrs") -- "$@" 2>/dev/null |
    cut -d: -f1,2 || true
}

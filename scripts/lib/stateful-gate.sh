# shellcheck shell=bash
# Stateful-destruction gate of scripts/deploy.sh (Phase 15 work order 66, Task B). Owner:
# infra-engineer. Sourced after common.sh, never executed; no AWS call, so
# scripts/tests/test-stateful-gate-lib.sh exercises it offline on synthetic plan JSON.
#
# Policy (docs/agents.md section 5, "Data destruction"; infra/terraform/README.md "Neptune: one
# graph run per cluster"): deleting or replacing a stateful resource (a Neptune cluster or
# instance, a DynamoDB table, an S3 bucket, a vector bucket or index, a queue, a KMS key, a secret,
# an ECR repository, a log group, an EMR cluster) destroys data, and no agent performs it. An
# approved plan checksum alone does not make an agent the executor. So deploy.sh refuses such a
# plan unless BOTH hold:
#   - the human's approval record carries `stateful_deletions_approved: <N>`, where N is exactly
#     the number of stateful deletions or replacements in the approved plan (the plan summary's
#     stateful_deletions_or_replacements, the list scripts/plan.sh prints), written as a plain
#     decimal count from 1 to 9999 (no sign, no leading zero, no space, no fraction) and compared
#     with the plan's count as a string, never as shell arithmetic, and
#   - standard input is an interactive terminal (the same check scripts/cleanup.sh --execute
#     makes). No prompt is shown.
# What the terminal check does and does not do (review-report-25 finding 1): it refuses ordinary
# non-interactive callers only, for example a plain agent tool call. It is NOT a proof that a
# human is present: a pty-allocating wrapper (for example `script -qec '...' /dev/null`) makes
# standard input a terminal and passes it. The controls are (1) the exact
# `stateful_deletions_approved` count, which only the human writes and commits in the approval
# record after reading the plan summary, and (2) the permission prompt, which every wrapper of
# that kind raises because no allow rule matches it. By procedure the human runs such a plan's
# deploy.sh in their own terminal (infra/terraform/README.md "Replacing the graph: human
# procedure").
# Every other plan (no stateful deletion or replacement) is unaffected by this gate.

# sc_stateful_deletions <terraform show -json of the plan>: the addresses of the stateful resources
# the plan deletes or replaces, as one compact JSON array, computed with scripts/lib/plan-summary.jq
# (the same program and list as the plan summary of scripts/plan.sh). Fails when the JSON cannot
# be summarized.
sc_stateful_deletions() {
  jq -f "${SC_REPO_ROOT}/scripts/lib/plan-summary.jq" <<<"$1" | jq -c '.stateful_deletions_or_replacements'
}

# sc_stateful_gate <addresses JSON array> <approved count from the record, or empty> <true|false:
# stdin is an interactive terminal>: returns 0 when the plan deletes or replaces no stateful
# resource, or when the record approves exactly that many and the caller is interactive; exits 21
# otherwise, listing the addresses.
sc_stateful_gate() {
  local addresses="$1" approved="$2" interactive="$3" n
  n="$(jq -r 'if type == "array" then length else "invalid" end' <<<"$addresses" 2>/dev/null || printf 'invalid')"
  [[ "$n" =~ ^[0-9]+$ ]] || sc_die 21 "the stateful deletion list of the plan is not a JSON array; refusing"
  if ((n == 0)); then
    sc_info "the plan deletes or replaces no stateful resource"
    return 0
  fi
  jq -r '.[] | "    stateful deletion or replacement: \(.)"' <<<"$addresses" >&2
  if [[ -z "$approved" ]]; then
    sc_die 21 "the plan deletes or replaces ${n} stateful resource(s) (listed above): that is data destruction, which the human architect executes, never an agent. The human runs this deployment in their own terminal with an approval record that also carries 'stateful_deletions_approved: ${n}' (infra/terraform/README.md \"Replacing the graph: human procedure\")"
  fi
  # A plain decimal count 1-9999, compared as a string: no octal (010), no sign (+4), no space,
  # no fraction (4.0), and no 64-bit wrap of a long digit string (review-report-25 finding 4).
  [[ "$approved" =~ ^[1-9][0-9]{0,3}$ ]] ||
    sc_die 21 "approval record stateful_deletions_approved must be a plain decimal count from 1 to 9999 without sign, leading zero, space or fraction (found '${approved}')"
  [[ "$approved" == "$n" ]] ||
    sc_die 21 "approval record stateful_deletions_approved is ${approved}, but the plan deletes or replaces ${n} stateful resource(s) (listed above); re-read the plan summary and write a new record"
  [[ "$interactive" == "true" ]] ||
    sc_die 21 "the plan deletes or replaces ${n} stateful resource(s) and the record approves them, but standard input is not an interactive terminal: by procedure the human architect runs a plan with stateful deletions in their own terminal (this check refuses ordinary non-interactive callers only)"
  sc_info "stateful deletions or replacements: ${n}, approved by the record (stateful_deletions_approved: ${approved}); interactive caller"
}

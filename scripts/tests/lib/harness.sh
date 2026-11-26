# shellcheck shell=bash
# Offline test harness for the scripts/ self-tests. Owner: infra-engineer. Sourced, never executed.
#
# sc_t_isolate: puts the stub aws and curl (scripts/tests/stubs) first on PATH, removes every AWS
# credential, profile and endpoint variable and the operator's personal Terraform inputs
# (TF_VAR_ingress_allowed_cidrs, TF_VAR_budget_notification_email; Phase 14 repair 27, so no test
# can read or print a real value), clears the git repository-selection variables
# (sc_t_git_env_clear), points the AWS config and credential files at
# /dev/null, disables the instance metadata service, and REFUSES to continue (exit 10) when `aws`
# or `curl` would not resolve to the stub. So no test can reach a real AWS account or a real
# HTTP endpoint, even by mistake. Tests never execute a gated operational script (deploy,
# rollback, cleanup, run-bounded-pipeline, run-experiment, archive-evidence). They execute
# scripts/smoke-test.sh, the sourced libraries, a private path-rewritten copy of the EMR step script
# infra/emr/steps/scholarchain-stage.sh against stub hadoop and yarn commands
# (test-emr-stage-script.sh; not a gated script), and one fragment of scripts/check.sh:
# test-script-docs.sh extracts check.sh's override-unset loop, checks that it is exactly the
# expected six lines (otherwise it fails without running it), and runs it with `eval` in a
# subshell under this isolation; in the same subshell it runs `env` to count inherited overrides.
# Everything else in test-script-docs.sh only reads files. test-rollback-target-lib.sh (Phase 14
# repair 33) holds its own copy of rollback.sh's six-line target-family gate, checks that
# rollback.sh holds exactly that text (read only), and evaluates its own copy (never text read from
# rollback.sh) in a subshell against fixture files; the gate makes no AWS call.
# test-plan-summary.sh (Phase 15 work order 79) reads plan.sh's jq print filter as text and runs it
# with `jq -r -f` on a synthetic summary; jq only, never the shell, and plan.sh is not executed.
# test-experiment-query-set.sh (Phase 15 work order 117) sources scripts/lib/experiment.sh and runs
# its query-set loop against the stub curl; for the HEAD-blob gate it makes a `git clone --shared
# --no-checkout` of this repository under its private temporary directory and checks out one file
# from that clone's HEAD (this repository is only read; nothing is committed anywhere).

SC_T_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# Used by the test files that source this harness.
# shellcheck disable=SC2034
SC_T_REPO="$(cd "${SC_T_DIR}/../.." && pwd)"
SC_T_STUBS="${SC_T_DIR}/stubs"
SC_T_FAILS=0
SC_T_PASSES=0
SC_T_OVERRIDES_ACTIVE=""

# Test-only override variables (mutation checks): each may name another copy of one library under
# test, so a deliberately broken copy in a scratch directory can show that the test fails. They are
# never repository evidence (review-report-03 finding 1):
#   - a test reads them only through sc_t_lib_override, which accepts only the names listed here
#     and prints "OVERRIDE ACTIVE" at source time and in the summary line;
#   - run-script-tests.sh refuses to run while any is set (sc_t_refuse_overrides, exit 2);
#   - scripts/check.sh unsets each of them, with a warning, before gate G9.
# test-script-docs.sh checks that check.sh's list equals this one.
SC_T_OVERRIDE_VARS=(SC_T_API_HOSTNAME_LIB SC_T_AWS_CALLS_LIB)

# sc_t_lib_override <variable> <repository-file>: sets SC_T_LIB to the file a test sources:
# <repository-file>, or the value of <variable> when it is set and non-empty. Then it prints a
# loud notice to stderr and records the override for sc_t_done. A <variable> not in
# SC_T_OVERRIDE_VARS is refused (exit 10), so no unlisted override can bypass the runner and
# check.sh.
sc_t_lib_override() {
  local var="$1" repo_file="$2" v known=""
  for v in "${SC_T_OVERRIDE_VARS[@]}"; do
    [[ "$v" == "$var" ]] && known=yes
  done
  if [[ -z "$known" ]]; then
    printf 'REFUSED: %s is not a listed test-only override (SC_T_OVERRIDE_VARS)\n' "$var" >&2
    exit 10
  fi
  SC_T_LIB="$repo_file"
  if [[ -n "${!var:-}" ]]; then
    SC_T_LIB="${!var}"
    SC_T_OVERRIDES_ACTIVE="${SC_T_OVERRIDES_ACTIVE:+${SC_T_OVERRIDES_ACTIVE} }${var}=${SC_T_LIB}"
    printf '!!! OVERRIDE ACTIVE: %s=%s; this run tests that file, NOT %s; it is not repository evidence\n' \
      "$var" "$SC_T_LIB" "$repo_file" >&2
  fi
}

# sc_t_refuse_overrides: returns 1, with a REFUSED line per variable, when any test-only override
# variable is set (even empty); 0 otherwise. Called by run-script-tests.sh before any test runs.
sc_t_refuse_overrides() {
  local v bad=0
  for v in "${SC_T_OVERRIDE_VARS[@]}"; do
    if [[ -n "${!v+x}" ]]; then
      printf 'REFUSED: the test-only override %s is set; the self-tests must test the repository files (unset it)\n' "$v" >&2
      bad=1
    fi
  done
  return "$bad"
}

# sc_t_git_env_clear: removes the git variables that select a repository, work tree, index or
# object store, so a git command in a self-test acts only on the throwaway repository it names
# (Phase 13 review-report-03, T1: an inherited GIT_DIR, for example from a git hook, would
# otherwise redirect `git init` and `git -C <dir> status` to another repository). Called by
# sc_t_isolate for every test file, and again by tests that run git steps after exporting
# variables of their own.
sc_t_git_env_clear() {
  unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE GIT_COMMON_DIR GIT_OBJECT_DIRECTORY \
    GIT_ALTERNATE_OBJECT_DIRECTORIES GIT_NAMESPACE
}

sc_t_isolate() {
  unset AWS_PROFILE AWS_DEFAULT_PROFILE AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN \
    AWS_ENDPOINT_URL AWS_ENDPOINT_URL_S3 AWS_ENDPOINT_URL_STS AWS_CONTAINER_CREDENTIALS_RELATIVE_URI \
    AWS_CONTAINER_CREDENTIALS_FULL_URI AWS_WEB_IDENTITY_TOKEN_FILE AWS_ROLE_ARN AWS_MCP_PROXY_PROFILES \
    SCHOLARCHAIN_AWS_READONLY_PROFILE SCHOLARCHAIN_SMOKE_API_KEY SCHOLARCHAIN_API_BASE_URL \
    SCHOLARCHAIN_EXPERIMENT_API_KEY TF_VAR_ingress_allowed_cidrs TF_VAR_budget_notification_email
  export AWS_CONFIG_FILE=/dev/null AWS_SHARED_CREDENTIALS_FILE=/dev/null AWS_EC2_METADATA_DISABLED=true
  export AWS_REGION=us-east-1
  sc_t_git_env_clear
  export PATH="${SC_T_STUBS}:${PATH}"
  local c resolved
  for c in aws curl; do
    resolved="$(which "$c" 2>/dev/null || true)"
    if [[ "$resolved" != "${SC_T_STUBS}/${c}" ]]; then
      printf 'REFUSED: %s resolves to %s, not the stub %s; the self-tests never call a real %s\n' \
        "$c" "${resolved:-nothing}" "${SC_T_STUBS}/${c}" "$c" >&2
      exit 10
    fi
  done
}

# sc_t_tmp: a private temporary directory, removed when the test file exits.
sc_t_tmp() {
  SC_T_TMP="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-selftest.XXXXXX")"
  chmod 700 "$SC_T_TMP"
  # shellcheck disable=SC2064 # expand now: the directory is fixed for this test file
  trap "rm -rf -- '${SC_T_TMP}'" EXIT
}

sc_t_pass() {
  SC_T_PASSES=$((SC_T_PASSES + 1))
  printf '    ok   %s\n' "$*"
}
sc_t_fail() {
  SC_T_FAILS=$((SC_T_FAILS + 1))
  printf '    FAIL %s\n' "$*"
}

# sc_t_eq <description> <expected> <actual>
sc_t_eq() {
  if [[ "$2" == "$3" ]]; then sc_t_pass "$1"; else sc_t_fail "$1 (expected '$2', got '$3')"; fi
}

# sc_t_grep <description> <extended regex> <file>: the file has a matching line.
sc_t_grep() {
  if grep -Eq -- "$2" "$3"; then sc_t_pass "$1"; else sc_t_fail "$1 (no line matching /$2/ in ${3##*/})"; fi
}

# sc_t_nogrep <description> <fixed string> <file...>: no file contains the string.
sc_t_nogrep() {
  local d="$1" s="$2"
  shift 2
  if grep -Fq -- "$s" "$@" 2>/dev/null; then sc_t_fail "$d"; else sc_t_pass "$d"; fi
}

# sc_t_done <name>: summary line (with "OVERRIDE ACTIVE: ..." when sc_t_lib_override selected a
# non-repository file); exit 1 when any assertion failed.
sc_t_done() {
  printf '  %s: %d passed, %d failed%s\n' "$1" "$SC_T_PASSES" "$SC_T_FAILS" \
    "${SC_T_OVERRIDES_ACTIVE:+ (OVERRIDE ACTIVE: ${SC_T_OVERRIDES_ACTIVE}; not repository evidence)}"
  [[ "$SC_T_FAILS" -eq 0 ]]
}

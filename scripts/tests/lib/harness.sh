# shellcheck shell=bash
# Offline test harness for the scripts/ self-tests. Owner: infra-engineer. Sourced, never executed.
#
# sc_t_isolate: puts the stub aws and curl (scripts/tests/stubs) first on PATH, removes every AWS
# credential, profile and endpoint variable, clears the git repository-selection variables
# (sc_t_git_env_clear), points the AWS config and credential files at
# /dev/null, disables the instance metadata service, and REFUSES to continue (exit 10) when `aws`
# or `curl` would not resolve to the stub. So no test can reach a real AWS account or a real
# HTTP endpoint, even by mistake. Tests never execute a gated operational script (deploy,
# rollback, cleanup, run-bounded-pipeline, run-experiment, archive-evidence); they exercise
# scripts/smoke-test.sh and the sourced libraries only.

SC_T_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# Used by the test files that source this harness.
# shellcheck disable=SC2034
SC_T_REPO="$(cd "${SC_T_DIR}/../.." && pwd)"
SC_T_STUBS="${SC_T_DIR}/stubs"
SC_T_FAILS=0
SC_T_PASSES=0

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
    SCHOLARCHAIN_EXPERIMENT_API_KEY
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

# sc_t_done <name>: summary line; exit 1 when any assertion failed.
sc_t_done() {
  printf '  %s: %d passed, %d failed\n' "$1" "$SC_T_PASSES" "$SC_T_FAILS"
  [[ "$SC_T_FAILS" -eq 0 ]]
}

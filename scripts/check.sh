#!/usr/bin/env bash
# Full non-cloud validation of the ScholarChain repository. Owner: infra-engineer.
# The repository's reproducible definition of done outside the cloud: it needs no AWS credentials
# and makes no AWS call (credentials, profiles and endpoints are removed from its environment, the
# AWS config and credential files point to /dev/null, and the instance metadata service is off).
#
# Usage:
#   scripts/check.sh            (no arguments; allow-listed exactly as ./scripts/check.sh)
#
# Gates, in this order, each with a step marker; every gate runs even after an earlier failure,
# then a summary lists each gate's result and the script exits 90 if any gate failed:
#   G1  agent constitution          .claude/hooks/validate-agent-files.sh
#   G2  hook regression cases       .claude/hooks/test-hooks.sh (synthetic inputs only)
#   G3  JSON configuration          jq parse of .claude/settings.json, .mcp.json and every other
#                                   *.json file of the work tree that is tracked or untracked and
#                                   not ignored; a tracked file deleted in the work tree is
#                                   reported as skipped, not parsed (scripts/lib/repo-json.sh;
#                                   Phase 15 repair 02, review-report-02 finding M4)
#   G4  hook syntax                 bash -n on .claude/hooks/*.sh
#   G5  sbt check                   scalafmt check, checkBuildPolicy, Test/compile, all tests,
#                                   the AWS-free contract tests, markTestRun (sbt -batch check)
#   G6  dataset validation          datasets/scripts/validate-datasets.sh (offline by default:
#                                   manifest fields, samples and provenance sidecars, schema and
#                                   validator self-tests with stub curl/aws and a 127.0.0.1 stub
#                                   server; no network)
#   G7  shell syntax                bash -n on scripts/**/*.sh, the test stubs, infra/emr/**/*.sh
#   G8  shellcheck                  shellcheck -x -P SCRIPTDIR -S style on the same files
#   G9  script self-tests           scripts/tests/run-script-tests.sh (stub aws and curl; never
#                                   executes a gated operational script; the test-only override
#                                   variables SC_T_*_LIB are unset first, with a warning; the
#                                   warning goes to stderr only, before check.log exists, so it
#                                   is not recorded in check.log or summary.json). No AWS call.
#                                   Not fully offline: test-terraform-tags.sh,
#                                   test-terraform-state-machine-kms.sh,
#                                   test-terraform-emr-release.sh and
#                                   test-terraform-emr-network.sh need the pinned
#                                   Terraform provider and download it from the registry, into a
#                                   private temporary cache, when neither TF_PLUGIN_CACHE_DIR nor
#                                   an infra/terraform/.terraform/plugin-cache that already holds
#                                   it (hash-checked against the lock file) provides it; G9
#                                   never writes that repository cache
#   G10 terraform fmt               terraform fmt -recursive -check infra/terraform
#   G11 terraform validate          terraform init -backend=false and validate of infra/terraform
#                                   and infra/terraform/bootstrap/state-backend, each in a private,
#                                   temporary TF_DATA_DIR, so the working data that plan.sh uses
#                                   (modules, providers, backend settings in .terraform/) is not
#                                   touched. One exception: the provider download cache,
#                                   TF_PLUGIN_CACHE_DIR, defaults to
#                                   infra/terraform/.terraform/plugin-cache/ and is created there
#                                   (Git-ignored by the .terraform/ entry of .gitignore; set
#                                   TF_PLUGIN_CACHE_DIR to use another directory). G9 runs
#                                   first and only reads that cache (see G9), so on a clean
#                                   checkout the provider is downloaded once by G9 (private
#                                   cache) and once by G11
#   G12 experiment derivation       python3 -I -W error::ResourceWarning on
#       and label self-tests        experiments/tools/test_derive.py (Phase 15 repair 02,
#                                   review-report-02 risk) and experiments/tools/test_build_labels.py
#                                   (Phase 15 work order 118 label builder, added after
#                                   agent-report-139); owner experiment-engineer, check.sh only
#                                   runs them, each with a 900 s timeout, both always: synthetic
#                                   inputs in a temporary directory, no AWS call, no network, no
#                                   write under experiments/ (the tests set
#                                   sys.dont_write_bytecode); the gate fails when either exits
#                                   non-zero (also when a file is missing)
#
# Prerequisites (install before a clean checkout): bash 4.4+, git, jq, coreutils (timeout,
# sha256sum), a JDK 17+ and sbt (versions from project/build.properties and project/Versions.scala),
# Python 3 (dataset validators), shellcheck 0.11.x, Terraform 1.17.x, and network access to the
# Maven/sbt resolvers and the Terraform registry (provider hashicorp/aws pinned by
# .terraform.lock.hcl). Docker is NOT needed (scripts/package.sh needs it). At most one sbt
# process should run at a time on a machine with about 11 GB of memory; a running sbt is reported.
#
# Results: target/check/<UTC stamp>-<sha12>/check.log (the full output, also printed) and
# summary.json (scholarchain-check-v1: commit, dirty flag, tool versions, per-gate result and
# seconds). target/ is Git-ignored.
#
# Exit codes: 0 every gate passed; 2 usage; 10 required tool missing; 90 one or more gates failed.
set -euo pipefail
IFS=$'\n\t'
SC_NAME="check"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/repo-json.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/repo-json.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }
if [[ $# -gt 0 ]]; then
  case "$1" in
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "check.sh takes no arguments" ;;
  esac
fi

cd "$SC_REPO_ROOT"
sc_step "preflight"
sc_require_cmd git jq bash timeout sha256sum sbt java python3 shellcheck terraform
tf_version="$(terraform version -json | jq -r .terraform_version)"
[[ "$tf_version" == 1.17.* ]] || sc_die 10 "Terraform 1.17.x required (found ${tf_version})"
sc_version="$(shellcheck --version | sed -n 's/^version: //p')"
java_version="$(java -version 2>&1 | head -n 1)"

# No AWS from here on.
unset AWS_PROFILE AWS_DEFAULT_PROFILE AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN \
  AWS_ENDPOINT_URL AWS_ENDPOINT_URL_S3 AWS_ENDPOINT_URL_STS AWS_CONTAINER_CREDENTIALS_RELATIVE_URI \
  AWS_CONTAINER_CREDENTIALS_FULL_URI AWS_WEB_IDENTITY_TOKEN_FILE AWS_ROLE_ARN \
  SCHOLARCHAIN_STORAGE_IT SCHOLARCHAIN_RAG_IT SCHOLARCHAIN_SMOKE_API_KEY SCHOLARCHAIN_EXPERIMENT_API_KEY
export AWS_CONFIG_FILE=/dev/null AWS_SHARED_CREDENTIALS_FILE=/dev/null AWS_EC2_METADATA_DISABLED=true
# G9 tests the repository files: the test-only override variables (SC_T_OVERRIDE_VARS in
# scripts/tests/lib/harness.sh; test-script-docs.sh checks that this list equals that one) are
# removed, with a warning, so a scratch copy left over from a mutation session is never what
# passes (review-report-03 finding 1).
for v in SC_T_API_HOSTNAME_LIB SC_T_AWS_CALLS_LIB; do
  if [[ -n "${!v+x}" ]]; then
    sc_warn "test-only override ${v} is set; unset for this run so G9 tests the repository files"
    unset "$v"
  fi
done

git_sha="$(sc_git_sha)"
dirty=false
sc_tree_dirty && dirty=true
out_dir="${SC_REPO_ROOT}/target/check/$(sc_utc_stamp)-${git_sha:0:12}"
mkdir -p "$out_dir"
log="${out_dir}/check.log"
: >"$log"
sc_info "commit ${git_sha}$($dirty && echo ' (dirty tree)' || true); results ${out_dir#"$SC_REPO_ROOT"/}"
if pgrep -f 'xsbt.boot.Boot|sbt-launch|sbt\.ForkMain' >/dev/null 2>&1; then
  sc_warn "another sbt JVM is running on this machine; at most one sbt should run at a time (memory)"
fi

results='[]'
failed=0
# gate <id> <name> <command...>: runs one gate, output to the terminal and the log.
gate() {
  local id="$1" name="$2" t0 rc
  shift 2
  printf '==> [%s] STEP %s %s\n' "$SC_NAME" "$id" "$name" | tee -a "$log"
  t0="$(date +%s)"
  set +e
  "$@" 2>&1 | tee -a "$log"
  rc=${PIPESTATUS[0]}
  set -e
  local secs=$(($(date +%s) - t0))
  if [[ "$rc" -eq 0 ]]; then
    printf '    [%s] %s PASS (%ss)\n' "$SC_NAME" "$id" "$secs" | tee -a "$log"
  else
    printf '    [%s] %s FAIL exit=%s (%ss)\n' "$SC_NAME" "$id" "$rc" "$secs" | tee -a "$log"
    failed=$((failed + 1))
  fi
  results="$(jq -c --arg id "$id" --arg n "$name" --argjson rc "$rc" --argjson s "$secs" \
    '. + [{gate:$id, name:$n, passed:($rc == 0), exitCode:$rc, seconds:$s}]' <<<"$results")"
}

json_parse() {
  local f bad=0
  for f in .claude/settings.json .mcp.json; do
    if jq empty "$f"; then echo "JSON OK ${f}"; else echo "JSON FAIL ${f}"; bad=1; fi
  done
  sc_repo_json_parse || bad=1
  return "$bad"
}

hook_syntax() {
  local f bad=0
  for f in .claude/hooks/*.sh; do
    if bash -n "$f"; then echo "bash -n OK ${f}"; else echo "bash -n FAIL ${f}"; bad=1; fi
  done
  return "$bad"
}

# The shell files infra-engineer owns: scripts/**/*.sh, the test stubs, infra/emr/**/*.sh.
shell_files() {
  {
    find scripts infra/emr -type f -name '*.sh' -print0
    find scripts/tests/stubs -type f -print0
  } | LC_ALL=C sort -z
}

shell_syntax() {
  local f bad=0 n=0
  while IFS= read -r -d '' f; do
    n=$((n + 1))
    if bash -n "$f"; then :; else echo "bash -n FAIL ${f}"; bad=1; fi
  done < <(shell_files)
  echo "bash -n: ${n} files checked"
  return "$bad"
}

shell_lint() {
  local -a files=()
  local f
  while IFS= read -r -d '' f; do files+=("$f"); done < <(shell_files)
  echo "shellcheck ${sc_version}: ${#files[@]} files, -x -P SCRIPTDIR -S style"
  shellcheck -x -P SCRIPTDIR -S style "${files[@]}" && echo "shellcheck: no findings"
}

tf_validate() {
  local dir rc=0 data
  export TF_IN_AUTOMATION=1 TF_INPUT=0
  # The only path this gate creates in the repository (Git-ignored; header G11).
  export TF_PLUGIN_CACHE_DIR="${TF_PLUGIN_CACHE_DIR:-${SC_TF_DIR}/.terraform/plugin-cache}"
  mkdir -p "$TF_PLUGIN_CACHE_DIR"
  for dir in infra/terraform infra/terraform/bootstrap/state-backend; do
    data="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-tfcheck.XXXXXX")"
    echo "-- ${dir} (TF_DATA_DIR private)"
    if TF_DATA_DIR="$data" timeout 900 terraform -chdir="$dir" init -backend=false -input=false -no-color -lockfile=readonly >"${data}.init.log" 2>&1; then
      echo "init OK"
      TF_DATA_DIR="$data" timeout 300 terraform -chdir="$dir" validate -no-color || rc=1
    else
      cat "${data}.init.log"
      echo "init FAILED"
      rc=1
    fi
    rm -rf -- "$data" "${data}.init.log"
  done
  return "$rc"
}

# experiment_selftests: G12, experiment-engineer's Python self-tests, each run even after the other
# failed; non-zero when either fails (header G12).
experiment_selftests() {
  local t rc=0
  for t in experiments/tools/test_derive.py experiments/tools/test_build_labels.py; do
    echo "-- ${t}"
    if timeout 900 python3 -I -W error::ResourceWarning "$t"; then
      echo "PASS ${t}"
    else
      echo "FAIL ${t}"
      rc=1
    fi
  done
  return "$rc"
}

gate G1 "agent constitution (validate-agent-files.sh)" .claude/hooks/validate-agent-files.sh
gate G2 "hook regression cases (test-hooks.sh)" .claude/hooks/test-hooks.sh
gate G3 "JSON configuration parse" json_parse
gate G4 "hook syntax (bash -n)" hook_syntax
gate G5 "sbt check (format, build policy, compile, tests, contract tests, markTestRun)" timeout 7200 sbt -batch check
gate G6 "dataset validation (offline)" datasets/scripts/validate-datasets.sh
gate G7 "shell syntax (bash -n) of scripts/, stubs and infra/emr/" shell_syntax
gate G8 "shellcheck -x -P SCRIPTDIR -S style" shell_lint
gate G9 "script self-tests (stub aws and curl; registry access only for an uncached pinned provider)" scripts/tests/run-script-tests.sh
gate G10 "terraform fmt -recursive -check" terraform fmt -recursive -check -no-color infra/terraform
gate G11 "terraform init -backend=false and validate" tf_validate
gate G12 "experiment derivation and label self-tests (test_derive.py, test_build_labels.py, python3 -I)" experiment_selftests

sc_step "summary"
jq -n --arg sha "$git_sha" --argjson dirty "$dirty" --arg at "$(sc_utc_now)" --argjson r "$results" \
  --arg tf "$tf_version" --arg sc "$sc_version" --arg java "$java_version" --arg bash "$BASH_VERSION" \
  '{schemaVersion:"scholarchain-check-v1", gitSha:$sha, treeDirty:$dirty, finishedAt:$at,
    tools:{terraform:$tf, shellcheck:$sc, java:$java, bash:$bash},
    passed:(all($r[]; .passed)), gates:$r}' >"${out_dir}/summary.json"
jq -r '.gates[] | "    \(.gate) \(if .passed then "PASS" else "FAIL" end) \(.seconds)s \(.name)"' "${out_dir}/summary.json" | tee -a "$log"
printf 'CHECK RESULTS %s\n' "${out_dir#"$SC_REPO_ROOT"/}" | tee -a "$log"
if ((failed > 0)); then
  sc_result "FAIL ${failed} gate(s) failed (see ${out_dir#"$SC_REPO_ROOT"/}/check.log)" | tee -a "$log"
  exit 90
fi
sc_result "PASS all 12 gates passed" | tee -a "$log"

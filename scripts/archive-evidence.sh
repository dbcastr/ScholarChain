#!/usr/bin/env bash
# Gather ScholarChain evidence into a versioned, checksummed local archive. Owner: infra-engineer.
# Operators: deploy-engineer (deployment archives) and experiment-engineer (experiment archives).
# Human decision 2026-11-11: the destination is local, in the operator's territory; no cloud
# write. (An S3 upload may be added later only as a reviewed change.)
#
# Usage:
#   scripts/archive-evidence.sh --kind deployment --id ID [SOURCES...]
#   scripts/archive-evidence.sh --kind experiment --experiment-id EXP --id ID [SOURCES...]
#
#   --id ID                archive name, 3-64 of [a-z0-9-] (for example phase-13-plan)
#   --experiment-id EXP    experiment directory name under experiments/ (kind experiment)
# SOURCES (each repeatable unless noted; at least one is required):
#   --plan-dir DIR         a scripts/plan.sh directory: metadata.json, summary.json, plan.sha256
#                          (plan.tfplan is NEVER copied: it holds input values). Archived as
#                          plans/<directory name>/.
#   --include-plan-log     also copy plan.log of every --plan-dir (secret-scanned like every file)
#   --check-dir DIR        a scripts/check.sh result directory (target/check/<run>/): summary.json
#                          and check.log -> checks/<run>/
#   --package-dir DIR      a scripts/package.sh directory (target/package/<run>/):
#                          package-manifest.json, SHA256SUMS -> packages/<run>/
#   --deployment-dir DIR   reports/deployments/<D>/: deployment.json, pre-deploy-state.json,
#                          outputs.json, deployed-images.json, smoke-test.json (those present)
#                          -> deployments/<D>/
#   --pipeline-run DIR     reports/deployments/pipeline-runs/<run>/run-manifest.json -> pipeline-runs/<run>/
#   --experiment-run DIR   experiments/<id>/raw/<run>/: run-record.json is copied; every other
#                          raw file is recorded by path and sha256 only (raw results stay where
#                          they are, immutable) -> experiment-runs/<run>/
#   --release-dir DIR      reports/releases/<r>/: *.json, *.md, *.txt, *.sha256 -> releases/<r>/
#   --metrics-outputs FILE --metrics-start UTC --metrics-end UTC
#                          (once) CloudWatch export (GetMetricData, read-only, timeout, retried)
#                          of the fixed service, embedding and recovery metric sets of
#                          scripts/lib/metrics.sh for the deployment in FILE (terraform output
#                          JSON) over the window (YYYY-MM-DDTHH:MM:SSZ, at most 14 days)
#                          -> metrics/cloudwatch.json. The only cloud call this script makes.
#
# Pre-deployment mode (works before Phase 14, no AWS call): for example
#   scripts/archive-evidence.sh --kind deployment --id phase-13-plan \
#     --plan-dir infra/terraform/.terraform/plans/course/<stamp>-defaults \
#     --plan-dir infra/terraform/.terraform/plans/course/<stamp>-all-toggles \
#     --check-dir target/check/<run>
#
# Destination (never overwritten; exit 26 if it exists):
#   kind deployment: reports/deployments/<ID>/evidence/
#   kind experiment: experiments/<EXP>/evidence/<ID>/
# Contents: the copied files, archive.json (scholarchain-evidence-archive-v1: kind, ID, Git SHA
# and dirty flag, creation time, every item with source path, archive name, sha256 and size, the
# referenced raw files, the metric window) and SHA256SUMS over every other file (verify with
# `sha256sum -c SHA256SUMS` inside the directory).
# Source confinement (Phase 13 review F2): before anything is staged, every source is resolved
# with pwd -P (scripts/lib/evidence.sh sc_ev_source) and must be a real path inside this
# repository under the documented root of its option, else the archive is refused (exit 92):
#   --plan-dir        infra/terraform/.terraform/plans/<env>/<run>
#   --check-dir       target/check/<run>
#   --package-dir     target/package/<run>
#   --deployment-dir  reports/deployments/<D>
#   --pipeline-run    reports/deployments/pipeline-runs/<run>
#   --experiment-run  experiments/<id>/raw/<run>
#   --release-dir     reports/releases/<r>
#   --metrics-outputs reports/deployments/<D>/outputs.json (a file)
# A '..' component, a path outside the repository, and a symbolic link in any component below
# the repository root (also written with a trailing slash) are refused.
# Safety of the copied files: only regular files are copied (a symbolic link, FIFO or device is
# refused, never skipped); state, plan, Terraform variable, environment, key, keystore,
# credential, token and password files (docker config under .docker/, gh hosts.yml, .netrc,
# .npmrc, .pypirc, .git-credentials, ...) are refused by name; every copied file is scanned for
# secret-like text (scripts/lib/common.sh SC_LEAK_PATTERNS, binary files included; a file that
# cannot be scanned counts as a match) and a match refuses the whole archive, printing only
# file:line. The archive is staged next to its destination and moved into place only when
# complete. The archive itself is untracked until the operator commits it.
# Operator binding: deployment archives are deploy-engineer's (reports/deployments/), experiment
# archives experiment-engineer's (experiments/). The script cannot tell who runs it, so choosing
# the --kind of one's own territory is a code-review and human-gate control.
#
# Exit codes: 0 archived; 2 usage; 10 tool missing; 24 source missing; 26 destination exists;
# 40 AWS call failed; 92 secret-like, forbidden or out-of-root source refused.
set -euo pipefail
IFS=$'\n\t'
SC_NAME="archive-evidence"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/evidence.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/evidence.sh"
# shellcheck source=scripts/lib/metrics.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/metrics.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

kind=""
archive_id=""
experiment_id=""
include_plan_log=false
plan_dirs=()
check_dirs=()
package_dirs=()
deployment_dirs=()
pipeline_runs=()
experiment_runs=()
release_dirs=()
metrics_outputs=""
metrics_start=""
metrics_end=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --kind) kind="${2:-}"; shift 2 ;;
    --id) archive_id="${2:-}"; shift 2 ;;
    --experiment-id) experiment_id="${2:-}"; shift 2 ;;
    --plan-dir) plan_dirs+=("${2:-}"); shift 2 ;;
    --include-plan-log) include_plan_log=true; shift ;;
    --check-dir) check_dirs+=("${2:-}"); shift 2 ;;
    --package-dir) package_dirs+=("${2:-}"); shift 2 ;;
    --deployment-dir) deployment_dirs+=("${2:-}"); shift 2 ;;
    --pipeline-run) pipeline_runs+=("${2:-}"); shift 2 ;;
    --experiment-run) experiment_runs+=("${2:-}"); shift 2 ;;
    --release-dir) release_dirs+=("${2:-}"); shift 2 ;;
    --metrics-outputs) metrics_outputs="${2:-}"; shift 2 ;;
    --metrics-start) metrics_start="${2:-}"; shift 2 ;;
    --metrics-end) metrics_end="${2:-}"; shift 2 ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "unknown argument: $1" ;;
  esac
done

sc_step "preflight"
sc_require_cmd jq git sha256sum find sort xargs stat
[[ "$archive_id" =~ ^[a-z0-9][a-z0-9-]{2,63}$ ]] || sc_die 2 "--id must be 3-64 characters of [a-z0-9-]"
case "$kind" in
  deployment)
    [[ -z "$experiment_id" ]] || sc_die 2 "--experiment-id belongs to --kind experiment"
    dest="${SC_REPO_ROOT}/reports/deployments/${archive_id}/evidence"
    ;;
  experiment)
    [[ "$experiment_id" =~ ^[a-z0-9][a-z0-9-]{2,39}$ ]] || sc_die 2 "--experiment-id must be 3-40 characters of [a-z0-9-]"
    [[ -d "${SC_REPO_ROOT}/experiments/${experiment_id}" ]] || sc_die 24 "experiments/${experiment_id}/ does not exist"
    dest="${SC_REPO_ROOT}/experiments/${experiment_id}/evidence/${archive_id}"
    ;;
  *) usage >&2; sc_die 2 "--kind must be deployment or experiment" ;;
esac
n_sources=$((${#plan_dirs[@]} + ${#check_dirs[@]} + ${#package_dirs[@]} + ${#deployment_dirs[@]} + ${#pipeline_runs[@]} + ${#experiment_runs[@]} + ${#release_dirs[@]}))
[[ -n "$metrics_outputs" ]] && n_sources=$((n_sources + 1))
((n_sources > 0)) || { usage >&2; sc_die 2 "name at least one source"; }
if [[ -n "$metrics_outputs$metrics_start$metrics_end" ]]; then
  [[ -n "$metrics_outputs" ]] || sc_die 2 "--metrics-start and --metrics-end need --metrics-outputs"
  metrics_outputs="$(sc_ev_source "$metrics_outputs" f --metrics-outputs "reports/deployments/<D>/outputs.json" \
    '^reports/deployments/[A-Za-z0-9._-]+/outputs\.json$')"
  for t in "$metrics_start" "$metrics_end"; do
    [[ "$t" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]] || sc_die 2 "--metrics-start and --metrics-end must be YYYY-MM-DDTHH:MM:SSZ"
  done
  m_start="$(date -u -d "$metrics_start" +%s)" || sc_die 2 "invalid --metrics-start"
  m_end="$(date -u -d "$metrics_end" +%s)" || sc_die 2 "invalid --metrics-end"
  ((m_end > m_start && m_end - m_start <= 14 * 86400)) || sc_die 2 "the metric window must be positive and at most 14 days"
  sc_require_cmd aws timeout
fi
[[ ! -e "$dest" && ! -L "$dest" ]] || sc_die 26 "the archive destination already exists and is never overwritten: ${dest#"$SC_REPO_ROOT"/}"
sc_info "destination ${dest#"$SC_REPO_ROOT"/}"

sc_step "resolve and confine every source (real paths under each option's documented root)"
# resolve_all <array name> <option> <documented root> <ERE>: replaces each entry of the array
# with its physical path; sc_ev_source exits 92 or 24 (inside the command substitution, which
# set -e turns into this script's exit with the same code) on the first refused source.
resolve_all() {
  local -n arr="$1"
  local opt="$2" hint="$3" re="$4" i
  for i in "${!arr[@]}"; do
    arr[i]="$(sc_ev_source "${arr[i]}" d "$opt" "$hint" "$re")"
  done
}
resolve_all plan_dirs --plan-dir "infra/terraform/.terraform/plans/<env>/<run>" '^infra/terraform/\.terraform/plans/[a-z][a-z0-9-]{1,11}/[A-Za-z0-9._-]+$'
resolve_all check_dirs --check-dir "target/check/<run>" '^target/check/[A-Za-z0-9._-]+$'
resolve_all package_dirs --package-dir "target/package/<run>" '^target/package/[A-Za-z0-9._-]+$'
resolve_all deployment_dirs --deployment-dir "reports/deployments/<D>" '^reports/deployments/[A-Za-z0-9._-]+$'
resolve_all pipeline_runs --pipeline-run "reports/deployments/pipeline-runs/<run>" '^reports/deployments/pipeline-runs/[A-Za-z0-9._-]+$'
resolve_all experiment_runs --experiment-run "experiments/<id>/raw/<run>" '^experiments/[a-z0-9][a-z0-9-]{2,39}/raw/[A-Za-z0-9._-]+$'
resolve_all release_dirs --release-dir "reports/releases/<r>" '^reports/releases/[A-Za-z0-9._-]+$'
sc_info "${n_sources} source(s) resolved inside the repository"

# Private staging directory next to the destination (same file system, so the final move is a
# rename). Removed on any failure; nothing partial is ever left at the destination.
mkdir -p "$(dirname "$dest")"
stage="$(mktemp -d "$(dirname "$dest")/.archive-staging.XXXXXX")"
cleanup_stage() { [[ ! -d "$stage" ]] || rm -rf -- "$stage"; }
trap cleanup_stage EXIT

items='[]'
references='[]'
add_item() { items="$(jq -c --argjson i "$1" '. + [$i]' <<<"$items")"; }

# copy_named <resolved dir> <archive prefix> <required: yes|no> <file names...>: an entry that
# exists in any form (a symbolic link included) goes to sc_ev_copy, which refuses anything that is
# not a regular file; only a truly absent optional file is skipped.
copy_named() {
  local dir="$1" prefix="$2" required="$3" f item
  shift 3
  [[ -d "$dir" && ! -L "$dir" ]] || sc_die 24 "source directory not found (or a symbolic link): ${dir}"
  for f in "$@"; do
    if [[ -e "${dir}/${f}" || -L "${dir}/${f}" ]]; then
      # A separate assignment, so a refusal inside sc_ev_copy (exit 92 or 24) stops the script
      # with that code; as a bare argument its status would be lost.
      item="$(sc_ev_copy "${dir}/${f}" "$stage" "${prefix}/${f}")"
      add_item "$item"
    elif [[ "$required" == "yes" ]]; then
      sc_die 24 "${dir#"$SC_REPO_ROOT"/} has no ${f}"
    fi
  done
}

# Sources are already physical paths (sc_ev_source), so the last component is the run name.
dirname_of() { basename -- "$1"; }

for d in "${plan_dirs[@]}"; do
  sc_step "plan directory ${d#"$SC_REPO_ROOT"/}"
  copy_named "$d" "plans/$(dirname_of "$d")" yes metadata.json summary.json plan.sha256
  if $include_plan_log; then copy_named "$d" "plans/$(dirname_of "$d")" yes plan.log; fi
  # The checksum file must match the metadata (the plan file itself is never copied).
  [[ "$(cut -d' ' -f1 "${d}/plan.sha256")" == "$(jq -r .plan_sha256 "${d}/metadata.json")" ]] ||
    sc_die 24 "plan.sha256 and metadata.json disagree in ${d}"
done
for d in "${check_dirs[@]}"; do
  sc_step "check results ${d#"$SC_REPO_ROOT"/}"
  copy_named "$d" "checks/$(dirname_of "$d")" yes summary.json check.log
done
for d in "${package_dirs[@]}"; do
  sc_step "package manifest ${d#"$SC_REPO_ROOT"/}"
  copy_named "$d" "packages/$(dirname_of "$d")" yes package-manifest.json SHA256SUMS
done
for d in "${deployment_dirs[@]}"; do
  sc_step "deployment ${d#"$SC_REPO_ROOT"/}"
  copy_named "$d" "deployments/$(dirname_of "$d")" yes deployment.json
  copy_named "$d" "deployments/$(dirname_of "$d")" no pre-deploy-state.json outputs.json deployed-images.json smoke-test.json
done
for d in "${pipeline_runs[@]}"; do
  sc_step "pipeline run ${d#"$SC_REPO_ROOT"/}"
  copy_named "$d" "pipeline-runs/$(dirname_of "$d")" yes run-manifest.json
done
for d in "${experiment_runs[@]}"; do
  sc_step "experiment run ${d#"$SC_REPO_ROOT"/}"
  copy_named "$d" "experiment-runs/$(dirname_of "$d")" yes run-record.json
  # Every non-directory entry is listed (symbolic links included) so a link is refused, not skipped.
  refs_list="$(mktemp "${stage}/.refs.XXXXXX")"
  sc_ev_list_tree "$d" >"$refs_list"
  while IFS= read -r -d '' f; do
    [[ "$f" == "${d}/run-record.json" ]] && continue
    ref="$(sc_ev_reference "$f")"
    references="$(jq -c --argjson r "$ref" '. + [$r]' <<<"$references")"
  done <"$refs_list"
  rm -f -- "$refs_list"
done
for d in "${release_dirs[@]}"; do
  sc_step "release ${d#"$SC_REPO_ROOT"/}"
  [[ -d "$d" && ! -L "$d" ]] || sc_die 24 "release directory not found: ${d}"
  found=0
  rel_list="$(mktemp "${stage}/.release.XXXXXX")"
  sc_ev_list_release "$d" >"$rel_list"
  while IFS= read -r -d '' f; do
    item="$(sc_ev_copy "$f" "$stage" "releases/$(dirname_of "$d")/$(basename "$f")")"
    add_item "$item"
    found=$((found + 1))
  done <"$rel_list"
  rm -f -- "$rel_list"
  ((found > 0)) || sc_die 24 "${d} holds no .json, .md, .txt or .sha256 file"
done

metrics_window='null'
if [[ -n "$metrics_outputs" ]]; then
  sc_step "CloudWatch export (GetMetricData, read-only) ${metrics_start} .. ${metrics_end}"
  export AWS_REGION
  AWS_REGION="$(jq -r '.region.value' "$metrics_outputs")"
  [[ "$AWS_REGION" =~ ^[a-z]{2}(-[a-z]+)+-[0-9]$ ]] || sc_die 24 "the outputs file names no Region"
  mkdir -p "${stage}/metrics"
  {
    sc_cw_set_services "$metrics_outputs" 60
    sc_cw_set_embedding "$metrics_outputs" 60
    sc_cw_set_recovery "$metrics_outputs" 60
  } | sc_cw_number >"${stage}/metrics/queries.json"
  sc_cw_export "${stage}/metrics/queries.json" "$metrics_start" "$metrics_end" "${stage}/metrics/cloudwatch.json" ||
    sc_die 40 "cloudwatch get-metric-data failed"
  rm -f -- "${stage}/metrics/queries.json"
  if sc_leak_scan "${stage}/metrics/cloudwatch.json"; then
    sc_die 92 "the metric export contains secret-like text; refused"
  fi
  add_item "$(jq -nc --arg s "cloudwatch:GetMetricData" --arg h "$(sc_sha256 "${stage}/metrics/cloudwatch.json")" \
    --argjson b "$(stat -c %s -- "${stage}/metrics/cloudwatch.json")" \
    '{source:$s, archivedAs:"metrics/cloudwatch.json", sha256:$h, bytes:$b}')"
  metrics_window="$(jq -nc --arg s "$metrics_start" --arg e "$metrics_end" --arg o "${metrics_outputs#"$SC_REPO_ROOT"/}" \
    '{start:$s, end:$e, outputsFile:$o, period:60}')"
fi

sc_step "archive.json and SHA256SUMS"
jq -n --arg kind "$kind" --arg id "$archive_id" --arg exp "$experiment_id" --arg sha "$(sc_git_sha)" \
  --argjson dirty "$(sc_tree_dirty && echo true || echo false)" --arg at "$(sc_utc_now)" \
  --arg dest "${dest#"$SC_REPO_ROOT"/}" --argjson items "$items" --argjson refs "$references" \
  --argjson metrics "$metrics_window" \
  '{schemaVersion:"scholarchain-evidence-archive-v1", kind:$kind, archiveId:$id,
    experimentId:(if $exp == "" then null else $exp end), destination:$dest,
    gitSha:$sha, treeDirty:$dirty, createdAt:$at, items:$items, referencedFiles:$refs,
    metricsWindow:$metrics,
    excluded:"plan.tfplan files, Terraform state, environment, key and credential files are never archived"}' \
  >"${stage}/archive.json"
sc_ev_checksums "$stage"
(cd "$stage" && sha256sum --quiet -c SHA256SUMS) || sc_die 24 "the staged archive does not verify against its SHA256SUMS"

sc_step "move into place"
sc_ev_finalize "$stage" "$dest"
trap - EXIT
printf 'ARCHIVE %s (%s files, %s referenced)\n' "${dest#"$SC_REPO_ROOT"/}" "$(jq 'length' <<<"$items")" "$(jq 'length' <<<"$references")"
sc_result "PASS evidence archived to ${dest#"$SC_REPO_ROOT"/} (local only; commit it to keep it)"

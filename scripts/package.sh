#!/usr/bin/env bash
# Build the ScholarChain job artifacts and the services image, and record what was built.
# Owner: infra-engineer. Local only: it pushes nothing and calls no cloud API (the push of the
# approved image stays in scripts/deploy.sh).
#
# Usage:
#   scripts/package.sh
#
# Steps:
#   1. sbt -batch packageJobs dockerLocal (one sbt process): the three EMR job jars
#      (hadoop/verifyJobJar, entityResolution/verifyJobJar, sparkAnalytics/verifyJobJar) and the
#      services image scholarchain-services:<git sha> (dockerLocal adds "-dirty" when the tree is
#      dirty, so a dirty build can never carry the clean tag that deploy.sh pushes).
#   2. Each jar's provenance manifest (scripts/lib/provenance.sh: ScholarChain-Git-Sha,
#      ScholarChain-Git-Dirty, ScholarChain-Job) must name this commit, this dirty state and its
#      job, so a stale jar from an earlier build is refused (exit 91).
#   3. The image must exist under the expected tag; its local image ID is recorded.
#
# Package manifest (Git-ignored): target/package/<UTC stamp>-<sha12>/
#   package-manifest.json  scholarchain-package-v1: git_sha, dirty, built_at, every job jar with
#                          path, sha256, size and provenance attributes, and the image (repository,
#                          tag, local image ID, size, creation time)
#   SHA256SUMS             sha256sum of the three job jars (paths relative to the repository)
# A dirty tree is recorded as "dirty": true (and the image tag ends in -dirty); deploy.sh and the
# cloud pipeline refuse anything not built from the clean approved commit.
#
# Prerequisites: those of scripts/check.sh, plus Docker with BuildKit (docker build
# --build-context) and unzip.
# Exit codes: 0 built and recorded; 2 usage; 10 tool missing; 91 build or packaging failed.
set -euo pipefail
IFS=$'\n\t'
SC_NAME="package"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/provenance.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/provenance.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }
if [[ $# -gt 0 ]]; then
  case "$1" in
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "package.sh takes no arguments" ;;
  esac
fi

cd "$SC_REPO_ROOT"
sc_step "preflight"
sc_require_cmd git jq sbt java docker unzip sha256sum timeout stat
docker info >/dev/null 2>&1 || sc_die 10 "the Docker daemon is not reachable (docker info failed)"
git_sha="$(sc_git_sha)"
dirty=false
if sc_tree_dirty; then
  dirty=true
  sc_warn "the source tree is dirty: this build is recorded as dirty (image tag ${git_sha}-dirty); deploy.sh refuses it"
fi
expected_tag="${git_sha}$($dirty && echo -dirty || true)"
out_dir="${SC_REPO_ROOT}/target/package/$(sc_utc_stamp)-${git_sha:0:12}"
mkdir -p "$out_dir"
sc_info "commit ${git_sha}; manifest directory ${out_dir#"$SC_REPO_ROOT"/}"
if pgrep -f 'xsbt.boot.Boot|sbt-launch|sbt\.ForkMain' >/dev/null 2>&1; then
  sc_warn "another sbt JVM is running on this machine; at most one sbt should run at a time (memory)"
fi
build_started="$(date +%s)"

sc_step "sbt -batch packageJobs dockerLocal (full output follows)"
set +e
timeout 7200 sbt -batch packageJobs dockerLocal 2>&1 | tee "${out_dir}/build.log"
build_status=${PIPESTATUS[0]}
set -e
[[ "$build_status" -eq 0 ]] || sc_die 91 "sbt packageJobs dockerLocal failed (exit ${build_status}); see ${out_dir#"$SC_REPO_ROOT"/}/build.log"
# The commit must not have moved during the build.
[[ "$(sc_git_sha)" == "$git_sha" ]] || sc_die 91 "HEAD changed during the build"

sc_step "job jars and their provenance"
find_jar() {
  local root="$1" pattern="$2" extra="${3:-}" found
  if [[ -n "$extra" ]]; then
    mapfile -t found < <(find "$root" -path '*/target/*' -path "$extra" -name "$pattern" -type f)
  else
    mapfile -t found < <(find "$root" -path '*/target/*' -name "$pattern" -type f)
  fi
  [[ ${#found[@]} -eq 1 ]] || sc_die 91 "expected exactly one ${pattern} under ${root#"$SC_REPO_ROOT"/}, found ${#found[@]} (run sbt clean first if old jars remain)"
  printf '%s\n' "${found[0]}"
}
jars_json='[]'
: >"${out_dir}/SHA256SUMS"
for spec in "hadoop:modules/hadoop:scholarchain-hadoop-*.jar:" \
  "entityResolution:modules/entity-resolution:scholarchain-entityResolution-*.jar:" \
  "sparkAnalytics:modules/spark:scholarchain-sparkAnalytics-*.jar:*scala-2.13*"; do
  IFS=: read -r job root pattern extra <<<"$spec"
  jar="$(find_jar "${SC_REPO_ROOT}/${root}" "$pattern" "$extra")"
  rel="${jar#"$SC_REPO_ROOT"/}"
  m_sha="$(sc_jar_manifest_attr "$jar" ScholarChain-Git-Sha)"
  m_dirty="$(sc_jar_manifest_attr "$jar" ScholarChain-Git-Dirty)"
  m_job="$(sc_jar_manifest_attr "$jar" ScholarChain-Job)"
  [[ "$m_sha" == "$git_sha" ]] || sc_die 91 "${rel} records ScholarChain-Git-Sha ${m_sha:-<none>}, not ${git_sha} (stale jar)"
  [[ "$m_dirty" == "$dirty" ]] || sc_die 91 "${rel} records ScholarChain-Git-Dirty ${m_dirty:-<none>}, but the tree is dirty=${dirty}"
  [[ "$m_job" == "$job" ]] || sc_die 91 "${rel} records ScholarChain-Job ${m_job:-<none>}, expected ${job}"
  (($(sc_mtime "$jar") >= build_started - 5)) ||
    sc_info "${rel} was not rebuilt by this run (sbt kept the up-to-date assembly); its manifest matches this commit"
  sum="$(sc_sha256 "$jar")"
  printf '%s  %s\n' "$sum" "$rel" >>"${out_dir}/SHA256SUMS"
  jars_json="$(jq -c --arg job "$job" --arg p "$rel" --arg h "$sum" --argjson b "$(stat -c %s -- "$jar")" \
    --arg ms "$m_sha" --arg md "$m_dirty" --arg mj "$m_job" \
    '. + [{job:$job, path:$p, sha256:$h, bytes:$b, manifest:{"ScholarChain-Git-Sha":$ms, "ScholarChain-Git-Dirty":$md, "ScholarChain-Job":$mj}}]' <<<"$jars_json")"
  printf '    %-17s %s sha256=%s\n' "$job" "$rel" "$sum"
done

sc_step "services image"
image="scholarchain-services:${expected_tag}"
image_json="$(docker image inspect "$image" --format '{{json .}}' 2>/dev/null)" ||
  sc_die 91 "the image ${image} was not built (dockerLocal tags scholarchain-services:<sha>[-dirty])"
image_id="$(jq -r .Id <<<"$image_json")"
printf '    %s image ID %s\n' "$image" "$image_id"

sc_step "package manifest"
jq -n --arg sha "$git_sha" --argjson dirty "$dirty" --arg at "$(sc_utc_now)" --argjson jars "$jars_json" \
  --arg repo "scholarchain-services" --arg tag "$expected_tag" --argjson img "$image_json" \
  '{schemaVersion:"scholarchain-package-v1", git_sha:$sha, dirty:$dirty, built_at:$at,
    jobs:$jars,
    image:{repository:$repo, tag:$tag, reference:($repo + ":" + $tag), image_id:$img.Id,
           bytes:$img.Size, created:$img.Created,
           labels:($img.Config.Labels // {})},
    note:"local build; pushed only by scripts/deploy.sh from a clean approved commit (tag = git_sha, never -dirty)"}' \
  >"${out_dir}/package-manifest.json"
printf 'PACKAGE MANIFEST %s\n' "${out_dir#"$SC_REPO_ROOT"/}/package-manifest.json"
sc_result "PASS built 3 job jars and ${image}$($dirty && echo ' (DIRTY tree: not deployable)' || true)"

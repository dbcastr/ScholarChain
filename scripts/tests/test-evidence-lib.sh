#!/usr/bin/env bash
# Offline self-tests of the evidence archive helpers (scripts/lib/evidence.sh) and the shared
# secret scan (scripts/lib/common.sh). Owner: infra-engineer. Sources the libraries only; never
# executes the gated archive script.
#
# Phase 13 review F2: every source is confined to its documented root by sc_ev_source (pwd -P, no
# '..', no symbolic link in any component, also with a trailing slash), symbolic links among the
# copied or referenced files are refused instead of skipped, and credential files of common tools
# are refused by name. Review F7: the secret scan fails closed on an unreadable or missing file
# and scans past NUL bytes.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-evidence-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/evidence.sh
source "${SC_T_REPO}/scripts/lib/evidence.sh"

src="${SC_T_TMP}/src"
mkdir -p "$src"
printf '{"plan_sha256":"%s"}\n' "$(printf 'f%.0s' {1..64})" >"${src}/metadata.json"
printf 'add=270 change=0 destroy=0\n' >"${src}/plan.log"
# Synthetic secret-like text, assembled at run time so this file itself holds no match.
printf 'key %s%s\n' "AKIA" "ABCDEFGHIJKLMNOP" >"${src}/leaky.log"
printf '{}' >"${src}/terraform.tfstate"
ln -s "${src}/metadata.json" "${src}/link.json"

# expect_exit <description> <code> <command...>: runs in a subshell (sc_die exits).
expect_exit() {
  local d="$1" want="$2" rc
  shift 2
  set +e
  ("$@") >"${SC_T_TMP}/out" 2>&1
  rc=$?
  set -e
  sc_t_eq "$d" "$want" "$rc"
}

echo "== evidence: copy, checksums, finalize"
stage="${SC_T_TMP}/stage-1"
mkdir -p "$stage"
item="$(sc_ev_copy "${src}/metadata.json" "$stage" plans/defaults/metadata.json)"
sc_t_eq "copied item records its archive name" plans/defaults/metadata.json "$(jq -r .archivedAs <<<"$item")"
sc_t_eq "copied item records the checksum" "$(sc_sha256 "${src}/metadata.json")" "$(jq -r .sha256 <<<"$item")"
sc_ev_copy "${src}/plan.log" "$stage" plans/defaults/plan.log >/dev/null
sc_ev_checksums "$stage"
if (cd "$stage" && sha256sum --quiet -c SHA256SUMS); then sc_t_pass "SHA256SUMS verifies"; else sc_t_fail "SHA256SUMS verifies"; fi
sc_t_eq "SHA256SUMS lists both files and not itself" 2 "$(wc -l <"${stage}/SHA256SUMS" | tr -d ' ')"

# Phase 13 repair 02, S1 (agent-report-03): a copied file that is itself named SHA256SUMS (the
# package directory's checksum list, archived as packages/<run>/SHA256SUMS) must be covered by the
# top-level SHA256SUMS. Only the top-level ./SHA256SUMS is excluded.
stage_n="${SC_T_TMP}/stage-nested"
mkdir -p "${stage_n}/packages/run-1" "${stage_n}/plans/defaults"
printf '%s  hadoop.jar\n' "$(printf '0%.0s' {1..64})" >"${stage_n}/packages/run-1/SHA256SUMS"
printf '{}\n' >"${stage_n}/packages/run-1/package-manifest.json"
printf '{}\n' >"${stage_n}/plans/defaults/metadata.json"
sc_ev_checksums "$stage_n"
sc_t_eq "SHA256SUMS lists the nested packages/run-1/SHA256SUMS" 1 \
  "$(grep -c '  packages/run-1/SHA256SUMS$' "${stage_n}/SHA256SUMS" || true)"
sc_t_eq "SHA256SUMS lists all three files and not itself" 3 "$(wc -l <"${stage_n}/SHA256SUMS" | tr -d ' ')"
# Review-report-03 T2: the first run cannot list the top-level SHA256SUMS because it does not exist
# yet, so the exclusion is tested on a second run over the same stage, when it does exist.
cp -- "${stage_n}/SHA256SUMS" "${SC_T_TMP}/sums-first-run"
sc_ev_checksums "$stage_n"
sc_t_eq "a second run over a stage with a top-level SHA256SUMS still lists exactly three files" 3 \
  "$(wc -l <"${stage_n}/SHA256SUMS" | tr -d ' ')"
sc_t_eq "SHA256SUMS does not list the top-level SHA256SUMS" 0 "$(grep -c '  SHA256SUMS$' "${stage_n}/SHA256SUMS" || true)"
if cmp -s -- "${SC_T_TMP}/sums-first-run" "${stage_n}/SHA256SUMS"; then
  sc_t_pass "the second run writes the same SHA256SUMS as the first"
else
  sc_t_fail "the second run writes the same SHA256SUMS as the first"
fi
if (cd "$stage_n" && sha256sum --quiet -c SHA256SUMS); then sc_t_pass "SHA256SUMS with a nested SHA256SUMS verifies"; else sc_t_fail "SHA256SUMS with a nested SHA256SUMS verifies"; fi
printf 'tampered\n' >>"${stage_n}/packages/run-1/SHA256SUMS"
if (cd "$stage_n" && sha256sum --quiet -c SHA256SUMS) >/dev/null 2>&1; then
  sc_t_fail "a tampered nested SHA256SUMS is detected by the top-level SHA256SUMS"
else
  sc_t_pass "a tampered nested SHA256SUMS is detected by the top-level SHA256SUMS"
fi

dest="${SC_T_TMP}/archive/evidence"
sc_ev_finalize "$stage" "$dest"
if [[ -f "${dest}/plans/defaults/metadata.json" && ! -e "$stage" ]]; then
  sc_t_pass "finalize moved the archive into place"
else
  sc_t_fail "finalize moved the archive into place"
fi

echo "== evidence: refusals"
stage2="${SC_T_TMP}/stage-2"
mkdir -p "$stage2"
mkfifo "${src}/pipe.json"
expect_exit "an existing destination is never overwritten (26)" 26 sc_ev_finalize "$stage2" "$dest"
expect_exit "a state file is refused (92)" 92 sc_ev_copy "${src}/terraform.tfstate" "$stage2" x.json
expect_exit "a plan file name is refused (92)" 92 sc_ev_copy "${src}/metadata.json" "$stage2" plan.tfplan
expect_exit "a symbolic link is refused (92)" 92 sc_ev_copy "${src}/link.json" "$stage2" link.json
expect_exit "a FIFO is refused, not read (92)" 92 sc_ev_copy "${src}/pipe.json" "$stage2" pipe.json
expect_exit "secret-like text is refused (92)" 92 sc_ev_copy "${src}/leaky.log" "$stage2" leaky.log
sc_t_nogrep "the refusal does not print the secret-like text" "ABCDEFGHIJKLMNOP" "${SC_T_TMP}/out"
sc_t_grep "the refusal names the file and line" 'leaky.log:1' "${SC_T_TMP}/out"
# A docker config.json "auth" value under an innocent name: refused by content.
printf '{"auths":{"111111111111.dkr.ecr.us-east-1.amazonaws.com":{"auth":"%s"}}}\n' "$(printf 'QVdTOm%.0s' {1..8})" >"${src}/registry.json"
expect_exit "a registry auth value is refused by content (92)" 92 sc_ev_copy "${src}/registry.json" "$stage2" registry.json
expect_exit "a missing source is refused (24)" 24 sc_ev_copy "${src}/absent.json" "$stage2" absent.json
expect_exit "a path outside the archive is refused" 2 sc_ev_copy "${src}/plan.log" "$stage2" ../escape.log
if [[ -z "$(find "$stage2" -type f)" ]]; then sc_t_pass "nothing was staged by the refused copies"; else sc_t_fail "nothing was staged by the refused copies"; fi

echo "== evidence: forbidden names"
for n in a/terraform.tfstate a/x.tfstate.backup a/terraform.tfstate.1700000000.backup p/plan.tfplan e/course.tfvars \
  .env .env.local x/.envrc k.pem k.key c.p12 k.jks k.ppk home/.aws/config secrets/x.json x/secret/y \
  home/.docker/config.json home/.netrc home/_netrc home/.npmrc home/.pypirc home/.config/gh/hosts.yml \
  home/.git-credentials home/.pgpass home/.kube/config home/.terraform.d/credentials.tfrc.json \
  home/.gnupg/pubring.kbx id_dsa id_ed25519.pub db-credentials.json api-token NEW_SECRET.txt; do
  if sc_ev_forbidden_name "$n"; then sc_t_pass "forbidden: ${n}"; else sc_t_fail "forbidden: ${n}"; fi
done
for n in metadata.json summary.json plan.sha256 check.log run-manifest.json deployed-images.json local.env.example \
  package-manifest.json SHA256SUMS smoke-test.json release-notes.md config.json; do
  if sc_ev_forbidden_name "$n"; then sc_t_fail "allowed: ${n}"; else sc_t_pass "allowed: ${n}"; fi
done

echo "== evidence: source confinement (sc_ev_source)"
repo="${SC_T_TMP}/repo"
mkdir -p "${repo}/target/check/run1" "${repo}/docs" "${repo}/other" "${repo}/reports/releases/r1" "${repo}/reports/deployments/d1"
printf 'log\n' >"${repo}/target/check/run1/check.log"
printf '{}\n' >"${repo}/reports/deployments/d1/outputs.json"
ln -s "${repo}/other" "${repo}/target/check/link"
ln -s "${repo}/target/check/run1" "${SC_T_TMP}/outside-link"
mkdir -p "${SC_T_TMP}/home/.docker"
printf '{"auths":{}}\n' >"${SC_T_TMP}/home/.docker/config.json"
# A second repository whose target/ is a symbolic link: the textual path matches the root, but an
# intermediate component is a link.
repo_b="${SC_T_TMP}/repo-b"
mkdir -p "${repo_b}/build-out/check/run1"
ln -s "${repo_b}/build-out" "${repo_b}/target"
SC_REPO_ROOT="$repo"
RE_CHECK='^target/check/[A-Za-z0-9._-]+$'
RE_REL='^reports/releases/[A-Za-z0-9._-]+$'
RE_OUT='^reports/deployments/[A-Za-z0-9._-]+/outputs\.json$'
check_src() { sc_ev_source "$1" d --check-dir "target/check/<run>" "$RE_CHECK"; }
phys_run1="$(cd -P "${repo}/target/check/run1" && pwd -P)"

sc_t_eq "an absolute path inside the root resolves" "$phys_run1" "$(check_src "${repo}/target/check/run1")"
sc_t_eq "a relative path resolves from the working directory" "$phys_run1" "$(cd "$repo" && check_src target/check/run1)"
sc_t_eq "a trailing slash on a real directory is accepted" "$phys_run1" "$(check_src "${repo}/target/check/run1/")"
sc_t_eq "'.' components and doubled slashes are normalised" "$phys_run1" "$(cd "$repo" && check_src ./target/./check//run1/)"
sc_t_eq "an outputs file under reports/deployments resolves" "$(cd -P "${repo}/reports/deployments/d1" && pwd -P)/outputs.json" \
  "$(sc_ev_source "${repo}/reports/deployments/d1/outputs.json" f --metrics-outputs "reports/deployments/<D>/outputs.json" "$RE_OUT")"
expect_exit "a directory outside the repository is refused (92; the review's .docker case)" 92 \
  sc_ev_source "${SC_T_TMP}/home/.docker" d --release-dir "reports/releases/<r>" "$RE_REL"
sc_t_grep "the refusal names the documented root" 'reports/releases/<r>' "${SC_T_TMP}/out"
expect_exit "a directory inside the repository but outside the option's root is refused (92)" 92 check_src "${repo}/docs"
expect_exit "a release directory given for --check-dir is refused (92)" 92 check_src "${repo}/reports/releases/r1"
expect_exit "a '..' component is refused (92)" 92 check_src "${repo}/target/check/../check/run1"
expect_exit "a relative '..' escape is refused (92)" 92 check_src "../repo/target/check/run1"
expect_exit "a symbolic link as the last component is refused (92)" 92 check_src "${repo}/target/check/link"
expect_exit "a symbolic link with a trailing slash is refused (92)" 92 check_src "${repo}/target/check/link/"
expect_exit "a link outside the repository pointing inside is refused (92)" 92 check_src "${SC_T_TMP}/outside-link"
# Runs in expect_exit's subshell, so the SC_REPO_ROOT change does not leak.
check_src_repo_b() {
  SC_REPO_ROOT="$repo_b"
  check_src "${repo_b}/target/check/run1"
}
expect_exit "a symbolic link in an intermediate component is refused (92)" 92 check_src_repo_b
sc_t_grep "the refusal names the linked component" 'symbolic link at target' "${SC_T_TMP}/out"
expect_exit "a missing directory is refused (24)" 24 check_src "${repo}/target/check/absent"
expect_exit "a file given as a directory source is refused (92: not the option's root)" 92 check_src "${repo}/target/check/run1/check.log"
expect_exit "a missing outputs file is refused (24)" 24 \
  sc_ev_source "${repo}/reports/deployments/d2/outputs.json" f --metrics-outputs "reports/deployments/<D>/outputs.json" "$RE_OUT"
expect_exit "an outputs file outside reports/deployments is refused (92)" 92 \
  sc_ev_source "${repo}/target/check/run1/check.log" f --metrics-outputs "reports/deployments/<D>/outputs.json" "$RE_OUT"
expect_exit "a control character in a path is refused (92)" 92 check_src "${repo}/target/check/run1"$'\n'
expect_exit "an empty path is refused (2)" 2 check_src ""

echo "== evidence: listings surface links so they are refused, not skipped"
rel_dir="${repo}/reports/releases/r1"
printf '{}\n' >"${rel_dir}/release.json"
printf '# notes\n' >"${rel_dir}/notes.md"
printf 'bin\n' >"${rel_dir}/image.bin"
mkdir -p "${rel_dir}/sub.json"
ln -s "${SC_T_TMP}/home/.docker/config.json" "${rel_dir}/docker.json"
mapfile -d '' -t listed < <(sc_ev_list_release "$rel_dir")
sc_t_eq "the release listing has the two files and the link, not the directory or other names" \
  "docker.json,notes.md,release.json" "$(for f in "${listed[@]}"; do basename "$f"; done | paste -sd, -)"
stage3="${SC_T_TMP}/stage-3"
mkdir -p "$stage3"
expect_exit "the listed link is refused by the copy (92)" 92 sc_ev_copy "${rel_dir}/docker.json" "$stage3" releases/r1/docker.json
raw_dir="${repo}/experiments/exp-one/raw/run-000001"
mkdir -p "${raw_dir}/sub"
printf 'a,b\n' >"${raw_dir}/requests.csv"
printf '{}\n' >"${raw_dir}/sub/cloudwatch.json"
ln -s "${repo}/other" "${raw_dir}/linked-dir"
mapfile -d '' -t listed < <(sc_ev_list_tree "$raw_dir")
sc_t_eq "the raw tree listing includes nested files and the directory link" \
  "linked-dir,requests.csv,sub/cloudwatch.json" "$(for f in "${listed[@]}"; do printf '%s\n' "${f#"$raw_dir"/}"; done | paste -sd, -)"
expect_exit "a referenced symbolic link is refused (92)" 92 sc_ev_reference "${raw_dir}/linked-dir"
expect_exit "a missing referenced file is refused (24)" 24 sc_ev_reference "${raw_dir}/absent.csv"
sc_t_eq "a regular referenced file is recorded by checksum" "$(sc_sha256 "${raw_dir}/requests.csv")" \
  "$(sc_ev_reference "${raw_dir}/requests.csv" | jq -r .sha256)"

echo "== shared secret scan"
if sc_leak_scan "${src}/leaky.log"; then sc_t_pass "scan finds an access key ID"; else sc_t_fail "scan finds an access key ID"; fi
if sc_leak_scan "${src}/plan.log"; then sc_t_fail "scan passes clean text"; else sc_t_pass "scan passes clean text"; fi
printf 'Authorization: Bearer %s\n' "$(printf 'z%.0s' {1..40})" >"${src}/bearer.txt"
if sc_leak_scan "${src}/bearer.txt"; then sc_t_pass "scan finds a bearer token"; else sc_t_fail "scan finds a bearer token"; fi
printf 'header\0binary %s%s\n' "AKIA" "QRSTUVWXYZ234567" >"${src}/after-nul.bin"
if sc_leak_scan "${src}/after-nul.bin"; then sc_t_pass "scan finds a secret after a NUL byte (binary scanned as text)"; else sc_t_fail "scan finds a secret after a NUL byte (binary scanned as text)"; fi
if sc_leak_scan "${src}/missing.log" 2>/dev/null; then sc_t_pass "a missing file fails closed (treated as secret-like)"; else sc_t_fail "a missing file fails closed (treated as secret-like)"; fi
if sc_leak_scan "${src}/plan.log" "${src}/missing.log" 2>/dev/null; then sc_t_pass "a clean file plus a missing file fails closed"; else sc_t_fail "a clean file plus a missing file fails closed"; fi
sc_t_grep "the report marks the missing file unreadable" 'missing.log:unreadable' <(sc_leak_scan_report "${src}/missing.log")
printf 'clean\n' >"${src}/locked.log"
chmod 000 "${src}/locked.log"
if [[ -r "${src}/locked.log" ]]; then
  sc_t_pass "unreadable-file case skipped (running with privileges that read mode 000 files)"
else
  if sc_leak_scan "${src}/locked.log" 2>/dev/null; then sc_t_pass "an unreadable file fails closed"; else sc_t_fail "an unreadable file fails closed"; fi
fi
chmod 600 "${src}/locked.log"

sc_t_done test-evidence-lib

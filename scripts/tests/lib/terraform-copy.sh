# shellcheck shell=bash
# Shared helpers of the Terraform self-tests (test-terraform-tags.sh, test-terraform-state-machine-kms.sh,
# test-terraform-emr-release.sh, test-terraform-emr-network.sh, test-terraform-ingress.sh,
# test-terraform-service-rollback-passrole.sh, test-terraform-scaling.sh,
# test-terraform-course-inputs.sh, test-terraform-dashboard.sh, test-terraform-embedding-provider.sh,
# test-terraform-neptune-load-only.sh).
# Owner: infra-engineer. Sourced, never executed, after lib/harness.sh, sc_t_isolate and sc_t_tmp
# (it uses SC_T_REPO and SC_T_TMP). Moved unchanged from test-terraform-tags.sh in Phase 14 repair
# 12, except that the provider cache selection is the function sc_tf_select_cache and tf_test
# takes the one test file to run.
#
# Terraform runs in a private copy of the paths the root module reads (an allowlist, infra_files),
# with a private TF_DATA_DIR, so the working data of plan.sh is never touched; `init
# -backend=false -lockfile=readonly` uses the committed provider lock. No Terraform state, saved
# plan or backend settings file is ever read or copied: infra_copy refuses one (exit 10).
# Network: none, except the pinned provider when no cache holds it (sc_tf_select_cache).

SC_TF_ROOT="${SC_T_REPO}/infra/terraform"
unset TF_WORKSPACE TF_CLI_ARGS TF_CLI_ARGS_init TF_CLI_ARGS_test TF_CLI_CONFIG_FILE
export TF_IN_AUTOMATION=1 TF_INPUT=0 CHECKPOINT_DISABLE=1

# dir_h1 <dir>: the Terraform "h1:" package hash of an unpacked provider directory (Go dirhash
# Hash1: SHA-256 over the sorted "<sha256 hex>  <relative path>" lines, base64). The hex digest is
# turned into its 32 raw bytes with the bash printf builtin (%b and \xHH escapes; NUL bytes are
# written, never stored in a variable), so only bash and coreutils are needed (no xxd).
dir_h1() {
  local f h hex esc i
  (
    cd "$1" || exit 1
    hex="$(find . -type f -printf '%P\n' | LC_ALL=C sort | while IFS= read -r f; do
      h="$(sha256sum <"$f")"
      printf '%s  %s\n' "${h%% *}" "$f"
    done | sha256sum | cut -d' ' -f1)" || exit 1
    [[ "$hex" =~ ^[0-9a-f]{64}$ ]] || exit 1
    esc=""
    for ((i = 0; i < 64; i += 2)); do esc+="\\x${hex:i:2}"; done
    printf '%b' "$esc" | base64
  )
}

# lock_providers <lock file>: one line per provider, <address>|<version>|<space-separated h1 hashes>.
lock_providers() {
  awk '
    /^provider "/ { split($0, a, "\""); addr = a[2]; ver = ""; hs = "" }
    /^[[:space:]]+version[[:space:]]*=/ { split($0, a, "\""); ver = a[2] }
    /"h1:/ { split($0, a, "\""); hs = hs " " a[2] }
    /^}/ { if (addr != "") print addr "|" ver "|" hs; addr = "" }
  ' "$1"
}

# cache_usable <cache dir>: 0 when the cache holds, for this platform, every provider of the
# committed lock file with content matching one of its h1 hashes (then `init` uses the cached
# package and writes nothing); 1 otherwise, including any error.
cache_usable() {
  local cache="$1" platform addr ver hashes dir h n=0
  [[ -d "$cache" ]] || return 1
  platform="$(timeout 60 terraform version -json 2>/dev/null | jq -r '.platform // empty')" || return 1
  [[ "$platform" =~ ^[a-z0-9]+_[a-z0-9]+$ ]] || return 1
  while IFS='|' read -r addr ver hashes; do
    n=$((n + 1))
    dir="${cache}/${addr}/${ver}/${platform}"
    [[ -n "$ver" && -d "$dir" ]] || return 1
    h="$(dir_h1 "$dir")" || return 1
    [[ " ${hashes} " == *" h1:${h} "* ]] || return 1
  done < <(lock_providers "${SC_TF_ROOT}/.terraform.lock.hcl")
  ((n > 0))
}

# sc_tf_select_cache: exports TF_PLUGIN_CACHE_DIR (the caller's value, the repository cache when
# it already holds the locked provider, else a private cache under SC_T_TMP) and prints the choice.
sc_tf_select_cache() {
  if [[ -n "${TF_PLUGIN_CACHE_DIR:-}" ]]; then
    echo "provider cache: TF_PLUGIN_CACHE_DIR set by the caller"
  elif cache_usable "${SC_TF_ROOT}/.terraform/plugin-cache"; then
    export TF_PLUGIN_CACHE_DIR="${SC_TF_ROOT}/.terraform/plugin-cache"
    echo "provider cache: infra/terraform/.terraform/plugin-cache (holds the locked provider; read only)"
  else
    export TF_PLUGIN_CACHE_DIR="${SC_T_TMP}/plugin-cache"
    mkdir -p "$TF_PLUGIN_CACHE_DIR"
    echo "provider cache: private (no usable repository cache; init downloads the pinned provider from the registry)"
  fi
}

# tf_test <infra copy> <log> <test file> <var files...>: init (once per copy) and terraform test of
# the one test file (repository-relative to infra/terraform, for example tests/tags.tftest.hcl);
# returns the test's exit code.
tf_test() {
  local copy="$1" log="$2" filter="$3" rc=0
  shift 3
  local -a args=()
  local f
  for f in "$@"; do args+=("-var-file=environments/${f}"); done
  if [[ ! -d "${copy}.tfdata" ]]; then
    if ! TF_DATA_DIR="${copy}.tfdata" timeout 900 terraform -chdir="${copy}/terraform" init \
      -backend=false -input=false -no-color -lockfile=readonly >"${log}.init" 2>&1; then
      cat "${log}.init"
      return 99
    fi
  fi
  TF_DATA_DIR="${copy}.tfdata" timeout 600 terraform -chdir="${copy}/terraform" test -no-color \
    "-filter=${filter}" "${args[@]}" >"$log" 2>&1 || rc=$?
  return "$rc"
}

# infra_files: the repository-relative files the root module and its test read (an allowlist):
# the configuration and lock file, the test files, the environment files, and the files read
# through path.module (config.tf: infra/config/scholarchain-config-<environment>.yaml and, since
# Phase 15 work order 13, the course input files infra/config/inputs/*.yaml; emr.tf:
# infra/emr/bootstrap/*.sh and infra/emr/steps/*.sh). Never the bootstrap module, backends/,
# .terraform/ or any state or plan file.
infra_files() {
  (
    cd "$SC_T_REPO" || exit 1
    shopt -s nullglob
    local f
    for f in infra/terraform/*.tf infra/terraform/.terraform.lock.hcl \
      infra/terraform/tests/*.tftest.hcl infra/terraform/environments/*.tfvars \
      infra/config/scholarchain-config-*.yaml infra/config/inputs/scholarchain-config-*.yaml \
      infra/emr/bootstrap/*.sh infra/emr/steps/*.sh; do
      [[ -f "$f" ]] && printf '%s\n' "$f"
    done
  )
}

# forbidden_paths: reads paths on stdin, prints each that names Terraform state, a saved plan or
# backend settings (*.tfstate*, *.tfplan, backends/*.s3.hcl, anything under .terraform/).
forbidden_paths() {
  grep -E '(\.tfstate|\.tfplan$|(^|/)backends/[^/]*\.s3\.hcl$|(^|/)\.terraform/)' || true
}

# infra_copy <name>: a private copy of the infra_files allowlist under SC_T_TMP/<name>/infra;
# prints its path. Fails closed (exit 10) when a listed path is forbidden or the copy holds one.
infra_copy() {
  local dst="${SC_T_TMP}/$1" bad
  local -a files=()
  mapfile -t files < <(infra_files)
  bad="$(printf '%s\n' "${files[@]}" | forbidden_paths)"
  if [[ -n "$bad" || ${#files[@]} -lt 20 ]]; then
    printf 'REFUSED: the infra copy list holds a state, plan or backend file, or is incomplete (%d files): %s\n' "${#files[@]}" "$bad" >&2
    exit 10
  fi
  mkdir -p "$dst"
  tar -C "$SC_T_REPO" -cf - -- "${files[@]}" | tar -C "$dst" -xf -
  bad="$(cd "$dst" && find . -mindepth 1 | forbidden_paths)"
  if [[ -n "$bad" ]]; then
    printf 'REFUSED: the private infra copy holds a state, plan or backend file: %s\n' "$bad" >&2
    exit 10
  fi
  printf '%s/infra' "$dst"
}

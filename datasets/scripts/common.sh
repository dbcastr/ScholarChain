#!/usr/bin/env bash
# ScholarChain dataset scripts: shared helpers. Owner: dataset-engineer.
#
# Sourced by the fetch-*.sh scripts. Never executed directly.
#
# Guarantees every fetch script inherits:
#   * Downloads land in a cache OUTSIDE the repository by default
#     (SCHOLARCHAIN_DATASET_CACHE, else $XDG_CACHE_HOME/scholarchain/datasets,
#     else $HOME/.cache/scholarchain/datasets), so raw data is never committed.
#   * Every non-range transfer has a hard byte cap (--max-filesize) and a timeout.
#   * Range (head) transfers fetch an exact, small byte window.
#   * Idempotency: an output that already exists with the expected size is reused.
#   * Full-corpus retrieval needs BOTH --full and --confirm-full-download, and the
#     expected size is printed before anything is transferred.
#   * No credentials are read, printed, or stored. Optional contact e-mail for
#     polite API pools comes only from the SCHOLARCHAIN_CONTACT_EMAIL variable.
#   * Nothing is uploaded to S3. Raw-zone uploads run through approved pipeline
#     scripts under scripts/ (owner: infra-engineer).

set -euo pipefail

SC_SCRIPTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SC_DATASETS_DIR="$(cd "${SC_SCRIPTS_DIR}/.." && pwd)"
SC_REPO_ROOT="$(cd "${SC_DATASETS_DIR}/.." && pwd)"
SC_PY_LIB="${SC_SCRIPTS_DIR}/lib/sc_datasets.py"

SC_CACHE="${SCHOLARCHAIN_DATASET_CACHE:-${XDG_CACHE_HOME:-${HOME}/.cache}/scholarchain/datasets}"

# Hard cap for any single non-range download in sample/metadata mode (bytes).
SC_MAX_SMALL_BYTES="${SCHOLARCHAIN_MAX_SMALL_BYTES:-8388608}" # 8 MiB
SC_CURL_TIMEOUT="${SCHOLARCHAIN_CURL_TIMEOUT:-120}"
SC_USER_AGENT="ScholarChain-dataset-scripts/1.0 (CS441 course project; bounded sampling)"

sc_log() { printf '[%s] %s\n' "${SC_DATASET:-datasets}" "$*" >&2; }
sc_die() { printf '[%s] ERROR: %s\n' "${SC_DATASET:-datasets}" "$*" >&2; exit 1; }

sc_require_cmd() {
  local c
  for c in "$@"; do
    command -v "$c" >/dev/null 2>&1 || sc_die "required command not found: $c"
  done
}

sc_cache_dir() {
  # Usage: sc_cache_dir <dataset> <snapshot-or-label>
  local d="${SC_CACHE}/$1/$2"
  case "$d" in
    "${SC_REPO_ROOT}"/*)
      if [[ "${SCHOLARCHAIN_ALLOW_CACHE_IN_REPO:-0}" != "1" ]]; then
        sc_die "cache dir ${d} is inside the repository; set SCHOLARCHAIN_DATASET_CACHE outside it"
      fi
      ;;
  esac
  mkdir -p "$d"
  printf '%s' "$d"
}

sc_file_size() { stat -c %s "$1" 2>/dev/null || stat -f %z "$1"; }

# Optional polite-pool contact. Only the variable NAME appears in the repository.
sc_mailto_query() {
  if [[ -n "${SCHOLARCHAIN_CONTACT_EMAIL:-}" ]]; then
    printf 'mailto=%s' "${SCHOLARCHAIN_CONTACT_EMAIL}"
  fi
}

sc_curl() {
  # Bounded GET. Usage: sc_curl <url> <outfile> [max-bytes]
  local url="$1" out="$2" max="${3:-$SC_MAX_SMALL_BYTES}"
  curl --fail --silent --show-error --location \
    --max-time "${SC_CURL_TIMEOUT}" --max-filesize "${max}" \
    --user-agent "${SC_USER_AGENT}" \
    --output "${out}.part" "${url}"
  mv "${out}.part" "${out}"
}

sc_doi_url_quote() {
  # Normalize a DOI (identifiers.yaml) and percent-encode it for an HTTP API path. Fails on an
  # invalid DOI. Usage: sc_doi_url_quote <doi> [--keep-slash]
  python3 -I -B "${SC_PY_LIB}" doi-url-quote "$@"
}

sc_doi_cache_key() {
  # Injective, filename-safe cache key derived from the NORMALIZED DOI (sc_datasets.doi_cache_key):
  # case and resolver-prefix variants share one entry, and distinct DOIs never share one. Fails on
  # an invalid DOI. Usage: sc_doi_cache_key <doi>
  python3 -I -B "${SC_PY_LIB}" doi-cache-key "$1"
}

sc_fetch_small() {
  # Idempotent bounded GET: reuse a non-empty existing file unless SC_REFRESH=1.
  local url="$1" out="$2" max="${3:-$SC_MAX_SMALL_BYTES}"
  if [[ -s "$out" && "${SC_REFRESH:-0}" != "1" ]]; then
    sc_log "reuse ${out}"
    return 0
  fi
  sc_log "GET ${url} (cap ${max} bytes)"
  sc_curl "$url" "$out" "$max"
}

sc_fetch_range() {
  # Idempotent byte-range GET of the first <bytes> bytes. Usage: sc_fetch_range <url> <out> <bytes>
  local url="$1" out="$2" bytes="$3"
  if (( bytes <= 0 || bytes > SC_MAX_SMALL_BYTES )); then
    sc_die "range ${bytes} outside (0, ${SC_MAX_SMALL_BYTES}]; raise SCHOLARCHAIN_MAX_SMALL_BYTES deliberately if needed"
  fi
  if [[ -f "$out" && "$(sc_file_size "$out")" == "$bytes" && "${SC_REFRESH:-0}" != "1" ]]; then
    sc_log "reuse ${out} (${bytes} bytes)"
    return 0
  fi
  sc_log "GET first ${bytes} bytes of ${url}"
  curl --fail --silent --show-error --location \
    --max-time "${SC_CURL_TIMEOUT}" --user-agent "${SC_USER_AGENT}" \
    --range "0-$((bytes - 1))" --output "${out}.part" "${url}"
  local got
  got="$(sc_file_size "${out}.part")"
  if [[ "$got" != "$bytes" ]]; then
    rm -f "${out}.part"
    sc_die "expected ${bytes} bytes from range request, got ${got} (server may ignore Range; refusing to continue)"
  fi
  mv "${out}.part" "${out}"
}

sc_head_headers() {
  # HEAD request; prints selected headers (size, ETag, Last-Modified). No body transferred.
  curl --fail --silent --show-error --location --head \
    --max-time "${SC_CURL_TIMEOUT}" --user-agent "${SC_USER_AGENT}" "$1" |
    tr -d '\r' | grep -i -E '^(content-length|etag|last-modified):' || true
}

sc_human_bytes() {
  python3 -I -B -c 'import sys
n=float(sys.argv[1]); u=["B","KiB","MiB","GiB","TiB"]; i=0
while n>=1024 and i<len(u)-1: n/=1024; i+=1
print(f"{n:.2f} {u[i]}")' "$1"
}

sc_require_full_optin() {
  # Usage: sc_require_full_optin <expected-bytes-or-text> <confirm-flag-value 0|1> <description>
  local expected="$1" confirmed="$2" what="$3"
  sc_log "FULL RETRIEVAL REQUESTED: ${what}"
  sc_log "expected size: ${expected}"
  sc_log "destination: ${SC_CACHE} (local disk; nothing is uploaded to S3 by this script)"
  if [[ "$confirmed" != "1" ]]; then
    sc_log "refusing to download: re-run with --full --confirm-full-download after checking disk space and cost approval"
    exit 3
  fi
}

sc_sha256_file() { sha256sum "$1" | awk '{print $1}'; }
sc_md5_file() { md5sum "$1" | awk '{print $1}'; }

#!/usr/bin/env bash
# ScholarChain dataset scripts: shared helpers. Owner: dataset-engineer.
#
# Sourced by the fetch-*.sh scripts. Never executed directly.
#
# Guarantees every fetch script inherits:
#   * Downloads land in a cache OUTSIDE the repository by default
#     (SCHOLARCHAIN_DATASET_CACHE, else $XDG_CACHE_HOME/scholarchain/datasets,
#     else $HOME/.cache/scholarchain/datasets), so raw data is never committed.
#   * Every sample, metadata, and API transfer (sc_curl, sc_fetch_small, sc_fetch_range, and the
#     api_get helpers built on sc_capped_curl) has a timeout and a hard byte cap that holds whatever
#     the server does: a 200 that ignores Range, a missing or false Content-Length, a chunked or
#     close-delimited body, or a 206 that sends more than its Content-Range. Two layers enforce it:
#       1. curl --max-filesize <cap>: refuses a declared Content-Length above the cap before the body
#          starts, and on curl >= 8.4.0 also aborts a body of unknown length once it passes the cap.
#       2. The body is written through `head -c <cap+1>`, which works with every curl version. If it
#          fills, head exits, curl's next write fails, the connection closes, and the helper deletes
#          the partial file and fails with "exceeded the <cap>-byte cap".
#     Slack: at most cap+1 body bytes ever reach disk. Bytes already in OS buffers when the transfer
#     stops (the 64 KiB pipe, one curl receive buffer, the TCP receive window: at most a few MiB) are
#     read off the socket and discarded. tests/test-bounded-transfers.sh measures this against a
#     loopback stub that streams 256 MiB.
#   * Range (head) transfers fetch an exact, small byte window: the response must be HTTP 206 and
#     exactly <bytes> long, or the helper fails.
#   * Full retrievals (opt-in only) target a published size, but not all through these helpers, and
#     not all with a client-side byte cap:
#       - sc_fetch_full (fetch-dblp.sh, fetch-orcid.sh, fetch-opencitations.sh) resumes with Range
#         and is capped at the published size minus the bytes already on disk, through the same two
#         layers. No --max-time (multi-GB files); the byte cap is what bounds it. Bytes beyond the
#         cap are never kept.
#       - fetch-openalex.sh --full uses the aws CLI, anonymously, on exactly the objects listed in the
#         snapshot manifest. Per object, head-object must report the manifest size, else the run
#         stops before THAT object's transfer (objects already downloaded are kept). Then one ranged
#         get-object (--if-match the ETag) requests only the missing bytes. The aws CLI has no
#         client-side byte cap like curl --max-filesize, so this bound relies on S3 honouring the
#         requested Range: the received Content-Range and byte count are checked only after receipt,
#         and on a mismatch that object's partial data is deleted and the run stops. Objects under
#         the prefix that the manifest does not list are never requested. The printed size (sum of
#         the listed sizes) bounds what is requested; it is not a client-enforced limit on bytes
#         received.
#       - fetch-crossref.sh --full uses aria2c on a magnet link. Its size is fixed by the torrent's
#         info dictionary, which the info-hash pins; these helpers do not cap it.
#   * Idempotency: an output that already exists with the expected size is reused.
#     (fetch-crossref.sh --full delegates resume and reuse to aria2c --continue=true.)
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

sc_last_http_status() {
  # Final HTTP status code in a curl --dump-header file (the last response after redirects).
  [[ -f "$1" ]] || return 0
  tr -d '\r' < "$1" | awk '/^HTTP\//{s=$2} END{print s}'
}

sc_capped_curl() {
  # Byte-capped GET primitive used by every sample, metadata, and API transfer.
  # Usage: sc_capped_curl <part-file> <max-bytes> <curl-args... including the URL>
  # Writes the body to <part-file> through `head -c max+1` (see the header for the two layers).
  # Returns 0 when curl succeeded and the body is <= max bytes. Otherwise deletes <part-file>, logs
  # the reason, and returns 2 if the body exceeded the cap or 1 for any other failure. stdin is
  # passed to curl (fetch-openalex.sh feeds a --config on it).
  local part="$1" max="$2"; shift 2
  if [[ ! "$max" =~ ^[0-9]+$ ]] || (( max <= 0 )); then
    sc_log "invalid byte cap: ${max}"
    return 1
  fi
  local -a st=(0 0)
  curl --fail --silent --show-error --location \
    --max-time "${SC_CURL_TIMEOUT}" --max-filesize "${max}" \
    --user-agent "${SC_USER_AGENT}" "$@" --output - |
    head -c "$((max + 1))" > "${part}" || st=("${PIPESTATUS[@]}")
  local got
  got="$(sc_file_size "${part}" 2>/dev/null || echo 0)"
  if (( got > max )) || [[ "${st[0]}" == "63" ]]; then
    rm -f "${part}"
    sc_log "ABORTED: response body exceeded the ${max}-byte cap; transfer stopped and partial file deleted (curl exit ${st[0]})"
    return 2
  fi
  if [[ "${st[0]}" != "0" || "${st[1]:-0}" != "0" ]]; then
    rm -f "${part}"
    sc_log "transfer failed (curl exit ${st[0]}, head exit ${st[1]:-0})"
    return 1
  fi
  return 0
}

sc_curl() {
  # Bounded GET. Usage: sc_curl <url> <outfile> [max-bytes]. Returns non-zero (does not exit) on
  # failure so callers can skip a missing record; under set -e an unchecked failure still stops.
  local url="$1" out="$2" max="${3:-$SC_MAX_SMALL_BYTES}"
  sc_capped_curl "${out}.part" "${max}" "${url}" || return $?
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
  # Never keeps or writes more than <bytes>+1 body bytes, whatever the server sends (see header).
  local url="$1" out="$2" bytes="$3"
  [[ "$bytes" =~ ^[0-9]+$ ]] || sc_die "range size must be a positive integer, got ${bytes}"
  if (( bytes <= 0 || bytes > SC_MAX_SMALL_BYTES )); then
    sc_die "range ${bytes} outside (0, ${SC_MAX_SMALL_BYTES}]; raise SCHOLARCHAIN_MAX_SMALL_BYTES deliberately if needed"
  fi
  if [[ -f "$out" && "$(sc_file_size "$out")" == "$bytes" && "${SC_REFRESH:-0}" != "1" ]]; then
    sc_log "reuse ${out} (${bytes} bytes)"
    return 0
  fi
  sc_log "GET first ${bytes} bytes of ${url} (cap ${bytes} bytes)"
  local rc=0 status
  rm -f "${out}.hdr"
  sc_capped_curl "${out}.part" "${bytes}" --range "0-$((bytes - 1))" --dump-header "${out}.hdr" "${url}" || rc=$?
  status="$(sc_last_http_status "${out}.hdr")"
  rm -f "${out}.hdr"
  case "$rc" in
    0) ;;
    2) sc_die "range request for the first ${bytes} bytes of ${url} got more than ${bytes} bytes (HTTP ${status:-none}): the server or a proxy ignored Range; transfer aborted at the cap" ;;
    *) sc_die "range request failed for ${url} (HTTP ${status:-none})" ;;
  esac
  if [[ "$status" != "206" ]]; then
    rm -f "${out}.part"
    sc_die "range request for ${url} returned HTTP ${status:-none}, not 206 Partial Content (server may ignore Range; refusing to continue)"
  fi
  local got
  got="$(sc_file_size "${out}.part")"
  if [[ "$got" != "$bytes" ]]; then
    rm -f "${out}.part"
    sc_die "expected ${bytes} bytes from range request, got ${got} (refusing to continue)"
  fi
  mv "${out}.part" "${out}"
}

sc_fetch_full() {
  # Resumable full-file GET for opt-in --full modes, capped at the published size.
  # Usage: sc_fetch_full <url> <dest> <expected-bytes>
  # Resumes from the bytes already in <dest> (curl --continue-at, which refuses a 200 answer to a
  # resume with exit 33). Requests at most expected-have bytes; anything beyond that cap is cut by
  # --max-filesize and `head -c`, the bytes appended by this call are truncated away, and the
  # helper fails. No --max-time: these are multi-GB files, and the byte cap is what bounds them.
  local url="$1" dest="$2" size="$3"
  if [[ ! "$size" =~ ^[0-9]+$ ]] || (( size <= 0 )); then
    sc_die "expected size must be a positive integer, got ${size} for ${url}"
  fi
  local have=0
  [[ -f "$dest" ]] && have="$(sc_file_size "$dest")"
  if (( have == size )); then
    sc_log "reuse complete ${dest}"
    return 0
  fi
  (( have < size )) || sc_die "${dest} holds ${have} bytes, more than the published ${size}; move it aside and re-run"
  local remaining=$((size - have))
  sc_log "GET ${url} from byte ${have} (cap ${remaining} bytes; total ${size})"
  local -a st=(0 0)
  # --speed-limit/--speed-time: a transfer slower than 1 KiB/s for 5 minutes is aborted (a stalled
  # connection would otherwise hang a multi-hour download forever); re-running resumes it.
  curl --fail --silent --show-error --location --continue-at "${have}" \
    --speed-limit 1024 --speed-time 300 \
    --max-filesize "${remaining}" --user-agent "${SC_USER_AGENT}" --output - "${url}" |
    head -c "$((remaining + 1))" >> "${dest}" || st=("${PIPESTATUS[@]}")
  local now
  now="$(sc_file_size "$dest")"
  if (( now > size )) || [[ "${st[0]}" == "63" ]]; then
    python3 -I -B -c 'import os,sys; os.truncate(sys.argv[1], int(sys.argv[2]))' "$dest" "$have"
    sc_die "ABORTED: ${url} sent more than the published ${size} bytes; transfer stopped at the cap and ${dest} restored to its previous ${have} bytes (curl exit ${st[0]})"
  fi
  if [[ "${st[0]}" != "0" || "${st[1]:-0}" != "0" ]]; then
    sc_die "transfer of ${url} failed (curl exit ${st[0]}, head exit ${st[1]:-0}); ${now} of ${size} bytes on disk, re-run to resume"
  fi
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

# --- subset-v2 acquisition (bulk API subsets, dblp subset, ORCID iD extract) ---------------------
# shellcheck disable=SC2034  # used by the scripts that source this file
SC_ACQ=(python3 -I -B "${SC_SCRIPTS_DIR}/lib/sc_acquire.py")

sc_subset_workdir() {
  # Workdir of the subset-v2 acquisition: upload/ (exact raw-zone keys), work/ (local only) and
  # return/subset-v2/ (the provenance files that come back to the repository). Outside the repo.
  local d="${1:-${SCHOLARCHAIN_SUBSET_WORKDIR:-${SC_CACHE}/subset-v2}}"
  mkdir -p "$d"
  d="$(cd "$d" && pwd)"
  case "$d/" in
    "${SC_REPO_ROOT}/"*)
      [[ "${SCHOLARCHAIN_ALLOW_CACHE_IN_REPO:-0}" == "1" ]] || sc_die "workdir ${d} is inside the repository; set SCHOLARCHAIN_DATASET_CACHE outside it"
      ;;
  esac
  printf '%s' "$d"
}

sc_require_bulk_optin() {
  # Usage: sc_require_bulk_optin <estimate text> <confirm-flag-value 0|1> <description>
  # A bulk API subset is many bounded requests, not one capped transfer, so it has its own explicit
  # flag (--confirm-bulk). Without it the estimate is printed and the script exits with status 3.
  local estimate="$1" confirmed="$2" what="$3"
  sc_log "BULK RETRIEVAL REQUESTED: ${what}"
  sc_log "estimate: ${estimate}"
  sc_log "destination: the subset-v2 workdir (local disk; nothing is uploaded to S3 by this script)"
  if [[ "$confirmed" != "1" ]]; then
    sc_log "refusing to start: re-run with --confirm-bulk after checking the estimate (resumable; cached items are reused)"
    exit 3
  fi
}

sc_count_lines() {
  # Non-empty, non-comment lines of a request list.
  grep -c -v -E '^[[:space:]]*(#|$)' "$1" || true
}

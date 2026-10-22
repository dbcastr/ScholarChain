#!/usr/bin/env bash
# Bounded, idempotent retrieval of OpenCitations Index data. Owner: dataset-engineer.
#
# Modes (default --metadata):
#   --metadata            figshare metadata for the Index CSV dump (94 zip files) and the
#                         OMID-to-PID index (file names, sizes, MD5s). A few hundred KB.
#   --lookup-dois FILE    citations and references for at most --max DOIs via API v2.
#   --full                download all Index CSV zips (about 36 GB zipped). Requires
#                         --confirm-full-download; prints the expected size first; verifies MD5.
#
# Options:
#   --csv-article N   figshare article of the Index CSV (default 24356626, v8 = 2026-09-08)
#   --omid-article N  figshare article of the OMID index (default 24427156)
#   --max N           cap for --lookup-dois (default 10, hard limit 200)
#   --refresh         re-download even if cached
#
# License: CC0 (https://opencitations.net/about). The API is used anonymously; no token is read.
# Nothing is uploaded to S3.

SC_DATASET=opencitations
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

MODE=metadata
CSV_ARTICLE=24356626
OMID_ARTICLE=24427156
MAX=10
DOI_FILE=""
CONFIRM=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --metadata) MODE=metadata ;;
    --lookup-dois) MODE=lookup; DOI_FILE="$2"; shift ;;
    --full) MODE=full ;;
    --confirm-full-download) CONFIRM=1 ;;
    --csv-article) CSV_ARTICLE="$2"; shift ;;
    --omid-article) OMID_ARTICLE="$2"; shift ;;
    --max) MAX="$2"; shift ;;
    --refresh) export SC_REFRESH=1 ;;
    -h|--help) sed -n '2,19p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
sc_require_cmd curl python3 md5sum
(( MAX >= 1 && MAX <= 200 )) || sc_die "--max must be within 1..200"

API="https://api.opencitations.net/index/v2"
META="$(sc_cache_dir opencitations "figshare-${CSV_ARTICLE}")"

metadata() {
  sc_fetch_small "https://api.figshare.com/v2/articles/${CSV_ARTICLE}" "${META}/csv-article.json" 2097152
  sc_fetch_small "https://api.figshare.com/v2/articles/${OMID_ARTICLE}" "${META}/omid-article.json" 1048576
  python3 -I -B "${SC_PY_LIB}" figshare-files --json "${META}/csv-article.json" > "${META}/csv-files.tsv"
  python3 -I -B "${SC_PY_LIB}" figshare-files --json "${META}/omid-article.json" > "${META}/omid-files.tsv"
  sc_log "$(head -1 "${META}/csv-files.tsv")"
  sc_log "$(head -1 "${META}/omid-files.tsv")"
}

api_get() {
  local url="$1" out="$2"
  if [[ -s "$out" && "${SC_REFRESH:-0}" != "1" ]]; then sc_log "reuse ${out}"; return 0; fi
  sc_log "GET ${url}"
  curl --fail --silent --show-error --location --max-time "${SC_CURL_TIMEOUT}" \
    --max-filesize "${SC_MAX_SMALL_BYTES}" --user-agent "${SC_USER_AGENT}" \
    --output "${out}.part" "${url}" && mv "${out}.part" "${out}"
}

case "$MODE" in
  metadata)
    metadata
    ;;
  lookup)
    [[ -f "$DOI_FILE" ]] || sc_die "DOI file not found: ${DOI_FILE}"
    OUT="$(sc_cache_dir opencitations "api-lookups")"
    n=0
    while IFS= read -r doi; do
      [[ -z "$doi" || "$doi" == \#* ]] && continue
      (( n >= MAX )) && { sc_log "stopping at --max ${MAX}"; break; }
      safe="$(sc_doi_cache_key "$doi")" || { sc_log "skip invalid DOI: ${doi}"; continue; }
      # Percent-encode the DOI ('#', '?', '<', '>', ';', '%' ...) exactly as fetch-crossref.sh and
      # fetch-openalex.sh do; '/' stays literal because the API path is doi:<prefix>/<suffix>.
      enc="$(sc_doi_url_quote "$doi" --keep-slash)" || { sc_log "skip invalid DOI: ${doi}"; continue; }
      for op in citations references; do
        api_get "${API}/${op}/doi:${enc}" "${OUT}/${op}-${safe}.json" || sc_log "${op} lookup failed: ${doi}"
        [[ -s "${OUT}/${op}-${safe}.json" ]] && printf '%s\n' "${OUT}/${op}-${safe}.json"
        sleep 0.5
      done
      n=$((n + 1))
    done < "$DOI_FILE"
    ;;
  full)
    metadata
    EXP="$(grep -v '^#' "${META}/csv-files.tsv" | awk -F'\t' '{s+=$2} END {printf "%d", s}')"
    sc_require_full_optin "${EXP} bytes ($(sc_human_bytes "$EXP")) zipped CSV; about 250 GB unzipped per the figshare description" "$CONFIRM" "OpenCitations Index CSV (figshare ${CSV_ARTICLE})"
    DEST="$(sc_cache_dir opencitations "index-csv-${CSV_ARTICLE}")"
    grep -v '^#' "${META}/csv-files.tsv" | while IFS=$'\t' read -r name size md5 url; do
      f="${DEST}/${name}"
      if [[ ! -f "$f" || "$(sc_file_size "$f")" != "$size" ]]; then
        curl --fail --silent --show-error --location --continue-at - --user-agent "${SC_USER_AGENT}" --output "$f" "$url"
      fi
      [[ "$(sc_file_size "$f")" == "$size" ]] || sc_die "size mismatch for ${name}"
      [[ -z "$md5" || "$(sc_md5_file "$f")" == "$md5" ]] || sc_die "md5 mismatch for ${name}"
      sc_log "verified ${name}"
    done
    ;;
esac

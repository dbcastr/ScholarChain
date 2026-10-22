#!/usr/bin/env bash
# Bounded, idempotent retrieval of the OpenAlex snapshot and API records. Owner: dataset-engineer.
#
# Modes (default --metadata):
#   --metadata            snapshot manifest (data/jsonl/manifest.json, under 1 MiB), LICENSE.txt,
#                         RELEASE_NOTES.txt; prints per-entity record counts and sizes.
#   --sample              --metadata plus the smallest complete part files of each sampled entity
#                         (at most --max-part-bytes per entity), size-checked against the manifest.
#   --lookup-dois FILE    fetch at most --max works from the public API by DOI (one per line).
#   --full                aws s3 sync of the selected --entities of the JSON Lines snapshot.
#                         Requires --confirm-full-download and the aws CLI; prints the expected
#                         size from the manifest first. Anonymous (--no-sign-request) access.
#
# Options:
#   --expect-date YYYY-MM-DD  refuse if the bucket's manifest date differs (default 2026-10-14)
#   --accept-new-snapshot     accept a newer manifest date (then update the manifest entry)
#   --entities a,b,...        entities for --sample/--full (default works,authors,institutions,sources,topics)
#   --max N                   cap for --lookup-dois (default 10, hard limit 200)
#   --max-part-bytes N        cap per entity for --sample (default 262144)
#   --refresh                 re-download even if cached
#
# An API key is optional (help.openalex.org rate-limits page). If SCHOLARCHAIN_OPENALEX_API_KEY is
# set it is sent as an Authorization header (via curl --config on stdin) and never printed. Nothing is uploaded to S3.

SC_DATASET=openalex
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

MODE=metadata
EXPECT_DATE="2026-10-14"
ACCEPT_NEW=0
ENTITIES="works,authors,institutions,sources,topics"
MAX=10
MAX_PART_BYTES=262144
DOI_FILE=""
CONFIRM=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --metadata) MODE=metadata ;;
    --sample) MODE=sample ;;
    --lookup-dois) MODE=lookup; DOI_FILE="$2"; shift ;;
    --full) MODE=full ;;
    --confirm-full-download) CONFIRM=1 ;;
    --expect-date) EXPECT_DATE="$2"; shift ;;
    --accept-new-snapshot) ACCEPT_NEW=1 ;;
    --entities) ENTITIES="$2"; shift ;;
    --max) MAX="$2"; shift ;;
    --max-part-bytes) MAX_PART_BYTES="$2"; shift ;;
    --refresh) export SC_REFRESH=1 ;;
    -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
sc_require_cmd curl python3 gzip
(( MAX >= 1 && MAX <= 200 )) || sc_die "--max must be within 1..200"

S3_HTTP="https://openalex.s3.amazonaws.com"
API="https://api.openalex.org"
META_DIR="$(sc_cache_dir openalex "metadata")"

metadata() {
  # The manifest always describes the bucket's current release; it is re-read on every run.
  SC_REFRESH=1 sc_fetch_small "${S3_HTTP}/data/jsonl/manifest.json" "${META_DIR}/manifest.json" 4194304
  sc_fetch_small "${S3_HTTP}/LICENSE.txt" "${META_DIR}/LICENSE.txt" 65536
  SC_REFRESH=1 sc_fetch_small "${S3_HTTP}/RELEASE_NOTES.txt" "${META_DIR}/RELEASE_NOTES.txt" 1048576
  DATE="$(python3 -I -B -c 'import json,sys; print(json.load(open(sys.argv[1]))["date"])' "${META_DIR}/manifest.json")"
  if [[ "$DATE" != "$EXPECT_DATE" ]]; then
    if [[ "$ACCEPT_NEW" == "1" ]]; then
      sc_log "bucket manifest date ${DATE} differs from expected ${EXPECT_DATE}; accepted (update datasets/dataset-manifest.yaml)"
    else
      sc_die "bucket manifest date ${DATE} != expected ${EXPECT_DATE}; the public bucket only holds the latest release. Re-run with --accept-new-snapshot and update the manifest"
    fi
  fi
  SNAP_DIR="$(sc_cache_dir openalex "snapshot_date=${DATE}")"
  cp -f "${META_DIR}/manifest.json" "${SNAP_DIR}/manifest.json"
  python3 -I -B "${SC_PY_LIB}" openalex-summary --manifest "${SNAP_DIR}/manifest.json" >&2
  grep -q "CC0 1.0 Universal" "${META_DIR}/LICENSE.txt" || sc_die "LICENSE.txt no longer states CC0 1.0 Universal; re-verify the license"
}

api_get() {
  local url="$1" out="$2"
  if [[ -s "$out" && "${SC_REFRESH:-0}" != "1" ]]; then sc_log "reuse ${out}"; return 0; fi
  sc_log "GET ${url}"
  # The optional key reaches curl through a config on stdin (printf is a builtin), so it never
  # appears in the process list or in logs. Without a key the config is empty.
  { if [[ -n "${SCHOLARCHAIN_OPENALEX_API_KEY:-}" ]]; then
      printf 'header = "Authorization: Bearer %s"\n' "${SCHOLARCHAIN_OPENALEX_API_KEY}"
    fi; } | curl --config - --fail --silent --show-error --location --max-time "${SC_CURL_TIMEOUT}" \
    --max-filesize "${SC_MAX_SMALL_BYTES}" --user-agent "${SC_USER_AGENT}" \
    --output "${out}.part" "${url}" && mv "${out}.part" "${out}"
}

case "$MODE" in
  metadata)
    metadata
    ;;
  sample)
    metadata
    IFS=',' read -r -a ENTS <<< "$ENTITIES"
    for e in "${ENTS[@]}"; do
      mkdir -p "${SNAP_DIR}/parts/${e}"
      SC_REFRESH=1 sc_fetch_small "${S3_HTTP}/data/jsonl/${e}/manifest.json" "${SNAP_DIR}/parts/${e}/manifest.json" 4194304 \
        || sc_die "no entity manifest for ${e}"
      python3 -I -B "${SC_PY_LIB}" openalex-smallest --manifest "${SNAP_DIR}/parts/${e}/manifest.json" \
        --entity "$e" --n 2 --max-bytes "${MAX_PART_BYTES}" |
        while IFS=$'\t' read -r url size count; do
          rel="${url#"${S3_HTTP}/data/jsonl/${e}/"}"
          dest="${SNAP_DIR}/parts/${e}/${rel//\//__}"
          if [[ -f "$dest" && "$(sc_file_size "$dest")" == "$size" && "${SC_REFRESH:-0}" != "1" ]]; then
            sc_log "reuse ${dest}"
          else
            sc_curl "$url" "$dest" "$((size + 1))"
          fi
          [[ "$(sc_file_size "$dest")" == "$size" ]] || sc_die "size mismatch for ${url}: manifest says ${size}"
          gzip -t "$dest"
          printf '%s\t%s\t%s\t%s\n' "$e" "$url" "$size" "$count"
        done
    done
    ;;
  lookup)
    [[ -f "$DOI_FILE" ]] || sc_die "DOI file not found: ${DOI_FILE}"
    LOOK_DIR="$(sc_cache_dir openalex "api-lookups")"
    n=0
    while IFS= read -r doi; do
      [[ -z "$doi" || "$doi" == \#* ]] && continue
      (( n >= MAX )) && { sc_log "stopping at --max ${MAX}"; break; }
      safe="$(sc_doi_cache_key "$doi")" || { sc_log "skip invalid DOI: ${doi}"; continue; }
      enc="$(sc_doi_url_quote "$doi" --keep-slash)" || { sc_log "skip invalid DOI: ${doi}"; continue; }
      api_get "${API}/works/doi:${enc}" "${LOOK_DIR}/work-${safe}.json" || sc_log "not found in OpenAlex: ${doi}"
      [[ -s "${LOOK_DIR}/work-${safe}.json" ]] && printf '%s\n' "${LOOK_DIR}/work-${safe}.json"
      n=$((n + 1))
      sleep 0.2
    done < "$DOI_FILE"
    ;;
  full)
    metadata
    IFS=',' read -r -a ENTS <<< "$ENTITIES"
    EXP="$(python3 -I -B -c '
import json,sys
m=json.load(open(sys.argv[1])); want=set(sys.argv[2].split(","))
print(sum(e["content_length"] for e in m["entities"] if e["entity"] in want))' "${SNAP_DIR}/manifest.json" "$ENTITIES")"
    sc_require_full_optin "${EXP} bytes ($(sc_human_bytes "$EXP")) compressed JSON Lines for entities ${ENTITIES} (snapshot ${DATE})" "$CONFIRM" "OpenAlex ${DATE} snapshot"
    sc_require_cmd aws
    for e in "${ENTS[@]}"; do
      aws s3 sync "s3://openalex/data/jsonl/${e}" "${SNAP_DIR}/full/${e}" --no-sign-request --only-show-errors
    done
    sc_log "integrity: compare each part's byte size with its entity manifest.json content_length (OpenAlex publishes no per-file checksum; UNVERIFIED that S3 ETags are MD5 for multipart parts)"
    ;;
esac

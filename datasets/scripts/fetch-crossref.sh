#!/usr/bin/env bash
# Bounded, idempotent retrieval of Crossref metadata. Owner: dataset-engineer.
#
# ScholarChain uses Crossref DOI-by-DOI for the DBLP-selected subset through the public REST
# API (no sign-up required). The 2026 Public Data File (208 GB compressed, JSON Lines) is the
# full-corpus path and is distributed by BitTorrent (DOI 10.13003/nggf-vt1j).
#
# Modes (default --metadata):
#   --metadata            total work count (rows=0 query) and the test-prefix record; a few KB.
#   --lookup-dois FILE    fetch at most --max works (one DOI per line), 1 request at a time.
#   --full                Public Data File via aria2c magnet link. Requires --confirm-full-download;
#                         prints the expected size first.
#   --bulk-dois FILE      DOI-driven subset (subset-v2): one request per DOI of FILE, resumable from the
#                         per-DOI cache, written as sorted batch JSONL under
#                         upload/crossref/snapshot_date=<retrieval date>/<label>/works/ with a meta/ request
#                         list, status, index and retrieval log (requested, 200, 404, failed, retries).
#                         Requires --confirm-bulk; prints the request count and estimate first.
#                         Polite pool (SCHOLARCHAIN_CONTACT_EMAIL set): at most 3 concurrent and 10/s
#                         (default 3 and 8/s). Public pool: 1 concurrent and at most 5/s (default 4/s).
#                         The address is sent as mailto= and never written to any output or log.
#
# Options:
#   --max N        cap for --lookup-dois (default 10, hard limit 200)
#   --delay S      seconds between API calls (default 1)
#   --refresh      re-download even if cached
#   bulk only: --label subset-v2-50k|subset-v2-10k (default subset-v2-50k), --confirm-bulk,
#              --concurrency N, --rate R, --snapshot-date YYYY-MM-DD (default: UTC date of the first
#              run, kept on resume), --keep-abstracts (default: abstracts removed, rule
#              abstract-drop-v1), --accept-failures (record keys that failed after retries instead of
#              stopping), --workdir DIR
#
# Polite pool: set SCHOLARCHAIN_CONTACT_EMAIL to add mailto=<address> (only the variable name is
# stored in the repository). Metadata Plus tokens are never used. Nothing is uploaded to S3.

SC_DATASET=crossref
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

MODE=metadata
MAX=10
DELAY=1
DOI_FILE=""
CONFIRM=0
CONFIRM_BULK=0
LABEL="subset-v2-50k"
WORKDIR=""
BULK_ARGS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --metadata) MODE=metadata ;;
    --lookup-dois) MODE=lookup; DOI_FILE="$2"; shift ;;
    --full) MODE=full ;;
    --confirm-full-download) CONFIRM=1 ;;
    --max) MAX="$2"; shift ;;
    --delay) DELAY="$2"; shift ;;
    --refresh) export SC_REFRESH=1 ;;
    --bulk-dois) MODE=bulk; DOI_FILE="$2"; shift ;;
    --confirm-bulk) CONFIRM_BULK=1 ;;
    --label) LABEL="$2"; shift ;;
    --workdir) WORKDIR="$2"; shift ;;
    --concurrency|--rate|--snapshot-date|--api-base) BULK_ARGS+=("$1" "$2"); shift ;;
    --keep-abstracts|--accept-failures) BULK_ARGS+=("$1") ;;
    -h|--help) sed -n '2,33p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
sc_require_cmd curl python3
(( MAX >= 1 && MAX <= 200 )) || sc_die "--max must be within 1..200"

API="https://api.crossref.org"
# Public Data File 2026: torrent info-hash from https://doi.org/10.13003/nggf-vt1j, which resolves to
# https://academictorrents.com/details/b5ee0e102689b3e67023dd024694c0f5f124646f
PDF_INFOHASH="b5ee0e102689b3e67023dd024694c0f5f124646f"
PDF_EXPECTED="208 GB compressed (Crossref 2026 public data file announcement, https://www.crossref.org/blog/2026-public-data-file-now-available/); exact bytes TBD-at-retrieval"

q() { local m; m="$(sc_mailto_query)"; [[ -n "$m" ]] && printf '?%s' "$m"; return 0; }

case "$MODE" in
  metadata)
    OUT="$(sc_cache_dir crossref "metadata")"
    SC_REFRESH=1 sc_fetch_small "${API}/works?rows=0$( [[ -n "$(q)" ]] && printf '&%s' "$(sc_mailto_query)")" "${OUT}/works-count.json" 65536
    sc_fetch_small "${API}/prefixes/10.5555$(q)" "${OUT}/prefix-10.5555.json" 65536
    python3 -I -B -c 'import json,sys; m=json.load(open(sys.argv[1]))["message"]; print("total-results", m["total-results"])' "${OUT}/works-count.json" >&2
    ;;
  lookup)
    [[ -f "$DOI_FILE" ]] || sc_die "DOI file not found: ${DOI_FILE}"
    OUT="$(sc_cache_dir crossref "api-lookups")"
    n=0
    while IFS= read -r doi; do
      [[ -z "$doi" || "$doi" == \#* ]] && continue
      (( n >= MAX )) && { sc_log "stopping at --max ${MAX}"; break; }
      safe="$(sc_doi_cache_key "$doi")" || { sc_log "skip invalid DOI: ${doi}"; continue; }
      enc="$(sc_doi_url_quote "$doi")" || { sc_log "skip invalid DOI: ${doi}"; continue; }
      if sc_fetch_small "${API}/works/${enc}$(q)" "${OUT}/work-${safe}.json" 4194304; then
        printf '%s\n' "${OUT}/work-${safe}.json"
      else
        sc_log "not found in Crossref: ${doi}"
      fi
      n=$((n + 1))
      sleep "$DELAY"
    done < "$DOI_FILE"
    ;;
  bulk)
    [[ -f "$DOI_FILE" ]] || sc_die "DOI file not found: ${DOI_FILE}"
    N="$(sc_count_lines "$DOI_FILE")"
    if [[ -n "${SCHOLARCHAIN_CONTACT_EMAIL:-}" ]]; then
      POOL="polite pool, 3 concurrent, 8/s"; SECS=$(( N / 8 ))
    else
      POOL="public pool, 1 concurrent, 4/s"; SECS=$(( N / 4 ))
    fi
    sc_require_bulk_optin "${N} DOIs, one request each (${POOL}); about $(( N * 10 / 1024 )) MiB at about 10 KB per work; at least $(( SECS / 60 )) minutes" "$CONFIRM_BULK" "Crossref works for ${LABEL}"
    WD="$(sc_subset_workdir "$WORKDIR")"
    "${SC_ACQ[@]}" bulk-fetch --source crossref --requests "$DOI_FILE" --label "$LABEL" --workdir "$WD" --confirmed "${BULK_ARGS[@]}"
    ;;
  full)
    sc_require_full_optin "$PDF_EXPECTED" "$CONFIRM" "Crossref 2026 Public Data File"
    sc_require_cmd aria2c
    OUT="$(sc_cache_dir crossref "public-data-file-2026")"
    aria2c --dir "$OUT" --seed-time=0 --continue=true "magnet:?xt=urn:btih:${PDF_INFOHASH}"
    sc_log "Crossref publishes no per-file checksum on the landing page (UNVERIFIED: https://www.crossref.org/documentation/retrieve-metadata/); BitTorrent piece hashes verify transfer integrity; record sha256 of each file in the manifest"
    ;;
esac

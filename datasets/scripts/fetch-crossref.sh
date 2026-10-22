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
#
# Options:
#   --max N        cap for --lookup-dois (default 10, hard limit 200)
#   --delay S      seconds between API calls (default 1)
#   --refresh      re-download even if cached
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
while [[ $# -gt 0 ]]; do
  case "$1" in
    --metadata) MODE=metadata ;;
    --lookup-dois) MODE=lookup; DOI_FILE="$2"; shift ;;
    --full) MODE=full ;;
    --confirm-full-download) CONFIRM=1 ;;
    --max) MAX="$2"; shift ;;
    --delay) DELAY="$2"; shift ;;
    --refresh) export SC_REFRESH=1 ;;
    -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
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
  full)
    sc_require_full_optin "$PDF_EXPECTED" "$CONFIRM" "Crossref 2026 Public Data File"
    sc_require_cmd aria2c
    OUT="$(sc_cache_dir crossref "public-data-file-2026")"
    aria2c --dir "$OUT" --seed-time=0 --continue=true "magnet:?xt=urn:btih:${PDF_INFOHASH}"
    sc_log "Crossref publishes no per-file checksum on the landing page (UNVERIFIED: https://www.crossref.org/documentation/retrieve-metadata/); BitTorrent piece hashes verify transfer integrity; record sha256 of each file in the manifest"
    ;;
esac

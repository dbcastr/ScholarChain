#!/usr/bin/env bash
# Bounded, idempotent retrieval of the OpenAlex snapshot and API records. Owner: dataset-engineer.
#
# Modes (default --metadata):
#   --metadata            snapshot manifest (data/jsonl/manifest.json, under 1 MiB), LICENSE.txt,
#                         RELEASE_NOTES.txt; prints per-entity record counts and sizes.
#   --sample              --metadata plus the smallest complete part files of each sampled entity
#                         (at most --max-part-bytes per entity), size-checked against the manifest.
#   --lookup-dois FILE    fetch at most --max works from the public API by DOI (one per line).
#   --full                the part files of the selected --entities that the snapshot manifest
#                         lists, nothing else (no listing or sync); anonymous (--no-sign-request), us-east-1;
#                         resumable. Needs --confirm-full-download and the aws CLI; prints the summed size first.
#                         Per object: head-object (size must equal the manifest, else the run stops before THAT
#                         object's transfer; objects already downloaded are kept), then one ranged get-object
#                         --if-match for the missing bytes. aws has no client byte cap like curl --max-filesize:
#                         the bound relies on S3 honouring the Range; the Content-Range and byte count are
#                         checked after receipt (on a mismatch that object's partial data is deleted and the run
#                         stops).
#   --bulk-dois FILE      DOI-driven works subset (subset-v2): one API request per DOI (free single
#                         lookups), or with --batch and SCHOLARCHAIN_OPENALEX_API_KEY one OR-filter request
#                         per 50 DOIs (list requests cost budget); DOIs the batch does not return, and DOIs
#                         with characters the filter syntax cannot carry, fall back to single lookups.
#                         Resumable; writes sorted batch JSONL under
#                         upload/openalex/snapshot_date=<retrieval date>/<label>/works/ plus meta/.
#   --bulk-entities       the authors, institutions, sources and topics that the <label> works reference
#                         (single lookups by ID; --entity-batch uses an ID OR-filter whose filter name is
#                         UNVERIFIED: https://help.openalex.org/how-to-use-the-api/get-lists-of-entities/filter-entity-lists).
#                         Run after --bulk-dois, under the same snapshot date.
#                         Both bulk modes need --confirm-bulk, use at most 3 concurrent requests and at most
#                         10/s keyless (default 8/s) or 30/s with a key (default 20/s).
#
# Options:
#   bulk only: --label subset-v2-50k|subset-v2-10k (default subset-v2-50k), --confirm-bulk, --batch,
#              --entity-batch, --concurrency N, --rate R, --snapshot-date YYYY-MM-DD, --keep-abstracts
#              (default: abstract_inverted_index removed, rule abstract-drop-v1), --accept-failures,
#              --workdir DIR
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
CONFIRM_BULK=0
LABEL="subset-v2-50k"
WORKDIR=""
BULK_ARGS=()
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
    --bulk-dois) MODE=bulk; DOI_FILE="$2"; shift ;;
    --bulk-entities) MODE=bulk-entities ;;
    --confirm-bulk) CONFIRM_BULK=1 ;;
    --label) LABEL="$2"; shift ;;
    --workdir) WORKDIR="$2"; shift ;;
    --concurrency|--rate|--snapshot-date|--api-base) BULK_ARGS+=("$1" "$2"); shift ;;
    --batch|--entity-batch|--keep-abstracts|--accept-failures) BULK_ARGS+=("$1") ;;
    -h|--help) sed -n '2,45p' "$0"; exit 0 ;;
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
    fi; } | sc_capped_curl "${out}.part" "${SC_MAX_SMALL_BYTES}" --config - "${url}" && mv "${out}.part" "${out}"
}

# Full snapshot objects (--full). The bucket and its Region are public facts: arn:aws:s3:::openalex,
# us-east-1 (https://registry.opendata.aws/openalex/). Every call is anonymous and read-only.
OA_BUCKET="openalex"
OA_REGION="us-east-1"

oa_aws() {
  # Read-only s3api call: never signed, fixed Region, JSON output, no pager, no stdin.
  AWS_PAGER="" aws "$@" --no-sign-request --region "${OA_REGION}" --output json < /dev/null
}

oa_meta() {
  # Usage: oa_meta <s3api JSON response>; prints "ContentLength<TAB>ETag<TAB>ContentRange".
  printf '%s' "$1" | python3 -I -B "${SC_PY_LIB}" aws-object-meta
}

oa_fetch_object() {
  # Bounded, resumable copy of one manifest-listed object. Usage: oa_fetch_object <key> <dest> <size>
  # Requests only <size> minus the bytes already kept. aws has no client byte cap, so the bound
  # relies on S3 honouring the Range; Content-Range and byte count are checked after receipt, and a
  # mismatch there deletes this object's partial data and stops the run (earlier objects stay).
  local key="$1" dest="$2" size="$3"
  local part="${dest}.part" tagf="${dest}.part.etag" src="s3://${OA_BUCKET}/$1"
  if [[ -f "$dest" ]]; then
    if [[ "$(sc_file_size "$dest")" == "$size" && "${SC_REFRESH:-0}" != "1" ]]; then
      sc_log "reuse complete ${dest}"
      return 0
    fi
    [[ "${SC_REFRESH:-0}" == "1" ]] ||
      sc_die "${dest} holds $(sc_file_size "$dest") bytes, the manifest says ${size}; move it aside (or use --refresh) and re-run"
  fi
  mkdir -p "$(dirname "$dest")"
  local resp remote etag rng
  resp="$(oa_aws s3api head-object --bucket "${OA_BUCKET}" --key "$key")" || sc_die "head-object failed for ${src}"
  IFS=$'\t' read -r remote etag rng <<< "$(oa_meta "$resp")" || true
  [[ -n "${etag:-}" ]] || sc_die "unreadable head-object response for ${src}"
  if [[ "$remote" != "$size" ]]; then
    sc_die "size mismatch for ${src}: the bucket object has ${remote} bytes, the manifest says ${size}; nothing transferred for it (re-run --metadata: the snapshot may have changed)"
  fi
  # Resume only bytes of the same object version (same ETag); otherwise start over.
  local have=0
  if [[ -f "$part" && -f "$tagf" && "$(cat "$tagf")" == "$etag" && "${SC_REFRESH:-0}" != "1" ]]; then
    have="$(sc_file_size "$part")"
  fi
  if (( have > size )) || (( have == 0 )); then
    rm -f "$part"
    have=0
  fi
  printf '%s' "$etag" > "$tagf"
  if (( size == 0 )); then
    : > "$part"
  elif (( have < size )); then
    local last=$((size - 1)) want=$((size - have)) target="$part"
    (( have > 0 )) && target="${dest}.chunk"
    rm -f "${dest}.chunk"
    sc_log "GET ${src} bytes ${have}-${last} (cap ${want} bytes; total ${size})"
    resp="$(oa_aws s3api get-object --bucket "${OA_BUCKET}" --key "$key" \
      --range "bytes=${have}-${last}" --if-match "$etag" "$target")" || {
      rm -f "${dest}.chunk"
      sc_die "get-object failed for ${src}; $( [[ -f "$part" ]] && sc_file_size "$part" || echo 0) of ${size} bytes kept, re-run to resume"
    }
    IFS=$'\t' read -r remote etag rng <<< "$(oa_meta "$resp")" || true
    local got
    got="$(sc_file_size "$target" 2>/dev/null || echo 0)"
    if [[ "${rng:-}" != "bytes ${have}-${last}/${size}" || "$got" != "$want" || "${remote:-}" != "$want" ]]; then
      rm -f "${dest}.chunk" "$part" "$tagf"
      sc_die "size mismatch for ${src}: asked for bytes ${have}-${last} of ${size}, got Content-Range '${rng:-none}' and ${got} bytes; partial data deleted"
    fi
    if [[ "$target" != "$part" ]]; then
      cat "$target" >> "$part"
      rm -f "$target"
    fi
  fi
  if [[ "$(sc_file_size "$part")" != "$size" ]]; then
    rm -f "$part" "$tagf"
    sc_die "${part} is not ${size} bytes after the transfer; deleted"
  fi
  mv -f "$part" "$dest"
  rm -f "$tagf"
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
  bulk)
    [[ -f "$DOI_FILE" ]] || sc_die "DOI file not found: ${DOI_FILE}"
    N="$(sc_count_lines "$DOI_FILE")"
    sc_require_bulk_optin "${N} DOIs: ${N} free single lookups at 8/s (at least $(( N / 8 / 60 )) minutes), or with --batch and a key about $(( N / 50 + 1 )) list requests (about USD 0.0001 each); about $(( N * 10 / 1024 )) MiB" "$CONFIRM_BULK" "OpenAlex works for ${LABEL}"
    WD="$(sc_subset_workdir "$WORKDIR")"
    "${SC_ACQ[@]}" bulk-fetch --source openalex-works --requests "$DOI_FILE" --label "$LABEL" --workdir "$WD" --confirmed "${BULK_ARGS[@]}"
    ;;
  bulk-entities)
    sc_require_bulk_optin "one single lookup per author, institution, source and topic referenced by the ${LABEL} works (about 1.5-2.5 per work; the count is printed when the job starts)" "$CONFIRM_BULK" "OpenAlex referenced entities for ${LABEL}"
    WD="$(sc_subset_workdir "$WORKDIR")"
    "${SC_ACQ[@]}" bulk-fetch --source openalex-entities --label "$LABEL" --workdir "$WD" --confirmed "${BULK_ARGS[@]}"
    ;;
  full)
    metadata
    # The transfer list is exactly the manifest's files for the selected entities (fails closed on
    # an unknown entity, an object outside data/jsonl/<entity>/, or sizes not summing to the
    # entity total). EXP is the sum of exactly these sizes; each object's ranged request asks for
    # at most its size (relies on S3 honouring the Range, checked after receipt; see oa_fetch_object).
    mkdir -p "${SNAP_DIR}/full"
    PLAN="${SNAP_DIR}/full/transfer-plan.tsv"
    EXP="$(python3 -I -B "${SC_PY_LIB}" openalex-full-plan --manifest "${SNAP_DIR}/manifest.json" \
      --entities "$ENTITIES" --out "$PLAN")" || sc_die "snapshot manifest refused for --full (see above)"
    NOBJ="$(wc -l < "$PLAN" | tr -d ' ')"
    sc_require_full_optin "${EXP} bytes ($(sc_human_bytes "$EXP")) compressed JSON Lines in ${NOBJ} manifest-listed objects for entities ${ENTITIES} (snapshot ${DATE}); no other object is transferred" "$CONFIRM" "OpenAlex ${DATE} snapshot"
    sc_require_cmd aws
    while IFS=$'\t' read -r -u 3 e key rel size; do
      oa_fetch_object "$key" "${SNAP_DIR}/full/${e}/${rel}" "$size"
    done 3< "$PLAN"
    sc_log "full: ${NOBJ} manifest-listed objects, ${EXP} bytes, each equal to its manifest content_length (OpenAlex publishes no per-file checksum; UNVERIFIED that S3 ETags are MD5 for multipart parts)"
    ;;
esac

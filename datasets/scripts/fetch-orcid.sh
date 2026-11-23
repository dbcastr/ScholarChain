#!/usr/bin/env bash
# Bounded, idempotent retrieval of the ORCID Public Data File, and the subset-v2 iD extract.
# Owner: dataset-engineer.
#
# Modes (default --metadata):
#   --metadata   figshare article metadata for the pinned annual file (file names, sizes, MD5s).
#   --sample     --metadata plus the first --head-bytes (default 512 KiB) of the summaries
#                tar.gz via an HTTP Range request. A tar.gz prefix yields complete XML members.
#   --full       download --parts (default: summaries) completely. Requires
#                --confirm-full-download; prints the expected size first; verifies MD5 and size,
#                then writes <file>.sha256. Resumable (HTTP Range). For the pinned 2026 article the
#                summaries file is ORCID_2026_10_summaries.tar.gz, 57,290,954,546 bytes, MD5
#                a55a16fe0b292bda03cc6016546c8984; a figshare listing that differs is refused.
#   --extract-ids LABEL[=FILE]
#                repeatable. ONE streaming pass over the verified summaries archive (no unpacking
#                to disk) keeps the members whose basename is <iD>.xml for an iD in any FILE (default
#                FILE: work/orcid-ids/<LABEL>.txt from collect-orcid-ids.sh), applies orcid-redact-v1
#                (removes email:email elements; SHA-256 before and after recorded) and writes
#                upload/orcid/snapshot_date=<snap>/<LABEL>/<last3>/<iD>.xml plus meta/ (request and
#                missing lists, extract record) and return/subset-v2/orcid-extract.yaml with found,
#                missing, error-document and malformed counts per LABEL. The archive's MD5 is
#                recomputed in the same pass; on a mismatch nothing is promoted. Takes 0.5-2 h for
#                the 57 GB file (UNVERIFIED estimate). Memory is bounded (the tar member list is
#                not kept; see sc_datasets.iter_tar_stream); the pass stops with an error, before
#                the machine runs out of memory, if its peak RSS passes --max-rss-mib.
#
# Options:
#   --article-id N     figshare article (default 34697766 = ORCID Public Data File 2026,
#                      DOI 10.23640/07243.34697766.v1; 30375589 is the 2025 file of the samples)
#   --parts LIST       comma list of file-name stems for --full, e.g. summaries,activities_0
#   --head-bytes N     range size for --sample
#   --archive FILE     summaries archive for --extract-ids (default: the --full download)
#   --snapshot-date D  snapshot date for --extract-ids (default 2026-10-22 for the pinned article;
#                      required for any other article)
#   --workdir DIR      subset-v2 workdir (default ${SCHOLARCHAIN_DATASET_CACHE}/subset-v2)
#   --max-rss-mib N    --extract-ids only: stop if the process peak RSS passes N MiB (default 2048,
#                      minimum 256; a normal pass stays far below it)
#   --refresh          re-download even if cached
#
# License: CC0 1.0 (https://info.orcid.org/public-data-file-use-policy/). Attribution to ORCID is
# requested and the privacy and publicity rights of featured individuals must be respected.
# No ORCID API credentials are used. Nothing is uploaded to S3; the archive itself is never uploaded.

SC_DATASET=orcid
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

MODE=metadata
ARTICLE_ID=34697766
PARTS="summaries"
HEAD_BYTES=524288
CONFIRM=0
ARCHIVE=""
SNAPSHOT_DATE=""
WORKDIR=""
EXTRACT=()
# Pinned facts of the 2026 file (figshare API, checked 2026-11-22; manifest datasets.orcid).
PIN_ARTICLE=34697766
PIN_NAME="ORCID_2026_10_summaries.tar.gz"
PIN_BYTES=57290954546
PIN_MD5="a55a16fe0b292bda03cc6016546c8984"
PIN_SNAPSHOT="2026-10-22"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --metadata) MODE=metadata ;;
    --sample) MODE=sample ;;
    --full) MODE=full ;;
    --confirm-full-download) CONFIRM=1 ;;
    --article-id) ARTICLE_ID="$2"; shift ;;
    --parts) PARTS="$2"; shift ;;
    --head-bytes) HEAD_BYTES="$2"; shift ;;
    --extract-ids) MODE=extract; EXTRACT+=(--ids "$2"); shift ;;
    --archive) ARCHIVE="$2"; shift ;;
    --snapshot-date) SNAPSHOT_DATE="$2"; shift ;;
    --workdir) WORKDIR="$2"; shift ;;
    --max-rss-mib) [[ "$2" =~ ^[0-9]+$ ]] || sc_die "--max-rss-mib must be a whole number of MiB"; EXTRACT+=(--max-rss-mib "$2"); shift ;;
    --refresh) export SC_REFRESH=1 ;;
    -h|--help) sed -n '2,42p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
sc_require_cmd curl python3 md5sum sha256sum
[[ "$ARTICLE_ID" =~ ^[0-9]+$ ]] || sc_die "--article-id must be numeric"

OUT="$(sc_cache_dir orcid "figshare-${ARTICLE_ID}")"
FILES_TSV="${OUT}/files.tsv"

metadata() {
  sc_fetch_small "https://api.figshare.com/v2/articles/${ARTICLE_ID}" "${OUT}/article.json" 1048576
  python3 -I -B "${SC_PY_LIB}" figshare-files --json "${OUT}/article.json" > "${FILES_TSV}"
  sc_log "$(head -1 "${FILES_TSV}")"
  grep -q '| license CC0 |' "${FILES_TSV}" || sc_die "figshare license is no longer CC0; re-verify before use"
  if [[ "$ARTICLE_ID" == "$PIN_ARTICLE" ]]; then
    local n s m
    n="$(file_field "_summaries.tar.gz" 1)"; s="$(file_field "_summaries.tar.gz" 2)"; m="$(file_field "_summaries.tar.gz" 3)"
    [[ "$n" == "$PIN_NAME" && "$s" == "$PIN_BYTES" && "$m" == "$PIN_MD5" ]] ||
      sc_die "figshare now lists ${n} ${s} bytes md5 ${m}; the pin is ${PIN_NAME} ${PIN_BYTES} md5 ${PIN_MD5} (re-verify and update the manifest)"
  fi
}

file_field() {
  # Usage: file_field <name-substring> <column 1=name 2=size 3=md5 4=url>
  grep -v '^#' "${FILES_TSV}" | awk -F'\t' -v s="$1" -v c="$2" 'index($1, s) { print $c; exit }'
}

case "$MODE" in
  metadata)
    metadata
    ;;
  sample)
    metadata
    URL="$(file_field "_summaries.tar.gz" 4)"
    [[ -n "$URL" ]] || sc_die "no summaries file listed in figshare article ${ARTICLE_ID}"
    sc_fetch_range "$URL" "${OUT}/summaries-head-${HEAD_BYTES}.tar.gz" "${HEAD_BYTES}"
    printf '%s\n' "${OUT}/summaries-head-${HEAD_BYTES}.tar.gz"
    ;;
  full)
    metadata
    IFS=',' read -r -a WANT <<< "$PARTS"
    total=0
    for p in "${WANT[@]}"; do
      sz="$(file_field "_${p}.tar.gz" 2)"
      [[ -n "$sz" ]] || sc_die "part ${p} not found in article ${ARTICLE_ID}"
      total=$((total + sz))
    done
    sc_require_full_optin "${total} bytes ($(sc_human_bytes "$total")) for parts ${PARTS}; peak local disk is about this plus the extracted subset (0.5-2 GB)" "$CONFIRM" "ORCID public data file (article ${ARTICLE_ID})"
    for p in "${WANT[@]}"; do
      name="$(file_field "_${p}.tar.gz" 1)"; sz="$(file_field "_${p}.tar.gz" 2)"
      md5="$(file_field "_${p}.tar.gz" 3)"; url="$(file_field "_${p}.tar.gz" 4)"
      dest="${OUT}/${name}"
      if [[ -s "${dest}.sha256" && -f "$dest" && "$(sc_file_size "$dest")" == "$sz" ]]; then
        sc_log "reuse verified ${name} (sha256 $(awk '{print $1}' "${dest}.sha256"))"
        continue
      fi
      sc_fetch_full "$url" "$dest" "$sz"
      [[ "$(sc_file_size "$dest")" == "$sz" ]] || sc_die "size mismatch for ${name}"
      [[ -n "$md5" || "$ARTICLE_ID" != "$PIN_ARTICLE" ]] || sc_die "no published md5 for ${name}"
      sc_log "verifying md5 of ${name} (a few minutes for tens of GB)"
      got="$(sc_md5_file "$dest")"
      [[ -z "$md5" || "$md5" == "$got" ]] || sc_die "md5 mismatch for ${name}: published ${md5}, computed ${got}; delete the file and re-run"
      sha256sum "$dest" | sed "s#  .*/#  #" > "${dest}.sha256"
      sc_log "verified ${name} (md5 ${got}); sha256 $(awk '{print $1}' "${dest}.sha256")"
    done
    ;;
  extract)
    metadata
    name="$(file_field "_summaries.tar.gz" 1)"; sz="$(file_field "_summaries.tar.gz" 2)"
    md5="$(file_field "_summaries.tar.gz" 3)"; url="$(file_field "_summaries.tar.gz" 4)"
    [[ -n "$name" && -n "$sz" && "$md5" =~ ^[0-9a-f]{32}$ ]] || sc_die "figshare article ${ARTICLE_ID} lists no summaries file with an MD5"
    [[ -n "$ARCHIVE" ]] || ARCHIVE="${OUT}/${name}"
    [[ -f "$ARCHIVE" ]] || sc_die "archive not found; run: datasets/scripts/fetch-orcid.sh --full --confirm-full-download"
    [[ -s "${ARCHIVE}.sha256" ]] || sc_die "${ARCHIVE##*/}.sha256 is missing: fetch-orcid.sh --full writes it only after the MD5 matched"
    if [[ -z "$SNAPSHOT_DATE" ]]; then
      [[ "$ARTICLE_ID" == "$PIN_ARTICLE" ]] || sc_die "--snapshot-date is required for article ${ARTICLE_ID}"
      SNAPSHOT_DATE="$PIN_SNAPSHOT"
    fi
    DOI="$(head -1 "${FILES_TSV}" | sed -n 's/.*| doi \([^ |]*\).*/\1/p')"
    WD="$(sc_subset_workdir "$WORKDIR")"
    "${SC_ACQ[@]}" orcid-extract --workdir "$WD" --archive "$ARCHIVE" "${EXTRACT[@]}" \
      --expect-bytes "$sz" --expect-md5 "$md5" --snapshot-date "$SNAPSHOT_DATE" --source-url "$url" --doi "${DOI:-unknown}"
    ;;
esac

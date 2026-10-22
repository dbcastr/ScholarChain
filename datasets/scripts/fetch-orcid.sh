#!/usr/bin/env bash
# Bounded, idempotent retrieval of the ORCID Public Data File. Owner: dataset-engineer.
#
# Modes (default --metadata):
#   --metadata   figshare article metadata for the pinned annual file (file names, sizes, MD5s).
#   --sample     --metadata plus the first --head-bytes (default 512 KiB) of the summaries
#                tar.gz via an HTTP Range request. A tar.gz prefix yields complete XML members.
#   --full       download --parts (default: summaries) completely. Requires
#                --confirm-full-download; prints the expected size first; verifies MD5.
#
# Options:
#   --article-id N     figshare article (default 30375589 = ORCID Public Data File 2025,
#                      DOI 10.23640/07243.30375589.v1)
#   --parts LIST       comma list of file-name stems for --full, e.g. summaries,activities_0
#   --head-bytes N     range size for --sample
#   --refresh          re-download even if cached
#
# License: CC0 1.0 (https://info.orcid.org/public-data-file-use-policy/). Attribution to ORCID is
# requested and the privacy and publicity rights of featured individuals must be respected.
# No ORCID API credentials are used. Nothing is uploaded to S3.

SC_DATASET=orcid
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

MODE=metadata
ARTICLE_ID=30375589
PARTS="summaries"
HEAD_BYTES=524288
CONFIRM=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --metadata) MODE=metadata ;;
    --sample) MODE=sample ;;
    --full) MODE=full ;;
    --confirm-full-download) CONFIRM=1 ;;
    --article-id) ARTICLE_ID="$2"; shift ;;
    --parts) PARTS="$2"; shift ;;
    --head-bytes) HEAD_BYTES="$2"; shift ;;
    --refresh) export SC_REFRESH=1 ;;
    -h|--help) sed -n '2,23p' "$0"; exit 0 ;;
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
    sc_require_full_optin "${total} bytes ($(sc_human_bytes "$total")) for parts ${PARTS}" "$CONFIRM" "ORCID public data file (article ${ARTICLE_ID})"
    for p in "${WANT[@]}"; do
      name="$(file_field "_${p}.tar.gz" 1)"; sz="$(file_field "_${p}.tar.gz" 2)"
      md5="$(file_field "_${p}.tar.gz" 3)"; url="$(file_field "_${p}.tar.gz" 4)"
      dest="${OUT}/${name}"
      if [[ ! -f "$dest" || "$(sc_file_size "$dest")" != "$sz" ]]; then
        curl --fail --silent --show-error --location --continue-at - \
          --user-agent "${SC_USER_AGENT}" --output "$dest" "$url"
      fi
      [[ "$(sc_file_size "$dest")" == "$sz" ]] || sc_die "size mismatch for ${name}"
      got="$(sc_md5_file "$dest")"
      [[ -z "$md5" || "$md5" == "$got" ]] || sc_die "md5 mismatch for ${name}: published ${md5}, computed ${got}"
      sha256sum "$dest" | sed "s#  .*/#  #" > "${dest}.sha256"
      sc_log "verified ${name} (md5 ${got}); sha256 $(awk '{print $1}' "${dest}.sha256")"
    done
    ;;
esac

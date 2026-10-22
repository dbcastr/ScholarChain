#!/usr/bin/env bash
# Bounded, idempotent retrieval of the dblp XML snapshot. Owner: dataset-engineer.
#
# Modes (default --metadata):
#   --metadata   published MD5, HTTP headers (size, ETag, Last-Modified), and the pinned dated DTD
#                named by the snapshot's DOCTYPE (MD5 and SHA-256 verified). A few KB.
#   --sample     --metadata plus the first --head-bytes (default 1 MiB) of the pinned snapshot
#                via an HTTP Range request. Used by make-samples.sh.
#   --full       whole snapshot (about 1.03 GiB compressed). Requires --confirm-full-download,
#                prints the expected size first, verifies the published MD5, records SHA-256.
#
# Options:
#   --snapshot YYYY-MM-DD   pinned monthly release (default from the manifest: 2026-10-03)
#   --head-bytes N          range size for --sample (<= SCHOLARCHAIN_MAX_SMALL_BYTES)
#   --dtd NAME              DTD system ID declared by the snapshot's DOCTYPE
#                           (default from the manifest: dblp-2023-06-28.dtd)
#   --dtd-sha256 HEX        expected SHA-256 of that DTD (default from the manifest)
#   --refresh               re-download even if cached
#
# Source: https://doi.org/10.4230/dblp.xml.2026-10-03 (persistent monthly release, CC0 1.0).
# Output: ${SCHOLARCHAIN_DATASET_CACHE:-~/.cache/scholarchain/datasets}/dblp/<snapshot>/
# Nothing is uploaded to S3.

SC_DATASET=dblp
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

MODE=metadata
SNAPSHOT="2026-10-03"
HEAD_BYTES=1048576
DTD_NAME="dblp-2023-06-28.dtd"
DTD_SHA256="03ec35cb34a4227572a0e89da407b06b6e44a6cc23e19cabc3b49b702a5f897d"
CONFIRM=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --metadata) MODE=metadata ;;
    --sample) MODE=sample ;;
    --full) MODE=full ;;
    --confirm-full-download) CONFIRM=1 ;;
    --snapshot) SNAPSHOT="$2"; shift ;;
    --head-bytes) HEAD_BYTES="$2"; shift ;;
    --dtd) DTD_NAME="$2"; shift ;;
    --dtd-sha256) DTD_SHA256="$2"; shift ;;
    --refresh) export SC_REFRESH=1 ;;
    -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done

[[ "$SNAPSHOT" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || sc_die "--snapshot must be YYYY-MM-DD"
[[ "$DTD_NAME" =~ ^dblp-([0-9]{4})-[0-9]{2}-[0-9]{2}\.dtd$ ]] || sc_die "--dtd must be dblp-YYYY-MM-DD.dtd"
DTD_YEAR="${BASH_REMATCH[1]}"
[[ "$DTD_SHA256" =~ ^[0-9a-f]{64}$ ]] || sc_die "--dtd-sha256 must be 64 lowercase hex characters"
sc_require_cmd curl python3 md5sum sha256sum gzip

YEAR="${SNAPSHOT%%-*}"
BASE="https://drops.dagstuhl.de/storage/artifacts/dblp/xml/${YEAR}/dblp-${SNAPSHOT}.xml.gz"
# Dated DTDs are published next to the releases of their year; https://dblp.org/xml/release/<name>
# redirects here (observed 2026-10-21). The rolling https://dblp.org/xml/dblp.dtd is NOT used: its
# content is not pinned and its file name does not match the snapshot's DOCTYPE system ID.
DTD_URL="https://drops.dagstuhl.de/storage/artifacts/dblp/xml/${DTD_YEAR}/${DTD_NAME}"
OUT="$(sc_cache_dir dblp "snapshot_date=${SNAPSHOT}")"

metadata() {
  sc_fetch_small "${BASE}.md5" "${OUT}/dblp-${SNAPSHOT}.xml.gz.md5" 4096
  sc_fetch_small "${DTD_URL}" "${OUT}/${DTD_NAME}" 262144
  sc_fetch_small "${DTD_URL}.md5" "${OUT}/${DTD_NAME}.md5" 4096
  if [[ ! -s "${OUT}/headers.txt" || "${SC_REFRESH:-0}" == "1" ]]; then
    sc_head_headers "${BASE}" > "${OUT}/headers.txt"
  fi
  sc_log "published md5: $(awk '{print $1}' "${OUT}/dblp-${SNAPSHOT}.xml.gz.md5")"
  sc_log "headers: $(tr '\n' ' ' < "${OUT}/headers.txt")"
  local dtd_md5_pub dtd_md5 dtd_sha
  dtd_md5_pub="$(awk '{print $1}' "${OUT}/${DTD_NAME}.md5")"
  dtd_md5="$(sc_md5_file "${OUT}/${DTD_NAME}")"
  [[ "$dtd_md5_pub" == "$dtd_md5" ]] || sc_die "DTD md5 mismatch: published ${dtd_md5_pub}, computed ${dtd_md5}"
  dtd_sha="$(sc_sha256_file "${OUT}/${DTD_NAME}")"
  [[ "$dtd_sha" == "$DTD_SHA256" ]] || sc_die "DTD sha256 drift for ${DTD_NAME}: pinned ${DTD_SHA256}, got ${dtd_sha} (manifest needs a reviewed update)"
  sha256sum "${OUT}/${DTD_NAME}" | sed "s#  .*/#  #" > "${OUT}/${DTD_NAME}.sha256"
  sc_log "dtd ${DTD_NAME}: md5 ${dtd_md5} (matches published), sha256 ${dtd_sha} (matches pin)"
}

# Fail if the snapshot's DOCTYPE names a DTD other than the pinned one.
# Usage: check_doctype <first bytes of the decompressed XML on stdin>
check_doctype() {
  local declared
  declared="$(head -c 4096 | python3 -I -B -c 'import re,sys
m = re.search(r"<!DOCTYPE\s+dblp\s+SYSTEM\s+\"([^\"]+)\"", sys.stdin.buffer.read().decode("latin-1"))
print(m.group(1) if m else "")')"
  [[ -n "$declared" ]] || sc_die "no <!DOCTYPE dblp SYSTEM ...> found in the snapshot head"
  [[ "$declared" == "$DTD_NAME" ]] || sc_die "snapshot DOCTYPE declares ${declared}, pinned DTD is ${DTD_NAME} (update the manifest)"
  sc_log "DOCTYPE system ID ${declared} matches the pinned DTD"
}

expected_bytes() {
  grep -i '^content-length:' "${OUT}/headers.txt" | tail -1 | awk '{print $2}'
}

case "$MODE" in
  metadata)
    metadata
    ;;
  sample)
    metadata
    sc_fetch_range "${BASE}" "${OUT}/head-${HEAD_BYTES}.xml.gz" "${HEAD_BYTES}"
    { gzip -dc "${OUT}/head-${HEAD_BYTES}.xml.gz" 2>/dev/null || true; } | check_doctype
    sc_log "bounded head ready: ${OUT}/head-${HEAD_BYTES}.xml.gz"
    printf '%s\n' "${OUT}/head-${HEAD_BYTES}.xml.gz"
    ;;
  full)
    metadata
    EXP="$(expected_bytes)"
    [[ -n "$EXP" ]] || sc_die "could not determine expected size from HEAD"
    sc_require_full_optin "${EXP} bytes ($(sc_human_bytes "$EXP")) compressed; decompressed size TBD-at-retrieval (the first 1 MiB of this release decompressed to about 9 MiB)" "$CONFIRM" "dblp ${SNAPSHOT} full XML dump"
    DEST="${OUT}/dblp-${SNAPSHOT}.xml.gz"
    if [[ -f "$DEST" && "$(sc_file_size "$DEST")" == "$EXP" ]]; then
      sc_log "reuse complete ${DEST}"
    else
      curl --fail --silent --show-error --location --continue-at - \
        --user-agent "${SC_USER_AGENT}" --output "${DEST}" "${BASE}"
    fi
    [[ "$(sc_file_size "$DEST")" == "$EXP" ]] || sc_die "size mismatch for ${DEST}"
    PUB="$(awk '{print $1}' "${OUT}/dblp-${SNAPSHOT}.xml.gz.md5")"
    GOT="$(sc_md5_file "$DEST")"
    [[ "$PUB" == "$GOT" ]] || sc_die "md5 mismatch: published ${PUB}, computed ${GOT}"
    gzip -t "$DEST"
    { gzip -dc "$DEST" 2>/dev/null || true; } | check_doctype
    sha256sum "$DEST" | sed "s#  .*/#  #" > "${DEST}.sha256"
    sc_log "verified md5 ${GOT}; sha256 $(awk '{print $1}' "${DEST}.sha256")"
    sc_log "record size.observed and integrity.sha256 for dblp in datasets/dataset-manifest.yaml"
    ;;
esac

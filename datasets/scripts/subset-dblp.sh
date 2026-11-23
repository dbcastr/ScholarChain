#!/usr/bin/env bash
# dblp-subset-v2: count pass and nested V10/V50 extract over the pinned dblp release.
# Owner: dataset-engineer.
#
# Modes (one is required; neither transfers anything over the network):
#   --count     one streaming pass over the verified .xml.gz: a venue-stream x year histogram for
#               article and inproceedings records under journals/<x> and conf/<x>, with the share of
#               works that carry a DOI and the share of author mentions with an orcid= attribute.
#               Writes work/dblp-count/ (full tables) and return/subset-v2/dblp-count.yaml plus
#               dblp-stream-summary-top.tsv (the --top streams). STOP here: the human approves the
#               venue lists before --extract.
#   --extract   --v50 FILE --v10 FILE: one streaming pass that writes both nested inputs,
#               upload/dblp/snapshot_date=<snap>/subset-v2-{50k,10k}/dblp-subset-v2-{50k,10k}.xml
#               (uncompressed, records byte for byte, original prolog and DOCTYPE), the sorted DOI
#               and dblp author@orcid lists under work/dblp-extract/, and the return files
#               dblp-extract.yaml, venues-v50.txt, venues-v10.txt, request-lists/dois-*.txt.gz.
#               V10 must be inside V50; journals/corr is always refused. Keep the venue files under
#               the workdir (for example $W/venues-v50.txt): both modes refuse a dirty checkout or an
#               input file inside it before the pass starts, because validate-return refuses the
#               return files of a dirty tree.
#
# Options:
#   --snapshot YYYY-MM-DD   pinned dblp release (default 2026-10-03, from the manifest)
#   --years YYYY-YYYY       year window (default 2010-2026)
#   --top N                 streams kept in the returned summary (default 1500)
#   --input FILE            the release .xml.gz (default: the fetch-dblp.sh --full cache file)
#   --workdir DIR           subset-v2 workdir (default ${SCHOLARCHAIN_DATASET_CACHE}/subset-v2)
#
# The input must be the file fetch-dblp.sh --full verified: next to it, <file>.md5 holds the
# published MD5 and <file>.sha256 exists (fetch-dblp.sh writes it only after the MD5 matched). The
# MD5 and SHA-256 are recomputed during the pass and recorded. Nothing is uploaded to S3.

SC_DATASET=dblp-subset
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

MODE=""
SNAPSHOT="2026-10-03"
YEARS="2010-2026"
TOP=1500
INPUT=""
V50=""
V10=""
WORKDIR=""
DTD_NAME="dblp-2023-06-28.dtd"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --count) MODE=count ;;
    --extract) MODE=extract ;;
    --v50) V50="$2"; shift ;;
    --v10) V10="$2"; shift ;;
    --snapshot) SNAPSHOT="$2"; shift ;;
    --years) YEARS="$2"; shift ;;
    --top) TOP="$2"; shift ;;
    --input) INPUT="$2"; shift ;;
    --workdir) WORKDIR="$2"; shift ;;
    -h|--help) sed -n '2,31p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
[[ -n "$MODE" ]] || sc_die "choose --count or --extract (see --help)"
[[ "$SNAPSHOT" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || sc_die "--snapshot must be YYYY-MM-DD"
if [[ ! "$TOP" =~ ^[0-9]+$ ]] || (( TOP < 1 || TOP > 5000 )); then
  sc_die "--top must be within 1..5000"
fi
sc_require_cmd python3

if [[ -z "$INPUT" ]]; then
  INPUT="${SC_CACHE}/dblp/snapshot_date=${SNAPSHOT}/dblp-${SNAPSHOT}.xml.gz"
fi
[[ -f "$INPUT" ]] || sc_die "dblp release not found; run: datasets/scripts/fetch-dblp.sh --full --confirm-full-download --snapshot ${SNAPSHOT}"
[[ -s "${INPUT}.md5" ]] || sc_die "published md5 file ${INPUT##*/}.md5 is missing (fetch-dblp.sh --metadata writes it)"
[[ -s "${INPUT}.sha256" ]] || sc_die "${INPUT##*/}.sha256 is missing: fetch-dblp.sh --full writes it only after the published MD5 matched"
PUB_MD5="$(awk '{print $1; exit}' "${INPUT}.md5")"
[[ "$PUB_MD5" =~ ^[0-9a-f]{32}$ ]] || sc_die "malformed published md5 in ${INPUT##*/}.md5"
URL="https://drops.dagstuhl.de/storage/artifacts/dblp/xml/${SNAPSHOT%%-*}/dblp-${SNAPSHOT}.xml.gz"
WD="$(sc_subset_workdir "$WORKDIR")"
COMMON=(--input "$INPUT" --published-md5 "$PUB_MD5" --source-url "$URL" --snapshot "$SNAPSHOT"
        --dtd "$DTD_NAME" --years "$YEARS" --workdir "$WD")

case "$MODE" in
  count)
    sc_log "count pass over ${INPUT##*/} (one streaming pass; about 6 GB decompressed for the full release)"
    "${SC_ACQ[@]}" dblp-count "${COMMON[@]}" --top "$TOP"
    ;;
  extract)
    [[ -f "$V50" && -f "$V10" ]] || sc_die "--extract needs --v50 FILE and --v10 FILE (the approved venue lists)"
    "${SC_ACQ[@]}" dblp-extract "${COMMON[@]}" --v50 "$V50" --v10 "$V10"
    ;;
esac

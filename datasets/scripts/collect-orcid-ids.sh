#!/usr/bin/env bash
# Collect the ORCID iDs of one subset-v2 input. Owner: dataset-engineer.
#
# Usage: collect-orcid-ids.sh --label subset-v2-50k|subset-v2-10k [--superset FILE] [--workdir DIR]
#
# Union of three fields of the selected works, read from the workdir (no network):
#   - dblp author@orcid      work/dblp-extract/<label>.dblp-orcids.txt (subset-dblp.sh --extract)
#   - OpenAlex               authorships[].author.orcid in upload/openalex/snapshot_date=*/<label>/works/
#   - Crossref               author[].ORCID in upload/crossref/snapshot_date=*/<label>/works/
# Each value is normalised (https://orcid.org/ prefix removed, final x upper-cased) and kept only if
# its ISO 7064 MOD 11-2 check character is valid. Output: work/orcid-ids/<label>.txt (sorted, unique)
# and return/subset-v2/orcid-ids-<label>.yaml (per-source counts, invalid counts, list SHA-256).
# For subset-v2-10k the 50K list is the default --superset; every 10K iD must be in it.

SC_DATASET=orcid-ids
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

LABEL=""
SUPERSET=""
WORKDIR=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --label) LABEL="$2"; shift ;;
    --superset) SUPERSET="$2"; shift ;;
    --workdir) WORKDIR="$2"; shift ;;
    -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
[[ "$LABEL" == "subset-v2-50k" || "$LABEL" == "subset-v2-10k" ]] || sc_die "--label must be subset-v2-50k or subset-v2-10k"
sc_require_cmd python3
WD="$(sc_subset_workdir "$WORKDIR")"
ARGS=(--workdir "$WD" --label "$LABEL")
if [[ -z "$SUPERSET" && "$LABEL" == "subset-v2-10k" ]]; then
  SUPERSET="${WD}/work/orcid-ids/subset-v2-50k.txt"
  [[ -f "$SUPERSET" ]] || sc_die "collect the subset-v2-50k iDs first (the 10K set is checked against them)"
fi
[[ -z "$SUPERSET" ]] || ARGS+=(--superset "$SUPERSET")
"${SC_ACQ[@]}" collect-orcid-ids "${ARGS[@]}"

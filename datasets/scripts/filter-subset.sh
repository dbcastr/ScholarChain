#!/usr/bin/env bash
# Deterministic 50K -> 10K filter of the subset-v2 API files. Owner: dataset-engineer.
#
# Usage: filter-subset.sh [--dois FILE] [--workdir DIR]
#
# Reads the subset-v2-50k Crossref works and OpenAlex works and entities from the workdir upload/
# tree (no network) and writes the subset-v2-10k copies under the same snapshot dates:
#   - works: the 50K lines whose request DOI is in the 10K DOI list (default:
#     work/dblp-extract/subset-v2-10k.dois.txt from subset-dblp.sh --extract);
#   - OpenAlex authors, institutions, sources, topics: the 50K lines whose ID the kept 10K works
#     reference.
# Lines are copied byte for byte in 50K order, so the output depends only on the 50K files and the
# 10K list. Writes meta/ (requests, status, index, filter.yaml) per prefix and
# return/subset-v2/filter-subset-v2-10k.yaml with the SHA-256 of every source and output batch.

SC_DATASET=filter-subset
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

DOIS=""
WORKDIR=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --dois) DOIS="$2"; shift ;;
    --workdir) WORKDIR="$2"; shift ;;
    -h|--help) sed -n '2,15p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
sc_require_cmd python3
WD="$(sc_subset_workdir "$WORKDIR")"
[[ -n "$DOIS" ]] || DOIS="${WD}/work/dblp-extract/subset-v2-10k.dois.txt"
[[ -f "$DOIS" ]] || sc_die "10K DOI list not found; run subset-dblp.sh --extract first"
"${SC_ACQ[@]}" filter-subset --workdir "$WD" --dois "$DOIS"

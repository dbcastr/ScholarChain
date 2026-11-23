#!/usr/bin/env bash
# Regenerate the real (non-synthetic) repository samples under datasets/samples. Owner: dataset-engineer.
#
# Bounded by construction. Total network transfer is roughly 2-3 MB:
#   dblp      1 MiB range request on the pinned monthly release + MD5 + DTD
#   ORCID     512 KiB range request on the 2025 summaries tar.gz + figshare metadata
#   OpenAlex  snapshot manifest (< 1 MiB), entity manifests (< 4 MiB each, usually much less),
#             the 2 smallest part files per sampled entity (<= 256 KiB each), <= 8 API works
#   Crossref  <= 8 API works
#   OpenCitations  <= 8 x 2 API calls
#
# Usage: make-samples.sh [--only dblp|orcid|openalex|crossref|opencitations|er-gold]... [--refresh]
#
# er-gold (opt-in: never part of the default run) builds the entity-resolution gold-candidate
# sample under samples/er-gold-v1 by rule er-sample-v1 (see dataset-manifest.yaml, dblp.samples).
# It adds a 6 MiB range request on the pinned dblp release plus at most 2 x (46 + 14 slack) API
# calls (Crossref 1 call/s, OpenAlex 5 calls/s), about 3 MB of transfer, all cached outside the
# repository. It never touches an existing sample file.
#
# Idempotent: cached downloads are reused; sample files are rewritten deterministically from
# them. API-backed samples change only when --refresh re-queries the APIs. Synthetic samples are
# hand-written, labeled SYNTHETIC, and never touched by this script.

SC_DATASET=samples
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

ONLY=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --only) ONLY+=("$2"); shift ;;
    --refresh) export SC_REFRESH=1 ;;
    -h|--help) sed -n '2,23p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
want_explicit() { local x; for x in "${ONLY[@]}"; do [[ "$x" == "$1" ]] && return 0; done; return 1; }
want() { [[ "$1" == "er-gold" ]] && return 1; [[ ${#ONLY[@]} -eq 0 ]] && return 0; local x; for x in "${ONLY[@]}"; do [[ "$x" == "$1" ]] && return 0; done; return 1; }

PY=(python3 -I -B "${SC_PY_LIB}")
S="${SC_DATASETS_DIR}/samples"
# retrieved_at is the newest mtime among the cached inputs, so re-running without --refresh
# reproduces byte-identical samples and sidecars.
mtime_utc() {
  local newest
  newest="$(for f in "$@"; do stat -c %Y "$f"; done | sort -n | tail -1)"
  date -u -d "@${newest}" +%Y-%m-%dT%H:%M:%SZ
}
DBLP_SNAPSHOT="2026-10-03"
DBLP_SAMPLE="${S}/dblp/dblp-${DBLP_SNAPSHOT}-head-sample.xml"
DOIS="${S}/dblp/dblp-${DBLP_SNAPSHOT}-head-sample.dois.txt"
mkdir -p "${S}"/{dblp,orcid,openalex,crossref,opencitations}

sidecar() { "${PY[@]}" sidecar --generator "datasets/scripts/make-samples.sh" "$@"; }

if want dblp; then
  HEAD="$("${SC_SCRIPTS_DIR}/fetch-dblp.sh" --sample --snapshot "${DBLP_SNAPSHOT}" | tail -1)"
  "${PY[@]}" dblp-select --prefix-gz "$HEAD" --out "$DBLP_SAMPLE" --ids "${DBLP_SAMPLE%.xml}.ids.tsv" \
    --per-category 2 --max-records 22
  "${PY[@]}" dblp-dois --sample "$DBLP_SAMPLE" --limit 8 > "$DOIS"
  sidecar --retrieved-at "$(mtime_utc "$HEAD")" --sample "$DBLP_SAMPLE" --out "${DBLP_SAMPLE}.provenance.yaml" --dataset dblp --synthetic false \
    --license "CC0-1.0" --license-url "https://creativecommons.org/publicdomain/zero/1.0/legalcode" \
    --snapshot "dblp-${DBLP_SNAPSHOT} (DOI 10.4230/dblp.xml.${DBLP_SNAPSHOT})" \
    --source-url "https://drops.dagstuhl.de/storage/artifacts/dblp/xml/${DBLP_SNAPSHOT%%-*}/dblp-${DBLP_SNAPSHOT}.xml.gz (bytes 0-1048575)" \
    --ids-file "${DBLP_SAMPLE%.xml}.ids.tsv" \
    --modification "selected complete records from the first 1 MiB (compressed) by the categories in dblp-select; record text is byte-identical to the source"
fi

if want crossref; then
  [[ -s "$DOIS" ]] || sc_die "run the dblp step first (missing ${DOIS})"
  mapfile -t CR < <("${SC_SCRIPTS_DIR}/fetch-crossref.sh" --lookup-dois "$DOIS" --max 8)
  OUTF="${S}/crossref/works-linked-to-dblp-sample.jsonl"
  "${PY[@]}" json-clean --kind crossref --out "$OUTF" "${CR[@]}"
  python3 -I -B -c 'import json,sys
print("doi")
for l in open(sys.argv[1]): print(json.loads(l)["DOI"])' "$OUTF" > "${OUTF%.jsonl}.ids.tsv"
  sidecar --retrieved-at "$(mtime_utc "${CR[@]}")" --sample "$OUTF" --out "${OUTF}.provenance.yaml" --dataset crossref --synthetic false \
    --license "Crossref bibliographic metadata: facts, not subject to copyright (abstracts removed)" \
    --license-url "https://www.crossref.org/documentation/retrieve-metadata/" \
    --snapshot "REST API responses (see retrieved_at_utc)" \
    --source-url "https://api.crossref.org/works/{doi} for each DOI in ${DOIS#"${SC_REPO_ROOT}/"}" \
    --ids-file "${OUTF%.jsonl}.ids.tsv" \
    --modification "unwrapped the API 'message' object; removed 'abstract' when present (publisher/author copyright); keys sorted"
fi

if want openalex; then
  [[ -s "$DOIS" ]] || sc_die "run the dblp step first (missing ${DOIS})"
  mapfile -t OA < <("${SC_SCRIPTS_DIR}/fetch-openalex.sh" --lookup-dois "$DOIS" --max 8)
  OUTF="${S}/openalex/works-linked-to-dblp-sample.jsonl"
  "${PY[@]}" json-clean --kind openalex --out "$OUTF" "${OA[@]}"
  python3 -I -B -c 'import json,sys
print("openalex_id\tdoi")
for l in open(sys.argv[1]):
  o=json.loads(l); print(o["id"]+"\t"+str(o.get("doi")))' "$OUTF" > "${OUTF%.jsonl}.ids.tsv"
  sidecar --retrieved-at "$(mtime_utc "${OA[@]}")" --sample "$OUTF" --out "${OUTF}.provenance.yaml" --dataset openalex --synthetic false \
    --license "CC0-1.0" --license-url "https://openalex.s3.amazonaws.com/LICENSE.txt" \
    --snapshot "REST API responses (API format; see datasets/schemas/openalex.md)" \
    --source-url "https://api.openalex.org/works/doi:{doi} for each DOI in ${DOIS#"${SC_REPO_ROOT}/"}" \
    --ids-file "${OUTF%.jsonl}.ids.tsv" \
    --modification "removed abstract_inverted_index (abstract text); keys sorted"

  # Snapshot-format records: the smallest complete part files of each entity, byte-checked.
  mapfile -t PARTS < <("${SC_SCRIPTS_DIR}/fetch-openalex.sh" --sample --entities works,authors,institutions,sources,topics)
  SNAPDATE="$(python3 -I -B -c 'import json,sys; print(json.load(open(sys.argv[1]))["date"])' "${SC_CACHE}/openalex/metadata/manifest.json")"
  for e in works authors institutions sources topics; do
    OUTF="${S}/openalex/snapshot-${SNAPDATE}-${e}-sample.jsonl"
    TMPD="$(mktemp -d)"
    urls=()
    inputs=()
    i=0
    for row in "${PARTS[@]}"; do
      IFS=$'\t' read -r ent url size count <<< "$row"
      [[ "$ent" == "$e" ]] || continue
      rel="${url#"https://openalex.s3.amazonaws.com/data/jsonl/${e}/"}"
      inputs+=("${SC_CACHE}/openalex/snapshot_date=${SNAPDATE}/parts/${e}/${rel//\//__}")
      gzip -dc "${inputs[-1]}" > "${TMPD}/part-${i}.json-lines"
      urls+=("--source-url" "${url} (${size} bytes, ${count} records per manifest)")
      i=$((i + 1))
    done
    # json-clean expects one JSON document per input file; split lines into files.
    j=0
    while IFS= read -r line; do printf '%s' "$line" > "${TMPD}/rec-$(printf '%05d' "$j").json"; j=$((j + 1)); done < <(cat "${TMPD}"/part-*.json-lines)
    "${PY[@]}" json-clean --kind openalex --out "$OUTF" "${TMPD}"/rec-*.json
    python3 -I -B -c 'import json,sys
print("openalex_id")
for l in open(sys.argv[1]): print(json.loads(l)["id"])' "$OUTF" > "${OUTF%.jsonl}.ids.tsv"
    sidecar --retrieved-at "$(mtime_utc "${inputs[@]}")" --sample "$OUTF" --out "${OUTF}.provenance.yaml" --dataset openalex --synthetic false \
      --license "CC0-1.0" --license-url "https://openalex.s3.amazonaws.com/LICENSE.txt" \
      --snapshot "openalex snapshot ${SNAPDATE} (data/jsonl/manifest.json date)" \
      "${urls[@]}" --ids-file "${OUTF%.jsonl}.ids.tsv" \
      --modification "decompressed the smallest complete part files of the entity; removed abstract_inverted_index when present; keys sorted"
    rm -rf "$TMPD"
  done
fi

if want opencitations; then
  [[ -s "$DOIS" ]] || sc_die "run the dblp step first (missing ${DOIS})"
  mapfile -t OC < <("${SC_SCRIPTS_DIR}/fetch-opencitations.sh" --lookup-dois "$DOIS" --max 8)
  OUTF="${S}/opencitations/citations-and-references-of-dblp-sample.jsonl"
  "${PY[@]}" json-clean --kind opencitations --out "$OUTF" "${OC[@]}"
  python3 -I -B -c 'import json,sys
print("oci")
for l in open(sys.argv[1]): print(json.loads(l)["oci"])' "$OUTF" > "${OUTF%.jsonl}.ids.tsv"
  sidecar --retrieved-at "$(mtime_utc "${OC[@]}")" --sample "$OUTF" --out "${OUTF}.provenance.yaml" --dataset opencitations --synthetic false \
    --license "CC0-1.0" --license-url "https://opencitations.net/about" \
    --snapshot "Index API v2 responses (see retrieved_at_utc)" \
    --source-url "https://api.opencitations.net/index/v2/{citations,references}/doi:{doi} for each DOI in ${DOIS#"${SC_REPO_ROOT}/"}" \
    --ids-file "${OUTF%.jsonl}.ids.tsv" \
    --modification "concatenated API arrays into JSON Lines; keys sorted"
fi

if want orcid; then
  # The committed ORCID samples come from the 2025 file; the 2026 file is the subset-v2 source.
  HEAD="$("${SC_SCRIPTS_DIR}/fetch-orcid.sh" --sample --article-id 30375589 | tail -1)"
  ODIR="${S}/orcid/summaries-2025"
  rm -f "${ODIR}"/*.xml "${ODIR}"/*.provenance.yaml
  "${PY[@]}" orcid-select --prefix-gz "$HEAD" --outdir "$ODIR" --ids "${S}/orcid/summaries-2025.ids.tsv" \
    --max-records 6 --max-record-bytes 40000
  tail -n +2 "${S}/orcid/summaries-2025.ids.tsv" | while IFS=$'\t' read -r oid cat member; do
    one="$(mktemp)"; printf 'orcid\tselection_category\tsource_member\n%s\t%s\t%s\n' "$oid" "$cat" "$member" > "$one"
    sidecar --retrieved-at "$(mtime_utc "$HEAD")" --sample "${ODIR}/${oid}.xml" --out "${ODIR}/${oid}.xml.provenance.yaml" --dataset orcid --synthetic false \
      --license "CC0-1.0" --license-url "https://info.orcid.org/public-data-file-use-policy/" \
      --snapshot "ORCID Public Data File 2025 (DOI 10.23640/07243.30375589.v1)" \
      --source-url "https://ndownloader.figshare.com/files/58834837 (ORCID_2025_10_summaries.tar.gz, bytes 0-524287; member ${member})" \
      --ids-file "$one" \
      --modification "none: record XML is byte-identical to the tar member; records exposing an e-mail element were excluded"
    rm -f "$one"
  done
fi

if want synthetic; then
  # Hand-written synthetic samples: only their ID lists and provenance sidecars are (re)written.
  SYN_LIC="CC0-1.0 (synthetic; dedicated by the ScholarChain project; no third-party data)"
  SYN_URL="https://creativecommons.org/publicdomain/zero/1.0/legalcode"
  sidecar() { "${PY[@]}" sidecar --generator "datasets/scripts/make-samples.sh" --retrieved-at "n/a (synthetic)" "$@"; }
  f="${S}/dblp/dblp-synthetic-coauthorship-sample.xml"
  { printf 'dblp_key\n'; grep -o 'key="[^"]*"' "$f" | sed 's/key="\(.*\)"/\1/'; } > "${f%.xml}.ids.tsv"
  sidecar --sample "$f" --out "${f}.provenance.yaml" --dataset dblp --synthetic true --license "$SYN_LIC" \
    --license-url "$SYN_URL" --snapshot "none (synthetic)" --source-url "https://drops.dagstuhl.de/storage/artifacts/dblp/xml/2023/dblp-2023-06-28.dtd (structure only)" \
    --ids-file "${f%.xml}.ids.tsv" --modification "hand-written synthetic records; see the file header"
  f="${S}/crossref/works-synthetic-sample.jsonl"
  python3 -I -B -c 'import json,sys
print("doi")
for l in open(sys.argv[1]): print(json.loads(l)["DOI"])' "$f" > "${f%.jsonl}.ids.tsv"
  sidecar --sample "$f" --out "${f}.provenance.yaml" --dataset crossref --synthetic true --license "$SYN_LIC" \
    --license-url "$SYN_URL" --snapshot "none (synthetic)" \
    --source-url "https://api.crossref.org/prefixes/10.5555 (test prefix ownership only)" \
    --ids-file "${f%.jsonl}.ids.tsv" --modification "hand-written synthetic records; see the _scholarchain_synthetic field"
  for f in "${S}"/orcid/synthetic/*.xml; do
    one="$(mktemp)"; printf 'orcid\n%s\n' "$(basename "$f" .xml)" > "$one"
    sidecar --sample "$f" --out "${f}.provenance.yaml" --dataset orcid --synthetic true --license "$SYN_LIC" \
      --license-url "$SYN_URL" --snapshot "none (synthetic)" \
      --source-url "datasets/samples/orcid/summaries-2025 (element layout only)" \
      --ids-file "$one" --modification "hand-written synthetic record; see the file header"
    rm -f "$one"
  done
fi

if want_explicit er-gold; then
  # Rule er-sample-v1: deterministic, independent of any entity-resolution output.
  ER_SEED="scholarchain-er-sample-v1"   # fixed string; rank = SHA-256(seed|dblp_key)
  ER_N=46                               # works kept (chosen from a name-equality count, not from matcher output)
  ER_SLACK=14                           # extra ranked candidates examined in case Crossref has no record
  ER_HEAD_BYTES=6291456                 # 6 MiB range request, within the 8 MiB small-transfer cap
  ER_DIR="${S}/er-gold-v1"
  mkdir -p "${ER_DIR}"/{dblp,crossref,openalex}
  HEAD="$("${SC_SCRIPTS_DIR}/fetch-dblp.sh" --sample --snapshot "${DBLP_SNAPSHOT}" --head-bytes "${ER_HEAD_BYTES}" | tail -1)"
  # Scratch files live in the download cache (outside the repository) and are overwritten each run.
  WORK="$(sc_cache_dir er-gold-v1 work)"
  "${PY[@]}" dblp-er-candidates --prefix-gz "$HEAD" --seed "$ER_SEED" --limit $((ER_N + ER_SLACK)) \
    --exclude-ids "${DBLP_SAMPLE%.xml}.ids.tsv" > "${WORK}/candidates.tsv"
  cut -f3 "${WORK}/candidates.tsv" > "${WORK}/candidates.dois"
  "${SC_SCRIPTS_DIR}/fetch-crossref.sh" --lookup-dois "${WORK}/candidates.dois" --max $((ER_N + ER_SLACK)) > /dev/null
  "${PY[@]}" er-keep-found --candidates "${WORK}/candidates.tsv" --crossref-dir "${SC_CACHE}/crossref/api-lookups" --n "$ER_N" > "${WORK}/kept.tsv"
  cut -f1 "${WORK}/kept.tsv" > "${WORK}/kept.keys"
  cut -f2 "${WORK}/kept.tsv" > "${WORK}/kept.dois"
  XML="${ER_DIR}/dblp/dblp-${DBLP_SNAPSHOT}-er-sample-v1.xml"
  "${PY[@]}" dblp-er-extract --prefix-gz "$HEAD" --keys "${WORK}/kept.keys" --out "$XML" --ids "${WORK}/dblp.ids.tsv"
  { printf 'dblp_key\tdoi\tselection_rank_sha256\n'
    tail -n +2 "${WORK}/dblp.ids.tsv" | while IFS=$'\t' read -r k d; do
      printf '%s\t%s\t%s\n' "$k" "$d" "$(awk -F'\t' -v k="$k" '$2==k{print $1}' "${WORK}/candidates.tsv")"
    done; } > "${XML%.xml}.ids.tsv"
  sidecar --retrieved-at "$(mtime_utc "$HEAD")" --sample "$XML" --out "${XML}.provenance.yaml" --dataset dblp --synthetic false \
    --license "CC0-1.0" --license-url "https://creativecommons.org/publicdomain/zero/1.0/legalcode" \
    --snapshot "dblp-${DBLP_SNAPSHOT} (DOI 10.4230/dblp.xml.${DBLP_SNAPSHOT})" \
    --source-url "https://drops.dagstuhl.de/storage/artifacts/dblp/xml/${DBLP_SNAPSHOT%%-*}/dblp-${DBLP_SNAPSHOT}.xml.gz (bytes 0-$((ER_HEAD_BYTES - 1)))" \
    --ids-file "${XML%.xml}.ids.tsv" \
    --modification "rule er-sample-v1: eligible = article|inproceedings|incollection with an author, a year and a doi.org DOI, not in the existing head sample; ranked by SHA-256('${ER_SEED}|' + dblp_key) ascending; the first ${ER_N} whose DOI Crossref resolves (of the first $((ER_N + ER_SLACK)) ranked); record text byte-identical to the source, written in file order"
  mapfile -t CR < <("${SC_SCRIPTS_DIR}/fetch-crossref.sh" --lookup-dois "${WORK}/kept.dois" --max "$ER_N")
  OUTF="${ER_DIR}/crossref/works-er-sample-v1.jsonl"
  "${PY[@]}" json-clean --kind crossref --out "$OUTF" "${CR[@]}"
  python3 -I -B -c 'import json,sys
print("doi")
for l in open(sys.argv[1]): print(json.loads(l)["DOI"])' "$OUTF" > "${OUTF%.jsonl}.ids.tsv"
  sidecar --retrieved-at "$(mtime_utc "${CR[@]}")" --sample "$OUTF" --out "${OUTF}.provenance.yaml" --dataset crossref --synthetic false \
    --license "Crossref bibliographic metadata: facts, not subject to copyright (abstracts removed)" \
    --license-url "https://www.crossref.org/documentation/retrieve-metadata/" \
    --snapshot "REST API responses (see retrieved_at_utc)" \
    --source-url "https://api.crossref.org/works/{doi} for each DOI in datasets/samples/er-gold-v1/dblp/dblp-${DBLP_SNAPSHOT}-er-sample-v1.ids.tsv" \
    --ids-file "${OUTF%.jsonl}.ids.tsv" \
    --modification "selected by the DOIs of the rule er-sample-v1 dblp sample; unwrapped the API 'message' object; removed 'abstract' when present; keys sorted"
  mapfile -t OA < <("${SC_SCRIPTS_DIR}/fetch-openalex.sh" --lookup-dois "${WORK}/kept.dois" --max "$ER_N")
  OUTF="${ER_DIR}/openalex/works-er-sample-v1.jsonl"
  "${PY[@]}" json-clean --kind openalex --out "$OUTF" "${OA[@]}"
  python3 -I -B -c 'import json,sys
print("openalex_id\tdoi")
for l in open(sys.argv[1]):
  o=json.loads(l); print(o["id"]+"\t"+str(o.get("doi")))' "$OUTF" > "${OUTF%.jsonl}.ids.tsv"
  sidecar --retrieved-at "$(mtime_utc "${OA[@]}")" --sample "$OUTF" --out "${OUTF}.provenance.yaml" --dataset openalex --synthetic false \
    --license "CC0-1.0" --license-url "https://openalex.s3.amazonaws.com/LICENSE.txt" \
    --snapshot "REST API responses (API format; see datasets/schemas/openalex.md)" \
    --source-url "https://api.openalex.org/works/doi:{doi} for each DOI in datasets/samples/er-gold-v1/dblp/dblp-${DBLP_SNAPSHOT}-er-sample-v1.ids.tsv" \
    --ids-file "${OUTF%.jsonl}.ids.tsv" \
    --modification "selected by the DOIs of the rule er-sample-v1 dblp sample; removed abstract_inverted_index; keys sorted"
  "${PY[@]}" er-estimate --dblp "$XML" --crossref "${ER_DIR}/crossref/works-er-sample-v1.jsonl" --openalex "${OUTF}" >&2
fi

sc_log "samples regenerated under ${S}; run datasets/scripts/validate-datasets.sh"

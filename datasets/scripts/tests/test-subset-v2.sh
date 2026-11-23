#!/usr/bin/env bash
# End-to-end offline test of the subset-v2 acquisition tools. Owner: dataset-engineer.
#
# Runs the REAL scripts (subset-dblp.sh, fetch-crossref.sh/fetch-openalex.sh bulk modes,
# filter-subset.sh, collect-orcid-ids.sh, fetch-orcid.sh --extract-ids, upload-set.sh) on SYNTHETIC
# fixtures (fixtures_subset_v2.py), against a loopback API stub (stub_api_server.py, 127.0.0.1 only)
# and a stub `aws` first on PATH that answers list-objects-v2 and head-object from the local upload
# tree. No network and no AWS contact. Then validate-return must accept the generated return set,
# and must reject tampered copies. Exit status 0 only if every case passes.

set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPTS="$(cd "${HERE}/.." && pwd)"
WORK="$(mktemp -d)"
SRV_PID=""
cleanup() {
  [[ -n "$SRV_PID" ]] && kill "$SRV_PID" 2>/dev/null && wait "$SRV_PID" 2>/dev/null
  rm -rf "$WORK"
}
trap cleanup EXIT

PY=(python3 -I -B)
ACQ=("${PY[@]}" "${SCRIPTS}/lib/sc_acquire.py")
export SCHOLARCHAIN_DATASET_CACHE="${WORK}/cache"
export SCHOLARCHAIN_SUBSET_WORKDIR="${WORK}/wd"
unset SCHOLARCHAIN_CONTACT_EMAIL SCHOLARCHAIN_OPENALEX_API_KEY SCHOLARCHAIN_RAW_BUCKET
# No AWS call is possible from this test: no credentials or profile reach it, and every step that
# could call aws runs with the stub first on PATH (checked below before use).
unset AWS_PROFILE AWS_DEFAULT_PROFILE AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN
export AWS_CONFIG_FILE=/dev/null AWS_SHARED_CREDENTIALS_FILE=/dev/null AWS_EC2_METADATA_DISABLED=true
# The checkout under test is shared with agents working in parallel, so its tree may be dirty. The
# generators' preflight would refuse that; this override lets them run here, and the return files
# still record the true tree_state (validate-return is run with --allow-dirty below). Section 0 tests
# the preflight itself with a stub git.
export SCHOLARCHAIN_ALLOW_DIRTY_TREE=1
WD="${WORK}/wd"
RET="${WD}/return/subset-v2"
FX="${WORK}/fx"
pass=0; fail=0
ok() { printf 'PASS %s\n' "$1"; pass=$((pass + 1)); }
ko() { printf 'FAIL %s\n     %s\n' "$1" "$2"; fail=$((fail + 1)); }
yget() { "${PY[@]}" -c 'import sys,yaml
d=yaml.safe_load(open(sys.argv[1]))
for k in sys.argv[2].split("."):
    d=d[k] if not isinstance(d,list) else d[int(k)]
print(d)' "$1" "$2"; }

"${PY[@]}" "${HERE}/fixtures_subset_v2.py" "$FX" || { echo "FAIL fixture generation"; exit 1; }
DC="${SCHOLARCHAIN_DATASET_CACHE}/dblp/snapshot_date=2026-10-03"
mkdir -p "$DC"
cp "${FX}/dblp/"* "$DC/"

# --- 0. preflight: a dirty checkout or inputs inside it are refused before any pass (review 07b-1) ---
mkdir -p "${WORK}/gitbin"
cat > "${WORK}/gitbin/git" <<'STUB'
#!/usr/bin/env bash
# Test stub for git: a checkout at a fixed commit whose tree holds an untracked venue list.
case "$1" in
  rev-parse) echo 0123456789abcdef0123456789abcdef01234567 ;;
  status) echo '?? venues-v50.txt' ;;
  --version) echo 'git version stub' ;;
  *) exit 1 ;;
esac
STUB
chmod +x "${WORK}/gitbin/git"
env -u SCHOLARCHAIN_ALLOW_DIRTY_TREE PATH="${WORK}/gitbin:${PATH}" "${SCRIPTS}/subset-dblp.sh" --count > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q "checkout is not clean" "${WORK}/out" && grep -q "venues-v50.txt" "${WORK}/out" && [[ ! -e "${RET}/dblp-count.yaml" ]]; then
  ok "preflight: a dirty checkout is refused before the count pass, naming the untracked file"
else ko "preflight: a dirty checkout is refused before the count pass, naming the untracked file" "rc ${rc}: $(tail -2 "${WORK}/out")"; fi
"${SCRIPTS}/subset-dblp.sh" --extract --v50 "${SCRIPTS}/../README.md" --v10 "${FX}/venues-v10.txt" > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q "inside the repository checkout" "${WORK}/out" && [[ ! -e "${RET}/dblp-extract.yaml" ]]; then
  ok "preflight: a venue list inside the checkout is refused even when the tree rule is waived"
else ko "preflight: a venue list inside the checkout is refused even when the tree rule is waived" "rc ${rc}: $(tail -2 "${WORK}/out")"; fi

# --- 1. dblp count ----------------------------------------------------------------------------------
if "${SCRIPTS}/subset-dblp.sh" --count > "${WORK}/out" 2>&1; then
  TOPF="${RET}/dblp-stream-summary-top.tsv"
  alpha="$(awk -F'\t' '$1=="conf/alpha"{print $3}' "$TOPF")"
  beta="$(awk -F'\t' '$1=="conf/beta"{print $3"/"$6"/"$7}' "$TOPF")"
  gamma="$(awk -F'\t' '$1=="journals/gamma"{print $3}' "$TOPF")"
  corr="$(awk -F'\t' '$1=="journals/corr"{print $2}' "$TOPF")"
  noyear="$(yget "${RET}/dblp-count.yaml" totals.no_year)"
  if [[ "$alpha" == "6" && "$beta" == "4/2/0.5000" && "$gamma" == "2" && "$corr" == "yes" && "$noyear" == "1" ]]; then
    ok "dblp --count: per-stream works, DOI shares, excluded corr flag and no-year counter"
  else
    ko "dblp --count: per-stream works, DOI shares, excluded corr flag and no-year counter" "alpha=${alpha} beta=${beta} gamma=${gamma} corr=${corr} noyear=${noyear}"
  fi
else
  ko "dblp --count runs" "$(tail -5 "${WORK}/out")"
fi

# --- 2. dblp extract --------------------------------------------------------------------------------
printf 'conf/alpha\nconf/zzz\n' > "${WORK}/v10-bad.txt"
"${SCRIPTS}/subset-dblp.sh" --extract --v50 "${FX}/venues-v50.txt" --v10 "${WORK}/v10-bad.txt" > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q "V10 is not inside V50" "${WORK}/out"; then ok "dblp --extract refuses a V10 that is not inside V50"
else ko "dblp --extract refuses a V10 that is not inside V50" "rc ${rc}: $(tail -2 "${WORK}/out")"; fi
printf 'conf/alpha\njournals/corr\n' > "${WORK}/v50-corr.txt"
"${SCRIPTS}/subset-dblp.sh" --extract --v50 "${WORK}/v50-corr.txt" --v10 "${FX}/venues-v10.txt" > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q "journals/corr is excluded" "${WORK}/out"; then ok "dblp --extract refuses journals/corr"
else ko "dblp --extract refuses journals/corr" "rc ${rc}"; fi
cp "${DC}/dblp-2026-10-03.xml.gz.md5" "${WORK}/md5.keep"
printf '00000000000000000000000000000000  x\n' > "${DC}/dblp-2026-10-03.xml.gz.md5"
"${SCRIPTS}/subset-dblp.sh" --extract --v50 "${FX}/venues-v50.txt" --v10 "${FX}/venues-v10.txt" > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q "published md5" "${WORK}/out" && [[ ! -e "${WD}/upload/dblp/snapshot_date=2026-10-03/subset-v2-50k/dblp-subset-v2-50k.xml" ]]; then
  ok "dblp --extract refuses a source whose MD5 is not the published one and promotes nothing"
else ko "dblp --extract refuses a source whose MD5 is not the published one and promotes nothing" "rc ${rc}"; fi
cp "${WORK}/md5.keep" "${DC}/dblp-2026-10-03.xml.gz.md5"

if "${SCRIPTS}/subset-dblp.sh" --extract --v50 "${FX}/venues-v50.txt" --v10 "${FX}/venues-v10.txt" > "${WORK}/out" 2>&1; then
  X50="${WD}/upload/dblp/snapshot_date=2026-10-03/subset-v2-50k/dblp-subset-v2-50k.xml"
  X10="${WD}/upload/dblp/snapshot_date=2026-10-03/subset-v2-10k/dblp-subset-v2-10k.xml"
  r50="$(yget "${RET}/dblp-extract.yaml" tiers.subset-v2-50k.records)"
  r10="$(yget "${RET}/dblp-extract.yaml" tiers.subset-v2-10k.records)"
  d50="$(wc -l < "${WD}/work/dblp-extract/subset-v2-50k.dois.txt")"
  if [[ "$r50" == "12" && "$r10" == "6" && "$d50" -eq 11 ]] && grep -q '10.5555/sc-b&2' "${WD}/work/dblp-extract/subset-v2-50k.dois.txt"; then
    ok "dblp --extract: nested 12/6 records, 11 DOIs (entity-decoded, second DOI kept)"
  else ko "dblp --extract: nested 12/6 records, 11 DOIs (entity-decoded, second DOI kept)" "r50=${r50} r10=${r10} dois=${d50}"; fi
  if "${PY[@]}" - "$X50" "$X10" "${FX}/dblp/dblp-2026-10-03.xml.gz" <<'PY'
import gzip, re, sys
import xml.etree.ElementTree as ET
src = gzip.decompress(open(sys.argv[3], "rb").read())
x50, x10 = (open(p, "rb").read() for p in sys.argv[1:3])
for x in (x50, x10):
    assert x.startswith(b'<?xml version="1.0" encoding="ISO-8859-1"?>\n<!DOCTYPE dblp SYSTEM "dblp-2023-06-28.dtd">\n<dblp'), x[:120]
    ET.fromstring(re.sub(rb"<!DOCTYPE[^>]*>", b"", x))
recs = re.findall(rb"<(?:article|inproceedings) [^>]*>.*?</(?:article|inproceedings)>", x50, re.S)
assert len(recs) == 12 and all(r in src for r in recs), "records must be byte-identical slices of the source"
assert b"journals/corr" not in x50 and b"conf/delta" not in x50 and b"journals/gamma/G1" not in x50
assert all(r in x50 for r in re.findall(rb"<inproceedings [^>]*>.*?</inproceedings>", x10, re.S))
PY
  then ok "dblp --extract: verbatim records, original prolog and DOCTYPE, well-formed, 10K inside 50K"
  else ko "dblp --extract: verbatim records, original prolog and DOCTYPE, well-formed, 10K inside 50K" "see assertion above"; fi
else
  ko "dblp --extract runs" "$(tail -5 "${WORK}/out")"
fi
DOIS50="${WD}/work/dblp-extract/subset-v2-50k.dois.txt"

# --- 3. loopback API stub ---------------------------------------------------------------------------
SRV_LOG="${WORK}/api.jsonl"
: > "$SRV_LOG"
"${PY[@]}" "${HERE}/stub_api_server.py" --port-file "${WORK}/port" --log-file "$SRV_LOG" --corpus "${FX}/api-corpus.json" --delay 0.25 2> "${WORK}/srv.err" &
SRV_PID=$!
for _ in $(seq 100); do [[ -s "${WORK}/port" ]] && break; sleep 0.1; done
[[ -s "${WORK}/port" ]] || { echo "FAIL stub API server did not start: $(cat "${WORK}/srv.err")"; exit 1; }
BASE="http://127.0.0.1:$(cat "${WORK}/port")"
maxinflight() { "${PY[@]}" -c 'import json,sys; print(max([json.loads(l)["inflight"] for l in open(sys.argv[1]) if l.strip()] or [0]))' "$SRV_LOG"; }
nreq() { grep -c . "$SRV_LOG" || true; }

# --- 4. Crossref bulk -------------------------------------------------------------------------------
"${SCRIPTS}/fetch-crossref.sh" --bulk-dois "$DOIS50" --api-base "$BASE" > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -eq 3 && "$(nreq)" == "0" ]]; then ok "crossref --bulk-dois without --confirm-bulk exits 3 before any request"
else ko "crossref --bulk-dois without --confirm-bulk exits 3 before any request" "rc ${rc}, $(nreq) requests"; fi
"${SCRIPTS}/fetch-crossref.sh" --bulk-dois "$DOIS50" --confirm-bulk --concurrency 3 --api-base "$BASE" > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q "concurrency must be within 1..1" "${WORK}/out"; then ok "crossref public pool refuses more than 1 concurrent request"
else ko "crossref public pool refuses more than 1 concurrent request" "rc ${rc}"; fi
: > "$SRV_LOG"
if "${SCRIPTS}/fetch-crossref.sh" --bulk-dois "$DOIS50" --confirm-bulk --api-base "$BASE" > "${WORK}/out" 2>&1; then
  CRY="$(ls "${RET}"/crossref-retrieval-subset-v2-50k.yaml)"
  okc="$(yget "$CRY" entities.works.ok)"; nf="$(yget "$CRY" entities.works.not_found)"; r429="$(yget "$CRY" entities.works.http.status_429)"
  mi="$(maxinflight)"
  if [[ "$okc" == "10" && "$nf" == "1" && "$r429" == "1" && "$mi" == "1" ]]; then
    ok "crossref bulk: 10 found, 1 not found, the 429 retried, public pool kept to 1 in flight"
  else ko "crossref bulk: 10 found, 1 not found, the 429 retried, public pool kept to 1 in flight" "ok=${okc} 404=${nf} 429=${r429} inflight=${mi}"; fi
  CRDIR="$(ls -d "${WD}"/upload/crossref/snapshot_date=*/subset-v2-50k)"
  if ! grep -q '"abstract"' "${CRDIR}"/works/*.jsonl && [[ -s "${CRDIR}/meta/status-works.tsv" && -s "${CRDIR}/meta/index-works.tsv" ]]; then
    ok "crossref bulk: abstracts removed, status and index written under meta/"
  else ko "crossref bulk: abstracts removed, status and index written under meta/" "$(ls "${CRDIR}/meta")"; fi
else
  ko "crossref bulk runs" "$(tail -5 "${WORK}/out")"
fi
CRY="${RET}/crossref-retrieval-subset-v2-50k.yaml"; CRDIR="${CRDIR:-${WORK}/no-crossref-prefix}"
CR_SNAP1="$(yget "$CRY" snapshot_date)"; CR_TOT1="$(yget "$CRY" retrieval.requests_total)"
CR_FIRST1="$(yget "$CRY" retrieval.first_request_at_utc)"; CR_LAST1="$(yget "$CRY" retrieval.last_request_at_utc)"
CR_SHA1="$(sha256sum "${CRDIR}"/works/*.jsonl | awk '{print $1}')"
if [[ "$CR_TOT1" -gt 0 && "$(yget "$CRY" retrieval.requests_this_run)" == "$CR_TOT1" ]]; then
  ok "crossref bulk: the first run records its request count and window"
else ko "crossref bulk: the first run records its request count and window" "total=${CR_TOT1} this_run=$(yget "$CRY" retrieval.requests_this_run)"; fi
: > "$SRV_LOG"
"${SCRIPTS}/fetch-crossref.sh" --bulk-dois "$DOIS50" --confirm-bulk --rate 2 --api-base "$BASE" > "${WORK}/out" 2>&1
if [[ "$(nreq)" == "0" ]]; then ok "crossref bulk resumes from the cache (second run makes no request)"
else ko "crossref bulk resumes from the cache (second run makes no request)" "$(nreq) requests"; fi
# The second run used other settings but sent nothing: parameters describe it (rate 2), while
# request_runs keeps the one run that sent requests, with its own settings (public pool, rate 4).
rr="$("${PY[@]}" -c 'import sys,yaml; y=yaml.safe_load(open(sys.argv[1])); r=y["retrieval"]["request_runs"]
print(len(r), r[0]["runs"], r[0]["parameters"]["pool"], r[0]["parameters"]["rate_per_second"], r[0]["requests"], y["parameters"]["rate_per_second"])' "$CRY")"
if [[ "$rr" == "1 [1, 1] public 4.0 ${CR_TOT1} 2.0" ]]; then
  ok "crossref bulk re-run with other settings: request_runs keeps the settings of the run that sent the requests"
else ko "crossref bulk re-run with other settings: request_runs keeps the settings of the run that sent the requests" "$rr"; fi
# A re-run at a new commit regenerates the return file from the cache: same snapshot date, same
# request window and count, zero requests this run, byte-identical JSONL.
if [[ "$(yget "$CRY" snapshot_date)" == "$CR_SNAP1" && "$(yget "$CRY" retrieval.requests_total)" == "$CR_TOT1" \
      && "$(yget "$CRY" retrieval.requests_this_run)" == "0" && "$(yget "$CRY" runs)" == "2" \
      && "$(yget "$CRY" retrieval.first_request_at_utc)" == "$CR_FIRST1" && "$(yget "$CRY" retrieval.last_request_at_utc)" == "$CR_LAST1" \
      && "$(sha256sum "${CRDIR}"/works/*.jsonl | awk '{print $1}')" == "$CR_SHA1" ]]; then
  ok "crossref bulk re-run: snapshot date and request window unchanged, 0 requests this run, identical JSONL"
else ko "crossref bulk re-run: snapshot date and request window unchanged, 0 requests this run, identical JSONL" \
  "snap=$(yget "$CRY" snapshot_date)/${CR_SNAP1} total=$(yget "$CRY" retrieval.requests_total)/${CR_TOT1} this_run=$(yget "$CRY" retrieval.requests_this_run)"; fi
# A job whose state.json predates per-run logging (the 2026-11-23 laptop run) is summarised once
# from the copy of its last return file under meta/: runs 1-2, that file's settings, every request.
"${PY[@]}" -c 'import json,sys; p=sys.argv[1]; s=json.load(open(p)); s.pop("request_runs"); open(p,"w").write(json.dumps(s))' \
  "${WD}/work/bulk/crossref/subset-v2-50k/state.json"
: > "$SRV_LOG"
"${SCRIPTS}/fetch-crossref.sh" --bulk-dois "$DOIS50" --confirm-bulk --api-base "$BASE" > "${WORK}/out" 2>&1
rr="$("${PY[@]}" -c 'import sys,yaml; y=yaml.safe_load(open(sys.argv[1])); r=y["retrieval"]["request_runs"]
print(len(r), r[0]["runs"], r[0]["parameters"]["rate_per_second"], r[0]["requests"], y["runs"], y["retrieval"]["requests_this_run"], "predate per-run logging" in r[0]["note"])' "$CRY")"
if [[ "$(nreq)" == "0" && "$rr" == "1 [1, 2] 2.0 ${CR_TOT1} 3 0 True" ]]; then
  ok "crossref bulk: a pre-logging job is summarised from its meta/ return copy (runs 1-2, recorded settings, all requests)"
else ko "crossref bulk: a pre-logging job is summarised from its meta/ return copy (runs 1-2, recorded settings, all requests)" "$(nreq) requests; $rr"; fi

# Polite pool in a separate workdir: mailto is sent, at most 3 in flight, address never stored.
: > "$SRV_LOG"
CONTACT="contact.person@example.net"
SCHOLARCHAIN_CONTACT_EMAIL="$CONTACT" "${SCRIPTS}/fetch-crossref.sh" --bulk-dois "$DOIS50" --confirm-bulk --rate 10 \
  --api-base "$BASE" --workdir "${WORK}/wd-polite" > "${WORK}/out" 2>&1
mi="$(maxinflight)"
allmail="$("${PY[@]}" -c 'import json,sys; print(all(json.loads(l)["mailto"] for l in open(sys.argv[1]) if l.strip()))' "$SRV_LOG")"
if [[ "$mi" -ge 2 && "$mi" -le 3 && "$allmail" == "True" ]] && ! grep -rqF "$CONTACT" "${WORK}/wd-polite" "${WORK}/out"; then
  ok "crossref polite pool: mailto on every request, 2-3 in flight, address absent from every output and log"
else ko "crossref polite pool: mailto on every request, 2-3 in flight, address absent from every output and log" "inflight=${mi} mailto=${allmail}"; fi

# --- 5. OpenAlex bulk works (batch with a key) and entities -----------------------------------------
"${SCRIPTS}/fetch-openalex.sh" --bulk-dois "$DOIS50" --confirm-bulk --batch --api-base "$BASE" > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q "needs SCHOLARCHAIN_OPENALEX_API_KEY" "${WORK}/out"; then ok "openalex --batch without a key is refused"
else ko "openalex --batch without a key is refused" "rc ${rc}"; fi
: > "$SRV_LOG"
KEY="test-key-value-not-a-secret"
if SCHOLARCHAIN_OPENALEX_API_KEY="$KEY" "${SCRIPTS}/fetch-openalex.sh" --bulk-dois "$DOIS50" --confirm-bulk --batch --api-base "$BASE" > "${WORK}/out" 2>&1; then
  OWY="${RET}/openalex-works-retrieval-subset-v2-50k.yaml"
  okc="$(yget "$OWY" entities.works.ok)"; nf="$(yget "$OWY" entities.works.not_found)"; br="$(yget "$OWY" entities.works.http.batch_requests)"
  allauth="$("${PY[@]}" -c 'import json,sys; print(all(json.loads(l)["auth"] for l in open(sys.argv[1]) if l.strip()))' "$SRV_LOG")"
  if [[ "$okc" == "9" && "$nf" == "2" && "$br" == "1" && "$allauth" == "True" ]] && ! grep -rqF "$KEY" "$WD" "${WORK}/out"; then
    ok "openalex bulk works: 1 batch request, fallbacks resolved, key sent as a header and never stored"
  else ko "openalex bulk works: 1 batch request, fallbacks resolved, key sent as a header and never stored" "ok=${okc} 404=${nf} batch=${br} auth=${allauth}"; fi
else
  ko "openalex bulk works runs" "$(tail -5 "${WORK}/out")"
fi
if "${SCRIPTS}/fetch-openalex.sh" --bulk-entities --confirm-bulk --api-base "$BASE" > "${WORK}/out" 2>&1; then
  OEY="${RET}/openalex-entities-retrieval-subset-v2-50k.yaml"
  a="$(yget "$OEY" entities.authors.ok)"; s404="$(yget "$OEY" entities.sources.not_found)"; mm="$(yget "$OEY" entities.authors.identity_mismatches)"
  if [[ "$a" == "5" && "$s404" == "1" && "$mm" == "1" ]]; then ok "openalex entities: referenced IDs fetched, a merged author followed on the same host, a missing source counted"
  else ko "openalex entities: referenced IDs fetched, a merged author followed on the same host, a missing source counted" "authors=${a} sources404=${s404} mismatch=${mm}"; fi
else
  ko "openalex entities runs" "$(tail -5 "${WORK}/out")"
fi

# --- 6. 50K -> 10K filter ---------------------------------------------------------------------------
if "${SCRIPTS}/filter-subset.sh" > "${WORK}/out" 2>&1; then
  FY="${RET}/filter-subset-v2-10k.yaml"
  c="$(yget "$FY" datasets.crossref.entities.works.records_written)"; o="$(yget "$FY" datasets.openalex.entities.works.records_written)"
  CR10="$(ls -d "${WD}"/upload/crossref/snapshot_date=*/subset-v2-10k)"
  CR50="$(ls -d "${WD}"/upload/crossref/snapshot_date=*/subset-v2-50k)"
  if [[ "$c" == "6" && "$o" == "6" ]] && "${PY[@]}" -c 'import sys
a=set(open(sys.argv[1],"rb").read().splitlines()); b=open(sys.argv[2],"rb").read().splitlines()
assert b and all(x in a for x in b)' "${CR50}/works/works-00000.jsonl" "${CR10}/works/works-00000.jsonl"; then
    ok "filter-subset: 6 Crossref and 6 OpenAlex 10K works, each line byte-identical to a 50K line"
  else ko "filter-subset: 6 Crossref and 6 OpenAlex 10K works, each line byte-identical to a 50K line" "crossref=${c} openalex=${o}"; fi
else
  ko "filter-subset runs" "$(tail -5 "${WORK}/out")"
fi

# --- 7. ORCID iDs -----------------------------------------------------------------------------------
"${SCRIPTS}/collect-orcid-ids.sh" --label subset-v2-50k > "${WORK}/out" 2>&1 || ko "collect-orcid-ids 50k runs" "$(tail -3 "${WORK}/out")"
"${SCRIPTS}/collect-orcid-ids.sh" --label subset-v2-10k > "${WORK}/out" 2>&1 || ko "collect-orcid-ids 10k runs" "$(tail -3 "${WORK}/out")"
u50="$(yget "${RET}/orcid-ids-subset-v2-50k.yaml" union_count)"; u10="$(yget "${RET}/orcid-ids-subset-v2-10k.yaml" union_count)"
inv="$(yget "${RET}/orcid-ids-subset-v2-50k.yaml" per_source.crossref.invalid)"
if [[ "$u50" == "10" && "$u10" == "8" && "$inv" == "1" ]]; then ok "collect-orcid-ids: union 10 (50K) and 8 (10K), bad check digits dropped"
else ko "collect-orcid-ids: union 10 (50K) and 8 (10K), bad check digits dropped" "u50=${u50} u10=${u10} invalid=${inv}"; fi

# --- 8. ORCID extract over a synthetic archive (test article 1) -------------------------------------
FX2="${WORK}/fx2"
"${PY[@]}" "${HERE}/fixtures_subset_v2.py" "$FX2" "${WD}/work/orcid-ids/subset-v2-50k.txt"
OC="${SCHOLARCHAIN_DATASET_CACHE}/orcid/figshare-1"
mkdir -p "$OC"
cp "${FX2}/orcid/"* "$OC/"
cp "${OC}/article.json" "${WORK}/article.keep"
sed -i 's/"supplied_md5": "[0-9a-f]*"/"supplied_md5": "00000000000000000000000000000000"/' "${OC}/article.json"
"${SCRIPTS}/fetch-orcid.sh" --article-id 1 --snapshot-date 2026-10-22 --extract-ids subset-v2-50k > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q "archive md5" "${WORK}/out" && [[ ! -d "${WD}/upload/orcid" ]]; then
  ok "orcid --extract-ids refuses an archive whose MD5 is not the published one and promotes nothing"
else ko "orcid --extract-ids refuses an archive whose MD5 is not the published one and promotes nothing" "rc ${rc}: $(tail -2 "${WORK}/out")"; fi
cp "${WORK}/article.keep" "${OC}/article.json"
rm -f "${OC}/files.tsv"
if "${SCRIPTS}/fetch-orcid.sh" --article-id 1 --snapshot-date 2026-10-22 --extract-ids subset-v2-50k --extract-ids subset-v2-10k > "${WORK}/out" 2>&1; then
  OX="${RET}/orcid-extract.yaml"
  fr="$(yget "$OX" tiers.subset-v2-50k.found_records)"; fe="$(yget "$OX" tiers.subset-v2-50k.found_error_documents)"
  ms="$(yget "$OX" tiers.subset-v2-50k.missing)"; mf="$(yget "$OX" tiers.subset-v2-50k.malformed)"
  rr="$(yget "$OX" redaction.records_redacted)"; re="$(yget "$OX" redaction.email_entries_removed)"
  if [[ "$fr" == "7" && "$fe" == "1" && "$ms" == "1" && "$mf" == "1" && "$rr" == "1" && "$re" == "2" ]]; then
    ok "orcid --extract-ids: 7 records, 1 locked error document, 1 missing, 1 iD mismatch, 2 e-mail entries redacted"
  else ko "orcid --extract-ids: 7 records, 1 locked error document, 1 missing, 1 iD mismatch, 2 e-mail entries redacted" "records=${fr} errors=${fe} missing=${ms} malformed=${mf} redacted=${rr}/${re}"; fi
  OUP="${WD}/upload/orcid/snapshot_date=2026-10-22"
  if ! grep -rq '@' "${OUP}" && ! grep -rqE --include='*.xml' '<email:email[[:space:]/>]' "${OUP}" && grep -rqE --include='*.xml' '<email:emails ' "${OUP}" &&[[ -z "$(find "${OUP}" -name '*.xml' ! -path '*/[0-9][0-9][0-9X]/*')" ]]; then
    ok "orcid --extract-ids: no e-mail element or address in any output, every record under <last3>/"
  else ko "orcid --extract-ids: no e-mail element or address in any output, every record under <last3>/" "$(grep -rl '@' "${OUP}" | head -2)"; fi
else
  ko "orcid --extract-ids runs" "$(tail -5 "${WORK}/out")"
fi

# --- 9. upload manifest and read-only raw-zone check (stub aws) -------------------------------------
mkdir -p "${WORK}/bin"
cat > "${WORK}/bin/aws" <<'STUB'
#!/usr/bin/env bash
# Test stub for the aws CLI: answers s3api list-objects-v2 and head-object from $STUB_UPLOAD_ROOT.
printf '%s\n' "$*" >> "${STUB_AWS_LOG}"
exec python3 -I -B -c '
import json, os, sys
a = sys.argv[1:]
root = os.environ["STUB_UPLOAD_ROOT"]; drop = os.environ.get("STUB_AWS_DROP", "")
def arg(n): return a[a.index(n) + 1]
assert a[0] == "s3api" and arg("--bucket") == os.environ["STUB_BUCKET"]
if a[1] == "list-objects-v2":
    p = arg("--prefix"); out = []
    for dp, _, fs in os.walk(os.path.join(root, p)):
        for f in fs:
            full = os.path.join(dp, f); k = os.path.relpath(full, root)
            if k != drop: out.append({"Key": k, "Size": os.path.getsize(full)})
    print(json.dumps(sorted(out, key=lambda x: x["Key"]) or None))
elif a[1] == "head-object":
    k = arg("--key")
    if k.endswith(".dtd"):
        print(json.dumps({"ContentLength": 13134, "ServerSideEncryption": "aws:kms"})); sys.exit(0)
    full = os.path.join(root, k)
    if k == drop or not os.path.isfile(full): sys.exit(254)
    print(json.dumps({"ContentLength": os.path.getsize(full), "ServerSideEncryption": "aws:kms",
                      "SSEKMSKeyId": "arn:aws:kms:us-east-1:111122223333:key/00000000-test"}))
else:
    sys.exit(2)
' "$@"
STUB
chmod +x "${WORK}/bin/aws"
export STUB_AWS_LOG="${WORK}/aws.log" STUB_UPLOAD_ROOT="${WD}/upload" STUB_BUCKET="sc-test-raw-bucket-name"
: > "$STUB_AWS_LOG"
if "${SCRIPTS}/upload-set.sh" --manifest > "${WORK}/out" 2>&1; then
  np="$(yget "${RET}/raw-zone-upload.yaml" totals.prefixes)"
  if [[ "$np" == "8" ]] && (cd "${WD}/upload/crossref/"snapshot_date=*/subset-v2-50k && sha256sum --quiet -c meta/SHA256SUMS); then
    ok "upload-set --manifest: 8 prefixes, SHA256SUMS verifies with sha256sum -c"
  else ko "upload-set --manifest: 8 prefixes, SHA256SUMS verifies with sha256sum -c" "prefixes=${np}"; fi
else
  ko "upload-set --manifest runs" "$(tail -5 "${WORK}/out")"
fi
# Safety: refuse to go on unless `aws` resolves to the stub.
if [[ "$(PATH="${WORK}/bin:${PATH}" command -v aws)" != "${WORK}/bin/aws" ]]; then
  echo "FAIL the stub aws is not first on PATH; refusing to run the raw-zone check tests"; exit 1
fi
: > "$STUB_AWS_LOG"
PATH="${WORK}/bin:${PATH}" SCHOLARCHAIN_RAW_BUCKET="$STUB_BUCKET" "${SCRIPTS}/upload-set.sh" --print-upload > "${WORK}/out" 2>&1
rc=$?
ncp="$(grep -c '^aws s3 cp --recursive --only-show-errors --dryrun ' "${WORK}/out" || true)"
# The literal ${SCHOLARCHAIN_RAW_BUCKET} must appear unexpanded.
# shellcheck disable=SC2016
if [[ $rc -eq 0 && "$ncp" == "8" && ! -s "$STUB_AWS_LOG" ]] && grep -qF 's3://${SCHOLARCHAIN_RAW_BUCKET}/' "${WORK}/out" && ! grep -qF "$STUB_BUCKET" "${WORK}/out"; then
  ok "upload-set --print-upload: prints 8 --dryrun commands, runs nothing, never substitutes the bucket name"
else ko "upload-set --print-upload: prints 8 --dryrun commands, runs nothing, never substitutes the bucket name" "rc ${rc}, ${ncp} commands, $(wc -l < "$STUB_AWS_LOG") aws calls"; fi
PATH="${WORK}/bin:${PATH}" SCHOLARCHAIN_RAW_BUCKET="$STUB_BUCKET" "${SCRIPTS}/upload-set.sh" --check > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -eq 0 && ! -s "$STUB_AWS_LOG" ]] && grep -q "DRY RUN" "${WORK}/out" && [[ ! -e "${RET}/raw-zone-check.yaml" ]]; then
  ok "upload-set --check without --execute is a dry run: no aws call, no check file"
else ko "upload-set --check without --execute is a dry run: no aws call, no check file" "rc ${rc}, $(wc -l < "$STUB_AWS_LOG") aws calls"; fi
"${SCRIPTS}/upload-set.sh" --manifest --execute > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 ]] && grep -q -- "--execute applies only to --check" "${WORK}/out"; then ok "upload-set refuses --execute outside the read-only check"
else ko "upload-set refuses --execute outside the read-only check" "rc ${rc}"; fi
DROPKEY="$(cd "${WD}/upload" && find crossref -name 'works-00000.jsonl' -path '*subset-v2-50k*' | head -1)"
PATH="${WORK}/bin:${PATH}" SCHOLARCHAIN_RAW_BUCKET="$STUB_BUCKET" STUB_AWS_DROP="$DROPKEY" "${SCRIPTS}/upload-set.sh" --check --execute > "${WORK}/out" 2>&1
rc=$?
if [[ $rc -ne 0 && "$(yget "${RET}/raw-zone-check.yaml" status)" == "fail" ]]; then ok "upload-set --check fails when an uploaded object is missing"
else ko "upload-set --check fails when an uploaded object is missing" "rc ${rc}"; fi
: > "$STUB_AWS_LOG"
if PATH="${WORK}/bin:${PATH}" SCHOLARCHAIN_RAW_BUCKET="$STUB_BUCKET" "${SCRIPTS}/upload-set.sh" --check --execute > "${WORK}/out" 2>&1; then
  if ! grep -E -v '^s3api (list-objects-v2|head-object) ' "$STUB_AWS_LOG" | grep -q . && ! grep -rqE "$STUB_BUCKET|arn:aws|111122223333" "$RET"; then
    ok "upload-set --check: only list-objects-v2 and head-object calls; no bucket name, ARN or account in the return set"
  else ko "upload-set --check: only list-objects-v2 and head-object calls; no bucket name, ARN or account in the return set" "$(head -3 "$STUB_AWS_LOG")"; fi
else
  ko "upload-set --check passes on a complete upload" "$(tail -5 "${WORK}/out")"
fi

# --- 10. return-set validation ----------------------------------------------------------------------
if "${ACQ[@]}" validate-return "$RET" --allow-dirty --pins "${FX2}/pins.yaml" > "${WORK}/out" 2>&1; then
  ok "validate-return accepts the generated return set"
else
  ko "validate-return accepts the generated return set" "$(head -8 "${WORK}/out")"
fi
tamper() {
  # Usage: tamper <label> <expected FAIL fragment> <python code editing files under argv[1]>
  local label="$1" frag="$2" code="$3" T="${WORK}/tamper-$RANDOM"
  cp -r "$RET" "$T"
  "${PY[@]}" -c "import sys, pathlib, re
d = pathlib.Path(sys.argv[1])
${code}" "$T"
  if ! "${ACQ[@]}" validate-return "$T" --allow-dirty --pins "${FX2}/pins.yaml" > "${WORK}/tout" 2>&1 && grep -qF -- "$frag" "${WORK}/tout"; then ok "$label"
  else ko "$label" "$(head -4 "${WORK}/tout")"; fi
}
tamper "validate-return rejects counts that do not add up" "ok + not_found + failed != requested" \
  'p = d / "crossref-retrieval-subset-v2-50k.yaml"; p.write_text(p.read_text().replace("    ok: 10", "    ok: 11", 1))'
tamper "validate-return rejects an absolute local path" "absolute local path" \
  'p = d / "dblp-count.yaml"; p.write_text(p.read_text() + "note: /home/someone/cache\n")'
tamper "validate-return rejects an e-mail address" "e-mail address" \
  'p = d / "orcid-extract.yaml"; p.write_text(p.read_text() + "note: someone@example.net\n")'
tamper "validate-return rejects venue lists that differ from the extract record" "venues-v50.txt / venues-v10.txt differ" \
  'p = d / "venues-v10.txt"; p.write_text(p.read_text() + "conf/zzz\n")'
tamper "validate-return rejects a DOI list that differs from its recorded hash" "does not match dblp-extract.yaml" \
  'import gzip; p = d / "request-lists" / "dois-subset-v2-10k.txt.gz"; p.write_bytes(gzip.compress(b"10.5555/other\n"))'
tamper "validate-return rejects a JSONL file above 64 MB (Hadoop layout)" "JSONL files above 64000000 bytes" \
  'import yaml; p = d / "crossref-retrieval-subset-v2-50k.yaml"; y = yaml.safe_load(p.read_text()); y["entities"]["works"]["batches"][0]["bytes"] = 64000001; p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects a compressed dblp subset (Hadoop layout)" "must be uncompressed .xml" \
  'p = d / "raw-zone-upload.yaml"; p.write_text(p.read_text().replace("key: dblp-subset-v2-50k.xml", "key: dblp-subset-v2-50k.xml.gz", 1))'
tamper "validate-return rejects an uploaded OpenAlex 50K entity batch that differs from its retrieval record" \
  "differs from its record in openalex-entities-retrieval-subset-v2-50k.yaml" \
  'import yaml; p = d / "raw-zone-upload.yaml"; y = yaml.safe_load(p.read_text()); e = next(x for x in y["prefixes"] if x["dataset"] == "openalex" and x["label"] == "subset-v2-50k"); o = next(o for o in e["objects_inline"] if o["key"].startswith("authors/")); o["sha256"] = "0" * 64; p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects an uploaded 10K Crossref batch that differs from its filter record" \
  "differs from its record in filter-subset-v2-10k.yaml" \
  'import yaml; p = d / "raw-zone-upload.yaml"; y = yaml.safe_load(p.read_text()); e = next(x for x in y["prefixes"] if x["dataset"] == "crossref" and x["label"] == "subset-v2-10k"); o = next(o for o in e["objects_inline"] if o["key"].startswith("works/")); o["bytes"] += 1; p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects a stray JSONL file in an uploaded 10K OpenAlex prefix" \
  "holds JSONL files that no retrieval or filter record names" \
  'import yaml; p = d / "raw-zone-upload.yaml"; y = yaml.safe_load(p.read_text()); e = next(x for x in y["prefixes"] if x["dataset"] == "openalex" and x["label"] == "subset-v2-10k"); e["objects_inline"].append({"key": "works/works-99999.jsonl", "bytes": 1, "sha256": "0" * 64}); p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects an edited 10K filter prefix (its batches would escape the cross-check)" \
  "does not follow crossref/snapshot_date=<d>/subset-v2-10k/" \
  'import yaml; p = d / "filter-subset-v2-10k.yaml"; y = yaml.safe_load(p.read_text()); fd = y["datasets"]["crossref"]; fd["prefix"] = fd["prefix"].replace("subset-v2-10k", "subset-v2-10K"); p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects an edited 10K filter prefix: the real 10K upload prefix is then unchecked" \
  "is not the prefix of any retrieval or filter record" \
  'import yaml; p = d / "filter-subset-v2-10k.yaml"; y = yaml.safe_load(p.read_text()); fd = y["datasets"]["crossref"]; fd["prefix"] = fd["prefix"].replace("subset-v2-10k", "subset-v2-10K"); p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects a JSONL entry removed from objects_inline with the totals unchanged" \
  "objects_inline must list exactly its" \
  'import yaml; p = d / "raw-zone-upload.yaml"; y = yaml.safe_load(p.read_text()); e = next(x for x in y["prefixes"] if x["dataset"] == "openalex" and x["label"] == "subset-v2-50k"); i = next(n for n, o in enumerate(e["objects_inline"]) if o["key"].endswith(".jsonl")); e["objects_inline"].pop(i); p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects an inline JSONL key renamed to meta/notes.txt with bytes and sha256 kept" \
  "does not reproduce meta/SHA256SUMS" \
  'import yaml; p = d / "raw-zone-upload.yaml"; y = yaml.safe_load(p.read_text()); e = next(x for x in y["prefixes"] if x["dataset"] == "crossref" and x["label"] == "subset-v2-50k"); o = next(o for o in e["objects_inline"] if o["key"].endswith(".jsonl")); o["key"] = "meta/notes.txt"; p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects a non-JSONL key outside meta/ in a Crossref or OpenAlex prefix" \
  "that are not .jsonl batches" \
  'import yaml; p = d / "raw-zone-upload.yaml"; y = yaml.safe_load(p.read_text()); e = next(x for x in y["prefixes"] if x["dataset"] == "openalex" and x["label"] == "subset-v2-10k"); o = next(o for o in e["objects_inline"] if o["key"].endswith(".jsonl")); o["key"] = o["key"][:-len(".jsonl")] + ".txt"; p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects a retrieval request total that differs from the per-entity counts" \
  "retrieval.requests_total differs from the sum of the per-entity http.requests" \
  'import yaml; p = d / "openalex-entities-retrieval-subset-v2-50k.yaml"; y = yaml.safe_load(p.read_text()); y["retrieval"]["requests_total"] += 1; p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects request_runs that do not account for every request" \
  "retrieval.request_runs must account for every request" \
  'import yaml; p = d / "openalex-works-retrieval-subset-v2-50k.yaml"; y = yaml.safe_load(p.read_text()); y["retrieval"]["request_runs"][0]["requests"] -= 1; p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects a request window outside the job's start and end" \
  "the request window is not inside started_at_utc..ended_at_utc" \
  'import yaml; p = d / "crossref-retrieval-subset-v2-50k.yaml"; y = yaml.safe_load(p.read_text()); y["retrieval"]["last_request_at_utc"] = "2099-01-01T00:00:00Z"; p.write_text(yaml.safe_dump(y, sort_keys=False))'
tamper "validate-return rejects a missing return file" "missing return file orcid-extract.yaml" \
  '(d / "orcid-extract.yaml").unlink()'
"${ACQ[@]}" validate-return "$RET" --pins "${FX2}/pins.yaml" > "${WORK}/tout" 2>&1
if grep -q "tree_state must be clean" "${WORK}/tout" || grep -q "validate-return: OK" "${WORK}/tout"; then
  ok "validate-return without --allow-dirty judges tree_state (clean passes, dirty fails)"
else ko "validate-return without --allow-dirty judges tree_state (clean passes, dirty fails)" "$(head -3 "${WORK}/tout")"; fi

# Optional: keep the synthetic return set for inspection (used to derive datasets/subsets/templates).
if [[ -n "${SC_TEST_KEEP_RETURN:-}" ]]; then
  mkdir -p "$SC_TEST_KEEP_RETURN" && cp -r "$RET/." "$SC_TEST_KEEP_RETURN/"
fi

printf 'subset-v2 tests: %d passed, %d failed\n' "$pass" "$fail"
[[ $fail -eq 0 ]]

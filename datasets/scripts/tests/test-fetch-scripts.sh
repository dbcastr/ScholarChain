#!/usr/bin/env bash
# Offline behavior tests for the fetch scripts. Owner: dataset-engineer.
#
# Runs the real fetch-*.sh scripts with a stub `curl` first on PATH. The stub records every URL and
# serves canned bytes, so no network is used. Checks:
#   1. fetch-opencitations.sh, fetch-crossref.sh, fetch-openalex.sh percent-encode DOIs with
#      reserved characters (SICI '<>;:()', '#', '?', '%') in API URLs (review finding 8).
#   1b. the same three scripts name cache entries injectively from the normalized DOI: 10.1002/a:b
#      and 10.1002/a/b get separate entries, and case or prefix variants share one entry.
#   2. fetch-dblp.sh --sample accepts a release whose DOCTYPE names the pinned DTD, and refuses
#      one whose DOCTYPE names another DTD, a DTD whose MD5 differs from the published one, and a
#      DTD whose SHA-256 differs from the pin (review finding 1).
# Exit status 0 only if every case passes.

set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPTS="$(cd "${HERE}/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "${WORK}/bin" "${WORK}/srv"

cat > "${WORK}/bin/curl" <<'STUB'
#!/usr/bin/env bash
# Test stub for curl. Serves files from $STUB_SRV keyed by URL basename; records URLs.
out=""; url=""; head=0; range=""; cfg=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --output) out="$2"; shift ;;
    --config) [[ "$2" == "-" ]] && cfg=1; shift ;;
    --range) range="$2"; shift ;;
    --max-time|--max-filesize|--user-agent|--header|--continue-at) shift ;;
    --head) head=1 ;;
    -*) ;;
    *) url="$1" ;;
  esac
  shift
done
[[ $cfg -eq 1 ]] && cat > /dev/null
printf '%s\n' "$url" >> "${STUB_LOG}"
name="${url##*/}"
if [[ $head -eq 1 ]]; then printf 'content-length: 4096\r\netag: "x"\r\n'; exit 0; fi
if [[ -n "$out" ]]; then
  if [[ -f "${STUB_SRV}/${name}" ]]; then cp "${STUB_SRV}/${name}" "$out"; else printf '[]' > "$out"; fi
fi
exit 0
STUB
chmod +x "${WORK}/bin/curl"

export PATH="${WORK}/bin:${PATH}"
export STUB_SRV="${WORK}/srv"
export STUB_LOG="${WORK}/urls.log"
export SCHOLARCHAIN_DATASET_CACHE="${WORK}/cache"
pass=0; fail=0
ok() { printf 'PASS %s\n' "$1"; pass=$((pass + 1)); }
ko() { printf 'FAIL %s\n     %s\n' "$1" "$2"; fail=$((fail + 1)); }

# --- 1. DOI URL encoding -------------------------------------------------------------------------
DOIS="${WORK}/dois.txt"
printf '%s\n' '10.1002/(sici)1097-4571(199806)49:8<693::aid-asi4>3.0.co;2-0' '10.1000/456#789' '10.5555/a?b%zz' > "$DOIS"
SICI_ENC='10.1002/%28sici%291097-4571%28199806%2949%3A8%3C693%3A%3Aaid-asi4%3E3.0.co%3B2-0'

check_urls() {
  # Usage: check_urls <label> <expected substring>...
  local label="$1"; shift
  local e missing=""
  for e in "$@"; do grep -qF -- "$e" "$STUB_LOG" || missing+=" ${e}"; done
  # No raw reserved characters may reach a URL.
  if grep -E '[#?<>;]|%zz' "$STUB_LOG" | grep -vqE '\?mailto=|works\?rows=0'; then
    ko "$label" "raw reserved character in a URL: $(grep -E '[#?<>;]|%zz' "$STUB_LOG" | head -3 | tr '\n' ' ')"
  elif [[ -n "$missing" ]]; then
    ko "$label" "expected URL fragments not requested:${missing}; got: $(tr '\n' ' ' < "$STUB_LOG")"
  else
    ok "$label"
  fi
}

: > "$STUB_LOG"
"${SCRIPTS}/fetch-opencitations.sh" --lookup-dois "$DOIS" --max 5 > /dev/null 2>&1
check_urls "opencitations encodes DOIs in API URLs" \
  "/index/v2/citations/doi:${SICI_ENC}" "/index/v2/references/doi:${SICI_ENC}" \
  "/index/v2/citations/doi:10.1000/456%23789" "/index/v2/citations/doi:10.5555/a%3Fb%25zz"

: > "$STUB_LOG"
"${SCRIPTS}/fetch-crossref.sh" --lookup-dois "$DOIS" --max 5 --delay 0 > /dev/null 2>&1
check_urls "crossref encodes DOIs in API URLs" \
  "/works/10.1002%2F%28sici%29" "/works/10.1000%2F456%23789" "/works/10.5555%2Fa%3Fb%25zz"

: > "$STUB_LOG"
"${SCRIPTS}/fetch-openalex.sh" --lookup-dois "$DOIS" --max 5 > /dev/null 2>&1
check_urls "openalex encodes DOIs in API URLs" \
  "/works/doi:${SICI_ENC}" "/works/doi:10.1000/456%23789" "/works/doi:10.5555/a%3Fb%25zz"

: > "$STUB_LOG"
printf '%s\n' 'not-a-doi' '10.1/ok' > "${WORK}/bad.txt"
"${SCRIPTS}/fetch-opencitations.sh" --lookup-dois "${WORK}/bad.txt" --max 5 > /dev/null 2>&1
if grep -q 'not-a-doi' "$STUB_LOG"; then ko "invalid DOI is skipped, not requested" "$(cat "$STUB_LOG")"
elif grep -q 'doi:10.1/ok' "$STUB_LOG"; then ok "invalid DOI is skipped, not requested"
else ko "invalid DOI is skipped, not requested" "valid DOI after it was not requested"; fi

# --- 1b. DOI cache names (review round 2, finding B) ----------------------------------------------
# The old names came from tr '/:' '__' on the raw DOI, so 10.1002/a:b and 10.1002/a/b collided and
# the second DOI reused the first DOI's cached JSON. Case and prefix variants of one DOI created
# duplicate entries. Each served body names its DOI, so a wrong reuse is visible in the cache.
# Each script runs against its own fresh cache directory under $WORK.
printf '{"served_for":"10.1002/a:b"}' > "${STUB_SRV}/10.1002%2Fa%3Ab"   # crossref path basename
printf '{"served_for":"10.1002/a/b"}' > "${STUB_SRV}/10.1002%2Fa%2Fb"
printf '{"served_for":"10.1002/a:b"}' > "${STUB_SRV}/a%3Ab"             # openalex/opencitations basename
printf '{"served_for":"10.1002/a/b"}' > "${STUB_SRV}/b"
COLL="${WORK}/collide.txt"
printf '%s\n' '10.1002/a:b' '10.1002/a/b' '10.1002/A:B' 'https://doi.org/10.1002/a:b' 'doi:10.1002/A/B' > "$COLL"
KEY_AB='10.1002%2Fa%3Ab'; KEY_A_B='10.1002%2Fa%2Fb'

check_cache() {
  # Usage: check_cache <label> <cache dir> <requests expected> <file prefix>...
  local label="$1" dir="$2" want_req="$3"; shift 3
  local pfx problems="" n_req n_files
  n_req="$(wc -l < "$STUB_LOG")"
  [[ "$n_req" == "$want_req" ]] || problems+=" ${n_req} requests (want ${want_req}: variants must reuse one entry);"
  for pfx in "$@"; do
    grep -qx '{"served_for":"10.1002/a:b"}' "${dir}/${pfx}-${KEY_AB}.json" 2>/dev/null || problems+=" ${pfx}-${KEY_AB}.json missing or wrong;"
    grep -qx '{"served_for":"10.1002/a/b"}' "${dir}/${pfx}-${KEY_A_B}.json" 2>/dev/null || problems+=" ${pfx}-${KEY_A_B}.json missing or wrong;"
  done
  n_files="$(find "$dir" -maxdepth 1 -type f -name '*.json' 2>/dev/null | wc -l)"
  [[ "$n_files" == "$((2 * $#))" ]] || problems+=" ${n_files} cache files (want $((2 * $#))): $(ls "$dir" 2>/dev/null | tr '\n' ' ');"
  if [[ -n "$problems" ]]; then ko "$label" "$problems"; else ok "$label"; fi
}

: > "$STUB_LOG"
SCHOLARCHAIN_DATASET_CACHE="${WORK}/cache-1b-crossref" SCHOLARCHAIN_CONTACT_EMAIL='' \
  "${SCRIPTS}/fetch-crossref.sh" --lookup-dois "$COLL" --max 10 --delay 0 > /dev/null 2>&1
check_cache "crossref cache names are injective and keyed by the normalized DOI" \
  "${WORK}/cache-1b-crossref/crossref/api-lookups" 2 work

: > "$STUB_LOG"
SCHOLARCHAIN_DATASET_CACHE="${WORK}/cache-1b-openalex" SCHOLARCHAIN_OPENALEX_API_KEY='' \
  "${SCRIPTS}/fetch-openalex.sh" --lookup-dois "$COLL" --max 10 > /dev/null 2>&1
check_cache "openalex cache names are injective and keyed by the normalized DOI" \
  "${WORK}/cache-1b-openalex/openalex/api-lookups" 2 work

: > "$STUB_LOG"
SCHOLARCHAIN_DATASET_CACHE="${WORK}/cache-1b-opencitations" \
  "${SCRIPTS}/fetch-opencitations.sh" --lookup-dois "$COLL" --max 10 > /dev/null 2>&1
check_cache "opencitations cache names are injective and keyed by the normalized DOI" \
  "${WORK}/cache-1b-opencitations/opencitations/api-lookups" 4 citations references
rm -f "${STUB_SRV}/10.1002%2Fa%3Ab" "${STUB_SRV}/10.1002%2Fa%2Fb" "${STUB_SRV}/a%3Ab" "${STUB_SRV}/b"

# --- 2. dblp DOCTYPE and DTD pin -------------------------------------------------------------------
SNAP=2026-10-03
make_release() {
  # Usage: make_release <doctype system id>: a gzip prefix padded with zeros to exactly 4096 bytes.
  python3 -I -B - "$1" "${STUB_SRV}/dblp-${SNAP}.xml.gz" <<'PY'
import gzip, sys
xml = ('<?xml version="1.0" encoding="ISO-8859-1"?>\n<!DOCTYPE dblp SYSTEM "%s">\n<dblp>\n'
       '<article mdate="2026-01-01" key="journals/x/Y26"><author>A</author><year>2026</year></article>\n' % sys.argv[1])
data = gzip.compress(xml.encode("latin-1"), mtime=0)
assert len(data) <= 4096
open(sys.argv[2], "wb").write(data + b"\0" * (4096 - len(data)))
PY
}
DTD=dblp-2023-06-28.dtd
printf '<!-- stub DTD for tests -->\n<!ENTITY uuml "&#252;">\n' > "${STUB_SRV}/${DTD}"
md5sum "${STUB_SRV}/${DTD}" | awk '{print $1}' > "${STUB_SRV}/${DTD}.md5"
STUB_SHA="$(sha256sum "${STUB_SRV}/${DTD}" | awk '{print $1}')"
printf '0123456789abcdef0123456789abcdef  dblp-%s.xml.gz\n' "$SNAP" > "${STUB_SRV}/dblp-${SNAP}.xml.gz.md5"

run_dblp() {
  rm -rf "${SCHOLARCHAIN_DATASET_CACHE}/dblp"
  : > "$STUB_LOG"
  "${SCRIPTS}/fetch-dblp.sh" --sample --snapshot "$SNAP" --head-bytes 4096 "$@" > "${WORK}/dblp.out" 2> "${WORK}/dblp.err"
}

make_release "$DTD"
if run_dblp --dtd-sha256 "$STUB_SHA"; then
  if grep -qF "/dblp/xml/2023/${DTD}" "$STUB_LOG" && [[ -s "${SCHOLARCHAIN_DATASET_CACHE}/dblp/snapshot_date=${SNAP}/${DTD}" ]] \
     && [[ ! -e "${SCHOLARCHAIN_DATASET_CACHE}/dblp/snapshot_date=${SNAP}/dblp.dtd" ]] && ! grep -qF 'dblp.org/xml/dblp.dtd' "$STUB_LOG"; then
    ok "dblp: pinned dated DTD fetched from its year directory and stored under its system ID"
  else
    ko "dblp: pinned dated DTD fetched from its year directory and stored under its system ID" "$(tr '\n' ' ' < "$STUB_LOG")"
  fi
else
  ko "dblp: release declaring the pinned DTD is accepted" "$(cat "${WORK}/dblp.err")"
fi

make_release "dblp.dtd"
if run_dblp --dtd-sha256 "$STUB_SHA"; then ko "dblp: release declaring another DTD is refused" "exit 0"
elif grep -q 'snapshot DOCTYPE declares dblp.dtd, pinned DTD is dblp-2023-06-28.dtd' "${WORK}/dblp.err"; then ok "dblp: release declaring another DTD is refused"
else ko "dblp: release declaring another DTD is refused" "$(cat "${WORK}/dblp.err")"; fi

make_release "$DTD"
if run_dblp --dtd-sha256 "$(printf '0%.0s' {1..64})"; then ko "dblp: DTD sha256 drift is refused" "exit 0"
elif grep -q 'DTD sha256 drift' "${WORK}/dblp.err"; then ok "dblp: DTD sha256 drift is refused"
else ko "dblp: DTD sha256 drift is refused" "$(cat "${WORK}/dblp.err")"; fi

cp "${STUB_SRV}/${DTD}.md5" "${WORK}/md5.keep"
printf '00000000000000000000000000000000\n' > "${STUB_SRV}/${DTD}.md5"
if run_dblp --dtd-sha256 "$STUB_SHA"; then ko "dblp: DTD md5 mismatch with published is refused" "exit 0"
elif grep -q 'DTD md5 mismatch' "${WORK}/dblp.err"; then ok "dblp: DTD md5 mismatch with published is refused"
else ko "dblp: DTD md5 mismatch with published is refused" "$(cat "${WORK}/dblp.err")"; fi
cp "${WORK}/md5.keep" "${STUB_SRV}/${DTD}.md5"

# The script default must equal the manifest pin.
MAN_SHA="$(python3 -I -B -c 'import sys,yaml; print(yaml.safe_load(open(sys.argv[1]))["datasets"]["dblp"]["schema"]["dtd"]["sha256"])' "${SCRIPTS}/../dataset-manifest.yaml")"
MAN_SID="$(python3 -I -B -c 'import sys,yaml; print(yaml.safe_load(open(sys.argv[1]))["datasets"]["dblp"]["schema"]["dtd"]["system_id"])' "${SCRIPTS}/../dataset-manifest.yaml")"
if grep -qx "DTD_SHA256=\"${MAN_SHA}\"" "${SCRIPTS}/fetch-dblp.sh" && grep -qx "DTD_NAME=\"${MAN_SID}\"" "${SCRIPTS}/fetch-dblp.sh"; then
  ok "dblp: fetch-dblp.sh default DTD name and sha256 equal the manifest pin"
else
  ko "dblp: fetch-dblp.sh default DTD name and sha256 equal the manifest pin" "manifest ${MAN_SID} ${MAN_SHA}"
fi

printf 'fetch-script tests: %d passed, %d failed\n' "$pass" "$fail"
[[ $fail -eq 0 ]]

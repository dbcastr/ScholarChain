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
#   3. fetch-openalex.sh --full, with a stub `aws` first on PATH (no AWS contact), transfers only the
#      objects the snapshot manifest lists, never more bytes than the printed size, fails closed on
#      a size mismatch, reuses and resumes, and refuses a bad manifest before any aws call (R2-4).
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
# "--output -" streams the body to stdout (the capped helpers pipe it through head -c);
# --dump-header records a 206 status for range requests and 200 otherwise.
out=""; url=""; head=0; range=""; cfg=0; hdr=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --output) out="$2"; shift ;;
    --dump-header) hdr="$2"; shift ;;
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
if [[ -n "$hdr" ]]; then
  if [[ -n "$range" ]]; then printf 'HTTP/1.1 206 Partial Content\r\n\r\n' > "$hdr"; else printf 'HTTP/1.1 200 OK\r\n\r\n' > "$hdr"; fi
fi
if [[ "$out" == "-" ]]; then
  if [[ -f "${STUB_SRV}/${name}" ]]; then cat "${STUB_SRV}/${name}"; else printf '[]'; fi
elif [[ -n "$out" ]]; then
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
  [[ "$n_files" == "$((2 * $#))" ]] || problems+=" ${n_files} cache files (want $((2 * $#))): $(find "$dir" -mindepth 1 -maxdepth 1 2>/dev/null | sed 's#.*/##' | sort | tr '\n' ' ');"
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

# --- 3. OpenAlex --full transfers only manifest-listed objects (review finding R2-4) --------------
# A stub `aws` first on PATH serves objects from $STUB_S3/<key> and never contacts AWS. The stub
# bucket also holds objects the manifest does not list (an extra part, a later partition, and the
# entity manifest), which a prefix sync would copy. Checks: only listed objects are requested and
# written; the total equals the printed size; a size mismatch at head-object or get-object fails
# closed; a re-run reuses complete files; an interrupted transfer resumes from its last byte; and a
# manifest that is inconsistent, names an unknown entity, or points outside the prefix is refused
# before any aws call.
cat > "${WORK}/bin/aws" <<'STUB'
#!/usr/bin/env bash
# Test stub for the aws CLI (offline). Records each call in $STUB_AWS_LOG and each body byte count in
# $STUB_AWS_BYTES. Knobs: STUB_AWS_GET_TOTAL (report another object total in ContentRange),
# STUB_AWS_INTERRUPT_AFTER (write only N body bytes, then fail like a dropped connection).
printf '%s\n' "$*" >> "${STUB_AWS_LOG}"
svc="${1:-}"; op="${2:-}"; shift 2 || true
bucket=""; key=""; range=""; ifmatch=""; nosign=0; pos=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --bucket) bucket="$2"; shift ;;
    --key) key="$2"; shift ;;
    --range) range="$2"; shift ;;
    --if-match) ifmatch="$2"; shift ;;
    --region|--output|--query) shift ;;
    --no-sign-request) nosign=1 ;;
    --*) ;;
    *) pos+=("$1") ;;
  esac
  shift
done
if [[ $nosign -ne 1 ]]; then echo "stub aws: Unable to locate credentials (request was not anonymous)" >&2; exit 253; fi
case "$svc $op" in
  "s3 sync"|"s3 cp")
    # Recursive copy of everything under the source prefix, as a prefix sync would do.
    src="${pos[0]#s3://openalex/}"; dst="${pos[1]}"
    mkdir -p "$dst"; cp -R "${STUB_S3}/${src}/." "$dst/"
    find "${STUB_S3}/${src}" -type f -exec stat -c %s {} + >> "${STUB_AWS_BYTES}"
    exit 0 ;;
  "s3api head-object"|"s3api get-object") ;;
  *) echo "stub aws: unsupported call: $svc $op" >&2; exit 252 ;;
esac
f="${STUB_S3}/${key}"
if [[ "$bucket" != "openalex" || -z "$key" || ! -f "$f" ]]; then
  echo "An error occurred (403) when calling the ${op} operation: Forbidden" >&2; exit 254
fi
n="$(stat -c %s "$f")"; md5="$(md5sum "$f" | cut -c1-32)"
if [[ "$op" == "head-object" ]]; then
  printf '{"ContentLength": %s, "ETag": "\\"%s\\""}\n' "$n" "$md5"; exit 0
fi
if [[ -n "$ifmatch" && "$ifmatch" != "\"${md5}\"" ]]; then
  echo "An error occurred (PreconditionFailed) when calling the GetObject operation" >&2; exit 254
fi
out="${pos[0]:?stub aws: get-object needs an outfile}"
a=0; b=$((n - 1))
if [[ -n "$range" ]]; then
  [[ "$range" =~ ^bytes=([0-9]+)-([0-9]+)$ ]] || { echo "stub aws: bad range ${range}" >&2; exit 252; }
  a="${BASH_REMATCH[1]}"; b="${BASH_REMATCH[2]}"; (( b >= n )) && b=$((n - 1))
fi
len=$((b - a + 1))
if [[ -n "${STUB_AWS_INTERRUPT_AFTER:-}" ]]; then
  tail -c +"$((a + 1))" "$f" | head -c "${STUB_AWS_INTERRUPT_AFTER}" > "$out"
  stat -c %s "$out" >> "${STUB_AWS_BYTES}"
  echo "stub aws: Connection was closed before we received a valid response" >&2; exit 255
fi
tail -c +"$((a + 1))" "$f" | head -c "$len" > "$out"
stat -c %s "$out" >> "${STUB_AWS_BYTES}"
printf '{"ContentLength": %s, "ETag": "\\"%s\\"", "ContentRange": "bytes %s-%s/%s"}\n' "$len" "$md5" "$a" "$b" "${STUB_AWS_GET_TOTAL:-$n}"
STUB
chmod +x "${WORK}/bin/aws"
export STUB_S3="${WORK}/s3" STUB_AWS_LOG="${WORK}/aws.log" STUB_AWS_BYTES="${WORK}/aws.bytes"
if [[ "$(command -v aws)" != "${WORK}/bin/aws" ]]; then
  ko "openalex --full: aws stub is first on PATH" "found $(command -v aws); refusing to run section 3 against a real aws CLI"
  printf 'fetch-script tests: %d passed, %d failed\n' "$pass" "$fail"; exit 1
fi

OA_SNAP=2026-10-14
T0="data/jsonl/topics/updated_date=2026-10-05/part_0000.gz"
T1="data/jsonl/topics/updated_date=2026-10-05/part_0001.gz"
I0="data/jsonl/institutions/updated_date=2026-02-06/part_0000.gz"
W0="data/jsonl/works/updated_date=2016-06-24/part_0000.gz"
X1="data/jsonl/topics/updated_date=2026-10-05/part_0002.gz"   # not in the manifest
X2="data/jsonl/topics/updated_date=2026-11-01/part_0000.gz"   # not in the manifest
X3="data/jsonl/topics/manifest.json"                           # not in the snapshot manifest's files
mk_obj() { mkdir -p "$(dirname "${STUB_S3}/$1")"; seq 1 "$2" > "${STUB_S3}/$1"; }
mk_obj "$T0" 3000; mk_obj "$T1" 2000; mk_obj "$I0" 1500; mk_obj "$W0" 700
mk_obj "$X1" 90000; mk_obj "$X2" 90000; mk_obj "$X3" 50
sz() { stat -c %s "$1"; }
EXP_SEL=$(( $(sz "${STUB_S3}/$T0") + $(sz "${STUB_S3}/$T1") + $(sz "${STUB_S3}/$I0") ))

write_oa_manifest() {
  # Usage: write_oa_manifest [mutation]: builds the snapshot manifest from the listed stub objects.
  python3 -I -B - "${STUB_S3}" "${STUB_SRV}/manifest.json" "$OA_SNAP" "${1:-none}" "$T0" "$T1" "$I0" "$W0" <<'PY'
import json, os, sys
s3, out, date, mutation, *keys = sys.argv[1:]
ents = {}
for k in keys:
    name = k.split("/")[2]
    size = os.path.getsize(os.path.join(s3, k))
    ents.setdefault(name, []).append({"url": "s3://openalex/" + k, "meta": {"content_length": size, "record_count": 1}})
entities = [{"entity": n, "record_count": len(f), "content_length": sum(x["meta"]["content_length"] for x in f), "files": f}
            for n, f in ents.items()]
if mutation == "sum":      # entity total no longer equals its listed files
    entities[0]["content_length"] += 1
elif mutation == "outside":  # a topics file that points into another entity's prefix
    entities[0]["files"][1]["url"] = "s3://openalex/data/jsonl/works/updated_date=2016-06-24/part_0000.gz"
elif mutation == "dotdot":   # a topics file that climbs out of its prefix
    entities[0]["files"][1]["url"] = "s3://openalex/data/jsonl/topics/../works/updated_date=2016-06-24/part_0000.gz"
m = {"date": date, "format": "jsonl",
     "meta": {"record_count": sum(e["record_count"] for e in entities), "content_length": sum(e["content_length"] for e in entities)},
     "entities": entities}
json.dump(m, open(out, "w"))
PY
}
write_oa_manifest
printf 'Creative Commons CC0 1.0 Universal (stub LICENSE.txt for tests)\n' > "${STUB_SRV}/LICENSE.txt"

run_oa() {
  # Usage: run_oa <cache dir> <fetch-openalex.sh args...>; sets OA_RC.
  local cache="$1"; shift
  : > "$STUB_AWS_LOG"; : > "$STUB_AWS_BYTES"
  OA_RC=0
  SCHOLARCHAIN_DATASET_CACHE="$cache" "${SCRIPTS}/fetch-openalex.sh" "$@" > "${WORK}/oa.out" 2> "${WORK}/oa.err" || OA_RC=$?
  OA_FULL="${cache}/openalex/snapshot_date=${OA_SNAP}/full"
}
aws_bytes() { awk '{s += $1} END {print s + 0}' "$STUB_AWS_BYTES"; }
oa_err() { tail -3 "${WORK}/oa.err" | tr '\n' ' '; }

# 3a. Without --confirm-full-download: refuse with exit 3, print the manifest total, call no aws.
run_oa "${WORK}/oa-c0" --full --entities topics,institutions
if [[ "$OA_RC" == "3" && ! -s "$STUB_AWS_LOG" ]] && grep -q "expected size: ${EXP_SEL} bytes" "${WORK}/oa.err"; then
  ok "openalex --full: refuses without confirmation, prints the manifest total, calls no aws"
else
  ko "openalex --full: refuses without confirmation, prints the manifest total, calls no aws" "rc ${OA_RC}; aws calls $(wc -l < "$STUB_AWS_LOG"); $(oa_err)"
fi

# 3b. Normal run. The key check: objects under the prefix that the manifest does not list are never
# requested or written, and the bytes transferred equal the printed manifest total.
run_oa "${WORK}/oa-c1" --full --confirm-full-download --entities topics,institutions
got_files="$(cd "$OA_FULL" 2>/dev/null && find . -mindepth 2 -type f | sed 's|^\./||' | sort | tr '\n' ' ')"
want_files="$(printf '%s\n' "institutions/${I0#data/jsonl/institutions/}" "topics/${T0#data/jsonl/topics/}" "topics/${T1#data/jsonl/topics/}" | sort | tr '\n' ' ')"
bad_calls="$(grep -E '^s3 (sync|cp|ls)|list-objects' "$STUB_AWS_LOG" | head -3 | tr '\n' ' ')"
foreign_keys="$(grep -oE -- '--key [^ ]+' "$STUB_AWS_LOG" | awk '{print $2}' | grep -vxF -e "$T0" -e "$T1" -e "$I0" | sort -u | tr '\n' ' ')"
if [[ "$OA_RC" == "0" && "$got_files" == "$want_files" && -z "$bad_calls" && -z "$foreign_keys" && "$(aws_bytes)" == "$EXP_SEL" ]]; then
  ok "openalex --full: objects under the prefix that the manifest does not list are not transferred"
else
  ko "openalex --full: objects under the prefix that the manifest does not list are not transferred" \
    "rc ${OA_RC}; files [${got_files}] want [${want_files}]; listing/sync calls [${bad_calls}]; foreign keys [${foreign_keys}]; bytes $(aws_bytes) want ${EXP_SEL}; $(oa_err)"
fi
same=1
for k in "$T0" "$T1" "$I0"; do
  e="${k#data/jsonl/}"; cmp -s "${STUB_S3}/$k" "${OA_FULL}/${e}" || same=0
done
leftovers="$(find "$OA_FULL" \( -name '*.part' -o -name '*.etag' -o -name '*.chunk' \) 2>/dev/null | tr '\n' ' ')"
unsigned="$(grep -v -- '--no-sign-request' "$STUB_AWS_LOG" | head -2 | tr '\n' ' ')"
noregion="$(grep -v -- '--region us-east-1' "$STUB_AWS_LOG" | head -2 | tr '\n' ' ')"
n_get="$(grep -c '^s3api get-object' "$STUB_AWS_LOG")"; n_head="$(grep -c '^s3api head-object' "$STUB_AWS_LOG")"
if [[ "$OA_RC" == "0" && $same -eq 1 && -z "$leftovers" && -z "$unsigned" && -z "$noregion" && "$n_get" == "3" && "$n_head" == "3" ]]; then
  ok "openalex --full: manifest-only transfer succeeds (byte-identical, anonymous, one head and one ranged get per object)"
else
  ko "openalex --full: manifest-only transfer succeeds (byte-identical, anonymous, one head and one ranged get per object)" \
    "rc ${OA_RC}; identical ${same}; leftovers [${leftovers}]; unsigned [${unsigned}]; no region [${noregion}]; gets ${n_get} heads ${n_head}; $(oa_err)"
fi

# 3c. Idempotent: a second run reuses the complete files and transfers nothing.
run_oa "${WORK}/oa-c1" --full --confirm-full-download --entities topics,institutions
if [[ "$OA_RC" == "0" && "$(grep -c '^s3api get-object' "$STUB_AWS_LOG")" == "0" && "$(aws_bytes)" == "0" ]]; then
  ok "openalex --full: re-run reuses complete files and transfers nothing"
else
  ko "openalex --full: re-run reuses complete files and transfers nothing" "rc ${OA_RC}; calls: $(tr '\n' ' ' < "$STUB_AWS_LOG")"
fi

# 3d. The bucket object is larger than the manifest says: stop before transferring it.
cp "${STUB_S3}/$T1" "${WORK}/t1.keep"
seq 1 2500 > "${STUB_S3}/$T1"
run_oa "${WORK}/oa-c2" --full --confirm-full-download --entities topics,institutions
if [[ "$OA_RC" != "0" ]] && grep -qF "size mismatch for s3://openalex/${T1}" "${WORK}/oa.err" \
   && ! grep -q -- "get-object .*--key ${T1}" "$STUB_AWS_LOG" && [[ ! -e "${OA_FULL}/${T1#data/jsonl/}" ]]; then
  ok "openalex --full: head-object size differing from the manifest fails before the object is transferred"
else
  ko "openalex --full: head-object size differing from the manifest fails before the object is transferred" \
    "rc ${OA_RC}; calls for it: $(grep -F -- "$T1" "$STUB_AWS_LOG" | tr '\n' ' '); $(oa_err)"
fi
cp "${WORK}/t1.keep" "${STUB_S3}/$T1"

# 3e. head-object agrees but the get-object response reports another object size: fail, keep nothing.
STUB_AWS_GET_TOTAL=999999 run_oa "${WORK}/oa-c3" --full --confirm-full-download --entities topics
if [[ "$OA_RC" != "0" ]] && grep -q "size mismatch for s3://openalex/${T0}" "${WORK}/oa.err" \
   && [[ -z "$(find "${OA_FULL}/topics" -type f 2>/dev/null)" ]]; then
  ok "openalex --full: get-object Content-Range differing from the manifest fails and keeps no partial data"
else
  ko "openalex --full: get-object Content-Range differing from the manifest fails and keeps no partial data" \
    "rc ${OA_RC}; files: $(find "${OA_FULL}" -type f 2>/dev/null | tr '\n' ' '); $(oa_err)"
fi

# 3f. An interrupted transfer resumes from the bytes already kept (same ETag) and asks only for the rest.
STUB_AWS_INTERRUPT_AFTER=1000 run_oa "${WORK}/oa-c4" --full --confirm-full-download --entities topics
first_rc="$OA_RC"; kept="$(sz "${OA_FULL}/${T0#data/jsonl/}.part" 2>/dev/null || echo 0)"
run_oa "${WORK}/oa-c4" --full --confirm-full-download --entities topics
T_SEL=$(( $(sz "${STUB_S3}/$T0") + $(sz "${STUB_S3}/$T1") ))
if [[ "$first_rc" != "0" && "$kept" == "1000" && "$OA_RC" == "0" ]] && grep -q -- "--range bytes=1000-" "$STUB_AWS_LOG" \
   && [[ "$(aws_bytes)" == "$((T_SEL - 1000))" ]] && cmp -s "${STUB_S3}/$T0" "${OA_FULL}/${T0#data/jsonl/}"; then
  ok "openalex --full: interrupted transfer resumes from the kept bytes and completes byte-identically"
else
  ko "openalex --full: interrupted transfer resumes from the kept bytes and completes byte-identically" \
    "first rc ${first_rc}, kept ${kept}; second rc ${OA_RC}, bytes $(aws_bytes) want $((T_SEL - 1000)); $(oa_err)"
fi

# 3g. A complete-looking local file whose size differs from the manifest is refused, not re-used.
mkdir -p "${WORK}/oa-c5/openalex/snapshot_date=${OA_SNAP}/full/topics/updated_date=2026-10-05"
printf 'stale\n' > "${WORK}/oa-c5/openalex/snapshot_date=${OA_SNAP}/full/topics/updated_date=2026-10-05/part_0000.gz"
run_oa "${WORK}/oa-c5" --full --confirm-full-download --entities topics
if [[ "$OA_RC" != "0" ]] && grep -q "move it aside" "${WORK}/oa.err" && ! grep -q '^s3api get-object' "$STUB_AWS_LOG"; then
  ok "openalex --full: a local file with the wrong size is refused without a transfer"
else
  ko "openalex --full: a local file with the wrong size is refused without a transfer" "rc ${OA_RC}; $(oa_err)"
fi

# 3h. Manifest problems are refused before any aws call.
check_refused() {
  # Usage: check_refused <label> <expected error fragment> <fetch-openalex.sh args...>
  local label="$1" frag="$2"; shift 2
  run_oa "${WORK}/oa-c6-$RANDOM" "$@"
  if [[ "$OA_RC" != "0" && ! -s "$STUB_AWS_LOG" ]] && grep -qF -- "$frag" "${WORK}/oa.err"; then ok "$label"
  else ko "$label" "rc ${OA_RC}; aws calls: $(head -2 "$STUB_AWS_LOG" | tr '\n' ' '); $(oa_err)"; fi
}
check_refused "openalex --full: an entity missing from the manifest is refused before any aws call" \
  "entity 'nosuch' is not in the snapshot manifest" --full --confirm-full-download --entities topics,nosuch
write_oa_manifest sum
check_refused "openalex --full: file sizes not summing to the entity total are refused before any aws call" \
  "listed file sizes sum to" --full --confirm-full-download --entities topics
write_oa_manifest outside
check_refused "openalex --full: a listed URL outside the entity prefix is refused before any aws call" \
  "is outside s3://openalex/data/jsonl/topics/" --full --confirm-full-download --entities topics
write_oa_manifest dotdot
check_refused "openalex --full: a listed path with a '..' segment is refused before any aws call" \
  "unsafe object path" --full --confirm-full-download --entities topics
rm -f "${STUB_SRV}/manifest.json" "${STUB_SRV}/LICENSE.txt"

printf 'fetch-script tests: %d passed, %d failed\n' "$pass" "$fail"
[[ $fail -eq 0 ]]

#!/usr/bin/env bash
# Offline byte-cap tests for the shared transfer helpers in common.sh. Owner: dataset-engineer.
#
# Review finding F7 (phase 11): sc_fetch_range had --max-time but no byte cap, so a server or proxy
# that ignored Range and answered 200 with the whole body (a multi-GB tarball) could stream for up
# to the timeout before the size check rejected it.
#
# These tests run the REAL curl against tests/stub_http_server.py, bound to 127.0.0.1 on an
# ephemeral port. No other host is contacted. The stub streams up to 256 MiB of synthetic bytes and
# logs how many body bytes the kernel accepted before the client hung up ("sent"). Each oversize
# case checks that the helper:
#   * fails (sc_fetch_range and sc_fetch_full exit; sc_fetch_small returns non-zero and the caller
#     keeps running), with a message naming the cap,
#   * leaves no output and no .part file (sc_fetch_full restores the file to its previous size),
#   * stopped well before the body ended: sent <= cap + SLACK_BYTES, against a 256 MiB body,
#   * stopped at once, not at the timeout: elapsed < MAX_SECONDS while SCHOLARCHAIN_CURL_TIMEOUT=120.
# Server behaviors: 200 with a large Content-Length, 200 chunked with no Content-Length, 200
# delimited by connection close, and a 206 that streams past its Content-Range. A 200 exactly as
# long as the window is refused because it is not 206. The "old curl" cases put a curl wrapper first
# on PATH that drops --max-filesize, as curl < 8.4.0 effectively does for bodies of unknown length,
# so the `head -c` layer alone must hold the cap. Controls: a well-behaved 206 succeeds with the
# exact bytes, a cached range is reused without a request, a fresh full download and a resumed full
# download succeed with correct content, and a resume answered by 200 is refused.
#
# Requires bash, curl, python3, head. Exit status 0 only if every case passes.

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

for c in curl python3 head; do
  command -v "$c" >/dev/null 2>&1 || { echo "FAIL required command not found: $c"; exit 1; }
done
REAL_CURL="$(command -v curl)"

MIB=1048576
BIG=$((256 * MIB))        # body the stub streams in oversize cases
SLACK_BYTES=$((8 * MIB)) # allowed bytes in OS buffers at abort time (pipe, curl buffer, TCP window)
MAX_SECONDS=20            # every abort must happen well before SCHOLARCHAIN_CURL_TIMEOUT
export SCHOLARCHAIN_CURL_TIMEOUT=120
export SCHOLARCHAIN_DATASET_CACHE="${WORK}/cache"
export SC_DATASET=bounded-test

# --- stub server -----------------------------------------------------------------------------------
SRV_LOG="${WORK}/server.jsonl"
python3 -I -B "${HERE}/stub_http_server.py" --port-file "${WORK}/port" --log-file "$SRV_LOG" 2> "${WORK}/server.err" &
SRV_PID=$!
for _ in $(seq 100); do [[ -s "${WORK}/port" ]] && break; sleep 0.1; done
[[ -s "${WORK}/port" ]] || { echo "FAIL stub server did not start: $(cat "${WORK}/server.err")"; exit 1; }
BASE="http://127.0.0.1:$(cat "${WORK}/port")"

# --- "old curl" wrapper: drops --max-filesize ------------------------------------------------------
mkdir -p "${WORK}/oldcurl"
cat > "${WORK}/oldcurl/curl" <<'WRAP'
#!/usr/bin/env bash
# Test wrapper: simulate a curl that does not enforce --max-filesize on the body.
args=()
while [[ $# -gt 0 ]]; do
  if [[ "$1" == "--max-filesize" ]]; then shift 2; continue; fi
  args+=("$1"); shift
done
printf 'stripped\n' >> "${OLDCURL_LOG}"
exec "${REAL_CURL}" "${args[@]}"
WRAP
chmod +x "${WORK}/oldcurl/curl"
export REAL_CURL OLDCURL_LOG="${WORK}/oldcurl.log"

pass=0; fail=0
ok() { printf 'PASS %s\n' "$1"; pass=$((pass + 1)); }
ko() { printf 'FAIL %s\n     %s\n' "$1" "$2"; fail=$((fail + 1)); }

now_ms() { python3 -I -B -c 'import time; print(int(time.monotonic() * 1000))'; }
log_lines() { wc -l < "$SRV_LOG"; }

server_sent() {
  # Usage: server_sent <log lines before the request>. Waits for the request's log entry and prints
  # its "sent" field (the stub logs when its handler finishes).
  local before="$1" _
  for _ in $(seq 100); do
    (( $(log_lines) > before )) && break
    sleep 0.1
  done
  (( $(log_lines) > before )) || { echo "missing"; return; }
  sed -n "$((before + 1))p" "$SRV_LOG" | python3 -I -B -c 'import json,sys; print(json.load(sys.stdin)["sent"])'
}

pattern_ok() {
  # Usage: pattern_ok <file> <expected size>: byte i must be i % 256 (the stub's content).
  python3 -I -B -c '
import sys
d = open(sys.argv[1], "rb").read()
n = int(sys.argv[2])
ok = len(d) == n and all(b == i % 256 for i, b in enumerate(d))
sys.exit(0 if ok else 1)' "$1" "$2"
}

# run_helper <label-prefix> <path-mode: new|old> <shell snippet>: runs the snippet in a subshell with
# common.sh sourced; sets RC, ERR (stderr), OUT (stdout), ELAPSED_MS, SENT.
run_helper() {
  local pathmode="$1" snippet="$2" before t0 t1
  before="$(log_lines)"
  t0="$(now_ms)"
  if [[ "$pathmode" == "old" ]]; then
    PATH="${WORK}/oldcurl:${PATH}" bash -c "source '${SCRIPTS}/common.sh'; ${snippet}" > "${WORK}/h.out" 2> "${WORK}/h.err"
  else
    bash -c "source '${SCRIPTS}/common.sh'; ${snippet}" > "${WORK}/h.out" 2> "${WORK}/h.err"
  fi
  RC=$?
  t1="$(now_ms)"
  ELAPSED_MS=$((t1 - t0))
  ERR="$(cat "${WORK}/h.err")"
  OUT="$(cat "${WORK}/h.out")"
  SENT="$(server_sent "$before")"
}

check_bounded() {
  # Usage: check_bounded <label> <cap> <expected error regex> <files that must not exist>...
  local label="$1" cap="$2" want="$3"; shift 3
  local problems="" f
  [[ "$RC" -ne 0 ]] || problems+=" helper succeeded (exit 0);"
  grep -Eq -- "$want" <<< "$ERR" || problems+=" stderr lacks /${want}/: ${ERR//$'\n'/ | };"
  for f in "$@"; do [[ ! -e "$f" ]] || problems+=" ${f##*/} exists ($(stat -c %s "$f" 2>/dev/null) bytes);"; done
  if [[ "$SENT" == "missing" ]]; then
    problems+=" no server log entry;"
  elif (( SENT > cap + SLACK_BYTES )); then
    problems+=" server sent ${SENT} bytes > cap ${cap} + slack ${SLACK_BYTES};"
  fi
  (( ELAPSED_MS < MAX_SECONDS * 1000 )) || problems+=" took ${ELAPSED_MS} ms (timeout-bound, not cap-bound);"
  if [[ -n "$problems" ]]; then ko "$label" "$problems"; else ok "$label (server sent ${SENT} of ${BIG} bytes, ${ELAPSED_MS} ms)"; fi
}

D="${WORK}/dl"; mkdir -p "$D"

# --- 1. sc_fetch_range ----------------------------------------------------------------------------
CAP=4096
RANGE_ERR='ignored Range; transfer aborted at the cap'
for mode in ignore-cl ignore-chunked ignore-close lying-206; do
  for pathmode in new old; do
    : > "$OLDCURL_LOG"
    out="${D}/range-${mode}-${pathmode}.bin"
    run_helper "$pathmode" "sc_fetch_range '${BASE}/${mode}/${BIG}/x.tar.gz' '${out}' ${CAP}"
    label="sc_fetch_range: ${mode} 256 MiB body stops at the ${CAP}-byte cap"
    if [[ "$pathmode" == "old" ]]; then
      label+=" (curl without --max-filesize)"
      if [[ ! -s "$OLDCURL_LOG" ]]; then ko "$label" "old-curl wrapper was not used"; continue; fi
    fi
    check_bounded "$label" "$CAP" "$RANGE_ERR" "$out" "${out}.part" "${out}.hdr"
  done
done

out="${D}/range-exact-200.bin"
run_helper new "sc_fetch_range '${BASE}/ignore-cl/${CAP}/x.tar.gz' '${out}' ${CAP}"
if [[ "$RC" -ne 0 ]] && grep -q 'returned HTTP 200, not 206 Partial Content' <<< "$ERR" && [[ ! -e "$out" && ! -e "${out}.part" ]]; then
  ok "sc_fetch_range: a 200 exactly as long as the window is refused (not 206)"
else
  ko "sc_fetch_range: a 200 exactly as long as the window is refused (not 206)" "rc=${RC} err=${ERR}"
fi

out="${D}/range-ok.bin"
run_helper new "sc_fetch_range '${BASE}/range-ok/${BIG}/x.tar.gz' '${out}' ${CAP}"
if [[ "$RC" -eq 0 && "$SENT" == "$CAP" ]] && pattern_ok "$out" "$CAP" && [[ ! -e "${out}.part" && ! -e "${out}.hdr" ]]; then
  ok "sc_fetch_range control: a 206 window succeeds with exactly ${CAP} correct bytes"
else
  ko "sc_fetch_range control: a 206 window succeeds with exactly ${CAP} correct bytes" "rc=${RC} sent=${SENT} err=${ERR}"
fi

before="$(log_lines)"
run_helper new "sc_fetch_range '${BASE}/range-ok/${BIG}/x.tar.gz' '${out}' ${CAP}"
if [[ "$RC" -eq 0 && "$(log_lines)" == "$before" ]] && grep -q 'reuse' <<< "$ERR"; then
  ok "sc_fetch_range control: a cached window of the right size is reused without a request"
else
  ko "sc_fetch_range control: a cached window of the right size is reused without a request" "rc=${RC} err=${ERR}"
fi

# --- 2. sc_fetch_small / sc_curl (also used by every api_get) ---------------------------------------
SCAP=65536
for mode in ignore-chunked ignore-close ignore-cl; do
  for pathmode in new old; do
    : > "$OLDCURL_LOG"
    out="${D}/small-${mode}-${pathmode}.json"
    run_helper "$pathmode" "if sc_fetch_small '${BASE}/${mode}/${BIG}/w.json' '${out}' ${SCAP}; then echo RET0; else echo RET\$?; fi; echo ALIVE"
    label="sc_fetch_small: ${mode} 256 MiB body stops at the ${SCAP}-byte cap and returns non-zero"
    if [[ "$pathmode" == "old" ]]; then
      label+=" (curl without --max-filesize)"
      if [[ ! -s "$OLDCURL_LOG" ]]; then ko "$label" "old-curl wrapper was not used"; continue; fi
    fi
    # The caller keeps running (fetch-crossref.sh skips a failed lookup): RC is the subshell's 0.
    if [[ "$OUT" != $'RET2\nALIVE' ]]; then ko "$label" "caller saw: ${OUT//$'\n'/ } (want RET2 ALIVE)"; continue; fi
    RC=1 # the helper itself failed; check_bounded expects a failure
    check_bounded "$label" "$SCAP" "exceeded the ${SCAP}-byte cap" "$out" "${out}.part"
  done
done

out="${D}/small-ok.json"
run_helper new "sc_fetch_small '${BASE}/range-ok/1000/w.json' '${out}' ${SCAP}"
if [[ "$RC" -eq 0 ]] && pattern_ok "$out" 1000 && [[ ! -e "${out}.part" ]]; then
  ok "sc_fetch_small control: a 1000-byte body under the cap succeeds"
else
  ko "sc_fetch_small control: a 1000-byte body under the cap succeeds" "rc=${RC} err=${ERR}"
fi

# --- 3. sc_fetch_full (opt-in --full paths of fetch-dblp, fetch-orcid, fetch-opencitations) ---------
FSIZE=$MIB
out="${D}/full-fresh.bin"
run_helper new "sc_fetch_full '${BASE}/range-ok/${FSIZE}/f.gz' '${out}' ${FSIZE}"
if [[ "$RC" -eq 0 ]] && pattern_ok "$out" "$FSIZE"; then
  ok "sc_fetch_full control: a fresh download of the published size succeeds"
else
  ko "sc_fetch_full control: a fresh download of the published size succeeds" "rc=${RC} err=${ERR}"
fi

out="${D}/full-resume.bin"
head -c 300000 "${D}/full-fresh.bin" > "$out"
before="$(log_lines)"
run_helper new "sc_fetch_full '${BASE}/range-ok/${FSIZE}/f.gz' '${out}' ${FSIZE}"
if [[ "$RC" -eq 0 ]] && pattern_ok "$out" "$FSIZE" && sed -n "$((before + 1))p" "$SRV_LOG" | grep -q '"range": "bytes=300000-"'; then
  ok "sc_fetch_full control: a partial file resumes from its size and completes correctly"
else
  ko "sc_fetch_full control: a partial file resumes from its size and completes correctly" "rc=${RC} err=${ERR} log=$(tail -1 "$SRV_LOG")"
fi

# <server mode>:<start>. "fresh" starts from an empty file; "resume" from the first 300000 bytes.
for case_ in ignore-chunked:fresh ignore-close:fresh ignore-cl:fresh ignore-cl:resume; do
  mode="${case_%%:*}"; start="${case_##*:}"
  for pathmode in new old; do
    : > "$OLDCURL_LOG"
    out="${D}/full-${mode}-${start}-${pathmode}.bin"
    if [[ "$start" == "resume" ]]; then head -c 300000 "${D}/full-fresh.bin" > "$out"; else : > "$out"; fi
    have="$(stat -c %s "$out")"
    run_helper "$pathmode" "sc_fetch_full '${BASE}/${mode}/${BIG}/f.gz' '${out}' ${FSIZE}"
    if [[ "$start" == "resume" ]]; then
      label="sc_fetch_full: a 200 ${mode} answer to a resume is refused"
      want='curl exit 33'
    else
      label="sc_fetch_full: ${mode} 256 MiB body stops at the published ${FSIZE}-byte size"
      want="sent more than the published ${FSIZE} bytes"
    fi
    if [[ "$pathmode" == "old" ]]; then
      label+=" (curl without --max-filesize)"
      if [[ ! -s "$OLDCURL_LOG" ]]; then ko "$label" "old-curl wrapper was not used"; continue; fi
    fi
    size_after="$(stat -c %s "$out")"
    if [[ "$size_after" != "$have" ]]; then ko "$label" "file is ${size_after} bytes after the abort, want ${have} (restored)"; continue; fi
    check_bounded "$label" "$FSIZE" "$want"
  done
done

printf 'bounded-transfer tests: %d passed, %d failed\n' "$pass" "$fail"
[[ $fail -eq 0 ]]

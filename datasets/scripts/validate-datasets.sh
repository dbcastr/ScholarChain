#!/usr/bin/env bash
# Dataset validation gate. Owner: dataset-engineer.
#
# Offline by default (no network). Checks:
#   1. bash -n on every dataset script and an ast parse of every helper and test Python file
#   2. the manifest has every required field for every dataset (validate-manifest)
#   3. every sample matches its provenance sidecar, parses, has valid identifiers, and passes privacy checks
#   4. validator self-tests: fixtures that must FAIL are rejected and fixtures that must PASS are accepted;
#      offline fetch-script tests (stub curl and stub aws); byte-cap tests of the transfer helpers against a 127.0.0.1 stub server;
#      subset-v2 unit tests and the end-to-end subset-v2 test (synthetic fixtures, loopback API stub, stub aws)
#   5. no default code path of any fetch script performs a full download or a bulk API run (static check)
#   6. no Python bytecode (__pycache__ directories or .pyc/.pyo files) exists under datasets/
#   7. the subset-v2 return-file templates hold every required key, and a returned set under
#      datasets/subsets/subset-v2/ (when present) passes validate-return (provenance, cross-file
#      counts and hashes, Hadoop file layout, privacy scan, clean tree)
#
# --online also re-verifies upstream facts (sizes, MD5s, licenses, snapshot dates) through
# verify-upstream.sh. That fetches only metadata (well under 5 MB in total).
#
# Exit status 0 only if every check passes.

set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PY=(python3 -I -B "${HERE}/lib/sc_datasets.py")
# -I implies -E (PYTHON* variables ignored), so -B is what prevents bytecode; step 6 enforces it.
ONLINE=0
[[ "${1:-}" == "--online" ]] && ONLINE=1

fail=0
step() { printf '== %s\n' "$*"; }

step "1/7 script syntax"
for f in "${HERE}"/*.sh "${HERE}"/tests/*.sh; do
  if bash -n "$f"; then printf 'bash -n OK %s\n' "${f#"${HERE}/"}"; else printf 'bash -n FAIL %s\n' "$f"; fail=1; fi
done
for f in "${HERE}"/lib/*.py "${HERE}"/tests/*.py; do
  if python3 -I -B -c 'import ast,sys; ast.parse(open(sys.argv[1]).read())' "$f"; then
    printf 'python parse OK %s\n' "${f#"${HERE}/"}"
  else
    printf 'python parse FAIL %s\n' "$f"; fail=1
  fi
done

step "2/7 manifest required fields"
"${PY[@]}" validate-manifest || fail=1

step "3/7 samples"
"${PY[@]}" validate-samples || fail=1

step "4/7 validator self-tests"
"${HERE}/tests/run-validator-tests.sh" || fail=1

step "5/7 bounded-by-default static check"
bounded_ok=1
for f in "${HERE}"/fetch-*.sh; do
  # Default mode must be metadata, and --full must be gated by sc_require_full_optin.
  if ! grep -q '^MODE=metadata$' "$f"; then echo "FAIL ${f##*/}: default MODE is not metadata"; bounded_ok=0; fi
  if grep -q -- '--full) MODE=full' "$f" && ! grep -q 'sc_require_full_optin' "$f"; then
    echo "FAIL ${f##*/}: --full path lacks sc_require_full_optin"; bounded_ok=0
  fi
  # Every bulk API mode must be gated by --confirm-bulk, once per bulk mode.
  nbulk="$(grep -c -E '^  bulk(-[a-z]+)?\)$' "$f" || true)"
  ngate="$(grep -c 'sc_require_bulk_optin ' "$f" || true)"
  if (( nbulk > ngate )); then
    echo "FAIL ${f##*/}: ${nbulk} bulk mode(s) but only ${ngate} sc_require_bulk_optin gate(s)"; bounded_ok=0
  fi
done
# Two gates (sc_require_full_optin, sc_require_bulk_optin), each refusing with exit 3. The pattern is
# a literal string, not an expansion.
# shellcheck disable=SC2016
ngates="$(grep -c 'if \[\[ "\$confirmed" != "1" \]\]; then' "${HERE}/common.sh" || true)"
if (( ngates < 2 )) || [[ "$(grep -c 'exit 3' "${HERE}/common.sh")" -lt 2 ]]; then
  echo "FAIL common.sh: a full or bulk opt-in gate no longer exits 3 without confirmation"; bounded_ok=0
fi
# No dataset script may run an S3 write, copy or delete; upload-set.sh may execute only the read-only
# s3api list-objects-v2 and head-object (its upload commands are printed, never run).
s3write="$(grep -nE '\baws +s3 +(cp|sync|mv|rm|rb|mb)\b|\baws +s3api +(put|delete|copy|create|restore|upload)' "${HERE}"/*.sh | grep -v 'printf ' | grep -vE '^[^:]+:[0-9]+:[[:space:]]*#' || true)"
if [[ -n "$s3write" ]]; then echo "FAIL an S3 write/copy/delete is executable in a dataset script: ${s3write}"; bounded_ok=0; fi
awscalls="$(grep -nE '^[[:space:]]*(AWS_PAGER="" +)?aws ' "${HERE}/upload-set.sh" | grep -vE 'aws s3api (list-objects-v2|head-object) ' || true)"
if [[ -n "$awscalls" ]]; then echo "FAIL upload-set.sh executes an aws call other than s3api list-objects-v2/head-object: ${awscalls}"; bounded_ok=0; fi
# shellcheck disable=SC2016
if ! grep -q 'if \[\[ "\$EXECUTE" != "1" \]\]; then' "${HERE}/upload-set.sh"; then
  echo "FAIL upload-set.sh --check is no longer a dry run without --execute"; bounded_ok=0
fi
if ! grep -q 'raise Refused("bulk transfers need --confirm-bulk")' "${HERE}/lib/sc_acquire.py"; then
  echo "FAIL lib/sc_acquire.py: bulk-fetch no longer refuses to run without --confirmed"; bounded_ok=0
fi
# shellcheck disable=SC2016
if grep -q 'if \[\[ "\$confirmed" != "1" \]\]' "${HERE}/common.sh"; then :; else echo "FAIL common.sh: sc_require_full_optin no longer refuses without confirmation"; bounded_ok=0; fi
if [[ $bounded_ok -eq 1 ]]; then
  echo "bounded-by-default OK (every fetch script defaults to --metadata; every --full path is gated by --confirm-full-download; every bulk API mode by --confirm-bulk; no script runs an S3 write; the raw-zone check is a dry run without --execute)"
else
  fail=1
fi

step "6/7 no Python bytecode under datasets/"
# The outer parentheses make -print apply to both alternatives.
BYTECODE="$(find "${HERE}/.." \( \( -type d -name __pycache__ \) -o \( -type f \( -name '*.pyc' -o -name '*.pyo' \) \) \) -print)"
if [[ -n "$BYTECODE" ]]; then
  printf 'FAIL bytecode present (a Python call lacks -B or sys.dont_write_bytecode):\n%s\n' "$BYTECODE"
  fail=1
else
  echo "no-bytecode OK (no __pycache__, .pyc or .pyo under datasets/)"
fi

step "7/7 subset-v2 return set (templates, and the returned provenance files when present)"
python3 -I -B "${HERE}/lib/sc_acquire.py" validate-return "${HERE}/../subsets/templates" --templates || fail=1
if [[ -d "${HERE}/../subsets/subset-v2" ]]; then
  python3 -I -B "${HERE}/lib/sc_acquire.py" validate-return "${HERE}/../subsets/subset-v2" || fail=1
else
  echo "no returned set yet (datasets/subsets/subset-v2/ appears after the acquisition run)"
fi

if [[ $ONLINE -eq 1 ]]; then
  step "online upstream re-verification"
  "${HERE}/verify-upstream.sh" || fail=1
fi

if [[ $fail -ne 0 ]]; then
  echo "validate-datasets: FAILED"
  exit 1
fi
echo "validate-datasets: OK"

#!/usr/bin/env bash
# Dataset validation gate. Owner: dataset-engineer.
#
# Offline by default (no network). Checks:
#   1. bash -n on every dataset script and py_compile of the helper library
#   2. the manifest has every required field for every dataset (validate-manifest)
#   3. every sample matches its provenance sidecar, parses, has valid identifiers, and passes privacy checks
#   4. validator self-tests: fixtures that must FAIL are rejected and fixtures that must PASS are accepted;
#      offline fetch-script tests (stub curl and stub aws); byte-cap tests of the transfer helpers against a 127.0.0.1 stub server
#   5. no default code path of any fetch script performs a full download (static check)
#   6. no Python bytecode (__pycache__ directories or .pyc/.pyo files) exists under datasets/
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

step "1/6 script syntax"
for f in "${HERE}"/*.sh "${HERE}"/tests/*.sh; do
  if bash -n "$f"; then printf 'bash -n OK %s\n' "${f#"${HERE}/"}"; else printf 'bash -n FAIL %s\n' "$f"; fail=1; fi
done
python3 -I -B -c 'import ast,sys; ast.parse(open(sys.argv[1]).read())' "${HERE}/lib/sc_datasets.py" && echo "python parse OK lib/sc_datasets.py" || fail=1

step "2/6 manifest required fields"
"${PY[@]}" validate-manifest || fail=1

step "3/6 samples"
"${PY[@]}" validate-samples || fail=1

step "4/6 validator self-tests"
"${HERE}/tests/run-validator-tests.sh" || fail=1

step "5/6 bounded-by-default static check"
bounded_ok=1
for f in "${HERE}"/fetch-*.sh; do
  # Default mode must be metadata, and --full must be gated by sc_require_full_optin.
  if ! grep -q '^MODE=metadata$' "$f"; then echo "FAIL ${f##*/}: default MODE is not metadata"; bounded_ok=0; fi
  if grep -q -- '--full) MODE=full' "$f" && ! grep -q 'sc_require_full_optin' "$f"; then
    echo "FAIL ${f##*/}: --full path lacks sc_require_full_optin"; bounded_ok=0
  fi
done
if grep -q 'if \[\[ "\$confirmed" != "1" \]\]' "${HERE}/common.sh"; then :; else echo "FAIL common.sh: sc_require_full_optin no longer refuses without confirmation"; bounded_ok=0; fi
if [[ $bounded_ok -eq 1 ]]; then
  echo "bounded-by-default OK (every fetch script defaults to --metadata; every --full path is gated by --confirm-full-download)"
else
  fail=1
fi

step "6/6 no Python bytecode under datasets/"
# The outer parentheses make -print apply to both alternatives.
BYTECODE="$(find "${HERE}/.." \( \( -type d -name __pycache__ \) -o \( -type f \( -name '*.pyc' -o -name '*.pyo' \) \) \) -print)"
if [[ -n "$BYTECODE" ]]; then
  printf 'FAIL bytecode present (a Python call lacks -B or sys.dont_write_bytecode):\n%s\n' "$BYTECODE"
  fail=1
else
  echo "no-bytecode OK (no __pycache__, .pyc or .pyo under datasets/)"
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

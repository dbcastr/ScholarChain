#!/usr/bin/env bash
# Runs every offline self-test of scripts/ (scripts/tests/test-*.sh). Owner: infra-engineer.
# Each test isolates itself (scripts/tests/lib/harness.sh: stub aws and curl first on PATH, no AWS
# credentials, refusal when a real aws or curl would resolve) and never executes a gated
# operational script. Called by scripts/check.sh (gate G9).
#
# Exit codes: 0 every test file passed; 90 a test file failed.
set -euo pipefail
IFS=$'\n\t'
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
failed=0
n=0
for t in "${here}"/test-*.sh; do
  n=$((n + 1))
  printf '==> [script-tests] STEP %s\n' "$(basename "$t")"
  if bash "$t"; then
    printf '    [script-tests] %s PASS\n' "$(basename "$t")"
  else
    printf '    [script-tests] %s FAIL\n' "$(basename "$t")"
    failed=$((failed + 1))
  fi
done
if ((failed > 0)); then
  printf '==> [script-tests] RESULT FAIL %d of %d test files failed\n' "$failed" "$n"
  exit 90
fi
printf '==> [script-tests] RESULT PASS %d test files\n' "$n"

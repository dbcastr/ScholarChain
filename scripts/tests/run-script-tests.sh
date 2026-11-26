#!/usr/bin/env bash
# Runs every self-test of scripts/ (scripts/tests/test-*.sh). Owner: infra-engineer.
# Each test isolates itself (scripts/tests/lib/harness.sh: stub aws and curl first on PATH, no AWS
# credentials, refusal when a real aws or curl would resolve) and never executes a gated
# operational script. Called by scripts/check.sh (gate G9). No test makes an AWS call. All are
# offline except test-terraform-tags.sh, test-terraform-state-machine-kms.sh,
# test-terraform-emr-release.sh, test-terraform-emr-network.sh, test-terraform-ingress.sh,
# test-terraform-scaling.sh, test-terraform-dashboard.sh,
# test-terraform-service-rollback-passrole.sh, test-terraform-course-inputs.sh,
# test-terraform-embedding-provider.sh and test-terraform-neptune-load-only.sh,
# which need registry access for the pinned Terraform
# provider when no cache holds it (it then downloads into a private temporary cache).
#
# It refuses to run while a test-only override variable (SC_T_OVERRIDE_VARS in lib/harness.sh,
# for example SC_T_AWS_CALLS_LIB) is set, even empty: the result must test the repository files,
# never a scratch copy left over from a mutation session (review-report-03 finding 1).
#
# Exit codes: 0 every test file passed; 2 a test-only override variable is set (no test runs);
# 90 a test file failed.
set -euo pipefail
IFS=$'\n\t'
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=scripts/tests/lib/harness.sh
source "${here}/lib/harness.sh"
if ! sc_t_refuse_overrides; then
  printf '==> [script-tests] RESULT FAIL exit=2 a test-only override variable is set\n'
  exit 2
fi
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

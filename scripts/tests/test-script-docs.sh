#!/usr/bin/env bash
# Offline consistency checks between the scripts and the documentation claims about them. Owner:
# infra-engineer. Reads files only (grep); never executes a gated script.
#
#   - check.sh: the header names the one repository path gate G11 creates (the provider plugin
#     cache, Phase 13 review F6), the code's default is that path, and Git ignores it;
#   - the accepted readiness limitation (human decision 2026-11-11, Phase 13 repair 01) is stated
#     in the smoke-test header and scripts/README.md, and the Terraform health check it describes
#     is still /healthz;
#   - the optional approval-record key failure_trigger that the experiment runner reads (Phase 13
#     review F8) is documented in the runner header, scripts/README.md and the record template of
#     infra/terraform/README.md.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate

R="$SC_T_REPO"
check="${R}/scripts/check.sh"
smoke="${R}/scripts/smoke-test.sh"
runner="${R}/scripts/run-experiment.sh"
readme="${R}/scripts/README.md"
tf_readme="${R}/infra/terraform/README.md"

# header <file>: the leading comment block (up to `set -euo pipefail`).
header() { awk '/^set -euo pipefail/ { exit } { print }' "$1"; }

echo "== check.sh: the plugin cache claim (review F6)"
sc_t_grep "the code's default cache is infra/terraform/.terraform/plugin-cache" \
  'TF_PLUGIN_CACHE_DIR="\$\{TF_PLUGIN_CACHE_DIR:-\$\{SC_TF_DIR\}/\.terraform/plugin-cache\}"' "$check"
sc_t_grep "the header names that path" 'infra/terraform/\.terraform/plugin-cache/' <(header "$check")
sc_t_nogrep "the header no longer claims .terraform/ is untouched" "the repository's .terraform/ is not touched" <(header "$check")
if git -C "$R" check-ignore -q infra/terraform/.terraform/plugin-cache/probe; then
  sc_t_pass "Git ignores the plugin cache"
else
  sc_t_fail "Git ignores the plugin cache"
fi

echo "== readiness through the ALB: the accepted limitation is documented"
sc_t_grep "the smoke-test header states the accepted limitation" 'ACCEPTED LIMITATION \(human decision 2026-11-11' <(header "$smoke")
sc_t_grep "the smoke-test header says readiness is inferred" 'readiness is INFERRED' <(header "$smoke")
sc_t_grep "scripts/README.md has the limitation section" '^## Known limitation: readiness through the ALB is inferred' "$readme"
sc_t_grep "the Terraform target-group health check is /healthz, as documented" '^[[:space:]]*path[[:space:]]*=[[:space:]]*"/healthz"' "${R}/infra/terraform/ingress.tf"

echo "== failure_trigger: read by the runner and documented (review F8)"
sc_t_grep "the runner reads failure_trigger" 'r failure_trigger' "$runner"
sc_t_grep "the runner header documents it" '^#[[:space:]]+failure_trigger: <optional; kind failure-recovery only' <(header "$runner")
# shellcheck disable=SC2016 # literal Markdown backticks, not a command substitution
sc_t_grep "scripts/README.md documents it" '`failure_trigger`' "$readme"
sc_t_grep "the record template in infra/terraform/README.md has it" '^[[:space:]]+failure_trigger: <optional; kind failure-recovery only>' "$tf_readme"

sc_t_done test-script-docs

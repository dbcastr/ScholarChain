# Phase 15 agent report 141: infra-engineer, G9 ingress-variable invariant restored and test_build_labels in G12 (work order 117 follow-up to agent-report-139)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- scripts infra | sha256sum` = 1faec34bb400cfae6501f8109e1af2171c9c5dd84705577af3373a5f9fc8c7de.
- scripts/tests/test-experiment-query-set.sh sha256 aa154be95822700858bfcdfc87b93bd0423e81f410bb0d9f18df10c634b71663.
- scripts/lib/experiment.sh has no non-comment occurrence of `TF_VAR_ingress_allowed_cidrs` (grep).
- The experiments diff is unchanged at 5a68dac9…3e80.

STATUS: COMPLETE
OWNER: infra-engineer

## Change (scripts/** only)
- **G9, option (b):**
  - New helper `sc_ingress_address_locations <file>...` in scripts/lib/ingress.sh. It prints `<file>:<line>` for lines holding a whole address from the variable's CIDR entries and never prints an address; longer numbers do not match.
  - `sc_qs_leaks` calls the helper. If the helper is not loaded, it reports `ingress-address-scan:unavailable`, so the scan fails closed.
  - run-experiment.sh sources lib/ingress.sh. The cli-ops library list is updated; ingress.sh makes no AWS call, and the 14 read operations are unchanged.
- **G12:** check.sh `experiment_selftests` runs test_derive.py, then test_build_labels.py (timeout 900, `python3 -I -W error::ResourceWarning`). Both always run, and the gate fails if either fails or is missing. The gate text and scripts/README.md are updated.
- **Tests:**
  - test-ingress-cidrs 151/0 (the invariant unchanged, plus helper cases);
  - query-set 245/0 (plus the fail-closed and no-expansion checks);
  - experiment-lib 146/0, cli-ops 103/0, script-docs 100/0.
  - bash -n and shellcheck clean. Both Python tests pass when run directly.

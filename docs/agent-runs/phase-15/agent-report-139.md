# Phase 15 agent report 139: infra-engineer, scripts/check.sh over the e0 tree (work order 122, prompt-only; FAIL at G9)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

STATUS: FAILED
OWNER: infra-engineer

## Result
- target/check/20261126T215124Z-d21424efd82f/: `==> [check] RESULT FAIL 1 gate(s) failed`.
- **G9 FAIL:** 31 of 32 test files passed; test-ingress-cidrs.sh failed 148/1. Its check (test-ingress-cidrs.sh:613-615) allows only scripts/lib/ingress.sh to expand `${TF_VAR_ingress_allowed_cidrs}`. The new `sc_qs_leaks()` in scripts/lib/experiment.sh expands it (lines 991-992). This comes from the query-set change (work order 117), not the environment. test-experiment-query-set passed 243/0.
- **Other gates PASS:** G1-G8, G10, G11; G12 (test_derive.py, 61 OK).
- **check.sh does not run experiments/tools/test_build_labels.py.**
- The scripts and infra hashes (41eaa331… and test 50c01d44…) were unchanged before and after, so G7-G11 are valid for that state.

## Tree not frozen for experiments/ (explained)
- The experiments diff went from 45e504d9… to 83e1b63d… during the run. The writer was experiment-engineer's review-report-40 fix round, which the orchestrator started while this check was running (an orchestrator sequencing choice).
- So G12's pass does not cover the current derive.py. A new check runs once experiments/ is frozen.

## Routing
- **The G9 repair goes to infra-engineer:** route the leak scan's use of the variable through a helper in scripts/lib/ingress.sh, which keeps the invariant.
- Add test_build_labels.py to check.sh G12.

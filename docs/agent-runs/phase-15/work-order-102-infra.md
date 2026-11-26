# Phase 15 work order 102: infra-engineer, fix review-report-33 minor findings 4-5

Issued by the orchestrator on 2026-11-26. The human prefers fixing minor findings.

## Fixes (scripts/** only)
4. **Retried reads:** sc_experiment_write_through wraps the whole sc_retry, so a failed attempt's partial stdout is concatenated with the next attempt's output. Make each attempt start from an empty `.partial`: either write-through inside the retry, or a retry-aware variant. Keep the success/failure semantics reviewed in review-33. Add a test where the first attempt prints partial output and fails and the second succeeds; the final file must hold only the second attempt's output. Make the claims at experiment.sh:107-109 and run-experiment.sh:96-99 accurate.
5. **policy_actions in test-experiment-cli-ops.sh (128-141):** strip `#` and `//` comments, and HCL `/* */` if simple, before matching actions and effect. Or derive the granted set from the tftest exact-set pin. Add a case where a commented-out action and a commented `effect` must not count.

## Constraints
- scripts/** only. experiment-engineer is concurrently editing experiments/**.
- Do not run scripts/run-experiment.sh or anything gated.
- Run bash -n, shellcheck and the affected scripts/tests.
- Do not run scripts/check.sh; the orchestrator sequences one final check after both work orders.
- No AWS, no commit.
- Report `git diff HEAD -- infra scripts | sha256sum` and the sha256 of the untracked test and fixture files.

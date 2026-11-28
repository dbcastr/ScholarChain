# Phase 16 review report 08: code-reviewer, repair-07 (end-of-phase tooling fix)

Recorded by the orchestrator on 2026-11-28. The verdict and findings are copied exactly; the validation is condensed.

**VERDICT: APPROVE**

## Validation (condensed)
- **Raw directories:** untouched. `git status --porcelain` lists nothing under experiments/*/raw/.
- **Generator hashes:** the reviewer recomputed them with sha256sum, and they match the derived manifests: owner_test_tables 807dc264…e458, answer_audit f8db2235…3da3, perf_tables 73131894…b8b0, factory_metrics 7e033c14…660a, p16common 5257bfcf…3b20 (unchanged).
- **Per item:**
  - owner_test_tables: exactly the 4 SEMANTIC RETRIEVAL rows are relabelled, and the row count is unchanged. The Spark summary diff is the version line only.
  - answer_audit: all 17 claim_support rows keep their values, and only the mean-row interval moved to bootstrap_*. The newly visible Wilson values match abstention_and_validity.csv.
  - perf_tables: the empty-after refusal is at :163-167. The censor line is derived from the data, and the reviewer confirmed it against the raw export (window start 04:24:20Z, first ContainerPending sample 04:34:00Z, value 85). All CSVs are byte-identical.
  - factory_metrics: CADENCE_RE is byte-identical; only the comment and rule text changed. commits_outside_cadence has 41 rows and disclosure_candidates is unchanged. hook_block_candidates changed only in the version token.
  - PLAN.md: only the "Repair 07 changes" subsection was added, and line 758 is unchanged.
- **Tests:** the new tests are meaningful.
- **Refusal:** the guard refused the reviewer's own sha256sum of the derived outputs (a leading `cd`), and the reviewer did not retry. git diff shows that each manifest's output-hash changes match exactly the files whose content changed.

## Findings (copied exactly)
1. minor | experiments/tools/test_owner_test_tables.py:85 (with :117) | Failure input: the class docstring says "Each test fails against test-inventory-v1". But v1 (HEAD owner_test_tables.py:130 and :134) printed the measure table and the k-core caveat for every run. So every assertion in test_spark_summary_keeps_table_and_caveat also passes on v1. | Expected impact: an overclaim about how discriminating the tests are, the same kind this repair fixed in test_factory_metrics (review-report-07 finding 3). The test itself is a valid regression guard. Name it as one, as FactoryV4 now does. | Owner: experiment-engineer
2. minor | experiments/tools/factory_metrics.py:191 | Failure input: the hook_block_candidates.csv `reading` label is built as "matched by the pre-registered phrase lists of " + VERSION. It now says factory-metrics-v5, but the phrase lists were pre-registered in v3 (repair 04), and v5 is wording only. | Expected impact: provenance in a committed derived CSV is attributed to the wrong version, and every wording-only version bump rewrites 16 rows of that CSV. answer_audit.py handled the same problem with a separate RULES_VERSION. The v4 label had the same pattern, so this is pre-existing. Not blocking. | Owner: experiment-engineer

## Orchestrator disposition
- Both findings are accepted as recorded nits and are not repaired. Neither changes a computed value. The human decided (decision-07) to close out the evidence, and another wording-only version bump would rewrite derived files again for no change in content.
- The documentation-engineer write-up will state that the hook_block_candidates phrase lists were pre-registered in factory-metrics-v3.

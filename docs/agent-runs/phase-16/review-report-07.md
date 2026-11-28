# Phase 16 review report 07: code-reviewer, repair-06 (factory-metrics-v4)

Recorded by the orchestrator on 2026-11-28. The verdict and findings are copied exactly; the validation is condensed.

**VERDICT: APPROVE**

## Scope
A read-only review of the uncommitted diff of experiments/tools/factory_metrics.py (v3 -> v4) and test_factory_metrics.py, and of the untracked p16-factory-evidence-r1 derived outputs.

## Validation (condensed)
1. **Cadence rule:** run over all 127 raw subjects, v4 puts 86 in the cadence and 41 outside; v3 put 87 in.
   - v4 is a subset of v3 by construction. The only difference is 4d04d13.
   - All five commits PLAN 7.2 names are listed.
   - Every genuine phase-NN and human-gate commit from phase 00 to phase 16 stays in the cadence, except 7653bae, which has a leading space. v3 also left it outside, and it is flagged for D8.
2. **first_pass_proxy:**
   - It uses p16common.proportion_cells, which is unchanged and hash-matched.
   - Wilson is given only when n>=10, Clopper-Pearson is always given, and rows with n<10 are marked descriptive. This matches PLAN section 1.
   - The reviewer checked the rows by hand.
3. **No other rule changed.**
   - commits_outside_cadence.csv has 41 rows.
   - disclosure_candidates.csv has 329 rows and all are unclassified.
   - hook_block_candidates.csv differs only in the version string.
   - The generator hashes match the working tree.
4. **Tests:** the new tests are meaningful and fail on v3.

## Findings (copied exactly)
1. minor | experiments/tools/factory_metrics.py:366-372 (CADENCE_RULE, and the comment above it), restated in summary.md | The rule text says every other subject, "including ... approval commits", is outside the cadence. Real input contradicts this: 8ecbb5d "phase-15: plan approval 2" and 6b77e8d "phase-15: pipeline approval p15-10k-01" are approval commits that match `phase-\d{2}:` and are in the cadence (the same as v3). | Impact: summary.md suggests every approval commit is listed for the D8 classification when two are not, which is an unsupported documentation claim. Counts and rows are correct. Fix: reword it, for example "approval commits whose subject does not start with phase-NN". | Owner: experiment-engineer.
2. minor (nit) | experiments/tools/factory_metrics.py:3 | The module docstring still begins "Version factory-metrics-v3 (...)" and then describes v4. The VERSION constant (line 86) and all outputs correctly say v4. | Impact: a stale header only. | Owner: experiment-engineer.
3. minor (nit) | experiments/tools/test_factory_metrics.py:175 | The docstring says "Each assertion fails against factory-metrics-v3". Some later assertions would pass on v3 (for example rag reports == "10"), although every test fails on v3 at an earlier assertion. | Impact: wording overclaim only. | Owner: experiment-engineer.

## Risks noted by the reviewer
- PLAN.md:758 (section 7.2) still says "Medium for phases 14-15", while the output label says 14-16. A PLAN footnote would keep the two consistent.
- 7653bae stays in the out-of-cadence list for the human to classify under D8.

## Tests
The reviewer is read-only and did not run them. The observed output comes from experiment-engineer in repair-06: test_factory_metrics has 13 tests OK and fails against v3 (failures=7, errors=1); all 11 Phase 16 self-tests are OK, 159 tests in total.

## Orchestrator disposition
- Findings 1-3 and the PLAN.md:758 footnote are deferred to the end-of-phase tooling fix. That fix already holds review-report-06 finding 1 and the owner_test_tables and answer_audit label fixes. It will re-derive the affected tables under a new generator version, and the raw files will not change.
- Finding 1 matters for the human's D8 reading. The orchestrator tells the human directly that 8ecbb5d and 6b77e8d are approval commits inside the cadence and do not appear in the list.

# Phase 15 review report 41: code-reviewer, confirmation of the review-report-40 fixes (work order 123, prompt-only; APPROVE, 3 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.

- **Scope:** experiments diff 83e1b63d…3019, labels 2e27d191…, manifest cd28d47d…, questions 1aa548d9… (unchanged), build_labels 30324339… (equal to labels.builder.sha256), derive a21b76a6…. labels.inputs equals the on-disk extract-manifest, SHA256SUMS and provenance.

VERDICT: APPROVE

## Verified
- **F1:** every expected_served rule matches GraphStages.scala:
  - rankings are always fetched (291-306); bridge plans add the coauthor top-k; the resolved record is added in every window;
  - team works, direct-coauthor order and the shortest-path edges match;
  - graphLimit and rankingSize match QueryPlanner; the topic and institution filters restrict no graph stage.
  - jq recomputation matches every stored ceiling (q03, q07, q33 1/11; q06 2/13; q09 100/107; q10 1/45; q20 10/17; q21 11/18; q26 0; q27 0.1). The plan-conformant mean is 0.756.
- **F4:** the ties (q05 and q22 with 62; q27 5-way; others) are correct.
- **F5:** probes: RESOLVED identities; q11 has a knownDefect prediction; probes are excluded from all means.
- **F2, F3, F6, F7, F8, F9, F10, F11:** correct. F12's pinned values equal StableIdContractSuite.
- The QUESTIONS NOT SENT banner reads the runner fields.
- **Pre-registration is clean:** questions unchanged; label changes come only from stage code and review-40; no e0 raw directory exists; build_labels is deterministic.
- **No regression:** the d-query-scaling re-derive changes only derived files.

## Minor findings (owner experiment-engineer)
1. **derive.py:3625-3626:** when requests.csv is unreadable but responses.jsonl is fine, the banner says no readable raw file gives the replies. It should say that only the curl exits are unknown.
2. **build_labels.py:346, 602, 792-798:** the `direct-id-probe` rule text omits the `sc-researcher:` filter, and q33 uses the seed key `breadth-id-probe`, which has no RULES entry, but records ["eligible","breadth-subject"]. The stated rules do not fully reproduce the probe choice. Fix the RULES and the rule name, then rebuild labels.json (questions unchanged).
3. **README.md:60:** the e0 status still says "not reviewed".

## Risks
- The GraphStages.scala:260 scaladoc says rankings are fetched only without a named researcher; the code always fetches them. The ceilings follow the code. Doc owner: rag-engineer.
- Empty semantic lists drop out of the means; read semanticEmptyLists alongside them.
- Graph budget truncation; labels are not sha-bound in the runner.

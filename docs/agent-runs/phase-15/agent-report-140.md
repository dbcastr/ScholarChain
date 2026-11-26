# Phase 15 agent report 140: experiment-engineer, review-report-41 minor findings 1-3 (work order 118)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report. The orchestrator verified the fixes directly (no further review round).

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = 5a68dac9972156a0caaeb1a5ee5bfd12493213e745575527b65a32d7c7553e80.
- **Files:**
  - questions.json 1aa548d9…0cc60 (byte-identical)
  - labels.json 560b11c4ce62c72338586544083e1276c99ee0729552517a83c0d0cdad22a42a
  - manifest.json cd28d47d…f858 (unchanged)
  - derive.py 4092c7b3…2fde
  - build_labels.py 5ea47d46…a713
- `build_labels.py --exp-dir experiments/e0-fused-retrieval --check`: "CHECK OK: questions.json and labels.json equal a rebuild".
- test_derive.py OK (61) and test_build_labels.py OK (10).
- labels.json q33 selectionRules = ["eligible","breadth-id-probe"].
- derive.py:3626 holds the "QUERY REPLY COMPLETENESS UNKNOWN: requests.csv curl exits unreadable" wording.

STATUS: COMPLETE
OWNER: experiment-engineer

## Fixes
1. **Distinct banner** when only the requests.csv curl exits are unreadable. "QUERY REPLIES UNKNOWN" remains only when responses.jsonl is unreadable too. Both cases are tested.
2. **Probe rules:** `direct-id-probe` states the `sc-researcher:` filter; a new `breadth-id-probe` RULES entry; q33 records the rule applied. labels.json is rebuilt; questions.json is untouched.
3. **README:** e0 status "reviewed (review-reports 40 and 41), not yet approved or run" in the table and the status paragraph.

d-query-scaling r1 was re-derived (raw unchanged, reproducible). The human's committed inputs are unchanged.

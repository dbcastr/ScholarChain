# Phase 16 review report 11: code-reviewer, re-review of docs/evaluation.md after repair-08

Recorded by the orchestrator on 2026-11-28, condensed. Severities, locations and fixes are kept exactly.

**VERDICT: REQUEST_CHANGES** (3 minor; no major or critical finding open)

## Validation (condensed)
- Finding 1 (major) of review-report-10 is resolved, apart from new finding 1 below. Findings 2-12 and the nit are
  resolved, each checked against its source.
- Finding 10 in its corrected form is verified: regen_files.csv has 112 rows (105 equal by bytes, 7 derived-manifest
  files compared as JSON), including 19 .svg files, all equal. Phase 16 derived directories hold only csv, md and json.
- Regression check: every label confirmed in review-report-10 is still present. Every new number is correct except
  finding 2. 89 links resolve. Confidentiality is clean. No guard refusals.

## Findings
1. minor | docs/evaluation.md:481-483 | The write-up says the human's instruction "is not in any committed file", but
   review-report-10 (Orchestrator disposition) and repair-08.md record it and will be committed with the write-up. |
   After the commit, the write-up would contradict the evidence. Fix: cite both files; say the instruction is recorded
   second-hand by the orchestrator, not as a decision record or in the human's own committed words, and that no
   decision-08 exists. | documentation-engineer
2. minor | :873 | "eight Phase 16 derived sets" should be nine derived directories (eight runs): er-gold,
   repro-regen, spark-known-graphs, rag-benchmark, answer-audit, answer-audit-r1-retrieval, factory-evidence,
   clean-build, deploy-records. | documentation-engineer
3. minor | :127-128 | "Each label comes from one of: human (ER gold, answer ratings, ...)" claims, in the present
   tense, that the ratings came from a human, and :135-141 then says they did not. Fix: introduce the list as
   pre-registered label sources (PLAN.md section 1), or tag the answer ratings as not carried out that way. |
   documentation-engineer

## Orchestrator disposition
All three go to documentation-engineer as repair-09, followed by a re-review.

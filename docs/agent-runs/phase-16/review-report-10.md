# Phase 16 review report 10: code-reviewer, docs/evaluation.md

Recorded by the orchestrator on 2026-11-28. The verdict and findings are condensed, with severities, locations and
fixes kept exactly.

**VERDICT: REQUEST_CHANGES** (1 major, 11 minor)

## Validation (condensed)
- **Numbers:** about 150 checked across sections 0-10 against the run records, derived tables, classifications and
  phase evidence. All match except minor findings 2, 3, 4 and 9.
- **Labels present and correct:** severity undercount (never "medium"); model-classified, not a bound; "0 does not
  mean 0 occurred"; replay not performed; EMR left-censored; the off-repo tally labelled (the window conclusion also
  rests on the committed `--years 2010-2026`); graph failures kept, with the hypothesis marked unverified; f920af1
  unresolved; ratings model-drafted, human-reviewed, zero changes, not combined. The exception is finding 1.
- **Appendix A:** matches the manifest notes, except finding 3. All 85 links resolve. The classifications/ directory
  is still untracked.
- **Confidentiality:** no secrets, account IDs, ARNs or email addresses.
- **Guard refusal:** a `cd <derived dir> && cat ...` was refused ("Command 'cd' is outside the reviewer's read-only
  shell allowlist"). It was not retried; absolute paths were used instead.

## Findings
1. **major** | docs/evaluation.md:123-128 (also :78, :462-471, :519-522, :842-845)
   - PLAN.md:165 reads "No label comes from Bedrock, from the RAG prompts, or from the orchestrator. No LLM rates
     answers." Section 0.4 drops "No LLM rates answers", and line 124 lists the ratings' source as "a human".
   - (a) The write-up never says the procedure departed from the plan, from decision-03 ("the human rates the 33
     answers") and from decision-07 item 4.
   - (b) The manifest notes cite "decision-08", but no phase-16 decision-08 is committed, and the write-up does not say
     so.
   - (c) Section 8 leaves out a same-family threat: the drafter is a Claude agent, and the answers were synthesised by
     Claude Haiku 4.5 (infra/config/scholarchain-config-course.yaml:260). Line 519 uses the draft as corroboration.
   - Fix: quote PLAN.md:165 in full; label the source "model-drafted, human-reviewed"; disclose the deviation and the
     missing decision-08 record; add the same-family threat. Owner: documentation-engineer (the record question is the
     human's).
2. minor | :735-736 | 160 + 171 = 331, not 329, because 2 rows carry both classes. State the overlap.
3. minor | :949 | The manifest notes record "python3 -I experiments/tools/retrieval_tables.py (same raw dir)". Write
   `... retrieval_tables.py experiments/p16-answer-audit/raw/<run_id>`.
4. minor | :733-734 | "v4 and v5 changed wording only" is wrong. Only v5 was wording-only; v4 changed the cadence rule
   and the interval columns (the document's own :860).
5. minor | :285-286 | "agree in every sampled case" overclaims. The crossref/openalex sourceRecordIds check has n = 0.
6. minor | :624-625, :631 | "Latency is set by model synthesis" is causal and uncited. The cost claim compares only two
   estimated components. Cite and qualify.
7. minor | :517 | "abstains instead of answering wrongly" is a counterfactual with no evidence (q14 and q28 served
   claims, 3 of them UNSUPPORTED).
8. minor | :758 | "No guard-ownership refusal was found in committed text" should say "among the candidate lines".
9. minor | :89-90 | Cite the run's config, infra/config/inputs/scholarchain-config-course-10k.yaml:201 (identical
   values), not the local config.
10. minor | :806-807 | "reproducible from the committed raw results" goes beyond the evidence (7 Phase 15 directories
    plus 3 of 12 Phase 16 derivations, plus the ratings re-derive). Also state that no plots exist.
11. minor | :870 | The QueryWorkerSuite cause is UNVERIFIED in PLAN F7. Do not state it as fact.
12. minor | :462-471 | The spec-gate argument sits under Measured. Move it to Interpretation.

Unverified risk, not a finding: the "component 0 is a union" hypothesis (:301-302). Nit: :863 gives one reason where
review-report-09 gives two.

## Orchestrator disposition
- All 12 findings go to documentation-engineer as repair-08.
- On finding 1(b), the human instructed earlier in this session that the decision-08 record and the other lost
  evidence files not be recovered. So no decision-08 record is created. The write-up states that the model draft was
  the human's instruction in the session ("Do the rating for me and then I will double check"), that no phase-16
  decision-08 record is committed, and that the provenance is in the manifest notes and agent-reports 23 and 24.

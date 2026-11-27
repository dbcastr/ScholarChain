# Phase 16 repair 04: review-report-05 minor findings 1-2 (PLAN.md wording)

Recorded by the orchestrator on 2026-11-27.

## Repair
- Trigger: review-report-05 APPROVE, with two minor wording findings in experiments/p16-evaluation/PLAN.md:
  - line 85, "lower bound only";
  - line 760, a test-hooks case count that no tool produces.
- Owner: experiment-engineer. The plan names the change "Repair 05 changes".
- Change: PLAN.md only, edited with the Edit tool. sha256 went from 17d5d0d5… to aa6eb81723b2861ac499940eba277db7da36ce5cb649d997ec70b9aca9f9c30b. No tool or manifest changed, and all 10 manifest sha256 values are as in review-report-05.

## Validation
The orchestrator checked by reading the file. No second code-review round was requested: the change is two wording edits in a plan, with no effect on any computed figure, and review-report-05 allowed the human to accept them.
- PLAN.md:85 now reads "OFFLINE candidate lines for human reading (no bound)".
- The 7.2 row at PLAN.md:760 now ends at "every candidate line in `disclosure_candidates.csv` for the human to read", with no test-hooks count.
- The file's sha256 is aa6eb817… as reported.

## Rerun evidence
agent-report-06 (verbatim below).

## Agent report 06 (experiment-engineer, verbatim)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 16 repair 05. Fix the wording of the two minor findings in review-report-05 (experiments/p16-evaluation/PLAN.md:85 and :760) and add one "Repair 05 changes" line per finding to section 15. PLAN.md only, Edit tool only.

Both findings are fixed in PLAN.md, and no other file changed. All 10 p16 manifests have the same sha256 as before, and so does the rating template.

FILES CREATED: none
FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/PLAN.md (3 edits, all made with the Edit tool)
  1. Section 0 table, group 6 row "ownership violations caught, hooks that prevented unsafe actions": "OFFLINE lower bound only" now reads "OFFLINE candidate lines for human reading (no bound)". The rest of the row is unchanged ("; HUMAN consent for a count-only transcript parser").
  2. Section 7.2 row "Tests or hooks that prevented an unsafe action": I dropped the clause "; plus the synthetic hook regression cases (... case count), which show capability, not occurrence". The cell now ends at "every candidate line in `disclosure_candidates.csv` for the human to read". The reliability cell is unchanged.
  3. Section 15 has a new subsection "### Repair 05 changes (review-report-05 minor findings 1-2; PLAN.md wording only, nothing has run)", placed after the Repair 04 changes and before Appendix A. It has two lines: "Repair 05 change 1 (finding 1, section 0 bound wording)" and "Repair 05 change 2 (finding 2, hook regression case count)".

COMMANDS RUN:
- grep of the FINDINGS section of docs/agent-runs/phase-16/review-report-05.md (read-only)
- sha256sum of PLAN.md and all experiments/*/manifest.* files, before the edits
- Read of PLAN.md lines 78-89, 754-763 and 1128-1173
- grep -n of the PLAN.md headings
- sha256sum of PLAN.md and experiments/p16-*/manifest*.json after the edits, plus a grep for leftover "lower bound only" and test-hooks text

TEST RESULTS: none run. This was a markdown-only change, and sbt check was not run. The Stop hook did not ask for it when this report was written.

VALIDATION RESULTS:
- PLAN.md sha256 before: 17d5d0d51ecfea49491cd014305f757329f97f126081c12fb9915444680b6410
- PLAN.md sha256 after: aa6eb81723b2861ac499940eba277db7da36ce5cb649d997ec70b9aca9f9c30b
- The 10 manifests, identical before and after:
  - 05eeb4a847ac85cd1f470ea101d21603965afcc6f81d382959398d30a43fb941  experiments/p16-answer-audit/manifest.json
  - 146c2a0224fd6f2100ea976f635f1dc18be0323575db0070fc8f2f734fbabd49  experiments/p16-clean-build/manifest.json
  - eb3ad593d3f37a9119fdb52b252386b53852ad8f303585c3976e3ce176432d1a  experiments/p16-deploy-records/manifest.json
  - 63542bd410f41936b983db2d306f3a010819c5ee3a1b1814a17313292813ccdd  experiments/p16-er-gold/manifest.json
  - abe141966e0efe647347a670b5aab897ddfd1f763ca69a88c29363b76a5e8681  experiments/p16-factory-evidence/manifest.json
  - d76330787e693449680e0b3f6ffddd08a86dfe362cb7bd48634e4987c8d4faf6  experiments/p16-graph-integrity/manifest.json
  - 5a9f1414f0757e40b51d6b68153d09f8832649e8d1421935f80ee1d410086fdf  experiments/p16-perf-tables/manifest.json
  - 3971615d1f3073cf0f8269cdd7180c627e6aa644bff8af459112842f58e93ef5  experiments/p16-rag-benchmark/manifest.json
  - 6137d34b743ecda0a269fabff9cfb4fc2685d8cfb46f1d74ac3dc101e266b9bd  experiments/p16-repro-regen/manifest.json
  - c8c9054a5a9aafc3077c29b00293edc5f375a0fc2c24ca21047dccc9fb1e6489  experiments/p16-spark-known-graphs/manifest.json
  - The template is also unchanged: 96cbd7bc6399847668d55b42c0ff854904dc06a231babfd31c35a3367efe1da4  experiments/p16-answer-rating/manifest.template.json
- Leftover grep after the edits: "lower bound only" now appears only inside the repair 05 change 1 line, which quotes the old wording. "test-hooks" appears only at line 1068, inside the historical repair 03 change 1 text that describes the design-discussion phrase list. Neither is a claim that some output exists.

RUN RECORDS: none (no run)
RAW RESULT LOCATIONS: none (no raw results written or touched)
DERIVED RESULTS AND LIMITATIONS: none
COST: USD 0. No AWS or cloud traffic and no gated scripts.
ASSUMPTIONS:
- "Section 15" means the "## 15. Repair 02 changes" section, which already holds the Repair 03 and Repair 04 subsections as ### headings. I added Repair 05 the same way.
- "The 10 manifests" means the ten experiments/p16-*/manifest.json files. The p16-answer-rating template is listed separately.
RISKS:
- PLAN.md's sha256 has changed. Any approval record or later review that pins the previous PLAN.md hash must use the new value.
MANUAL ACTION REQUIRED:
- Approval records that cite PLAN.md should use the new sha256, aa6eb81723b2861ac499940eba277db7da36ce5cb649d997ec70b9aca9f9c30b. The manifest hashes in review-report-05's MANUAL ACTION section are still valid.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the human or code-reviewer confirms that findings 1 and 2 are closed. Then the human writes the approval records against the unchanged manifests, and the runs follow. The usual experiment gate (a reproducible run and immutable raw results reviewed by the human) applies after that.

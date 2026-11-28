# Phase 16 agent report 26: documentation-engineer, evaluation write-up

Recorded by the orchestrator on 2026-11-28, condensed. Values are copied exactly.

STATUS: COMPLETE. OWNER: documentation-engineer. Nothing committed. No figure made.

## Output
docs/evaluation.md (986 lines, untracked). Contents:
- Sections 0 (scope, evidence base, conventions) and 1-7, one per spec group, each split into Measured and
  Interpretation.
- Section 8, threats to validity; section 9, missing data; section 10, negative results.
- Appendix A, reproducibility: the derive commands as recorded, plus replays.
- Link check: 85 relative links, 0 broken.

## Replays (each byte-identical to the committed derived directory, diff -r exit 0)
- ratings_derive.py on p16-answer-rating-r1
- perf_tables.py on p16-perf-tables-r1
- graph_checks.py derive on p16-graph-integrity-r1 (about 13 min, CPU-bound in p16common's term-by-term
  Clopper-Pearson)

Not replayed: the collectors (decision-05), the clean-clone sbt check, er_gold_derive, owner_test_tables,
answer_audit, retrieval_tables, factory_metrics, deploy_records and regen_check. The retrieval_tables.py arguments are
not recorded in its manifest.

## Where the files contradicted or went beyond the work order
1. The work order said decision-08's content is in decision-09. The committed decision-09 does not record that the
   ratings were model-drafted. That provenance is in the committed manifest.json notes and in agent-reports 23 and 24.
   Orchestrator note: the human edited decision-09 before committing it (b21725a) and removed the paragraph on files
   not kept, after instructing that the evidence files not be recovered. The edit is respected and not reverted.
   agent-report-23's sentence that decision-09 "said the change count was not measured" refers to the draft text,
   not the committed file.
2. No committed file records what the drafting step read. The key was committed after the ratings (b21725a after
   034520e), which is consistent with the claim. The write-up reports it as stated, not verified.
3. Graph window 2015-2026 shows more failures than the work order listed: componentSize differs on 19,219 of 23,639
   rows (pass rate 0.186979); partition 1 failing component ID (1,134 computed against 1,132 exported); closure 33,
   degree 14, coreness 49, community size 79; cross-community edges 24,056 computed against 24,088 in the Spark report.
   All are reported. bridgeScore: 5,382 of 28,347 differ, agreement 0.810139.
4. decision-01 D5 says "lower bound"; PLAN.md "Repair 04 changes" and decision-10 say no candidate count is a bound.
   The write-up follows the later text and flags the conflict in section 0.2.
5. The phase repair-NN numbers differ from PLAN.md's "Repair NN changes" numbers, and PLAN has no "Repair 06 changes"
   subsection. "factory-metrics-v3 (repair 04)" is read as PLAN "Repair 04 changes".
6. The factory tables are as of run commit 2ef2b6f, when phase 16 had 6 review reports; 9 exist now. Stated.
7. The clean build checked out 1fe6f30 (the Phase 15 gate commit). Stated.
8. The window coverage was also tallied from the human's off-repo export (graph-nodes part files whose sha256 equals
   the run record): 10,633 Works, years 2010-2026 only; 2,348 in 2010-2014 and 8,285 in 2015-2026. Labelled as not
   part of any committed table.

## Guard refusals (quoted in the agent report; none retried)
1. Python reading a raw checks.jsonl was refused as a raw write ("Raw experiment results are immutable after
   collection..."). The file was then read with the Read tool.
2. awk combined with `ls docs/agent-runs/phase-16/` was refused ("docs/agent-runs/** is human-owned phase
   evidence..."). The files were then read with the Read tool.
3. A for-loop with `[ -f "$f" ]` was refused (dynamic command word).
4. Python with a regex containing `'\$'` was refused (dynamic command word). A literal grep was used instead.
5. `ps ... | grep -v -E 'grep|bash -c'` was refused ("'bash -c' has no command string").

Orchestrator disposition: accepted. All five are read-only over-blocks of the class decision-04 records. The routes
taken (the Read tool and literal commands) are reads within the agent's permissions, and nothing was written outside
docs/evaluation.md.

## Open questions raised by the agent
- Should the graph-window inconsistencies, the bridgeScore disagreement and the window labels go to spark-engineer?
  Orchestrator: not in Phase 16. They are recorded as found (the earlier instruction), and listed for the human gate
  as follow-up candidates.
- The slow Clopper-Pearson computation affects replay time, not values. Recorded only.

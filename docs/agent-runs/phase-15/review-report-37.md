# Phase 15 review report 37: code-reviewer, confirmation of the review-report-36 fixes (work order 114, prompt-only; APPROVE, 1 minor finding)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.

- **Scope:** diff 961992e6…72a9 and manifest 3dba8acdc2cb4ff6d0ef1c7f604c43e1a889c064da55384e21b40771d02217dd, both confirmed before and after. Deploy 13 outputs 22a4ef3e…c0ab match the README.

VERDICT: APPROVE

## Confirmed fixed (against raw r1 requests.csv and the derived summary.md)
1. **Conditional quota bound:**
   - the 6,009 ms sample (level 4, client 3, seq 2; the run minimum) and the level-1 and level-2 warm-up sequences are correct;
   - margins of 394, about 206, 99 and 9 ms;
   - retry inequality s < 2.45 s at the p50 and < 5.1 s at the minimum;
   - cost USD 1.42 for 120 queries.
2. **Low-alarm limit:** 30/L ≥ 3.6 only while L ≤ 8.333 s; every minute is below 3.6 only from L ≥ 8.571 s; ALARM is possible at load end from about 10.5-11 s. Scoping the claim rather than narrowing the window is sound: it only moves desired 1 earlier, and target tracking blocks scale-in during the load while L ≤ 12 s.
3. **d-query-load rows** record r1 as SUCCEEDED (32/32, 0 throttles, USD 0.378, 5e75148).
4. **History:** step 6 of the step-1f section is unchanged from HEAD, with a labelled work order 112 annotation. The current checklist is complete, and its field names exist in derive.py.
5. **Timing:** "6-8 min" is correct, and so are the other timing figures.
- **Manifest:** parameters unchanged ([1], 120, 0, 60, 25; bound 12; max 45); notes 1,993 characters, printable ASCII with no forbidden patterns, consistent with the README, nothing stronger than the evidence.

## Minor finding (owner experiment-engineer; documentation only, no effect on the run)
- **README:449 (with :459, :468):** the banner says the options table "still applies unchanged". Row (ii) and the recommendation still describe 2 clients, 6-8 calls per minute and USD 1.50. Mark those columns and wording as step 1e; keep "still applies" for target 4 and the infrastructure change.

## Risks
- Stale rows outside this scope, already present before: README:12 (A "Runnable once…", although A r1 is committed in d2eaf76); :39 and :101-105 (F "Runnable now", although F r1 is committed in dd278e8); :208-212 (the work order 86 order lists rebinding and d-query-load as future).
- Carried forward:
  - the tokens-per-minute quota is unverified;
  - quota behaviour at exactly 10 calls per 60 s has not been observed;
  - a cold start of the second task.

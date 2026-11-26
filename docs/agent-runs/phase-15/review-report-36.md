# Phase 15 review report 36: code-reviewer, d-query-scaling 1-client manifest version (work order 113, prompt-only; APPROVE, 5 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.

- **Scope:** diff 1ef482d5…03db3 and manifest 9b574036…b725, confirmed before and after. The previous blob is 83e4ec0c…38a4. r1 summary.md 50241329…c72b and outputs 22a4ef3e…c0ab match.

VERDICT: APPROVE

## Verified
- **Schema** (experiments.sh:153-210, by hand): the cost of 1 × 120 × 0.10 is exactly 12.0, not above the bound; notes are 1,994 characters.
- **Arithmetic** recomputed from r1 level-1 requests (6859, 6631, 6400, 6394, 6255, 6265, 6099, 6978): p50, min, max and mean, calls per minute, the 10-in-60-s rule, the margins and the retry inequality are all correct.
- **Retry rule:** maxWorkflowRetries 2, so up to 3 calls. Retries are immediate while the time left is at least the last attempt's latency (ModelPort.scala:642-664, 717-736). Throttles are Transient and retryable. The deadline is 21 s.
- **Scale-out and no-scale-in at r1 latency** hold against the observed alarms. The tail-cut rule (run-experiment.sh:361, 828-832) cuts only if the load exceeds 19 min (L > 9.5 s). The timing table and cost (USD 12 bound, about USD 1.42 expected) are correct.
- **No answer cache:** replay only with an Idempotency-Key, which the runner never sends. Responses are no-store. r1 made 32 invocations for 32 answers.
- **No other limiter:** the model-call limiter of 8 is not reached by 1 client; there is no API rate limit or WAF rule.
- **derive v12 flag:** minutes above 8 will raise SYNTHESIS CALLS ABOVE THE DESIGN BOUND; the README explains it (:594-599, :1524-1525).

## Minor findings (owner experiment-engineer)
1. **README:34, :575-578 and the notes:** the margin uses only r1's level-1 minimum. r1 also has a 6,009 ms sample (level 4) and a downward warm-up trend at levels 1 and 2. "At most 10 per 60 s" at line 34 is unconditional; make it conditional and add both facts.
2. **README:613-617 against the go window at :646-648:** "the low alarm cannot fire during the load" holds only while L <= about 8.3 s (at 2 tasks, per task >= 3.6). Between 10 and 12 s the low alarm can be in ALARM at load end, which moves desired 1 earlier. Name the limit or scope the claim.
3. **README:38 and :201:** the d-query-load rows still say "Blocked until the services are rebound", although r1 SUCCEEDED (5e75148).
4. **README:1514-1525:** step 6 was rewritten inside a superseded history section, and step 5 there still says level-2 p50. Move the derived-summary checklist into the current section; restore or label step 6.
5. **README:636:** "about 5-7 min after running 1" should be 6-8 min (5-7 is from the tail end at 37.8).

## Risks
- **Request AlarmLow state at the first check was OK.** Resolved by the orchestrator: a re-read at 18:49:43Z found it in ALARM since 18:40:16Z (precondition-check-d-query-scaling.md).
- **Tokens-per-minute quota** unverified; this run asks for 25% more calls than r1.
- A cold start of the second task could cause slow first requests or an abstention.
- derive's flag text could be misread without the README.
- The question comes from graph.windows in the committed configuration, so it is unchanged only while that file is unchanged.

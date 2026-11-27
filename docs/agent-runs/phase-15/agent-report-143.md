# Phase 15 agent report 143: experiment-engineer, experiment e0-fused-retrieval run e0-fused-retrieval-p15-10k-07-r1 (work order 126, prompt-only; SUCCEEDED)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- **Before the run:**
  - the tree was clean at HEAD a5942f2, which holds only experiment-approval-e0-fused-retrieval-p15-10k-07-r1.md;
  - its parent is git_sha 495e374;
  - manifest cd28d47d… and questions 1aa548d9… match;
  - the experiment key, base URL, AWS_PROFILE and TF_VAR_ingress_allowed_cidrs were present.
- **After the run:**
  - raw run-record.json sha256 98e4d428b4b86fd6bc3bc292389e3da95c577fc6e4c08367a617630142de00b5;
  - derived summary.md sha256 c9c0d208946bab9416fb866087844416e07a4c3f267ac95f1a0de468f307c9b6;
  - summary.json completeness: questionsSent 33, queryComplete 33, explainComplete 33;
  - 12 LOW_CONFIDENCE lines in each of responses.jsonl and explain.jsonl;
  - only the two new untracked directories are present.

STATUS: COMPLETE
OWNER: experiment-engineer

## Run
- **Command:** a single background tool call: `scripts/run-experiment.sh --manifest experiments/e0-fused-retrieval/manifest.json --approval-record docs/agent-runs/phase-15/experiment-approval-e0-fused-retrieval-p15-10k-07-r1.md --outputs-file reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json`.
- **Result:** exit 0, `RESULT PASS … collectionErrors=0`. 33 of 33 sent; 218 evidence reads, all HTTP 200; leak scan clean.
- **Window:** 23:39:31Z-23:55:19Z (15 min 48 s).
- **Derive:** derive.py v13 (4092c7b3…); the re-derive was byte-identical. The only banner is the QUERY SET line: no INCOMPLETE, NOT SENT or MISMATCH banner.
- **Graph run served:** run-ae9b974a… with graph-metrics-v1, matching the labels (0 mismatches).
- **Cost:** Bedrock 22 invocations, 239,767 input and 26,877 output tokens, about USD 0.374 against the 3.3 bound. No throttle datapoints; peak 3 calls per minute. Haiku 4.5.

## Measured (31 non-probe questions; mean, bootstrap 95% CI, n)
| Metric | Mean | 95% CI | n |
|---|---|---|---|
| abstentionCorrect | 0.419 | 0.258-0.581 | 31 |
| planExact / planOperationsExact | 1 | 1-1 | 31 |
| identityCorrect | 0.40 | 0.20-0.60 | 20 |
| graphSetPrecision | 0.641 | 0.410-0.864 | 14 |
| graphSetPrecisionRelative | 0.993 | 0.979-1 | 13 |
| graphServedConformance | 0.578 | 0.375-0.75 | 24 |
| graphSetRecall | 0.458 | 0.265-0.642 | 26 |
| graphSetRecallWithOmitted | 0.465 | 0.273-0.654 | 26 |
| semantic P@5 | 0.178 | 0.089-0.267 | 9 |
| semantic P@10 | 0.10 | 0.044-0.167 | 9 |
| semantic MRR | 0.667 | 0.333-1 | 9 |
| semantic nDCG@10 | 0.659 | 0.333-0.985 | 9 |
| topNExactOrder | 0.714 | 0.429-1 | 7 |
| pathCorrect | 0.333 | 0-1 | 3 |
| claimSupport | 0.854 | 0.662-1 | 13 |
| identifierPrecision | 0.936 | 0.813-1 | 17 |
| identifierRecall | 0.48 | 0.31-0.67 | 25 |
| numericAccuracy | 1 | 1-1 | 5 |

- **Outcomes:** 12 answered, 21 abstained.
- **Counters:** semanticEmptyLists 17; evidenceLinesNotJudged 0; graphRunMismatches 0.
- **Probes:**
  - q11 abstained ("could not read ('sc-researcher')"): the decision-21 prediction **held**.
  - q33 answered: identity correct, precision equal to its ceiling, recall 1.
- **Latency:** p50 4,473 ms, p95 19,432 ms, max 21,139 ms over 30 of 33 replies (3 negative wall-clock values excluded). LOW_CONFIDENCE abstentions took 0.2-1.2 s; synthesized answers 3.6-12.8 s.

## Poor questions (measured reasons)
1. **Identity LOW_CONFIDENCE, below the 0.90 threshold** (12 non-probe questions: q08, q09, q10, q12, q13, q15, q17, q18, q21, q23, q24, q29; confidences 0.23-0.89).
   - Each lists exactly one candidate per name, and it is the labelled researcher.
   - This explains every zero in direct-collaboration and temporal-change, plus q12/q13 (paths), q15, q17, q18, q21 and q29.
2. **Synthesis failed closed after correct graph retrieval:**
   - q04 and q05: graph precision and recall 1, top-N correct; 2 attempts hit max_tokens 2048 (INVALID_OUTPUT), and the deadline stopped retries.
   - q25: 3 attempts, SCHEMA_TOO_LONG@$.summary.
   - q27: SCHEMA_TOO_LONG@$.missingEvidence[*], then the deadline.
3. **q14 (no-path control):** the Neptune depth-6 path query returned UnsupportedOperationException (HTTP 400). All 3 claims VERIFIED (component sizes 19,225 and 3; different components), but MODEL_ABSTAINED. pathCorrect true; abstentionCorrect false against the label.
4. **q28:** MODEL_ABSTAINED. 3 claims UNSUPPORTED: 8 names not in the evidence, and the verifier read "Technical" and "Munich" as person names.
5. **q19:** claim 2 UNSUPPORTED (a count not bound to CROSS_COMMUNITY_COAUTHORS); COMMUNITY_RECORDS_UNAVAILABLE.
6. **q20:** precision 0.533 against a ceiling of 0.588; 12 items omitted by the budget; semantic 0/5; COMMUNITY_VIEW_PARTIAL issues.
7. **q26:** precision 0 against a pre-registered ceiling of 0 (the topic filter does not restrict rankings).
8. **q30:** claim support 0.6.
9. **q03, q06, q07, q33:** low raw precision, each equal to its ceiling.

## Limitations
- 3 negative latency values (wall-clock `date -u +%s%3N`, experiment.sh:640) are silently excluded from the percentiles.
- No per-category CIs; no aggregated semantic Hit@K (per question, RR > 0).
- n = 33 in a single run; labels measure serving fidelity against the same Spark run; semantic Recall is not measured; Bedrock metrics are account-scoped (they matched explain exactly).

## Follow-ups (not changed in this run)
- infra-engineer: a monotonic latency clock in the query-set runner.
- experiment-engineer: report excluded latency rows in derive; a semantic Hit@K aggregate.
- storage-engineer / rag-engineer: the q14 depth-6 openCypher HTTP 400.
- rag-engineer: synthesis max_tokens and schema-length failures; the identity confidence threshold's effect on single-candidate names. These are measured facts, not tuned.

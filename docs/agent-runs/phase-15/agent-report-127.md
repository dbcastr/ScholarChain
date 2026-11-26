# Phase 15 agent report 127: experiment-engineer, experiment D query load, run d-query-load-p15-10k-07-r1 (work order 111, prompt-only; SUCCEEDED)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- **Before the run:**
  - the tree was clean at HEAD 7ff939d, which holds only experiment-approval-d-query-load-p15-10k-07-r1.md;
  - its parent is git_sha dd278e8;
  - the manifest hash e3132b9c… matches;
  - SCHOLARCHAIN_EXPERIMENT_API_KEY was set and equal to the smoke-test key, and SCHOLARCHAIN_API_BASE_URL was set and equal to deploy 13's api_base_url (checked by comparison, never printed).
- **After the run:**
  - raw run-record.json sha256 07ff9511076f30c37190112cc15d412ac55920bd3f5ffbe04d0e06e49ce439b1;
  - derived summary.md sha256 50241329f6278c4345a9647a60c0cc90ddc12cd5b1403bd644d629433a6bc72b;
  - only the two new untracked D-load directories are present.

STATUS: COMPLETE
OWNER: experiment-engineer

## Run
- **Command:** a single background tool call: `scripts/run-experiment.sh --manifest experiments/d-query-load/manifest.json --approval-record docs/agent-runs/phase-15/experiment-approval-d-query-load-p15-10k-07-r1.md --outputs-file reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json`.
- **Result:** exit 0, SUCCEEDED, collectionErrors 0. Window 18:14:55Z-18:23:39Z.
- **Derive:** derive.py v12; the re-derive was byte-identical.
- **Principals:** queries ran under API principal `smoke-test` (the human chose to reuse the key). The AWS caller was IAM `user/ScholarChain` (decision-17 fallback).
- **Question:** "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?", SYNC, client timeout 25 s.
- **query-api:** 1 task; autoscaling 1-2, request target 4 per task per minute, CPU target 60.

## Measured
| Level | Requests | 200 | Errors | Abstained | p50 ms | p95 ms | Max ms | Mean ms | req/s |
|---|---|---|---|---|---|---|---|---|---|
| 1 | 8 | 8 | 0 | 0 | 6394 | 6978 | 6978 | 6485.1 | 0.153 |
| 2 | 8 | 8 | 0 | 0 | 6369 | 6700 | 6700 | 6455.3 | 0.306 |
| 4 | 8 | 8 | 0 | 0 | 6750 | 7589 | 7589 | 6871.6 | 0.552 |
| 8 | 8 | 8 | 0 | 0 | 7290 | 7776 | 7776 | 7304.1 | 1.029 |

- **Requests:** 32 out, 32 HTTP 200, 32 answered; 0 abstentions, 0 client retries.
- **Bedrock** (Haiku 4.5): 32 invocations, 182,912 input and 39,008 output tokens; no throttles, client errors or server errors.
  - At most 8 invocations per minute.
  - InvocationLatency p95 at most 5,771 ms.
  - BEDROCK QUOTAS line: L-CCA5DF70 = 10. No BEDROCK THROTTLED line and no ABSTENTIONS line.
- **query-api:** desired and running 1 throughout; no scale events. 4 minutes were above target 4, but never 2 in a row, so there was no scale-out. CPU at most 7.19%, memory about 28%.
- **ALB:** 32 requests, no target 4XX or 5XX. TargetResponseTime p50 6.29-6.91 s by level.
- **Other services:** SQS and DynamoDB idle with no throttles. Neptune had 0 requests (the ranking question reads DynamoDB and S3 Vectors).
- **Cost:** Bedrock estimate USD 0.378 (list prices), against the 3.2 bound. Voyage query embeddings were not metered.

## Interpretation (agent, labelled)
- Answered latency is about 6.4 s, well below the 15.8 s assumption (Phase 14, Titan, sample corpus) that sized d-query-scaling.
- **d-query-scaling go condition NOT met** (experiments/README.md:559-562 requires a level-2 answered p50 of 15 to about 20 s; measured 6,369 ms). At 6.4 s, 2 closed-loop clients would make about 18 calls per minute, above the Haiku quota of 10. A change is a new manifest version and a human decision.
- Latency rises modestly at levels 4 and 8 (p50 +0.4 s and +0.9 s) on one task, with no errors.

## Limitations
- 8 samples per level, so p95 and p99 are about the maximum.
- Bedrock metrics are account-wide.
- Synthesis retries are inferred from invocations equal to answers, not counted.
- Neptune and vector latency are not measured (G10).
- The per-target rate is RequestCount divided by running tasks.
- The experiment-operator role was not used.

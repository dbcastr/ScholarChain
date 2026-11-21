# Phase 15 agent report 05: experiment-engineer, step 1c (example deletion and Bedrock quotas)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report. (agent-report-04.md is reserved for the infra-engineer repair 01 report.)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 15 step 1c. (1) Delete experiments/example-query-load if nothing references it. (2) Re-assess D against the Bedrock quotas in decision-02, recommend (a) a quota increase or (b) smaller manifests, and put the quota facts into the affected manifests and experiments/README.md. (3) Re-run the derive self-test if the tools changed. No AWS calls, no runs, no commits; writes only under experiments/**.

Summary:
- I deleted example-query-load; it was safe to delete.
- At the current Haiku quota of 10 requests per minute, neither D manifest measures what it is meant to measure.
- An answered query makes exactly 1 Haiku call, and the scale-out needs more than 10 requests per task per minute. So no manifest that stays under 10 calls per minute can trigger the scale-out.
- Recommendation (a): the human raises L-CCA5DF70 to 50. The D parameters and the accepted bounds are unchanged.
- Correction to my step 1b report: operations.maxConcurrentLlmCalls is not enforced anywhere in the runtime code.

FILES CREATED: none.

FILES MODIFIED (all under experiments/):
- DELETED /home/daniel/Projects/ScholarChain/experiments/example-query-load/manifest.json, and its directory. git shows ` D`.
- /home/daniel/Projects/ScholarChain/experiments/d-query-scaling/manifest.json (sha256 53cd31ee…). Notes only (1850 characters): the quota facts, a run precondition (L-CCA5DF70 at least 30), what a run at 10 would mean, and the maxConcurrentLlmCalls wording removed. Parameters and the bound are unchanged.
- /home/daniel/Projects/ScholarChain/experiments/d-query-load/manifest.json (8e62a863…). Notes only (1839 characters): the quota facts, the precondition, and the correction that level 16 makes 16 concurrent Haiku calls, not 8. Parameters and the bound are unchanged.
- /home/daniel/Projects/ScholarChain/experiments/c-embedding-backlog/manifest.json (a121cf62…). Notes only (1841 characters): the Titan V2 quotas, which cannot be raised (L-26C560CE 60 requests per minute, L-DE641971 300,000 tokens per minute).
- /home/daniel/Projects/ScholarChain/experiments/README.md (b85f5c82…):
  - new section "Bedrock quotas and experiment D (step 1c)";
  - the maxConcurrentLlmCalls correction;
  - R3 updated, and new risks R5 and R6;
  - the quota check added to execution step 5;
  - the example-query-load row removed, and its section rewritten as a deletion record.
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py (21053622…). Generator version is now v3.
  - New output bedrock_per_minute.csv: per minute, ALB requests, client completions, client p50, Bedrock invocations and Bedrock throttles.
  - bedrockSynthesis gains maxInvocationsPerPeriod, maxThrottlesPerPeriod and periodsWithThrottles.
  - summary.md opens with "BEDROCK THROTTLED: ..." when InvocationThrottles > 0.
  - queryLoad.notMeasured now lists abstentions.
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py (56c61a86…): new test test_bedrock_throttles_flagged_per_minute, and assertions added to the scaling test.

COMMANDS RUN:
- Read-only searches, each in its own call:
  - `grep -rn "example-query-load"` over the whole repository;
  - a grep for partial names and globs over scripts, infra, docs, build.sbt, project, packaging, tests, modules, README.md, CLAUDE.md, .claude, datasets, load-tests, prompts and reports;
  - `grep experiments/` in scripts/tests, build.sbt, project and .claude/hooks;
  - a grep for globs or find over experiments in scripts and infra;
  - find and git ls-files on the example directory.
- `rm experiments/example-query-load/manifest.json && rmdir experiments/example-query-load`.
- Read-only source inspection with sed -n, grep and the Read tool: ModelPort.scala, Synthesis.scala, CollaborationWorkflow.scala, Evidence.scala, SemanticContextBuilder.scala, AwsClients.scala, BedrockEmbedder.scala, AwsRuntime.scala, Composition.scala, Faults.scala, the course config, the Phase 14 deployment report, and the header of run-experiment.sh.
- `scripts/run-experiment.sh --validate-manifest` three times, each in its own call.
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`.
- The guard refused two commands, and I did not retry variants:
  - a grep whose file list named the runner script together with a regex;
  - a `sed -i` whose replacement contained `$/`.
  I used the Read and Edit tools instead.
- No AWS, terraform, sbt or pipeline commands.

TEST RESULTS: `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` gave "Ran 17 tests in 0.218s / OK" (16 before). The new test covers:
- 6 throttles reported in 1 period;
- the exact rows of bedrock_per_minute.csv;
- the BEDROCK THROTTLED line in summary.md;
- abstentions counted as 0 errors;
- no warning when the throttle series is empty (missing data, not zero).
sbt check was not run: only experiments/** changed, which is outside the test-gate pattern, as in steps 1 and 1b.

VALIDATION RESULTS (exact output):
- `==> [run-experiment] STEP validate manifest (offline)` / `==> [run-experiment] RESULT PASS manifest experiments/d-query-scaling/manifest.json is valid (kind query-load); validation only, nothing was run`
- The same lines with RESULT PASS for experiments/d-query-load/manifest.json (kind query-load).
- The same lines with RESULT PASS for experiments/c-embedding-backlog/manifest.json (kind embedding-backlog).

TASK 1: example-query-load
Deleted. References checked:
- Outside experiments/, the only matches are history under docs/agent-runs/phase-13/ and docs/agent-runs/phase-15/. The work order excludes these.
- Inside experiments/, only README.md referred to it, and I updated it.
- No matches in scripts/tests/**, other scripts, infra/**, docs/** outside agent-runs, build.sbt, project/**, packaging/**, tests/**, modules/**, README.md, CLAUDE.md, .claude/**, datasets/**, load-tests/**, prompts/** or reports/**.
- The runner's only scan of experiments/ is `find … -path '*/raw/*' -name run-record.json`. The directory held only manifest.json, with no raw/.
- It was tracked (f5140ff), so the human's commit records the deletion, and history keeps the file.

TASK 2: BEDROCK QUOTAS
Which quota applies:
- The model is `us.anthropic.claude-haiku-4-5-20251001-v1:0`, a US geographic cross-region profile. It counts against L-CCA5DF70 (10 requests per minute, adjustable).
- The global quotas (L-E5084BBA) cover `global.` profiles, which are not used (inference).

Bedrock calls per SYNC query (source and Phase 14 smoke evidence):
- Haiku synthesis:
  - It is the only model call site: one StructuredCaller, inside AnswerSynthesisAgent.
  - At most 3 attempts (maxWorkflowRetries 2 + 1).
  - A retry starts only while the time left before the 21 s deadline is at least the last attempt's latency. After an 11.7 s attempt about 7.5 s are left, so an answered query makes exactly 1 call. The smoke run showed Invocations 1 and no throttles.
  - SDK retries are disabled (AwsRetryStrategy.doNotRetry).
- Claim verification: 0 Haiku calls. It is deterministic; ClaimVerifier and the config comment say verificationModel is not invoked.
- Titan question embedding: 1 call (SemanticContextBuilder.retrieve).
- On throttling:
  - A throttled attempt fails in milliseconds and is retried at once, without backoff, up to 3 attempts.
  - If all fail, the workflow writes an audited abstention, MODEL_TRANSIENT, returned as HTTP 200. The workflow breaker does not count it as a failure.
  - A Titan throttle only drops the semantic context (SEMANTIC_UNAVAILABLE).

Demand against 10 per minute, with every query answered:
- d-query-scaling: 19 per minute at 15.8 s, 25 at 12 s.
- Sweep level 1: 3.8 per minute. This fits.
- Levels 4, 8 and 16: 16 calls each within about 64 s, 40 s and a few seconds. None fits.
- A scale-out needs at least 33 requests over 3 consecutive minutes. The quota allows 30 answered calls in that time. So no manifest that stays under 10 calls per minute can trigger it.

Does the ALB rate still drive the scale-out when Bedrock throttles? Yes, probably, but the data then means something else:
- The clients are a closed loop. Throttled queries return in about 3-4 s (UNVERIFIED estimate), so the request rate rises to about 50 per minute.
  - Arithmetic: 300 client-seconds per minute, minus 10 answers x 15.8 s, leaves about 142 s, which is about 40 abstentions at 3.5 s each.
- The 120 requests then last about 2.4 minutes. That still puts more than 10 requests into 3 consecutive one-minute datapoints, so a scale-out is still likely. The margin is thin, and the alarm shape is UNVERIFIED.
- What the data would then mean:
  - Latency would mix 15.8 s answers with about 3.5 s abstentions. p50 falls as load rises, so it measures the quota, not capacity.
  - The error rate would be about 0, because requests.csv stores only the HTTP status and the queryId.
  - Throughput would be inflated by the fast abstentions.
  - The second task adds no answer capacity, because the quota is account-wide.
  - Titan would see about 50 embeddings per minute, against a limit of 60 that cannot be raised.
- derive v3 now flags this case (BEDROCK THROTTLED, bedrock_per_minute.csv).

Recommendation (a):
- The human requests L-CCA5DF70 (Cross-region model inference requests per minute for Anthropic Claude Haiku 4.5, us-east-1) raised to 50.
- 30 is the minimum: it covers the 19-25 per minute of the scaling run and the 16 calls within a minute of sweep levels 4-16.
- 50 is 2 x the 25 per minute peak.
- Tokens need no change: 50 x (24,000 + 2,048) = 1.3 million per minute, under the 5 million of L-58BE175A.
- Titan fits once queries are answered (19-25 per minute, under 60).
- The D bounds are explicitly unchanged: USD 6.40 and USD 12.00. No parameter changed.

If the increase is refused, the README describes two fallbacks. I did not create either as a manifest, so neither can be approved by mistake:
- (b1) A sweep of levels 1, 2, 4, 8 x 8 requests: at most 8 calls per level, bound USD 3.20.
- (b2) Run d-query-scaling as it is, and report it as a scale-out under throttled load.
A request target lowered to fit the quota would be an infrastructure decision for infra-engineer and the human, not experiment tuning.

RUN RECORDS: none; no experiment ran.
RAW RESULT LOCATIONS: none.
DERIVED RESULTS AND LIMITATIONS:
- No derived results, because there are no runs.
- derive v3 cannot tell abstentions from answers (R5). It can only flag the periods with throttles, and the AWS/Bedrock series are account-wide.
COST: USD 0 this step. The expected D cost is unchanged (about USD 0.80 and USD 1.50 of Bedrock). A quota increase request is free.

ASSUMPTIONS:
- A throttled query ends in about 3.5 s: about 1.8 s before synthesis (deploy-4 note in the config) plus the audit and answer writes.
- Bedrock enforces the limit per minute, with an unknown burst allowance.
- Throttled calls are neither billed nor counted against the quota (UNVERIFIED).
- The quota listing was partial (NextToken present), but the profile in use maps to the cross-region quota that was read.

RISKS:
- R5 (infra-engineer, runner): requests.csv records no abstained flag or abstention code. Abstentions are HTTP 200, so the ok counts and ok latencies of D include them at any quota (MODEL_TRANSIENT, or the 21 s deadline at sweep level 16). Suggested change: record the response's abstained flag and code per request.
- R6 (rag-engineer or service-engineer; domain-engineer owns the contract): operations.maxConcurrentLlmCalls (8) is parsed in core ScholarChainConfig.scala:379/388, but no main code in modules/rag or modules/services reads it. Concurrent Haiku calls per task are bounded only by the query dependencyConcurrency of 16. This corrects my step 1b report 03, which relied on the limit of 8. The owner should enforce it or document it as unused.
- AWS may take days to grant the increase, or refuse it.
- The run record does not capture quota values, so the human should record the confirmed value in the phase evidence. A runner read of GetServiceQuota would be an optional change for infra-engineer.
- R1 (CPU-policy scale-in during the load) and R4 (the p95 alarm at level 16) still stand.

MANUAL ACTION REQUIRED:
- The human requests the L-CCA5DF70 increase to 50 in us-east-1 through Service Quotas. It is a write, so the human does it; no agent may.
- Before approving either D run, the human confirms read-only that the value is at least 30.
- Keep embed-work idle during D.
- Commit the deletion and the experiments/** changes with the cycle-1 change set.
- If the increase is refused, choose b1 or b2.

BLOCKED-ON OWNER: none for this step. R5 (infra-engineer) and R6 (rag-engineer, service-engineer or domain-engineer) are findings for the orchestrator to route; they do not block this step.
BLOCKED-ON EVIDENCE: none.
NEXT GATE: the human reviews and commits the manifests and tools, and resolves the quota. After that: a reproducible run and immutable raw results, reviewed by the human.

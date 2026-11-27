# Phase 16 review report 01: code-reviewer on experiments/p16-evaluation/PLAN.md (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only adversarial review of experiments/p16-evaluation/PLAN.md (Phase 16 step 1 feasibility and gap plan, experiment-engineer). Checked against docs/agent-runs/phase-16/prompt.md, work-order-01-experiment.md, spec lines 2071-2139, experiments/README.md, the committed raw and derived results, and Phase 15 decisions 16 and 18-22.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: read-only only (Read, ls, find, grep, sed -n, jq, git log/rev-parse, sha256sum on cited inputs). No sbt, no AWS, no gated script. One `for` loop was refused by the reviewer guard; I did not retry it and used single commands instead.
TEST RESULTS: not run (the reviewer is read-only). I did not re-observe the plan's `sbt check` results (run 1 FAILED, run 2 PASSED). I did confirm that QueryWorkerSuite.scala:450 is the assertion named in F7.
VALIDATION RESULTS (checked independently, all confirmed):
- All 18 sha256 values in Appendix A match the files. This covers questions, labels, manifest, the 7 run-records, the A spark-run-report, the export _manifest, SHA256SUMS, the ER labels and queue, derive.py, build_labels.py and extract_inputs.py.
- Derived-manifest generators are v10 344d0118 (C r1), v11 1c244bc1 (C r2), v12 3f69a1a1 (A, D-load, F) and v13 4092c7b3 (D-scaling, e0). The HEAD derive.py blob equals the blob at 495e374, and each named commit touched derive.py.
- ER gold set: 230 labels (MATCH 199, NON_MATCH 26, AMBIGUOUS 5), all HUMAN. The queue has 395 items, 38 of them synthetic. None of the synthetic items is labelled, so 127 eligible items are unlabelled. The 5 AMBIGUOUS IDs match. The agent-report-22 confusion matrix and metrics match. ResolveCli.scala:245 accepts only `none` or `fake`, and scholarchain-stage.sh:390 sets `none`.
- F1 is confirmed. A raw spark-run-report.json `.spark.totals` holds tasks 16,780, stages 1,702, jobs 731, shuffleRead 1,854,361,823 and shuffleWrite 1,725,921,831. derive.py:1222 and :1431 hard-code "not collected", and decision-18 item 2 says the same.
- F6 is confirmed. e0 requests.csv lines 18, 19 and 32 hold q17 -422, q18 -178 and q31 -125. derive.py:2766 drops them because of `isdigit()`, so requests200 is 30.
- Every direct-collaboration, path and temporal question (q08-q14, q23, q24) abstained. Abstentions total 21 of 33. Evidence types (METRIC_RECORD 130 and the rest) and claim statuses (55/5/1/0) match.
- The A counters (137,980 / 1,961 / 42,633 / 14,286) and integrity violations (17,126) match. The p15-10k-07 run-report:155 shows policyExclusions CONFLICT 1,961. Components 1,422, cross-community edges 29,497 and paths 16/16 at mean 1.9375 match.
- D-load, D-scaling, F, C and Bedrock figures match the derived outputs. There are 27 deployment.json files under 2026* (20 SUCCEEDED, 7 not).
- Coverage: every metric in all seven spec groups is addressed. Ownership: no proposed step writes docs/agent-runs/** or raw results. Approval records stay human-written. The bounded-pipeline replay is correctly routed to deploy-engineer.

VERDICT: REQUEST_CHANGES

FINDINGS: severity | file:line | failure input | expected impact | owning agent

1. MAJOR | experiments/p16-evaluation/PLAN.md:605 (also :51) | Clean-checkout build via "`git archive 1fe6f30` unpacked under the scratchpad (no worktree metadata)", then `sbt check`.
   - Why it fails: `sbt check` runs `checkBuildPolicy` (build.sbt:1012-1019). That evaluates `assembly/packageOptions`, which reads `jobGitProvenance` (build.sbt:66, 915-930). That calls `JobProvenance.readGit` (project/JobProvenance.scala:105-112), which throws unless `git rev-parse --show-toplevel` equals the build root. An archive with no .git under /tmp/... fails with "job jar provenance: 'git rev-parse --show-toplevel' failed".
   - Impact: the group-7 measure would record a guaranteed false negative caused by the method, not the code. The optional `sbt packageJobs` comparison at 0825c30 fails the same way.
   - Fix: build from an independent `git clone --no-hardlinks` of the repository checked out at the commit, inside the scratchpad. That leaves no worktree metadata in the main repo. Record git as a build input.
   - Owner: experiment-engineer.

2. MAJOR | experiments/p16-evaluation/PLAN.md:246 (also :30 and D7 at :681) | Claim: "No local copy exists" of the dblp 2026-10-03 subset-v2-10k.
   - The claim is false. The documented subset workdir (datasets/README.md:70-71, dataset-manifest.yaml:47) holds /home/daniel/scholarchain-cache/subset-v2/upload/dblp/snapshot_date=2026-10-03/subset-v2-10k/dblp-subset-v2-10k.xml.
   - Its meta/SHA256SUMS has sha256 5d7e86b7afaa72734c498eb69d26b9d3aeb438207fde42dd28e3b2f4383fad75, which equals dataset-manifest.yaml:190 `sha256sums_sha256`.
   - The crossref and openalex `snapshot_date=2026-11-23` uploads are also present.
   - Impact: the record-level provenance audit against raw sources is misclassified as HUMAN or re-acquisition. It is OFFLINE, with the same custody caveat as the export. D7 is framed on a false premise. F4/D3 custody leaves out this second off-repo input. R0's raw-zone rebuild can reuse it.
   - Fix: reclassify, pin the subset by checksum in the manifest, and add it to D3.
   - Owner: experiment-engineer.

3. MAJOR | experiments/p16-evaluation/PLAN.md:316-329, :426, :473 (and :169-171 for ER) | A percentile bootstrap over questions for small-n proportions gives zero-width intervals.
   - Committed v13 already reports numericAccuracy 1 "1 to 1" at n 5, planExact "1 to 1" at n 31, and pathCorrect "0 to 1" at n 3 (e0 summary.md:30, 42, 46).
   - The plan copies "planExact 1 | 1-1" (line 328) without a caveat. It proposes "question-level bootstrap intervals with the same seed scheme as v13" for the answer audit, where n is 3-13 (line 426), and for the ratings.
   - The ER work-clustered bootstrap of precision is also degenerate at 189/189 with no false positive.
   - Example: n=5 with all correct is reported as [1,1]. The exact Clopper-Pearson 95% interval is [0.478, 1] and Wilson is [0.566, 1].
   - Impact: the reported intervals claim a certainty the data cannot support, which defeats the spec's "report confidence intervals or variability".
   - Fix: use Wilson, Clopper-Pearson or Jeffreys intervals for every binomial proportion. Keep the bootstrap for continuous means with adequate n. Mark n<10 cells descriptive.
   - Secondary points for the same fix:
     - The binomial order-statistic intervals for D-scaling (lines 526-529) assume i.i.d. requests, yet the plan justifies the block bootstrap by autocorrelation, and the run spans a 1-to-2 task scale-out. State the conflict.
     - A weighted kappa on 10 re-rated items (line 471) is very unstable. Report its interval or report exact agreement only.
   - Owner: experiment-engineer.

4. minor | experiments/p16-evaluation/PLAN.md:31 (also agent-report-01:69) | The summary row lists "Recall@K ... (fused): OFFLINE (measured in e0 r1)".
   - No aggregate Recall@K exists. Graph recall is set recall (line 321). Graph @K values are per question and deliberately not aggregated (line 331). Semantic Recall@K is NOT-FEASIBLE (line 32).
   - Impact: documentation could report Recall@K as measured.
   - Fix: mark Recall@K as not measured in aggregate, with set recall reported instead.
   - Owner: experiment-engineer.

5. minor | experiments/p16-evaluation/PLAN.md:389, :409, :480 | pathCorrect 0.3333 (n 3) is presented as graph-path validity.
   - derive.py:3057-3079 scores q14 (the no-path control) True only because no GRAPH_PATH item was served, since it abstained. q12 and q13 are False because nothing was served. No path fact was validated.
   - Impact: this contradicts line 36 (n = 0) and invites a false "1 of 3 paths valid" claim.
   - Fix: report real-data graph-path validity as n = 0, and pathCorrect as a score driven by abstention.
   - Owner: experiment-engineer.

6. minor | experiments/p16-evaluation/PLAN.md:496 and :656-665 (F6) | The dropped rows are not random.
   - q17, q18 and q31 are all fast abstentions; comparable abstentions take 133-604 ms.
   - Over the 30 kept rows the nearest-rank p50 is 4,473 ms. With the 3 rows included as near-zero values, the 17th of 33 is 3,621 ms.
   - Impact: the e0 latency summary is biased upward, and "counts and lists" alone does not disclose this.
   - Fix: state the bias, or report both bounds.
   - Owner: experiment-engineer. The runner cause is still infra-engineer's.

7. minor | experiments/p16-evaluation/PLAN.md:336-337, :626 | Claim: e0 labels were "reviewed by code-reviewer before the run (review-reports 40 and 41)".
   - review-report-41 covered labels 2e27d191… and builder 30324339…. The labels.json (560b11c4…) and build_labels.py (5ea47d46…) bound to the run were produced after that review, to fix its minor findings. They were verified only by the orchestrator, "no further review round" (agent-report-140:3-12).
   - The changes are metadata (q33 selectionRules and rule text), so the gate is plausibly met, but the statement is inaccurate.
   - Fix: state the review chain exactly.
   - Owner: experiment-engineer.

8. minor | experiments/p16-evaluation/PLAN.md:66-70 vs :76 | The offline collector's refusal list does not check the human approval record (tracked file, manifest sha256, commit binding, operator, expiry).
   - scripts/run-experiment.sh:294-304 enforces these checks, and experiment-engineer law 1 requires approval before any run.
   - Impact: an offline run could start without the approval gate.
   - Fix: add approval-record refusals that mirror the runner.
   - Owner: experiment-engineer, or infra-engineer if D1 routes offline kinds to the runner.

9. minor | experiments/p16-evaluation/PLAN.md:181-191, :112-115 | Two threats in the ER statistics are missing.
   - (a) The labelled set is a non-proportional stratified sample: all 28 non-obvious items plus the first 202 of 329 same-work items in itemId order (labeling-instructions.md:99-105). The plan applies Wilson and an unstratified bootstrap as if the 225 were a simple random sample of eligible items.
   - (b) The queue is ALL_CANDIDATES, meaning every pair that blocking produced. Pairs that blocking never produced are invisible, so harness recall (0.9497) is recall conditional on blocking and an upper bound on end-to-end recall. The text "the matcher selected none of them" leaves this out.
   - Fix: report per stratum, or weight the same-work stratum by 329/202 and use a stratified bootstrap. State (b) as a threat.
   - Owner: experiment-engineer.

10. minor | experiments/p16-evaluation/PLAN.md:451-452, :463 | The rating sheet keeps `questionId` (q01-q33).
    - That reveals question order and category to the sole rater, who can see the README category table (experiments/README.md:1545) and the committed automatic results. It contradicts "item numbers hide the question order".
    - The rule "no agent writes in ratings/" is policy only, inside experiment-engineer's territory, so the guard does not enforce it.
    - Fix: drop questionId and keep the item-to-question key in a separate file. Add the threat that the rater is not blind to the automatic results. Have the human acknowledge the ratings/ carve-out.
    - Owner: experiment-engineer.

11. minor | experiments/p16-evaluation/PLAN.md:723-757 | The redeploy estimate leaves out three things.
    - It assumes R0 succeeds on the first attempt. Phase 15 needed seven 10K pipeline runs (reports/deployments/pipeline-runs/*p15-10k-01 to -07), and 7 of 27 deployments failed or rolled back.
    - R0 does not list rebuilding and pushing ECR images or re-uploading the raw zone, both destroyed.
    - R2 requires G9, which reverses ratified decision-16 ("E is not built in this project"). The recommendation at line 755 does not flag that reversal.
    - The UNVERIFIED label is present, and the per-day figures trace to agent-report-01:180, agent-report-02:134 and agent-report-102:21, 65. Still, the estimate should state the retry risk and the decision-16 dependency.
    - Owner: experiment-engineer.

12. minor | experiments/p16-evaluation/PLAN.md:630-631 | "earlier phase reviews (cited)" is given for the rag benchmark and KnownGraphs, but no review report is cited.
    - Fix: cite the reports or drop the claim.
    - Owner: experiment-engineer.

ASSUMPTIONS:
- The plan's "probe" counts that I did not recompute are taken as labelled, not as facts. These are the by-structure ER split, the identity LOW_CONFIDENCE attribution in F2, the export type counts, and the factory parse counts.
- I did not inspect the gzipped full export, because zcat is not on the reviewer allowlist. I therefore did not judge whether export AUTHORED edges match the dblp-team source of COAUTHORED_WITH, which the line 237 support-rate definition relies on. code-reviewer should check graph_checks.py against the Hadoop teams source (`teams.sources: [dblp]`) before that run.

RISKS:
- If finding 1 is not fixed, Phase 16 would publish a failed clean-checkout build caused by the method.
- If finding 3 is not fixed, the final report would carry zero-width confidence intervals.
- The full export and the 10K subset exist only on the human's disk (findings 2 and F4).
- The QueryWorkerSuite flake (F7) can still make a clean build fail; the plan's rule to record every attempt handles this correctly.

MANUAL ACTION REQUIRED: none from the reviewer. The human's D1-D9 decisions stay open. D7 should be reconsidered in light of finding 2.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator routes findings 1-12 to experiment-engineer; re-review after repair, before the human's scope decision.

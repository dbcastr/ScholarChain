# Phase 16 agent report 02: experiment-engineer, repair 01 (verbatim)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 16 repair 01 (docs/agent-runs/phase-16/repair-01.md). Fix the twelve review-report-01 findings in experiments/p16-evaluation/PLAN.md, add a "Repair 01 changes" section, and make sections 0 and 12 read plainly. Constraints: PLAN.md only; no cloud traffic, gated scripts, production change or new raw results.

I checked all twelve findings against the files and agree with every one, so none is disputed. All twelve are fixed in the plan, and section 14 maps each finding to its change. Sections 0, 11 and 12 are rewritten in plain language. Section 0 now opens with one paragraph saying Phase 16 evaluates the existing raw data, offline only, at USD 0. The redeploy is described as optional and not recommended. The orchestrator's proposed defaults appear in sections 0 and 11, marked as not yet confirmed.

The plan grew from 800 to 1,036 lines. Most of the growth is the new interval rules, the approval checks, the repair table and the redeploy caveats.

FILES CREATED: none.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/PLAN.md (untracked; 1,036 lines; sha256 ac9bafde7cbbc8dce4347ebc1d1bd1b9615b6b11c6b2ab0a4a2cd9025c571473)

COMMANDS RUN (all read-only):
- Read the review report, prompt, work order, my step-1 report and repair-01.
- Finding 1: read build.sbt (lines 60-66, 838-843, 910-932, 1008-1022) and project/JobProvenance.scala:95-120.
- Finding 2: ls of the subset workdir; `sha256sum` of the dblp, crossref, openalex and orcid 10K `meta/SHA256SUMS` files and of `dblp-subset-v2-10k.xml`; grep of `sha256sums_sha256` in dataset-manifest.yaml.
- Finding 8: read scripts/run-experiment.sh:270-320, scripts/lib/common.sh:175-200 and provenance.sh:75-100, each in its own call.
- Read derive.py in four places, the e0 v13 summary.md, and e0 raw requests.csv (Read tool).
- Read labeling-instructions.md:90-110, experiments/README.md:1535-1560, phase-15 agent-report-140, review-reports 40 and 41, and decision-16.
- Read the status field of the eight p15-10k pipeline-run manifests (jq).
- grep and git log to find the reviews of the Spark and RAG tests.
- Two commands were refused by guard-dangerous. I retried neither in any form:
  1. A `find` under the e0 raw directory plus a python heredoc that only read requests.csv. It was refused as a raw write, so I read the file with the Read tool instead.
  2. A `python3 -I -c` interval calculation that used only literal numbers. It was refused as an execution of `scripts/deploy.sh`, although it named no script. This looks like an over-block of the gated-script rule (UNVERIFIED). I used the closed-form intervals instead.
  Both are recorded in PLAN.md section 10 F5 (items 4 and 5).
- No sbt, no AWS CLI or MCP, no gated script, and no write outside PLAN.md. Nothing under /home/daniel/scholarchain-cache was modified.

TEST RESULTS: not run. Only a markdown plan changed, as the work order allows. The Stop hook did not ask for a new test marker.

VALIDATION RESULTS:
- Finding 1 is confirmed. `checkBuildPolicy` (build.sbt:1012-1019) reads `jobGitProvenance` (build.sbt:66), and `JobProvenance.readGit` (project/JobProvenance.scala:105-112) needs the git top level to equal the build root. The sbt check markers are written under the build root (build.sbt:838-843), so a scratchpad clone keeps them inside the clone.
- Finding 2 is confirmed. The dblp 10K `meta/SHA256SUMS` sha256 is 5d7e86b7…fad75, equal to dataset-manifest.yaml:190. The XML's sha256 is 8f58a403…8e5f, equal to its SHA256SUMS entry. The crossref, openalex and orcid 10K SHA256SUMS files match manifest lines 898, 427 and 699. I did not checksum the other data files in this repair; the collector checks them before each run.
- Finding 6 is confirmed from requests.csv. Over the 30 kept rows, nearest-rank p50 is 4,473 ms. With the three dropped rows restored at any value below 3,621 ms, p50 is 3,621 ms. p95 is 19,432 ms either way. The other fast abstentions took 133 to 1,203 ms.
- Finding 7 is confirmed. Review-reports 40 and 41 covered labels 6531d5aa… and 2e27d191…. The labels bound to the run (560b11c4…) were verified only by the orchestrator (agent-report-140:3-12).
- Finding 8 is confirmed: the runner's approval checks are at run-experiment.sh:294-316.
- Finding 9 is confirmed: the labelled set is a stratified sample (labeling-instructions.md:99-105).
- Finding 11: six of the eight Phase 15 10K pipeline runs FAILED; only p15-10k-06-diag-01 and p15-10k-07 SUCCEEDED. decision-16 line 16 reads "E is not built in this project".
- Finding 12: reviews found and cited. For BenchmarkSuite: phase-09 review-report.md finding 12 (fixture groundedness is tautological), phase-09 review-reports 02-06, phase-14 review reports 14 and 16, and phase-15 review-report-07a. For the Spark known-graph tests: phase-06 review-report.md item 2, review-report-02.md:75 (one k-core test does not discriminate) and phase-11 review-report.md.

RUN RECORDS: none. No experiment ran.

RAW RESULT LOCATIONS: none created; experiments/*/raw/** is untouched.

DERIVED RESULTS AND LIMITATIONS: none produced. The interval values quoted in the plan come from closed forms: the Clopper-Pearson lower bound 0.025^(1/n) and the Wilson lower bound n/(n+1.96²) when k = n. That gives 5 of 5: [0.478, 1] and [0.566, 1]; 31 of 31: 0.888 and 0.890; 189 of 189: 0.981. Every other interval is marked "to compute" by the Phase 16 derive scripts.

COST: USD 0.

What changed, by finding:
1. The clean-checkout build now uses an independent `git clone --no-hardlinks` in the scratchpad, checked out at the commit, with git recorded as a build input.
2. The raw-source provenance audit is now OFFLINE, against the local 10K subset pinned by checksum (sections 3.1, 3.2, 3.4). The subset is added to custody (D3, F4). D7 is no longer a human task. The redeploy's R0 would reuse the local raw-zone tree.
3. Section 1 has new interval rules:
   - Wilson and Clopper-Pearson intervals for proportions.
   - Bootstrap only for continuous means with n >= 10.
   - Cells with n < 10 are marked descriptive.
   These are applied in sections 2.3 (ER), 4.1, 5.1, 5.2 and 5.4. Weighted kappa is dropped from 5.4. In 6.3, the i.i.d. assumption is stated as violated, with a split before and after the scale-out.
4. Recall@K is now "not measured in aggregate"; graph set recall is reported instead.
5. Real-data graph-path validity is n = 0. pathCorrect is described as a score driven by abstention.
6. Both e0 p50 bounds are reported, and the bias is stated.
7. The e0 label review chain is stated exactly.
8. The collector mirrors the runner's approval-record checks, minus account_id and outputs_sha256, which do not apply offline.
9. ER is reported per stratum and with 329/202 weighting, using a stratified bootstrap. Recall is stated as conditional on blocking, so it is an upper bound.
10. The rating sheet drops questionId and uses a separate key file. The threat that the rater is not blind is added, and the human is asked to acknowledge the ratings/ carve-out (D6).
11. The redeploy estimate now includes:
   - the retry risk;
   - rebuilding the ECR images and re-uploading the raw zone;
   - the decision-16 reversal needed for R2. R2 is no longer in the default redeploy recommendation.
   The cost is about USD 30-45 on a first-time success, and about USD 57-76 in a two-retry example (UNVERIFIED).
12. The earlier reviews are cited.

ASSUMPTIONS:
- The orchestrator's message is the authoritative list of proposed defaults. repair-01.md still lists the external spot-check as "excluded"; the plan follows the message and makes it an offline check.
- Choosing the first 202 same-work items in itemId order is treated as a pseudo-random sample, because itemId is a hash (labeling-instructions.md:97-98).
- Gated-script binding applies when the plan names a script. The collector would run `git clone` as a subprocess, which is residual 3 (code review). If the guard or the permission prompt refuses it, the build run is recorded as FAILED, and the item goes to the human as BLOCKED-ON.

RISKS:
- Guard refusal 2 looks like an over-block of the D4 gated-script rule on a python command with no file argument. Similar commands in the Phase 16 derive scripts' self-tests could be refused the same way. This is for factory-engineer, routed through the human.
- agent-report-01:69 (orchestrator-archived) still says Recall@K was "measured". I did not edit it, because docs/agent-runs/** is human-owned.
- The two off-repo inputs (the full export and subset-v2) still exist only on the human's disk.

MANUAL ACTION REQUIRED: the human confirms or changes the proposed defaults D1, D2, D4, D5 and D9, and decides D3, D6 and D8 (PLAN.md section 11).
BLOCKED-ON OWNER: none.
BLOCKED-ON EVIDENCE: none.
NEXT GATE: code-reviewer re-reviews PLAN.md in a fresh context (review-report-02), before the human's scope decision. After that: the manifests and scripts are reviewed, then a reproducible run with immutable raw results is reviewed by the human.

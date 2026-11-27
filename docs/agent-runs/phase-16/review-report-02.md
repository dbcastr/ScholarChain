# Phase 16 review report 02: code-reviewer re-review of PLAN.md after repair 01 (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only re-review of /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/PLAN.md after repair 01 (sha256 ac9bafde7cbbc8dce4347ebc1d1bd1b9615b6b11c6b2ab0a4a2cd9025c571473, which I confirmed). I checked it against review-report-01, repair-01, agent-report-02 (treated as a claim to verify), prompt.md and spec lines 2071-2139.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN: read-only only.
- sha256sum on PLAN.md, on the dblp 10K XML and on the dblp, crossref, openalex and orcid 10K `meta/SHA256SUMS` files.
- ls, cat of the dblp SHA256SUMS, grep of dataset-manifest.yaml.
- sed -n on JobProvenance.scala, build.sbt, labeling-instructions.md, derive.py:3050-3085, hadoop-local-bounded.yaml, decision-16, and the cited phase-06, 09, 14 and 15 review lines.
- Read of the e0 raw requests.csv, scripts/run-experiment.sh:200-330, scripts/lib/common.sh:120-200 and provenance.sh:70-104.
- jq `.status` on the eight p15-10k run manifests.
- grep of the phase-15 cost sources (agent-report-01, -02, -25, -102).
- One refusal. A `grep -n "approval=\|...\|already" scripts/run-experiment.sh` was refused by guard-dangerous as an "execution" of run-experiment.sh. I did not retry it and read the file with the Read tool instead (see RISKS).
- No sbt, no AWS, no gated script.

TEST RESULTS: not run (the reviewer is read-only). The plan's `sbt check` results were not re-observed.

VALIDATION RESULTS: the key facts, re-verified:
1. Clean build (finding 1): resolved.
   - `JobProvenance.readGit` (project/JobProvenance.scala:105-120) requires `git rev-parse --show-toplevel` to equal the build root and HEAD to be a SHA-1. It records the dirty flag but does not refuse a dirty tree.
   - `ThisBuild / jobGitProvenance` is wired at build.sbt:66, `checkBuildPolicy` is in the check alias at build.sbt:1017, and the markers are written under the build root at build.sbt:838-843.
   - An independent `git clone --no-hardlinks` checked out with `--detach <commit>` has its own top level equal to its build root, so the requirement is met. It writes nothing into the main repository's .git, and its markers stay inside the clone. PLAN.md:759 describes exactly this.
2. Local subset (finding 2): resolved.
   - dataset-manifest.yaml:190 `sha256sums_sha256` 5d7e86b7…fad75 equals the local dblp `meta/SHA256SUMS`.
   - That file lists dblp-subset-v2-10k.xml as 8f58a403…8e5f, which matches the XML (6,593,261 bytes; plus the 89-byte SHA256SUMS that is 6,593,350, the manifest's byte count).
   - crossref 0cd9b455… (line 898), openalex c027f85f… (line 427) and orcid ecd2ac28… (line 699) all match.
   - The 10K raw-zone total is 2,256,805,679 bytes, so "about 2.26 GB, ORCID 1.75 GB" is correct.
3. Closed forms (finding 3): resolved and correct.
   - Clopper-Pearson lower bound when k = n: (α/2)^(1/n) = 0.025^(1/n). That gives 5 → 0.478, 31 → 0.888, 189 → 0.981.
   - Wilson lower bound when k = n: n/(n+z²). That gives 5 → 0.566, 31 → 0.890.
   - D-load p50 coverage from X(2) to X(7) at n = 8 is 238/256 = 0.930, which matches "about 93 %".
   - The p99 statement holds: a distribution-free 95 % bound needs n ≥ about 298-367.
4. e0 p50 bounds (finding 6): resolved.
   - From requests.csv, the 30 kept rows give a nearest-rank p50 (15th) of 4,473.
   - With 3 values below 3,621 added, the 17th of 33 is 3,621.
   - p95 is 19,432 in both cases (the 29th of 30, and the 32nd of 33). The dropped rows are q17 -422, q18 -178 and q31 -125.
5. ER weighting (finding 9): correct.
   - Eligible items are 28 non-obvious plus 329 same-work, 357 in total. The labelled set is 28 + 202 = 230 (labeling-instructions.md:99-105).
   - The non-obvious stratum is a census, so weight 1 is right, and 329/202 is the correct inverse inclusion weight for the same-work stratum.
   - The strata label counts (22/4/2 and 195/4/3) add up to 199/26/5.
6. Approval checks (finding 8): they mirror run-experiment.sh:294-316, common.sh:180-199 and provenance.sh:80-92.
   - The required keys match, minus account_id and outputs_sha256.
   - The equality checks, the run_id regex, the 40-hex ancestor check with only the record allowed to differ, the docs/agent-runs location, tracked-and-unmodified, and the 72 h window from the record's last commit all match.
   - `failure_trigger` and `pipeline_run_manifest_sha256` are kind-specific and do not apply offline.
7. Redeploy figures (finding 11): checked.
   - Six of eight p15-10k run manifests are FAILED. Only 06-diag-01 and 07 SUCCEEDED.
   - decision-16:16 reads "E is not built in this project".
   - USD 6.62/day for r8g.large and USD 51.43 against the USD 25 budget are in agent-report-102:21 and :65.
   - USD 3.8/day base and 0.59/day query-worker are in phase-15 agent-report-01 and -02.
   - USD 2.40-4.40 per pipeline attempt is in agent-report-25, which is work order 14.
   - Arithmetic: 22-33 + 2.4-4.4 + about 4 gives about 30-45. Adding 2×(2.4-4.4) + 2×11 to 30-45 gives 57-76, so the retry example adds up.
8. Recall@K and path validity (findings 4, 5): the plan no longer claims either as measured.
   - Recall@K appears only as "not measured in aggregate" or NOT-FEASIBLE (lines 31, 63, 434, 445, 894).
   - pathCorrect appears only as an abstention-driven score, with real-data path validity n = 0 (lines 33, 69, 510-513, 533, 622). That matches derive.py:3057-3079.
9. Findings 7, 10 and 12: resolved.
   - review-report-40:6 covers labels 6531d5aa and builder 46b35b02. review-report-41:5 covers 2e27d191 and 30324339. agent-report-140:3-12 records 560b11c4 and 5ea47d46 with orchestrator-only verification.
   - questionId is dropped, and the not-blind threat and the carve-out (D6) are stated.
   - Every cited review line exists and says what the plan says (phase-09 review-report:47, review-report-02:54, review-report-06 APPROVE; phase-06 review-report:42, review-report-02:75; phase-14 review-report:111-139; phase-15 review-report-07a:53).
10. Sections 0, 11 and 12 read plainly.
   - They recommend offline only, at USD 0 and using existing raw data, with no AWS account touched.
   - The redeploy is described as optional and not recommended, with its retry risk and the decision-16 reversal stated.
   - The proposed defaults are marked as not yet confirmed.
11. Ownership and safety are unchanged.
   - Approval records and ratings are human-written. Regeneration writes to the scratchpad. The bounded-pipeline replay is routed to deploy-engineer.
   - No step writes existing raw results or docs/agent-runs/**.
   - F5 item 5 is reported as an UNVERIFIED over-block, which is consistent with my own refusal below.

VERDICT: APPROVE. There is no critical or major finding. The two minor findings below should be fixed when the derive scripts are pre-registered, before they are reviewed.

FINDINGS: severity | file:line | failure input | expected impact | owning agent

1. minor | experiments/p16-evaluation/PLAN.md:670-677
   - Failure input: section 6.3 states that the D-scaling distribution "is not stationary", because the run spans the 1-to-2 scale-out at 19:07-19:08Z. It then makes a moving-block bootstrap, labelled "assumes stationarity within the run", the primary interval.
   - Impact: the plan's own reasoning invalidates the interval it calls primary, so the report would lead with an interval whose assumption it has just said does not hold. This is the same kind of problem finding 3 fixed for the order-statistic interval.
   - Fix: make the before/after split primary (with the block bootstrap inside each segment, if n allows), or label the whole-run block bootstrap "assumption not satisfied".
   - Owner: experiment-engineer.

2. minor | experiments/p16-evaluation/PLAN.md:245-247 (also :263-264)
   - Failure input: the "stratified, work-clustered bootstrap (resample works within each stratum)". The non-obvious stratum contains different-work pairs (labeling-instructions.md:99-100), and the plan defines no cluster for a pair that spans two works. Also, a work whose items fall in both strata (for example a same-source pair of the same work plus its cross-source pairs) is resampled independently in each stratum.
   - Impact: the cluster unit is not pre-registered, so er_gold_derive.py would choose it after seeing the data. A secondary point: resampling the fully enumerated 28-item stratum adds variance that does not exist under design-based inference, which makes the interval conservative. It is not wrong.
   - Fix: pre-register the cluster rule, for example the connected components of the work-sharing graph, or the lower workId of the pair. State that the census stratum's resampling is conservative, or hold that stratum fixed.
   - Owner: experiment-engineer.

ASSUMPTIONS:
- The e0 p50 lower bound of 3,621 ms depends on the three dropped rows being fast. That is well supported: 10 other identity LOW_CONFIDENCE abstentions took 191-1,203 ms. But it is an inference. If the true values were slow, p50 could reach 5,299 ms. The plan states the "restored below 3,621" condition, so this is not a finding.
- The orchestrator's proposed default for D7 is read as "a live external spot-check excluded". That makes the plan's "local audit in scope, no live check" consistent with repair-01.md:7.
- Review-report 40's "12 minor" and 41's "3 minor" counts were not recounted.

RISKS:
- Control-plane observation for factory-engineer, routed through the human. It is not a plan defect. My read-only `grep -n "<pattern containing approval=...>" scripts/run-experiment.sh` was refused as an execution of a gated script, although grep is on the non-executing list. Together with the plan's F5 item 5, this suggests that the D4 gated-script rule over-blocks some read-only commands that contain regex or `=` text (UNVERIFIED cause).
- The two off-repo inputs (the full export and subset-v2) still exist only on the human's disk (D3).
- The QueryWorkerSuite flake (F7) can make the clean-clone build fail. The plan's rule to record every attempt handles this.

MANUAL ACTION REQUIRED: none from the reviewer. The human's decisions D1-D9 stay open.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes the two minor findings to experiment-engineer (they can be folded into the derive-script pre-registration). After that comes the human's scope decision, then manifest and script review before any run.

# Phase 17 review report 01: code-reviewer final repository review (verbatim)

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 17 final read-only repository review of the uncommitted documentation set (documentation-engineer) and the release manifest (deploy-engineer) on top of HEAD 7533bfb.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: git status/diff/diff --stat/log/show/merge-base; sha256sum (25 files); grep, sed -n, jq, ls, find, cat, wc on the docs, modules/services, modules/core StableIds.scala, infra/terraform, infra/config, scripts headers (read with the Read tool), experiments derived/raw files, reports/deployments and cleanup logs. The guard refused three of my commands (a `for` loop, a `cd` into a subdirectory, and a grep whose pattern named cleanup.sh flags). I did not retry them; I used the Read tool and absolute paths instead. I ran no sbt, no Terraform and nothing that calls AWS.
TEST RESULTS: Not run (the reviewer is read-only). Counts cited from docs/agent-runs/phase-17/test-report.md: sbt clean check 2726 passed, 0 failed, 5 ignored, in a clean clone and in the working tree; test-hooks 796/0.
VALIDATION RESULTS:
- Checksums: I recomputed 25 of the manifest's sha256 values, covering all 13 documentation files plus outputs.json, smoke-test.json, plan-approval-13.md, the config yaml, dataset-manifest.yaml, answer-synthesis-v6.txt, explain.jsonl, test-report.md, agent-report-02, inventory-after-summary.md and .terraform.lock.hcl. All 25 match. I did not re-hash the plan file.
- Manifest facts: these were re-derived and match: 53 commits from b4ac442 to 7533bfb; 19 deployable files changed (0 under modules, build, project, packaging and prompts); the iam.tf diff; the run-record status, commit and outputs bindings (a, c-r2, e0, p16-clean-build); no deployment record after 20261126T075813Z-b4ac4421c8a4.
- Accuracy spot-checks that passed:
  - Code: all 9 routes, the scopes, the error-v1 codes and statuses, and the 422 handling of unsupported constraints against Routes.scala, ApiError.scala and QueryService.scala. Limits against Http.scala and the course config (ports, timeouts, body and question bounds, page sizes, TTLs).
  - Terraform: autoscaling covers query-api and graph-api; there are 9 alarm resources; the ER heap map is 6/6/12.
  - Build: the `check`, `storageIntegration` and `ragIntegration` aliases in build.sbt.
  - Experiment numbers: the e0 q02/q31 bodies and answerHash against responses.jsonl; the Hadoop counters against job-counters.json; D-load against dload_levels.csv; the abstention tallies (13/4/2/1/1); ER by path; retrieval_overall; manual_interventions totals (27/15/15/1/28); 16 human-gate commits; the 19 SVGs in Appendix B (105 byte-equal of 112).
- Links: about 20 non-trivial relative links spot-checked; all exist. I did not run a full link checker.
- Security and privacy: no secret values, personal data or API host in the documents. Identity uses `<STUDENT NAME>` / `<UNIVERSITY EMAIL>`. The account ID appears only in the manifest (minor finding 7).
- Ownership: every changed path is in documentation-engineer or deploy-engineer territory, plus the orchestrator's docs/agent-runs/phase-17/. No violation. git status shows no non-.md change.
- Invented success: none found. Cloud paths are labelled not replayed, and the local pipeline is labelled "not performed in Phase 17" everywhere. The local replays claimed in the README match agent-report-02.
VERDICT: REQUEST_CHANGES

FINDINGS (severity | file:line | failure input | expected impact | owning agent):

1. major | docs/deliverables.md:30, 32-34, 46-51, 54-56, 161, 166, 168; README.md:484; reports/final-report.md:3-4, 610-612; docs/threat-model.md:17-21 | The documents disagree with the final-gate state that now exists:
   - deliverables.md says the release manifest is "pending (deploy-engineer, Phase 17)", the final test run is "pending (test-engineer)" and `sbt clean check` is "pending". It still labels the threat model, runbook, final report and demo script "part B" and D16-D18 as "written in parallel".
   - README.md:484 says "Phase 17 release manifest pending".
   - final-report.md calls itself a draft written before the final review and test run, and says the release manifest is still a deploy-engineer task.
   - threat-model.md says the last full test run is Phase 16's at 1fe6f30.
   Meanwhile reports/releases/phase-17-final-release-manifest.md exists and test-report.md records sbt clean check 2726/0/5 at 7533bfb. In addition, the tested-commit (7533bfb) versus deployed-commit (b4ac442) gap appears only in the manifest (sections 1 and 9). The deliverables final-gate table (lines 159-168), the README "Known limitations" and the final report never mention it. | The deliverable index, README and final report contradict the manifest and the test report on the final-gate status. The work order's consistency requirement (item 6) fails, and the human would commit stale gate statuses. Fix: update the statuses to cite test-report.md and the manifest, and add the tested-versus-deployed gap, worded consistently with the corrected manifest (finding 2). Code review stays pending until the re-review. | documentation-engineer

2. major | reports/releases/phase-17-final-release-manifest.md:35 and 317 (repeated in docs/agent-runs/phase-17/agent-report-03 finding 1) | The manifest says "no recorded apply carried this change" and that the configuration "differs from the last applied plan by the unapplied experiment_operator ListBootstrapActions grant". The committed cleanup evidence says otherwise:
   - reports/deployments/cleanup/20261127T041036Z/cleanup-mode-plan.log:1264-1322 plans `data.aws_iam_policy_document.experiment_operator` with "elasticmapreduce:ListBootstrapActions" and an in-place update of `aws_iam_role_policy.experiment_operator` (line 4035).
   - cleanup-mode-apply.log:88-89 records "aws_iam_role_policy.experiment_operator: Modifications complete".
   - The cleanup ran at a0acffc, and `git diff --stat a0acffc 7533bfb -- infra` changes only infra/terraform/README.md, so the .tf files are identical.
   So the grant was applied by the X2 cleanup-mode apply on 2026-11-27 and then destroyed by X3. The 7533bfb Terraform configuration is the one the last recorded applies (X2, then the X3 destroy) used. It differs only from deployment plan 2fd39e49. | The final-gate record ("archived plan matches the deployed environment or documented final state") states a false caveat and the wrong reasoning, and the human would sign it. Fix: state that plan 2fd39e49 is the last deployment plan; that the last Terraform applies (cleanup X2 and the X3 destroy, a0acffc, .tf-identical to 7533bfb) carried the grant; and that the final state is destroyed. | deploy-engineer

3. minor | docs/data-lineage.md:48-54 | The formulas for the coauthor edge, graph edge, match candidate, chunk, metric record, evidence and evidence bundle omit the domain tag that StableIds.scala hashes first (`"scholarchain:coauthor-edge:v1"`, `"scholarchain:graph-edge:v1"`, `"scholarchain:match-candidate:v1"`, `"scholarchain:chunk:v1"`, `"scholarchain:metric-record:v1"`, `"scholarchain:evidence:v1"`, `"scholarchain:evidence-bundle:v1"`; see StableIds.scala:380, 416, 447, 487, 523, 557, 579). Rows 31-43 include the tags for the run, work and researcher IDs. | A reader who recomputes an ID from the documented formula gets a different hash. That contradicts "Stable ID formulas (all in StableIds.scala)". | documentation-engineer

4. minor | README.md:94-104 and 161-163; reports/releases/phase-17-final-release-manifest.md:104 and 320 | The README's "Observed in Phase 17" column (OpenJDK 17.0.21.1, Terraform 1.17.1, Docker 29.10.0, jq 1.8.1, git 2.53.0, ShellCheck 0.11.0, Python 3.15.2) appears in no archived report; agent-report-02 records no tool versions. The cited results directory target/check/20261128T224624Z-7533bfbb9891/ no longer exists (`ls` fails; test-engineer's working-tree `sbt clean check` removed target/check). The manifest records the Terraform version of the same replay as MISSING. | The README and manifest contradict each other, and the README's versions cannot be traced to evidence. Fix: either cite the versions from an archived source or mark them unrecorded, and note that the results directory was removed. | documentation-engineer

5. minor | docs/threat-model.md:228 | The threat model says the `ScholarChain` role was "created by the human on 2026-11-15". The source, inventory-after-summary.md:94, says "Probably a human-created principal ...; inference". | An inference is stated as fact. | documentation-engineer

6. minor | reports/final-report.md:345-347 and docs/threat-model.md:212 versus docs/deliverables.md:28 | Two different checkov results are reported. The final report and threat model cite 809 passed / 0 failed / 29 skipped from 2026-11-20 (phase-15/gate-summary.md:27). The deliverable index cites 810 / 0 / 30 as "last recorded" (phase-15/agent-report-102.md:61, committed 2026-11-25). | The documents report different static-scan results for the same deliverable. Fix: use the latest value consistently, or label each run by date. | documentation-engineer

7. minor | reports/releases/phase-17-final-release-manifest.md:48, 78, 81 | The manifest prints the AWS account ID three times. Every documentation file placeholders it, and threat-model.md:185-186 asks that it not be shared. | Another committed copy of the account ID, inconsistent with the documentation set's placeholder policy. Earlier release records already contain it, so this adds no new exposure in a private repository. Fix: refer to the approval record or use a placeholder. | deploy-engineer

8. minor | docs/runbook.md:11 and 80-81 | The runbook says "No command on this page was run in Phase 17" and marks `./scripts/check.sh` "Not replayed in Phase 17". README.md:161 and agent-report-02 item 8 record a Phase 17 check.sh replay with exit 0 and 12/12 gates. | The runbook contradicts the README on what was replayed. | documentation-engineer

9. minor | docs/deliverables.md:155 | The deliverable index calls the retained revisions "243 inactive ECS task-definition revisions". inventory-after-summary.md:40 and 82 and manifest line 68 say 243 ACTIVE revisions (skip_destroy). | The retained-state description in the deliverable index is wrong. | documentation-engineer

ASSUMPTIONS:
- "Documented final state" means decision-01's destroyed state, citing reports/deployments/cleanup/20261127T044752Z/.
- The cleanup execute 20261127T041036Z ran at a0acffc: evidence commit 492068c follows a0acffc, and the script requires a clean tree.
- My link check was a spot check, not exhaustive. The other agents' link-check claims are unverified beyond that sample.
- I did not check every line number cited in service-limits.md and threat-model.md; I sampled them (config 125-139, 455-475, variables.tf 925-935), and those were correct.

RISKS:
- Any repair to the documentation changes the first 13 checksums in manifest section 8, so deploy-engineer must regenerate that block after documentation-engineer's repair.
- If the repairs to finding 2 and finding 1 are done separately, the manifest and the deliverables could drift apart again. They should be re-reviewed together.
- Final-gate items stay "not performed" or offline by decision-01: the bounded-pipeline rerun was not performed, the query examples are archived, and the cleanup rehearsal is the Phase 15 evidence. The documents label these honestly. They are human-gate decisions, not defects.

MANUAL ACTION REQUIRED: The human fills in `<STUDENT NAME>` / `<UNIVERSITY EMAIL>` (README.md and reports/final-report.md), the Phase 17 documentation commit and the release decision in manifest sections 1 and 9, and decides about the untagged `ScholarChain` IAM role.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes findings 1, 3, 4, 5, 6, 8 and 9 to documentation-engineer and findings 2 and 7 to deploy-engineer, who then also refreshes the manifest's checksum block. Re-review after the repairs.
```

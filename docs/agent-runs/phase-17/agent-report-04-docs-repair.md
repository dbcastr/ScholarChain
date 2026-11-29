# Phase 17 agent report 04: documentation-engineer, repair 01 documentation part (verbatim)

```text
STATUS: COMPLETE
OWNER: documentation-engineer
WORK ORDER: Phase 17 repair 01, documentation part. I fixed review-report-01 findings 1, 3, 4, 5, 6, 8 and 9 in documentation-engineer files only. All seven are fixed, and every claim was checked against its source before I wrote it.

FINDINGS, each with its fix (file:line before -> after):

Finding 1 (final-gate consistency):
- docs/deliverables.md
  - :11 "pending (assigned to a later Phase 17 step)" -> :11 "pending (not yet done at the time of this revision)".
  - :20 D04 now cites the `sbt clean check` result and test-report.md.
  - :30 D14 changed from "partial; release manifest pending ... pending (deploy-engineer)" to "present", with a link to reports/releases/phase-17-final-release-manifest.md (the human still fills in the commit and the release decision).
  - :32-35 the "part B" and "written in parallel" wording is removed.
  - :46-51 "part B" -> "present". Evaluation now reads "present (Phase 16, updated in Phase 17)".
  - :54-56 now link the release manifest, review-report-01 (REQUEST_CHANGES, routed in repair-01, re-review pending) and test-report.md (clean clone of 7533bfb plus working tree, 2726/0/5 each, hooks 796/0).
  - :124 the test inventory now cites the clean-clone run.
  - Section 8 (:161-168 -> :162-170):
    - `sbt clean check` row: "passed", with test-report.md.
    - New row "Tested commit versus deployed commit" (:163).
    - Terraform row: names the X2 apply and the X3 destroy as the last applies.
    - APPROVE row: "not yet: review 01 REQUEST_CHANGES ...; re-review pending".
    - Release manifest row: "present", with its open fields.
- README.md
  - :484 "Phase 17 release manifest pending" -> :517, which links the manifest.
  - New "Final test run (test-engineer ...)" paragraph at :178.
  - New "Phase 17 final gate" bullet at :451 (test passed, manifest, review 01 REQUEST_CHANGES with re-review pending).
  - New Known limitations bullet "The tested commit is not the deployed commit" at :464.
- reports/final-report.md
  - :3-4 "Phase 17 draft ... before the final review, the final test run" -> :3-14, a "Final-gate state at this revision" block (test run, manifest, review 01 REQUEST_CHANGES with re-review pending, human gate pending).
  - :610-612 Release bullet -> :623-626, which links the manifest.
  - New tested-versus-deployed bullet at :627.
  - Section 15 Build gains the Phase 17 clean-clone result at :365.
- docs/threat-model.md:17-21 "does not claim that any test passed in Phase 17 ... last ... 1fe6f30" -> :17-24, which cites test-report.md (7533bfb, 2726/0/5, hooks 796/0), keeps 1fe6f30 as the earlier run, and notes that the 5 ignored suites are the AWS ones.

The tested-versus-deployed wording is the same in all three places (deliverables :163, README :464, final report :627):
- Deployed: b4ac442, plan 2fd39e49, image sha256:a9d266bc. Tested: 7533bfb.
- Unchanged between them: modules, build.sbt, project, packaging, prompts. Changed: scripts (16 files) and iam.tf, plus the infra README and one test. The image was not rebuilt.
- The ListBootstrapActions grant was not in plan 2fd39e49. It was applied by the X2 cleanup-mode apply (cleanup-mode-apply.log:88-89), whose .tf files are identical to 7533bfb, and was then destroyed by X3.
- The final state is destroyed, 0 managed resources (20261127T044752Z).
- p15-10k-07 ran jars built at 0825c30 and the 7a29e24 image.
- The word "unapplied" appears nowhere in my files.

I checked these facts myself:
- `git diff --stat b4ac442 7533bfb -- modules build.sbt project packaging prompts` is empty; infra has 3 changed files and scripts 16.
- The iam.tf diff is the single `+ "elasticmapreduce:ListBootstrapActions"` line.
- `git diff --name-only a0acffc 7533bfb -- infra` lists 0 files.
- cleanup-mode-apply.log:88-89 reads "Modifications complete".
- deployment.json has imageDigest a9d266bc... and planSha256 2fd39e49....
- inventory-after-summary.md:15 says "0 managed resources".

Finding 3: docs/data-lineage.md:44 and :48-54 now carry the domain tags exactly as in StableIds.scala:
- the venue row: `"scholarchain:venue:v1"` (I added it too, because the work order says every row);
- `"scholarchain:coauthor-edge:v1"`, `"scholarchain:graph-edge:v1"`, `"scholarchain:match-candidate:v1"`, `"scholarchain:chunk:v1"`, `"scholarchain:metric-record:v1"`, `"scholarchain:evidence:v1"`, `"scholarchain:evidence-bundle:v1"`.

Finding 4: README.md
- :92-104 -> :92-113. The column "Observed in Phase 17" is now "Observed", and it is re-sourced to read-only commands I ran at 2026-11-29T00:28:20Z (2026-11-28 local time). Exact output:
  - `openjdk version "17.0.21.1" 2026-11-17`
  - `Terraform v1.17.1 on linux_amd64`, plus an "out of date" notice naming 1.17.2
  - `Docker version 29.10.0, build fdd4b8e5da`
  - `jq-1.8.1`
  - `git version 2.53.0`
  - ShellCheck `version: 0.11.0`
  - `Python 3.15.2`
- sbt, Scala, sha256sum, tar and timeout are marked "not recorded".
- The AWS provider 6.72.0 is cited to agent-report-02 item 4.
- :161-163 -> :169-174. The check.sh replay is cited to agent-report-02-docs-A.md item 8. The text says target/check/20261128T224624Z-7533bfbb9891/ no longer exists because the later `sbt clean check` removed target/; `ls target/check/` fails today, confirming it.
- The README links phase-17/ for the version record, which the orchestrator archives as agent-report-04. That file does not exist yet, so I linked the directory.

Finding 5: docs/threat-model.md:228 "created by the human on 2026-11-15" -> :231-234. It now says "created on 2026-11-15 and not a Terraform name", quotes the summary exactly ("Probably a human-created principal (read-only or deploy); inference"), and says the creator is not recorded.

Finding 6: I used one full-configuration value everywhere: 810 passed, 0 failed, 30 skipped, from phase-15/agent-report-102.md "Validation" (committed 2026-11-25 in 5b8bf8e). It is the latest full scan in phase-15/16 evidence; agent-report-119 (iam.tf only, 283 passed, 0 failed) came after it and is labelled as file-only.
- reports/final-report.md:345-347 -> :354-358
- docs/threat-model.md:212 -> :215
- docs/deliverables.md:28 also names 809/0/29 (gate-summary 2026-11-20) as superseded

Finding 8: docs/runbook.md
- :8-11 "No command on this page was run in Phase 17" -> :8-18, "Replay status: local validation only". Replayed: check.sh 12/12, sbt check, terraform fmt -check and validate, bash -n, and `--help` of plan, check, package and smoke-test (agent-report-02 items 1, 4, 5, 6, 8), plus the final `sbt clean check`. Everything else is not replayed.
- :80-81 (the "part A" text) -> :88-91, which says check.sh was replayed, the results directory was later removed, and sbt dockerLocal was not replayed.
- Deviation from the work order: I also listed the `--help` replays because README:236 and agent-report-02 item 6 record them. Leaving them out would contradict the README.

Finding 9: docs/deliverables.md:155 "243 inactive" -> :156 "243 ACTIVE ECS task-definition revisions (kept by `skip_destroy`)", per inventory-after-summary.md:40 and :82.

FILES CREATED: none in the repository. Scratch: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/scratchpad/linkcheck.py
FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/README.md
- /home/daniel/Projects/ScholarChain/docs/deliverables.md
- /home/daniel/Projects/ScholarChain/docs/data-lineage.md
- /home/daniel/Projects/ScholarChain/docs/threat-model.md
- /home/daniel/Projects/ScholarChain/docs/runbook.md
- /home/daniel/Projects/ScholarChain/reports/final-report.md

COMMANDS RUN:
- Read-only: cat, sed -n, grep, git diff/log, ls.
- Tool versions: java -version, terraform version, docker --version, jq --version, git --version, shellcheck --version, python3 --version.
- Link check: python3 -I on the scratch script.
- No sbt, no Terraform subcommand other than `version`, no script, no AWS.
- The guard refused three commands. I did not retry a shell variant of any of them; I used the Edit tool and the Read tool instead.
  - Two python heredoc edits that contained `docs/agent-runs/` link text. The guard read them as writes to human-owned evidence, but nothing under docs/agent-runs was written.
  - One read-only grep whose alternation pattern the guard read as naming scripts/deploy.sh.

TEST RESULTS: none run (Markdown only). Cited from test-report.md: 2726 passed, 0 failed, 5 ignored; hooks 796/0.
VALIDATION RESULTS:
- Link check over all 6 edited files: "checked 594 relative links, 0 problems" (anchors included).
- Command replay: only the version commands above, with their exact output recorded.
UNREPLAYED OR UNSUPPORTED CLAIMS:
- sbt, Scala, sha256sum, tar and timeout versions: not recorded.
- checkov: not replayed (cited by date and source).
- All cloud procedures: not replayed, as before.
ASSUMPTIONS:
- The orchestrator archives this report as agent-report-04 under docs/agent-runs/phase-17/, which the README's version note points to (by directory link).
- The cleanup ran at a0acffc, per review-report-01's assumption.
RISKS:
- Until deploy-engineer fixes finding 2, the manifest (lines 35 and 317, "unapplied ... no recorded apply") contradicts my corrected wording. The manifest and the docs must be re-reviewed together.
- The section 8 checksums of all 6 edited files are now stale; deploy-engineer must regenerate them.
- deliverables.md section 8 refers to the manifest's MISSING values generically, so the reference stays valid if deploy-engineer changes that list.
MANUAL ACTION REQUIRED: none new. Still open: identity placeholders, the documentation commit and release decision in the manifest, and the decision on the `ScholarChain` IAM role.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: deploy-engineer repairs findings 2 and 7 and refreshes the checksums, then code-reviewer re-reviews the manifest and the docs together, then human ratification. The Stop hook did not complain during this run, and no source file changed.
```

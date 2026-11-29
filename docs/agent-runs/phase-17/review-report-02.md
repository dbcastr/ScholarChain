# Phase 17 review report 02: code-reviewer re-review after repair 01 (verbatim)

## Phase 17 re-review after repair 01: APPROVE

All 9 findings from review-report-01 are fixed at the source and check out against the evidence. I found no new critical or major issue. There are 3 new minor findings: 1 for deploy-engineer and 2 for documentation-engineer. None of them blocks approval. The human decides whether to repair them before ratifying.

One requested check could not be done: **I could not run `sha256sum -c`.** `sha256sum` is not on the reviewer's shell allowlist. The guard also refused a `diff` that used process substitution, and I did not retry a variant. What I could check instead:
- All 13 documentation files, plus the three phase-17 reports and decision-01 in the block, were last modified between 16:01 and 18:33. The scratch block (`/tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/scratchpad/block.txt`) was written at 18:39.
- `git status` shows no change to any tracked evidence file.
- deploy-engineer reported ALL-CHECKSUMS-OK at 18:39, but I did not observe that run.

The human or orchestrator can confirm by extracting manifest lines 255-336 and running `sha256sum -c` from the repository root.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 17 re-review after repair 01. The documentation set (documentation-engineer) and release manifest revision 2 (deploy-engineer) are reviewed together, uncommitted on top of HEAD 7533bfb.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- git status, git diff --stat, git diff, git log, git show --stat (a0acffc, 492068c, b4ac442..7533bfb, iam.tf)
- sed -n, grep, ls, wc, cat on the docs, the manifest, the cleanup logs, StableIds.scala, the phase-15 and phase-17 evidence, and the scratchpad manifest-rev1.md
- Refused by the guard: one `diff <(sed ...) block.txt`. Not retried.
- Not run: sha256sum (not on the allowlist), sbt, Terraform, anything that calls AWS.
TEST RESULTS: Not run (the reviewer is read-only). Cited from docs/agent-runs/phase-17/test-report.md: sbt clean check 2726 passed, 0 failed, 5 ignored (clean clone and working tree); test-hooks 796/0.
VALIDATION RESULTS:
- Prior findings: all 9 fixed. Details follow.
  - F1 (major): fixed.
    - deliverables.md: D14, section 2 rows 54-56 and section 8 rows 162-170 now cite test-report.md and the manifest. The "part B" and "written in parallel" wording is gone.
    - README.md: 178-181, 451-455 and 464-476.
    - final-report.md: 3-13, 365 and 623-636.
    - threat-model.md: 16-24.
    - The tested-vs-deployed paragraph has the same substance in deliverables:163, README:464 and final-report:627, and matches manifest 41-48 and 349.
  - F2 (major): fixed. Manifest lines 42-48, 85-124 and 349-350. I checked against the logs myself:
    - cleanup-mode-plan.log:1264-1266 is the experiment_operator data source, and :1318 is `+ "elasticmapreduce:ListBootstrapActions"`.
    - :4035-4036 is the in-place update of aws_iam_role_policy.experiment_operator. The old EMR statement at :4070-4076 lacks the action.
    - :1157 is inside emr_ec2 (header at :1090), which already had the action (:3940). correction-02 is right.
    - cleanup-mode-apply.log:88-89 reads "Modifications complete", and :174 reads "9 added, 40 changed, 9 destroyed".
    - destroy-apply.log:180/185 destroys the policy, :306/309 destroys the role, and the :902 error is DeleteIndex AccessDenied with an explicit deny.
    - cleanup-mode-tolerated.txt has 9 lines.
  - a0acffc attribution: confirmed.
    - a0acffc (parent c32f8f4) was committed 2026-11-26 22:09:55 -0600, which is 04:09:55Z. Run 20261127T041036Z started 41 s later.
    - Evidence commit 492068c has parent a0acffc and adds exactly the 7 run files.
    - inventory-after-summary.md:11 records HEAD a0acffc.
  - Correction to my own review-report-01: `git diff --stat a0acffc 7533bfb -- infra` prints nothing, and `git log a0acffc..7533bfb -- infra` lists no commit. No infra file differs, including infra/terraform/README.md. My earlier claim was wrong and agent-report-05 is right. The conclusion is unchanged: the .tf files are identical.
  - F3: data-lineage.md:41-54 domain tags and field orders match StableIds.scala (lines 285/290, 380-386, 416-425, 447-454, 487-492, 523-530, 557-563, 579-583).
  - F4: README:92-111. The versions match agent-report-04 lines 58-65 exactly: OpenJDK 17.0.21.1, Terraform v1.17.1, Docker 29.10.0, jq 1.8.1, git 2.53.0, ShellCheck 0.11.0, Python 3.15.2. Unrecorded versions are marked "not recorded", and the removed target/check directory is stated (README:171-173).
  - F5: threat-model.md:231-234 quotes the inference verbatim.
  - F6: checkov is 810/0/30 everywhere (deliverables:28, threat-model:215, final-report:355). That matches agent-report-102:61, committed in 5b8bf8e on 2026-11-25. The 283/0 file-only scan matches agent-report-119:22.
  - F7: the account ID appears 0 times in the manifest, the docs, the figures and docs/agent-runs/phase-17/.
  - F8: runbook.md:8-18 and 88-91 are consistent with agent-report-02 items 1, 4, 5, 6 and 8.
  - F9: deliverables.md:156 says "243 ACTIVE".
- Facts re-derived:
  - b4ac442..7533bfb changes 19 files: infra 3, scripts 16, and 0 under modules, build.sbt, project, packaging or prompts.
  - phase-15/commit.txt mentions the targeted destroy.
  - agent-report-147 items 1-3 match the manifest's section 3 table.
- Checksums: NOT independently verified (see the note above). File mtimes are consistent with the block. deploy-engineer's ALL-CHECKSUMS-OK is cited, not observed.
- Links: about 45 relative links spot-checked in deliverables, the README, final-report, threat-model and the runbook, including every link the repair added. All targets exist. This was not a full link check.
- Leaks: no account ID, API host, bucket name, email or personal name in any Phase 17 document. The identity placeholders are intact.
- Ownership: every changed path is in documentation-engineer or deploy-engineer territory, or is orchestrator evidence. No non-.md change.
VERDICT: APPROVE
FINDINGS (severity | file:line | failure input | expected impact | owning agent):
1. minor | reports/releases/phase-17-final-release-manifest.md:42 | Says "That is the only changed line in the `iam.tf` diff." `git diff b4ac442 7533bfb -- infra/terraform/iam.tf` changes 12 lines: the 11-line comment block at 1404-1415 plus the one grant line at 1484. This wording is new in revision 2; revision 1 line 35 had no such claim. agent-report-04 makes the same claim. | A reader of the manifest gets a false description of the diff. The functional conclusion stands, because comments do not affect the plan. Fix: "the only non-comment change; the other changed lines are the policy comment block". | deploy-engineer
2. minor | docs/deliverables.md:164 | The final-gate Terraform row says "The last Terraform applies were the cleanup X2 apply and the X3 destroy". The human's targeted `terraform destroy` of the last 3 addresses came after X3 (agent-report-147:12; manifest:114). It has no archived plan and no recorded commit. The row omits it, although D20 (line 36) mentions it. Judgement on agent-report-05's question: this is not a contradiction of the grant facts. It is an omission in exactly the row the human signs for "archived plan matches the documented final state". README Known limitations and final-report:627 do not claim "last applies", so they are not wrong. Manifest:14 and :350 use the same loose "last applies" phrase but name the targeted destroy in the next sentence, which is acceptable. | The human may sign a gate row implying the final state was reached only through archived plans. Fix: add "followed by the human's targeted destroy of the last 3 addresses (no archived plan; agent-report-147 item 3)". | documentation-engineer
3. minor | reports/final-report.md:574 | Says X3 "stopped ... on an S3 Vectors policy propagation race", stated as fact. The source, agent-report-147:10, labels this "**Inference:** the policy change had not yet propagated", and destroy-apply.log:902 shows only an explicit-deny AccessDenied. service-limits.md:120-121 and runbook.md:272 label it an inference correctly. Same class as prior F5. | An inference is stated as fact in the final report, which claims every statement comes from a committed file. Fix: "on an S3 Vectors AccessDenied (inferred policy propagation delay)". | documentation-engineer
ASSUMPTIONS:
- The block in scratchpad block.txt is what deploy-engineer verified. My comparison of it with manifest lines 255-336 was refused, so its identity with the manifest is unverified.
- "Documented final state" means decision-01's destroyed state (cleanup/20261127T044752Z).
- Link checking was a spot check, not exhaustive.
RISKS:
- If findings 2 or 3 are repaired, the README/docs checksums in manifest section 8 go stale. deploy-engineer must regenerate the block, and the docs and manifest should be re-checked together. Finding 1 changes only the manifest, which does not hash itself.
- After this APPROVE, deliverables.md:55 and :168, README:454 and final-report.md:10-12 still say "re-review pending", so the committed documents will show a stale review status. Either accept this as the as-of-revision snapshot (deliverables:11 defines "pending" that way) and record the APPROVE in human-gate.md, or run one more docs-plus-manifest round.
- Final-gate items that remain human decisions under decision-01: the bounded-pipeline rerun was not performed, query examples are archived only, and the cleanup rehearsal is the Phase 15 evidence. The documents label these honestly.
MANUAL ACTION REQUIRED:
- Run `sha256sum -c` on manifest section 8 (lines 255-336) from the repository root, because the reviewer cannot.
- Fill in `<STUDENT NAME>` and `<UNIVERSITY EMAIL>` (README.md, reports/final-report.md).
- Fill in the Phase 17 documentation commit and the release decision (manifest sections 1 and 9).
- Decide on the untagged `ScholarChain` IAM role.
- Decide whether to repair minor findings 1-3 before ratifying.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The human decides on minor findings 1-3. If they are repaired, the orchestrator routes 1 to deploy-engineer and 2-3 to documentation-engineer, then has deploy-engineer refresh the section 8 checksums. Then human verification of the checksums, human-gate.md, and the commit.
```

## Orchestrator checksum verification (2026-11-28)

The reviewer could not run `sha256sum`, so the orchestrator ran the check itself. It extracted manifest lines 255-336 (82 entries; the first line is the `README.md` hash `bcfe7493...`) to the session scratchpad and ran `sha256sum -c --quiet` from the repository root. The output was empty and the command exited 0, followed by `ALL-OK`. All 82 checksums match the current files.

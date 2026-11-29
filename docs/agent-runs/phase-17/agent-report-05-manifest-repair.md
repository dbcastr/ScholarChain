# Phase 17 agent report 05: deploy-engineer, repair 01 manifest part (verbatim)

```text
STATUS: COMPLETE
OWNER: deploy-engineer
WORK ORDER: Phase 17 repair 01, manifest part. Fix review-report-01 findings 2 (major) and 7 (minor) in reports/releases/phase-17-final-release-manifest.md, refresh section 8 after documentation-engineer's repair, and record revision 2. No deployment, no script execution, no AWS or aws-mcp calls.

FILES CREATED: none in the repository. Scratch only: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/scratchpad/manifest-rev1.md (copy of revision 1, used for the diff) and /tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/scratchpad/block.txt (the extracted checksum block).
FILES MODIFIED: /home/daniel/Projects/ScholarChain/reports/releases/phase-17-final-release-manifest.md (322 lines before, 354 after).

CHANGES (line numbers: revision 1 -> revision 2)
- Revision marker: line 3 -> 3, now names "Revision 2 (2026-11-28), after review-report-01". New "Revision history" table at lines 9-15: revision 1, and revision 2 listing findings 2 and 7 and the checksum refresh.
- Finding 2 (major):
  - Line 32 -> 39: the 558745d commit message's "unapplied" is now marked as true when it was committed, with a pointer to the later X2 apply. Added: `git log a0acffc..7533bfb -- infra` lists no commit.
  - Line 35 -> 42-48: the "no recorded apply carried this change" bullet is rewritten:
    - plan 2fd39e49 is the last **deployment** plan and did not contain the grant;
    - the grant was applied by the cleanup X2 cleanup-mode apply and destroyed by X3;
    - citations: cleanup-mode-plan.log:1264-1266, 1318 and 4035-4036 (the old policy at 4071-4075 lacks the action), cleanup-mode-apply.log:88-89 and destroy-apply.log:180-185;
    - both ran from a0acffc, `.tf`-identical to 7533bfb.
  - Line 72 -> 85-87: the heading "Last applied plan" becomes "Last deployment plan (2fd39e49)", with a note that it is not the last apply and lacks the grant.
  - Line 85 -> 101-115: new subsection "Last Terraform applies (Phase 15 cleanup, 2026-11-27)".
    - The a0acffc evidence: agent-report-147 items 1-2; evidence commit 492068c, whose parent is a0acffc; inventory-after-summary.md:11 HEAD a0acffc; the run logs record no commit.
    - `git diff --name-only a0acffc 7533bfb -- infra` lists no file.
    - A table: (1) X2 apply, "9 added, 40 changed, 9 destroyed" (cleanup-mode-apply.log:174), grant at lines 88-89; (2) X3 destroy, 347/350, experiment_operator policy and role destroyed, exit 30 at line 902; (3) the human's targeted destroy of the last 3 addresses (no commit recorded; the after-inventory that followed shows a0acffc).
  - Lines 90-91 -> removed. Those X3 and targeted-destroy rows moved into the new table.
  - Line 96 -> 124: the closing paragraph now says the deployment plan does not describe the last applies, which ran cleanup-mode.tfplan and destroy.tfplan from a0acffc. Final state: destroyed, 0 managed resources.
  - Line 316 -> 349: the tested-vs-deployed row adds the grant facts.
  - Line 317 -> 350: the final-gate Terraform row is rewritten to the four required statements (2fd39e49 last deployment plan without the grant; last applies X2, which applied the grant, and X3, from a0acffc, `.tf`-identical to 7533bfb; the human's targeted destroy of 3; destroyed, 0 managed resources).
  - Line 308 -> 341: notes that the committed plans of the last applies are in the checksum block.
- Finding 7 (minor):
  - Line 48 -> 61: the image reference uses `<account-id>`, pointing to the `account_id` field of docs/agent-runs/phase-15/plan-approval-13.md.
  - Line 78 -> 93: plan metadata says account `<account-id>` (same as the approval record).
  - Line 81 -> 96: the approval record row says account_id `<account-id>` (recorded in that file).
  - `grep -c <12-digit account ID>` on the manifest now returns 0.
- Checksum refresh, section 8:
  - Line 214 -> 242: heading "recomputed 2026-11-28 for revision 2".
  - Line 219 -> 247: the regenerate command adds infra/terraform/iam.tf, docs/agent-runs/phase-17/review-report-01.md and docs/agent-runs/phase-17/agent-report-04-docs-repair.md.
  - Line 222 -> 250-252: explains which 6 documentation hashes changed, that every evidence hash is unchanged, the 3 additions, and that the manifest cannot hash itself (take its blob hash from the human's commit).
  - Block lines 225-303 -> 255-336 (79 -> 82 entries). Changed: README.md bcfe7493..., docs/data-lineage.md 604610ee..., docs/deliverables.md 7752641d..., docs/runbook.md 94405bce..., docs/threat-model.md 59ffbf9b..., reports/final-report.md b74caa18.... Unchanged: api-reference, architecture, demo-script, evaluation, service-limits and both figures. New: iam.tf f98a7d2a..., review-report-01 cf6a365a..., agent-report-04 a6bf912f....

COMMANDS RUN (all read-only, plus the Write tool on the manifest):
- cat, sed -n, grep, awk (line lookups in the cleanup logs).
- git log, git show --stat 492068c, git diff --name-only/--stat a0acffc 7533bfb -- infra, git show a0acffc:infra/terraform/iam.tf, git diff b4ac442 7533bfb -- infra/terraform/iam.tf, git status --porcelain.
- sha256sum over all 82 files; `sha256sum -c --quiet` on the extracted block.
- cp of revision 1 to the scratchpad; diff of revision 1 against revision 2.
- The guard refused one compound verification command: it read an awk regex `$/` as a dynamic command word. I did not retry a variant. I ran the checks as separate literal commands instead.
- No sbt, no Terraform, no scripts, no AWS or aws-mcp.

TEST RESULTS: none run (Markdown only; no deployment, so no smoke test). The test counts in the manifest are unchanged and cited from test-report.md.
VALIDATION RESULTS:
- `sha256sum -c --quiet` over the 82-line block printed ALL-CHECKSUMS-OK.
- 0 occurrences of the 12-digit account ID remain.
- "no recorded apply" and "Last applied plan" no longer appear. "unapplied" remains only at line 14 (the revision note "no longer called unapplied") and line 39 (quoting the 558745d commit message, with the correction).
- Wording matches docs/deliverables.md:163-164, README.md:464-473 and reports/final-report.md:627-635: not in 2fd39e49, applied by X2 (cleanup-mode-apply.log:88-89), `.tf`-identical to 7533bfb, destroyed by X3, final state destroyed with 0 managed resources.
PREFLIGHT: not applicable (no execution). HEAD 7533bfb. The tree holds only the Phase 17 Markdown changes.
DEPLOYED REVISIONS AND IMAGE DIGESTS: unchanged historical values (b4ac442, sha256:a9d266bc..., task definitions :26).
HEALTH AND ALARMS: not applicable (environment destroyed).
ROLLBACK ACTIONS: none.

ASSUMPTIONS:
- The cleanup run 20261127T041036Z ran at a0acffc. The run logs record no commit, so this rests on three records: agent-report-147 items 1-2, evidence commit 492068c (parent a0acffc), and inventory-after-summary.md:11. The manifest says so.
- The commit of the human's targeted destroy is not recorded. The manifest says only that the after-inventory that followed recorded a0acffc.

RISKS:
- Line 1157 is not the grant. The work order and repair-01 cite cleanup-mode-plan.log lines 1157 and 1318. Line 1157 is inside `data.aws_iam_policy_document.emr_ec2` (header at 1090), which already had ListBootstrapActions in its old policy (line 3940, under `aws_iam_role_policy.emr_ec2`). Only line 1318 (experiment_operator data source, header at 1264) is the grant. The manifest cites 1264-1266, 1318 and 4035-4036.
- No infra file differs between a0acffc and 7533bfb, not even infra/terraform/README.md. review-report-01 said `git diff --stat a0acffc 7533bfb -- infra` changes only that README; I could not reproduce that. The conclusion (`.tf` identical) is the same.
- In the "last Terraform applies" sentence, deliverables.md:164 and the README/final-report bullets name X2 and X3 but not the human's targeted destroy. The README mentions the targeted destroy separately (around line 415). The manifest names it explicitly. This is not a contradiction, but documentation-engineer may want to align it. That is not my file.
- The 13 documentation checksums go stale again if documentation-engineer edits after re-review.

MANUAL ACTION REQUIRED: unchanged. The human fills in the Phase 17 documentation commit and the release decision (manifest sections 1 and 9), the identity placeholders, and decides about the `ScholarChain` IAM role.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer re-reviews the manifest and the documentation together (review-report-02), then human review and ratification; archive under docs/agent-runs/phase-17 (as agent-report-05).
```

Archiving note (orchestrator): the agent's report printed the 12-digit account ID literally in the `grep -c` command of the Finding 7 entry. The archive replaces it with `<12-digit account ID>`, so the redaction stays consistent. No other change.

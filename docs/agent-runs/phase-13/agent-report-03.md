# Phase 13, agent report 03: deploy-engineer (step 2b: evidence archive and cleanup dry run)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: deploy-engineer
WORK ORDER: Phase 13, step 2b (docs/agent-runs/phase-13/step-02.md, sections "2b. deploy-engineer" and "Both"). This was not a deployment.

Summary: Item 1 is done. The local evidence archive was created, checks out against its checksums, and contains no plan.tfplan, state or secret file. Item 2 is blocked. The cleanup inventory failed at its first AWS call (exit 40) because the AWS credentials in this session are invalid. It wrote no inventory. This is a credentials problem for the human, not a script defect. Separately, I found one low-severity defect in archive-evidence.sh for infra-engineer (see RISKS).

FILES CREATED (all in my territory, untracked, not committed):
- /home/daniel/Projects/ScholarChain/reports/deployments/phase-13-plan/evidence/ (12 files: archive.json, SHA256SUMS, and 10 copied items)

FILES MODIFIED: none

COMMANDS RUN (exact command, exit code, output):

1. Read-only preflight: `ls -la` on the four source directories and reports/deployments, plus `git rev-parse HEAD` and `git status --porcelain`. Exit 0.
   - HEAD is 109fb36e1b92d205a48b6a6587bd95015d1256a3.
   - The tree is dirty with the expected Phase 13 changes (9 modified files under scripts/ and infra/; untracked docs/agent-runs/phase-13/ and new scripts). This is expected because this was not a deployment.
   - All four sources exist. reports/deployments/phase-13-plan did not exist yet.
   - Both plan directories contain plan.tfplan, plan.log and plan.txt. None of these was archived (verified below).

2. `scripts/archive-evidence.sh --kind deployment --id phase-13-plan --plan-dir infra/terraform/.terraform/plans/course/20261111T175903Z-defaults --plan-dir infra/terraform/.terraform/plans/course/20261111T175934Z-all-toggles --check-dir target/check/20261111T194833Z-109fb36e1b92 --package-dir target/package/20261111T190310Z-109fb36e1b92`
   I ran it from the repository root. The options match the script's header. I gave no metrics options, so it made no AWS call. EXIT=0. Output:
   ```
   ==> [archive-evidence] STEP preflight
       [archive-evidence] destination reports/deployments/phase-13-plan/evidence
   ==> [archive-evidence] STEP resolve and confine every source (real paths under each option's documented root)
       [archive-evidence] 4 source(s) resolved inside the repository
   ==> [archive-evidence] STEP plan directory infra/terraform/.terraform/plans/course/20261111T175903Z-defaults
   ==> [archive-evidence] STEP plan directory infra/terraform/.terraform/plans/course/20261111T175934Z-all-toggles
   ==> [archive-evidence] STEP check results target/check/20261111T194833Z-109fb36e1b92
   ==> [archive-evidence] STEP package manifest target/package/20261111T190310Z-109fb36e1b92
   ==> [archive-evidence] STEP archive.json and SHA256SUMS
   ==> [archive-evidence] STEP move into place
   ARCHIVE reports/deployments/phase-13-plan/evidence (10 files, 0 referenced)
   ==> [archive-evidence] RESULT PASS evidence archived to reports/deployments/phase-13-plan/evidence (local only; commit it to keep it)
   ```

3. Inside the archive: `find . -type f -printf '%p %s\n' | sort; cat SHA256SUMS; sha256sum -c SHA256SUMS`. Exit 0, VERIFY_EXIT=0, all 10 entries OK. Files with sizes in bytes:
   ```
   ./SHA256SUMS 1110
   ./archive.json 3283
   ./checks/20261111T194833Z-109fb36e1b92/check.log 114793
   ./checks/20261111T194833Z-109fb36e1b92/summary.json 2041
   ./packages/20261111T190310Z-109fb36e1b92/SHA256SUMS 417
   ./packages/20261111T190310Z-109fb36e1b92/package-manifest.json 2188
   ./plans/20261111T175903Z-defaults/metadata.json 818
   ./plans/20261111T175903Z-defaults/plan.sha256 78
   ./plans/20261111T175903Z-defaults/summary.json 10352
   ./plans/20261111T175934Z-all-toggles/metadata.json 886
   ./plans/20261111T175934Z-all-toggles/plan.sha256 78
   ./plans/20261111T175934Z-all-toggles/summary.json 12397
   ```
   - No plan.tfplan, plan.log, plan.txt, state, tfvars, environment, key or credential file is present.
   - My first try at this check also ran a `find -name` over secret-file name patterns. The guard blocked it under the secret-file policy, and I did not retry a variant. The full file listing above shows the same thing.

4. `sha256sum` of the archived and original packages/.../SHA256SUMS, and `cmp` of both plan.sha256 files against their sources. Exit 0.
   - Both package SHA256SUMS hashes are 0681eee3e20aba95d9907dbde84363a54b0eaf13ec443828ad73aaa82697e754, which matches archive.json.
   - Both plan.sha256 files are identical to their sources (same-defaults, same-toggles).
   - Plan checksums: defaults b1e4160b04163f91565f253e5b10ad68b06dd010841c04ed88672f0e9dd3181f; all-toggles 7a026f18ee9ef5056fb3de65143124668643e1dae712cdea8810c63f55afd5aa.
   - A combined jq summary attempt was blocked by the guard because a jq object key was named `env`. I read the files with the Read tool instead.

5. `scripts/cleanup.sh --env course --dry-run`, as the whole tool call with no wrapper, redirection, pipe or extra flag. EXIT=40. Output:
   ```
   ==> [cleanup] STEP preflight

   aws: [ERROR]: An error occurred (InvalidClientTokenId) when calling the GetCallerIdentity operation: The security token included in the request is invalid.
   ERROR [cleanup] sts get-caller-identity failed
   ==> [cleanup] RESULT FAIL exit=40 sts get-caller-identity failed
   ```

6. `ls -la reports/deployments/; ls -la reports/deployments/cleanup; git status --porcelain`. Exit 0 overall; the `ls` of reports/deployments/cleanup failed because the directory does not exist. The cleanup run created nothing. The only new untracked path is reports/deployments/phase-13-plan/.

7. A grep of scripts/cleanup.sh was blocked by the guard (gated-script naming rule). I read the file header with the Read tool instead.
   - The STS call (line 100) runs before the evidence directory is created (line 112). So exit 40 is the documented "AWS failed" code, and it stops before any write.
   - The script uses the session's default credential chain and has no read-only profile option.

ARCHIVE SUMMARY: /home/daniel/Projects/ScholarChain/reports/deployments/phase-13-plan/evidence

archive.json:
- Header fields: schemaVersion scholarchain-evidence-archive-v1; kind deployment; archiveId phase-13-plan; experimentId null; gitSha 109fb36e1b92d205a48b6a6587bd95015d1256a3; treeDirty true; createdAt 2026-11-12T19:29:14Z.
- items: 10 entries, each with source, archivedAs, sha256 and bytes. They are the metadata.json, summary.json and plan.sha256 of each plan directory, the check summary.json and check.log, and the package-manifest.json and SHA256SUMS.
- referencedFiles []; metricsWindow null.
- excluded: "plan.tfplan files, Terraform state, environment, key and credential files are never archived".

SHA256SUMS: 10 lines covering archive.json and 9 of the 10 copied items, all verified OK. The copied file it leaves out is packages/20261111T190310Z-109fb36e1b92/SHA256SUMS (see RISKS).

What the archived evidence says:
- Plan metadata, defaults: environment course, local backend, account 577638354140, Region us-east-1, git_sha 109fb36, tree_dirty true, Terraform 1.17.1, AWS provider 6.72.0, var file environments/course.tfvars, placeholder email, counts add 270 / change 0 / destroy 0 / replace 0.
- Plan metadata, all-toggles: the same, plus course-all-toggles.tfvars, counts 329 / 0 / 0 / 0. Both match the Phase 12 review plans.
- Check summary: scholarchain-check-v1, gitSha 109fb36, treeDirty true, finishedAt 2026-11-11T20:01:09Z, passed true. All gates G1 to G11 passed with exit code 0 (constitution, hook tests, JSON, hook syntax, sbt check, datasets, bash -n, shellcheck, self-tests, terraform fmt, terraform validate).
- Package manifest: scholarchain-package-v1, dirty true. Job sha256 values: hadoop 4ec6452a..., entityResolution 6a49bb1f..., sparkAnalytics 3545e215.... Local image scholarchain-services:109fb36e...-dirty, image_id sha256:dc48f875.... Nothing was pushed.

CLEANUP INVENTORY: none was produced. No reports/deployments/cleanup/<stamp>/ directory exists, so there are no T1 to T5 sections to summarize. The script stopped at the STS preflight, before any inventory call and before any write.

TEST RESULTS: No smoke test was run, because this was not a deployment. The archive integrity check (`sha256sum -c SHA256SUMS`) passed: 10 of 10 OK.

VALIDATION RESULTS:
- Archive created (exit 0) and confined to my territory.
- archive.json and SHA256SUMS both exist; all checksums verify.
- No plan.tfplan, state or secret file was copied.
- The plan checksums are identical to their sources.
- Cleanup dry run: FAILED, exit 40, invalid session credentials. No mutation and no file written.

PREFLIGHT:
- Commit SHA 109fb36e1b92d205a48b6a6587bd95015d1256a3. The tree is dirty with the expected Phase 13 working-tree changes. Not a deployment, so no clean-tree gate applies.
- Plan checksums as listed above.
- Account 577638354140 and Region us-east-1, as recorded in the plan metadata.
- Environment course.
- Approval reference: step-02.md (an operator run, not a deployment approval).

DEPLOYED REVISIONS AND IMAGE DIGESTS: none (nothing deployed).
HEALTH AND ALARMS: not applicable.
ROLLBACK ACTIONS: none.

ASSUMPTIONS:
- I used the session's AWS environment as-is, as the work order requires. I did not try another profile, because any other cleanup form is forbidden.
- The archived check and package results are from 2026-11-11 runs on the dirty tree at 109fb36, as the work order named them. They may not reflect the scripts as edited by later Phase 13 repairs.

RISKS:
- Defect for infra-engineer (low severity). The archive's top-level SHA256SUMS does not cover the copied packages/<run>/SHA256SUMS.
  - Cause: scripts/lib/evidence.sh line 154 runs `find . -type f ! -name SHA256SUMS`, which excludes every file named SHA256SUMS at any depth, not just the top-level one.
  - The header of scripts/archive-evidence.sh (lines 48-49) promises "SHA256SUMS over every other file".
  - Effect: `sha256sum -c SHA256SUMS` cannot detect tampering of that nested file. Its sha256 is still recorded in archive.json (0681eee3...), and it matches the source.
  - Likely fix: exclude only `./SHA256SUMS` (for example `! -path ./SHA256SUMS`), and add a self-test.
- The archive records treeDirty true. The final evidence should be re-archived from the committed tree if a clean provenance is required. A new archive needs a new --id, because the script refuses to overwrite with exit 26.

MANUAL ACTION REQUIRED:
1. Human: export valid read-only AWS credentials in the environment of the shell that launches Claude Code (for example `AWS_PROFILE` pointing at the read-only principal, or refreshed SSO or session credentials). The current ones return InvalidClientTokenId on sts GetCallerIdentity. Then restart the session and re-run step 2b item 2 with exactly `scripts/cleanup.sh --env course --dry-run`.
2. Human: decide whether to commit reports/deployments/phase-13-plan/evidence/ with the phase.
3. Orchestrator: route the SHA256SUMS defect to infra-engineer.

BLOCKED-ON OWNER: human architect, for the cleanup inventory, which needs valid session AWS credentials. Separately, infra-engineer for the low-severity archive defect (does not block).

BLOCKED-ON EVIDENCE: `scripts/cleanup.sh --env course --dry-run` exit 40: "An error occurred (InvalidClientTokenId) when calling the GetCallerIdentity operation: The security token included in the request is invalid." / "ERROR [cleanup] sts get-caller-identity failed". No reports/deployments/cleanup/ directory was created.

NEXT GATE: human review of this report; archive under docs/agent-runs/phase-13; re-run of the cleanup dry run after credentials are fixed; code-reviewer review of the Phase 13 diff.
```

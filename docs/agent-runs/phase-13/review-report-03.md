# Phase 13, review report 03: code-reviewer (review of repair 02)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only review of Phase 13 repair 02 (R1 from review-report-02, S1 from agent-report-03), as described in /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/repair-02.md. I checked the owner's claims in agent-report-05.md.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- cat / sed -n / grep on: repair-02.md, review-report-02.md, agent-report-05.md, scripts/lib/evidence.sh, scripts/lib/common.sh, scripts/lib/experiment.sh, scripts/smoke-test.sh, scripts/tests/stubs/curl, scripts/tests/lib/harness.sh, scripts/tests/test-evidence-lib.sh, scripts/tests/test-smoke-test.sh, scripts/tests/test-experiment-lib.sh. I read scripts/archive-evidence.sh with the Read tool: the guard refused a grep of it, and I did not retry a variant.
- git diff --stat HEAD, git status --porcelain --untracked-files=all, git diff HEAD -- scripts/cleanup.sh scripts/deploy.sh
- find -newer / -newermt on scripts/, infra/, experiments/ and reports/deployments/phase-13-plan to get modification times; ls --time-style=full-iso
- jq on target/check/20261112T195608Z-109fb36e1b92/summary.json; grep and sed -n on its check.log
- bash -n on the 5 changed files: all ok, no output
- shellcheck -x -P SCRIPTDIR -S style on the 5 changed files, from the repository root: exit 0, no output
TEST RESULTS: not run (reviewer is read-only). I cite the owner's check.log as observed in the file.
VALIDATION RESULTS: bash -n and shellcheck are clean on all 5 changed files (observed in this review).
VERDICT: APPROVE

STATUS OF ROUTED FINDINGS
- S1 (minor): FIXED.
- R1 (nit): FIXED.

1. S1. scripts/lib/evidence.sh:150-155 now reads `sums="$(cd "$stage" && find . -type f ! -path ./SHA256SUMS -print0 | ...)"`.
   - Because find runs from inside the stage with start point `.`, every path it prints begins with `./`. `-path ./SHA256SUMS` contains no wildcard, so it matches only the top-level file.
   - A nested file prints as `./packages/<run>/SHA256SUMS`, does not match, and is now covered.
   - The `sed 's|  \./|  |'` that removes the `./` prefix is unchanged.
   - The test is at test-evidence-lib.sh:54-73. Against the old `! -name SHA256SUMS`:
     - The nested file would be left out of the list, so "lists the nested" fails (0 instead of 1).
     - The list would have 2 lines instead of 3, so "lists all three" fails.
     - A tampered nested file would go undetected, so "tampered ... detected" fails.
     - That is exactly the 3 failures the owner reports, and the 97→102 delta matches the 5 new assertions.
   - The header now matches the code: evidence.sh:150-153 and archive-evidence.sh:48 ("SHA256SUMS over every other file").
   - The existing archive under reports/deployments/phase-13-plan/ was not touched: every file has mtime 2026-11-12 13:29, before the 13:45 work order.

2. R1. X1 is at smoke-test.sh:294-296. Each condition now has a case at test-smoke-test.sh:175-201, using stubs/curl:177-193:
   - **status==200:** explain-wrong-status returns code 202 with a valid body. The test asserts X1 false, and "detail shows the 202".
   - **schemaVersion:** explain-wrong-schema (explain-response-v0).
   - **queryId equality:** explain-other-query. The response names qry-stub-other while the requested ID is qry-stub-1. The bounds stay 100/50/6, which the test asserts.
   - **graphLimit:** explain-over-bound (existing).
   - **vectorLimit:** explain-over-vector, 51 against a configured 50. Both values are asserted from the evidence.
   - **maxPathDepth:** explain-over-depth (existing).
   - **plan presence:** explain-no-plan (existing). Without the null guard, jq's `null <= 100` is true, so this case does catch that mutant.

   Each scenario changes exactly one variable in the stub, and each case asserts `result X1 == false`. So if that one condition is removed, X1 passes and the assertion fails. A non-zero exit from another failing check cannot mask the mutant: in wrong-status, H4:explain-api also fails, but the test asserts X1 itself.

   The other checks are asserted to pass:
   - over-vector: Q1, E1, I1, I2, H4
   - other-query: Q1, H4
   - wrong-schema: Q1, H4
   - wrong-status: Q1, I1, I2

   sc_t_grep uses `grep -E`, so `\{queryId\}` matches literal braces. smoke-test.sh did not change (mtime 2026-11-11 13:45, before review-report-02).

3. Clean-tree test (test-experiment-lib.sh:273-291). Under the normal invocation it cannot touch the real repository:
   - tree_repo is `${SC_T_TMP}/tree-repo`. SC_T_TMP comes from `mktemp -d ${TMPDIR:-/tmp}/scholarchain-selftest.XXXXXX` (harness.sh:42).
   - `git init -q` gets that absolute path.
   - Both calls run in subshells with `SC_REPO_ROOT="$tree_repo"`, and sc_require_clean_tree uses only `git -C "$SC_REPO_ROOT" status` (common.sh:73-79), which is read-only.
   - The only write is untracked.txt inside the throwaway directory.
   - Cleanup is the harness EXIT trap (harness.sh:45). experiment.sh installs its own traps only inside sc_run_guard_install, which runs in the separate driver process, so the harness trap is not replaced.
   - One gap: GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE are not cleared. See T1.

4. Counts.
   - test-smoke-test: 106. I counted each assertion by hand: pass 32, missing 7, ev404 4, dup 7, replaynewq 6, replaynewh 3, conflictok 4, conflictcode 3, explain (existing) 9, R1 block 17, wrongerr 3, nokey 5, off 4, unhealthy 2. That is 89 + 17.
   - test-evidence-lib: 102 = 97 + 5.
   - test-experiment-lib: 74 = 70 + 4.
   - The baselines 97/70/89 match review-report-02:33 and agent-report-02:134.
   - check.log lines 1143, 1229 and 1392 show 102/0, 74/0 and 106/0, then "RESULT PASS 5 test files" and "RESULT PASS all 11 gates passed".
   - summary.json: passed true, all 11 gates passed with exitCode 0, finishedAt 2026-11-12T20:25:31Z, gitSha 109fb36e, treeDirty true.
   - The run directory was created at 13:56:08 local. The last edit under scripts/** was test-experiment-lib.sh at 13:53:19 local, so the run started after it and finished at 14:25:31 local.
   - The only files under scripts/ or infra/ modified after review-report-02 (2026-11-11 14:28) are the 5 repair-02 files. All repair-01 files are older.

5. Phase 13 sanity checks.
   - **cleanup.sh:** the argument parser (lines 71-89: env_name, mode, confirm, extra_var_files, and the while/case loop through the required-flags check) does not appear in any diff hunk against HEAD. The hunks are the header, the `sc_require_clean_tree` added after the existing execute gates, and the T5 inventory. So the parser is byte-identical to HEAD. --execute still requires a TTY, env course and the --confirm check; the clean-tree gate is added after them.
   - **deploy.sh:** the diff only adds things: the smoke-input preflight before any mutation (exit 11), recording of deployed-images.json, and SUCCEEDED_EVIDENCE_INCOMPLETE (exit 40, no rollback). No hunk touches the clean-tree, approval-record, plan-checksum or account gates. Its mtime is older than repair 01.
   - archive-evidence.sh and run-experiment.sh are now mode 755 (observed).

FINDINGS:
T1 | nit | /home/daniel/Projects/ScholarChain/scripts/tests/test-experiment-lib.sh:279-284 (harness.sh:20-38 does not clear git variables)
- **Defect:** the throwaway-repo test does not unset GIT_DIR, GIT_WORK_TREE or GIT_INDEX_FILE. A grep over scripts/ finds no handling of them anywhere.
- **Failure scenario:** `./scripts/check.sh` is started from an environment that exports an absolute GIT_DIR for the real repository, for example from a git hook.
  - `git init -q "$tree_repo"` then reinitializes the real .git. git documents this as safe: it does not overwrite existing files.
  - `git -C "$tree_repo" status` then reads the real repository, so rc_clean becomes 20 and the test fails loudly.
- **Impact:** a spurious self-test failure in an unusual environment; no data loss. In the normal invocation it has no effect.
- **Fix (optional):** run the two git steps under `env -u GIT_DIR -u GIT_WORK_TREE -u GIT_INDEX_FILE`, or unset these variables in sc_t_isolate.
- **Owner:** infra-engineer. Not blocking.

T2 | nit | /home/daniel/Projects/ScholarChain/scripts/tests/test-evidence-lib.sh:66
- **Defect:** "SHA256SUMS does not list the top-level SHA256SUMS" passes vacuously.
  - sc_ev_checksums computes the list before it writes the file, and the stage holds no top-level SHA256SUMS when it is called.
  - So the assertion would also pass if the `! -path ./SHA256SUMS` exclusion were deleted.
- **Impact:** none in the current call path. archive-evidence.sh:299 calls it once on a fresh stage, and every copied file has an archive prefix (plans/, checks/, packages/, ...), so the exclusion is only defensive.
- **Fix (optional):** call sc_ev_checksums twice on the same stage, or pre-create a top-level SHA256SUMS, and assert the line count.
- **Owner:** infra-engineer. Not blocking.

ASSUMPTIONS:
- The git behaviour cited in T1 (git init honours $GIT_DIR; reinitializing is non-destructive) is from git's documentation. I did not run it.
- That check.sh's G9 ran the working-tree files is inferred from the timestamps and the matching new assertion names in check.log.
- I did not reproduce the owner's mutation proof (scratch mutate_x1.py). I confirmed R1 instead by reading the stub and assertions condition by condition.

RISKS:
- The existing archive reports/deployments/phase-13-plan/evidence/SHA256SUMS still leaves out the nested packages/.../SHA256SUMS. Its integrity still holds through archive.json's per-item sha256. Re-archiving under a new ID is a deploy-engineer and human decision.
- explain-wrong-status is a synthetic 202 scenario. Its purpose is test strength only.

MANUAL ACTION REQUIRED: none. F5 is resolved: both scripts are 755.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator may route T1 and T2 (nits, optional) to infra-engineer. Otherwise Phase 13 goes to the human gate and ratification. No apply.
```

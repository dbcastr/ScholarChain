# Phase 13, agent report 06: infra-engineer (repair 03: T1, T2)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 13, repair 03 (/home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/repair-03.md): fix T1 and T2 from review-report-03.

Summary: I fixed both nits. Each new or changed test fails against the unfixed code; I showed this in scratch copies only. The final `./scripts/check.sh` run passed all 11 gates, and it started after my last edit.

FILES CREATED: none in the repository. The scratch mutation copies are under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/f3ab105b-e10f-4ba0-8862-c61418334db8/scratchpad/mut-r03/ (base, t1-test, t1-isolate, t2, plus *.log files).

FILES MODIFIED (all already untracked Phase 13 files):
- /home/daniel/Projects/ScholarChain/scripts/tests/lib/harness.sh
  - New function `sc_t_git_env_clear`. It unsets GIT_DIR, GIT_WORK_TREE, GIT_INDEX_FILE, GIT_COMMON_DIR, GIT_OBJECT_DIRECTORY, GIT_ALTERNATE_OBJECT_DIRECTORIES and GIT_NAMESPACE.
  - `sc_t_isolate` now calls it, so it applies to every self-test file. The header comment is updated.
- /home/daniel/Projects/ScholarChain/scripts/tests/test-experiment-lib.sh (T1)
  - The clean-tree case is now a function, `clean_tree_case <name>`. Its `git init` and both `sc_require_clean_tree` calls each run in a subshell that calls `sc_t_git_env_clear` first.
  - The existing block keeps its 4 assertions.
  - New block with a decoy repository: a second throwaway repo at `${SC_T_TMP}/decoy-repo` containing its own untracked `decoy-only.txt`. The test asserts the decoy is inside SC_T_TMP (and exits otherwise), exports GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE to point at the decoy, runs `clean_tree_case`, then clears them. Five assertions: the clean tree gives 0; the dirty tree gives 20; the refusal lists `untracked.txt`; it does not list `decoy-only.txt`; and the test's own `.git` was created.
  - New harness check: a child bash with the decoy variables in its environment sources harness.sh, calls `sc_t_isolate`, and must print `unset|unset|unset`.
  - No variable ever names the real repository.
- /home/daniel/Projects/ScholarChain/scripts/tests/test-evidence-lib.sh (T2)
  - After the first `sc_ev_checksums` on the nested stage, the test saves a copy of the result and runs `sc_ev_checksums` again on the same stage. A top-level SHA256SUMS now exists for that second run.
  - It then asserts: exactly 3 lines; 0 lines matching `  SHA256SUMS$` (the existing assertion, moved after the second run so it can fail); and the second run's file is byte-identical to the first (`cmp`).
- /home/daniel/Projects/ScholarChain/scripts/README.md: the "Offline self-tests" section now describes the git-variable clearing, the decoy clean-tree case and the second checksum run.

COMMANDS RUN:
- bash -n on harness.sh, test-experiment-lib.sh and test-evidence-lib.sh: all 3 ok.
- `shellcheck -x -P SCRIPTDIR -S style` on the same 3 files: exit 0, no output.
- `bash scripts/tests/test-experiment-lib.sh`: 81 passed, 0 failed (was 74; 7 new assertions).
- `bash scripts/tests/test-evidence-lib.sh`: 104 passed, 0 failed (was 102; 2 new, 1 moved).
- `bash scripts/tests/test-script-docs.sh` after the README edit: 12 passed, 0 failed.
- Mutation proofs in scratch copies of `scripts/` (below).
- `./scripts/check.sh`, twice and one after the other. Before each run, pgrep showed no sbt running.
  - Run 1 (target/check/20261112T204906Z-109fb36e1b92) passed all 11 gates. It started at 20:49:06Z, 22 s before my README edit at 20:49:28Z.
  - So I ran it again. Run 2 (target/check/20261112T210913Z-109fb36e1b92) is the one I report. It started at 21:09:13Z, after every edit: harness.sh 20:47:23Z, test-experiment-lib.sh 20:47:42Z, test-evidence-lib.sh 20:47:49Z, README.md 20:49:28Z.

TEST RESULTS (proof that each test fails against the unfixed code)
All mutants were applied with the Edit tool to scratch copies. The repository was never changed for a proof. `diff -r` against the unmutated base copy shows only the intended lines. The base copy passes 81/0 and 104/0.
- T1, test-level mutant (t1-test): the three `sc_t_git_env_clear` lines removed from `clean_tree_case`. That is the original, unfixed git logic. Result: 77 passed, 4 failed, rc=1:
  - FAIL with a decoy GIT_DIR exported, the clean throwaway tree still passes (expected '0', got '20')
  - FAIL the refusal lists the test's own untracked file (no line matching /untracked\.txt/ in tree-repo-inherited.out)
  - FAIL the refusal does not list the decoy's file
  - FAIL git init created the test's own repository, not a reinitialised decoy
- T1, harness mutant (t1-isolate): the `sc_t_git_env_clear` call removed from `sc_t_isolate`. Result: 80 passed, 1 failed, rc=1:
  - FAIL sc_t_isolate unsets GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE (expected 'unset|unset|unset', got '/tmp/scholarchain-selftest.XE0rdL/decoy-repo/.git|...decoy-repo|...decoy-repo/.git/index')
- T2 mutant (t2): `! -path ./SHA256SUMS` removed from `sc_ev_checksums` in lib/evidence.sh. Result: 100 passed, 4 failed, rc=1:
  - FAIL a second run over a stage with a top-level SHA256SUMS still lists exactly three files (expected '3', got '4')
  - FAIL SHA256SUMS does not list the top-level SHA256SUMS (expected '0', got '1')
  - FAIL the second run writes the same SHA256SUMS as the first
  - FAIL SHA256SUMS with a nested SHA256SUMS verifies (sha256sum reports "SHA256SUMS: FAILED")

VALIDATION RESULTS
- fmt / validate: G10 and G11 below.
- bash -n: 3 of 3 changed scripts ok.
- shellcheck: exit 0 on the 3 changed files; G8 is clean across scripts/.
- security scan: not applicable. No Terraform changed.

./scripts/check.sh, run 2 (target/check/20261112T210913Z-109fb36e1b92, from summary.json):

| Gate | Check | Result | Seconds | Detail |
|---|---|---|---|---|
| G1 | agent constitution | passed, exit 0 | 14 | "RESULT: PASS" |
| G2 | hook regression cases | passed, exit 0 | 176 | test-hooks: 796 passed, 0 failed |
| G3 | JSON configuration parse | passed, exit 0 | 0 | |
| G4 | hook syntax (bash -n) | passed, exit 0 | 0 | |
| G5 | sbt check | passed, exit 0 | 2594 | see below |
| G6 | dataset validation (offline) | passed, exit 0 | 58 | validator 48/0, fetch-script 24/0, bounded-transfer 28/0 |
| G7 | shell syntax of scripts/, stubs, infra/emr/ | passed, exit 0 | 0 | |
| G8 | shellcheck -x -P SCRIPTDIR -S style | passed, exit 0 | 13 | |
| G9 | script self-tests | passed, exit 0 | 40 | see below |
| G10 | terraform fmt -recursive -check | passed, exit 0 | 1 | |
| G11 | terraform init -backend=false and validate | passed, exit 0 | 14 | |

- G5 detail: sbt "Passed" lines were 381, 381, 140, 425 (2 ignored), 292 (3 ignored), 196, 116, 286, 137, 15, then 5. The final line was "[success] Total time: 2562 s".
- Final line: `==> [check] RESULT PASS all 11 gates passed`.
- summary.json: passed true, gitSha 109fb36e1b92d205a48b6a6587bd95015d1256a3, treeDirty true, finishedAt 2026-11-12T21:57:44Z.

Self-test counts (G9):

| Test file | Passed | Failed | Change |
|---|---|---|---|
| test-evidence-lib | 104 | 0 | was 102 |
| test-experiment-lib | 81 | 0 | was 74 |
| test-metrics-lib | 16 | 0 | |
| test-script-docs | 12 | 0 | |
| test-smoke-test | 106 | 0 | |

G9 ended with "[script-tests] RESULT PASS 5 test files".

PLAN SUMMARY: not applicable. No Terraform changed and no plan was run.
REQUIRED ENVIRONMENT VARIABLES (names only): none new. The self-tests now also clear GIT_DIR, GIT_WORK_TREE, GIT_INDEX_FILE, GIT_COMMON_DIR, GIT_OBJECT_DIRECTORY, GIT_ALTERNATE_OBJECT_DIRECTORIES and GIT_NAMESPACE.
HUMAN APPROVAL POINTS: phase ratification only.

ASSUMPTIONS:
- I made the fix at both levels the work order offered: `sc_t_isolate` covers every test file, and `clean_tree_case` clears the variables itself so it holds even after a test exports its own. Each level has its own test, and each test fails against its own mutant.
- I did not change `sc_require_clean_tree` in lib/common.sh. Honouring an inherited GIT_DIR there is correct for production use, and the finding is about the test.

RISKS:
- The guard refused one shell form I tried first: a sed mutation in scratch whose `s|...|` delimiters it read as a command word. I did not retry a variant; I applied the scratch mutants with the Edit tool instead. No repository file was touched by that attempt.
- Unchanged from review-report-03: the existing archive reports/deployments/phase-13-plan/evidence/SHA256SUMS still leaves out the nested packages SHA256SUMS. Re-archiving is for deploy-engineer and the human to decide.

MANUAL ACTION REQUIRED: none.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code review of the repair-03 diff (the 4 files above) and human sign-off. No apply.
```

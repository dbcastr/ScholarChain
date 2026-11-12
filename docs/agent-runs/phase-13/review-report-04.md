# Phase 13, review report 04: code-reviewer (review of repair 03)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only review of Phase 13 repair 03 (T1 and T2 from review-report-03), per /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/repair-03.md. I checked the owner's claims in agent-report-06.md.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- Read / sed -n / grep on repair-03.md, review-report-03.md, agent-report-06.md, scripts/tests/lib/harness.sh, scripts/tests/test-experiment-lib.sh (lines 1-30 and 265-348), scripts/tests/test-evidence-lib.sh (lines 40-100), scripts/lib/evidence.sh (lines 140-175), scripts/lib/common.sh (git call sites, lines 28-36), scripts/tests/test-script-docs.sh, scripts/tests/run-script-tests.sh, scripts/README.md (lines 106-142), and step-02-cleanup-human.md
- grep for GIT_ and git across scripts/ and scripts/tests/, and for sc_t_isolate and source order in all 5 test files
- find -newer review-report-03.md on scripts/, infra/ (excluding .terraform), experiments/, reports/, .claude/, modules/ and datasets/; ls --time-style=full-iso; git status --porcelain --untracked-files=all -- scripts infra
- jq on target/check/20261112T210913Z-109fb36e1b92/summary.json; grep and sed -n on its check.log
- diff -r between the owner's scratch copies (mut-r03/base, t1-test, t1-isolate, t2) and against the working tree; grep on the mutant logs
- bash -n on the 3 changed scripts: all ok, no output
- shellcheck -x -P SCRIPTDIR -S style on the 3 changed scripts, run from the repository root: exit 0, no output
TEST RESULTS: not run (reviewer is read-only). I cite the owner's check.log and scratch mutant logs as I observed them in the files.
VALIDATION RESULTS: bash -n and shellcheck are clean on harness.sh, test-experiment-lib.sh and test-evidence-lib.sh (observed in this review).
VERDICT: APPROVE

STATUS OF ROUTED FINDINGS
- T1 (nit): FIXED.
- T2 (nit): FIXED.

1. T1: isolation (harness.sh:27-30 and 40; test-experiment-lib.sh:285-346)
   - **The fix works at two levels.**
     - `sc_t_git_env_clear` unsets GIT_DIR, GIT_WORK_TREE, GIT_INDEX_FILE, GIT_COMMON_DIR, GIT_OBJECT_DIRECTORY, GIT_ALTERNATE_OBJECT_DIRECTORIES and GIT_NAMESPACE.
     - `sc_t_isolate` calls it at line 40, before any test file sources common.sh. I checked the order in all 5 test files: isolate comes first. So common.sh:32 (`git rev-parse --show-toplevel`) also finds the repository normally.
     - `clean_tree_case` clears the variables again inside each of its 3 subshells (lines 287-301): one for `git init`, two for `sc_require_clean_tree`. A variable the test exports afterwards therefore cannot leak in.
   - **The decoy test cannot point at the real repository.**
     - `decoy` is always `${SC_T_TMP}/decoy-repo` (line 317). SC_T_TMP comes from `mktemp -d` under set -euo pipefail.
     - `git init -q "$decoy"` (line 318) runs after isolate, and no file in scripts/ sets a GIT_ variable, so it always creates `decoy/.git`.
     - Even if TMPDIR pointed inside the checkout, GIT_DIR would name the decoy's own nested `.git`, never the real one.
     - The exported variables are cleared again at line 329. If the test aborts between lines 327 and 329, the variables die with the test process (run-script-tests.sh runs each test file as its own `bash` process), and the EXIT trap removes SC_T_TMP.
   - **The new assertions fail without the fix.**
     - Without the clearing, `git init` with an absolute GIT_DIR reinitialises the decoy and creates no `tree-repo-inherited/.git`. `git -C repo status` with GIT_DIR and GIT_WORK_TREE set then reports the decoy's `decoy-only.txt`.
     - So 4 assertions fail: rc_clean 20 instead of 0; `untracked.txt` not listed; `decoy-only.txt` listed; no `.git` created. "rc_dirty 20" passes by coincidence, as expected.
     - The owner's scratch copies match this:
       - `diff -r base t1-test` shows only the 3 removed `sc_t_git_env_clear` lines, and t1-test.exp.log reads 77/4 with exactly those 4 FAILs.
       - `diff -r base t1-isolate` shows only harness.sh:40 removed, and the log reads 80/1, with the iso_vars FAIL showing the 3 decoy paths.
     - `diff -r base` against the working tree differs only in README.md, so the base copy is the reviewed code.
   - The harness check (lines 343-346) runs a child bash that inherits the decoy variables, sources harness.sh and runs `sc_t_isolate`. A sound direct test.

2. T2: SHA256SUMS exclusion (test-evidence-lib.sh:66-77; evidence.sh:156)
   - The first `sc_ev_checksums` writes the top-level SHA256SUMS. The second run's `find` then sees it, so `! -path ./SHA256SUMS` is now load-bearing.
   - With the exclusion removed, 4 assertions fail:
     - 4 lines instead of 3.
     - `grep -c '  SHA256SUMS$'` is 1 instead of 0. The pattern cannot match `  packages/run-1/SHA256SUMS`, because the two spaces must come directly before "SHA256SUMS".
     - The `cmp` against the first run's copy differs.
     - `sha256sum -c` fails, because it listed the hash of the file it then overwrote.
   - t2.ev.log shows exactly these 4 FAILs (100/4), and `diff -r base t2` changes only evidence.sh:156.
   - A second run on the same stage is a sound demonstration: it is the realistic way a top-level SHA256SUMS can exist when the function runs. A mutation to `! -name SHA256SUMS` is still caught by the nested assertions from repair 02.

3. Effect on the other self-tests
   - Only test-script-docs.sh:34 (`git -C "$R" check-ignore`) relies on the real repository's git state. R is SC_T_REPO, and /home/daniel/Projects/ScholarChain/.git is a regular directory, so discovery without GIT_DIR finds the same repository. Behaviour is unchanged in the normal invocation, and an inherited GIT_DIR can no longer misdirect it.
   - smoke-test.sh makes no git calls.
   - evidence.sh, metrics.sh and experiment.sh only use SC_REPO_ROOT, which common.sh now resolves after the clearing.
   - The clearing is per process. It does not reach check.sh's other gates.
   - check.log shows test-script-docs 12/0, test-metrics-lib 16/0 and test-smoke-test 106/0, unchanged.

4. Counts and run timing
   - **Counts:**
     - test-evidence-lib: check.log:1145 shows 104/0. That is 102 + 2: "second run ... exactly three files" and "same SHA256SUMS" are new; "does not list the top-level" moved (check.log:1041-1046).
     - test-experiment-lib: check.log:1240 shows 81/0. That is 74 + 7: 5 decoy-block assertions, the decoy-inside-SC_T_TMP check and the iso_vars check (check.log:1225-1239).
     - check.log:1405 reads "RESULT PASS 5 test files", and line 1431 reads "RESULT PASS all 11 gates passed".
   - **summary.json:** passed true, 11 gates G1-G11 each with exitCode 0, gitSha 109fb36e1b92d205a48b6a6587bd95015d1256a3, treeDirty true, finishedAt 2026-11-12T21:57:44Z.
   - **Timing:**
     - The run directory 20261112T210913Z was created at 15:09:13 local (21:09:13Z).
     - The last edits under scripts/ were harness.sh 14:47:23, test-experiment-lib.sh 14:47:42, test-evidence-lib.sh 14:47:49 and README.md 14:49:28 local (20:49:28Z).
     - So the run started after every edit.
   - **No other changes:** since review-report-03 (14:31:45 local), the only files modified under scripts/ and infra/ are those 4. The only other changes are directory mtimes from those edits.
     - Outside that scope, the only newer files are the generated .claude test markers and reports/deployments/cleanup/20261112T203910Z/inventory-before.txt (14:39 local). That file is the human's cleanup dry run, recorded in step-02-cleanup-human.md, and is not part of repair 03.

5. README (scripts/README.md:110-134)
   - Each new sentence matches the code:
     - Line 112-113: the harness removes the git repository-selection variables (harness.sh:27-30, 40).
     - Lines 127-128: the clean-tree gate on a throwaway repository, also with a decoy GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE exported (test-experiment-lib.sh:306-338).
     - Lines 133-134: a SHA256SUMS that covers a nested SHA256SUMS and never lists itself, also when written a second time (test-evidence-lib.sh:55-77).
   - The harness.sh header (lines 4-11, 21-26) is accurate too.

FINDINGS: none. No new U-series findings.

ASSUMPTIONS:
- The git behaviour behind the mutant analysis (an absolute GIT_DIR overrides discovery for `git init <dir>` and `git -C <dir> status`) comes from git's documentation and agrees with the owner's mutant logs. I did not run git or the tests.
- I take the scratch logs under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/f3ab105b-e10f-4ba0-8862-c61418334db8/scratchpad/mut-r03/ to be the real output of the scratch copies. I confirmed the copies' diffs myself, not the runs.

RISKS:
- The "decoy repository is inside the private test directory" assertion (test-experiment-lib.sh:320-326) always passes, because decoy is built from SC_T_TMP. It is a defensive guard, not a behaviour test, so it does not count as test strength. It adds 1 to the 81.
- The iso_vars check asserts 3 of the 7 cleared variables. The other 4 are cleared by the same `unset` line.
- An unusual checkout whose git directory can only be reached through GIT_DIR would now make test-script-docs' check-ignore assertion fail loudly instead of passing. This repository has a plain .git directory, so that layout does not apply here.
- Unchanged from review-report-03: reports/deployments/phase-13-plan/evidence/SHA256SUMS still leaves out the nested packages SHA256SUMS. Whether to re-archive is for deploy-engineer and the human to decide.

MANUAL ACTION REQUIRED: none
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator archives this report; Phase 13 goes to the human gate and ratification. No apply.
```

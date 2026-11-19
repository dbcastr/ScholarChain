# Phase 14 agent report 07: infra-engineer (repair 04)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 14 repair 04 (docs/agent-runs/phase-14/repair-04.md). Fix review-report-05 finding 1 (header claims), bound the eval extraction named in its RISKS, and optionally document where check.sh's override warning goes.

FILES CREATED: none in the repository. Scratch files only, under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/r04/:
- make-copies.sh and run-copies.sh (the demonstration drivers)
- check-control.sh, check-done-comment.sh, check-done-indented.sh (check.sh variants)
- test-{before,after}-{control,done-comment,done-indented}.sh (test copies)
- out-*.txt (test outputs)
- check.out (the full check.sh output)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/scripts/tests/test-script-docs.sh
  - Header: "Reads files only (grep)" is replaced. The new text says the test never executes a gated operational script and mostly reads files. It lists the exceptions, all under sc_t_isolate: it extracts check.sh's override-unset loop and runs it with eval in a subshell, only after the six-line bound check passes; it runs `env` in that subshell; and it calls sc_t_refuse_overrides and sc_t_lib_override in subshells.
  - Extraction (formerly lines 255-263): a bound check now runs before the eval. The extracted block must meet all three conditions:
    - it is exactly 6 lines;
    - line 1 matches `^for v in SC_T_[A-Z_]+( SC_T_[A-Z_]+)*; do$` (the names themselves are still compared with the harness list by the existing assertion);
    - the whole block equals line 1 + newline + the literal expected body (the `if [[ -n "${!v+x}" ]]` / sc_warn / unset / `fi` lines, then `done`).
  - If all three hold, a new pass assertion is recorded, then the eval runs with the same three assertions as before.
  - On any mismatch, the test records 4 explicit FAILs (the bound itself, plus each of the three dependent assertions as "not run") and never runs eval. An empty ck_out can no longer make the "STILL SET" check pass by accident.
- /home/daniel/Projects/ScholarChain/scripts/tests/lib/harness.sh, header lines 9-15: "they exercise scripts/smoke-test.sh and the sourced libraries only" is replaced. The new text says the tests execute smoke-test.sh, the sourced libraries, and one fragment of check.sh: test-script-docs.sh extracts the override-unset loop, checks that it is exactly the expected six lines (otherwise it fails without running it), and runs it with eval in a subshell under this isolation, where it also runs `env`. Everything else in that test only reads files.
- /home/daniel/Projects/ScholarChain/scripts/check.sh, G9 header only (optional item 3): the header now says the override warning goes to stderr only, before check.log exists, so it is not recorded in check.log or summary.json. No code changed in check.sh, so the loop text the test expects is unchanged.

COMMANDS RUN:
- Read of: repair-04.md, review-report-05.md, test-script-docs.sh, harness.sh, check.sh lines 1-110.
- cp of the pre-edit test and check.sh into the scratchpad; grep for `^done$` in check.sh (one match, the loop's own; so a `done  # x` loop runs the old extraction to the end of the file, 137 lines).
- One inline sed generator was refused by the guard (the dynamic-command-word rule, triggered by a sed expression that held `${R}`). I did not retry it and used the scratch scripts below instead.
- `bash .../scratchpad/r04/make-copies.sh` builds the copies:
  - check.sh variants whose loop ends in `done  # x` or in an indented `  done`, each followed by a sentinel line that prints BEYOND-LOOP-RAN and creates a flag file in the scratchpad;
  - an unmodified control copy;
  - test copies (before and after this repair) in which only two lines change: the harness `source` line becomes an absolute repository path, and `check=` points at the scratch variant.
  - No override variable was added. The harness list and sc_t_refuse_overrides are unchanged.
- `bash .../scratchpad/r04/run-copies.sh` (results below).
- bash -n and shellcheck on the 3 changed files; scripts/tests/run-script-tests.sh; ./scripts/check.sh.

TEST RESULTS:
Bound demonstration (run-copies.sh output, abridged to the relevant lines):
- Pre-repair test, control copy: exit 0, "test-script-docs: 96 passed, 0 failed", no sentinel flag.
- Pre-repair test, `done  # x`: exit 1. The test aborted mid-eval with "sc_git_sha: command not found", "sc_tree_dirty: command not found" and "SC_REPO_ROOT: unbound variable" (code beyond the loop ran). Sentinel flag files: beyond-comment.flag. This confirms the reviewer's risk.
- Pre-repair test, indented `done`: same abort. Sentinel flag files: beyond-indented.flag.
- New test, control copy: exit 0
  - "ok   check.sh's unset loop is exactly the expected six lines (bounded before eval)"
  - "test-script-docs: 97 passed, 0 failed"
  - sentinel flag files: none
- New test, `done  # x`: exit 1
  - "FAIL check.sh's unset loop is exactly the expected six lines (bounded before eval; got 137 lines, first line 'for v in SC_T_API_HOSTNAME_LIB SC_T_AWS_CALLS_LIB; do'); NOT run"
  - plus three "(not run: the extracted block is not the expected loop)" FAILs
  - "test-script-docs: 93 passed, 4 failed"
  - sentinel flag files: none; no BEYOND-LOOP-RAN in the output
- New test, indented `done`: identical to `done  # x` (got 137 lines, 93 passed, 4 failed, sentinel flag files: none).

Self-tests (scripts/tests/run-script-tests.sh):
- test-api-hostname-lib: 53 passed, 0 failed
- test-evidence-lib: 104 passed, 0 failed
- test-experiment-lib: 81 passed, 0 failed
- test-metrics-lib: 16 passed, 0 failed
- test-script-docs: 97 passed, 0 failed
- test-smoke-test: 121 passed, 0 failed
- ==> [script-tests] RESULT PASS 6 test files

./scripts/check.sh: exit 0; results target/check/20261115T072532Z-b8e614c5eb50
    G1 PASS 5s agent constitution (validate-agent-files.sh)
    G2 PASS 76s hook regression cases (test-hooks.sh)
    G3 PASS 0s JSON configuration parse
    G4 PASS 0s hook syntax (bash -n)
    G5 PASS 617s sbt check (format, build policy, compile, tests, contract tests, markTestRun)
    G6 PASS 39s dataset validation (offline)
    G7 PASS 0s shell syntax (bash -n) of scripts/, stubs and infra/emr/
    G8 PASS 6s shellcheck -x -P SCRIPTDIR -S style
    G9 PASS 20s script self-tests (stub aws and curl)
    G10 PASS 0s terraform fmt -recursive -check
    G11 PASS 8s terraform init -backend=false and validate
==> [check] RESULT PASS all 11 gates passed
(sbt: "[info] Passed: Total 286, Failed 0, Errors 0, Passed 286"; G9 log line "test-script-docs: 97 passed, 0 failed")

VALIDATION RESULTS:
- fmt / validate: G10 and G11 PASS (no Terraform changed).
- bash -n:
  bash -n OK scripts/tests/test-script-docs.sh
  bash -n OK scripts/tests/lib/harness.sh
  bash -n OK scripts/check.sh
- shellcheck 0.11.0 `-x -P SCRIPTDIR -S style` on the three files: "shellcheck: no findings (exit 0)".
- Security scan: not applicable (no Terraform changed).
PLAN SUMMARY: no infrastructure change, so no new plan is needed. The plans reviewed earlier stand: 280/0/0/0 and 333/0/0/0.
REQUIRED ENVIRONMENT VARIABLES (names only): none new.
HUMAN APPROVAL POINTS: none new. The approval points from agent-report-05 and the C1 plan sign-off are unchanged.

ASSUMPTIONS:
- Matching the exact text is acceptable. Any future edit to the loop body or its warning message in check.sh now fails the test closed until the expected body in test-script-docs.sh is updated with it. This is intended.
- The demonstration used a scratch copy of the test (two lines rewritten) pointed at a scratch check.sh. The existing design has no test-local way to point the repository test at another check.sh without adding an override variable, which the work order forbids. This is the work order's fallback.

RISKS:
- check.sh printed "another sbt JVM is running on this machine" during the run (a concurrent sbt elsewhere). All gates still passed.
- The other RISKS items in review-report-05 are unchanged and still open:
  - the copy tripwire is a heuristic;
  - fixture names over-block shell commands;
  - the scanner's getline continuation can cross file boundaries;
  - the read-only scanner is heuristic for a service or operation held in a variable.
- The override warning is still not recorded in check.log. Only the header now says so.

MANUAL ACTION REQUIRED: none beyond the existing human gate (review of the diff, phase ratification and commit).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code review of the scripts/ diff, then human sign-off. No apply.
```

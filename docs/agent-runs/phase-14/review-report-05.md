# Phase 14 review report 05: code-reviewer (infra repair 02)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only review of Phase 14 repair 02 (docs/agent-runs/phase-14/repair-02.md), as built by infra-engineer (docs/agent-runs/phase-14/agent-report-05.md). I reviewed it against review-report-03 findings 1-3 and the synthetic-fixture decision, and re-checked what review-report-01 and -03 approved.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
- git diff HEAD on scripts/check.sh, scripts/tests/run-script-tests.sh, scripts/lib/api-hostname.sh and scripts/README.md.
- grep:
  - SC_API_BASE_URL_FROM_PLAN across *.sh, *.md and *.tf;
  - "cleanup" in scripts/tests/test-*.sh;
  - how each test sources its library;
  - sc_info, sc_warn and SC_REPO_ROOT in common.sh;
  - result lines of target/check/20261115T065251Z-b8e614c5eb50/check.log and of the scratch check-repair02.out;
  - summaries of both final mutation logs.
- grep -P with the tripwire regex rewritten using \x24 instead of the dollar sign, run on the author's scratch tripwire-probe/test-old-copies.sh.
- ls with full timestamps on the files in scope, the fixtures, deploy.sh, cleanup.sh, the stubs and the scratchpad. ls of the awk alternative.
- find -newer: nothing under scripts/ or infra/ is newer than mutate-aws-calls.final.log, and no infra/ file is newer than review-03's check.log.
- shellcheck -x -P SCRIPTDIR -S style on the 7 changed shell files (no output). bash -n on test-script-docs.sh (OK).
- Read of: repair-02, review-report-03, agent-report-05, harness.sh, run-script-tests.sh, aws-calls.sh, test-script-docs.sh, test-api-hostname-lib.sh, api-hostname.sh, check.sh lines 40-217, deploy.sh lines 140-179, cleanup.sh lines 1-125, all 10 fixtures, both mutation drivers, mutate-aws-calls.final.log, and the tripwire probe.
- The guard refused three read-only commands, and I did not retry any of them:
  - a `head` naming the fixture files, whose names contain write-verb text (see RISKS);
  - two greps on deploy.sh and cleanup.sh whose patterns held `sc_tf apply` or `--execute)`.
  I used Read instead. I did not run sbt and executed no script.

TEST RESULTS: not run (the reviewer is read-only). From target/check/20261115T065251Z-b8e614c5eb50/check.log:
- "test-api-hostname-lib: 53 passed, 0 failed"
- "test-script-docs: 96 passed, 0 failed"
- "==> [script-tests] RESULT PASS 6 test files"
- "==> [check] RESULT PASS all 11 gates passed"
The run started at 00:52:51 local, after the last edit (test-script-docs.sh at 00:52:26).

VALIDATION RESULTS: shellcheck reports no findings on the 7 changed files. bash -n is OK. No infra/ file changed after review-03's check run, so the 280/0/0/0 and 333/0/0/0 plans stand.

VERDICT: APPROVE. There is no critical or major finding, and one minor finding goes to infra-engineer.

FINDINGS: severity | file:line | failure input | expected impact | owning agent

1. minor | scripts/tests/test-script-docs.sh:3 and scripts/tests/lib/harness.sh:9-11, against test-script-docs.sh:255-263
   - The test-script-docs.sh header says "Reads files only (grep)". harness.sh says the tests "exercise scripts/smoke-test.sh and the sourced libraries only".
   - In fact, test-script-docs.sh:255-260 cuts a fragment out of scripts/check.sh with awk and runs it with `eval`. It also runs `env` in a subshell.
   - Failure input: none at run time. This is a documentation claim the code does not back.
   - Expected impact: a reader who trusts the header does not know that the test executes code taken from check.sh. That is exactly the residual-2/3 class (code run by an allow-listed command) that only code review covers.
   - Fix: reword both headers. Optionally, bound the extraction (see RISKS).
   - Owner: infra-engineer

Checks requested by the work order:

1. Override handling
   - check.sh:83-88 unsets SC_T_API_HOSTNAME_LIB and SC_T_AWS_CALLS_LIB (with `${!v+x}`, so an empty value counts too) before G9 at line 201.
   - run-script-tests.sh:18-21 sources the harness. sc_t_refuse_overrides (harness.sh:57-66, also `+x`) makes it exit 2 before the loop at line 24.
   - The tests load their library only through sc_t_lib_override. It refuses an unlisted name with exit 10, and it is the only source of SC_T_LIB, which it always assigns first. SC_T_OVERRIDE_VARS is an array, so the environment cannot preset it.
   - The other four test files source fixed ${SC_T_REPO}/scripts/lib paths.
   - I found no remaining override path by which G9 passes while testing a non-repository file. Generic environment injection (BASH_ENV, exported bash functions, PATH for awk or grep) affects every script equally and is not specific to this design.
   - The self-tests are sound:
     - list equality with the harness;
     - the line order 83 < 201 and 18 < 24;
     - the refusal with a value and empty;
     - the notice at source time and in the summary line;
     - exit 10 for an unlisted variable.
   - The eval runs check.sh's own code in a subshell under stub isolation, so it adds no new source of code. It fails closed if the loop is missing: ck_block is empty, STILL SET is printed, and the test fails. For the unbounded-extraction caveat, see RISKS.

2. Scanner quote stripping (aws-calls.sh:25 and :35)
   - w8 `"aws" route53domains delete-domain`: the quotes are removed, so the word is `aws`. Without line 25, sub() empties the word.
   - w9 `'sc_aws' route53 change-tags-for-resource`: the same with \047.
   - w7 (line 25 deleted) gives 2 failures each for w8 and w9, 4 in total. w7b (double quotes only) gives 2, on w9.
   - Both results follow from the code and match mutate-aws-calls.final.log:82-99.
   - The positive control (lines 116-117) is unchanged and exact. The set assertion (156-157) requires exactly the three T6 reads plus the fixture's call.
   - The system awk is gawk.

3. SC_API_BASE_URL_FROM_PLAN
   - No reference remains in *.sh, *.md or *.tf outside docs/agent-runs.
   - deploy.sh:159 never read it.
   - The new assertions (test-api-hostname-lib.sh:57, 65-66, 92, 95) are meaningful: m9 and m10 are killed (1 and 2 failures).
   - The comment at api-hostname.sh:21-24 now matches the code: sc_info goes to stdout, and the function returns early with no output when services or ingress is off.

4. Synthetic fixtures
   - No test copies or redirects cleanup.sh's content. test-script-docs.sh no longer calls sc_t_tmp, and every `$cleanup` use is a grep or scanner read.
   - All 10 fixtures are .txt files, mode 644, one call each, matching their expected values.
   - No fixture name matches a gated basename (deploy, rollback, cleanup, run-bounded-pipeline, run-experiment). The test commands (`bash scripts/tests/test-*.sh`, `scripts/tests/run-script-tests.sh`) name no gated script. So D4 is neither triggered nor weakened.
   - The copy tripwire: I showed its true positive, which the author could not. The \x24 form of its regex flags both old copy forms (`{ cat "$cleanup"; ...; } >"$mutant"`), `cp "$cleanup" ...` and `tee ... < "${cleanup}"`, and passes the `>/dev/null` line.

5. Mutation evidence
   - The drivers match the reported mutants: 12 library mutants, 8 scanner mutants and 2 controls, with failure counts identical to the tables. Controls m0 and w0 pass with OVERRIDE ACTIVE.
   - The logs (00:52:43 and 00:52:46) postdate the last repository edit (00:52:26). find shows no scripts/ or infra/ file newer than them.

6. Documentation
   - Apart from finding 1, scripts/README.md, the check.sh G9 header and the runner header are backed by the code.

Nothing approved earlier has regressed:
- deploy.sh and cleanup.sh were last edited at 23:37, before review-03's 23:58 check.
- Gate 5 is still at deploy.sh:159: after terraform show and the allowed-account check, and before mkdir of the evidence directory (162) and the apply. It still fails closed through sc_die.
- T6 (api-hostname.sh:69-109) still makes only the three read calls.
- cleanup.sh's grammar (lines 6-8 and 88-103) is unchanged.

ASSUMPTIONS:
- The gated basenames are the five named in docs/agents.md section 7 (D4).
- The scratch logs are what the drivers produced. I checked their consistency with the drivers and their timestamps; I did not re-run them.

RISKS:
- The eval extraction is unbounded. It runs from `^for v in SC_T_` to the first line that is exactly `done`.
  - If a later edit writes `done  # ...` or indents it, the eval takes in the rest of check.sh, including G5 sbt and a recursive G9.
  - Today this stops at check.sh:93 only by accident: `set -u` is inherited into the subshell and SC_REPO_ROOT is not exported, so the test fails closed.
  - Suggested hardening: check that ck_block has exactly the expected line count or text before the eval.
- The copy tripwire is a heuristic. It misses `>/abs/path` without a space (`[^&/]` excludes `/`), `"${cleanup_files[@]}"` and literal `scripts/cleanup.sh` paths. Code review stays the control, as the test says.
- The fixture file names contain AWS write-verb text. The guard's whole-command rule therefore refuses shell commands that name them (my `head` was blocked), so agents must use Read. This is an over-block, not a D4 effect.
- check.sh's override warning goes to stderr before check.log exists, so it is never recorded in check.log or summary.json. The report's evidence "no check.sh WARN about an override appears in the log" therefore proves nothing. The outcome is unaffected, because the variables are unset regardless.
- The scanner's getline continuation can cross file boundaries if a scanned file ends with `\`. None does today.
- The read-only scanner remains heuristic for a service or operation held in a variable and for other wrapper names (unchanged, in the author's RISKS).

MANUAL ACTION REQUIRED: the human decides the author's approval points: the synthetic-fixture default, the removal of SC_API_BASE_URL_FROM_PLAN, and the new runner exit code 2. The C1 plan sign-off is unchanged.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes minor finding 1 (and optionally the eval-bounding risk) to infra-engineer. Neither blocks the C1 plan or deploy 1. Then human sign-off.
```

# Phase 14 agent report 05: infra-engineer (repair 02)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 14 repair 02 (docs/agent-runs/phase-14/repair-02.md). Fix the three minor findings of review-report-03, replace the cleanup.sh copies in test-script-docs.sh with synthetic fixtures, re-run the mutation drivers on the final code, and correct the mutant count.

All three findings are fixed. The test no longer copies cleanup.sh. `./scripts/check.sh` passed 11/11 on the final code. No .tf file changed, so no new plan was needed. Nothing under modules/** or the constitutional files was touched, and cleanup.sh's argument grammar is unchanged.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/scripts/tests/fixtures/aws-write-calls/w1-raw-aws-route53domains-delete-domain.txt
- .../aws-write-calls/w2-raw-aws-route53-change-tags.txt
- .../aws-write-calls/w3-continued-change-resource-record-sets.txt
- .../aws-write-calls/w4-assignment-prefix-request-certificate.txt
- .../aws-write-calls/w5-global-options-create-hosted-zone.txt
- .../aws-write-calls/w6-dynamic-operation.txt
- .../aws-write-calls/w7-operation-on-next-line.txt
- .../aws-write-calls/w8-double-quoted-aws-delete-domain.txt
- .../aws-write-calls/w9-single-quoted-sc-aws-change-tags.txt
- /home/daniel/Projects/ScholarChain/scripts/tests/fixtures/aws-read-calls/r1-continued-get-hosted-zone.txt
- All ten are mode -rw-r--r-- and hold only the one call (no comment lines).

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/):
- scripts/check.sh
- scripts/lib/api-hostname.sh
- scripts/tests/run-script-tests.sh
- scripts/tests/lib/harness.sh
- scripts/tests/lib/aws-calls.sh
- scripts/tests/test-script-docs.sh
- scripts/tests/test-api-hostname-lib.sh
- scripts/README.md
- Some of these files already had uncommitted work order 01/03 changes. This repair adds to them.

FINDING-BY-FINDING REPAIR EVIDENCE

Finding 1: an override variable could let G9 test the wrong file.
- harness.sh:
  - New `SC_T_OVERRIDE_VARS=(SC_T_API_HOSTNAME_LIB SC_T_AWS_CALLS_LIB)`, the single list of override variables.
  - New `sc_t_lib_override VAR REPO_FILE`. It sets SC_T_LIB and refuses any variable not on the list (exit 10). When an override is active it prints this to stderr: `!!! OVERRIDE ACTIVE: VAR=path; this run tests that file, NOT <repo file>; it is not repository evidence`.
  - `sc_t_done` adds `(OVERRIDE ACTIVE: ...; not repository evidence)` to the summary line.
  - New `sc_t_refuse_overrides`: it fails when any listed variable is set, even to an empty value.
- run-script-tests.sh sources the harness and refuses before the test loop: `RESULT FAIL exit=2 a test-only override variable is set`, exit 2. The header documents exit 2. Observed:
  - `SC_T_AWS_CALLS_LIB=/nonexistent/copy.sh scripts/tests/run-script-tests.sh` printed "REFUSED: the test-only override SC_T_AWS_CALLS_LIB is set; ..." and exited 2.
  - `SC_T_API_HOSTNAME_LIB=` (empty) was refused the same way, exit 2.
- check.sh: right after the existing AWS unset block, a loop over the two names unsets each one, with a `sc_warn` when it was set. The G9 header line says so.
- Both tests now load their library only through `sc_t_lib_override`.
- New self-test section in test-script-docs.sh, 22 assertions, all passing:
  - Every `SC_T_*_LIB` name used anywhere in scripts/tests equals the harness list.
  - check.sh's loop names exactly that list, and it comes before `gate G9` (lines 83 < 201).
  - The test extracts check.sh's real loop and runs it with eval, with every override exported. Afterwards no override is set, a child process sees none (`CHILD 0`), and there is one WARN per variable.
  - run-script-tests.sh refuses with `exit 2` before the loop (lines 18 < 24).
  - `sc_t_refuse_overrides` refuses each variable, both with a value and empty, and passes when none is set.
  - `sc_t_lib_override` prints the notice at source time and in the summary line, stays silent without an override, and returns exit 10 for an unlisted variable.

Finding 2: quoted command words were missed.
- aws-calls.sh now runs `gsub(/["\047\\]/, "", word)` before the suffix test. The service word also has backslashes removed. The header comment lists `"aws"`, `'sc_aws'` and `\aws`.
- The positive control on the real files is unchanged and still finds exactly `acm list-certificates; route53 list-hosted-zones-by-name; route53 list-resource-record-sets`.
- Fixtures w8 (`"aws" route53domains delete-domain`) and w9 (`'sc_aws' route53 change-tags-for-resource`) are new.
- The pre-repair scanner (mutant w7, the gsub line deleted) fails 4 assertions: both quoted fixtures, alone and in the set. A double-quotes-only scanner (w7b) fails 2, on w9.

Finding 3: inaccurate comment.
- I removed the variable rather than rewording the comment. `SC_API_BASE_URL_FROM_PLAN`, its two assignments and the SC2034 disable are gone from api-hostname.sh. The comment now states the real contract: success prints "smoke-test inputs present (... base URL <url> from the plan)" and returns 0; with services or ingress off it prints nothing; it sets no variable.
- deploy.sh never read the variable, so deploy.sh is unchanged.
- test-api-hostname-lib.sh now checks:
  - the success message names the plan's URL;
  - that message is the only output;
  - with ingress off, and with services off, the output is empty.
- The test now has 53 assertions, up from 52.

Item 4: synthetic fixtures replace the copies.
- test-script-docs.sh no longer writes any file: the `cat "$cleanup" > copy` lines and `sc_t_tmp` are gone.
- It scans the real cleanup.sh and its sourced libraries together with each fixture. There are 9 write fixtures: the 7 earlier forms plus w8 and w9. For each fixture:
  - The fixture alone must show exactly its one expected call. The expected values are in an associative array, for example `acm ?` for the dynamic operation.
  - The set must be refused, and must contain exactly the three T6 reads plus that call.
- Other assertions:
  - there are exactly 9 write fixtures;
  - every fixture is a `.txt` file, so none can match a gated `*.sh` basename (D4);
  - no fixture is executable (`find -perm /111` is empty);
  - the read fixture r1, a continuation line, is accepted with exactly 4 reads.
- A tripwire assertion fails if any test file redirects or copies from `$cleanup`. On the current files it returns nothing. I could not show it catching the old copy lines with a live grep, because the guard refused that read-only grep: the regex contains `$`, which the guard treats as a dynamic command word. I did not retry a variant.

Mutant count correction:
- agent-report-03's "All 11 mutants" was wrong. That run had 10 library mutants (m1, m2, m3, m4, m4b, m4c, m5, m6, m7, m8) and 6 scanner mutants.
- This repair adds library mutants m9 and m10, scanner mutants w7 and w7b, and an unmodified control copy for each driver (m0, w0). The controls show that the override mechanism itself does not cause failures.
- Totals now: 12 library mutants, 8 scanner mutants, 2 controls.

Mutation evidence (final run). The last repository edit was test-script-docs.sh at 00:52:26. The logs were written at 00:52:43 and 00:52:46.

test-api-hostname-lib (53 assertions):

| Mutant | Failed assertions | Exit |
|---|---|---|
| m0 identity (control) | 0 | 0 |
| m1 wrong jq path | 8 | 1 |
| m2 missing output passes | 2 | 1 |
| m3 different env var ignored | 2 | 1 |
| m4 first line of a file wins | 1 | 1 |
| m4b first file wins | 3 | 1 |
| m4c explicit "" does not clear | 1 | 1 |
| m5 record filter without the leading dot | 1 | 1 |
| m6 certificate filter by suffix | 1 | 1 |
| m7 zone filter ignores private zones | 4 | 1 |
| m8 zone ID keeps its /hostedzone/ prefix | 7 | 1 |
| m9 message names the env URL | 1 | 1 |
| m10 message printed when off | 2 | 1 |

test-script-docs (96 assertions):

| Mutant | Failed assertions | Exit |
|---|---|---|
| w0 identity (control) | 0 | 0 |
| w1 sc_aws only | 8 | 1 |
| w2 no continuation join | 3 | 1 |
| w3 any operation is a read | 9 | 1 |
| w4 dynamic operation passes | 4 | 1 |
| w5 global options not skipped | 2 | 1 |
| w6 old one-line grep | 9 | 1 |
| w7 quoted command word dropped (pre-repair) | 4 | 1 |
| w7b double quotes only | 2 | 1 |

Every run printed "!!! OVERRIDE ACTIVE" and the summary suffix.

COMMANDS RUN:
- bash -n and shellcheck 0.11.0 (`-x -P SCRIPTDIR -S style`) on the 7 changed shell files.
- bash scripts/tests/test-script-docs.sh and bash scripts/tests/test-api-hostname-lib.sh.
- scripts/tests/run-script-tests.sh, plus two refusal probes (variable set, and set empty).
- The two scratch mutation drivers, twice. The final run is the one reported above.
- ./scripts/check.sh.
- Read-only git status and git diff --stat, and ls.
- No AWS call. One aws-mcp `aws___get_tasks` call was made by mistake: I used it to poll a shell job. It returned "not found" and touched no AWS resource.

TEST RESULTS (observed):
- `./scripts/check.sh` exited 0: `==> [check] RESULT PASS all 11 gates passed`, CHECK RESULTS target/check/20261115T065251Z-b8e614c5eb50

    G1 PASS 5s agent constitution (validate-agent-files.sh)
    G2 PASS 78s hook regression cases (test-hooks.sh)
    G3 PASS 0s JSON configuration parse
    G4 PASS 0s hook syntax (bash -n)
    G5 PASS 607s sbt check (format, build policy, compile, tests, contract tests, markTestRun)
    G6 PASS 39s dataset validation (offline)
    G7 PASS 0s shell syntax (bash -n) of scripts/, stubs and infra/emr/
    G8 PASS 7s shellcheck -x -P SCRIPTDIR -S style
    G9 PASS 20s script self-tests (stub aws and curl)
    G10 PASS 0s terraform fmt -recursive -check
    G11 PASS 8s terraform init -backend=false and validate

- G5:
  - `[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run`
  - sbt Passed totals: 381, 140, 381, 452 (2 ignored), 292 (3 ignored), 196, 116, 15, 137, 286, 5. Failed 0 in every group.
- G9:

  test-api-hostname-lib: 53 passed, 0 failed
  test-evidence-lib: 104 passed, 0 failed
  test-experiment-lib: 81 passed, 0 failed
  test-metrics-lib: 16 passed, 0 failed
  test-script-docs: 96 passed, 0 failed
  test-smoke-test: 121 passed, 0 failed
==> [script-tests] RESULT PASS 6 test files

- No override was set during this run: no check.sh WARN about an override appears in the log.

VALIDATION RESULTS:
- fmt and validate: G10 and G11 PASS. No .tf file changed.
- bash -n: "bash -n OK" for each of the 7 changed files, and G7 "bash -n: 29 files checked".
- shellcheck: "shellcheck: no findings" on the changed files, and in G8 (29 files).
- Security scan: not re-run, because no Terraform changed. The last result stands: checkov Passed 764, Failed 0, Skipped 23.

PLAN SUMMARY: No new plan. No .tf file changed, so the review plans from agent-report-03 stand: 280/0/0/0 for defaults and 333/0/0/0 with all toggles.
- Stateful replacements: none. IAM changes: none in this repair. High-cost resources: unchanged (aws_nat_gateway.main[0]).

REQUIRED ENVIRONMENT VARIABLES (names only): unchanged. SC_T_API_HOSTNAME_LIB and SC_T_AWS_CALLS_LIB are test-only. run-script-tests.sh refuses them and check.sh unsets them.

HUMAN APPROVAL POINTS:
1. Approval point 4 of agent-report-03 was decided by default as synthetic fixtures, and is now implemented. The human can still reverse it at the gate.
2. Removing SC_API_BASE_URL_FROM_PLAN, instead of rewording the comment, is an interface change of the library. No production caller read it.
3. run-script-tests.sh now has a new exit code 2, for an override that is set.

ASSUMPTIONS:
- The gated script basenames are deploy.sh, rollback.sh, cleanup.sh, run-bounded-pipeline.sh and run-experiment.sh, all `.sh`. Naming every fixture `.txt` keeps them clear of D4.
- The extracted-loop test assumes check.sh keeps the loop in the form `for v in SC_T_... ; do` ... `done`. If that form changes, the test fails closed with an assertion failure.

RISKS:
- The copy tripwire is a heuristic. Its true-positive behaviour was not observed live, because of the guard over-block described under item 4. Code review of scripts/tests/ is the control.
- The scanner is still heuristic for a service or operation held in a variable, or a call through another wrapper name. This is unchanged from agent-report-03.
- m10 shows the test requires silence when services or ingress is off. That is the documented contract, not a safety requirement.
- Guard over-blocks met during this repair, none of them retried:
  - a grep regex containing `$`;
  - `stat` on `scripts/tests/fixtures/*/*`, a glob whose directory part is a glob, combined with a grep for "run-script-tests".

MANUAL ACTION REQUIRED:
- Code review of this repair diff.
- Human sign-off of the C1 plan. Its figures are unchanged.
- The mutation drivers and their logs are in the scratchpad only, not under scripts/:
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/mutate-api-hostname.sh
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/mutate-aws-calls.sh
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/mutate-api-hostname.final.log
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/mutate-aws-calls.final.log
  - Full check output: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/check-repair02.out
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code review of the infrastructure diff and human sign-off of the plan; no apply
```

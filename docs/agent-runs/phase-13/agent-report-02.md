# Phase 13, agent report 02: infra-engineer (repair 01)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 13, repair 01 (/home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/repair-01.md), under the Phase 13 work order prompt.md. I fixed F1, F2, F3, F4, F6, F7 and F8 and documented the accepted readiness inference. I did not touch F5 (file modes; human architect). Both check.sh runs passed all 11 gates: the working tree, and a clean checkout outside /tmp.

SUMMARY
- Every finding routed to me is fixed and has a self-test.
- For F1, F2, F3, F4, F7 and F8 I proved each test bites by running it against a reverted or mutated copy of the code in the scratchpad: it fails there. F6 is a documentation fix, held by a static consistency test.
- One extra defect, found during the repair and fixed:
  - In archive-evidence.sh, `add_item "$(sc_ev_copy ...)"` dropped sc_die's exit code: a refusal still stopped the script, but with jq's code instead of 92/24.
  - run-experiment.sh's `export_metrics` ran under `|| fail_run`, where set -e is off. Every step now returns explicitly.

FINDINGS, FIXES AND SELF-TESTS

F1 (major): GetMetricData response passed as argv
- Fix, /home/daniel/Projects/ScholarChain/scripts/lib/metrics.sh:145-162: sc_cw_export now feeds the response to jq on stdin:
  `printf '%s\n' "$raw" | jq ... '. as $r | ...'`
  It writes to `<out>.partial`, then renames. On a failure it removes the partial file and returns 1.
- New self-test /home/daniel/Projects/ScholarChain/scripts/tests/test-metrics-lib.sh, plus a `cloudwatch get-metric-data` case in scripts/tests/stubs/aws whose size is set by STUB_CW_POINTS. The test:
  - asserts the stub response is over 131072 bytes (observed 307303);
  - asserts the export succeeds and keeps 15 series and 6000 datapoints;
  - asserts a failed call writes nothing and is retried 3 times;
  - asserts more than 500 queries are refused.
- Revert proof: against a copy with the old `--argjson r "$raw"` line, 6 assertions fail with `expected '0', got '126'` (Argument list too long).

F2 (major): archive sources not confined
- Fix, /home/daniel/Projects/ScholarChain/scripts/lib/evidence.sh:
  - New `sc_ev_source` (line 56) resolves each source with `pwd -P` and requires it to lie inside the repository, under the root its option documents. It refuses (exit 92): a '..' component, a control character, a path outside the repository, a path under the wrong root, and a symbolic link in any component below the repository root, including with a trailing slash. It exits 24 when the path is missing or of the wrong type.
  - New `sc_ev_list_release` (96) and `sc_ev_list_tree` (103) list symbolic links and other non-regular entries, so they are refused instead of silently skipped.
  - `sc_ev_copy` (109) refuses links and non-regular files (92) and checks forbidden names on the repository-relative path.
  - `sc_ev_reference` (138): a symbolic link now exits 92.
  - The forbidden-name list (line 23) adds: *.tfstate*, *.tfplan*, *.tfvars(.json); *.jks, *.keystore, *.ppk, *.kdbx, *.gpg; id_dsa*; *credential*, *secret*, *token*, *password*, *passwd*; .netrc, _netrc, .npmrc, .pypirc, .pgpass, .my.cnf; gh hosts.yml/hosts.yaml (.git-credentials and .htpasswd are covered by *credential* and *passwd*); and paths through .docker/, .gnupg/, .kube/, .config/gh/, .terraform.d/ and .password-store/.
  - /home/daniel/Projects/ScholarChain/scripts/lib/common.sh:221: SC_LEAK_PATTERNS also matches registry auth values (`"auth"|"identitytoken"|"registrytoken": "<base64, 16+ characters>"`). Before adding it I confirmed 0 matches across every existing check.log, plan.log and plan.txt.
- Fix, /home/daniel/Projects/ScholarChain/scripts/archive-evidence.sh:
  - header lines 50-73 document each root;
  - `resolve_all` (161-174) confines every source before anything is staged; `--metrics-outputs` (144-145) must be reports/deployments/<D>/outputs.json;
  - copied and referenced items are assigned separately, so refusal codes survive (199, 243, 255);
  - listings use the new helpers (240, 253).
- Self-test /home/daniel/Projects/ScholarChain/scripts/tests/test-evidence-lib.sh (97 assertions): every refusal above, including the review's .docker scenario, the trailing-slash link, an intermediate link component, and an outside link pointing inside; FIFO and link refusal; the registry auth value; all the new forbidden names.
- Revert proof: against the first-pass evidence.sh and sc_leak_scan, 50 of 97 assertions fail.

F3 (minor): no trap after mkdir; SUCCEEDED written before the leak scan
- Fix, /home/daniel/Projects/ScholarChain/scripts/lib/experiment.sh, a new run guard:
  - functions `sc_run_guard_install` (203), `_sc_run_on_signal` (217), `_sc_run_on_exit` (222), plus `sc_run_guard_activate`, `sc_run_step` and `sc_run_guard_recorded`;
  - EXIT, INT, TERM and HUP traps. After activation, any unrecorded exit writes a FAILED run-record.json whose reason names the exit code or signal and the last step, then exits 72;
  - on every exit it stops the clients in SC_RUN_PIDS and removes the directories in SC_RUN_TMPDIRS;
  - it never writes before activation, or into a directory it did not create.
  - `sc_experiment_raw_leaks` (168) scans the raw files before the final record.
- Fix, /home/daniel/Projects/ScholarChain/scripts/run-experiment.sh:
  - header 98-107;
  - `write_run_record` is atomic (partial file, then rename; 320-332);
  - writer `record_failed` (335);
  - `fail_run` marks the record final (365-370);
  - the guard is installed before `mkdir "$raw"` and activated after it (392-395);
  - query-load registers its temporary directory and client PIDs with the guard (489, 516, 519); its own `trap ... EXIT` is removed;
  - leak scan before SUCCEEDED (601-610). A match records FAILED with file:line locations, never the text, and exits 72.
- Self-test /home/daniel/Projects/ScholarChain/scripts/tests/test-experiment-lib.sh drives a synthetic runner through the guard. It covers: a set -e failure, sc_die, a failed `date` in a command substitution, SIGTERM and SIGHUP (background client killed, temporary directory removed), an explicit failure keeping its own reason, success keeping SUCCEEDED, no write before mkdir, and an existing raw directory left untouched. It also checks the raw secret scan, and statically that the runner wires install < mkdir < activate, scans before SUCCEEDED, and sets no trap of its own.
- Revert proof: against the first-pass experiment.sh, 30 assertions fail, then the run aborts (rc 2).

F4 (minor): smoke self-tests too weak
- New stub scenarios in /home/daniel/Projects/ScholarChain/scripts/tests/stubs/curl (documented at lines 12-24; logic at 133-150 and 177-185): replay-new-query, replay-new-hash, conflict-accepted, conflict-wrong-code, explain-over-bound, explain-over-depth, explain-no-plan.
- New cases in /home/daniel/Projects/ScholarChain/scripts/tests/test-smoke-test.sh (89 assertions).
- Revert proof: in a scratch copy of smoke-test.sh, the I1 queryId/answer-hash comparison was removed and I2 and X1 were forced true. The old duplicate-replay case still passes; 14 new assertions fail.

F6 (nit): check.sh header claim
- Fix, /home/daniel/Projects/ScholarChain/scripts/check.sh:28-36: the header now says the private TF_DATA_DIR leaves the working data alone, but TF_PLUGIN_CACHE_DIR defaults to infra/terraform/.terraform/plugin-cache/ and is created there. A comment was added at line 163.
- `git check-ignore` confirms the path is ignored by .gitignore:30 `.terraform/`.
- Self-test /home/daniel/Projects/ScholarChain/scripts/tests/test-script-docs.sh: the header names the path, the code's default is that path, the old claim is gone, and Git ignores it.

F7 (nit): sc_leak_scan failed open
- Fix, /home/daniel/Projects/ScholarChain/scripts/lib/common.sh:
  - sc_leak_scan (228) uses `grep -Eqa`: grep exit 1 means clean, exit 0 means a match, and any other code is treated as a match (fail closed) with a warning;
  - sc_leak_scan_report (243) uses `-a` and prints `<file>:unreadable` for an unreadable argument.
- Self-tests in test-evidence-lib.sh: a secret after a NUL byte, a missing file, a clean file plus a missing file, a mode-000 file, and the unreadable report line. All of them fail against the old code.

F8 (nit): undocumented failure_trigger
- Fix: new `sc_experiment_failure_trigger_ok` (/home/daniel/Projects/ScholarChain/scripts/lib/experiment.sh:159). The key is optional, accepted only for kind failure-recovery, as 1-64 characters of [A-Za-z0-9._-]. Anything else is refused at the approval gate with exit 21 (run-experiment.sh:215-217); the run-time fallback "(invalid token in record)" is gone (585-586).
- Documented in: run-experiment.sh header 43-46, scripts/README.md:59, and the infra/terraform/README.md record template at 365-372.
- Self-tests: 6 cases in test-experiment-lib.sh, a static check that validation happens at the gate before any raw write, and test-script-docs.sh checks that all three documents carry the key.

Readiness inference (human decision): documented as an accepted limitation in:
- the smoke-test.sh header (line 58 onward);
- scripts/README.md, new section "Known limitation: readiness through the ALB is inferred (accepted)" (line 80);
- infra/terraform/README.md:233.
It states that no readiness route is exposed, the target-group check stays on /healthz (verified at ingress.tf:44-45), and graph-api's readiness is not verified. test-script-docs.sh holds all of this.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/scripts/tests/test-metrics-lib.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-script-docs.sh
(Both set to mode 755 after the clean-checkout run; this was a mode-only change.)

FILES MODIFIED (all under scripts/** and infra/**):
- /home/daniel/Projects/ScholarChain/scripts/lib/metrics.sh
- /home/daniel/Projects/ScholarChain/scripts/lib/evidence.sh
- /home/daniel/Projects/ScholarChain/scripts/lib/common.sh
- /home/daniel/Projects/ScholarChain/scripts/lib/experiment.sh
- /home/daniel/Projects/ScholarChain/scripts/archive-evidence.sh
- /home/daniel/Projects/ScholarChain/scripts/run-experiment.sh
- /home/daniel/Projects/ScholarChain/scripts/smoke-test.sh (header only)
- /home/daniel/Projects/ScholarChain/scripts/check.sh (header and comment only)
- /home/daniel/Projects/ScholarChain/scripts/README.md
- /home/daniel/Projects/ScholarChain/scripts/tests/test-evidence-lib.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-experiment-lib.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-smoke-test.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/stubs/aws
- /home/daniel/Projects/ScholarChain/scripts/tests/stubs/curl
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md (documentation only)
No Terraform (*.tf) file changed in this repair.

COMMANDS RUN (exact output of the required runs):

Run 1: bash -n and shellcheck (ShellCheck version: 0.11.0)
- Non-gated, 20 files: `bash -n: 20 non-gated files, failures=0` and `shellcheck: 20 non-gated files, no findings`.
  - The first lint pass reported 2 SC2221/SC2222 warnings (two names already covered by wider patterns) and 5 SC2016 infos (intentional literal strings). All fixed, then re-run clean.
- Gated, 6 files, in their own tool calls, checked only:
  - `bash -n OK: 6 gated files`
  - `shellcheck: 6 gated files, no findings` (after one fix: SC2178/SC2128 from a variable-name clash; the library array was renamed `scan_files`).
- check.sh G7/G8 counted 26 files in both runs: these 26, plus their combined counts.

Run 2: ./scripts/check.sh in the working tree. Exit 0. Before starting I confirmed no sbt process was running.
```
    G1 PASS 5s agent constitution (validate-agent-files.sh)
    G2 PASS 77s hook regression cases (test-hooks.sh)        test-hooks: 796 passed, 0 failed
    G3 PASS 0s JSON configuration parse
    G4 PASS 0s hook syntax (bash -n)
    G5 PASS 608s sbt check (...)   [success] Total time: 585 s (0:09:45.0); [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
    G6 PASS 40s dataset validation (offline)                  validate-datasets: OK
    G7 PASS 0s shell syntax                                   bash -n: 26 files checked
    G8 PASS 5s shellcheck                                     shellcheck 0.11.0: 26 files ... shellcheck: no findings
    G9 PASS 14s script self-tests   test-evidence-lib 97/0, test-experiment-lib 70/0, test-metrics-lib 16/0, test-script-docs 12/0, test-smoke-test 89/0; RESULT PASS 5 test files
    G10 PASS 0s terraform fmt -recursive -check
    G11 PASS 7s terraform init -backend=false and validate    init OK / Success! The configuration is valid. (x2: root and bootstrap)
CHECK RESULTS target/check/20261111T194833Z-109fb36e1b92
==> [check] RESULT PASS all 11 gates passed
```
The shared secret scan over that run's check.log and summary.json printed `LEAK-SCAN: CLEAN`.

Run 3: clean-checkout proof
- `git clone --no-hardlinks` of HEAD 109fb36 into /home/daniel/Projects/ScholarChain-clean-checkout. No previous clone existed, so nothing was removed.
- Applied the Phase 13 changes: scripts/ and infra/ were copied with tar `--exclude=.terraform`. That copies the tracked diff and the untracked files; under scripts/ and infra/ only .terraform/ directories are ignored.
- Verified: `diff -rq` printed `scripts/ and infra/ IDENTICAL (excluding .terraform/)`, and the clone's `git status --porcelain` equals the repository's status for scripts/ and infra/ (18 entries: 9 modified, 9 untracked).
- No .terraform/ existed in the clone before the run.
- Ran /home/daniel/Projects/ScholarChain-clean-checkout/scripts/check.sh only after the working-tree run had ended and no sbt was running. Exit 0:
```
    [check] commit 109fb36e1b92d205a48b6a6587bd95015d1256a3 (dirty tree)
    G1 PASS 5s agent constitution (validate-agent-files.sh)
    G2 PASS 76s hook regression cases                         test-hooks: 796 passed, 0 failed (hooks: .../ScholarChain-clean-checkout/.claude/hooks)
    G3 PASS 0s JSON configuration parse                       tracked JSON files parsed: 67
    G4 PASS 0s hook syntax (bash -n)
    G5 PASS 789s sbt check   [success] Total time: 143 s (first build) ... [success] Total time: 574 s (0:09:34.0); [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain-clean-checkout/.claude/.last-test-run
    G6 PASS 39s dataset validation (offline)                  validate-datasets: OK
    G7 PASS 0s shell syntax                                   bash -n: 26 files checked
    G8 PASS 5s shellcheck                                     shellcheck: no findings
    G9 PASS 14s script self-tests                             RESULT PASS 5 test files (97/70/16/12/89 passed, 0 failed)
    G10 PASS 0s terraform fmt -recursive -check
    G11 PASS 13s terraform init and validate                  init OK / Success! The configuration is valid. (x2)
CHECK RESULTS target/check/20261111T200226Z-109fb36e1b92
==> [check] RESULT PASS all 11 gates passed
```
- G1 passes outside /tmp. This confirms the first-pass G1 failure was caused only by guard-ownership.sh allowing every /tmp path, as recorded in repair-01. No constitutional change was made.
- What came from the machine rather than the clone:
  - the user-level ~/.sbt, ivy and coursier dependency caches were shared, so downloads from the Maven resolvers were not exercised;
  - the Terraform provider was downloaded fresh into the clone's own infra/terraform/.terraform/plugin-cache (hashicorp/aws 6.72.0), so the registry path was exercised;
  - JDK, sbt, Terraform 1.17.x, shellcheck, jq and python3 are machine prerequisites, as documented in the check.sh header.
- File modes: tar preserved the working-tree modes, so the clone has run-experiment.sh and archive-evidence.sh at 644, exactly as a commit of the current tree would record them (F5). check.sh never executes either, so its result does not depend on F5.

Other commands:
- Each test file run on its own while developing; scripts/tests/run-script-tests.sh (5 files PASS).
- The revert and mutation proofs above, all in the scratchpad at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/f3ab105b-e10f-4ba0-8862-c61418334db8/scratchpad/{revert-f1-a,revert-f2,revert-f3-a,mutate-f4-a}.
- A jq argv versus stdin demonstration: `Argument list too long` at 140000 bytes through argv; stdin succeeds.
- Two greps were refused by the guard because the patterns contained `$(` text or a heredoc named the gated script. I re-ran them with plain patterns and the Edit tool. No guard was bypassed.
- I executed no gated script, made no AWS call, and ran no terraform plan or apply.

TEST RESULTS: script self-tests 284 passed, 0 failed (97 + 70 + 16 + 12 + 89), in both check.sh runs. `sbt check` passed inside G5 in both runs (markTestRun observed both times).

VALIDATION RESULTS:
- fmt PASS (G10, both runs);
- validate PASS (G11, root and bootstrap, both runs);
- bash -n PASS (26 of 26 files);
- shellcheck: no findings (26 files);
- security scan: the Terraform code is unchanged in this repair (README text only), so checkov was not re-run; the first-pass result stands (799 passed, 0 failed, 29 skipped).

PLAN SUMMARY: unchanged by this repair (no *.tf change; plan not re-run). The first-pass Phase 13 plans stand:
- course defaults: add=270 change=0 destroy=0 replace=0;
- all toggles: add=329 change=0 destroy=0 replace=0;
- 0 stateful replacements; 32 IAM creates;
- high-cost creations: 0 (defaults) and 21 (all toggles).
A deployable checksum still requires a re-plan with `scripts/plan.sh --env course` at the clean, committed Phase 13 commit.

REQUIRED ENVIRONMENT VARIABLES (names only): unchanged: SCHOLARCHAIN_AWS_READONLY_PROFILE, AWS_PROFILE, TF_VAR_budget_notification_email, TF_PLUGIN_CACHE_DIR (optional), SCHOLARCHAIN_SMOKE_API_KEY, SCHOLARCHAIN_API_BASE_URL, SCHOLARCHAIN_EXPERIMENT_API_KEY, SC_AWS_TIMEOUT and SC_TF_TIMEOUT (optional). Self-test-only variables: STUB_CW_POINTS, STUB_CW_FAIL.

HUMAN APPROVAL POINTS:
- Unchanged.
- The experiment approval record gains one optional key, `failure_trigger` (failure-recovery only); it is documented in the record template.
- The readiness inference is recorded as accepted, per the 2026-11-11 decision.

ASSUMPTIONS:
- Copying the run-experiment.sh and archive-evidence.sh content into the clone with tar is the sanctioned "apply the untracked files" step of repair-01. Nothing in the clone executed them.
- The registry-auth pattern targets base64 values of 16 or more characters. A shorter or differently formatted credential is caught only by the name rules (.docker/ and so on).

RISKS:
- Run guard limits:
  - SIGKILL cannot be trapped.
  - bash runs a trap only after the current foreground command ends, so a signal during `sleep` waits up to the pause (at most 600 s), the poll interval (300 s) or the metric period (300 s).
  - When run-experiment.sh is started as a background job of a non-interactive shell, SIGINT is ignored at entry and cannot be trapped; TERM and HUP still work.
  - Query-load clients are killed through their subshells; an in-flight curl continues until its --max-time.
- run-experiment.sh and archive-evidence.sh changes are verified by syntax, lint, the library self-tests and the static wiring checks only; they were not executed (guard-bound to other operators).
- Remaining argv-size exposure, low:
  - archive.json passes `items` and `references` with `--argjson`, which would exceed 131072 bytes only at about 600 or more archive items;
  - run-record.json's `rawFiles` list likewise needs hundreds of raw files.
  - I can move both to stdin if the reviewer wants it.
- The new forbidden-name patterns (*secret*, *token*, *credential*, *password*) refuse any evidence file with those words in its name. No current evidence file name contains them.
- The reviewer's accepted risk stands: archive-evidence.sh cannot identify its operator. This is documented in its header.
- /home/daniel/Projects/ScholarChain-clean-checkout remains on disk: a full clone with build output and a .claude/.last-test-run marker. The human may delete it.

MANUAL ACTION REQUIRED:
1. F5 (human architect): `chmod +x scripts/run-experiment.sh scripts/archive-evidence.sh` (or commit them as 100755). The guard refuses chmod on gated scripts for agents.
2. Optional: remove /home/daniel/Projects/ScholarChain-clean-checkout after review.
3. Phase 14 items from agent-report-01 are unchanged (smoke-test API key and its digest; re-plan at the clean commit).

BLOCKED-ON OWNER: none for this repair. Still open from agent-report-01, routed by the orchestrator:
- experiment-engineer: example manifests under experiments/<id>/;
- a module or test agent: run `run-bounded-pipeline.sh --local`;
- documentation-engineer: README reproduction text in Phase 17.

BLOCKED-ON EVIDENCE: none.

NEXT GATE: code-reviewer re-review of the repair diff (F1-F4, F6-F8, readiness documentation), then human sign-off. The human applies F5 at commit. No apply.
```

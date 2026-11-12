# Phase 13, review report 02: code-reviewer (re-review after repair 01)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 13 re-review after repair 01, read-only. Sources: /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/prompt.md, review-report-01.md, repair-01.md and agent-report-02.md. Scope: the full working-tree diff against HEAD 109fb36, focusing on the files the repair changed.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
- `git diff HEAD --stat`; `git diff HEAD` of scripts/lib/common.sh and scripts/plan.sh.
- Files read in full: lib/evidence.sh, lib/common.sh, lib/experiment.sh, lib/metrics.sh (export section), archive-evidence.sh, run-experiment.sh, smoke-test.sh (header plus lines 230-349), check.sh (header), scripts/README.md, infra/terraform/README.md (lines 215-244 and 340-384), tests/lib/harness.sh, test-evidence-lib.sh, test-experiment-lib.sh, test-metrics-lib.sh, test-script-docs.sh, test-smoke-test.sh, stubs/aws, stubs/curl.
- grep:
  - sc_leak_scan / SC_LEAK_PATTERNS callers across scripts/;
  - traps in the sourced libraries;
  - `--argjson` uses in the non-gated scripts;
  - ALB path_patterns in locals.tf and ingress.tf; the `/healthz` health-check path;
  - retrieval bounds in infra/config/scholarchain-config-course.yaml.
- SC_LEAK_PATTERNS (copied verbatim) with `grep -rEca` over every existing plan.txt, plan.log, summary.json and metadata.json under infra/terraform/.terraform/plans/course/, and over both target/check/*/check.log and summary.json files.
- `ls -ld` on the repository path components; `ls -la` on scripts/ and the evidence directories.
- `jq` on both check.sh summary.json files (working tree, and the clean checkout at /home/daniel/Projects/ScholarChain-clean-checkout); grep of the self-test totals in check.log.
- shellcheck -x -P SCRIPTDIR -S style:
  - 18 non-gated files: no output;
  - run-experiment.sh and archive-evidence.sh, in their own call: no output.
- bash -n on lib/evidence.sh, run-experiment.sh and archive-evidence.sh (one call each): no output.
- `stat -c '%a %n'` on the two gated scripts.
- Two greps naming a gated script (deploy.sh, run-experiment.sh) with a `\|` pattern were refused by guard-dangerous. I did not retry them as shell variants. The same facts came from the recursive grep over scripts/ and from reading run-experiment.sh in full with the Read tool.

TEST RESULTS: not run (the reviewer is read-only). Artifacts on disk that I observed:
- /home/daniel/Projects/ScholarChain/target/check/20261111T194833Z-109fb36e1b92/summary.json: G1-G11 all `passed:true, exitCode:0`.
- Its check.log shows test-evidence-lib 97/0, test-experiment-lib 70/0, test-metrics-lib 16/0, test-script-docs 12/0 and test-smoke-test 89/0, then "RESULT PASS all 11 gates passed".
- That run finished at 14:01 local. The last source edit was 13:47, so the run covers the current content.
- The clean-checkout summary.json (/home/daniel/Projects/ScholarChain-clean-checkout/target/check/20261111T200226Z-109fb36e1b92/summary.json) also shows 11/11 passed.

VALIDATION RESULTS:
- shellcheck: no findings on 20 files (18 non-gated plus 2 gated).
- bash -n: clean on the 3 files I checked.
- SC_LEAK_PATTERNS, including the new registry-auth alternative: 0 matches in every existing plan.txt, plan.log, summary.json, metadata.json, check.log and check summary.json.

VERDICT: APPROVE

PRIOR FINDINGS, STATUS
- **F1 (major): FIXED.**
  - metrics.sh:151 now pipes the response to jq through the printf builtin. It writes `<out>.partial` and renames it, and on failure removes the partial file and returns 1.
  - test-metrics-lib.sh:44-57 asserts the stub response is over 131072 bytes (15 series x 400 points), that the export succeeds, and that all 6000 datapoints are kept.
  - The test bites: with `--argjson r "$raw"` restored, execve fails with E2BIG and the export returns non-zero, so the `0` assertion fails.
  - Both callers now get the fix: archive-evidence.sh:275, and run-experiment.sh through export_metrics at 379.
- **F2 (major): FIXED.**
  - evidence.sh:56-91 sc_ev_source refuses, with exit 92:
    - control characters and `..` components;
    - paths outside the repository;
    - paths whose repository-relative form does not match the option's anchored ERE;
    - a symbolic link in any component below the root, checked per component after the trailing slash is stripped.
  - archive-evidence.sh:144-145 and 161-174 confine every source before staging. A refusal inside `arr[i]="$(...)"` propagates its code under set -e.
  - copy_named and the release loop assign separately, so exit codes 92 and 24 survive (199, 243, 255).
  - The listings surface symbolic links and FIFOs. sc_ev_copy and sc_ev_reference refuse them.
  - test-evidence-lib.sh:93-170 covers:
    - the review's .docker case (outside the repository);
    - a trailing-slash link, an intermediate link and an outside link pointing inside;
    - the wrong root, `..`, a FIFO, and links in the listings;
    - forbidden names and a registry auth value.
  - None of these tests would pass with sc_ev_source removed or reduced to a last-component check (lines 128 and 135).
- **F3 (minor): FIXED.**
  - lib/experiment.sh:203-246 adds the guard.
  - run-experiment.sh:392-395 runs install, then `mkdir "$raw"`, then activate. Every variable the writer reads is set at 307-316, before install.
  - query-load registers its clients and temporary directory at 489 and 516. The runner sets no trap of its own; I read the whole file.
  - The leak scan runs at 600-603, before SUCCEEDED at 604.
  - The traps are not inherited by the `client &` subshells (bash resets traps in async subshells), so a finishing client never writes a record.
  - test-experiment-lib.sh:120-271 drives the real guard through these cases:
    - set -e, sc_die and a failed command substitution: exit 72, FAILED, reason and times;
    - TERM and HUP: child killed, temporary directory removed;
    - an explicit failure keeps its own reason; success keeps SUCCEEDED;
    - before-mkdir and an existing directory: plain exit 1, earlier record untouched.
  - Plus static ordering checks of the runner.
  - The test bites: against the first-pass library, sc_run_guard_* does not exist.
- **F4 (minor): FIXED,** with one remaining gap (R1).
  - The new curl-stub scenarios isolate each comparison: replay-new-query (header true, new queryId) and replay-new-hash (same queryId, other hash) each fail I1 on that comparison alone.
  - conflict-accepted and conflict-wrong-code fail I2 on the status and on the code.
  - explain-over-bound, explain-over-depth and explain-no-plan fail X1 (test-smoke-test.sh:132-172).
- **F5 (minor, human): information only.** Both scripts are still mode 644:
  - `644 /home/daniel/Projects/ScholarChain/scripts/run-experiment.sh`
  - `644 /home/daniel/Projects/ScholarChain/scripts/archive-evidence.sh`
- **F6 (nit): FIXED.** The check.sh:28-36 header now names infra/terraform/.terraform/plugin-cache/. test-script-docs.sh:29-38 ties the header to the code default and to the Git-ignore entry.
- **F7 (nit): FIXED.**
  - common.sh:228-239 runs `grep -Eqa`: exit 1 means clean, and 0 or any other code counts as a match, with a warning.
  - sc_leak_scan_report adds `file:unreadable` lines.
  - The tests cover a secret after a NUL byte, a missing file, a clean file plus a missing file, and a mode-000 file (test-evidence-lib.sh:177-189). All of them fail against the old `grep -Eq` with `|| return 1`.
- **F8 (nit): FIXED.**
  - experiment.sh:159-162 validates the key. It is checked at run-experiment.sh:215-217, before sc_require_approved_commit and before any raw write.
  - It is documented in three places, matching the code: the runner header (43-46), scripts/README.md:59-61 and the record template (infra/terraform/README.md:365-372).

FINDINGS:

R1 | nit | /home/daniel/Projects/ScholarChain/scripts/tests/test-smoke-test.sh:160-172 (with stubs/curl:178-184 and smoke-test.sh:295-296)
- **Defect:** X1 has no failing case for the vectorLimit bound.
  - The stub always returns vectorLimit 50, which equals the configured retrieval.vectorLimit 50 (infra/config/scholarchain-config-course.yaml:197).
  - Removing `.vectorLimit <= $v` from the X1 expression would pass the whole suite.
  - The X1 queryId-equality and schemaVersion conditions likewise have no failing case.
- **Impact:** test strength only. smoke-test.sh is correct as written.
- **Fix:** add an `explain-over-vector` scenario (vectorLimit 51).
- **Owner:** infra-engineer. Not blocking.

REGRESSION CHECKS (no finding):
- **New forbidden-name patterns (evidence.sh:27-43).** They match against the basename, plus path patterns on the repository-relative path.
  - None of the real evidence names matches: metadata.json, summary.json, plan.sha256, plan.log, check.log, package-manifest.json, SHA256SUMS, deployment.json, pre-deploy-state.json, outputs.json, deployed-images.json, smoke-test.json, run-manifest.json, run-record.json.
  - None of the real roots matches either: `infra/terraform/.terraform/plans/...` is `.terraform/`, not `.terraform.d/`; target/check/... and target/package/....
  - The self-test asserts most of these, plus config.json and local.env.example, as allowed (lines 88-91).
  - Accepted over-block (fail closed): a future release record whose name contains token, secret, credential or password would refuse the archive.
- **New SC_LEAK_PATTERNS alternative.** 0 matches across all existing plan and check artifacts (observed). It requires a JSON-style `"auth":` key; the terraform show and plan.log formats use `=`.
- **sc_leak_scan fail-closed, per caller.**
  - The only callers are plan.sh:231 (plan.log and plan.txt, both written before the scan), sc_ev_copy (a regular file checked first), archive-evidence.sh:278, sc_experiment_raw_leaks, and run-experiment.sh:607.
  - deploy.sh, package.sh, check.sh and run-bounded-pipeline.sh do not call it (recursive grep over scripts/). The work order's caller list is broader than the code.
  - No caller passes a missing or unreadable file in its normal flow, so fail-closed only adds refusals in abnormal states.
  - plan.sh's exit-31 message still says "secret-like text found" when the cause is a scan error. The preceding WARN and `:unreadable` report line make the cause visible.
- **Run guard.**
  - Exit codes: a signal gives exit 72 with a FAILED record; an explicit failure gives 72; success gives 0; before activation the plain code is kept.
  - It writes only `${raw}/.run-record.json.partial` and `${raw}/run-record.json`, and only after the mkdir of a directory this run created.
  - Signals that arrive while the handler runs are untrapped (trap reset at its start). That is acceptable.
- **SC_REPO_ROOT and confinement.**
  - SC_REPO_ROOT now comes from the library's own location, which is an improvement over the caller's working directory.
  - No component of /home/daniel/Projects/ScholarChain, target/, target/check, reports/, experiments/, infra/terraform/.terraform or .terraform/plans is a symbolic link, so the documented pre-deployment invocation resolves.
  - The plan-dir ERE matches the real plan directories, for example `course/20261111T190720Z-defaults`.
  - A sibling like ScholarChain-clean-checkout cannot prefix-match the root, because the match requires `root/`.
- **Readiness documentation.** It is accurate in the smoke-test.sh header (49-65), scripts/README.md:80-91 and infra/terraform/README.md:230-235.
  - The ALB routes only /v1/query, /v1/jobs/*, /v1/evidence/*, /v1/graph/* and /v1/explain/* (locals.tf:137-169).
  - The health check is `/healthz` (ingress.tf:45).
  - graph-api serves no smoke request, as stated.
- **Residual argv risk (owner's RISKS): acceptable, not a finding.**
  - Raw runs write about 3-8 files (requests.csv, request-body.json, levels.json, cloudwatch.json; execution*, emr-*; observations.jsonl, service-events.json), so rawFiles and the archive references stay in the low kilobytes.
  - archive.json items are about 250 bytes each, so exceeding 131072 bytes would take about 500 items. That means hundreds of source directories.
  - Every other `--argjson` in the scripts carries a bounded small value.

ASSUMPTIONS:
- The "test bites" judgments come from reading each test against the code it exercises. I did not re-run the owner's revert proofs; the reviewer may not execute scripts.
- Async subshells do not run the parent's EXIT, TERM or HUP traps. This is documented bash behaviour (traps are reset in subshells), and the guard test exercises it.

RISKS:
- On an interrupted query-load run, the in-flight level's per-client CSVs are removed with the temporary directory. Only completed levels reach raw/requests.csv. The header documents this, and the first-pass design behaved the same way.
- run-experiment.sh and archive-evidence.sh are verified by reading, lint, library self-tests and static wiring checks only. They have never been executed: they are bound to other operators, and the experiment-engineer and deploy-engineer runs are still pending.
- In run-experiment.sh, run-record.json is scanned just after SUCCEEDED is written (606-609). A match rewrites it as FAILED, so SUCCEEDED could survive only if that second write also failed.
- The reviewer's accepted risk stands: archive-evidence.sh cannot identify its operator.

MANUAL ACTION REQUIRED:
- Human architect (F5): `chmod +x scripts/run-experiment.sh scripts/archive-evidence.sh`, or commit them as 100755.
- Optional: remove /home/daniel/Projects/ScholarChain-clean-checkout.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator routes R1 (nit, optional) to infra-engineer, then sequencing step 2 (experiment-engineer and deploy-engineer non-mutating runs) and the human gate, with F5 applied at commit.
```

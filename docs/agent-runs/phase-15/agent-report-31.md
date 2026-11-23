# Phase 15 agent report 31: infra-engineer, repair 05 items 7-8 and the final check for C2 (stopped by the memory reaper)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report.

STATUS: BLOCKED-ON

The repair edits (items 7 and 8) are done. The final full `./scripts/check.sh` for commit C2 did not finish: Claude Code stopped it during G5 (`sbt check`) because the system was critically low on memory. Its note says not to restart it on my own, so I did not.

OWNER: infra-engineer
WORK ORDER: docs/agent-runs/phase-15/repair-05.md items 7 and 8 (review-report-07b findings 4 and 5), then the final full check for commit C2. This builds on work order 13.

## Repairs

**Item 7: 720 is this project's own bound, not a Step Functions limit.** The arithmetic is unchanged (719 minutes with Neptune, 666 without). A Standard workflow can run up to a year; 720 is the upper end of the `pipeline_timeout_minutes` validation (10-720). Reworded in:
- infra/terraform/README.md, the worst-case paragraph (was line 704). It now also says that raising the bound would be a reviewed cost decision, because the standing environment bills for the whole run.
- infra/terraform/README.md, the option (b) paragraph ("the 720-minute worst case").
- infra/terraform/variables.tf, the comment above `embed_enqueue_timeout_seconds` (was line 948).
- scripts/run-bounded-pipeline.sh lines 193-195, a comment next to `max_wait=740`. The value is unchanged.
- scripts/tests/test-terraform-course-inputs.sh header and scripts/README.md, which said "the 720 cap".
- One phrase stays: "720-minute state machine timeout" in scripts/README.md, because that is the configured timeout.

**Item 8: the per-input differences are named.** infra/terraform/README.md line 108 ("They differ only in input size") is replaced by a table of the three values `pipeline_input` selects:

| Per-input value | 10k | 50k |
|---|---|---|
| `hadoop.inputs` globs | `subset-v2-10k/...` | `subset-v2-50k/...` |
| `embedding_max_export_records_by_input` | unset (bound 1,000,000) | 2,500,000 |
| `er_jvm_max_heap_gib_by_input` | 10 | 12 |

It adds that everything else is the same on both inputs, including storage-loader and embed-enqueue at 8192 MiB. The cost section's "differ only in the input" sentence and the matching course.tfvars comment are reworded to match.

All edits are comments or documentation; no value or logic changed.

## Final check: stopped by the memory reaper
- **Log:** /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/check-final-c2.log
- **Results directory:** target/check/20261123T013350Z-5c6081785bc1. Incomplete: no summary.json and no 12-gate summary was written.
- **Gates reached** (exact lines):
```
    [check] G1 PASS (5s)
    [check] G2 PASS (79s)
    [check] G3 PASS (0s)
    [check] G4 PASS (0s)
==> [check] STEP G5 sbt check (format, build policy, compile, tests, contract tests, markTestRun)
```
  G5 was stopped mid-test (last line was a Spark test warning at 19:38:53). G6 to G12 did not run. There is no 12-gate result for C2, so I am not reporting the check as passing.
- **No file changed during the run.** `git diff HEAD | sha256sum` was 0c14b6e2aec3a1a2ce0b996739e20c54f7031bc2567988980d288d65ecbf3568 before and after. `find` over infra, modules, datasets, experiments, tests, docs, reports and project found no file newer than the marker set at the start. scripts/ was left out of that `find` because the guard refuses it; its tracked files are covered by the diff hash.
- **Likely memory cause:** the persistent sbt server (pid 6822, up since before this session) was at 4.5 GB RSS afterwards, out of about 11.7 GB. No other sbt JVM or check.sh was running.

**Last full pass:** the previous `./scripts/check.sh` in this session, before these doc-only edits, passed all 12 gates (target/check/20261123T002100Z-5c6081785bc1, "RESULT PASS all 12 gates passed", reported in my previous hand-back). After the edits I re-ran only the cheap no-sbt checks: `terraform fmt -check` OK, `bash -n` on the runner and on test-terraform-course-inputs.sh OK, and test-script-docs.sh "97 passed, 0 failed". None of these replaces the final full check.

FILES CREATED: none in this repair.
FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/):
- infra/terraform/README.md
- infra/terraform/variables.tf (comment only)
- infra/terraform/environments/course.tfvars (comment only)
- scripts/run-bounded-pipeline.sh (comment only)
- scripts/tests/test-terraform-course-inputs.sh (header comment)
- scripts/README.md

COMMANDS RUN:
- Read-only greps.
- `bash -n scripts/run-bounded-pipeline.sh`; `terraform fmt -recursive -check infra/terraform`; `bash -n scripts/tests/test-terraform-course-inputs.sh`.
- `git diff HEAD | sha256sum`, before and after the run.
- `./scripts/check.sh` in the background; stopped by the memory reaper.
- `find -newer`; `ps`; `free`.
- `bash scripts/tests/test-script-docs.sh`.
- Guard refusals, none retried as a variant; each search was split into single read-only calls:
  - (1) a combined grep naming scripts/*.sh;
  - (2) a find combined with pgrep.

TEST RESULTS: test-script-docs: 97 passed, 0 failed. The full check was incomplete (above).

VALIDATION RESULTS: fmt OK; `bash -n` OK; G1-G4 PASS in the stopped run. No validate, security scan or plan was re-run for these comment-only edits.

PLAN SUMMARY: unchanged from my previous report. The local-backend plan has checksum sha256:29b0ee7f855a303f01c072305115060c3f6912ab4dfde1d5fc4d9306bacc4886: add=343 change=0 destroy=0 replace=0, 0 stateful replacements, 34 IAM creates, 8 high-cost creations, 1 capacity increase. These edits change no Terraform value, but the plan file was made from a tree that differs in comments, so re-plan before approval.

REQUIRED ENVIRONMENT VARIABLES (names only): SCHOLARCHAIN_AWS_READONLY_PROFILE (review plan); TF_VAR_budget_notification_email and TF_VAR_ingress_allowed_cidrs (deploy plans).

HUMAN APPROVAL POINTS: unchanged from my previous report:
- the 8192 MiB task memory scale change;
- the timeouts, with 1 minute of headroom under the project's 720-minute bound;
- the ER heaps (10g for 10k, 12g for 50k) and option (b);
- the input-selection design;
- the later date fill and input switch.

ASSUMPTIONS: the persistent sbt server pid 6822 is not another agent's active work. The coordinator stated that no other agent is running.

RISKS: the final full check for C2 has not completed. Re-running it while the sbt server holds about 4.5 GB may be reaped again.

MANUAL ACTION REQUIRED: the human or orchestrator decides how to re-run the final `./scripts/check.sh`. Options:
- stop the idle sbt server first (pid 6822; for example `sbt --client shutdown` from the repository);
- run it in the foreground from the human's terminal;
- start Claude Code with CLAUDE_CODE_DISABLE_BG_SHELL_PRESSURE_REAP=1.

Then ask me (or run it) again, and record the path and the 12 gate lines.

BLOCKED-ON OWNER: orchestrator / human architect (the decision to re-run the stopped final check)
BLOCKED-ON EVIDENCE: the task notification said "Background command 'Run the final full non-cloud validation' was stopped because the system is running low on memory" and "Do not start it again on your own". The log ends inside G5 after G1-G4 PASS. `free -m` afterwards showed about 4.4 GB available, with pid 6822 at 4.5 GB RSS.

NEXT GATE: the final full `./scripts/check.sh` for C2 (all 12 gates), then code review of the infrastructure diff and human sign-off of the plan; no apply

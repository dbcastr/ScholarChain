# Phase 12, repair 12: review-report-06 follow-ups

Source: `review-report-06.md`. Verdict APPROVE for F1-F6, the ExitCode check and the vector-load change. One minor documentation finding (N1) and one optional hardening remain.

## Human decisions (2026-11-10, AskUserQuestion)

- **Timeout: "Raise to 620".**
  - `pipeline_timeout_minutes` default 600 -> 620.
  - The `--max-wait-minutes` default in `run-bounded-pipeline.sh` 620 -> 640.
  - This covers the start-failure retry worst case of about 616 minutes with Neptune.
  - The plans change, so new checksums replace those in agent-report-14.
- **N1: "Add warning now".** A README bullet and a script header bullet state:
  - a NeptuneLoad that fails after the lock leaves the cluster held by an incomplete graph run;
  - the pipeline cannot resume it;
  - recovery is the human-only reset.

## Routing

| Owner | Work |
|---|---|
| infra-engineer | Both changes above, then fmt, validate, checkov, `bash -n`, shellcheck, and re-planning both variants. |

## Results

- **infra-engineer (`agent-report-16.md`):** timeout 620 and wait 640; the worst-case guard now includes the RunTask start-retry waits (563 minutes with defaults, 616 with Neptune); the N1 bullets are in the README and the script header.
  - The orchestrator re-ran `terraform fmt -check` (exit 0), `validate` (Success), shellcheck (exit 0) and `bash -n` (exit 0).
  - Plan checksums verified: defaults 988da00f1c3ba55f935db2d2ce65c4ffdeb8a91ea92112fc8cb81514b849ef5f, all toggles 7c1486ef0ce69c010559d0b224978ab8f6d6ddb1fad7580d8f8c69b2cc2dac9c.
- **storage-engineer (`agent-report-17.md`):** the exit-7 message now names the same-`--graph-run-id` condition and the CONFLICT for other graph runs, pinned by three assertions. `sbt check` passed: 2374 passed, 0 failed, 5 ignored, marker 00:17:15. No source is newer.
  - The `NeptuneLoadCommand` Scaladoc has the same ambiguity. It is noted for Phase 13 in gate-summary.

No code-reviewer pass is planned for this documentation and default-value change. The orchestrator re-verifies the gates and the diff, and the change is listed in the gate summary for the human.

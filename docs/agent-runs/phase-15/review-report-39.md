# Phase 15 review report 39: code-reviewer, confirmation of the review-report-38 repairs (work order 120, prompt-only; APPROVE, 1 minor finding)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.

- **Scope:** diff 306acb3b…4334 and test 1bc7634b…ccee (mode 755), both confirmed before and after.
- **Checks run:** bash -n and shellcheck -x clean.

VERDICT: APPROVE

## Confirmed fixed
- **F1:**
  - `\A…\z` anchors throughout; `grammar()` refuses line breaks, with no regression for the existing kinds;
  - indexed ID and text reading with a count check, so "null" can no longer be sent;
  - regression tests at test:83-87, 127-130 and 381-393.
- **F3:** sc_qs_extract is anchored, with a bash ERE re-check before any URL is built. The newline-evidence scenario asserts no GET.
- **F2:** fail_run and record_failed scan before writing; locations only; the "human decides" message on a hit. The test's writer copies are text-identical (enforced by an awk assertion). See the minor finding below.
- **F4:** scrub, then cut (test:481-483).
- **F5:** `sc_qs_ok` gates the counters, follow-ups and the FAILED rule; requestOutcomes.http200 stays status-only and is documented (test:402-411).
- **F6:** the README statements match the code.
- **Nits:** fixed.
- **Additions:**
  - `--max-filesize` on every call, and the stub's exit-63 emulation matches curl;
  - `core.hooksPath=/dev/null` is limited to the temporary clone.
- **No new security, secrecy or AWS issue:** 14 operations; iam.tf and the fixture are unchanged. Query-load and the pipeline kinds now also scan on FAILED, an intended tightening.

## Minor finding (owner infra-engineer)
- **run-experiment.sh:455-456:** failed_leak_scan sets `leak_scan_done=true` before the scan runs. A Ctrl-C or TERM during the scan makes the guard's record_failed skip it, write FAILED with no scan, and print "commit it" over raw files with bodies. This is a narrow window, but a way to skip the scan.
- **Fix:** set the flag after the `leak_hits=…` assignment, and update the test's copied function.

## Nits (no action needed)
- The guard path prints hit locations twice (bash dynamic scope).
- The docs write the questionsSha256 grammar as `^…$` while the code uses `\A…\z`; same meaning.

## Risks
- The CIDR rule fails closed, including on the committed questions.json.
- `--max-filesize` relies on Content-Length in older curl, so the omit backstop remains.
- jq gsub over 4 MiB of text is CPU-bounded only by the input (own API, low risk).

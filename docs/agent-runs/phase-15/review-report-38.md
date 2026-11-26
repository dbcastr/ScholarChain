# Phase 15 review report 38: code-reviewer, experiment kind `query-set` (work order 119, prompt-only; REQUEST_CHANGES, 2 major and 4 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.

- **Scope:** scripts diff ef5ebbb5…ca49 and test fca17640…31a2, both confirmed before and after.
- **Checks run:** bash -n and shellcheck -x clean. infra/ and the fixtures are unchanged.

VERDICT: REQUEST_CHANGES

## Findings (owner infra-engineer)
1. **MAJOR, experiment.sh:597 (grammar) and :735/:766 (loop).** jq `test()` treats `$` as end of string or before a final newline, so `"questionId":"q01\n"` passes every check.
   - `mapfile` then splits it into two IDs, and the loop sends `.questions[n].question` = "null" as an extra paid query.
   - Every later questionId in the raw files is shifted, which silently corrupts the evaluation data.
   - Fix: `\A…\z` anchors (also for questionsSha256 through `grammar()`); require the ID count to equal `.questions | length`, or read ID and text together by index; refuse a non-string question; add a test.
2. **MAJOR, run-experiment.sh:476-482 (fail_run), :444-448 (record_failed), scans at about :1022-1038.** A FAILED query-set run (401/403 mid-run, a CloudWatch failure, no 200, a local failure, a signal) writes run-record.json and exits 72 without running `sc_experiment_raw_leaks` or the query-set leak scans. It still says to commit the files. That breaks decision-20's condition that the leak scan still runs.
   - Fix: run both scans whenever raw/ exists; append locations (never text) to the reason; on a hit, say "the human decides before committing"; add a test.
3. **MINOR, experiment.sh:700-712 (sc_qs_extract) and :790-856.** The same `$` looseness for server IDs. A newline in an evidence ID splits the 0x1F records, so the run fails as "loop failed locally" instead of recording a skip. With a matching link, a GET can go to a path not built from the validated IDs (same host). Fix: `\A…\z` in SC_QS_*_RE; add a test.
4. **MINOR, experiment.sh:690 (sc_qs_line).** Non-JSON bodies are cut at 4,096 code points before host scrubbing, so a host straddling the cut leaves a prefix the leak scan does not match. Fix: scrub, then cut, or re-scrub.
5. **MINOR, experiment.sh:770/:800/:859.** `%{http_code}` is 200 even when `--max-time` fires mid-body (exit 28), so truncated bodies count as HTTP 200 for the FAILED rule. Fix: count 200 only with curl exit 0, or document that derive must check curlExit.
6. **MINOR, infra/terraform/README.md.** No mention of query-set: the approval flow, the refusal list, the cost-bound paragraph, and the explain-api/evidence-api requirement.

**Nits:** evidence lines use `queryId: ""` where explain lines use null; the new test is mode 644 where its siblings are 755.

## Verified OK
- The API key goes only through stdin; TF_VAR_ingress_allowed_cidrs is never printed.
- The host policy covers keys and values, is case-insensitive, and handles a port. The success-path scans cover every raw file and the run record.
- Links are followed only when they equal the built path, and the ID grammars match core.
- Gate order is correct; manifest bounds and the cost and pause rules are correct; the loop is strictly sequential with correct pacing, deadline and cap.
- No new AWS operation. The `sc_experiment_raw_hashes` refactor is behaviour-identical.
- The clone-based HEAD-blob test is safe.

## Risks
- The CIDR rule fails closed on dotted-quad/n in evidence text.
- An all-explain-404 run is SUCCEEDED without retrieval lists; derive v13 should check explainHttp200.
- There is no `--max-filesize`.
- User-global git hooks would run in the clone test.
- The `grammar()` looseness for environment and region is pre-existing and harmless.

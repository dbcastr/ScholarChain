# Phase 15 agent report 134: infra-engineer, query-set repair of review-report-38 (work order 117 repair)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- scripts infra | sha256sum` = 306acb3b6368f0c50d22b7a5ac110f169c0dc866ae562d8456b324392c754334.
- scripts/tests/test-experiment-query-set.sh is mode 755, sha256 1bc7634bf6bff2300ffd2815a4ddc720675ff8d00e7e0a92b9e5cbf9bf17ccee.

STATUS: COMPLETE
OWNER: infra-engineer

## Fixes
1. **Newline anchors (major):**
   - `\A…\z` for questionId, questionsSha256 and the server-ID patterns; the shared `grammar()` refuses any line break;
   - the loop reads ID and text together by index and refuses a non-string or empty question;
   - server IDs are re-checked in bash before a URL is built.
   - Tests: a trailing-newline questionId is refused before any request; a newline server evidence ID is recorded as skipped and the run continues; "null" is never sent.
2. **FAILED-path leak scans (major):**
   - fail_run and record_failed run the shared and query-set scans, then scan the record;
   - hit locations go into the reason, and the message becomes "the human decides … before anything is committed" (`SC_RUN_LEAK_HITS`).
   - Tests: the library functions, and a text-identical copy of the writer functions under the real run guard.
3. **Server-ID anchors (minor):** covered by fix 1.
4. **Host scrubbed before the 4,096-code-point cut (minor):** test with a host straddling the cut.
5. **Complete 200 only with curl exit 0 (minor):** new `sc_qs_ok` for the counters, the FAILED rule and the follow-up reads. Test with 200 and exit 28.
6. **infra/terraform/README.md (minor):** documents query-set (approval flow, refusals and exit codes, cost, explain-api/evidence-api and key scopes, FAILED-path scans, no IAM change).
- **Nits:** queryId is null rather than "" in evidence lines; the test is mode 755.
- **Additions:**
  - `--max-filesize` 4 MiB on every call; the stub emulates exit 63; the omit rule stays as a backstop;
  - git hooks disabled in the clone test (`core.hooksPath=/dev/null`);
  - two test bugs found and fixed (a QS_RC name clash, and a newline test that never exercised the trailing-newline case).

## Raw-line schema changes (relayed to experiment-engineer)
- queryId is null, never "".
- A reply is complete only with httpStatus 200 **and** curlExit 0. The querySet counters count only complete replies. requestOutcomes.http200 keeps query-load's status-only meaning, so readers of requests.csv check curl_exit (column 8).
- New explain skip reason: `query HTTP 200 with curl exit <n> (incomplete reply)`.
- An oversized reply is usually bodyKind "empty" with curlExit 63.
- New FAILED reason text for no complete 200.

## Tests
- query-set 239/0
- experiment-lib 146/0, cli-ops 102/0 (14 operations; iam.tf and the fixture unchanged)
- smoke-test 287/0, script-docs 100/0, metrics-lib 28/0, evidence-lib 104/0
- 9 mutants caught
- bash -n and shellcheck clean

## Risks
- The CIDR rule fails closed on dotted-quad/n text.
- An all-explain-404 run is SUCCEEDED; derive v13 should check explainHttp200.

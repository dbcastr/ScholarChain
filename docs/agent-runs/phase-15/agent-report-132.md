# Phase 15 agent report 132: infra-engineer, experiment kind `query-set` in the runner (work order 117, prompt-only)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- scripts | sha256sum` = ef5ebbb576e72279089ab42140214ef147d8791a98d8bf55064ddd7c7888ca49.
- Untracked scripts/tests/test-experiment-query-set.sh, sha256 fca17640221d52d9772ed90cdf2561d3c95911dbc85e1ad7a75db847354031a2.

STATUS: COMPLETE
OWNER: infra-engineer

## Change (scripts/** only)
- **Schema** (kind query-set):
  - questionCount 1..40; pauseBetweenQuestionsSeconds 6..120; maxEvidenceReadsPerQuery 0..250; evidenceReadsPerSecond 1..5; metricPeriodSeconds 60 or 300; questionsSha256 `^[0-9a-f]{64}$`.
  - Cost: questionCount × 0.10 ≤ costBoundUsd.
  - Added refusal: (questionCount − 1) × pause < maxDurationMinutes × 60.
- **questions.json:**
  - fixed at experiments/<id>/questions.json, at most 64 KiB;
  - exactly `{"schemaVersion":"scholarchain-question-set-v1","questions":[{"questionId","question"}]}`;
  - questionId `^[a-z0-9][a-z0-9_-]{0,63}$`, unique;
  - question 1..500 code points; control, bidirectional and line-separator characters, `://`, backquote, `$(` and backslash are refused;
  - count = questionCount; sha = questionsSha256; identical to its HEAD blob;
  - `--validate-manifest` checks offline.
- **Loop:**
  - strictly sequential with no re-ask: POST query, GET explain, evidence GETs (paced start to start, cap), then pause;
  - an API link is used only when it equals the path built from validated IDs;
  - nothing starts past maxDurationMinutes;
  - 15 s timeouts for explain and evidence;
  - refuses to start if explain-api (or evidence-api, when reads are on) is not running.
- **Raw files:** requests.csv (query-load's columns plus question_id), responses.jsonl, explain.jsonl, evidence.jsonl (with httpStatus, curlExit, timings, linkUsed, skipped and bodyKind: json, text, empty, omitted or none), a copy of questions.json, bedrock-quotas.json, cloudwatch.json and run-record.json (runIds.querySet `query-set-summary-v1`).
- **Host stripping:** `http(s)://host[:port]` is removed, so links become relative; other occurrences of the host become `<api-host>`.
- **Extra leak scan:** refuses the API key, the host, any `a.b.c.d/n` CIDR, and the TF_VAR_ingress_allowed_cidrs addresses.
- **FAILED rule:**
  - FAILED on any 401 or 403 (the loop stops), no question sent, no HTTP 200, or a local failure;
  - other 4xx, 5xx, 429 and timeouts are recorded and the loop continues.
- **Unchanged:** gates, principal handling, and decision-17. No new AWS operation (14 operations; experiment-cli-operations.txt and iam.tf have no diff). The run-record sha list was refactored, unchanged, into `sc_experiment_raw_hashes`.

## Tests
- test-experiment-query-set 194/0 (new)
- experiment-lib 146/0, cli-ops 102/0, smoke-test 287/0, script-docs 100/0, metrics-lib 28/0, evidence-lib 104/0
- 11 mutants caught
- bash -n and shellcheck clean

## Risks
- The CIDR rule could flag a dotted-quad/n inside evidence text and make a good run FAILED. The raw files would be kept.
- The HEAD-blob test uses `git clone --shared --no-checkout` in a temp directory.
- infra/terraform/README.md does not mention query-set yet.

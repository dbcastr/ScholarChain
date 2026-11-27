# ScholarChain operational and reproducibility scripts

Owner: infra-engineer. These scripts are the only reproducibility interface of the project: the
README reproduction steps and the final demonstration call them, and there is no CI workflow
(human decision, 2026-11-11). Terraform details, the deployment and pipeline approval flows, and
the cost estimates are in `infra/terraform/README.md`.

Every script uses bash strict mode (`set -euo pipefail`, IFS of newline and tab), prints greppable
step markers (`==> [<script>] STEP ...`) and one final `==> [<script>] RESULT PASS|FAIL ...`
line, exits with the codes of `scripts/lib/common.sh`, puts a timeout on every cloud call, retries
only idempotent reads, prompts for nothing, and never prints a secret, credential or profile value.
Each script's header comment is its full reference (`scripts/<name>.sh --help` prints it).

## Scripts, operators and command lines

| Script | Operator | Cloud | Command line |
|---|---|---|---|
| `check.sh` | anyone | none | `./scripts/check.sh` |
| `package.sh` | anyone | none (local Docker) | `./scripts/package.sh` |
| `plan.sh` | infra-engineer, human | reads only (plan) | `scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders [--all-toggles]` (review); `scripts/plan.sh --env course` (deploy path, S3 backend) |
| `deploy.sh` | deploy-engineer | writes (apply, push) | `scripts/deploy.sh --env course --plan-dir <plan dir> --approval-record docs/agent-runs/phase-NN/plan-approval.md` |
| `smoke-test.sh` | deploy.sh, rollback.sh, operators | reads + API calls | `scripts/smoke-test.sh --env course --expect-sha <sha> --outputs-file reports/deployments/<D>/outputs.json [--evidence-dir DIR] [--scan-poll-seconds N] [--scan-wait-seconds N]` |
| `rollback.sh` | deploy-engineer (own failed deployment), incident-responder | writes (state machine) | `scripts/rollback.sh --env course --state-file reports/deployments/<D>/pre-deploy-state.json --reason "<text>" --approval-record <file>` (or `--dry-run`) |
| `run-bounded-pipeline.sh` | deploy-engineer (cloud); module and test agents (`--local`) | writes (cloud mode) | `scripts/run-bounded-pipeline.sh --local` (default configuration: the samples input `infra/config/inputs/scholarchain-config-course-samples.yaml`, whatever input is deployed); `scripts/run-bounded-pipeline.sh --env course --approval-record <file> --outputs-file reports/deployments/<D>/outputs.json` (waits at most `--max-wait-minutes`, default 770, above the course state machine timeout of 750 minutes, work order 54); `scripts/run-bounded-pipeline.sh --env course --neptune-load-only --approval-record <file> --outputs-file reports/deployments/<D>/outputs.json [--dry-run]` (Phase 15 work order 66: reruns only the neptune-load of the graph run that holds the Neptune lock, through the state machine; no EMR, no jars; default wait from the outputs, 88 minutes in course) |
| `run-experiment.sh` | experiment-engineer | reads + API calls | `scripts/run-experiment.sh --validate-manifest experiments/<id>/manifest.json`; `scripts/run-experiment.sh --manifest experiments/<id>/manifest.json --approval-record <file> --outputs-file <file> [--pipeline-run-manifest <file>] [--dry-run]` |
| `archive-evidence.sh` | deploy-engineer, experiment-engineer | none, or GetMetricData reads | `scripts/archive-evidence.sh --kind deployment --id <id> --plan-dir <dir>... --check-dir <dir>` (see its header for every source) |
| `cleanup.sh` | human architect (`--execute`); deploy-engineer (`--dry-run` inventory only) | reads (dry run); writes (execute) | `scripts/cleanup.sh --env course --dry-run`; `scripts/cleanup.sh --env course --execute --confirm course/<account> [--var-file FILE]...` |

The PreToolUse guard binds the gated scripts (deploy, rollback, cleanup, cloud
run-bounded-pipeline, run-experiment, archive-evidence) to their operators
(`docs/agents.md` section 7, D4).

## Environment variables (names only)

| Name | Used by | Purpose |
|---|---|---|
| `SCHOLARCHAIN_AWS_READONLY_PROFILE` | `plan.sh --readonly-profile` | AWS profile of the read-only principal for review plans (value never printed) |
| `AWS_PROFILE` | deploy, rollback, cloud pipeline, run-experiment, archive-evidence (metrics), cleanup, smoke-test | the operator's principal (deployment or pipeline-operator role for writes; for `run-experiment.sh` a profile that assumes the read-only experiment-operator role, Terraform output `experiment_operator_role_arn`, with MFA) |
| `TF_VAR_budget_notification_email` | `plan.sh`, `deploy.sh`, `cleanup.sh --execute` | budget alert address (sensitive; redacted in plans) |
| `TF_VAR_ingress_allowed_cidrs` | `run-experiment.sh` query-set (optional: when set, its addresses are refused in the raw files), `plan.sh` (required when `enable_ingress` is true in the variable files), `deploy.sh` (required, and equal to the plan's value, when the approved plan has client CIDRs), `cleanup.sh --execute` (required, and equal to the CIDRs of the ALB client rule in the state, while the state holds that rule; exit 11 otherwise) | the allowed client CIDRs of the ALB, an HCL list such as `'["<address>/32"]'` (Phase 14 repairs 27 and 28). Personal data: never in a committed file (`plan.sh` refuses a variable file that assigns `ingress_allowed_cidrs`), never printed. Terraform marks the variable sensitive, but the rule's instance address still carries the value, so the scripts filter Terraform's output before printing or writing `plan.log`, `plan.txt`, `apply.log` and the cleanup logs and inventory (`scripts/lib/ingress.sh` `sc_redact_ingress`): the exact values on every line, and every IPv4 literal on `alb_https` lines, on `# (because key [...])` reason lines, inside `alb_https` plan blocks and in diagnostics about `alb_https`, whatever the environment holds (so an old or deployed value is hidden there too). A value that is not in the environment and appears in any other place is not recognised by the filter. The leak scan (`sc_ingress_leak_scan`) looks for the exact values and for IPv4 literals in a wider `alb_https` scope written independently of the filter: on a trace `plan.sh` fails (exit 31), and `deploy.sh` and `cleanup.sh` replace every IPv4 literal of the evidence file. An old value outside every `alb_https` context is found by neither. The terminal copy is filtered only. Export it only in the session that plans and deploys (see `infra/terraform/README.md`). `plan.sh --review-placeholders` supplies the documentation range TEST-NET-1 when it is unset (flagged `placeholder_ingress_cidrs`; `deploy.sh` refuses that plan) |
| `TF_PLUGIN_CACHE_DIR` | `plan.sh`, `check.sh` (optional) | provider cache |
| `SCHOLARCHAIN_SMOKE_API_KEY` | `smoke-test.sh` (and `deploy.sh` when services and ingress are on) | bearer API key of the smoke-test principal; sent to curl on stdin |
| `SCHOLARCHAIN_API_BASE_URL` | `smoke-test.sh` and `deploy.sh` (optional), `run-experiment.sh` (query-load and query-set, required) | `https://<host>` that the ALB certificate names. Optional for `deploy.sh` and `smoke-test.sh`, which default to the Terraform output `api_base_url` (`https://<api_domain_name>`); `deploy.sh` refuses a value that differs from the plan's `api_base_url` |
| `SCHOLARCHAIN_EXPERIMENT_API_KEY` | `run-experiment.sh` (query-load and query-set) | bearer API key of the experiment principal; sent to curl on stdin. For query-set it needs `query:write`, `explain:read` and `evidence:read` (the smoke-test key's scopes), and the value is also refused in the raw files |
| `SC_AWS_TIMEOUT`, `SC_TF_TIMEOUT` | all (optional) | per-call AWS CLI timeout (default 120 s) and Terraform timeout (default 3600 s) |

## Human approval points

1. **Terraform plan** (`plan.sh`): the human reviews the printed summary (target account and
   Region, add/change/destroy/replace counts, stateful-resource actions, IAM changes, high-cost
   creations, high-cost capacity increases) and signs the plan checksum in `docs/agent-runs/phase-NN/plan-approval.md`
   (committed alone). `deploy.sh` refuses without it.
2. **Deployment** (`deploy.sh`): clean tree, S3-backend plan from a clean tree, checksum, record,
   account and Region gates. Gate 6 (Phase 15 work order 66): a plan that deletes or replaces a
   stateful resource (the summary's "stateful deletions or replacements") is data destruction and
   is refused unless the record carries `stateful_deletions_approved: <that count>` and standard
   input is an interactive terminal (`infra/terraform/README.md` "Replacing the graph: human
   procedure"). The terminal check refuses ordinary non-interactive callers only; a
   pty-allocating wrapper would satisfy it. The controls are the human-written exact count and
   the permission prompt, and by procedure the human runs that apply in their own terminal. Cost bound in the record. The first apply of a plan with
   `api_domain_name` set also waits (at most 30 minutes, inside the 3600 s Terraform timeout) for
   ACM to issue the API certificate; the domain and its hosted zone are human prerequisites
   (`infra/terraform/README.md` "Domain and hosted zone").
3. **Pipeline run**: one committed record per run (`run_id`, expiry, outputs checksum, Neptune
   opt-in); `infra/terraform/README.md`.
3a. **Neptune load-only run** (`--neptune-load-only`, Phase 15 work order 66): one committed
   record per run with `neptune_load_only_approved: true`, the `graph_run_id` that holds the
   Neptune lock, the committed `graph_run_manifest` of the pipeline run that produced it and its
   `graph_run_manifest_sha256`, plus the usual environment, Region, account, `git_sha`,
   `outputs_sha256`, `run_id`, `expires_utc`, `cost_bound_usd` and `approved_by` (exact format in
   the script header and `infra/terraform/README.md` "Neptune load-only diagnostics run"). The
   script refuses unless the lock is held by exactly that graph run. It ends with exit 0 and
   RESULT PASS when the state machine records outcome `LOAD_FAILED_ERRORS_REQUESTED` (neptune-load
   exit 6: a recorded load failed and the loader requested its stored errors; the expected
   diagnostics outcome) or `LOAD_COMPLETED`. The run manifest names the neptune-load log stream;
   check it for the loader details or a "loader details of <id> unavailable" line (exit 6 does not
   prove the details were logged).
4. **Experiment run** (`run-experiment.sh`): one committed record per run binding the manifest's
   sha256, the commit, the account, the Region, the cost bound, `approved_by` and an expiry
   (`infra/terraform/README.md` "Human approval flow for an experiment run"). For kind
   `failure-recovery` the record may also carry the optional key `failure_trigger`: 1-64
   characters of `[A-Za-z0-9._-]` naming the approved safe failure the human triggers during the
   window (recorded as `runIds.failureTrigger`, never executed; refused for other kinds). For kind
   `query-set` the record binds the question set too: the manifest's `questionsSha256` is the
   sha256 of the committed `experiments/<id>/questions.json`, and the record binds the manifest's
   sha256 (see "Experiment kind query-set" below).
5. **Rollback** of an accepted release: a committed record bound to the state file's checksum.
5a. **Voyage API key** (Phase 15 decision-14): before any apply with `embedding_provider =
   "voyage"`, the human writes the key into the Terraform-created secret (ARN in the `embedding`
   output) with the human's own credentials; ECS cannot start query-api, query-worker or
   embed-work while it has no value. No script reads, writes or prints it. Order and procedure:
   `infra/terraform/README.md` "Embedding provider".
6. **Cleanup** `--execute`: the human runs it in an interactive terminal with
   `--confirm <env>/<account>`, from a clean tree (evidence committed). The inventory's T6 section
   lists the API certificate and the records Terraform created in the hosted zone; the destroy
   removes them and never touches the human-owned hosted zone or domain registration. The T7
   section (Phase 14 repair 15) lists the VPC endpoints in the stack VPC. It marks each
   `NOT-TERRAFORM` endpoint that the destroy leaves behind, such as EMR's `emr-service-vpce`
   (`EMR-CREATED`), which can make the destroy fail with DependencyViolation. Cleanup removes no
   endpoint. Whether `--execute` should remove these endpoints is a pending human decision
   (`infra/terraform/README.md` "Cleanup policy").

## Generated evidence

| Path | Written by | Tracked |
|---|---|---|
| `target/check/<stamp>-<sha12>/{check.log,summary.json}` | `check.sh` | no (Git-ignored) |
| `target/package/<stamp>-<sha12>/{package-manifest.json,SHA256SUMS,build.log}` | `package.sh` | no |
| `infra/terraform/.terraform/plans/<env>/<stamp>-<variant>/{plan.tfplan,plan.log,plan.txt,plan.sha256,summary.json,metadata.json}` | `plan.sh` | no (`plan.tfplan` holds input values: never commit or share) |
| `reports/deployments/<stamp>-<sha12>/{deployment.json,pre-deploy-state.json,outputs.json,deployed-images.json,smoke-test.json,apply.log}` | `deploy.sh`, `smoke-test.sh` | committed by the human |
| `reports/deployments/pipeline-runs/<stamp>-<sha12>-<run_id>/run-manifest.json` | cloud `run-bounded-pipeline.sh` (`bounded-pipeline-run-v5`; with `--neptune-load-only`, `neptune-load-only-run-v1`) | committed before the next run |
| `target/bounded-pipeline/<stamp>/run-manifest.json` | `run-bounded-pipeline.sh --local` | no |
| `experiments/<id>/raw/<run_id>/` | `run-experiment.sh` | committed before the next run (immutable) |
| `reports/deployments/<id>/evidence/`, `experiments/<id>/evidence/<archive>/` | `archive-evidence.sh` | committed by the operator's phase |
| `reports/deployments/cleanup/<stamp>/` | `cleanup.sh` | committed by the human |

## Experiment kind query-set (Phase 15 work order 117)

This kind evaluates fused retrieval on a labelled question set (Phase 15 decisions 19 and 20).
`run-experiment.sh` asks the committed questions through the deployed API one at a time and keeps
the answers, explain records and evidence. The contract is in the header of the query-set section
of `scripts/lib/experiment.sh`. Its self-test is `scripts/tests/test-experiment-query-set.sh`.

**Manifest parameters** (`kind: "query-set"`; every other top-level key as for the other kinds):

| Parameter | Range | Meaning |
|---|---|---|
| `questionCount` | integer 1..40 | number of questions in the question set |
| `pauseBetweenQuestionsSeconds` | integer 6..120 | pause after one question's reads, before the next question |
| `maxEvidenceReadsPerQuery` | integer 0..250 | evidence reads per answer: the first IDs of `answer.evidenceIds`, in order |
| `evidenceReadsPerSecond` | integer 1..5 | evidence read rate, start to start |
| `metricPeriodSeconds` | 60 or 300 | CloudWatch period, as for the other kinds |
| `questionsSha256` | string `\A[0-9a-f]{64}\z`: 64 lowercase hex, no line break | sha256 of `experiments/<id>/questions.json` (the only string parameter) |

The manifest is refused (exit 25) in any of these cases:
- `questionCount` x USD 0.10 (`SC_EXPERIMENT_USD_PER_QUESTION`) exceeds `costBoundUsd`. For
  example, 30 questions need a bound of at least USD 3.00.
- The pauses alone, (`questionCount` - 1) x `pauseBetweenQuestionsSeconds`, do not fit in
  `maxDurationMinutes`.

Kind `retrieval-modes` stays refused.

**Question set.** The path is fixed: `experiments/<id>/questions.json`, at most 65536 bytes. The
file must have exactly this shape, with no other key at either level:

```json
{
  "schemaVersion": "scholarchain-question-set-v1",
  "questions": [
    {"questionId": "q01-ranking-top5", "question": "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?"}
  ]
}
```

- `questionId` is 1-64 characters of `[a-z0-9_-]`, starts with `[a-z0-9]`, and is unique.
- `question` is 1-500 Unicode code points and must not be only spaces. It must not contain:
  - a control character (U+0000-U+001F, U+007F-U+009F);
  - U+2028 or U+2029;
  - a bidirectional control (U+202A-U+202E, U+2066-U+2069);
  - `://`, a backquote, `$(` or a backslash.
- The number of entries equals `questionCount`. The questions are asked in file order.
- The run gate requires the file to be committed and byte-identical to its HEAD blob (exit 21),
  and its sha256 to equal `questionsSha256` (exit 25).
- `--validate-manifest` checks the shape, sha256 and count offline. It does not check whether the
  file is committed.

Labels, plans and ground truth belong to experiment-engineer's own files, not to this one.

**Run loop.** The questions are asked strictly one at a time, and no question is ever re-asked
automatically. For each question:
1. `POST /v1/query` (`SYNC`, `constraints.timeoutMs` = `servicesRuntime.query.defaultTimeoutMs`,
   curl `--max-time` = `maxTimeoutMs`/1000 + 15). The request uses query-load's headers, and the
   key goes to curl on stdin. The body is built with `jq --arg`.
2. Right after it, `GET /v1/explain/{queryId}`, sent only after an HTTP 200 with a well-formed
   `queryId`.
3. `GET /v1/evidence/{id}?bundleId={answer.evidenceBundleId}` for at most
   `maxEvidenceReadsPerQuery` IDs, at most `evidenceReadsPerSecond` per second.
4. The pause.

Explain and evidence reads use curl `--max-time` 15 s. Every request also uses curl
`--max-filesize` 4 MiB (exit 63). curl applies it when the reply announces its size. The 4 MiB
`omitted` rule below stays as the backstop.

A reply counts as complete only with HTTP 200 **and** curl exit 0. curl reports the status of the
headers even when `--max-time` or `--max-filesize` ends the transfer mid-body (exit 28 or 63).
Only a complete reply:
- counts in the `*Http200` counters of `runIds.querySet`;
- counts for the FAILED rule;
- is followed by the explain and evidence reads.

The raw lines keep `httpStatus` and `curlExit` as received. `runIds.requestOutcomes.http200` keeps
query-load's meaning (status only), so readers of `requests.csv` must check `curl_exit` too.

Links and IDs from the response are untrusted:
- The API's own link (`links.explain`, `links.evidence[]`) is used only when, after host
  relativization, it is exactly the path built from the IDs.
- Any other link is never followed. The path is built from the IDs instead, and `linkUsed` is
  recorded as false.
- IDs are checked against the core grammars before they go into a URL (`qry-...`, `ev-<64 hex>`,
  `bundle-<64 hex>`). jq anchors these patterns with `\A...\z`, because jq's `$` would also match
  before a final newline. The IDs are checked again in bash before any path is built. A malformed ID,
  including one with a line break, is recorded as skipped. It never fails the run and never
  reaches a URL.
- The loop reads each `questionId` and its `question` together, by index, and checks both again.

The deadline: no question starts once `maxDurationMinutes` is reached, or would be reached by the
pause. No evidence read starts past the deadline either. The questions not asked are recorded in
`runIds.querySet` (`questionsNotSent`, `notSentQuestionIds`, `deadlineReached`).

**Raw files** (`experiments/<id>/raw/<run_id>/`; the sha256 of each is in `run-record.json`
`metricLocations.rawFiles`):

| File | Content |
|---|---|
| `run-record.json` | as for every kind; `runIds.questionsFile`, `runIds.questionsSha256`, `runIds.querySet` (summary `query-set-summary-v1`), `runIds.requestsSent`, `runIds.requestOutcomes` |
| `questions.json` | copy of the committed question set (its sha256 is checked against `questionsSha256`) |
| `requests.csv` | query-load's eleven columns plus `question_id`, one line per `POST /v1/query`; `level` and `client` are 1, `seq` is the question's ordinal |
| `responses.jsonl` | `{questionId, httpStatus, bodyKind, body}` per query |
| `explain.jsonl` | `{questionId, queryId, httpStatus, curlExit, startEpochMs, endEpochMs, latencyMs, linkUsed, skipped, bodyKind, body}` per question asked |
| `evidence.jsonl` | `{questionId, queryId, bundleId, ordinal, evidenceId, httpStatus, curlExit, startEpochMs, endEpochMs, latencyMs, linkUsed, skipped, bodyKind, body}` per evidence ID within the cap (`ordinal` is the 1-based position in `answer.evidenceIds`) |
| `bedrock-quotas.json`, `cloudwatch.json` | as for query-load (the services set) |

Field values:
- `httpStatus` is null when curl got no reply (see `curlExit`) or when the call was skipped
  (`skipped` names the reason).
- `queryId` is null in explain and evidence lines when the query response had no well-formed
  `queryId`. It is never an empty string.
- A query whose reply was HTTP 200 but incomplete is skipped with the reason
  `query HTTP 200 with curl exit <n> (incomplete reply)`.
- `bodyKind` is one of:
  - `json`: the parsed reply;
  - `text`: a non-JSON reply, cut to 4096 code points after the host rewrite;
  - `empty`: a reply with no body;
  - `omitted`: a reply above 4 MiB, with its size in `bodyBytes`;
  - `none`: no request was made.

**Response bodies and the host** (human decision-20 keeps the bodies). Under policy
`api-host-relativized-v1`, the runner rewrites every string and object key of a body
case-insensitively, before anything is written:
- each `http(s)://<API host>[:port]` prefix is removed, so an absolute link becomes the relative
  path that the API also serves;
- each other occurrence of the API host becomes `<api-host>`.

`runIds.querySet.bodiesWithApiHost` counts the bodies that were rewritten. After the shared secret
scan, a second scan over the raw files and over `run-record.json` refuses:
- the experiment API key;
- the API host;
- any IPv4 CIDR (`a.b.c.d/n`);
- the addresses of `TF_VAR_ingress_allowed_cidrs`, when it is set. They are found by
  `sc_ingress_address_locations` in `scripts/lib/ingress.sh`, which `run-experiment.sh` sources.
  That library stays the only reader of the variable (`test-ingress-cidrs.sh`). Without it, the
  scan fails closed with the location `ingress-address-scan:unavailable`.

A match records status FAILED, with `file:line` locations and never the text, and exits 72.

The same scans also run before every FAILED record (review-report-38). This covers `fail_run` and
the run guard's writer after an unplanned exit or a signal. Any hit's locations are appended to the
reason, and the final message then says the human decides before anything is committed, instead
of "commit them".

**FAILED rule.** A run is FAILED (exit 72, with a FAILED `run-record.json`; failed runs are never
discarded) in any of these cases:
- an HTTP 401 or 403 from any call. The loop stops at once, because the key is not accepted or
  lacks a scope.
- no question was sent.
- no question got a complete HTTP 200 (curl exit 0).
- a local failure of the loop.

Other HTTP failures (4xx, 429, 5xx, curl timeouts) are recorded per call, and the loop goes on.

**AWS.** query-set adds no AWS operation. It uses HTTPS to the API plus query-load's
`service-quotas get-service-quota` and `cloudwatch get-metric-data`, so
`scripts/tests/fixtures/experiment-cli-operations.txt` and the experiment-operator policy are
unchanged. Gates and exit codes are those of the other kinds:
- 21: the question set is not committed or differs from HEAD;
- 25: the question set or manifest is refused, or the deployment runs no `explain-api` (or no
  `evidence-api` when `maxEvidenceReadsPerQuery` > 0);
- 11: the key or base URL is missing;
- 72: the run failed.

## Image scan check R2:scan (Phase 14 repair 08)

`smoke-test.sh` checks the scan of the image that ECS runs, not of whatever object the tag
names. Deploy 2 failed this check with "CRITICAL findings: unknown". The tag named an OCI image
index (a BuildKit build with a provenance attestation), and ECR basic scanning had scanned the
index's image manifest, not the index. The old check queried the tag and mapped the resulting
`ScanNotFoundException` to `unknown`.

- **Which image.** When the tag is an image manifest, the check uses that digest. When the tag
  is an OCI image index or a Docker manifest list, it reads the index with `batch-get-image`
  (index media types only) and picks the single linux/amd64 image manifest. That is the task
  definitions' runtime platform. Attestation manifests are ignored. Zero or several matches fail,
  and so do a failed `batch-get-image` call and a non-empty `failures[]` in its answer.
- **Bounded wait.** The check calls `describe-image-scan-findings` for that digest every
  `--scan-poll-seconds` (default 10, range 1 to 60) for at most `--scan-wait-seconds` (default
  300, range 0 to 1800), so it makes at most 1 + wait/poll calls. `IN_PROGRESS`, `PENDING`,
  `ScanNotFoundException` and a failed call are polled again. `FAILED`, `UNSUPPORTED_IMAGE` and
  any other status fail at once.
- **Verdict.** The check passes only on `COMPLETE` with no CRITICAL finding. A timeout, no scan
  after the wait, or a call that still fails at the end fails with a message that names the
  digest and the wait.
- **Evidence.** `smoke-test.json` (schema `smoke-test-v3`, now `smoke-test-v4`; see "Abstention
  diagnostics" below) gains an `imageScan` object: the tag,
  its digest and media type, the scanned digest, how it was resolved, the platform, the status,
  the severity counts, the CRITICAL count, the completion time, the polls and the bounds used.
- **ECR calls.** Only read-only calls: `describe-images`, `batch-get-image` and
  `describe-image-scan-findings`. A self-test checks this list.
- **Poll options.** `deploy.sh` passes no poll option, so a deployment always uses the defaults.
  The options cannot make a check pass. A shorter wait can only fail sooner.

Why Terraform adds no registry scanning rule (the registry's effective setting for the repository
is already scan on push), and that rule's account-wide blast radius: `infra/terraform/README.md`
"ECR image scanning".

## Abstention diagnostics in the smoke test (Phase 14 repair 31)

Deploy 2's smoke test failed Q1 with only "abstained true" in `smoke-test.json`, so the cause
(answer synthesis truncated at `maxOutputTokens`) had to be inferred from Bedrock metrics.

- **Record.** When Q1 or the I1 replay returns an abstained answer, `http.abstentions` (schema
  `smoke-test-v4`) gets one entry for that check: the queryId, the claim count, the reason codes
  of the summary's `failed closed (CODE): CODE[: stop_reason]` texts, and, for Q1 when X1 read a
  200 explain record of the same queryId, its stage issues as `{stage, code}` and its model
  attempts as `{attempt, outcome, outputTokens}`, plus the configured
  `ragRuntime.maxOutputTokens`. The Q1 detail and a log line also name the codes.
- **What is never recorded.** Only values that match fixed grammars are kept (codes
  `^[A-Z][A-Z0-9_]{0,63}$`, stage names, stop reasons from a fixed list, integers). The summary,
  claim and issue message texts, evidence content, model IDs, the API key, the Authorization
  header and IPv4 literals are never recorded.
- **Pass and fail are unchanged.** An abstained answer still fails Q1.
- **Warm-up (repair 30).** No extra wait was needed. `deploy.sh` starts the smoke test only after
  `aws ecs wait services-stable`, which with a load balancer completes only after the new tasks
  pass the target group's health check. The ECS grace period of 90 s covers the warm-up of at
  most 20 s (header of `smoke-test.sh`). Since Phase 15 repair 01, `deploy.sh` first waits (at
  most 30 x 10 s, an idempotent describe) until ECS reports a desired count above 0 for every
  service configured above 0: an autoscaled service gets its count from Application Auto Scaling
  after the apply, and `services-stable` on a desired count of 0 would succeed at once.

## Query time limits (Phase 14 repair 36)

Deploys 3 and 4 abstained because the first synthesis reply was invalid and the retry was skipped:
rag starts a retry only while the time left before `operations.synchronousDeadlineMs` is at least
the last attempt's latency. Deploy 4 spent about 1761 ms before synthesis and 7153 ms on the first
attempt, leaving 6086 ms of the 15000 ms deadline; one retry needs at least 16067 ms.

| Value (course file) | Before | Now | Constraint it meets |
|---|---|---|---|
| `operations.synchronousDeadlineMs` | 15000 | 21000 | >= 16067 (one retry); about 20.3 s with 9 s attempts, verification and audit |
| `servicesRuntime.query.minTimeoutMs` | 16000 | 23000 | > the deadline, so every accepted client limit lets the workflow reach its own deadline |
| `servicesRuntime.query.defaultTimeoutMs` | 20000 | 25000 | > the deadline (core); the smoke test's and `run-experiment.sh`'s `constraints.timeoutMs` |
| `servicesRuntime.query.maxTimeoutMs` | 45000 | 45000 | `maxTimeoutMs - 2 * query.timeoutMs` (39000) > the deadline; < `maxRequestSeconds` and `drainSeconds` * 1000 |
| smoke query curl `--max-time` | 60 s | 60 s | `maxTimeoutMs / 1000 + 15`; above the 25 s client limit, below the ALB idle timeout |
| ALB `idle_timeout` (`infra/terraform/ingress.tf`) | 130 s | 130 s | > `maxTimeoutMs` and the smoke curl limit |
| Bedrock per attempt (`storageRuntime.http.apiCallAttemptTimeoutMs`) | 20000 | 20000 | unchanged; `<= apiCallTimeoutMs` (60000) |

`smoke-test.sh` and `run-experiment.sh` read these values from the configuration; neither holds a
literal. A client that sends `constraints.timeoutMs` below 23000 now gets 400 INVALID_REQUEST
(outside `minTimeoutMs..maxTimeoutMs`). `test-config-rag-runtime.sh` checks every relation in the table.

## Read API time limits (Phase 15 work order 24)

Deploy 3 failed smoke check X1 with `504 TIMEOUT` at 2678 ms (INC-20261124-deploy3-explain-504,
`docs/incidents/2026-11-24-deploy3-explain-504.md`). One explain request runs 4 sequential
DynamoDB calls plus hash verification and decode/encode under a single store limit on 0.25 vCPU.
Every recorded explain request took 1558-2765 ms, and 2 of 7 exceeded the old 2500 ms. DynamoDB
took at most 46 ms per call, so a longer limit adds no load on the store.

| Value (course file and its three inputs) | Before | Now | Constraint it meets |
|---|---|---|---|
| `servicesRuntime.explain.timeoutMs` | 2500 | 6000 | >= 2 x 2765 ms (5530); + 5 s transport margin <= the X1 curl `--max-time` (15 s) |
| `servicesRuntime.evidence.timeoutMs` | 2500 | 2500 | >= 2 x 954 ms (1908, cold E1 of deploy 2); + 5 s <= the E1 curl `--max-time` (15 s) |
| `servicesRuntime.http.drainSeconds` | 60 s | 60 s | > both limits, so a draining task finishes the request |
| `servicesRuntime.http.maxRequestSeconds` | 120 s | 120 s | > both limits |
| ALB `idle_timeout` (`infra/terraform/ingress.tf`) | 130 s | 130 s | > both limits |

No service calls explain or evidence over HTTP: query-api and jobs-api only return the explain
link. The smoke test's X1 and E1 limits stay literal 15 s. The test reads them from
`smoke-test.sh`, so a shorter curl limit fails it. Neither a smoke-test retry nor a warm-up request
was added: either would hide a first-request 504 that users would also see.
`test-config-read-timeouts.sh` checks every relation in the table. The configuration's sha256
changes, so the next plan replaces the configuration object, whose key carries the sha256.

## Known limitation: readiness through the ALB is inferred (accepted)

Human decision 2026-11-11 (Phase 13 repair 01): the ALB routes only `/v1/...` paths, so the
services' `/readyz` is not reachable from outside, and the target-group health check stays on
`/healthz`. `smoke-test.sh` therefore reports **health** as the ALB target health of each API
target group (H3; the ALB's own `/healthz` probes) and **readiness** as the requests the four
APIs actually served through the ALB (H4: query-api Q1, jobs-api H2, evidence-api E1, explain-api
X1). No readiness route is exposed for the smoke test. What this does not catch: a task that is
live but not ready passes H3 and fails only when one of those requests fails; graph-api serves no
smoke request, so its readiness is not checked (H3 only); and a dependency used only by other
requests can be broken without failing the smoke test. A routed readiness path or a `/readyz`
target-group health check would be a reviewed network-exposure change.

## Rollback behavior

- `deploy.sh` records the live task definition of every service before it applies
  (`pre-deploy-state.json`; an unreadable state stops the deployment). If the services do not
  settle or the smoke test fails, it writes `VERIFICATION_FAILED` and calls
  `rollback.sh --from-deploy`, which rolls each changed service back to its recorded revision
  through the service-rollback state machine (desired counts unchanged) and re-verifies the
  previous image tag. A first deployment has no previous revision; it ends
  `VERIFICATION_FAILED_NO_ROLLBACK_TARGET` (exit 50) for a human decision.
- Before any AWS call (also with `--dry-run`), `rollback.sh` refuses with exit 62 a target task
  definition that is not a revision of its own service's family `<prefix>-<service>` (for
  example query-worker to a query-api revision), a target in another account or Region, and a
  record whose cluster (`<prefix>-cluster`) and state machine (`<prefix>-service-rollback`) do not
  name the same prefix (`scripts/lib/rollback-target.sh`, Phase 14 repair 33). The
  service-rollback role enforces the same binding (one UpdateService statement per service).
- Terraform state still names the newer revisions after a rollback: the follow-up is a reviewed
  plan of the previous or a fixed commit.
- A rollback of an accepted release needs a committed human record (incident-responder).
- The pipeline, experiments and archives change no deployed service; a failed run is recorded
  (status FAILED), never deleted.

## Self-tests (no AWS call; offline except the pinned Terraform provider)

`scripts/tests/run-script-tests.sh` (gate G9 of `check.sh`) runs `scripts/tests/test-*.sh`. No
test makes an AWS call, and every test is offline except `test-terraform-tags.sh`,
`test-terraform-state-machine-kms.sh`, `test-terraform-emr-release.sh`,
`test-terraform-emr-network.sh`, `test-terraform-ingress.sh`, `test-terraform-scaling.sh`,
`test-terraform-service-rollback-passrole.sh`, `test-terraform-course-inputs.sh`, `test-terraform-dashboard.sh`,
`test-terraform-embedding-provider.sh` and `test-terraform-neptune-load-only.sh` (shared helpers in
`scripts/tests/lib/terraform-copy.sh` and, for policy-document mutations,
`scripts/tests/lib/tf-mutate.sh`):
they need the pinned Terraform provider, and when neither `TF_PLUGIN_CACHE_DIR` nor an
`infra/terraform/.terraform/plugin-cache` that already holds it (checked against the lock file's
`h1:` hash) provides it, `terraform init` downloads it from the Terraform registry into a private
temporary cache. G9 never writes the repository cache. The
harness (`scripts/tests/lib/harness.sh`) puts stub `aws` and `curl` (`scripts/tests/stubs/`)
first on PATH, removes AWS credentials and the git repository-selection variables (`GIT_DIR`,
`GIT_WORK_TREE`, `GIT_INDEX_FILE`, ...), and refuses to run if a real `aws` or `curl` would
resolve. The tests cover:

- `smoke-test.sh` (`test-smoke-test.sh`): the pass path; a claim citing evidence outside the
  bundle; an evidence fetch failure; a duplicate created on replay, without the replay header,
  with the header but a new queryId, and with the header but another answer hash; a key reuse
  with another body that is accepted or gets the wrong error code; an executed plan beyond the
  configured bounds or without a plan; a wrong status on the error path; a missing API key;
  services off; an unhealthy target; the key never printed; every HTTP call with a timeout; the
  base URL taken from the outputs' `api_base_url` when `SCHOLARCHAIN_API_BASE_URL` is unset (never
  the ALB's DNS name), running APIs with no known base URL failing check `HTTP` instead of
  skipping, and the query naming "top 5" and a window of the configuration's `graph.windows`.
  Phase 15 work order 43: S3 checks every index of both embedding index sets (output
  `vector_index_sets`, so the inactive set, the target of a provider switch, is checked too) and
  falls back to `vector_indexes` for outputs of a stack from before the switch existed.
  `R2:scan` (Phase 14 repair 08; stub scenarios `STUB_ECR` in `scripts/tests/stubs/aws`) is
  covered by: a plain manifest tag; an OCI index and a Docker manifest list resolved to their
  linux/amd64 image, with attestations ignored even when one claims linux/amd64; an index with
  zero or two such images; a tag that is another artifact; CRITICAL > 0 on a manifest and on an
  index's image; IN_PROGRESS then COMPLETE; a timeout; `ScanNotFoundException` until the end, and
  then COMPLETE; FAILED and UNSUPPORTED_IMAGE without waiting; a failing call; the poll-bound
  validation; the `imageScan` record; and the read-only ECR call list. Phase 14 repair 10 adds:
  an explicit `"CRITICAL": 0` (passes); PENDING then COMPLETE (polled again, then passes);
  `--scan-wait-seconds 0` (exactly one findings call; COMPLETE passes, IN_PROGRESS fails); a
  failing `batch-get-image` and a non-empty `failures[]` (both fail and name the cause); a
  `describe-images` answer without a digest (fails); and a check that `SCAN_OS`/`SCAN_ARCH` in
  `smoke-test.sh` match every `operating_system_family` and `cpu_architecture` value in
  `infra/terraform/*.tf` (read only), so a switch to ARM64 fails the self-test. The wait cases use
  `--scan-poll-seconds 1` with a wait of 1 to 5 s; the `--scan-wait-seconds 0` cases keep the
  default poll interval and never sleep. Phase 14 repair 31 adds: an abstained answer whose
  synthesis was truncated at `max_tokens` (Q1 still fails; `http.abstentions` holds the queryId,
  the claim count, the summary and explain reason codes and the model attempt numbers, with
  malformed codes dropped and no summary text, issue message, model ID, question text, IPv4
  literal or key recorded), and the same answer when the explain record cannot be read.
- `infra/config/scholarchain-config-course.yaml` (`test-config-rag-runtime.sh`, Phase 14 repair
  31): `ragRuntime.maxClaims` is within core's range and at most the answer-synthesis claim budget
  `(maxOutputTokens - OutputEnvelopeTokens) / ClaimTokenBound`, with the range and constants read
  from the Scala sources; scratch copies with 12, 0 and 51 must fail. Phase 14 repair 36 adds the
  query time limits (see "Query time limits" above): the pinned values, core's relations, the
  one-retry floor, `minTimeoutMs > synchronousDeadlineMs`, the ALB idle timeout read from
  `infra/terraform/ingress.tf` and the smoke test's curl margin read from `smoke-test.sh`; scratch
  copies with a 15000 deadline, a minimum equal to the deadline, a default below the minimum, a
  deadline equal to the default and a 119000 maximum must fail.
- The read API time limits (`test-config-read-timeouts.sh`, Phase 15 work order 24; see "Read API
  time limits" above): `servicesRuntime.explain.timeoutMs` and `evidence.timeoutMs` in the course
  file and its three input files are within core's range (read from `ServicesRuntimeConfig.scala`)
  and at least 2 x the worst recorded latency (2765 and 954 ms). With a 5 s transport margin they
  fit within the smoke test's X1 and E1 curl limits, read from `smoke-test.sh`. They also stay below
  `drainSeconds`, `maxRequestSeconds` and the ALB idle timeout, read from `ingress.tf`. The pinned
  values are 6000 and 2500. Scratch copies with explain 2500 (deploy 3), 5000, 10001 and 300001,
  evidence 1500, a 10 s X1 curl limit and a 5 s ALB idle timeout must fail.
- `scripts/lib/experiment.sh` (`test-experiment-lib.sh`): the manifest contract, the optional
  `failure_trigger` key, the raw-result secret scan, and the run guard (a FAILED
  `run-record.json` with reason and times after a `set -e` failure, an `sc_die`, a failed
  command substitution, SIGTERM and SIGHUP; background clients stopped; nothing written before
  the raw directory exists or into an existing one), plus a static check that the runner is
  wired to the guard, and the clean-tree gate (exit 20) on a throwaway repository, also with a
  decoy `GIT_DIR`, `GIT_WORK_TREE` and `GIT_INDEX_FILE` exported. Phase 15 work order 02 adds:
  the optional `scaleInTailMinutes` of query-load (absent stays valid; 0..30, an integer, at most
  `maxDurationMinutes`, refused on other kinds, no added query cost); the query-load question
  built from `graph.windows` (the latest window, also for the committed course configuration;
  malformed or missing windows refused); and the A/B job counters from a synthetic MapReduce job
  history file in Hadoop's Avro-JSON format (job-level events only, launched and failed tasks,
  shuffle bytes and record counts, a failed job reported FAILED, totals) and a Hadoop
  `pipeline-report.json` with the driver's real counter names (input, rejected and output records
  per sub-stage under policy `hadoop-stage-output-counters-v1`, null rather than an invented count
  for an empty or unknown sub-stage, and a check that the Hadoop source defines every counter the
  policy names and no `OUTPUT_RECORDS`), with Spark task metrics and every missing source
  reported as unavailable. Phase 15 repair 01 adds: the `maxDurationMinutes` bound of 100 (one
  2-hour experiment-operator session; 100 valid, 101 refused), and a static check that the
  runner's job-history collection records every skipped, unreadable, undecompressable or empty
  file in `collectionErrors` and that the PASS line prints `collectionErrors=<n>`; and the
  query-load answer outcome per request (`sc_experiment_answer_outcome`: `false,` for an answer,
  `true,<code>` for an abstention with the code derived from the summary only as one of the
  fourteen abstention-reason-v1 codes, DEADLINE_EXCEEDED, NO_EVIDENCE or UNKNOWN, and `,` for an
  error, a non-JSON or empty body; never any summary text), the `requests.csv` header (the nine
  Phase 13 columns first, then `abstained,abstention_code`), `runIds.requestOutcomes` counts, and
  that the raw secret scan still covers `requests.csv`.
- The experiment kind query-set (`test-experiment-query-set.sh`, Phase 15 work order 117). It
  runs `sc_qs_run` against the stub curl with a simulated clock, so nothing waits, and covers:
  - **Manifest parameters:** every bound, `questionsSha256` grammar and type, foreign
    parameters, the cost bound (30 x USD 0.10 accepted at 3.00, refused at 2.99) and the pause fit.
  - **Question set:** shape, sha256, count, `questionId` grammar and uniqueness, the 500
    code-point bound measured in code points, every refused character class and fragment, size,
    symbolic links, and exit 25.
  - **HEAD-blob gate:** run in a `--shared --no-checkout` clone under the private temporary
    directory, with nothing committed. A committed, identical file passes; a changed,
    uncommitted or symlinked one exits 21.
  - **Loop order and pacing:** query, explain, then evidence, per question; 500 ms and 200 ms
    between reads; the pause, with none after the last question.
  - **Evidence caps:** caps 0 and 1.
  - **Untrusted IDs and links:** malformed evidence IDs and foreign links are never followed.
  - **Deadline cut:** before a question, before the first question, and before an evidence read.
  - **Host policy:** absolute links relativized; the host in text, keys, upper case and with a
    port.
  - **Raw file shapes** and `sc_experiment_raw_hashes`.
  - **Leak scan:** the key, the host, a CIDR and an ingress address are refused; a DOI, a version
    number and a longer address are not.
  - **FAILED paths:** 401 on the query, 403 on an evidence read, 503 on every query, a local
    failure, and an unreadable summary.
  - **Review-report-38 repairs:**
    - **Line breaks:** a line break in a `questionId`, `questionsSha256`, `environment` or
      `region` is refused. A server evidence ID with a newline is skipped, never requested, and
      the run goes on. An unvalidated question file reaching the loop fails it before any request.
    - **queryId null:** a malformed server `queryId` gives `queryId` null in explain and evidence
      lines.
    - **Incomplete replies:** HTTP 200 with curl exit 28 is not counted and fails an all-incomplete
      run.
    - **`--max-filesize`:** every call passes it; a reply above it is recorded with exit 63 and no
      body.
    - **Host at the cut:** a host straddling code point 4096 is rewritten before the cut.
    - **FAILED-path scans:** the library functions are tested. A synthetic driver runs a
      text-identical copy of the runner's `failed_leak_scan` and `record_failed` under the real
      run guard: a key in a body ends in a FAILED reason with the location only and a "human
      decides" message, and a clean failure still says to commit.
  - **Runner wiring (static):** gate order, dispatch, `fail_run` on every failure reason, the scan
    order, and no AWS call in the new code.
- The experiment runner's AWS CLI operations and EMR soft reads (`test-experiment-cli-ops.sh`,
  Phase 15 work order 95). Run c-p15-10k-05-r1 failed (exit 72) because the installed CLI,
  aws-cli/2.39.6, has no EMR `list-instance-groups` command. The runner now copies
  `emr-instance-groups.json` from the describe-cluster output (`Cluster.InstanceGroups`, same
  `{"InstanceGroups": [...]}` shape that `experiments/tools/derive.py` reads, plus a `Source`
  object) with `sc_experiment_emr_instance_groups`, as a soft read for every kind; for C
  (embedding-backlog) every EMR read, including the cluster lookup, is soft
  (`sc_experiment_emr_read_soft`), so the CloudWatch export is never lost to an EMR read; for A and
  B the cluster lookup, describe-cluster and list-steps stay fatal. The test scans
  `run-experiment.sh` and every library it sources (and checks that none sources another) and
  requires the set of `<service> <operation>` pairs to equal the recorded allowlist
  `scripts/tests/fixtures/experiment-cli-operations.txt` (14 read operations, each checked in the
  installed CLI's `help` on 2026-11-26), with `emr list-instance-groups` recorded as absent; a
  synthetic copy of the r1 line must be caught. It also tests the instance-group copy (the fields
  derive.py and `resourceLimits.emrInstanceGroups` use; a fleet cluster, a failure placeholder,
  invalid JSON, an empty file, no group or a group without `InstanceType` refused), the per-kind
  policy, and the runner's wiring (static).
  Phase 15 work order 99 (review-report-32 findings 2, 3, 4 and 8) extends it:
  - **IAM actions per CLI command.** The allowlist is CLI-level, so each operation line is now
    followed by an `iam` record of the IAM actions that command calls. `emr describe-cluster` is a
    composite command of the CLI's EMR customization (`describecluster.py`): it calls
    `DescribeCluster`, then `ListInstanceGroups` (`ListInstanceFleets` instead for a fleet
    cluster), then `ListBootstrapActions`, and fails when any of them fails. The test requires one
    `iam` record per operation, the three describe-cluster actions exactly, and every recorded
    action in an Allow statement of the `experiment_operator` policy document in
    `infra/terraform/iam.tf`. It checks action names only, not resources or conditions; those are
    reviewed in the plan. A copy of `iam.tf` without `ListBootstrapActions` must fail the check.
    `ListInstanceFleets` is neither recorded nor granted, because the pipeline creates
    instance-group clusters only.
  - **Dynamic service words.** The scanner (`scripts/tests/lib/aws-calls.sh`) prints `? ?` for a
    service word that is not a plain `[a-z0-9-]` word (`sc_aws "$svc" op`, a command
    substitution), whatever the service filter, so the allowlist check fails on it. The only
    exception is the `sc_aws() {` definition forwarding `"$@"`. Residual, covered by code review:
    a call whose command word is not a literal `aws` or `sc_aws` in the scanned text (a variable
    command word, `eval`, or a forwarding function outside the scanned files) is not seen.
  - **History read and raw writes.** For C, `GetExecutionHistory` is now a soft read
    (`sc_experiment_history_read_soft`), so the CloudWatch export, whose window comes from
    `DescribeExecution` alone, always runs; A and B keep it fatal. Every raw read, fatal or soft,
    writes through `sc_experiment_write_through`: the output goes to a partial file that is
    renamed into place only when the command succeeds with non-empty output, and is removed
    otherwise. A failed fatal read therefore leaves no 0-byte or truncated raw file, and the
    FAILED record's reason names the read and says that no file was kept. Removing the partial
    file was chosen over keeping it, because a truncated file cannot be told apart from data,
    while an absent file with a reason is unambiguous. The test covers success, failure with
    partial output, empty output and failure with no output, the per-kind history policy, and the
    runner's wiring (static: no AWS call redirects straight into a raw file).
  - **Retried raw reads (review-report-33 finding 4).** When the write-through command is
    `sc_retry <attempts> <pause> <read...>`, `sc_experiment_write_through` unwraps the retry and
    each attempt truncates the partial file (`sc_experiment_attempt_into`), so a kept raw file
    holds only the successful attempt's output, never a failed attempt's partial output followed
    by the next attempt's. The test covers a first attempt that prints partial output and fails
    followed by a successful one (the kept file is exactly the second output and valid JSON),
    every attempt failing, a control in which a retry hidden behind another command word does
    concatenate, and a static check that each of the runner's six retried raw reads passes
    `sc_retry` directly after the description.
  - **Comments in the policy document (review-report-33 finding 5).** The `experiment_operator`
    action scan strips HCL comments (`#`, `//`, and `/* */`, also across lines) outside quoted
    strings and `${...}` template sequences before matching actions and `effect`. Mutated copies
    of `iam.tf` prove that an action commented out in any of the three styles is not granted, that
    a commented `effect = "Deny"` is not read, that a Deny whose trailing comment says `"Allow"`
    is still refused, and that `#` and `//` inside a template with nested quotes are not comments.
    Heredoc strings are not modelled; the policy document uses none.
- `scripts/lib/evidence.sh` and the shared secret scan (`test-evidence-lib.sh`): source
  confinement per option (outside the repository, wrong root, `..`, a symbolic link as the last
  or an intermediate component, with or without a trailing slash), links among listed files
  refused rather than skipped, credential and token file names, registry auth values, a scan
  that fails closed on unreadable files and reads past NUL bytes, and a `SHA256SUMS` that covers
  a nested `SHA256SUMS` and never lists itself, also when written a second time.
- `scripts/lib/metrics.sh` (`test-metrics-lib.sh`): query numbering and the GetMetricData export
  of a response larger than 131072 bytes (the single-argument limit), and a failed call. Phase 15
  work order 02 adds the AWS/Neptune series (8, with the cluster identifier from the writer
  endpoint) in the services, recovery and pipeline sets only when `toggles.neptune` is true.
  Phase 15 work order 43: the embedding set requests the AWS/Bedrock series of the embedding model
  only under the bedrock provider (`SCHOLARCHAIN_EMBEDDING_PROVIDER` of the outputs' runtime
  environment; absent means bedrock); voyage-4-lite is called through the Voyage API.
- `test-terraform-scaling.sh` (Phase 15 work order 02, repaired in repair 01): static checks (the
  scaled services ignore `desired_count`, the fixed ones do not, both moved blocks exist, every
  scaled service has a scalable target keyed by `local.scaled_target_bounds`, and `deploy.sh`
  waits for a desired count above 0 before `services-stable`),
  `infra/terraform/tests/scaling_alarms_experiment.tftest.hcl` with `course.tfvars` and a mocked
  provider with distinct target-group suffixes and a distinct deployer-trust JSON (6 runs: the
  cycle-1 switch with graph-api held by a 0/0 target, a scaled service set back to 0, no
  ingress, cycle 2 with graph-api at 1, and two toggle-guard refusals; the request policy on
  `FILL(requests, 0)` over its own target group's `RequestCountPerTarget` with scale-in enabled,
  the CPU policy, latency alarms, the experiment-operator role's exact read actions, KMS
  conditions, MFA trust statement and 7200 s session), a static "only target-tracking policies"
  guard (Phase 15 repair 02, finding M1: the root module declares exactly the
  `aws_appautoscaling_policy` resources `cpu` and `requests`, no module call and no `*.tf.json`;
  a terraform test cannot enumerate resources of a type), and seven mutations that must fail the
  guard or the tftest (scale-in disabled on the request policy, FILL removed, another service's
  target group, a [min, max] target at count 0, a write action on the experiment role, another
  trust document, an extra StepScaling policy on query-api, which only the guard catches).
- `test-terraform-dashboard.sh` (Phase 15 work order 19, after deploy 1 failed at PutDashboard):
  `infra/terraform/tests/dashboard_body.tftest.hcl` with `course.tfvars` and a mocked provider
  (1 run) checks the rendered dashboard body against the CloudWatch dashboard body structure:
  every `metrics` entry is an array of strings with an optional final rendering object, only
  documented rendering keys, unique ids, at most one Metrics Insights query per metrics array,
  widget grid bounds, Region, view, period and stat, and no overlapping widgets. Five mutations
  must fail it: `flatten()` restored on the autoscaled-services rows (the deploy 1 defect), two
  Metrics Insights queries in one widget, an overlapping widget, `yAxis = "middle"` and a 90 s
  period.
- `scripts/lib/repo-json.sh` (`test-repo-json.sh`, Phase 15 repair 02, finding M4), gate G3 of
  `check.sh`: every `*.json` file that is tracked or untracked and not ignored is parsed from the
  work tree; a tracked file deleted in the work tree is reported as skipped, not failed. A
  throwaway repository checks an invalid untracked file (fails), a deleted index entry (skipped),
  a file staged for deletion and an ignored invalid file (not listed), a name with a space and a
  leading dash, exact counts, and a tracked file made invalid in the work tree (fails).
- `check.sh` gate G12 runs experiment-engineer's self-tests, each with
  `timeout 900 python3 -I -W error::ResourceWarning`:
  - `experiments/tools/test_derive.py` (Phase 15 repair 02, review-report-02 risk);
  - `experiments/tools/test_build_labels.py` (the work order 118 label builder; added after
    agent-report-139).

  Both use synthetic inputs in a temporary directory and make no AWS call. Both always run, and
  the gate fails when either exits non-zero, including when a file is missing. check.sh only runs
  them; `experiments/**` is experiment-engineer's.
- `test-plan-summary.sh` (Phase 15 repair 01): `scripts/lib/plan-summary.jq`, the program behind
  `plan.sh`'s `summary.json`, on a synthetic plan: counts, high-cost creations, and
  `high_cost_capacity_increases` (an ECS `desired_count` raised on update, a scalable target's
  `max_capacity` raised on create or update; not a decrease, an unchanged count or a 0/0
  target), and that `plan.sh` uses the program and prints the list. Since work order 76
  (review-report-27 finding 1) also `instance_class_changes`: an `aws_neptune_cluster_instance`
  update whose `instance_class` differs (db.t4g.medium -> db.r8g.large, and a scale-back) is
  listed, an update that keeps the class is not, and a created instance stays a high-cost creation
  only; `plan.sh` prints "high-cost instance class changes (in place; the writer restarts): N".
  Removing the filter, listing every update, or listing creations each fails a case. Since work
  order 79 (review-report-28 finding 1) the per-entry lines are tested too: a grep checks each
  entry print in `plan.sh`, and `plan.sh`'s jq print filter (extracted as text from the "plan
  summary" step, found exactly once, holding no single quote; never run as shell) is run with jq
  on the synthetic summary. The `  - <address> <attribute> <before> -> <after>` lines under
  "high-cost capacity increases" and "high-cost instance class changes" must match exactly, so
  deleting either entry print, or dropping a field, fails.
- `scripts/lib/api-hostname.sh` (`test-api-hostname-lib.sh`), the code of `deploy.sh` gate 5 and
  `cleanup.sh` inventory T6: the base URL taken from the plan's `api_base_url`, exit 23 when that
  output is missing, exit 11 when `SCHOLARCHAIN_API_BASE_URL` differs or the key is missing, exit
  2 for a malformed URL, nothing required with services or ingress off; the variable-file names
  (last assignment wins, an explicit `""` clears, unsafe values ignored); and the certificate,
  zone and record filters on stub JSON (the public zone over a private one, the bare zone ID,
  failed calls reported without stopping, no call when the names are unset).
- `scripts/lib/ingress.sh` (`test-ingress-cidrs.sh`, Phase 14 repair 27), the allowed client
  CIDR handling of `plan.sh`, `deploy.sh` gate 5 and `cleanup.sh`, with RFC 5737 documentation
  addresses only: no tracked environment file holds an IPv4 literal or assigns
  `ingress_allowed_cidrs`, and no tracked file under `infra/` or `scripts/` holds a /32 outside the
  documentation ranges; enable_ingress with the variable unset, empty, an empty list (exit 11) or
  malformed (exit 2), and a variable file that assigns it (exit 2), each refused with a message
  that names the variable and never the value; the TEST-NET-1 review placeholder and its flag;
  the deploy gate (a plan with ingress and no CIDR, exit 23; the variable unset or different from
  the plan's value, exit 11; equal in another order, pass); the redaction filter (exact values,
  bare addresses, every IPv4 literal on `alb_https` lines, on `# (because key [...])` reason lines,
  inside `alb_https` plan blocks including the reason line under the header and `-/+` openers, and
  in diagnostics whose `with` line names `alb_https`; other addresses kept); Terraform 1.17's real
  reason-line form in three scenarios, (a) a changed CIDR where the old value is not in the
  environment, (b) the teardown plan with the variable unset, (c) a cleanup-mode plan, refusal
  list and apply stream (`Destroying...` lines) with a mismatched variable; a mutation test showing
  that the repair-27 block reset on reason lines leaks the old CIDR, and that the scan catches the
  mutant's output; the leak scan (fails closed; finds IPv4 literals in `alb_https` contexts
  whatever the environment holds, with no false failure on VPC ranges, `0.0.0.0/0`, prefix lists,
  an engine version or outputs); the scrub backstop; the cleanup state check (exit 11 when the
  variable is unset or differs from the state's rule); and the wiring of the three scripts
  (static).
- `test-terraform-ingress.sh` (Phase 14 repair 27): the variable is sensitive, the ALB rule's
  `for_each` is `nonsensitive(toset(var.ingress_allowed_cidrs))` with `cidr_ipv4 = each.value`,
  no other file reads the variable and no committed environment file assigns it (static); then
  `infra/terraform/tests/ingress_cidrs.tftest.hcl` (mocked provider, `course.tfvars`): the rule
  stays keyed by the CIDR string with an unmarked `cidr_ipv4` (so a plan with the same value plans
  no change to the deployed rule), one rule per CIDR, the toggle guard refuses `enable_ingress`
  with an empty list, ingress off accepts it, and the validation still refuses `0.0.0.0/0`; a
  mutation (a sensitive `cidr_ipv4`) must fail the test.
- `test-terraform-service-rollback-passrole.sh` (Phase 14 repair 32): the service-rollback role
  policy takes the checked document and the state machine runs as that role (static); then
  `infra/terraform/tests/service_rollback_passrole.tftest.hcl` (mocked provider, `course.tfvars`
  and `course.tfvars` plus `course-all-toggles.tfvars`): exactly one `iam:PassRole` statement,
  exactly the execution role and the six service task roles, StringEquals `iam:PassedToService` =
  `ecs-tasks.amazonaws.com`, no wildcard; and (repair 33) one UpdateService statement per service,
  on exactly that service's ARN, allowing exactly that service's family (`<prefix>-<service>:*`)
  with the `ecs:cluster` condition; twelve mutations (statement removed, as in deploy 3; condition
  removed; condition naming `ecs.amazonaws.com`; resource `*`; execution role only; loader role
  added; UpdateService without its `ecs:task-definition` condition; resource `service/<cluster>/*`;
  family `<prefix>-*:*`; query-worker bound to query-api's family; the single pre-repair-33
  statement restored; an extra statement giving query-worker query-api's family) must each fail
  the test on the named assertion.
- `scripts/lib/rollback-target.sh` (`test-rollback-target-lib.sh`, Phase 14 repair 33), the
  target-family gate of `rollback.sh`: the prefix taken from `<prefix>-cluster` and checked against
  `<prefix>-service-rollback`; a target of the service's own family accepted silently for every
  service; exit 62, with a message naming the service, the target and the expected family, for
  another service's family (query-worker to query-api, the review 35 case), a pipeline family,
  another stack's family, another account or Region, a short `family:revision` form, a revision 0,
  a malformed service name, and a mismatched cluster or state machine name; and the wiring in
  `rollback.sh`, read only (the library is sourced, the gate runs in preflight before the
  account check, every AWS call and the first `start-execution`, and exit 62 is documented). The
  test never executes `rollback.sh`.
- `scripts/lib/vpc-endpoints.sh` (`test-vpc-endpoints-lib.sh`, Phase 14 repair 15), the code of
  `cleanup.sh` inventory T7. The test covers:
  - the stack VPC located by its Name, Project and Environment tags, and its endpoints read with
    the `vpc-id` filter, in exactly two read calls;
  - an endpoint with this stack's `ManagedBy = terraform`, `Project` and `Environment` tags and a
    `com.amazonaws.` service marked `terraform`, and the EMR endpoint marked
    `NOT-TERRAFORM EMR-CREATED`; so is an endpoint of another environment, one without
    `ManagedBy`, and one with the stack tags but a service outside `com.amazonaws.`;
  - (Phase 14 repair 16) `EMR-CREATED` forcing `NOT-TERRAFORM` whatever the tags: an EMR service
    endpoint (`aws.api.<region>.emr-service-cell01`) and an endpoint named `emr-service-vpce`,
    both carrying copied stack tags, are `NOT-TERRAFORM EMR-CREATED` and counted as foreign;
    `network.tf` creates only `com.amazonaws.<region>.*` endpoints (tripwire for the prefix rule);
  - the counts, and the DependencyViolation note shown only when a foreign endpoint exists;
  - no VPC, failed and unreadable calls, and malformed names, all reported without stopping;
  - the wiring in `cleanup.sh`, read only: the source line, the T7 call inside the inventory, the
    header, the unchanged dry-run grammar, and every `ec2` call of `cleanup.sh` and its libraries
    being `describe-vpcs` or `describe-vpc-endpoints`;
  - three mutations (the `ManagedBy` check removed, the `EMR-CREATED` override removed, the
    `com.amazonaws.` prefix rule removed), each of which makes the test fail.
- `test-emr-stage-script.sh` (Phase 14 repairs 15 and 16): the Hadoop stage of
  `infra/emr/steps/scholarchain-stage.sh` runs in a private copy whose absolute paths are
  rewritten to a temporary root, against stub `hadoop` (driver and `fs -cat`) and `yarn`
  commands. The stage record and verification marker go through the stub `aws` `s3 cp` (upload
  and download) into a temporary directory. The test covers:
  - the driver invoked as `hadoop <class> -D mapreduce.framework.name=yarn --config ...`;
  - success when every `stage <name>: RAN` line has a new SUCCEEDED YARN MAPREDUCE application
    named `scholarchain-<name>`, with `mapreduceFramework` `yarn`, exactly the new
    `yarnApplicationIds`, `yarnVerificationMarker` and `verifiedSubStages` in the record (an
    earlier application of the same name is excluded), and the marker
    `reports/pipeline/hadoop-runs/<runId>.json` uploaded with SSE-KMS before the record;
  - the listing after the job repeated when FINISHED is reported late or one listing fails, at
    most 12 times (the copy's poll interval is 0, so no case sleeps);
  - exit 4 with a `FAILED` record (carrying `runId`, `runDirectory` and a `failure` code), a
    message that advises a new `--attempt`, and no marker, for each of these: no new application
    (LocalJobRunner), fewer applications than `RAN` lines, applications under another
    sub-stage's name, a new application that did not succeed, only a pre-existing application, an
    unrecognised, repeated or missing stage line, every listing after the job failing, a malformed
    run directory, and the driver failing;
  - reruns of one run ID: a rerun after an unverified run (every sub-stage skipped, no marker)
    fails closed; a rerun after a verified run succeeds as `no-job-submitted` and records the
    marker's application IDs; a partial skip (covered skips plus a `RAN` on YARN) succeeds and
    extends the marker; an uncovered skipped sub-stage, and markers for another run ID, attempt,
    run directory or code version, a `RAN` entry without an application ID, another outcome or
    unreadable JSON, all fail closed and leave the marker unchanged; a marker that cannot be
    published exits 5 with no handover;
  - job counters: empty, zero or another stage's `INPUT_RECORDS` counters for a `RAN` sub-stage
    in `pipeline-report.json`, an unreadable report, a status that differs from stdout, and a
    report of another run all fail closed;
  - exit 3, with the driver never started, when the listing before the job fails or `python3` is
    missing; `--execution hadoop-runs` refused (exit 2); no `yarn` call from the entity-resolution
    stage;
  - the marker uploaded in exactly one place, after the last fail-closed call; and in
    `infra/terraform/iam.tf`, exactly one marker read statement for the EMR instance role and no
    other read of the reports bucket (a text check with three reported mutations);
  - mutations, each of which makes the test fail: the `-D` removed, the comparison disabled, the
    before/after exclusion removed, a single listing, the marker check (with the marker-build
    guard) disabled, the RAN-needs-an-ID rule removed, the marker's run-ID binding removed, and
    the counter rule removed; with only the marker check disabled, the build guard still fails
    closed.
- `test-emr-stage-classpath.sh` (Phase 14 repairs 22 to 24): the EMR-provided S3 classpath of the
  step script against a modelled emr-spark-8.1.0 node (`lib/emr-node.sh`): the client and
  container classpaths, the preflight failures (exit 3, `s3-classpath`), the entity-resolution
  `hadoop fs` calls, the Spark launch arguments (repair 25 adds `--master yarn`), the classpath
  line over 131072 bytes, and mutations that each make the test fail.
- `test-emr-stage-jvm.sh` (Phase 14 repair 25): the Java runtime, the failure codes, the
  entity-resolution publication and the Spark launch of the step script. `lib/emr-node.sh` models
  stub JVMs for Java 8, 17 and 21 that refuse a main class newer than their class file version
  exactly like the JVM of p14-sample-06, job jars with real class file headers, `spark-env.sh`, and
  a stub `spark-submit` that models `bin/spark-class`. `java` on `PATH` is the Java 8 stub. The
  test covers:
  - `ResolveCli` running on the Hadoop JVM from `hadoop envvars`, never on the `java` on `PATH`,
    and the step-environment fallback;
  - exit 3 `java-runtime` before the job for Java 8 configured, no `JAVA_HOME`, a missing home, a
    JVM that cannot report its version, and a `scholarchain/` class newer than the main class;
    `jar-invalid` for an unreadable header or a missing main class;
  - every entity-resolution and Spark failure code, `exitStatus`, and the sanitized
    `failureExcerpt` (no quoted value, e-mail address or token value in the record);
  - the entity-resolution run published at `curated/entity-resolution/run=<id>/` with its
    `run-manifest.json`;
  - `spark-submit --master yarn` with `JAVA_HOME` = the Hadoop JVM, the `spark-env.sh` variants
    (Java 17, none, absent, Java 21 accepted; Java 8 refused before submit), and the container
    `JAVA_HOME` keys;
  - the records parsed by the `run-bounded-pipeline.sh` manifest expressions, and no bare `java`
    command in the step script;
  - ten mutations, each observed to make the test fail. One of them runs `ResolveCli` on the bare
    `java` again, which reproduces p14-sample-06;
  - (Phase 15 work order 13, J9) `--jvm-max-heap 10g` runs
    `java -cp <jar> -XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime -Xmx10g ResolveCli` (the
    first two options since work order 22, also without `--jvm-max-heap`); the
    ER record carries `jvmMaxHeap`, `erStderr` (the `memory preflight er-memory-preflight-v<N> ...
    verdict=` and `resources ... readMs resolveMs writeMs` lines verbatim, wrong-shape lines
    ignored) and the parsed `memoryPreflight` and `resources`, also in a preflight refusal's
    FAILED record; malformed values and the option on another stage are exit 2; mutations MJ11
    (the `-Xmx` dropped), MJ12 (the stderr members emptied) and MJ14 (the out-of-memory exit
    option dropped) make it fail.
  - (Phase 15 work order 29, J9b, after `er-memory-preflight-v2`) the step script's regex captures
    the version label of a v1, a v2 and a future v3 line and rejects malformed labels and an
    unknown verdict; the real 10K v2 line
    (`candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`)
    is recorded verbatim with `memoryPreflight.version` `er-memory-preflight-v2`; a historical v1
    line still parses with version `er-memory-preflight-v1`; malformed lines after the v2 line
    leave it in the record. The stub `ResolveCli` prints the v2 label by default, and
    `STUB_ER_PREFLIGHT_LINES` replaces its preflight line. Mutations MJ22 (the v1-only label of
    before work order 29), MJ23 (the literal v1 label in the record) and MJ24 (any label
    accepted) make it fail.
  - (Phase 15 work order 22, J10, after pipeline run p15-10k-01) with a stub job that hangs after
    its preflight line: a RUNNING record (phase `resolve`, heap, JVM, the preflight line) is
    published before the job ends; SIGTERM or SIGINT to the stage's bash ends it within 8 s with
    exit 143 or 130, a FAILED record with `failure` `signal`, `signal` `TERM` or `INT`,
    `exitStatus` and the preflight verdict, and the job's process tree stopped; an injected
    unchecked failure and an injected die without a record each publish FAILED/`unrecorded-exit`
    with the exit status (and the die message); a recorded failure keeps its code; an
    out-of-memory exit (3) is `resolve-failed` with `outOfMemory` true and the GC line in the step
    stdout; memory samples (`/proc/meminfo` and the job tree's RSS) at the start and end of
    ResolveCli, none for Spark. Mutations MJ13 (no TERM trap: the record stays RUNNING, as in
    p15-10k-01), MJ15 (no RUNNING record), MJ16 (the job in the foreground: the trap waits for
    it) and MJ17 (no start sample) make it fail.
    Review report 14 additions:
    - jobTreeRss above 0 while the job runs;
    - a non-heap OutOfMemoryError named as such;
    - SIGTERM to the whole process group;
    - SIGTERM during the ER input copy, handled within 8 s;
    - SIGTERM during the slow publish of a stage_fail record (the record is kept);
    - SIGTERM while spark-submit runs;
    - an unknown stage: exit 2, no object written.
    Mutations MJ18 to MJ21 make it fail.
  - (J11) the machine's real JVM: `java -XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime
    -version` exits 0, and a compiled class that fills a 32 MiB heap exits 3 with the
    `Terminating due to java.lang.OutOfMemoryError: Java heap space` line and decorated GC lines on
    stdout. It is skipped with a `SKIP` line when no java (or no javac for the second check) is
    found.
- `test-emr-stage-script.sh` section Z (Phase 15 work order 13): `--split-max-bytes 33554432` adds
  `-D mapreduce.input.fileinputformat.split.maxsize=33554432` as the driver's third generic option;
  SUCCEEDED and fail-closed records carry `splitMaxBytes`; out-of-range values and the option on
  another stage are exit 2; mutation MZ makes it fail. Section G (Phase 15 work order 22): SIGTERM
  while the driver hangs, and during the YARN listing after the job, gives exit 143 within 8 s, a
  FAILED record with `failure` `signal`, `signal` `TERM`, `mapreduceFramework` `unverified` and the
  application IDs known so far, the hung process stopped, and no marker.
- `test-config-course-inputs.sh` (Phase 15 work order 13, offline; `lib/config-inputs.py`, read-only
  Python): the 10k and 50k input files differ only in the input name; the deployed file is a
  byte-identical copy of the input `course.tfvars` names; the dblp-subset-v2 inputs differ from the
  samples input only in `hadoop.snapshots`, `hadoop.inputs`, `hadoop.partitions` and
  `storageRuntime.load.maxRecords`, with the snapshot values and placeholder, the dataset
  manifest's recommended globs, partitions 6/3/6/6/6, maxRecords 1500000, maxConnections >= 8 and
  equal Spark partitions and retrieval dates; seven mutated copies are reported. Since Phase 15
  work order 17 also `lib/config-upload.py` (read-only Python) against the return set
  `datasets/subsets/subset-v2/`: the snapshot dates are the return set's (openalex and crossref
  2026-11-23, dblp 2026-10-03, orcid 2026-10-22), and each of the 8 globs per input names a prefix
  of `raw-zone-upload.yaml` and matches uploaded data objects, never `meta/` (ORCID against the
  ORCID extract's layout and record count); the placeholder put back, a date that is not the
  return set's, a prefix that was not uploaded and a glob over `meta/` are reported.
- `test-terraform-course-inputs.sh` (Phase 15 work order 13): `infra/terraform/tests/course_inputs.tftest.hcl`
  (mocked provider, `course.tfvars`): the course values (the 10k input selected for deploy 1, work
  order 17, with snapshots dblp 2026-10-03, orcid 2026-10-22, openalex and crossref 2026-11-23;
  embed-enqueue 1200 s and
  embed-work 4560 s bounds (3300 s sessions, work order 43); neptune-load waits 3600 s (bound
  4500 s, work order 54); worst case 739 minutes with Neptune within `pipeline_timeout_minutes`
  750, the variable's own validation bound, 709 at the default 1800 s wait, and 656 without; 738
  and 751 minutes are refused;
  selection target with candidate cap 400000 and `--max-units` of the provider state that
  `course.tfvars` selects (bedrock 9250 and 20000, voyage 10250 and 10500, decision-14; work order
  45: the file passes in both states); embed-work
  `--max-duration-seconds` 3300, `--max-input-tokens` 5000000 and `--max-dead-letters` 0;
  `--max-export-records` 1500000 for 10k (work order 33); 8192 MiB storage-loader and
  embed-enqueue; `--split-max-bytes 33554432`; `--jvm-max-heap 6g` with the measured 10 GiB ER
  headroom of m5.xlarge, work order 22), the per-input maps, a larger primary node only (r5.2xlarge
  accepts 44 GiB, r5.xlarge 19 GiB), and thirteen refusals (target 10501
  and 0, 3600 s embed-work sessions with the 1200 s embed-enqueue bound, target above
  `embedding_max_units`, candidate cap below the target, export limit above 5,000,000, the 10 GiB
  heap of run p15-10k-01, 7 GiB and 13 GiB on m5.xlarge, 45 GiB on r5.2xlarge, an unrecorded
  instance type, an unknown input, an input declared while another is deployed). In private copies
  whose deployed file is the 10k or 50k input (the 50k copies with an r5.2xlarge primary fixture,
  because its 12 GiB heap does not fit m5.xlarge): with the two retrieval
  dates put back to the placeholder (exactly two lines differ from the committed file),
  `course_inputs_unfilled.tftest.hcl` (refused by exactly `terraform_data.config_dates`); as
  committed (dates 2026-11-23), `course_inputs_filled.tftest.hcl` passes; the 50k copy on the
  m5.xlarge primary is refused by the ER heap guard. Three
  mutations (a deployed copy one line longer, the `config_dates` condition disabled, a samples glob
  in the 10k input) make the tests fail.
- `test-terraform-embedding-provider.sh` (Phase 15 work orders 43 and 45, decision-14): the
  switch has exactly two states, each the three `course.tfvars` lines `embedding_provider`,
  `embedding_selection_target` and `embedding_max_units` plus the five index names of the deployed
  file and the three input files (bedrock: 9250, 20000, -v1; voyage: 10250, 10500, -v2). The test
  checks that the committed files are exactly one state and that the state's test file passes on
  them with `course.tfvars` alone, then builds BOTH states in private copies (the two deployed
  files differ in exactly the five index lines, and the committed one is byte-identical to its
  state's copy), and runs `course_inputs.tftest.hcl` and `emr_network.tftest.hcl` in the copy of
  the state that is not committed, so the switch changes no test.
  `infra/terraform/tests/embedding_provider.tftest.hcl` (mocked provider, the voyage state):
  voyage-4-lite and the Voyage secret's ARN in the services and pipeline environments; `SCHOLARCHAIN_VOYAGE_API_KEY` from that ARN in exactly
  query-api, query-worker and embed-work (`local.service_secrets`, `local.pipeline_secrets`); the
  execution role reads the secret; no Bedrock embedding grant; S3 Vectors grants on the -v2 set
  only and semantic-context paths for both sets; both index sets in the outputs; target 10500
  accepted; and the refusals
  (bedrock with the -v2 names, voyage without NAT, overlapping index sets, differing base names,
  an unknown provider, a voyage model as the Bedrock model). `embedding_provider_bedrock.tftest.hcl`
  (the bedrock state, Deploy A of the safe ordering): nothing injected, no secret read by the execution role, Titan granted to the loader,
  -v1 grants, the Bedrock capacity guard (9900 accepted, 9901 and 10250 refused), interface
  endpoints without NAT accepted, voyage with the -v1 names refused. The committed configuration
  files carry the provider, model and secret placeholders and both provider sections, and no file
  under `infra/` assigns a key-shaped value to an apiKey or VOYAGE key. Five mutations (a literal
  provider, the index-set binding disabled, the key injected under every provider, query-worker
  not marked as embedding, voyage with the bedrock target) make the tests fail.
- `test-terraform-tags.sh` (Phase 14 repairs 05 and 06): every resource `tags` in
  `infra/terraform/*.tf` is audited by `infra/terraform/tags.tf`, also checked on a synthetic
  uncovered resource and a removed audit entry; `infra/terraform/tests/tags.tftest.hcl` (a plan
  with a mocked AWS provider, no credentials) passes with `course.tfvars` and with the
  all-toggles file, including runs that break each key rule (character, length, `aws:` prefix)
  and each count limit (10 tags on an S3 object, 50 otherwise) through the test-only input
  `tag_guard_probes`; and a parenthesis put back into the raw bucket's Purpose value (the
  deploy 1 defect) fails the tag guard. Terraform runs in a private copy of an allowlist of
  `infra/` files with a private `TF_DATA_DIR`; the copy refuses, and the test asserts the
  absence of, any `*.tfstate*`, `*.tfplan` or `backends/*.s3.hcl` file. A synthetic cache whose
  provider does not match the lock hash is shown not to be used.
- `test-terraform-state-machine-kms.sh` (Phase 14 repairs 12, 13 and 14): every
  `resource "aws_sfn_state_machine"` in `infra/terraform/*.tf`, whatever its encryption type, is
  covered by the seven assertions of `infra/terraform/tests/state_machine_kms.tftest.hcl` marked
  `kms[<name>] <kind>:` (name, binding, count, shape, grant, viaservice, logdelivery), each referring to that
  state machine, its role, and the policy document its role policy takes (read from
  `infra/terraform/*.tf`); a mere mention of the address is not coverage. The scan is checked on
  synthetic uncovered state machines (literal and non-literal encryption type, one named only in
  a name assertion), a removed grant assertion, and a role policy pointed at another document.
  That test (a mocked-provider plan, no credentials) passes with `course.tfvars` and with the
  all-toggles file. It asserts that, for Step Functions' own use of the data key, each state
  machine's role grants `kms:Decrypt` and `kms:GenerateDataKey` only with
  `kms:EncryptionContext:aws:states:stateMachineArn` = that state machine's ARN, never with a
  `kms:ViaService` condition naming Step Functions (the p14-sample-01
  `KmsAccessDeniedException`), and that every other grant of those actions on the key carries
  that condition or a `kms:ViaService` condition naming another service (the pipeline role's
  `DecryptStageRecords`, through S3) or is exactly the log-delivery statement (repair 14:
  `kms:GenerateDataKey` only, StringLike `kms:EncryptionContext:SourceArn` = this account's and
  Region's CloudWatch Logs ARNs, the documented execution-role statement for an encrypted state
  machine with CloudWatch Logs; the logdelivery assertion requires exactly one), and that the key
  policy's only `delivery.logs.amazonaws.com` statement is `kms:Decrypt` with that same
  encryption-context condition. Seven mutations (the old ViaService condition, the other
  state machine's ARN, a renamed state machine, a second unconditioned data-key statement, an
  unconditioned `kms:*` on `*`, a log-delivery statement for any SourceArn, and the key policy's
  delivery.logs statement scoped by `aws:SourceAccount` instead) each fail it on the named
  assertion; the unconditioned data-key statement fails on the grant assertion alone, and the
  key policy mutation on the key policy assertion alone. Same private-copy rules as above.
- `test-terraform-emr-release.sh` (Phase 14 repair 14): every EMR applications assignment in
  `infra/terraform/*.tf` (the standing cluster and the RunJobFlow parameters) takes its names
  from `var.emr_applications` (checked on a synthetic literal list), and the pipeline state
  machine's definition is `jsonencode(local.pipeline_definition)`;
  `infra/terraform/tests/emr_release.tftest.hcl` (mocked-provider plan) passes with
  `course.tfvars` and with the all-toggles file: the requested applications are all selectable
  on the release label as recorded from `emr DescribeReleaseLabel` (no Hadoop on
  emr-spark-8.1.0, the p14-sample-02 `ValidationException`), and the cluster tags, the VPC, the
  app subnets and the EMR security groups carry `for-use-with-amazon-emr-managed-policies =
  true` (AmazonEMRServicePolicy_v2 launch and VPC endpoint permissions). Since Phase 14 repair 15
  it also checks that the RunJobFlow `Configurations` and the standing cluster carry exactly one
  `mapred-site` classification with `mapreduce.framework.name = yarn`, and that no `yarn-site`
  classification appears.
  `infra/terraform/tests/emr_release_guard.tftest.hcl` passes with `course.tfvars`, refusing
  `[Hadoop, Spark]`, an unrecorded release label and a list without Spark. Four mutations each
  fail it: the `[Hadoop, Spark]` default put back, the VPC tag removed, `mapreduce.framework.name =
  local`, and the standing cluster without `mapred-site` (run with the all-toggles file). Same
  private-copy rules as above.
- `test-terraform-emr-network.sh` (Phase 14 repairs 19 to 21; pipeline run p14-sample-04,
  whose cluster EMR terminated after 31 min in bootstrap with "The security group ... for the
  master instance ... does not have any egress rule"). Static (N1, a text scan of
  `infra/terraform/*.tf`, best-effort): the three EMR-managed security groups keep
  `ignore_changes = [ingress, egress]`; no `aws_security_group` or `aws_default_security_group`
  block declares an inline `ingress` or `egress` block, attribute or `dynamic` block, and no
  `aws_security_group_rule` exists; every `aws_vpc_security_group_ingress_rule` and
  `aws_vpc_security_group_egress_rule` resource (any name Terraform accepts, hyphens and
  uppercase included) is listed in the rule-coverage block of the test file; since repair 21 the
  scan also fails closed on what it does not parse (any `*.tf.json` file, any `module` block, any
  `resource` or `data` header not in the `terraform fmt` form) and refuses any literal `sg-` ID in
  a `.tf` or environment file and any `aws_security_group(s)` data source or reference;
  `aws_vpc_security_group_egress_rule.emr` takes its rules from
  `local.emr_egress_rules`; and the pipeline state machine and the standing cluster carry the
  "EMR network guard" precondition. Rules (N2): `infra/terraform/tests/emr_network.tftest.hcl`
  (mocked-provider plan) passes with `course.tfvars`, with the all-toggles file, and with the
  all-toggles file plus `enable_nat = false` (a private variable file in the copy): primary and
  core each have all-traffic egress to both EMR instance groups, TCP 443 to the service-access
  group (EMR's service VPC endpoint), TCP 80 to 443 at least to the S3 prefix list, TCP 443 to
  the interface endpoints' group, and TCP 443 to 0.0.0.0/0 exactly when the NAT gateway exists;
  the rules that name an EMR group are exactly the expected set; and its runs without the NAT
  gateway refuse a plan with no interface endpoints or without the `kms` endpoint and accept one
  with the default endpoints. With `enable_nat = false` and `enable_interface_endpoints = false`
  the test must fail on `aws_api_path` of both groups. Mutations (N3) each fail it: no EMR egress
  at all, the core S3 rule removed, the service-access rules moved to 9443 (precondition); inline
  rule blocks (static); all TCP to the DynamoDB prefix list, a new TCP 0-65535 rule from the
  primary group to Neptune (static when not listed in the coverage block, `exact` when listed),
  and Neptune 8182 ingress from the EMR core group put back (`exact`). Repair 21 mutations: rule
  resources named `emr-to-neptune` and `EmrFromNeptune` (UNCOVERED), a header with bare labels
  (NONCANONICAL), `dynamic` ingress and egress blocks (INLINE), a `rules.tf.json` file (TFJSON), a
  `module` block (MODULE), and a rule on the literal ID `sg-0bc31bc2d137b5071` or on a
  `data "aws_security_group"` ID (LITERAL and DATASOURCE statically; listed in the coverage
  block, `exact` fails, because since repair 21 `exact` leaves out only rules whose group and
  referenced group are both known non-EMR mock IDs). Residuals, covered by code review only: the
  scan reads text, not HCL; it does not look for rules created by other means (a provisioner,
  another resource type that writes rules); and `exact` compares only the rule instances of the
  mocked plan with the tested variable files. Same private-copy rules as above.
- `test-script-docs.sh`: the documentation claims that the code must keep true (the plugin
  cache path of `check.sh` and its Git-ignore entry, the readiness limitation, the
  `failure_trigger` key in the three documents that describe the record), the API hostname
  ownership boundary (no Terraform file creates a hosted zone or a domain registration, the zone
  is a data source, the HTTPS listener takes only the validated certificate, `cleanup.sh` keeps
  its dry-run grammar), the read-only check (every Route 53, Route 53 Domains and ACM call of
  `cleanup.sh` and the libraries it sources, raw `aws` or `sc_aws`, quoted or not, with
  continuation lines joined, is a `list-`, `get-` or `describe-` operation; scanner in
  `scripts/tests/lib/aws-calls.sh`), the scanner's refusals (each synthetic fixture under
  `scripts/tests/fixtures/aws-write-calls/` holds one write call; scanned together with the real
  `cleanup.sh` and its libraries it is refused, and a read call in
  `scripts/tests/fixtures/aws-read-calls/` is accepted; no test copies `cleanup.sh`), the wiring of
  gate 5 and T6 to the tested library functions, the pipeline's `RecordRunManifest` stage and
  timing figures, and the override guard below.
- `scripts/lib/neptune-load-only.sh` (`test-neptune-load-only-lib.sh`, Phase 15 work order 66,
  offline): the load-only values (graph run ID form, canonical run directory, execution name
  within 80 characters, an input with no `codeVersion` and no `neptuneLoad`), the outputs check
  (missing output exit 11; another schema, mode, cluster key or lock artifact exit 21), the source
  run manifest check on the committed p15-10k-06 manifest and on copies with one defect each, the
  inverse lock verdict (`held` only for exactly the graph run; `free`, `other:<run>`, `invalid`),
  the default wait (88 minutes in course), and the outcome and result on synthetic
  `DescribeExecution` answers (recorded exit 6 in both key casings and on the TaskFailed path is
  exit 0, and its message says the loader requested its stored errors and points to the details
  or a "details unavailable" line, never that they were logged; `LOAD_COMPLETED` exit 0; inconsistent, unreadable, FAILED and garbage exit 70; RUNNING
  71). It reads, never runs, the bounded-pipeline script to check the wiring: the record keys of
  each kind, and the outputs, diagnostics and source-manifest gates and the inverse lock gate
  before the load-only `start-execution`, all before the job jar gate.
- `scripts/lib/stateful-gate.sh` (`test-stateful-gate-lib.sh`, Phase 15 work order 66, offline):
  deploy.sh gate 6 on synthetic plans. An image-only plan and the graph-reset procedure's first
  plan (protection off, in place) list no stateful deletion; its second plan lists the Neptune
  cluster, instance and both log groups. Pure deletions are listed too (work order 68): a Neptune
  cluster `["delete"]`, a DynamoDB table `["create","delete"]` and a deposed `["delete"]`, so
  narrowing `plan-summary.jq` to replacements fails the test. Four replacements are refused
  (exit 21) without `stateful_deletions_approved`, with a wrong or non-numeric count, with a
  count that is not a plain decimal 1-9999 (`010` against 8 deletions, a 20-digit value, `0`,
  `+4`, ` 4`, `4.0` and others), and from a non-interactive caller; they pass only with the exact
  count and an interactive caller. deploy.sh (read only)
  runs the gate before the evidence directory, the image push and `terraform apply`.
- `scripts/lib/x2-gate.sh` (`test-x2-gate-lib.sh`, Phase 15 work order 128, offline): the X2 gate
  of `cleanup.sh --execute`, on synthetic plans. The cleanup-mode plan may only lift protections:
  every change whose actions contain `delete` is refused (exit 80, nothing applied), except a
  replacement (`["delete","create"]` or `["create","delete"]`) of a managed, non-deposed
  `aws_ecs_task_definition`, which is tolerated and listed (`cleanup-mode-tolerated.txt`). ECS
  returns defaults the configuration omits (empty `capabilities.add`, `systemControls`,
  `volumesFrom`, `portMappings`; `hostPort` equal to the container port), so a re-plan of an
  unchanged stack can replace every task definition (ECS normalization drift, the refusal of the
  2026-11-27 cleanup run); a task definition holds no data and its old revision stays registered
  (`skip_destroy`). The test covers the observed plan (nine tolerated, nothing refused), a task
  definition delete-only, a deposed object and a non-managed entry (refused), replacements and
  deletes of Neptune, S3, DynamoDB, S3 Vectors and KMS resources (refused), mixes (the other type
  refused, the task definitions still listed), a task definition replacement whose `mode` is
  missing or null (refused: only `managed` is tolerated), and unreadable plans (failure, so the
  script exits 30): empty input, which `terraform show` exiting 0 with no output would produce,
  non-objects, an object without a string `format_version`, a `resource_changes` that is not an
  array, and more than one JSON value (work order 130). `cleanup.sh` (read only) classifies, prints the tolerated list through the CIDR filter, and
  refuses before the X2 apply.
- `test-terraform-neptune-load-only.sh` (Phase 15 work order 66):
  `infra/terraform/tests/neptune_load_only.tftest.hcl` passes with `course.tfvars` (6 runs: the
  load-only states and their isolation from every EMR, record, loader and embedding state, the
  inverse lock read and check, the derived run directory, the command equal to NeptuneLoad's, the
  outcome states, the narrow IAM lock read, the output; Neptune off; generation 2 renaming the
  cluster, instance, final snapshot, log groups, lock key and IAM conditions while the subnet
  group, parameter groups and security group stay; the protection lifted; generations 0 and 2.5
  refused). Static checks: the load-only task takes NeptuneLoad's task definition, command and the
  shared RunTask settings, and the variable defaults keep the deployed identifier and protection
  (the runs set both variables, so the test also passes after a human graph reset has put a later
  generation into `course.tfvars`). Eight mutations in private copies must each fail it
  (lock skipped, any holder accepted, a path to CreateCluster, a pipeline input with a mode, exit
  6 recorded as completed, another loader command, a writable lock grant, a suffixed default
  identifier).

They never execute a gated script. The fixtures are `.txt` files, never executable, and are only
read by the scanner.

`SC_T_API_HOSTNAME_LIB` and `SC_T_AWS_CALLS_LIB` are test-only overrides: each may name another
copy of the library under test, so a deliberately broken copy in a scratch directory can show that
the tests fail (mutation checks); the stub isolation still applies. An override is never
repository evidence:
- a test that uses one prints `!!! OVERRIDE ACTIVE` when it starts and in its summary line;
- `scripts/tests/run-script-tests.sh` refuses to run (exit 2) while either is set, even empty;
- `scripts/check.sh` unsets both, with a warning, before gate G9;
- `test-script-docs.sh` checks that `check.sh`'s list equals the harness's list
  (`SC_T_OVERRIDE_VARS` in `scripts/tests/lib/harness.sh`), that the unset runs before G9, and
  the runner's refusal.

# Phase 12, review report 06: code-reviewer (repair 11 step 11d: re-review of F1-F6, ExitCode check, vector-load)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 12 (reopened), repair 11, step 11d. Adversarial read-only re-review of the repairs for review-report-05: F1-F6, the ExitCode check, and the unrequested vector-load change.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- Read tool:
  - review-report-05, repair-11, agent-report-13/14/15;
  - infra/terraform/workflow.tf (all), locals.tf 110-339, iam.tf 1100-1227, foundation.tf 1-120, README.md 86-275;
  - scripts/run-bounded-pipeline.sh (all);
  - LoaderCommands.scala 120-443 and 560-669, LoaderCli.scala 28-45, NeptuneBulkLoad.scala 225-269, AwsDynamoStore.scala 60-119, VectorLoader.scala 100-169 and 298-455, VectorWriter.scala 75-344, MetricsLoader.scala 225-284 and 436-475;
  - EmbeddingCommands.scala 345-589;
  - EmbeddingCliSuite.scala 125-174 and 575-649, LoaderCliSuite.scala 404-463 and 834-877, LoadersSuite.scala 365-434.
- git diff on MetricsLoader, StorageComponents, VectorWriter, VectorLoader; git status on modules/storage.
- grep / sed -n:
  - common.sh (sc_record_field, sc_aws, sc_retry, sc_require_clean_tree), provenance.sh run_id check;
  - outputs.tf, the locals.tf table map, config.tf visibility checks, the course config;
  - TableDesigns, Repositories (ArtifactRegistry), DynamoStore (ImmutableWrites, WritePolicy), Batching, RunArtifacts put/locationOf, GraphAnalyticsPipeline run ID;
  - variables.tf defaults; plan.txt of the all-toggles plan (lock statements); plan and source mtimes;
  - consumers of the run-manifest schema, the record fields and start-execution; the constitution for stage-order references.
- One grep with a `*.tf` glob was refused by guard-dangerous, a false match on the D4 gated-script rule. I did not retry a variant and used the Read tool instead.

TEST RESULTS: not run (the reviewer is read-only). I rely on the `sbt check` output quoted in agent-report-15 (2374 passed / 0 failed / 5 ignored) and on the orchestrator's marker check. I did not observe either run.

VALIDATION RESULTS:
1. F1, verified.
   - State graph:
     - enable_neptune = false: NeptuneLoad and NeptuneLoadOptedIn are filtered out (workflow.tf:338, 346, 416), EmbedWorkExit exit 0 goes to PipelineSucceeded, and ValidateRunInput additionally requires `neptuneLoad == false` (workflow.tf:428-433).
     - enable_neptune = true: EmbedWorkExit exit 0 goes to NeptuneLoadOptedIn; true goes to NeptuneLoad, then NeptuneLoadExit, then PipelineSucceeded; false goes to PipelineSucceeded; Default goes to RunInputInvalid.
     - NeptuneLoad is last and is reached only on exit 0 of EmbedWork. ValidateRunInput is StartAt, before any EMR spend.
     - Every state is reachable in both variants.
   - Record field:
     - It is read from the HEAD blob of the committed, byte-identical record (sc_record_field, sc_require_tracked_file).
     - It is required and must be `true` or `false` (run-bounded-pipeline.sh:307-314).
     - It is sent as a JSON boolean (`--argjson`, :492-493).
     - `true` is refused when toggles.neptune is not true (:395-396).
   - Lock key derivation: identical to storage.
     - Script :402-414 does trim, lower-case, cut at the first '.' and applies regex `[a-z0-9][a-z0-9-]{0,62}`, the same as LoaderCommands.scala:152-157.
     - Endpoint: runtime_environment.SCHOLARCHAIN_NEPTUNE_ENDPOINT, cross-checked against neptune_endpoints.writer. Both are local.neptune_writer_endpoint (locals.tf:184, 204; outputs.tf:117). The pipeline tasks get the same value through pipeline_environment, and the config maps neptune.endpoint to that variable (course yaml:55).
     - Item key: `{artifactName: neptune-graph/<key>, version: CURRENT}` and holder attribute `runId` match TableDesigns.scala:254-257, Repositories.scala put/get, NeptuneBulkLoad.scala:231-264 and AwsDynamoStore (no key rewriting).
     - Table: SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE, cross-checked against dynamodb_tables["artifact-registry"].
     - The GetItem runs only after the account gate.
   - IAM (iam.tf:1191-1220), plan lines 1399-1430:
     - GetItem on the artifact-registry table ARN only, with `ForAllValues:StringEquals dynamodb:LeadingKeys = neptune-graph/scholarchain-course-graph`.
     - kms:Decrypt only, with kms:ViaService dynamodb.us-east-1.
     - Both statements exist only when enable_neptune.
     - The literal equals what the loader computes: aws_neptune_cluster.cluster_identifier = local.neptune_cluster_identifier = "${prefix}-graph" (neptune.tf:61), and the writer endpoint's first label is the cluster identifier.
     - The key policy delegates to IAM (foundation.tf:14-22).
     - The policy is minimal. Whether Decrypt alone suffices is UNVERIFIED; if it does not, the run fails closed with exit 40, as agent-report-14 says.
   - README "Neptune: one graph run per cluster":
     - Accurate on the lock, the CONFLICT ordering (files are written, then the lock is taken, then claims; NeptuneBulkLoad.scala:262-269), the opt-in, the reset and the race.
     - One gap, see N1 below.
2. ExitCode check, verified.
   - Every loader state stores its result at `$.lastTask` and goes to `<name>Exit`. Each rule is IsPresent, then IsNumeric, then NumericEquals, in an And per casing, joined by Or (workflow.tf:381-412).
   - exit 0 goes to next; any other numeric code goes to LoadStageFailed; no numeric code goes to TaskExitCodeMissing.
   - EmbedWorkExit adds exit 9 to EmbedWorkSessionsLeft (:626-634). The TaskFailed path (EmbedWorkExitCode, then EmbedWorkExited9) uses the same rules on `$.embedExit.task`.
   - `$.lastTask` is disjoint from what later states read: `$.records.*`, `$.attempt`, `$.neptuneLoad`, `$.embedLoop`, `$.cluster`.
   - Retry (AmazonECS.Unknown) and Catch (States.ALL to LoadStageFailed) are unchanged. The session counter is untouched.
3. F4 and F5, verified.
   - Guards: locals.tf:319-330. The default wait is 1200. config.tf:73 ties the config visibility to the variable.
   - Worst case recomputed by hand: 32700 s (545 min) for defaults and 35700 s (595 min) with Neptune. Adding 7 x (60+120) s of start-failure waits gives 36960 s = 616 min.
   - Should 616 block? No.
     - It needs every stage to run to just under its own bound (an EMR step that reaches its bound fails the run instead) plus RunTask capacity failures on all 7 ECS launches.
     - The overrun accrues only after TerminateCluster, so no EMR cost is at risk. The result is TIMED_OUT, which the pipeline-failed EventBridge rule alerts on.
     - The README discloses the exclusion (README:137-139).
     - Raising pipeline_timeout_minutes to 620 and --max-wait-minutes to 640 is a cheap optional hardening for the human to choose.
4. F6, verified (run-bounded-pipeline.sh:356-381).
   - C is the outputs image_tag and P is the record git_sha; both must be 40 hex, so neither can be read as an option.
   - C must exist locally (exit 11), and the diff is checked once for failure (exit 21).
   - NUL handling: the `-z` output is read with `read -r -d ''`.
   - Path matching: `case reports/* | docs/agent-runs/*` rejects `reports-x/...`, `docs/agent-runs-evil/...` and a bare `reports` file.
   - `--no-renames` and `-C` root are used, and `--name-only` invokes no textconv or external diff.
   - The diff is tree to tree (two-dot), not against the merge base. An empty diff passes.
5. F2, verified (EmbeddingCommands.scala:487-583).
   - A Left result sets stoppedBy to `backlog-unavailable:<code>`, so drained is false.
   - A retryable error gives exit 9 through backlogNote; any other error gives a failure with exit 5.
   - Precedence: failure, then reportFailure, then dead letters (exit 4), then exit 9.
   - Only the error code is printed. The suite asserts that no output line contains the account ID (EmbeddingCliSuite:213).
   - The test discriminates: the fake fails attributes only after an empty receive, and the THROTTLED, ACCESS_DENIED and readable cases are all asserted.
6. F3 and vector-load, verified.
   - metrics-load:
     - prepare makes no DynamoDB call and runs WritePolicy.check with the same item and the same NotExists condition that ImmutableWrites.put passes to putItem, so OVERSIZE equals the write-time result.
     - The gate comes before write (LoaderCommands.scala:392-397).
     - MetricsLoadPlan has a `private[loaders]` constructor. In Scala 3 that also restricts apply and copy.
   - vector-load:
     - The gate on decode rejects plus precheck comes before bind, text put, vector put or any ledger write (:621-626).
     - precheck never over-reports. Unit checks are the same `check` that admit uses. Document validation and locationOf are the same calls texts.put makes (RunArtifacts.scala:217-222). writer.precheck is the same function writeChecked applies to every record. OVERSIZE uses the same `wireBytes > payloadBudgetBytes` rule as Batching and is listed once per (index, key). Precheck is never larger than load's rejects, including for duplicate keys. When load would instead fail whole (bind CONFLICT, missing index), the old result was also a failure.
     - The refused path and the later run's rejects reports use identical records and detail strings, so the put-if-absent report stays consistent.
   - Tests: they assert writeCount 0, itemCount 0 and vectorWriteCount 0, and record-for-record equality between precheck and load.
   - Public contract: exit codes are unchanged; the summary fields `written` and `metricItemsPlanned` are additive. infra and scripts read only exit codes, and vector-load is not in the state machine.
7. Regressions: none found against review-report-05.
   - CLI flags, main classes, image C, the IAM loader role, cost (no new resources; plans show 270 and 329 adds, unchanged) and the exit-9 loop are intact.
   - run-manifest v4 has no consumers besides the script.
   - The constitution has no stage-order or record-format text that drifted.
   - Plans postdate the last workflow.tf edit (23:06:42, plans at 23:06:55 and 23:07:21).

VERDICT: APPROVE
There is no critical or major finding. One minor documentation finding remains.

FINDINGS: severity | file:line | failure input | expected impact | owning agent

N1. minor | infra/terraform/README.md:142-166 (also scripts/run-bounded-pipeline.sh:69-76) | The first opt-in run (`neptune_load: true`) fails at NeptuneLoad after the lock was taken.
- Failure input: the Neptune bulk-load job ends LOAD_FAILED (exit 6), polling exceeds --max-wait-seconds (exit 7), a status read fails (exit 5), or the execution's own timeout fires during NeptuneLoad (see item 3).
- Code path:
  - NeptuneBulkLoad.execute takes the put-if-absent lock before any claim or submission (NeptuneBulkLoad.scala:269), so the cluster now holds that graph run, possibly partially loaded.
  - The exit-7 text says "a rerun polls them again", but a rerun needs the same graph run ID, and the graph run ID includes the code version P (GraphAnalyticsPipeline.scala:134-141).
  - The documented procedure forces a new P for every run, because the clean tree counts untracked evidence (common.sh:65).
  - The pre-run gate refuses any held lock (run-bounded-pipeline.sh:432-434).
- Impact:
  - One failed opt-in consumes the cluster. The partial graph stays, and only the human-only destructive reset recovers it.
  - The README describes the lock only as held by "the first graph run it loads". It never warns that a failed load is not resumable through the pipeline, which the human should know before signing a `neptune_load: true` record.
  - The refusal message itself is actionable, so this is a documentation gap, not a correctness defect.
- Fix: add one bullet to the README Neptune section and the script header. A NeptuneLoad that fails after the lock (exit 5, 6, 7 or a timeout) leaves the cluster held by an incomplete graph; there is no pipeline resume; the recovery is the same human-approved reset.

ASSUMPTIONS:
- Step Functions evaluates And conditions left to right and stops at the first false one, so an IsPresent guard prevents a States.Runtime error on the other casing's missing path. This is the documented pattern that agent-report-14 cites. I could not open AWS documentation with my tools, so it is UNVERIFIED here and belongs to the Phase 14 first-run check.
- The rendered state-machine definition is "known after apply" in plan.txt. I verified it from the HCL and rely on agent-report-14's terraform console output for the state counts (34 and 31).

RISKS:
- agent-report-14 says anything other than exactly true or false is refused. That overstates the parser. sc_record_field (common.sh:111-116) captures up to the first whitespace or '#' and takes the first occurrence of the key. So `neptune_load: true pending review` reads as `true`, and a duplicated key resolves to the first line. This is the same parser every other record field uses, and the record is human-written and committed, so I do not raise it as a finding.
- Phase 14 first-run checks, carried forward and added:
  - the key casing of the .sync success output and the Cause key casing;
  - whether ECS .sync raises States.TaskFailed on a non-zero exit;
  - whether kms:Decrypt through DynamoDB alone suffices for the lock GetItem;
  - the get-item output when no item exists;
  - EMRFS `_$folder$` marker objects.
- The race between the lock check and NeptuneLoad is documented ("run one pipeline at a time"). Nothing enforces it.

MANUAL ACTION REQUIRED:
- The human decides whether to raise pipeline_timeout_minutes to 620 and --max-wait-minutes to 640 to cover the 616-minute start-retry case. It is optional and not blocking.
- The human signs plan checksums 62cbee54f4a809994cda9032759676ef556dc42bbe2b0647096c001c6dd135cd (defaults) and bd6938cb0b058ecd74693642c58f86652747856ba35a683c36414b5460f74655 (all toggles).
- The human approves the two conditional pipeline_operator statements (a security change).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes N1 to infra-engineer (documentation-only, infra/terraform/README.md and the script header), or the human accepts it as a known limitation. Then the human gate for Phase 12.
```

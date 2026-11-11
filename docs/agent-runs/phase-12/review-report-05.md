# Phase 12, review report 05: code-reviewer (step 7, full Phase 12 diff re-review)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 12 (reopened), step 7. Final adversarial read-only review of the whole Phase 12 working-tree change against HEAD 26e878b, before the human gate.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- git status --porcelain; git diff HEAD --stat; git ls-files --others --exclude-standard; git diff --stat (worktree vs index); git diff HEAD on modules/core, modules/hadoop/src/main, modules/rag/src/main, the storage S3Layout and name-index loader; git diff on build.sbt, outputs.tf, the bootstrap script, course.tfvars, smoke-test.sh, plan.sh.
- Read: workflow.tf; iam.tf (lines 1-540 and 660-1200); locals.tf; config.tf; compute.tf (1-260); network.tf (160-448); the emr.tf env/config objects; variables.tf (grep of every pipeline bound); README.md (85-124 and grep); infra/config/*; both EMR scripts; scripts/run-bounded-pipeline.sh, deploy.sh, cleanup.sh, smoke-test.sh (100-150) with the Read tool; LoaderCli.scala, LoaderCommands.scala, ErRunInput.scala, S3Layout.scala; EmbeddingCli.scala, EmbeddingCommands.scala, RetryingEmbedder.scala; RawLayout.scala; DeployConfig.scala; Dockerfile; LoaderCliSuite 371-460; agent-report-11 and -12, test-report-01, review-report-03, repair-05.
- grep/sed -n: the storage AWS SDK call sites; the Neptune graph lock (NeptuneBulkLoad.scala 145-265); the EmbeddingWorkerBounds caps; GraphAnalyticsJob output and its run manifest; PipelineDriver runId=/runDir= lines; the dblp sample DOCTYPEs; configHash uses; core Neptune endpoint validation.
- ls -l --time-style=full-iso on the constitution files and review-report-04.

TEST RESULTS: not run (the reviewer is read-only). I rely on the sbt check output quoted in agent-report-12 (2369 passed, 0 failed, 5 ignored) and test-report-01. I did not observe either run myself.

VALIDATION RESULTS:
- Constitution (D4): no change after review-report-04. That report was written at 16:41:47. The newest constitutional mtime is 16:21:12 (docs/agents.md); guard-dangerous.sh is 16:20:42, settings.json 16:16:04, the agent files 16:17. cleanup.sh's argument grammar (cleanup.sh:54-69) still matches the D4 dry-run form in docs/agents.md section 7. Consistent.
- Interface agreement between Terraform/Step Functions and the CLIs: verified.
  - Main classes: compute.tf:179-181 and workflow.tf:275-276 match LoaderCli.scala:384 and EmbeddingCli.scala:341.
  - Subcommands and flag names: every flag in workflow.tf:278-312 is in the flag sets at LoaderCommands.scala:132, 345, 418 and EmbeddingCommands.scala:124, 368. Every Terraform default and validation range sits inside the CLI caps (EmbeddingWork.scala:199, 305-306; ResearcherNameIndexLoader.scala:75).
  - `--code-version` is var.image_tag, which variables.tf:376 constrains to 40 hex, as GitSha.isValid requires.
  - Exit codes: any non-zero exit goes to LoadStageFailed; exit 9 goes to the rerun loop.
- Run directories:
  - The stage script writes `s3://<curated>/curated/entity-resolution/run=<id>/` and `s3://<graph>/graph/spark-graph-analytics/run=<id>/`, both with a trailing slash (scholarchain-stage.sh:134-139, 148-169).
  - These match the CheckStageRecords patterns (workflow.tf:500, 504) and S3Layout.parseRunPrefix (S3Layout.scala:150-166).
  - Spark's PipelineStage is spark-graph-analytics (GraphAnalyticsPipeline.scala:110).
- Stage-record v2: the keys the state machine reads (schemaVersion, status, runId, runDirectory) are exactly the keys printf writes (scholarchain-stage.sh:89).
- IAM:
  - Loader role: every SDK call (S3 Get/Head/Put/ListObjectsV2 with run-directory prefixes, DynamoDB Get/Put/Query, SQS batch send/receive/delete/attributes, S3 Vectors GetIndex/GetVectors/PutVectors, Bedrock Titan, Neptune loader) is covered by iam.tf:395-516, and nothing broader.
  - pipeline_states: covers RunTask, StopTask, DescribeTasks, TagResource with ecs:CreateAction, PassRole and the ECS events rule.
  - emr_ec2: reads raw `<ds>/snapshot_date=*/*` and writes reports/*.
  - Bedrock: the profile ARN plus the destination-Region foundation models, conditioned on bedrock:InferenceProfileArn (iam.tf:239-269).
- Config agreement:
  - The 33 placeholders, Terraform pipeline_environment, DeployConfig.dummyValues and local-pipeline.env.example (30 entries, plus 3 the script sets) agree.
  - The DTD directory is derived from hadoop.snapshots.dblp in Terraform (locals.tf:221), in local mode (run-bounded-pipeline.sh:221-227) and implicitly on EMR. RawLayout.resolve requires it to equal the dblp snapshot prefix, and the trailing slash is ignored (RawLayout.scala:152-169, 259-268).
  - The core glob rules (HadoopConfig.scala globProblem) and Hadoop's RawLayout.checkGlob are equivalent.
- D1 and the build check:
  - The image copies the file from the deploy-config context. dockerLocal compares sha256, owner and mode in the image (build.sbt dockerBuildLocal).
  - checkDeployConfig loads through core's real ConfigLoader and six readers. The self-test cases are anchored on key names.
  - I found no way for it to pass with the wrong file in an image built by dockerLocal.
- review-report-03 M3 closure claim: TRUE.
  - Cloud mode refuses --config (run-bounded-pipeline.sh:274-275).
  - The committed file must equal outputs pipeline_config.sha256, and its key must carry that checksum (:320-329).
  - The outputs file is bound to the record by checksum.
  - The bootstrap re-verifies the downloaded checksum (install-scholarchain.sh:38-39, 68-71).
- Cost: nothing standing was added. The new resources are task definitions, log groups, a security group and its rules, an S3 object and a terraform_data. The worst case is 525 minutes, under the 600-minute timeout (workflow.tf:238-247; locals.tf:312-315).

VERDICT: REQUEST_CHANGES
One major finding (F1) is unresolved. The rest are minor.

FINDINGS: severity | file:line | failure input | expected impact | owning agent

F1. major | infra/terraform/workflow.tf:316-318 (NameIndexLoad -> NeptuneLoad -> EmbedEnqueue), with modules/storage/src/main/scala/scholarchain/storage/neptune/NeptuneBulkLoad.scala:153-157, 237-259 and scripts/run-bounded-pipeline.sh:68-71, 297-298 | With enable_neptune = true (the all-toggles plan), every cloud run after the first one fails at NeptuneLoad.
- Failure input: a second cloud run with Neptune enabled.
  - Every run needs a new commit P, because the previous run's evidence must be committed for the clean-tree and approved-commit gates.
  - P is the Spark code version (GraphAnalyticsPipeline.scala:134-141), so each run has a new graph run ID.
  - The cluster's graph lock is a put-if-absent ArtifactRegistry item that one graph run holds forever ("Replacing a graph needs a human-approved reset, which this code never performs").
  - So neptune-load returns CONFLICT, which is exit 8 (LoaderCli.scala:78, 54).
- Impact:
  - The execution fails at LoadStageFailed after the full EMR spend (about USD 4 per run).
  - EmbedEnqueue and EmbedWork never run, because they come after NeptuneLoad. Embeddings for the new graph are silently skipped.
  - Recovery needs a destructive Neptune reset (human-only data destruction) that has no runbook.
  - The README stage diagram (README.md:92-97) and agent-report-11 do not mention it.
- Fix (any of):
  - Move NeptuneLoad after EmbedWork, so the other stages complete.
  - Add a run-bounded-pipeline gate that refuses (or makes NeptuneLoad explicit opt-in through the record) when the cluster already holds a graph run.
  - At minimum, document in the README the one-graph-per-cluster limit and the human-approved reset needed before a second Neptune run.

F2. minor | modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCommands.scala:477-492, 504 | embed-work reports drained (exit 0) when the queue-count check fails.
- Failure input: after a receive comes back empty, GetQueueAttributes fails after retries (throttling, an endpoint outage, AccessDenied after an IAM drift).
- Code path: backlog becomes "unavailable: <code>". stoppedBy stays "queue-drained", so drained = true and the session exits 0.
- Impact:
  - The pipeline reports PipelineSucceeded while messages are still in flight (for example, left for redelivery after Bedrock transient failures).
  - That is a false success in the audit trail. The doc comment at :351-352 promises exit 0 only when the counts show nothing visible, in flight or delayed.
  - No test covers this path; EmbeddingCliSuite covers only the messages-in-flight case at :459.
- Fix: treat unavailable counts as not drained (exit 9, or exit 5 for a store failure), and add a feature test with an attributes failure.

F3. minor | modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCommands.scala:369-393 (asserted by LoaderCliSuite.scala:405-415) | metrics-load writes to DynamoDB before applying --max-rejects.
- Failure input: one researcher-metrics row without provenance, with --max-rejects 0 (the pipeline default).
- Impact:
  - Valid metric items and the immutable top-K ranking items for that graph run are written (computed without the rejected row), and then the stage fails with exit 4.
  - A failed run leaves permanent, incomplete ranking items behind.
  - This is inconsistent with neptune-load, name-index-load and vector-load, which refuse before any write (LoaderCommands.scala:257-266, 489-493, 579-583).
- Fix: gate on the build or validation rejects before ctx.components.loadMetrics writes, or document why partial writes are acceptable here.

F4. minor | infra/terraform/workflow.tf:545-553 with variables.tf:787-796 (retry wait 600) and 820-824 (embedding visibility 1200) | The embed-work rerun after "messages-in-flight" is predictably a no-op.
- Failure input: a session exits 9 because messages it left for redelivery are still invisible.
- Impact:
  - The next session starts about 660 s later, while those messages stay invisible until about 1200 s after their receive. That session sees an empty queue, finds in-flight messages and exits 9 again.
  - Of the 3 sessions, effectively one retry remains. A second transient failure then ends in EmbeddingIncomplete, and each wasted session still pays Fargate start-up.
- Fix: default embed_work_retry_wait_seconds to at least the visibility timeout, or add a toggle guard requiring it.

F5. minor | infra/terraform/variables.tf:688-697 versus LoaderCommands.scala:146-148 | The rule poll interval <= max wait is not enforced at plan time.
- Failure input: neptune_load_max_wait_seconds = 60 with neptune_load_poll_interval_seconds = 120. Both pass their own validations.
- Impact: neptune-load exits 2 (usage) only at run time, after the EMR spend.
- Fix: add a toggle guard in locals.tf.

F6. minor (deferred M2, now broader) | infra/terraform/compute.tf:224 and workflow.tf:296-301 (loaders run image C) versus run-bounded-pipeline.sh:297 (job jars at P); README.md:218-219 | The claim that P and C differ only by evidence and records is still unenforced, and the new stages widen what can break.
- Failure input: P contains a change to a Spark or ER output contract that was never deployed.
- Impact: the loader and embedding CLIs from image C now consume outputs written by P's jars. A schema drift fails after billing (exit 4), and stage records claim P.
- Fix: unchanged from review-report-03 M2. Refuse when `git diff --name-only C P` touches anything outside reports/** and docs/agent-runs/**.

Not findings:
- I checked and found correct: S3Layout raw prefix "" (it has no production callers), RawLayout boundary and provenance checks, the NormalizeJob mapper provenance check, RetryingEmbedder, RagRun.manifest, ErRunReader, intrinsic quoting in States.Array and States.Format, and the stage-script input validation.
- The Docker and DeployConfig rules hold.
- I found no secret handling regressions.

ASSUMPTIONS:
- An ECS runTask.sync whose essential container exits non-zero raises States.TaskFailed, with the task description JSON as the Cause. If it does not, every loader failure would fall through to PipelineSucceeded. This is UNVERIFIED; I could not consult AWS documentation with my tools, and agent-report-11 also flags it.
- A defensive option for infra-engineer: check Containers[0].ExitCode in the success output of every RunTask state.
- The Step Functions Cause key casing (workflow.tf:342-347) is UNVERIFIED too.
- Whether EMRFS `_$folder$` marker objects appear inside the run directories (they would trip the UnlistedFile checks) is UNVERIFIED for the chosen EMR release.

RISKS:
- agent-report-12 says scripts/deploy.sh calls `sbt dockerLocal`. It does not: deploy.sh:193 only requires a local image `scholarchain-services:<C>`. An image built some other way under that tag skips the in-image sha256 check. This is an inaccurate claim in an agent report, not in the product.
- The bootstrap's config-key environment grammar (install-scholarchain.sh:38, 2-12 characters) is narrower than sc_validate_env_name (up to 32 characters). Only `course` exists today.
- run-bounded-pipeline's fixed default --max-wait-minutes 620 (:159) is below the allowed pipeline_timeout_minutes maximum of 720.

MANUAL ACTION REQUIRED: none from the reviewer. Before signing the all-toggles plan, the human should decide how F1 is handled.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes F1, F4, F5 and F6 to infra-engineer, F2 to rag-engineer and F3 to storage-engineer. I re-review after the repairs. Phase-14 first-run checks to add: ECS .sync non-zero exit behaviour, the Cause key casing, and EMRFS marker objects in the run directories.
```

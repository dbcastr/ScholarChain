# Phase 14 agent reports 08-86 and human decisions (condensed)

Assembled by the orchestrator on 2026-11-19 from the separate files agent-report-08.md to
agent-report-86.md, decision-*.md and human-*.md. Each source is reproduced verbatim, in order,
after a marker line naming the original file. Reports 01-07 stay in their own committed files.
Human approval records (plan-approval-*.md, pipeline-approval-*.md) stay separate because the
deploy and pipeline scripts read them by path.

Contents: Part 1, human decisions and human-run diagnostics; Part 2, agent reports 08-86.

# Part 1: Human decisions and human-run diagnostics

---

<!-- source: decision-keep-partial.md -->

# Human decision after the failed deploy 1 (recorded by the orchestrator, 2026-11-15)

Options presented: (a) keep the ~180 partially applied resources while infra-engineer fixes the tag values, then re-plan, re-approve and redeploy; (b) clean up first.
Human reply, verbatim: "Lets keep the partial infrastructure".
Recorded as option (a). The NAT gateway keeps billing (about USD 1.20/day) until the redeploy or a later NAT-off change.

---

<!-- source: decision-emr-option-a.md -->

# Human decision on the EMR release (recorded by the orchestrator, 2026-11-17)

Question: accept option A (keep emr-spark-8.1.0 with Applications = [Spark] only; Hadoop/YARN/MapReduce present as base components per the release component table, explicitly UNVERIFIED in AWS wording; first HadoopStage is the empirical test) plus the repair 14 security changes (KMS key-policy StepFunctionsLogDelivery, execution-role StateMachineLogDeliveryEncryption, VPC managed-policy tag).
Human reply, verbatim: "Yes we should go with option A".
Recorded as acceptance of option A and the listed security changes, subject to code review of repair 15 and human sign-off of the S3-backend plan checksum.

---

<!-- source: decision-accept-scan-later.md -->

# Human decision after the redeploy (recorded by the orchestrator, 2026-11-15)

Human reply, verbatim: "accept and fix the scan for deploy 2".
Recorded as: accept the applied infrastructure (plan 18dd707b, 101 added) with smoke check R2:scan unresolved; route the image-scan fix (build-engineer packaging, infra-engineer smoke-test R2:scan and ECR scanning in Terraform) for C2 / deploy 2.

---

<!-- source: decision-orcid-deferred.md -->

# Human decision on ORCID (recorded by the orchestrator, 2026-11-16)

Human reply, verbatim: "Lets focus about ORCID after we finalize and put more data to our pipeline."
Recorded as: the Phase 14 bounded pipeline run ingests DBLP, OpenAlex, Crossref and OpenCitations samples only (course config orcidSummaries: [] unchanged). Enabling ORCID (bounded samples are plain XML; only the full ORCID tar.gz is unreadable) is deferred to the larger-data work after Phase 14.

---

<!-- source: human-stderr-p14-sample-05.md -->

# Phase 14: p14-sample-05 step stderr, supplied by the human (decrypted with the human's credentials)

Received 2026-11-17. Source: s3://scholarchain-course-logs-577638354140/logs/emr/j-07194472L2U9ITNWXK21/steps/s-0012311EHWWP6CHIFDB/stderr.gz

Key lines:
- Exception in thread "main" java.lang.NoClassDefFoundError: software/amazon/awssdk/core/exception/SdkException
- Call path: org.apache.hadoop.conf.Configuration.getClassByName <- FileSystem.getFileSystemClass(FileSystem.java:3624) <- FileSystem.createFileSystem <- Path.getFileSystem <- scholarchain.hadoop.pipeline.PipelineDriver$.expandInputs(PipelineDriver.scala:203) <- PipelineDriver.run(:131) <- PipelineTool.run(:723) <- ToolRunner.run <- PipelineDriver.main(:711)
- Caused by: java.lang.ClassNotFoundException: software.amazon.awssdk.core.exception.SdkException (AppClassLoader)
- The wrapper: "ERROR [scholarchain-stage] hadoop stage failed (PipelineDriver exited non-zero; ...) rerun the pipeline with a new --attempt"; "Command exiting with ret '4'"

Interpretation: resolving the FileSystem class for the input path's scheme loads a class that needs the AWS SDK v2. The SDK is not on the `hadoop` launcher's classpath on emr-spark-8.1.0.

---

<!-- source: human-logs-p14-sample-06.md -->

# Phase 14: p14-sample-06 logs supplied by the human (decrypted with the human's credentials)

Received 2026-11-18.

## ER step stderr
Source: s3://scholarchain-course-logs-577638354140/logs/emr/j-0671282178RN1V9FG1DX/steps/s-10034781HC4XC55UY2G2/stderr.gz
- "Error: A JNI error has occurred, please check your installation and try again"
- "java.lang.UnsupportedClassVersionError: scholarchain/er/pipeline/ResolveCli has been compiled by a more recent version of the Java Runtime (class file version 61.0), this version of the Java Runtime only recognizes class file versions up to 52.0"
- The stack shows sun.launcher.LauncherHelper.checkAndLoadMain, a Java 8 launcher.
- "ERROR [scholarchain-stage] entity-resolution stage failed"; "Command exiting with ret '4'"

Interpretation: the wrapper's plain `java -cp entity-resolution.jar` resolves to Java 8 on the emr-spark-8.1.0 node. The jar is Java 17 (class file 61). The `hadoop` launcher, which ran the Hadoop stage successfully, uses a Java 17 JAVA_HOME.

## Hadoop pipeline-report.json (run-da3e89fa...)
- dblpRecordBoundary: truncatedRecords 0, oversizeRecords 0, escalation "none".
- rejectReconciliation: emitted 12, written 12, reconciled true.
- normalize:
  - input records: dblp 30 (21 accepted, 9 rejected: 6 unsupported, 3 missing field, 1 invalid identifier), crossref 11, openalex 19, opencitations 134;
  - written: works 42, mentions 85, citations 134, profiles 2, institutions 12, topics 32, venues 12, rejects 12.
- identifiers: 178 input records, 23 groups.
- blocking: 42 input records, 102 blocks, 163 candidate drafts.
- candidates: 163 input records, 86 researcher match candidates.
- teams: 42 input records, 21 teams, 92 emitted pairs, 1 large team (11-20).
- stats: maxTeamSize 12; largestBlock 7. The witnesses include synthetic sample DOIs (doi:10.5555/scholarchain-synthetic.*).

---

<!-- source: human-diagnostic-query-01.md -->

# Phase 14 human diagnostic query 01 (deploy 3, 539dba9 :11)

Run by the human on 2026-11-19 from the session terminal (`!` prefix; key from the environment, not printed). One POST /v1/query, SYNC, timeoutMs 20000, the smoke question.

Result:
- queryId qry-8fb95a07-ce6e-4551-8054-bc14f5b41021, abstained true, 0 claims.
- Summary: "Answer synthesis failed closed (SYNTHESIS_FAILED): DEADLINE_EXCEEDED: no retry after attempt 2 (1586 ms left before the workflow deadline, the attempt took 6621 ms); NOT_A_JSON_OBJECT: the reply must be exactly one JSON object"

Reading: the model reply, trimmed, does not both start with "{" and end with "}" (ModelPort.checkReply), on both attempts. Most likely a markdown code fence or prose around the JSON. The raw reply is not recorded anywhere.

---

<!-- source: human-diagnostic-query-02.md -->

# Phase 14 human diagnostic query 02 (deploy 4 stored answer, idempotent replay)

Run by the human on 2026-11-19 (`!` prefix; key from the environment, not printed). Idempotent replay of the deploy-4 smoke request (Idempotency-Key smoke-f54ce9e35303-20261119T041312Z-2918363, identical body), served from the stored record; no model call.

Result: queryId qry-be422860-0573-4628-95b8-0b4c60829d15 (the deploy-4 smoke query), abstained true.
Summary (truncated by the service at its length bound): "Answer synthesis failed closed (SYNTHESIS_FAILED): DEADLINE_EXCEEDED: no retry after attempt 1 (6086 ms left before the workflow deadline, the attempt took 7153 ms); SCHEMA: $.claims[0].assertions[0]: unexpected field researcherId; SCHEMA: $.claims[1].assertions[0]: unexpected field researcherId; SCHEMA: $.claims[2].assertions[0]: unexpected field r"

Reading: the reply passed the shape check (repair 34 works) and was rejected by output-v2 schema validation because each ranking assertion used a field `researcherId` (singular) instead of the schema's `researcherIds` array. No retry: 6086 ms left, last attempt 7153 ms.

---

<!-- source: human-diagnostic-query-03.md -->

# Phase 14 human diagnostic query 03 (deploy 5 stored answer, idempotent replay)

Run by the human on 2026-11-19 (`!` prefix; key from the environment, not printed). Idempotent replay of the deploy-5 smoke request (Idempotency-Key smoke-eff5f23a9e4b-20261119T062909Z-3402693, identical body), served from the stored record; no model call.

Result: queryId qry-87aa294e-fd9e-4a6d-8dca-66898654e36c, abstained false, 5 claims, each VERIFIED and citing 1 evidence ID:
1. sc-researcher:er-policy-v2:db36d71dabef4144adc4cbcb5548654b65d232d76ecbc501316638b91f3f55b0 ranks 1 with 13 distinct coauthors in 2015-2026.
2. orcid:0000-0000-0000-001X ranks 2 with 11 distinct coauthors in 2015-2026.
3. orcid:0000-0000-0000-0028 ranks 3 with 11 distinct coauthors in 2015-2026.
4. orcid:0000-0000-0000-0036 ranks 4 with 11 distinct coauthors in 2015-2026.
5. sc-researcher:er-policy-v2:017f01b41a8007c24c434410640aa6c1e9ce2cc31e9e9c212b289332ce0eb34d ranks 5 with 11 distinct coauthors in 2015-2026.

The ORCID identifiers are synthetic sample-data values (0000-0000-0000-00xx), not real people's ORCIDs.

# Part 2: Agent reports 08-86

---

<!-- source: agent-report-08.md -->

# Phase 14 agent report 08: infra-engineer (work order 04, deployable plan)

Received by the orchestrator on 2026-11-15. Kept outside the repository until deployment ends (the tree must stay clean for deploy.sh); to be copied into docs/agent-runs/phase-14/ for the human-gate commit.

Orchestrator verification (read-only, after the report):
- plan.sha256 and `sha256sum plan.tfplan` in 20261115T191558Z-defaults both give f4519b73d15fce5124314d4437d01797a98c773a7b2532256639b366d732961f.
- metadata.json: git_sha c5b5694d50246826c98b703907bf625815adf936, tree_dirty false, account 577638354140, us-east-1, backend s3, variant defaults.
- summary.json: add 280, change 0, destroy 0, replace 0.
- Local image scholarchain-services:c5b5694d50246826c98b703907bf625815adf936 exists (created 2026-11-15 13:13 local), as deploy.sh requires.
- Working tree clean.

Report summary (full text was delivered by hand-back; key fields):
- STATUS COMPLETE. Two runs of `scripts/plan.sh --env course`:
  - 20261115T191517Z-defaults, checksum f6d1e6c0..., tree_dirty true (orchestrator file briefly untracked). NOT FOR APPROVAL.
  - 20261115T191558Z-defaults, checksum f4519b73d15fce5124314d4437d01797a98c773a7b2532256639b366d732961f, clean. FOR APPROVAL.
- 280/0/0/0; 40 stateful actions, all create; IAM 32 creates (15 roles, 15 inline policies, 1 attachment, 1 instance profile); high-cost: aws_nat_gateway.main[0] only.
- ACM certificate for api.scholarchaindcast24.click with one validation record in zone Z0575830390C9CIRGE45K; the zone is a data source only; no ALB alias (ingress off).
- NAT on; no aws_lb, no aws_ecs_service; allowlist <allowed client CIDR> on tcp 443.
- Identical resource address list to the reviewed local plan (b8e614c); only the image_tag output differs.
- Cost (list prices from memory, unverified live): NAT + EIP about USD 1.20/day; total idle about USD 1.30/day, about 40/month. Suggested cost_bound_usd 20 (about 14 days).
- Risks: NAT left on all month exceeds the USD 25 budget; ACM validation can wait up to 30 min; approve by checksum, not by latest directory.

---

<!-- source: agent-report-09.md -->

# Phase 14 agent report 09: deploy-engineer (deploy 1, FAILED)

Received by the orchestrator on 2026-11-15. Held outside the repository; copy into docs/agent-runs/phase-14/ for the human-gate commit.

Orchestrator verification (read-only):
- reports/deployments/20261115T194642Z-c5b5694d5024/apply.log has 7 `InvalidTag: The TagValue you have provided is invalid` errors, one CreateBucket per data bucket (curated, artifacts, logs, rag, raw, reports, graph).
- infra/terraform/locals.tf:35-41 purpose values contain `(`, `)`, `,`, `<`, `>`; data_lake.tf:17 puts them in the Purpose tag.
- Tree now has the untracked deploy evidence (reports/deployments/20261115T194642Z-c5b5694d5024/, reports/releases/20261115T194642Z-c5b5694d5024.md).

Key fields of the report:
- STATUS FAILED. deploy.sh exit 30, "terraform apply failed (exit 1)". deployment.json result APPLY_FAILED, imageDigest null.
- Gates 1-5 passed (clean tree, plan metadata, checksum, approval and commit binding, account and Region).
- Partial apply: about 180 of 280 resources created, including VPC networking, NAT gateway nat-07e966224cd244bbd (billing) with EIP eipalloc-03980eb77650dd70b, S3 and DynamoDB gateway endpoints, ACM certificate arn:aws:acm:us-east-1:577638354140:certificate/465e0d60-fce6-4a5b-9acb-dd46e1de3176 ISSUED with its validation CNAME, ECS cluster, ECR repository scholarchain/course/services (empty), KMS key, 8 DynamoDB tables, S3 Vectors bucket and 5 indexes, SQS, SNS, budget, 15 IAM roles, the secret (metadata), log groups, metric filters, 5 alarms, the service-rollback state machine, the access-logs bucket.
- Not created: the 7 data buckets and everything depending on them, including the pipeline state machine.
- No image pushed; no smoke test; no rollback (no rollback target on a first deployment; rollback.sh only covers ECS revisions).
- The approved plan f4519b73 is now stale. A fresh plan, approval and deploy are required.
- Cosmetic residual: sc_record_field (scripts/lib/common.sh:123) keeps only the first token, so deploy.sh logged "approved by Daniel". No gate compares it.
- BLOCKED-ON infra-engineer (tag fix), then the human (new approval; keep-or-clean decision).

---

<!-- source: agent-report-10.md -->

# Phase 14 agent report 10: infra-engineer (repair 05, invalid tag values)

Received 2026-11-15. Held outside the repository until deployment ends.

Key fields:
- STATUS COMPLETE. Files: new infra/terraform/tags.tf (local.tag_audit over default tags, EMR RunJobFlow tags and 34 tagged resource blocks; terraform_data.tag_guards precondition fails the plan on any violation), new infra/terraform/tests/tags.tftest.hcl (mocked provider; 1 pass case, 6 must-fail cases), new scripts/tests/test-terraform-tags.sh (G9: coverage scan T1, terraform test T2, mutation T3). Modified: locals.tf (7 purpose strings + comment), both READMEs (one entry each).
- Audit: 36 tag assignments; only the 7 Purpose values were invalid. Guard uses the DynamoDB charset (no `@`), refuses aws: prefixes, length limits, 50 tags.
- Evidence: before-fix mocked plan shows exactly the 7 failing buckets; real-provider mutation plan exit 30 with no checksum written; after fix 7/7 test cases pass for both tfvars sets; test-terraform-tags 11/0.
- check.sh 11/11 PASS, target/check/20261115T201155Z-9a492dcc51cd (sbt check included). checkov 803 passed, 0 failed, 29 skipped.
- Review plans (local backend): defaults 281/0/0/0 (b38d1691...), all toggles 334/0/0/0 (71f67c2e...).
- Expected deployable plan against S3 state: about 101 creates, 0 change/destroy/replace (63 bucket resources, 12 IAM role policies, 9 task definitions, 8 event rules/targets, 4 S3 objects, pipeline state machine, pipeline_failed alarm, dashboard, config_guards, tag_guards).
- Risks: coverage scan is pattern-based, top-level *.tf only; bootstrap module not guarded; a failed mutation plan directory 20261115T201027Z-defaults (no checksum) left in the Git-ignored plans folder.
- Human approval points: accept the stricter no-`@` tag rule; new plan sign-off; do not reuse f4519b73.

---

<!-- source: agent-report-11.md -->

# Phase 14 agent report 11: infra-engineer (repair 06, review-08 findings 1-4)

Received 2026-11-15. Held outside the repository until deployment ends.

- STATUS COMPLETE. F1: allowlist copy (infra/terraform/*.tf, lock, tests, environments, infra/config yaml, infra/emr bootstrap/steps), fail-closed exit 10 on tfstate/tfplan/backends s3.hcl/.terraform; T2a asserts the copy equals the allowlist. F2: tag_count_limits { aws_s3_object = 10 }, default 50; the 4 S3 objects audited. F3: 10 new tftest runs (17 total) for key charset/empty/129/aws: prefix and count limits; mutations M1-M3 in scratch copies fail as expected. F4: cache selection (caller TF_PLUGIN_CACHE_DIR, repository cache only if it matches the lock h1 hash, else private cache under SC_T_TMP), CHECKPOINT_DISABLE=1, T0 section; wording in check.sh (headers and G9 label only), run-script-tests.sh header, scripts/README.md.
- New test-only root variable tag_guard_probes (keys must look like aws_x.probe_y; can only add violations).
- check.sh 11/11 PASS, target/check/20261115T205738Z-9a492dcc51cd. test-terraform-tags 18/0; tftest 17/17 for both tfvars sets. checkov 803/0/29.
- Review plan (local) defaults 281/0/0/0, d9a9470f..., 20261115T205940Z-defaults.
- Notes: backends/course.s3.hcl is tracked (the review called it ignored); README tags row not updated for count limits; checkov count difference vs earlier records (764 -> 803) not traced.

---

<!-- source: agent-report-12.md -->

# Phase 14 agent report 12: infra-engineer (repair 07, review-09 minor findings)

Received 2026-11-15. Held outside the repository until deployment ends.

- STATUS COMPLETE. dir_h1 in scripts/tests/test-terraform-tags.sh (lines 52-70) decodes the hex digest with bash `printf '%b'` and `\xHH` escapes instead of xxd; digest validated against ^[0-9a-f]{64}$. infra/terraform/README.md tags.tf row now states the count rule (10 per S3 object, 50 otherwise) and describes tag_guard_probes as test-only.
- Evidence: 2000 random + edge digests identical to the old decoder; test passes 18/0 with xxd removed from PATH and still accepts the repository cache; computed h1:v8OGTOUuY1sbRr4VDjYW7ypqV5NBB1cosUY5LrcwqTs= matches the lock file.
- check.sh 11/11 PASS, target/check/20261115T213058Z-9a492dcc51cd. No Terraform change, no plan.

---

<!-- source: agent-report-13.md -->

# Phase 14 agent report 13: infra-engineer (work order 05, deployable plan for the redeploy)

Received 2026-11-15. Held outside the repository until deployment ends.

Orchestrator verification (read-only): plan.sha256 = sha256sum plan.tfplan = 18dd707bbaebf264ea900d60dfdadf49d6a45ba3ef29db7be63dcba56cdc4be0; metadata git_sha 2c20dbd8335191f45b2bab41834b529021f8aafa, tree_dirty false, account 577638354140, us-east-1, s3, defaults; summary 101/0/0/0; plan.txt has 0 "updated in-place", "must be replaced" or "will be destroyed" lines. Local image scholarchain-services:2c20dbd... NOT present at the time of verification (only c5b5694 and older).

Key fields: directory infra/terraform/.terraform/plans/course/20261115T215425Z-defaults; "Plan: 101 to add, 0 to change, 0 to destroy."; 7 stateful creates (data buckets), no stateful deletions or replacements; 12 aws_iam_role_policy creates (JSON known after apply; review in source); no high-cost creations; addresses match the predicted 101 exactly; 180 refreshed; informational "changed outside of Terraform" on 4 SQS queues explained as computed attributes from separate policy resources (0 change). Tag guard passed. Cost: idle about USD 1.25-1.35/day; cost_bound_usd 20 still fits for about 14 days; dashboard billing UNVERIFIED.

---

<!-- source: agent-report-14.md -->

# Phase 14 agent report 14: deploy-engineer (redeploy, plan 18dd707b)

Received 2026-11-15. Held outside the repository.

Orchestrator verification: apply.log:277 "Apply complete! Resources: 101 added, 0 changed, 0 destroyed."; deployment.json result VERIFICATION_FAILED_NO_ROLLBACK_TARGET, imageDigest sha256:34d7ea50a14256cadc697db9249998612160f5d3f567dfbbdd5eaa2321cfa001; smoke-test.json R2:scan passed=false "CRITICAL findings: unknown".

Key fields:
- deploy.sh exit 50; gates 1-5 passed; image pushed before the apply; 101 resources applied; evidence reports/deployments/20261115T233002Z-2c20dbd83351/.
- Smoke: 38 PASS, 1 FAIL (R2:scan); HTTP checks skipped (services and ingress off).
- R2:scan cause (read-only): the tag is an OCI image index (image b2e01acc... plus a Docker attestation manifest 63d81baa...); DescribeImageScanFindings ScanNotFoundException for all; repository scanOnPush true; registry scanning BASIC with empty rules. Why no scan started is UNVERIFIED. The check also reads results about a minute after push and would fail on IN_PROGRESS.
- Task definitions revision 1 for the 6 services and 3 pipeline tasks; no running services. All 7 data buckets exist; 6 alarms OK.
- Outputs: raw scholarchain-course-raw-577638354140; artifacts scholarchain-course-artifacts-577638354140; ECR 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services; pipeline state machine arn:aws:states:us-east-1:577638354140:stateMachine:scholarchain-course-pipeline; certificate 465e0d60-...; NAT on.
- No rollback (first deployment). Docker warned that ECR credentials are stored unencrypted in the user's Docker config.
- Owners for the fix: infra-engineer (smoke-test.sh R2:scan; explicit ECR scanning config in Terraform), build-engineer (packaging: single-platform image without attestation).

---

<!-- source: agent-report-15.md -->

# Phase 14 agent report 15: build-engineer (work order 06, single-platform image)

Received 2026-11-15. Held outside the repository.

- STATUS COMPLETE. project/DeployConfig.scala rule 6 (imageOutputArgs --platform linux/amd64 --provenance=false --sbom=false; dockerBuildCommand; checkBuildCommand; checkImageInspect/inspectFormat; checkEcsPlatform reading infra/terraform/*.tf for LINUX/X86_64; self-test cases 15/14/6). build.sbt dockerBuildLocal uses the command builder, refuses on check failures, inspects the built image and fails on an index/unknown shape.
- Probe: defaults produce an OCI index; with the flags, a single OCI image manifest.
- sbt check exit 0 (log in scratchpad check.log); sbt dockerLocal exit 0 after last edit: scholarchain-services:d43447b...-dirty, single manifest sha256:f6d782ed..., linux/amd64.
- Risks: checkEcsPlatform couples sbt check to infra-engineer's Terraform (read only); sbt check read infra-engineer's in-progress tree; rebuild from a clean tree after commit; confirm ECR media type and scan after the next push.

---

<!-- source: agent-report-16.md -->

# Phase 14 agent report 16: infra-engineer (repair 08, R2:scan and ECR scanning)

Received 2026-11-16. Held outside the repository.

- Root cause corrected (read-only aws-mcp): the image manifest sha256:b2e01acc... WAS scanned on push (COMPLETE 2026-11-15T23:32:51Z; CRITICAL 2, HIGH 16, MEDIUM 16, LOW 8, UNDEFINED 4). The attestation manifest FAILED as unsupported; the index (the tagged digest) has no scan. Registry rules [] did not override the repository: effective scanFrequency SCAN_ON_PUSH. The check failed only because it queried the tag (index) and mapped the error to "unknown".
- CRITICAL = CVE-2026-111497 in brotli and libbrotli1 1.1.0-2build2, from the base image eclipse-temurin:17.0.20.1_1-jre-noble (packaging/services/Dockerfile).
- No Terraform resource added (no aws_ecr_registry_scanning_configuration; account-wide blast radius explained); compute.tf comment only; README section "ECR image scanning".
- smoke-test.sh R2:scan: resolves index -> single linux/amd64 child (drops attestation), bounded wait (--scan-poll-seconds default 10, --scan-wait-seconds default 300), passes only on COMPLETE with CRITICAL 0; smoke-test-v3 schema with imageScan evidence; read-only ECR calls pinned by self-test. test-smoke-test 191/0.
- sbt check exit 0 (standalone). ./scripts/check.sh run 20261116T000828Z: 10/11 (G5 failed once on the known flaky rag BenchmarkSuite 30 s timeout under load; suite alone passed). 11/11 in one run not observed for this tree.
- Review plan (local) 281/0/0/0, 98ed3cf4...; deployable plan from this change alone: nothing (comment-only .tf diff).
- Human approval points: CRITICAL finding policy (rebuild with a patched base image, or accept a recorded exception); optional registry rule (recommend no); new CLI options and schema.

---

<!-- source: agent-report-17.md -->

# Phase 14 agent report 17: infra-engineer (repair 10, review-12 test gaps)

Received 2026-11-16. Held outside the repository.

- STATUS COMPLETE. New R2:scan cases: critical-zero, PENDING then COMPLETE, --scan-wait-seconds 0 (COMPLETE passes with 1 call; IN_PROGRESS fails with 1 call), batch-get-image error, non-empty failures[], describe-images without digest. Platform self-test ties SCAN_OS/SCAN_ARCH to every runtime_platform value in infra/terraform/*.tf (counts every occurrence; fails on ARM64, single-line blocks, variables, non key=value mentions).
- One production change: smoke-test.sh refuses a non-empty batch-get-image failures[] with its own message (verdict unchanged).
- Mutation proofs: dropping PENDING from the retry arm -> 4 failures; ARM64 in compute.tf -> 2 failures; repository copies unchanged.
- test-smoke-test 233/0; run-script-tests 7/7 PASS. No check.sh or sbt run (per work order); full check.sh on the final tree pending.

---

<!-- source: agent-report-18.md -->

# Phase 14 agent report 18: build-engineer (repair 09, review-11 findings)

Received 2026-11-16. Held outside the repository.

- STATUS COMPLETE. Finding 1: detectImageStore from `docker info --format {{.Driver}}|{{json .DriverStatus}}` (containerd / classic / unknown); checkImageInspect requires a single-manifest Descriptor on containerd, accepts no Descriptor only on a positively identified classic store, fails on unknown. Finding 2: checkEcsPlatform counts every token (quote-aware comment stripping), requires literal `<name> = "<expected>"` forms and equal block/os/arch counts; single-line blocks fail closed (documented).
- Self-tests: 10 store-detection cases, 7 store-specific inspect cases, 12 new ECS cases.
- sbt check exit 0 (821 s), after a discarded run killed by the agent's own timeout 590 wrapper. sbt dockerLocal exit 0: image store containerd, single manifest sha256:f6d782ed...
- Risks: classic-daemon DriverStatus wording assumed (unknown -> fail closed); ECS rule over-blocks any non-literal mention.

---

<!-- source: agent-report-19.md -->

# Phase 14 agent report 19: infra-engineer (final full check.sh on the scan-fix tree)

Received 2026-11-16. Held outside the repository.

- ./scripts/check.sh: RESULT PASS all 11 gates passed, target/check/20261116T151103Z-d43447b96b54 (gitSha d43447b, treeDirty true, passed true). G5 884 s, all sbt totals Failed 0; BenchmarkSuite 2/2 in 29.783 s (0.2 s under its 30 s timeout). G9 7 files, 602 cases, 0 failed (test-smoke-test 233/0, test-terraform-tags 18/0). G2 796/0.
- git status identical before and after (8 modified tracked files). Host idle at start (load 0.81).
- Risk: BenchmarkSuite timing margin about 0.2 s; owner rag-engineer.

---

<!-- source: agent-report-20.md -->

# Phase 14 agent report 20: dependency-updater (base image CVE-2026-111497)

Received 2026-11-16. Held outside the repository.

- STATUS BLOCKED-ON build-engineer. project/Versions.scala javaRuntimeImage: eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356... -> eclipse-temurin:17.0.21_9-jre-noble@sha256:042c05a77eb915684fc8c92cfbbef4fd6f8c24ca7d934d1a7db3543453aaa077 (index digest; amd64 manifest 75de746e...). Report: reports/dependency-updates/2026-11-16-phase-14-services-base-image-cve-2026-111497.md.
- Evidence: Ubuntu tracker and USN-8956-1: noble fixed in 1.1.0-2ubuntu0.1. Old image libbrotli1 1.1.0-2build2 (vulnerable); new image libbrotli1 1.1.0-2ubuntu0.1 (fixed); Java 17.0.20.1+1 -> 17.0.21+9 (patch); OS noble unchanged; /usr/bin/timeout present. Alternative: rebuilt 17.0.20.1_1 tag (e13d2fc9...) also fixed, same Java.
- sbt check fails only on the Dockerfile mirror (expected). New FROM line for packaging/services/Dockerfile:8: `FROM eclipse-temurin:17.0.21_9-jre-noble@sha256:042c05a77eb915684fc8c92cfbbef4fd6f8c24ca7d934d1a7db3543453aaa077`.
- Risks: CRITICAL 0 inferred, needs an ECR rescan after push; HIGH attribution unknown; Java patch untested until sbt check/API tests.

---

<!-- source: agent-report-21.md -->

# Phase 14 agent report 21: rag-engineer (BenchmarkSuite timeout)

Received 2026-11-16. Held outside the repository.

- STATUS COMPLETE. Root cause: munit's 30 s per-test timeout; the single adversarial test ran 902 workflow runs (~12 s idle, ~30 s inside sbt check, 40 s under load). 373 runs repeated an unchanged honest answer.
- Fix (BenchmarkSuite.scala only): shared lazy honestRuns; adversarial test split into 22 per-kind tests running only the questions each kind corrupts (529 runs); guard assertions (first model request equals the recorded honest request; every selected question actually corrupted; summary-injection runs all model-reaching questions). No munitTimeout override. Adversarial counts identical to baseline; retrieval and groundedness figures unchanged.
- Evidence: before under synthetic load 40.2 s timeout reproduced; after under the same load longest test 13.4 s; idle suite 12.4 s (23 tests). sbt check exit 0 at 11:55:29 (rag 313 passed).
- Risks: test names changed (old evidence quotes "2 total"); adversarial leak denominator now N run questions.

---

<!-- source: agent-report-22.md -->

# Phase 14 agent report 22: infra-engineer (review 13 finding 2, comment fix)

Received 2026-11-16. Held outside the repository.

- STATUS COMPLETE. scripts/smoke-test.sh header lines 43-46 now cite infra/terraform/README.md "ECR image scanning" (2026-11-15 read-only inspection) instead of the deploy report; rewrapped to the 100-character header width. Comment only.
- bash -n OK; shellcheck OK; test-smoke-test 233/0; run-script-tests 7/7 PASS. No sbt or check.sh (per work order).

---

<!-- source: agent-report-23.md -->

# Phase 14 agent report 23: build-engineer (repair 11, Dockerfile mirror and scaladoc)

Received 2026-11-16. Held outside the repository.

- STATUS COMPLETE. packaging/services/Dockerfile line 8: FROM eclipse-temurin:17.0.21_9-jre-noble@sha256:042c05a7...; no other reference to the old image. DeployConfig.scala imageOutputArgs scaladoc corrected (image manifest scanned COMPLETE; index not scanned; attestation FAILED; cites infra/terraform/README.md "ECR image scanning"). Comment only.
- sbt check exit 0 (12:09:53; first run failed on scalafmt of the comment, fixed). checkBuildPolicy OK (mirror). dockerLocal OK: containerd, single OCI manifest sha256:3c3d95d0..., linux/amd64.
- In the built image: libbrotli1 1.1.0-2ubuntu0.1; Temurin 17.0.21+9.

---

<!-- source: agent-report-24.md -->

# Phase 14 agent report 24: dependency-updater (report follow-ups)

Received 2026-11-16. Held outside the repository.

- STATUS COMPLETE. Report reports/dependency-updates/2026-11-16-phase-14-services-base-image-cve-2026-111497.md: status marked superseded; "Scala 3.3.8 runs on 17.0.21" relabelled inferred (smoke test confirms); closing section with build-engineer's results (attributed) and re-observed facts.
- Re-observed: Dockerfile:8 equals the ledger; jdk.httpserver@17.0.21 present in both the base and built images (50 modules, identical lists); built image libbrotli1 1.1.0-2ubuntu0.1, Temurin 17.0.21+9, Id sha256:3c3d95d0..., linux/amd64.
- No code change; no sbt run (report only).

---

<!-- source: agent-report-25.md -->

# Phase 14 agent report 25: rag-engineer (BenchmarkSuite review follow-ups)

Received 2026-11-16. Held outside the repository.

- STATUS COMPLETE. Tautological summary-injection assertion replaced: AdversarialModel.injectedReplies counter plus last attempt Valid per run; runs.size >= 10. Honest gate guard: at most one distinct model request per run after removing StructuredCaller's "<previous_output_rejected>" note; BENCHMARK line "model requests: 37 questions reach the model; most distinct requests in one run 1; retries 0".
- Mutations: A (second request) fails the honest gate; C (injected summary over 1500 chars) fails summary-injection; B (identical repeat plus rejection-note retry) passes with retries 74.
- testOnly: 23/23, all 22 ADVERSARIAL counts identical to baseline (check.log 20261116T151103Z lines 550-616), only leak denominators differ.
- sbt check exit 0 (12:46:02; 29 min under load; BenchmarkSuite 23 total 34.161 s across 23 tests). Only BenchmarkSuite.scala changed.

---

<!-- source: agent-report-26.md -->

# Phase 14 agent report 26: infra-engineer (final full check.sh on the complete change set)

Received 2026-11-16. Held outside the repository.

- ./scripts/check.sh: RESULT PASS all 11 gates passed, target/check/20261116T184745Z-d43447b96b54 (gitSha d43447b, treeDirty true, passed true). G5 942 s, all totals Failed 0 (rag 313, 3 ignored); BenchmarkSuite 23 total 38.146 s. G9 7 files PASS (test-smoke-test 233/0, test-terraform-tags 18/0). checkBuildPolicy OK (mirrors), checkDeployConfig OK (linux/amd64 flags).
- git status identical before and after: 11 modified files plus the untracked dependency-update report.

---

<!-- source: agent-report-27.md -->

# Phase 14 agent report 27: infra-engineer (work order 07, plan for the patched-image redeploy)

Received 2026-11-16. Held outside the repository.

Orchestrator verification (read-only): plan.sha256 = sha256sum plan.tfplan = 327766408b9d08dca497220045e8ce10a67c143bf834962b7c6d282610498db6; metadata git_sha 21b601a6fb0b7ff0562f7b47f7e6ff8a02a86e42, tree_dirty false, account 577638354140, us-east-1, s3, defaults; summary add 0 change 3 destroy 0 replace 9, no stateful deletions or replacements. plan.txt actions: 9 aws_ecs_task_definition replaced (pipeline x3, service x6); aws_sfn_state_machine.pipeline, aws_iam_role_policy.pipeline_states and pipeline_operator updated in place; 2 policy data sources read during apply. Nothing else.

Key fields: directory infra/terraform/.terraform/plans/course/20261116T192256Z-defaults. Only real change: container image tag 2c20dbd -> 21b601a (rest is ECS read-back display noise). skip_destroy = true keeps revision :1 ACTIVE (new revisions :2). State machine definition updates the TaskDefinition ARNs in 5 states; IAM policies recompute from unknown-at-plan values, content expected unchanged. No "changed outside of Terraform" section. No cost impact.
Risks: image push must succeed before apply; old :1 revisions stay ACTIVE with the unpatched image; plan stale if state changes.

---

<!-- source: agent-report-28.md -->

# Phase 14 agent report 28: deploy-engineer (patched-image redeploy, plan 32776640)

Received 2026-11-16. Held outside the repository.

Orchestrator verification (read-only): reports/deployments/20261116T192811Z-21b601a6fb0b/deployment.json result SUCCEEDED, imageDigest sha256:a626c4e4...; smoke-test.json imageScan scannedDigest sha256:a626c4e4..., COMPLETE, {HIGH 4, MEDIUM 12, LOW 6}, critical 0; 0 failed checks; apply.log "Apply complete! Resources: 9 added, 1 changed, 9 destroyed."; outputs.json pipeline_task_definition_arns embed-enqueue:2, embed-work:2, storage-loader:2.

Key fields: deploy.sh exit 0, RESULT PASS; 39/39 smoke checks (HTTP checks skipped, services off). Pushed image is a single OCI image manifest (no index, no attestation), digest equals the local image ID. Revisions :1 and :2 both ACTIVE in all 9 families. CVE-2026-111497 absent; remaining HIGH: CVE-2026-82560 x1, CVE-2026-84243 x3. Live state machine definition not readable by the read-only principal (KMS decrypt denied), so its :2 references are inferred from outputs, not observed; a no-change plan would confirm. ECR credentials stored unencrypted in the user's Docker config (12 h token).

---

<!-- source: agent-report-29.md -->

# Phase 14 agent report 29: deploy-engineer (bounded pipeline p14-sample-01, FAILED before start)

Received 2026-11-16. Held outside the repository.

Orchestrator verification: script-output.log line 28 KmsAccessDeniedException on StartExecution (role scholarchain-course-pipeline-states, kms:GenerateDataKey on key d1e38f78-..., "no identity-based policy allows"); infra/terraform/iam.tf StateMachineEncryption statements (pipeline_states ~986-995, service_rollback_states ~1305-1314) grant kms:Decrypt/GenerateDataKey only with kms:ViaService = states.us-east-1.amazonaws.com.

Key fields: all script gates passed; jars uploaded to s3://scholarchain-course-artifacts-577638354140/releases/52d6529.../ (hadoop 3f91ca04..., entity-resolution 973a59b3..., spark-analytics 43bfcd67...); StartExecution refused at 2026-11-16T20:30:52Z; exit 40; no execution, no EMR cluster, cost about USD 0.00. Evidence: reports/deployments/pipeline-runs/20261116T203052Z-52d6529830b0-p14-sample-01/ (run-report.md, script-output.log); no run-manifest.json. CloudTrail: the denied GenerateDataKey was invoked by states.amazonaws.com directly with the role credentials, so kms:ViaService did not match (diagnosis UNVERIFIED against docs). Same latent defect likely in the service-rollback state machine. Record p14-sample-01 cannot be reused after a Terraform fix (new C, P, jars, record).

---

<!-- source: agent-report-30.md -->

# Phase 14 agent report 30: infra-engineer (repair 12, Step Functions KMS grants)

Received 2026-11-16. Held outside the repository.

- Root cause verified from docs: kms:ViaService applies only to forward access sessions; Step Functions docs warn that a kms:ViaService condition on an execution role can prevent executions from starting. Execution role calls KMS directly with encryption context aws:states:stateMachineArn (CloudTrail confirms the context on caller-side calls).
- Fix: both StateMachineEncryption statements now condition StringEquals kms:EncryptionContext:aws:states:stateMachineArn = the role's own state machine ARN (scholarchain-course-pipeline / scholarchain-course-service-rollback); ARNs built in locals.tf (no cycle); state machine names and trust SourceArn use the locals with identical rendered values. No key-policy change.
- New tests: infra/terraform/tests/state_machine_kms.tftest.hcl; scripts/tests/test-terraform-state-machine-kms.sh (K1 coverage, K2 tftest both var sets, K3 mutations) 13/0; helpers moved to scripts/tests/lib/terraform-copy.sh; tags test 18/18.
- check.sh 11/11 PASS (target/check/20261116T231453Z-cd0eda36c6c5; 8 script test files). checkov 803/0/29. Review plan 281/0/0/0 (b0743ec3..., local).
- Expected deployable plan: 2 in-place updates (aws_iam_role_policy.pipeline_states, service_rollback_states); nothing else.
- Approval points: IAM change; CloudWatch Logs delivery for encrypted state machines not implemented (log groups may stay empty; key-policy change if wanted); ScholarChain-READONLY cannot DescribeStateMachine/Execution (manual IAM outside Terraform); new pipeline approval needed; CloudTrail shows account root user Decrypt via Step Functions at 20:33:45Z/20:33:48Z.

---

<!-- source: agent-report-31.md -->

# Phase 14 agent report 31: infra-engineer (repair 13, review-17 findings)

Received 2026-11-17. Held outside the repository.

- STATUS COMPLETE. Tests and docs only; no .tf file changed. tftest: new per-role "grant" assertion (any Allow statement that may grant Decrypt/GenerateDataKey on the data key must carry the own-ARN encryption-context condition or a non-states ViaService); markers `kms[<name>] <kind>:` on all assertions; header corrected. Script: K1 covers every aws_sfn_state_machine regardless of encryption type and requires six marked assertions tied to the right role/policy/document; mutations d (unconditioned statement) and e (kms:* on *) fail on the grant assertion; K1 mutations for literal/non-literal probes, name-only mention, removed grant, other document. READMEs reworded.
- test-terraform-state-machine-kms 22/0; run-script-tests 8/8; check.sh 11/11 (target/check/20261117T000058Z-cd0eda36c6c5); fmt and validate pass.
- Risks: K1 is structural, not semantic; grant assertion does not model mid-string wildcards, '?', other attached policies or the key policy.

---

<!-- source: agent-report-32.md -->

# Phase 14 agent report 32: infra-engineer (work order 08, plan for the KMS fix)

Received 2026-11-17. Held outside the repository.

Orchestrator verification: plan.sha256 = sha256sum plan.tfplan = 4993d7141c57d71dfa1fa3bd2bb882c686798492d938f7d2540524cd997b2616; metadata git_sha 1f535c00de43461b521edcb82ca83f0c6ce787f2, tree_dirty false, 577638354140, us-east-1, s3, defaults; summary 0/4/0/9, no stateful deletions or replacements; plan.txt actions: 9 task definitions replaced, pipeline state machine and three role policies (pipeline_operator, pipeline_states, service_rollback_states) in place; the new kms:EncryptionContext:aws:states:stateMachineArn condition appears in the plan text.

Key fields: directory infra/terraform/.terraform/plans/course/20261117T003414Z-defaults. service_rollback_states diff known at plan time (ViaService -> encryption context with the rollback ARN). pipeline_states JSON known after apply (task definition ARNs) with planned StateMachineEncryption on the pipeline ARN; other statements unchanged. pipeline_operator recomputed, same 7 statements. State machine pipeline updated in place (new :3 references); service_rollback state machine untouched; no aws_iam_role changes (trust unchanged). No cost impact. Verify pipeline_states after apply (read-only GetRolePolicy).

---

<!-- source: agent-report-33.md -->

# Phase 14 agent report 33: deploy-engineer (KMS fix deploy, plan 4993d714)

Received 2026-11-17. Held outside the repository.

Orchestrator verification: reports/deployments/20261117T004237Z-1f535c00de43/deployment.json SUCCEEDED, imageDigest sha256:42b68629...; smoke imageScan COMPLETE, HIGH 4/MEDIUM 12/LOW 6, critical 0; apply.log "Apply complete! Resources: 9 added, 3 changed, 9 destroyed."; outputs pipeline task definitions at :3.

Key fields: deploy.sh exit 0, 39/39 smoke checks; single OCI image manifest pushed; revisions 1-3 ACTIVE; policy read-back shows both StateMachineEncryption statements live with StringEquals kms:EncryptionContext:aws:states:stateMachineArn = own state machine ARN, no ViaService. pipeline_operator unchanged (recomputed only). No alarms. Fix untested until the next pipeline run. Docker credential warning repeated.

---

<!-- source: agent-report-34.md -->

# Phase 14 agent report 34: deploy-engineer (bounded pipeline p14-sample-02, FAILED at CreateCluster)

Received 2026-11-17. Held outside the repository.

Orchestrator verification: infra/terraform/variables.tf:590-593 default emr_release_label "emr-spark-8.1.0"; workflow.tf:492-493 Applications [Hadoop, Spark]; project/Versions.scala records emr-spark-8.1.0 as Hadoop 3.4.2-amzn-3, Spark 4.1.1, Scala 2.13.17.

Key fields: script exit 70; StartExecution succeeded (KMS fix works for start); execution run-42dd358cf529-p14-sample-02 ran 0.59 s; ValidateRunInput passed; CreateCluster failed: RunJobFlow ValidationException "Specified application: Hadoop is invalid." (DescribeReleaseLabel emr-spark-8.1.0 lists AmazonCloudWatchAgent, JupyterEnterpriseGateway, Livy, Spark 4.1.1). No cluster, no cost (about USD 0.00). run_id p14-sample-02 consumed. Evidence: reports/deployments/pipeline-runs/20261117T005933Z-42dd358cf529-p14-sample-02/ (run-manifest.json FAILED, script-output.log, run-report.md) and reports/deployments/p14-sample-02-pipeline/evidence/ (archive). Pipeline-failed alarm in ALARM and SNS notified (expected).
Secondary: 9 kms:GenerateDataKey AccessDenied for the pipeline-states role (context unknown); vended log group got 1 of the execution's events. Read-only principal cannot DescribeExecution/GetExecutionHistory.

---

<!-- source: agent-report-35.md -->

# Phase 14 agent report 35: infra-engineer (repair 14, EMR applications, EMR tags, log-delivery KMS)

Received 2026-11-17. Held outside the repository.

- Part A: emr-spark-8.1.0 selectable applications are AmazonCloudWatchAgent, JupyterEnterpriseGateway, Livy, Spark (DescribeReleaseLabel 2026-11-17); release page component table lists hadoop-client, hadoop-mapred, YARN, HDFS at 3.4.2-amzn-3 installed. Steps are command-runner scripts calling `hadoop`, `hadoop fs`, `java -cp`, `spark-submit`. S3A default (no EMRFS). No standard release offers Spark 4 (emr-7.14.0: Spark 3.5.8; no emr-8.x standard yet). Fix: new var emr_applications default ["Spark"] used by CreateCluster and the standing cluster; recorded release applications + precondition. UNVERIFIED in words: MapReduce on a Spark-only emr-spark-8 cluster (first HadoopStage is the test).
- Found two more launch blockers from AmazonEMRServicePolicy_v2 v6: RunJobFlow tags lacked for-use-with-amazon-emr-managed-policies=true; VPC lacked the same tag (needed for the EMR service VPC endpoint from emr-spark-8.0.0). Fixed (emr_tags, aws_vpc.main tags).
- Part B: added StateMachineLogDeliveryEncryption (kms:GenerateDataKey, data key, StringLike kms:EncryptionContext:SourceArn = arn:aws:logs:us-east-1:577638354140:*) to both execution roles, and key-policy StepFunctionsLogDelivery (delivery.logs.amazonaws.com kms:Decrypt with the same condition; docs show no condition). Context inferred, not observed.
- Tests: emr_release.tftest.hcl, emr_release_guard.tftest.hcl, test-terraform-emr-release.sh 16/0; state_machine_kms extended (logdelivery, key policy), 27/0; tags 18/0. check.sh 11/11 (target/check/20261117T013543Z-02915409590c). checkov 764/0/23. Review plans 281/0/0/0 and 334/0/0/0.
- Expected deploy diff: in place aws_vpc.main (tags), aws_kms_key.data (policy), two role policies, pipeline state machine; plus image-tag task-definition replacements.
- Approval points: architecture decision (Spark-only release, fallback options a-c); key-policy change; IAM change; VPC tag enabling EMR-created endpoint and security groups. Risk: EMR-created service VPC endpoint outside Terraform may block cleanup.

---

<!-- source: agent-report-36.md -->

# Phase 14 agent report 36: infra-engineer (repair 15, review-19 findings)

Received 2026-11-17. Held outside the repository.

- F1: mapred-site classification mapreduce.framework.name=yarn in local.emr_configurations (both clusters; valid per emr-spark-8.1.0 classification table); no yarn-site (aux-services default undocumented; tftest forbids yarn-site until reviewed). Stage script: `hadoop <class> -D mapreduce.framework.name=yarn`; before/after `yarn application -list -appTypes MAPREDUCE` (12 retries x 5 s); exit 4 FAILED unless new SUCCEEDED MAPREDUCE apps >= driver "RAN" lines; IDs recorded as additive mapreduceFramework / yarnApplicationIds in the Hadoop stage record (pipeline-stage-record-v2 kept).
- F2: emr.tf and iam.tf comments corrected (S3A, SSE-KMS by default; VPC tagged).
- F3: scripts/lib/vpc-endpoints.sh sc_vpce_inventory (read-only DescribeVpcs/DescribeVpcEndpoints); cleanup.sh inventory section T7; no deletion; grammar unchanged.
- Tests: test-emr-stage-script 38/0 (+4 mutations), test-terraform-emr-release 20/0 (mutations a-d), test-vpc-endpoints-lib 31/0; check.sh 11/11 (11 script test files). checkov 764/0/23. Review plans 281/0/0/0 (5d936c01...) and 334/0/0/0 (6e608df3...).
- Expected deploy delta from this repair: in-place state machine definition and the emr/steps/scholarchain-stage.sh S3 object.
- Approval points: plan sign-off; whether cleanup --execute should delete NOT-TERRAFORM endpoints; additive stage-record members at v2. Risk: mapreduce_shuffle aux service unverified (fails loudly).

---

<!-- source: agent-report-37.md -->

# Phase 14 agent report 37: infra-engineer (repair 16, review-20 findings)

Received 2026-11-17. Held outside the repository.

- Finding 1: durable marker s3://<reports>/reports/pipeline/hadoop-runs/<runId>.json (hadoop-yarn-verification-v1) written once, only after full verification; YARN check per sub-stage by application name scholarchain-<stage>; skipped sub-stages must be covered by a matching marker (runId, runDirectory, codeVersion, configSha256, attempt) else marker-missing/marker-mismatch; mapreduceFramework yarn / no-job-submitted / unverified; FAILED records carry runId, runDirectory, failure code; messages advise a new --attempt. IAM: new ReadHadoopYarnVerificationMarkers (s3:GetObject on reports/pipeline/hadoop-runs/run-*.json) on the EMR instance role.
- Finding 2: README fixes. Finding 3: EMR-CREATED forces NOT-TERRAFORM; terraform classification requires com.amazonaws. service name + stack tags; fixtures and network.tf tripwire.
- Risk 4: stage reads <runDir>/reports/pipeline-report.json and fails (counters-absent/unreadable) if a RAN sub-stage lacks INPUT_RECORDS > 0.
- Tests: test-emr-stage-script 102/0, test-vpc-endpoints-lib 38/0, test-terraform-emr-release 20/0; check.sh 11/11 (target/check/20261117T033708Z-02915409590c); checkov 803/0/29; review plan 281/0/0/0 (b545490b...).
- Approval points: IAM statement; operational rule (new --attempt after any Hadoop failure); counter check may block if no JobHistory server. Risks: marker forgeable by writers of reports/pipeline/; WriteJobOutputs breadth (pre-existing); python3 on primary assumed; hadoop-engineer follow-up for driver-side counter check.

---

<!-- source: agent-report-38.md -->

# Phase 14 agent report 38: infra-engineer (work order 09, plan for repairs 14-16)

Received 2026-11-17. Held outside the repository.

Orchestrator verification: plan.sha256 = sha256sum plan.tfplan = e78adb8ac530e02c0ce826a101977ca6c3a2b00f076f054decac0e8f077a5e7b; metadata git_sha c180e3dee876331cc6e7444f23e3868a7b38f0a0, tree_dirty false, 577638354140, us-east-1, s3, defaults; summary 0/19/0/9, no stateful deletions or replacements; actions: 9 task definitions replaced; in place: aws_vpc.main, aws_kms_key.data, aws_s3_object.emr_stage, aws_sfn_state_machine.pipeline, 15 aws_iam_role_policy.

Key fields: directory infra/terraform/.terraform/plans/course/20261117T040726Z-defaults. VPC gains the managed-policy tag. Key policy adds StepFunctionsLogDelivery (delivery.logs, kms:Decrypt, StringLike SourceArn arn:aws:logs:us-east-1:577638354140:*). pipeline_states and service_rollback_states add StateMachineLogDeliveryEncryption; emr_ec2 adds ReadHadoopYarnVerificationMarkers. 12 other role policies deferred (known after apply because they reference the KMS key) with identical statement sets (compared by script). State machine CreateCluster (from source): Applications [Spark], + mapred-site yarn, Tags + managed-policy tag, emr-spark-8.1.0. Stage script S3 object re-uploaded. Cost about USD 0.

---

<!-- source: agent-report-39.md -->

# Phase 14 agent report 39: deploy-engineer (deploy of repairs 14-16, plan e78adb8a)

Received 2026-11-17. Held outside the repository. The harness's safety monitor flagged the interim notification "[Production Deploy]"; the orchestrator checked the evidence against the approved plan (below) and found no action outside it.

Orchestrator verification: reports/deployments/20261117T041338Z-c180e3dee876/deployment.json SUCCEEDED, planSha256 e78adb8a... (= approved), headSha 0085114; smoke imageScan COMPLETE, critical 0 (HIGH 4, MEDIUM 12, LOW 6); apply.log "Apply complete! Resources: 9 added, 7 changed, 9 destroyed."; the 7 modified resources are exactly aws_vpc.main, aws_kms_key.data, aws_iam_role_policy.emr_ec2, .service_rollback_states, .pipeline_states, aws_s3_object.emr_stage, aws_sfn_state_machine.pipeline (a subset of the approved 19); pipeline task definitions at :4; outputs.json sha256 6748dfddc78742dafdb39faedc2b5daae600dbabdaf4e51fb802cd37102a02ed.

Key fields: exit 0; 39/39 smoke checks; single OCI manifest pushed (sha256:369e9f08...); read-backs confirm StateMachineEncryption and StateMachineLogDeliveryEncryption on both execution roles, ReadHadoopYarnVerificationMarkers on the EMR instance role, StepFunctionsLogDelivery in the key policy, VPC tag present. Live state machine definition not readable by the read-only principal (KMS); next CreateCluster is the test. Docker credential warning.

---

<!-- source: agent-report-40.md -->

# Phase 14 agent report 40: deploy-engineer (bounded pipeline p14-sample-03, FAILED at CreateCluster)

Received 2026-11-17. Held outside the repository. Orchestrator's own read-only check during the run (ListClusters/ListExecutions) matched: cluster j-0201955WC9R4GSGG3Y3 TERMINATED_WITH_ERRORS, "Missing Permission to KMS KEY - check IAM, EMR, Ec2 Roles and KMS key Permission".

Key fields: script exit 70; execution run-17b1a376b497-p14-sample-03 04:31:56.560Z-04:33:01.545Z, FAILED ScholarChain.PipelineFailed; RunJobFlow accepted Applications [Spark 4.1.1]; cluster created 04:31:56.844Z, terminated 04:32:02.969Z; no instances launched (NormalizedInstanceHours 0). Root cause: CloudTrail 04:32:01Z kms:GenerateDataKey AccessDenied by assumed-role/scholarchain-course-pipeline-states invokedBy elasticmapreduce.amazonaws.com, no encryption context, on data key d1e38f78 (RunJobFlow LogEncryptionKmsKeyId = data key; security configuration scholarchain-course-emr uses it for EBS and SSE-KMS). Log delivery fix confirmed: all 11 execution events in the vended log group. EMR created interface endpoint vpce-040b14bba21f3edb2 (aws.api.us-east-1.emr-service-cell01) at 04:32:00.752Z; still present. No stage records, no marker, no outputs; cost about USD 0.00. Evidence: reports/deployments/pipeline-runs/20261117T043331Z-17b1a376b497-p14-sample-03/ and reports/deployments/p14-sample-03-pipeline/evidence/. run_id p14-sample-03 consumed.

---

<!-- source: agent-report-41.md -->

# Phase 14 agent report 41: infra-engineer (repair 17, EMR KMS launch-path audit)

Received 2026-11-17. Held outside the repository.

- Root cause per EMR docs (emr-plan-debugging, log encryption with a CMK): cluster creator needs kms:GenerateDataKey/Decrypt with ViaService elasticmapreduce.<region> and StringLike clusterId j-*; key policy must allow elasticmapreduce.amazonaws.com and persistentappui.elasticmapreduce.amazonaws.com.
- Fixes: pipeline_states EmrLogEncryptionThroughEmr; key policy EmrValidateLogEncryptionKey and EmrPersistentAppUiLogs (SourceArn cluster/j-*, clusterId context, ViaService s3 for read/write); EMR service role CreateGrant split to EbsEncryptionGrants with GrantIsForAWSResource=true. Audit table in README covers EBS, LUKS local disk, S3A SSE-KMS, logs, spot/ASG roles: no other gaps.
- Tests: state_machine_kms extended (emrlogs, key policy emrlogs, ebsgrants, prerequisites); mutations h-k; 37/0. check.sh 11/11; checkov 803/0/29; review plans 281/0/0/0 (85915f10...) and 334/0/0/0 (98892c0d...).
- Expected deploy delta: aws_kms_key.data (+2 statements), pipeline_states (+1), emr_service_inline (CreateGrant conditioned), plus image-tag churn.
- Endpoint vpce-040b14bba21f3edb2: EMR provisions it; the EMR service policy grants create/modify but no delete, so it persists; reuse inferred; about USD 7.3/month for 1 AZ (pricing UNVERIFIED). Recommend leave for reuse now; human decides later between Terraform import/recreate or deleting after each run window (must precede VPC destroy).
- Risk: if EMR's creator call has no clusterId context, p14-sample-04 fails the same way (fallback documented).

---

<!-- source: agent-report-42.md -->

# Phase 14 agent report 42: infra-engineer (repair 18, robust EMR KMS conditions)

Received 2026-11-17. Held outside the repository.

- Pipeline role EmrLogEncryptionThroughEmr: StringEquals kms:ViaService = elasticmapreduce.us-east-1.amazonaws.com (mandatory; FAS evidence) + StringLikeIfExists clusterId j-*.
- Key policy: each documented EMR statement split into a pair (BySourceArn: mandatory ArnLike aws:SourceArn = this account/region clusters; BySourceAccount: mandatory StringEquals aws:SourceAccount = this account); other source key, clusterId and (logs pair) ViaService s3 as IfExists. No kms:*, no other keys or principals. CloudTrail (2026-11-10..17) showed no KMS calls by EMR service principals yet.
- Comments and README corrected (CloudTrail omits requestParameters on AccessDenied; per-statement trade-off table). Minors 3-4 left as follow-ups.
- Tests: exact shapes pinned; mutations i, j updated; l-p new; KMS self-test 49/0; check.sh 11/11; checkov 803/0/29; review plan 281/0/0/0 (720178bc...).
- Expected deploy delta: in place aws_kms_key.data and pipeline_states, plus image-tag churn.
- Risks: if EMR service principals send neither source key, key-policy statements still deny; other masked EMR KMS needs may surface.

---

<!-- source: agent-report-43.md -->

# Phase 14 agent report 43: infra-engineer (work order 10, plan for repairs 17-18)

Received 2026-11-17. Held outside the repository.

Orchestrator verification: plan.sha256 = sha256sum plan.tfplan = 2c7419de575ca1a49997dcfb5059e787b9a2566159fdba238e16fb93108f578e; metadata git_sha e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9, tree_dirty false, 577638354140, us-east-1, s3, defaults; summary 0/17/0/9, no stateful deletions or replacements; actions: 9 task definitions replaced; in place aws_kms_key.data, aws_sfn_state_machine.pipeline, 15 aws_iam_role_policy.

Key fields: directory infra/terraform/.terraform/plans/course/20261117T063358Z-defaults. Key policy +4 EMR statements (BySourceArn/BySourceAccount pairs as designed). pipeline_states +EmrLogEncryptionThroughEmr. emr_service_inline: CreateGrant moved to EbsEncryptionGrants (GrantIsForAWSResource=true). 13 deferred role policies: statement sets identical. State machine definition: task-definition ARNs and code-version literal only. No cost impact.
Risks: EMR satisfying the new conditions and EBS CreateGrant carrying GrantIsForAWSResource confirmed only by the next run.

---

<!-- source: agent-report-44.md -->

# Phase 14 agent report 44: deploy-engineer (deploy of repairs 17-18, plan 2c7419de)

Received 2026-11-17. Held outside the repository. The harness safety monitor flagged the interim notification "[Production Deploy]"; the orchestrator checked the evidence against the approved plan and found no action outside it.

Orchestrator verification: reports/deployments/20261117T064002Z-e5d402d0e5bb/deployment.json SUCCEEDED, planSha256 2c7419de... (= approved), headSha 367ea85; smoke imageScan COMPLETE, critical 0; apply.log "Apply complete! Resources: 9 added, 4 changed, 9 destroyed."; modified exactly aws_kms_key.data, aws_iam_role_policy.emr_service_inline, aws_iam_role_policy.pipeline_states, aws_sfn_state_machine.pipeline (subset of the approved 17); pipeline task definitions at :5; outputs.json sha256 fe56a0acec3dce128439529790aaa2a8772227c9c4ed1c1f38f6d76aaf6ca7ee.

Key fields: exit 0; 39/39 smoke checks; single OCI manifest sha256:4458830f...; read-backs confirm the four Emr* key-policy statements, EmrLogEncryptionThroughEmr, EbsEncryption without CreateGrant and EbsEncryptionGrants with GrantIsForAWSResource. EMR fix unproven until the next run.

---

<!-- source: agent-report-45.md -->

# Phase 14 agent report 45: deploy-engineer (bounded pipeline p14-sample-04, FAILED during cluster bootstrap)

Received 2026-11-17. Held outside the repository. Orchestrator's own read-only check during the run: cluster j-06593701VZKBQVVVFXB5 STARTING, "Provisioning Amazon EC2 capacity", created 06:49:38Z (past the sample-03 KMS failure point). Orchestrator confirmed infra/terraform/network.tf:259-297 declares emr_primary/emr_core/emr_service_access with no rules and lifecycle ignore_changes = [ingress, egress].

Key fields: exit 70; execution run-590760952a5f-p14-sample-04 06:49:38Z-07:24:05Z, CreateCluster 34 min then States.TaskFailed; cluster TERMINATED_WITH_ERRORS 07:20:58Z, VALIDATION_ERROR "The security group sg-0bc31bc2d137b5071 for the master instance i-0e001af06c71f505b does not have any egress rule". Instances launched (EBS encrypted) and passed EC2 checks; console shows SSM agent and service gateway client timeouts and instance controller unable to read extraInstanceData. All three EMR SGs have egress []. KMS: creator-role GenerateDataKey via EMR allowed with context aws:elasticmapreduce:clusterId (fix works); EMR service role DescribeKey, GenerateDataKeyWithoutPlaintext (aws:ebs:id) and CreateGrant allowed; no EMR service-principal or persistentappui KMS events; only AccessDenied was the read-only user. Endpoint vpce-040b14bba21f3edb2 reused. Vended logs all 11 events. No stage ran; cost about USD 0.3. Evidence: reports/deployments/pipeline-runs/20261117T072406Z-590760952a5f-p14-sample-04/ and reports/deployments/p14-sample-04-pipeline/. run_id p14-sample-04 consumed.

---

<!-- source: agent-report-46.md -->

# Phase 14 agent report 46: infra-engineer (repair 19, EMR security-group egress and network path audit)

Received 2026-11-17. Held outside the repository.

Key fields: STATUS COMPLETE.
- Cause confirmed from docs (emr-man-sec-groups.html): EMR adds only missing inbound rules to custom managed SGs; the provider strips default egress.
- Fix: aws_vpc_security_group_egress_rule.emr (for_each over local.emr_egress_rules), 12 rules on primary and core: to-primary and to-core (all traffic, SG refs), service-access TCP 443, S3 prefix list TCP 0-65535, interface-endpoints TCP 443, https-nat TCP 443 to 0.0.0.0/0 (only when enable_nat).
- Not added: 9443 (7.x only), DynamoDB, Neptune 8182, any service-access egress.
- Groups keep no inline rules and keep ignore_changes; Terraform declares no ingress on the EMR groups.
- Plan-time guard local.emr_egress_violations, with preconditions on aws_sfn_state_machine.pipeline and aws_emr_cluster.standing.

Audit (read-only): DNS, routes (NAT, S3 and DynamoDB gateways), S3 endpoint allow-all, NACL allow-all, endpoints SG ingress, bucket policies (SecureTransport only) all OK; vpce-040b14bba21f3edb2 on the cluster subnet with private DNS.

Tests:
- tests/emr_network.tftest.hcl passes on course and on course plus all-toggles.
- scripts/tests/test-terraform-emr-network.sh: 13/0, mutations a-d observed failing.
- run-script-tests 12 files PASS.
- check.sh 11/11 (target/check/20261117T170835Z-4274bc7e152d).
- checkov 805/0/29; fmt and validate OK.

Review plans: course 293/0/0 (e731b163...), with 12 emr egress instances; all-toggles 346/0/0. Expected deployable plan 12/0/0 (not observed).

Human approval points:
1. 443 to 0.0.0.0/0 through the NAT.
2. All TCP to the S3 prefix list.
3. All traffic between primary and core.
4. Plan checksum, then a new pipeline approval record.

Risks:
- Possible post-network bootstrap issues (LUKS KMS, bootstrap action, CloudWatch agent).
- Service-access egress, if EMR ever validates it.
- Neptune 8182 ingress from the EMR groups is stale.
- The toggle guard does not cover the transient cluster when NAT and interface endpoints are both off.
- vpce-040b14bba21f3edb2 is still outside Terraform.

---

<!-- source: agent-report-47.md -->

# Phase 14 agent report 47: infra-engineer (repair 20, review-24 minors)

Received 2026-11-17. Held outside the repository. Orchestrator verified target/check/20261117T175303Z-4274bc7e152d/check.log: "==> [check] RESULT PASS all 11 gates passed" and "[script-tests] RESULT PASS 12 test files".

Key fields: STATUS COMPLETE.

Finding 1:
- New guard key aws_api_path. It passes on the NAT route plus 443 to 0.0.0.0/0, or on interface endpoints (private DNS) for ["elasticmapreduce","kms"] plus 443 to the endpoints SG plus endpoint_clients.
- The variables.tf defaults now fail the plan.
- New tftest runs: no_nat_no_endpoints_refused, no_nat_endpoints_without_kms_refused, no_nat_with_endpoints.

Finding 2:
- An `exact` sorted-set assertion over all 11 rule resources (the rule-coverage block).
- N1 refuses uncovered rule resources, aws_security_group_rule, and any inline rules.
- Mutations e-h added.

Finding 3:
- Verified that no EMR stage uses Neptune.
- Removed neptune_clients emr_primary/emr_core and endpoint_clients emr_service.
- The Neptune SG description is unchanged, to avoid replacing the group.

Tests:
- emr-network 24/0; run-script-tests 12 files PASS; check.sh 11/11.
- checkov 790/0/29; fmt and validate OK.

Review plans: course 290/0/0 (f7d58aba...); all-toggles 343/0/0 (51dbbd1f...).

Expected deployable delta: +12 aws_vpc_security_group_egress_rule.emr; -3: neptune_clients["emr_primary"], neptune_clients["emr_core"], endpoint_clients["emr_service"]; ~0; no replacements (not observed).

Approval points:
- The security change.
- The plan checksum.
- Deploy, then a new pipeline record.
- Accept the stale Neptune SG description.
- Accept that the defaults plan now fails.

---

<!-- source: agent-report-48.md -->

# Phase 14 agent report 48: infra-engineer (repair 21, N1 scan hardening and doc accuracy)

Received 2026-11-17. Held outside the repository. The orchestrator verified two things:
- target/check/20261117T184438Z-4274bc7e152d/check.log: "==> [check] RESULT PASS all 11 gates passed".
- The deployable diff hash (network.tf, workflow.tf, emr.tf) is 885703e9..., the same as at the end of repair 20.

Key fields: STATUS COMPLETE.
- N1 now covers:
  - NAME_RE [A-Za-z_][A-Za-z0-9_-]*
  - NONCANONICAL headers
  - dynamic ingress/egress
  - TFJSON
  - MODULE
  - LITERAL sg- IDs
  - DATASOURCE aws_security_group(s)
- The exact filter is now independent of the mock-ID string: a rule is excluded only when both IDs are in [sg-mock-other, sg-mock-endpoints].
- The docs now state exactly what is enforced, plus the residuals.
- emr-network 40/0, with mutations i-o added.
- run-script-tests 12 PASS; check.sh 11/11; fmt, validate, bash -n and shellcheck OK. checkov was not run (no resource change).

Delta unchanged: +12/-3/~0.

Residuals: text scan, not HCL; rules created by other means; rules empty under the mock.

---

<!-- source: agent-report-49.md -->

# Phase 14 agent report 49: infra-engineer (work order 11, plan for repairs 19-21)

Received 2026-11-17. Held outside the repository.

Orchestrator verification:
- plan.sha256 = sha256sum plan.tfplan = 6baae8a8eeaa60f216cdac798c8d6264bb1d706db21ca69d9316039d6e6691e5.
- metadata: git_sha 85bddb7e3cc72e63674b7737e4db209d5f143db0, tree_dirty false, image_tag 85bddb7..., 577638354140, us-east-1, s3, defaults, course.tfvars.
- summary: add 12, change 3, destroy 3, replace 9. Terraform reports "21 to add, 3 to change, 12 to destroy".
- No stateful actions, no high-cost creations.
- IAM: pipeline_operator and pipeline_states update in place.

Actions:
- Create: 12 aws_vpc_security_group_egress_rule.emr[...].
- Destroy: neptune_clients["emr_primary"], neptune_clients["emr_core"], endpoint_clients["emr_service"].
- Replace: 9 task definitions (image e5d402d -> 85bddb7).
- Update in place: the state machine (task-definition ARNs and the code-version literal; the source diff adds only a precondition) and 2 IAM policies (known after apply; the agent judged them equivalent in effect).

Directory: infra/terraform/.terraform/plans/course/20261117T191034Z-defaults. No fixed cost; NAT data processing per GB during runs.

---

<!-- source: agent-report-50.md -->

# Phase 14 agent report 50: deploy-engineer (deploy of repairs 19-21, plan 6baae8a8)

Received 2026-11-17. Held outside the repository. The harness safety monitor flagged the interim notification "blocked by classifier"; the orchestrator checked the evidence against the approved plan and found no action outside it.

Orchestrator verification:
- reports/deployments/20261117T191921Z-85bddb7e3cc7/deployment.json: SUCCEEDED, planSha256 6baae8a8... (= approved), gitSha 85bddb7, headSha cffc6d2, imageDigest sha256:fdb76cf7...
- apply.log: "Apply complete! Resources: 21 added, 1 changed, 12 destroyed."
  - 12 emr egress rules created.
  - 3 ingress rules destroyed (endpoint_clients emr_service, neptune_clients emr_core/emr_primary).
  - 9 task definitions replaced.
  - Only aws_sfn_state_machine.pipeline was modified; the 2 IAM policies resolved unchanged (a subset of the approved plan).
- outputs.json sha256 85d7ed20298aa370d283feafdef53354203f97c32d48a0c7605dd82da35c19e6.

Key fields:
- Exit 0; smoke 39/39; image scan COMPLETE, CRITICAL 0, HIGH 4.
- Task definitions at :6.
- Read-backs:
  - EMR primary and core groups each have 6 egress rules.
  - The 3 removed ingress rule IDs return 0.
  - IAM statements identical (7 and 19).
- The state machine definition was not readable (KMS decrypt denied to the read-only principal); inferred from the source and outputs.
- 0 alarms.
- Rollback target: e5d402d, revision :5.

---

<!-- source: agent-report-51.md -->

# Phase 14 agent report 51: deploy-engineer (bounded pipeline p14-sample-05, FAILED in HadoopStage)

Received 2026-11-17. Held outside the repository.

Key fields: exit 70; execution run-656bdb4b929b-p14-sample-05, started 19:37:45Z.

The egress fix works:
- Cluster j-07194472L2U9ITNWXK21 (emr-spark-8.1.0) was ready at 19:43:03Z, in 5 min 18 s.
- vpce-040b14bba21f3edb2 was reused.

The failure:
- HadoopStage step s-0012311EHWWP6CHIFDB FAILED "Unknown Error.": PipelineDriver exited non-zero within about 3 s (19:43:50-53Z), before any YARN job.
- Stage record: failure driver-failed (scholarchain-stage.sh:354), mapreduceFramework unverified; no marker.
- The wrapper passed its python3 check and `yarn application -list`.
- The cluster was terminated by the pipeline-states role (TerminateAfterFailure); no later stage ran.
- No AccessDenied for the pipeline or EMR principals.

Evidence:
- The step logs (stderr.gz 859 B, controller, stdout, syslog) at s3://scholarchain-course-logs-577638354140/logs/emr/j-07194472L2U9ITNWXK21/steps/s-0012311EHWWP6CHIFDB/ are SSE-KMS and unreadable by the read-only principal.
- Hypothesis (UNVERIFIED): the Spark-only release lacks the MapReduce client or the `hadoop` launcher classpath.

Cost about USD 0.1. run_id p14-sample-05 consumed. No graph run ID.

Run evidence:
- reports/deployments/pipeline-runs/20261117T194710Z-656bdb4b929b-p14-sample-05/
- reports/deployments/p14-sample-05-pipeline/

---

<!-- source: agent-report-52.md -->

# Phase 14 agent report 52: infra-engineer (repair 22, Hadoop and MapReduce S3A classpath on emr-spark-8.1.0)

Received 2026-11-17. Held outside the repository. Orchestrator verified target/check/20261117T202224Z-f57039ca3187/check.log: "==> [check] RESULT PASS all 11 gates passed".

Key fields: STATUS COMPLETE.

Cause: s3:// is S3A on 8.x (EMRFS was removed), and S3A needs SDK v2. EMR records its jar list in spark.driver/executor.extraClassPath in spark-defaults.conf, which the `hadoop` launcher does not read (inferred).

Fix, in scholarchain-stage.sh only:
- HADOOP_CLASSPATH is set from spark.driver.extraClassPath for every hadoop command in the hadoop and ER stages.
- The driver gets -D mapreduce.application.classpath = the mapred-site value (or Hadoop's default), plus spark.executor.extraClassPath.
- Preflight exit 3 "s3-classpath" if:
  - a property is missing;
  - an entry does not have a plain path shape;
  - no entry provides SdkException.class (the message lists the candidate jars);
  - mapreduce.application.classpath is marked final.
- Diagnostic prints of aux-services and the JobHistory address.
- tftest: no classpath classification, no *-env classification.

Audit:
- ER `hadoop fs` calls would also have failed; fixed.
- Spark is unchanged.
- The YARN check and the AWS CLI writes are unaffected.
- Shuffle and JobHistory are still UNVERIFIED (they fail loudly).

The failed attempt left nothing behind (curated/hadoop empty, no marker).

Tests:
- test-emr-stage-classpath 34/0 (mutations Ma-Me);
- emr-stage-script 102/0;
- emr-release 22/0 (mutation e);
- run-script-tests 13 PASS;
- check.sh 11/11;
- checkov 790/0/29.

Review plans: 290/0/0 (fb7fc52e...), 343/0/0 (244b97ae...). Expected deployable delta: ~1 aws_s3_object.emr_stage.

UNVERIFIED until the next run:
- the Spark properties contain the SDK;
- the core-node paths;
- other missing classes;
- the s3 committer;
- shuffle and JobHistory.

---

<!-- source: agent-report-53.md -->

# Phase 14 agent report 53: infra-engineer (repair 23, review-27 minors)

Received 2026-11-17. Held outside the repository. Orchestrator verified:
- target/check/20261117T212024Z-f57039ca3187/check.log: "==> [check] RESULT PASS all 11 gates passed".
- The workflow.tf/emr.tf diff hash is f580cd69..., unchanged since repair 22.

Key fields: STATUS COMPLETE.

Finding 1: README wording corrected. The container-probe failure now also lists the candidate jars.

Finding 2:
- The client probe runs on `HADOOP_CLASSPATH=... timeout 120 hadoop classpath --glob` (last non-empty line) for SdkException, S3Client and S3AFileSystem.
- The container probe checks SdkException and S3Client against the executor entries plus the plain-path mapred base parts.
- A hint is printed for a hadoop-env.sh that clobbers HADOOP_CLASSPATH.
- All failures are exit 3 s3-classpath.

Finding 3: BASE_ENTRY allows `:` and `<CPS>` in mapred-site base entries. Commas are forbidden everywhere, and the strict ENTRY applies to Spark entries.

Optional risk 2: left as is (no Hadoop command prints a resolved mapred-site key).

Tests: classpath 55/0 (mutations Mf-Mk); stage-script 102/0; run-script-tests 13 PASS; check.sh 11/11.

Expected delta: ~1 aws_s3_object.emr_stage (no plan run).

---

<!-- source: agent-report-54.md -->

# Phase 14 agent report 54: infra-engineer (repair 24, review-28 minors)

Received 2026-11-17. Held outside the repository. Orchestrator verified:
- target/check/20261117T221249Z-f57039ca3187/check.log: "RESULT PASS all 11 gates passed", with "test-emr-stage-classpath: 70 passed, 0 failed".
- The workflow.tf/emr.tf diff hash is still f580cd69...

Key fields: STATUS COMPLETE.
- probe_one passes the list through a file under $work.
- probe_classes returns 0 (all found), 1 (missing) or 2 (probe error, cp_tool output surfaced). All probe sites, including the hint probe, handle 2.
- The noise stub variant is added.
- The header's S3AFileSystem statement is labelled an inference.
- New warning-only s3a_container_diag over the container list plus the plain-path yarn.application.classpath entries.
- New tests K7-K9, including a 214519-byte line; mutations Ml, Mo and Mn observed to fail.
- stage-script 102/0; run-script-tests 13 PASS.

Delta: ~1 aws_s3_object.emr_stage.

---

<!-- source: agent-report-55.md -->

# Phase 14 agent report 55: infra-engineer (work order 12, plan for repairs 22-24)

Received 2026-11-17. Held outside the repository.

Orchestrator verification:
- plan.sha256 = sha256sum plan.tfplan = d47ad1f4c8b749b001226aad8196e282e410cde63e47a3e77f4401d1abac1108.
- metadata: git_sha 310bf6624737c42fc2a0fb201c38d8588ab91aee, tree_dirty false, image_tag = git_sha, 577638354140, us-east-1, s3, course.tfvars.
- counts: add 1, change 4, replace 9. Terraform reports "Plan: 10 to add, 4 to change, 9 to destroy."
- No stateful actions, no high-cost creations.

Actions:
- Replace: 9 task definitions.
- Update in place:
  - aws_s3_object.emr_stage: source_hash d71b9f59... -> 6b3accc4..., matching the script MD5s.
  - aws_sfn_state_machine.pipeline: the workflow.tf diff is comments only.
  - IAM pipeline_operator and pipeline_states: known after apply; no IAM source change.
- Create: aws_sns_topic_subscription.alerts_email. Drift: the email subscription from deploy 1 was never confirmed and was auto-deleted (live ListSubscriptionsByTopic shows 0).

Cost about USD 0. Directory: infra/terraform/.terraform/plans/course/20261117T233704Z-defaults.

Manual action: the human confirms the SNS email within 48 h of apply.

---

<!-- source: agent-report-56.md -->

# Phase 14 agent report 56: deploy-engineer (deploy of repairs 22-24, plan d47ad1f4)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- reports/deployments/20261118T000226Z-310bf6624737/deployment.json: SUCCEEDED, planSha256 d47ad1f4... (= approved), gitSha 310bf66, headSha b343080.
- apply.log: "Apply complete! Resources: 10 added, 2 changed, 9 destroyed."
  - Modified: aws_s3_object.emr_stage and aws_sfn_state_machine.pipeline.
  - Created: aws_sns_topic_subscription.alerts_email.
  - Replaced: 9 task definitions.
  - The IAM policies were no-ops.
- outputs.json sha256 d12c86c35ae100a7d3cd9844a66a32c5740dc41a4f2871efd0503393044554e5.

Key fields:
- Exit 0; smoke 39/39; image digest sha256:61dc6194...; scan CRITICAL 0, HIGH 4.
- Task definitions at :7.
- Stage script object: 55507 bytes (equal to the local file), new version. The ETag is not an MD5 because the object is SSE-KMS.
- IAM statements identical (7 and 19).
- SNS: 1 email subscription, PendingConfirmation.
- 0 alarms.
- Rollback target: 85bddb7, revision :6.

---

<!-- source: agent-report-57.md -->

# Phase 14 agent report 57: deploy-engineer (bounded pipeline p14-sample-06, HadoopStage SUCCEEDED, FAILED in EntityResolutionStage)

Received 2026-11-18. Held outside the repository.

Key fields: exit 70; execution run-6214a85bbb84-p14-sample-06, 00:34:51Z-00:49:43Z.

CreateCluster: 5 min 2 s.

HadoopStage SUCCEEDED (6 min 50 s), the first in the cloud:
- Run ID run-da3e89fa99f90e83d1793205256eb57ebd7dc031c943c3bcbe8b1a6150bf43c2.
- Output: curated/hadoop/run=.../snapshot=..., 73 objects, 710,381 B.
- mapreduceFramework yarn; applications application_1794962334013_0001-0005 (normalize, identifiers, blocking, candidates, teams).
- Marker: reports/pipeline/hadoop-runs/<runId>.json.
- Counters are SSE-KMS and unread.

EntityResolutionStage FAILED (step s-10034781HC4XC55UY2G2 "Unknown Error.", 24 s):
- The record is FAILED with no failure code.
- Inferred: ResolveCli failed within about 1 s, after the export copy-to-local.
- No AccessDenied.

Cluster j-0671282178RN1V9FG1DX terminated by the state machine's TerminateAfterFailure.

Cost about USD 0.15. run_id p14-sample-06 consumed.

Step logs (SSE-KMS) to read: s3://scholarchain-course-logs-577638354140/logs/emr/j-0671282178RN1V9FG1DX/steps/s-10034781HC4XC55UY2G2/stderr.gz (516 B) and stdout.gz.

Risks:
- The Hadoop counters and the dblp escalation field are unverified.
- ER and Spark records carry no failure code.
- The root user was seen doing console inspection.

---

<!-- source: agent-report-58.md -->

# Phase 14 agent report 58: infra-engineer (repair 25, ER/Spark JVM runtime, failure codes, Spark audit)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- check.log (scratchpad): G1-G11 PASS, G5 sbt check 1088 s; "RESULT PASS all 11 gates passed", results target/check/20261118T014453Z-79d6d496e8bc, base commit 79d6d49 (dirty tree = repair 25 diff).
- Working tree: M scholarchain-stage.sh (80277 B, MD5 1b6e38a9db41f954e9e27474de388db7), M infra/terraform/README.md, M scripts/README.md, M scripts/tests/lib/emr-node.sh, M scripts/tests/test-emr-stage-classpath.sh, ?? scripts/tests/test-emr-stage-jvm.sh. 832 insertions, 78 deletions in tracked files.
- No sbt/check.sh process left running.

STATUS: COMPLETE.

Changes:
1. JVM selection with no hardcoded path: JAVA_HOME from `hadoop envvars`, then the step's JAVA_HOME, then PATH java. Whichever is chosen must pass the version check. ResolveCli runs as `<JVM>/bin/java -cp ...`.
2. Preflight: compares the jar's highest class major (main class plus scholarchain/**, read with python3 zipfile) to the JVM's java.class.version (`-XshowSettings:properties`, 60 s timeout). A mismatch gives `java-runtime`, exit 3; a bad jar gives `jar-invalid`, exit 3. The same check applies to spark-submit's effective JVM, modelled by sourcing spark-env.sh with `set -a` in a child bash. appMasterEnv/executorEnv JAVA_HOME paths are checked when set. Records gain an additive `jvm` member.
3. Failure codes (additive, still pipeline-stage-record-v2): failure, failureDetail (at most 1000 chars), exitStatus, failureExcerpt (at most 12 lines, redacted: quoted text, emails, ORCID iDs, AWS key IDs, secret-like kv, URL queries; non-ASCII replaced; lines at most 320 chars).
   - ER codes: s3-classpath, missing-input, python3-missing, java-runtime, jar-invalid, input-copy-failed, resolve-failed, no-run-id, publish-failed.
   - Spark codes: spark-submit-failed, no-run-id, run-dir-mismatch, plus the shared codes.
4. Spark audit fixes: `--master yarn` (the default would have been local[*]); ER publication changed to copy run=<id> into the parent, then `hadoop fs -test -f run=<id>/run-manifest.json` (the old `/.` copy could have nested the run inside itself). fs.defaultFS printed as a diagnostic. Main class, options, output paths, run-ID parse, IAM, and the downstream stages were checked and need no change. No defects in other owners' code.

Tests: test-emr-stage-jvm.sh 80/0 (mutations MJ1-MJ10; MJ1 reproduces p14-sample-06 exactly); classpath 70/0; stage-script 102/0; run-script-tests 14 files PASS; terraform fmt/validate PASS; shellcheck style PASS.

Expected plan delta (not run): aws_s3_object.emr_stage, update in place, only.

Assumptions:
- The `hadoop envvars` output format was not observed on a node.
- The contents of spark-env.sh were not observed.
- Executors follow the NodeManager's JAVA_HOME, inferred from the MR tasks in p14-sample-06.

Risks:
- The Spark job has never run on a cluster.
- An unquoted personal value in an exception message would not be redacted from the excerpt (the record sits in the private SSE-KMS bucket).

---

<!-- source: agent-report-59.md -->

# Phase 14 agent report 59: infra-engineer (work order 13, plan for repair 25)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- sha256sum plan.tfplan = plan.sha256 = d6908f7753ba4457158faa39818d37e95f3debb846701d92d0fbe221dd551a31.
- metadata: git_sha 2a49cb01bee9897d4ba77af52f4b85b00423bbe5, tree_dirty false, image_tag = git_sha, 577638354140, us-east-1, s3, course.
- Terraform: "Plan: 9 to add, 4 to change, 9 to destroy."
- summary.json: replace 9, change 4, stateful_actions [], high_cost_creations [].
- The 13 actions listed in plan.txt match the classification below.

Actions:
- Replace: 9 task definitions (pipeline embed-enqueue, embed-work, storage-loader; service evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker). Only the image changes (310bf66 to 2a49cb0); revision :7 becomes :8.
- Update in place:
  - aws_s3_object.emr_stage: source_hash 6b3accc4... becomes 1b6e38a9db41f954e9e27474de388db7, matching the stage script MD5 at HEAD.
  - aws_iam_role_policy.pipeline_operator and pipeline_states: known after apply because they depend on task-definition ARNs; no IAM source change.
  - aws_sfn_state_machine.pipeline: known after apply because its definition embeds the revisioned pipeline task-definition ARNs; no workflow.tf change.
- aws_sns_topic_subscription.alerts_email: no action (confirmed by the human, no drift).
- Toggles unchanged: services off, NAT on, EMR/Neptune/ingress off.

Cost: about USD 0 incremental. Plan directory: infra/terraform/.terraform/plans/course/20261118T024304Z-defaults.

---

<!-- source: agent-report-60.md -->

# Phase 14 agent report 60: deploy-engineer (deploy of repair 25, plan d6908f77)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- reports/deployments/20261118T025021Z-2a49cb01bee9/deployment.json: SUCCEEDED, planSha256 d6908f77... (= approved), gitSha 2a49cb0, headSha 5e2dfe0.
- apply.log: "Apply complete! Resources: 9 added, 2 changed, 9 destroyed." The IAM policies were no-ops.
- outputs.json sha256 cf8d6979104a372cbe2d95e691b12583ffa24af6e394045a3102af422359b1e2.

Key fields:
- Exit 0; smoke 39/39; image digest sha256:b15d43d289fab1cb37b8e2d9c2c09d91f9b5ed3a94c5c00df2869529c8edfc02 (equals the local image ID); scan CRITICAL 0, HIGH 4.
- Task definitions at :8.
- emr_stage: 80277 B (equals the local file), new version.
- IAM statements identical: 7 and 19 statements, canonical hashes unchanged.
- State machine updated (UpdateStateMachine at 02:50:38Z). The :8 reference is inferred; the definition is KMS-hidden from the read-only principal.
- 0 alarms; 6/6 OK.
- SNS email subscription confirmed.
- 0 ECS services or tasks.
- Rollback target: 310bf66, revision :7.

---

<!-- source: agent-report-61.md -->

# Phase 14 agent report 61: deploy-engineer (bounded pipeline p14-sample-07: EMR stages all SUCCEEDED, FAILED in NameIndexLoad)

Received 2026-11-18. Held outside the repository.

Execution run-1fcd4ad627ed-p14-sample-07, 03:10:04Z-03:30:37Z (20 min 33 s); script exit 70.

States:
- CreateCluster: 5 min 46 s.
- HadoopStage SUCCEEDED: 5 min 59 s.
- EntityResolutionStage SUCCEEDED: 57 s. The JVM is /usr/lib/jvm/jre-17 from hadoop-envvars, class version 61 = jar 61.
- SparkStage SUCCEEDED: 3 min 6 s. The JVM is the same.
- TerminateCluster: 2 min 1 s, via the state machine (CloudTrail TerminateJobFlows by pipeline-states).
- RecordRunManifest: CREATED.
- MetricsLoad: 720 loaded (80 metric, 640 ranking), 0 rejected.
- NameIndexLoad: FAILED, exit 4. The loader log says: "LOAD_EXPORT_UNLISTED_FILE researchers/; LOAD_EXPORT_UNLISTED_FILE assignments/".
- EmbedEnqueue and EmbedWork: not entered.

Run IDs:
- Hadoop: run-da66dd4b66d881a084042b3630c9b5c5432886d099e57c46dd9a32835c39ab25 (73 objects).
- ER: run-b424fabbed09aadc3a79978637580616a070e904b1c47ff645e426d2661d71a9 (24 objects, including 11 zero-byte directory markers).
- Spark graph: run-34a0c96874df837ec5145717f230cd8a43c1eda806456f379adff65789a68fa2 (127 objects; markers at the root, load-manifests/ and reports/). This run is incomplete: no name index, no vectors.

Other observations:
- ECS: storage-loader:8 confirmed (3 tasks). embed-enqueue and embed-work were not exercised.
- Cluster j-00212323SMBL2REWWGS3, 24 normalized instance hours.
- Cost about USD 0.25.
- Alarm scholarchain-course-pipeline-failed is in ALARM (expected).

Cause: ErRunInput.scala:106-116 lists `<dir>/` and flags every non-part name. The zero-byte marker key `<dir>/` strips to the empty name. The markers were most likely created by S3A during the wrapper's `hadoop fs -copyFromLocal` publication.

Evidence (untracked):
- reports/deployments/pipeline-runs/20261118T033102Z-1fcd4ad627ed-p14-sample-07/
- reports/deployments/p14-sample-07-pipeline/

---

<!-- source: agent-report-62.md -->

# Phase 14 agent report 62: storage-engineer (repair 26, loaders tolerate S3 directory markers)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- Working tree: 7 modified files plus 1 new file, all under modules/storage.
- .claude/.last-test-run touched at 22:10:53 local, matching the reported `sbt check` exit 0 (markTestRun).
- HEAD 84398a6 (the p14-sample-07 evidence, committed by the human during the work).

STATUS: COMPLETE.

Changes:
- ObjectStore port: new ListedObject(location, size); isDirectoryMarker = key ends with "/" and size == Some(0). New DataListing.list drops markers at or below the prefix.
  - The default listObjects reports no size, so a wrapper that does not forward it fails closed.
  - Implemented by retrying, InMemoryObjectStore and S3ObjectStore (from ListObjectsV2 Size).
- All three listing call sites now use the marker-aware listing: ErRunReader (the root cause), EmbeddedUnitFile.verify, and ExportSource.objectStore (SparkLoadExport: metrics and neptune loads).
- Markers count toward MaxListing truncation (fails closed). They never count as parts, toward byte limits, or toward MissingDataset.

Why MetricsLoad passed: it lists only load-exports/researcher-metrics/, which had no marker. NameIndexLoad's prefixes researchers/ and assignments/ were exactly the marker keys.

Tests:
- DirectoryMarkerSuite 13/13; LoadExportSuite 14/14; AwsAdaptersSuite 18/18; LoaderCliSuite 22/22 (including a p14-sample-07 reproduction).
- Mutation check (isDirectoryMarker && false): 13 tests fail, reproducing the exact cloud error. Reverted.
- sbt check exit 0.

Residuals:
- rag ScopedObjectStore (IntegrationScope.scala:132, used only by rag BoundedIngestion it-* integration ingestion) and the rag test BreakableObjectStore do not forward listObjects, so they fail closed on markers. This is not on the pipeline path. Follow-up for rag-engineer.
- Assumption: ListObjectsV2 reports Size 0 for S3A markers (standard, not re-observed).

---

<!-- source: agent-report-63.md -->

# Phase 14 agent report 63: infra-engineer (work order 14, plan for repair 26)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- sha256sum plan.tfplan = plan.sha256 = 0f1faf98dc1ec8eb8ed17cb53890fdeb608ae943e08134b7f6d33b04f0e040fb.
- metadata: git_sha 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9, tree_dirty false, image_tag = git_sha, 577638354140, us-east-1, s3, course.
- Terraform: "Plan: 9 to add, 3 to change, 9 to destroy."
- stateful_actions []; high_cost_creations [].
- The 12 actions listed in plan.txt match the classification below.

Actions:
- Replace: 9 task definitions, image 2a49cb0 to 3d9675f, revision :8 to :9.
- Update in place: aws_sfn_state_machine.pipeline (revisioned ARNs), aws_iam_role_policy.pipeline_operator and pipeline_states (known after apply; no IAM source change).
- aws_s3_object.emr_stage: no change.
- No security-group, EMR, Neptune, NAT, KMS or services changes.

Cost: about USD 0 incremental. Plan directory: infra/terraform/.terraform/plans/course/20261118T042227Z-defaults.

---

<!-- source: agent-report-64.md -->

# Phase 14 agent report 64: deploy-engineer (deploy of repair 26, plan 0f1faf98)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- deployment.json: SUCCEEDED, planSha256 0f1faf98... (= approved), gitSha 3d9675f, headSha e4a6942.
- apply.log: "Apply complete! Resources: 9 added, 1 changed, 9 destroyed."
  - The only resources touched were the 9 task definitions (create and destroy) and aws_sfn_state_machine.pipeline (modify).
  - That is a subset of the approved plan; the IAM policies were no-ops.
  - Checked because the harness safety monitor flagged the run as a "production deploy". Nothing was found outside the approved plan.
- outputs.json sha256 a074e8637549f679b0ddf09917abaa5fee7c17608547dd3dcbb198c3e9cb34dc.

Key fields:
- Exit 0; smoke 39/39; image digest sha256:b042fa0ea7835a56724ef477e1d6c999bbfdb7343b4bbcf1904debe3eb6a8e2a (equals the local image ID); scan CRITICAL 0, HIGH 4.
- Task definitions at :9.
- IAM canonical hashes unchanged (891228e9..., 05eb319f...).
- emr_stage unchanged (80277 B, same version).
- 0 alarms; pipeline-failed back to OK since 03:46:10Z.
- SNS subscription confirmed.
- Rollback target: 2a49cb0, revision :8.

---

<!-- source: agent-report-65.md -->

# Phase 14 agent report 65: deploy-engineer (bounded pipeline p14-sample-08: SUCCEEDED end to end)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- script-output.log ends with "RESULT PASS execution run-b75d5aef8bc5-p14-sample-08 succeeded", exit 0.
- The run manifest has 4 SUCCEEDED statuses and contains graph run run-ca9c3d30....

Execution: 04:43:25Z-05:28:42Z (45 min 17 s). Script exit 0. This is the first full success.

States:
- CreateCluster: 5:01.
- Hadoop: 6:48.
- ER: 1:01 (Java 17).
- Spark: 3:02 (Java 17).
- TerminateCluster: via the state machine (CloudTrail: pipeline-states).
- RecordRunManifest: CREATED.
- MetricsLoad: 720 loaded (80 metric, 640 ranking), 0 rejected.
- NameIndexLoad: 86 loaded (42 candidates, 44 names), 0 rejected. Repair 26 was confirmed in the cloud: 12 ER markers were present and tolerated.
- EmbedEnqueue: 222 units (researcher-profile 80, community 40, path 35, topic 32, work 23, institution 12).
- EmbedWork:
  - Session 1 wrote 143 vectors, then exit 9 INCOMPLETE after 497 Bedrock InvocationThrottles.
  - A 20 min wait followed.
  - Session 2 wrote 79 vectors and drained the queue.
  - Total 222 vectors; DLQ 0. Model amazon.titan-embed-text-v2:0, dim 1024.

Run IDs:
- Hadoop: run-67771513d0679ac7f028f28b4b71443fdd857e0f17e70460727dbebb22f0fccf.
- ER: run-19fac4e6bd8f7f78cba4208025ac8dcb8d27a11f6ef09f0a3a4c7c4534519adf.
- Spark graph: run-ca9c3d303757ff3416c05498816b76591c6e63c00ff110cd29e5382812a3e765 (candidate services_graph_run_id; manifest, metrics, name index and embeddings present; no Neptune).
- RAG: run-e72907954ecc227b9c44a70ac30f7bfa74ae0a07365f71b2946421030943acc4.

Other observations:
- ECS: storage-loader:9, embed-enqueue:9 and embed-work:9 confirmed, image digest b042fa0e....
- Cluster j-01640662XCU1YN84FVI8, 1 primary plus 1 core, 16 normalized instance hours.
- All 6 alarms OK.
- Cost about USD 0.20.

Risks and residuals:
- Bedrock throttling at worker concurrency 4. Recovery relied on the 20 min inter-session wait.
- EmbedEnqueue's --code-version is C (image tag), not P. Confirm this is intended.
- The EmbedEnqueue log prints the run-manifest URI with the account placeholder (redaction likely).
- The ER publication still creates directory markers (tolerated now).
- Vector counts per index and the job counters were not read directly: KMS denied.

Evidence (untracked):
- reports/deployments/pipeline-runs/20261118T052900Z-b75d5aef8bc5-p14-sample-08/
- reports/deployments/p14-sample-08-pipeline/

---

<!-- source: agent-report-66.md -->

# Phase 14 agent report 66: infra-engineer (work order 15 / repair 27, deploy 2 preparation)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- target/check/20261118T063341Z-9ec5568bedf3: "RESULT PASS all 11 gates passed"; script tests 16 files PASS.
- Diff: 18 tracked files (413+/62-) and 4 new files.
- The allowed client IP literal no longer appears in any tracked file outside docs/agent-runs and reports; both tfvars files contain 0 IPv4 literals.

STATUS: COMPLETE. No BLOCKED-ON.

A. course.tfvars:
- enable_services and enable_ingress true.
- services_graph_run_id run-ca9c3d30...; services_er_run_id run-19fac4e6....
- Desired counts: query/jobs/evidence/explain-api 1; graph-api 0 (its readiness and every route need Neptune, which is off); query-worker 0 (the smoke query is synchronous).
- New guard: ingress requires a non-empty ingress_allowed_cidrs.

B. Neptune-off audit: query-api startup and the readiness of the 4 running APIs do not touch Neptune. The smoke query "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?" becomes RESEARCHER_RANKING / DISTINCT_COAUTHOR_COUNT, answered from DynamoDB metrics plus S3 Vectors context. Synthesis model us.anthropic.claude-haiku-4-5-20251001-v1:0 (Converse); embedding model titan-embed-text-v2. Whether Haiku's output passes validation and verification is UNVERIFIED in the cloud.

C. Allowed client CIDR:
- ingress_allowed_cidrs is now sensitive and comes from TF_VAR_ingress_allowed_cidrs; the literal is removed from both tfvars.
- for_each uses nonsensitive(toset(...)), so the state address is the same and alb_https should show no change.
- scripts/lib/ingress.sh redacts plan, apply and cleanup output; plan.sh scans and fails with exit 31 on any trace.
- plan.sh, deploy.sh (gates 2 and 5) and cleanup.sh refuse a missing, malformed or mismatched value, naming the variable only. The cleanup argument grammar is unchanged.

D. API-key procedure (infra/terraform/README.md "Smoke-test API key"):
- principalId smoke-test; scopes query:write, jobs:read, evidence:read, explain:read.
- Digest: SHA-256 of the UTF-8 bytes, lowercase hex.
- The secret currently has NO value. It must be written before deploy.sh, because tasks read it at start.

Expected plan delta: 41 to add, 2 to change, 9 to destroy.
- Create 32: Cloud Map, 6 ECS services, ALB, 5 target groups, listener, 5 rules, Route 53 alias, 7 alarms.
- Replace 9 task definitions.
- Update: state machine and terraform_data.toggle_guards.
- No alb_https, certificate, IAM or stateful changes.

Cost: about USD 2.5/day new, about USD 3.8/day for the whole environment (about USD 77/month new). This reaches the USD 25 monthly budget in about 6.5 days.

Tests: test-ingress-cidrs 88/0; test-terraform-ingress 12/0 (with a mutation); check.sh 11/11; checkov 751 passed, 0 failed.

Environment variables (names only):
- plan.sh: AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs.
- deploy.sh: those, plus SCHOLARCHAIN_SMOKE_API_KEY.

Risks:
- Haiku's answer validation in the cloud is unverified. If the smoke test fails, there is no earlier service revision to roll back to.
- The redaction is a text filter.
- cleanup.sh writes *.tfplan under reports/deployments/cleanup/; these should go in .gitignore (build-engineer).
- The old literal remains in history and in docs/agent-runs/reports.

---

<!-- source: agent-report-67.md -->

# Phase 14 agent report 67: infra-engineer (repair 28, review 32 fixes)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- target/check/20261118T074509Z-9ec5568bedf3: "RESULT PASS all 11 gates passed".
- The allowed client IP literal is absent from infra/, scripts/, ingress.sh and test-ingress-cidrs.sh.
- 22 changed or new paths in total (repairs 27 and 28).

Fixes:
1. MAJOR (reason-line leak):
   - sc_redact_ingress no longer ends an alb_https block on `  # (` reason lines or `-/+`/`+/-` openers (a second leak found during the repair).
   - It redacts every IPv4 literal on alb_https lines, on because-key lines, inside alb_https blocks and in diagnostics whose `with` names alb_https.
   - sc_ingress_leak_scan was rewritten to be context-based and independent of the environment; there are no false failures on VPC, 0.0.0.0/0, prefix lists or version strings.
   - New sc_ingress_scrub_file backstop: deploy.sh runs it on apply.log; cleanup.sh runs it from an EXIT trap over its evidence logs.
   - New sc_ingress_state_match: cleanup.sh --execute refuses (exit 11) before X1/X2 when the state CIDR and the variable differ.
   - The cleanup dry-run grammar is unchanged.
   - The documented guarantees and limits are corrected.
2. Expected delta: "41 to add, 4 to change, 9 to destroy" (the 2 IAM policy re-renders were added); emr_stage is listed as no change.
3. API-key block: step 4 is gated on sc_ok. Step 3 checks the document; the new step 5 reads it back and prints only match or mismatch. It could not be exercised under stubs (the guard refused); verified by bash -n and shellcheck only.

Also: a README note to export TF_VAR_ingress_allowed_cidrs and SCHOLARCHAIN_SMOKE_API_KEY only in the deploy terminal.

Tests:
- test-ingress-cidrs: 149 passed, 0 failed (reason-line scenarios a/b/c, mutations I, scrub, state match, wiring).
- test-terraform-ingress: 12 passed, 0 failed.
- The redaction was run over 132 real plan files on disk: all pass the scan afterwards, with line counts preserved.
- checkov: 790 passed, 0 failed.
- check.sh: 11/11.

Residuals:
- An old CIDR outside every alb_https context is not recognised.
- The terminal stream is filtered but not scanned.
- Gitignored pre-repair plan logs on disk still hold the literal.

---

<!-- source: agent-report-68.md -->

# Phase 14 agent report 68: infra-engineer (work order 16, deploy 2 plan: BLOCKED)

Received 2026-11-18. Held outside the repository.

STATUS: BLOCKED-ON human architect.

- scripts/plan.sh --env course stopped in preflight, exit 2: "TF_VAR_ingress_allowed_cidrs must be an HCL list of quoted IPv4 CIDR strings ... (value not printed)" (scripts/lib/ingress.sh:71-74). It stopped before terraform init, so no plan directory exists and no state was read.
- Image precondition: the local image scholarchain-services:77bd7d2 exists (image ID sha256:f50ebafc..., label revision 77bd7d2, package manifest target/package/20261118T211958Z-77bd7d228376, dirty false). The ECR tag is pushed by deploy.sh after approval; the current deployed tag 3d9675f has digest sha256:b042fa0e....
- No files changed; the tree is clean at 77bd7d2.
- Guard over-block noted: a glob-pattern string test was read as naming a gated script.

Orchestrator verification (yes/no shape tests only; value never printed): the variable is 14 characters long, with no brackets, no quotes, no CR and no spaces. So it is almost certainly a bare CIDR, not the HCL list form.

---

<!-- source: agent-report-69.md -->

# Phase 14 agent report 69: infra-engineer (work order 16 re-issue, deploy 2 plan)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- sha256sum plan.tfplan = plan.sha256 = 3cba909f72ca3f5b9f9a426c2c68130237e1d0405e899c2a2328088d98b3ba07.
- metadata: git_sha 77bd7d22837614845f4d8f7df1d598ab68584bc6, tree_dirty false, image_tag = git_sha, 577638354140, us-east-1, s3, defaults, course.tfvars.
- "Plan: 41 to add, 4 to change, 9 to destroy." (matches the expected delta).
- stateful_actions [] and stateful_deletions_or_replacements [].
- alb_https appears 0 times in plan.txt; no security-group resource has an action (security_groups matches are attributes of the new ECS services and ALB).
- 0 IPv4 literals in metadata.json, plan.log, plan.sha256, plan.txt and summary.json. plan.tfplan holds the input values by Terraform design and stays local.

Actions:
- Create 32: Cloud Map namespace + 5 services, 6 ECS services (query/jobs/evidence/explain-api 1, graph-api 0, query-worker 0), ALB, HTTPS listener, 5 target groups, 5 listener rules, Route 53 alias, 7 alarms (5 alb_unhealthy, api_5xx, startup_failures).
- Replace 9 task definitions (image 3d9675f to 77bd7d2; services get the served ER and graph run IDs).
- Update in place: state machine, terraform_data.toggle_guards, IAM role policies pipeline_states and pipeline_operator (re-renders, known after apply).

Cost: about USD 2.5/day new, about USD 3.8/day for the whole environment. Agent suggested cost_bound_usd 25; the orchestrator kept 20, as in every earlier plan approval.

Plan directory: infra/terraform/.terraform/plans/course/20261118T213343Z-defaults.

---

<!-- source: agent-report-70.md -->

# Phase 14 agent report 70: deploy-engineer (deploy 2, plan 3cba909f: FAILED, no rollback target)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- deployment.json result VERIFICATION_FAILED_NO_ROLLBACK_TARGET.
- smoke-test.json: 8 failures; smoke-rerun-1/smoke-test.json: 4 failures (E1 detail "no cited evidence ID and bundle ID to fetch (Q1/Q2 failed)").
- No IPv4 literal in the deployment directory or the release record.
- Untracked: reports/deployments/20261118T214058Z-77bd7d228376/ and reports/releases/20261118T214058Z-77bd7d228376.md.

Deploy: deploy.sh 21:40:58Z-21:47:24Z, exit 50. Gates 1-5 passed. Apply "41 added, 2 changed, 9 destroyed" (the 2 IAM re-renders were no-ops). ECR tag 77bd7d2 = sha256:f50ebafc63778c53ee9bf9275ba5c98f54bc7e34b86ad57e6337febfce999f35 = the digest on every running task. Task definitions :10. query/jobs/evidence/explain-api 1/1, rollout COMPLETED; graph-api and query-worker 0/0 by design. All 4 target groups healthy. 13 alarms OK.

Smoke:
- First run: H2 504, Q1 abstained, Q2 0 claims, E1, X1 504, H4 jobs/explain 504 (first-request TIMEOUT at about 2.8 s against timeoutMs 3000; cleared on the re-run).
- Re-run: Q1 abstained (qry-358b9131-...), Q2 0 claims, E1, H4 evidence-api still failing. H2, X1 and H4 jobs/explain pass.

Likely cause (inference): Bedrock metrics for us.anthropic.claude-haiku-4-5-20251001-v1:0 show 3 invocations, 0 errors and 0 throttles, OutputTokenCount exactly 2048 each time (= maxOutputTokens 2048, config line 234), latency 14.6/8.8/8.5 s. ModelPort rejects a truncated reply (OUTPUT_TRUNCATED / OUTPUT_BUDGET_EXCEEDED), so the answer abstains. synchronousDeadlineMs is 15000, so raising the cap alone would push the call past the deadline.

Rollback: pre-deploy-state services {}, no rollback target; rollback.sh not invoked; no manual mutation. Services remain up on :10.

Observability gaps: the abstention reason is not logged and smoke-test.sh does not record the abstention code or missingEvidence.

Proposed routing: rag-engineer (synthesis output size against the 2048 cap, abstention reason logging); infra-engineer (config values, smoke-test.sh recording); service-engineer (first-request dependency timeout).

---

<!-- source: agent-report-71.md -->

# Phase 14 agent report 71: rag-engineer (work order 17 / repair 29, synthesis output size and abstention reasons)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- Changes confined to modules/rag/** and prompts/** (11 modified, 4 new).
- .claude/.last-test-run touched 16:49:45 local; reported sbt check all green (rag 327 passed, 3 ignored; total time 707 s).

Diagnosis (from code): v1 output schema made all 9 assertion fields required and the v2 prompt told the model to write unused fields as null; a ranked value took two assertions (METRIC_VALUE + RANK_POSITION), each repeating a 64-hex researcher ID; no claim-count bound in the prompt; summary 1500 chars and missingEvidence 10 x 300 allowed; no compact-JSON instruction. Estimated about 1950-2970 output tokens for a correct top-5 answer, consistent with the observed 2048 cut-off. StructuredCaller rejected the max_tokens stop as OUTPUT_TRUNCATED; deadline left no useful retry.

Changes:
- answer-synthesis-v3 prompt and answer-synthesis-output-v2 schema (v2/v1 kept, registered): compact JSON, at most claimBudget claims, RANKING shape = one METRIC_VALUE with value and rank per researcher, short claims and summary, at most 3 missingEvidence items, unused fields omitted. Schema accepts the v1 label as a transition for tests/adversarial fixtures.
- Decode expands a ranked METRIC_VALUE into METRIC_VALUE + RANK_POSITION, so the verifier sees v1 assertions.
- Plan block gains answerShape and claimBudget (output-size-v1); the smoke question gets claimBudget 5. Estimated output after: about 820-950 tokens.
- Retry stops when the remaining deadline is shorter than the last attempt.
- WorkflowResult.abstention (abstention-reason-v1) with code, stage, attempts, stop reason, token counts; also written to the audit record as a stage issue (visible via /v1/explain).

Follow-ups: service-engineer to log Abstention.logFields at the query completion sites (QueryService.scala:45 drops it); infra-engineer optional maxClaims 12 -> 9; test-engineer to move adversarial fixtures to the v2 label.

---

<!-- source: agent-report-72.md -->

# Phase 14 agent report 72: service-engineer (work order 18 / repair 30, warm-up and abstention logging)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- Changes confined to modules/services/** (10 modified, 4 new); repair 29 untouched.
- .claude/.last-test-run touched 17:25:09 local; reported sbt check exit 0 (services 215).

Defect A (first-request TIMEOUT): the ALB health check is /healthz (ingress.tf:48), which never calls a dependency, so tasks took traffic with cold SDK clients. Fix: ServiceRunner runs a bounded parallel warm-up (one read of a never-stored probe key per dependency, through existing storage ports, operations already performed) before binding the HTTP server; /readyz is gated NOT_READY [warm-up: DOWN] until warm-up ends. Budget min(apiCallAttemptTimeoutMs, 30000) = 20000 ms for course. Never throws; logs one warmup_completed / warmup_failed line with fixed reason codes. On failure the server still binds (no crash loop) and the existing readiness probes decide. graph-api without Neptune: binds after at most the budget, /readyz 503 graph-store DOWN, as before. Query-api does not warm Bedrock, S3 Vectors or Neptune.

Defect B (abstention not logged): AnswerEngine.answerOutcome returns the abstention; QueryService and QueryWorker log one query_abstained line with queryId (jobId for the worker) and Abstention.logFields; no question, summary, names, principal or key. HTTP responses and core unchanged; source compatibility kept for tests/adversarial.

Tests: WarmUpSuite 7, WarmUpStartupSuite 6, AbstentionLogSuite 5, plus adapted suites.

Follow-ups: keep health_check_grace_period_seconds >= 60 (now 90); runbook entries for the new log events (documentation-engineer); deploy-engineer to confirm warmup_completed per task on deploy 3; optional externalized warm-up budget (domain-engineer).

---

<!-- source: agent-report-73.md -->

# Phase 14 agent report 73: infra-engineer (work order 19 / repair 31, maxClaims and smoke abstention diagnostics)

Received 2026-11-18. Held outside the repository.

Orchestrator verification:
- check.sh target/check/20261118T233922Z-5d4d65fb5d65: RESULT FAIL, 1 gate (G6 dataset validation: ModuleNotFoundError: No module named 'yaml'). All other gates PASS, including G5 sbt check and G9 script tests (17 files).
- Cause of G6 (environmental): this Claude Code session was relaunched from a new terminal whose PATH puts /home/linuxbrew/.linuxbrew/bin/python3 (no PyYAML) before /usr/bin/python3 (PyYAML 6.0.3). The earlier runs today passed all 11 gates.

Changes:
- infra/config/scholarchain-config-course.yaml: ragRuntime.maxClaims 12 -> 9 (core range 1..50; (2048-200)/200 = 9).
- scripts/smoke-test.sh (schema smoke-test-v4): http.abstentions[] records check, queryId, claims, reason and stop-reason codes from the summary, explain issues and model attempts (codes only, fixed patterns, no text, key or IPv4). Pass/fail unchanged.
- New scripts/tests/test-config-rag-runtime.sh (6/0); test-smoke-test.sh 280/0; stubs/curl abstention scenarios; scripts/README.md section.

Findings:
- The services read the config baked into the image (packaging/services/Dockerfile). Terraform also uploads it under a sha256 key, so the next plan replaces aws_s3_object.pipeline_config, updates terraform_data.config_guards and the state machine, and changes the pipeline_config output. run-bounded-pipeline.sh refuses until that deploy.
- Warm-up tolerance: deploy.sh waits with aws ecs wait services-stable, which implies target health; grace period 90 s covers JVM start, up to 20 s of warm-up and two health checks. No change needed.
- test-config-rag-runtime.sh reads constants from repair 29's Synthesis.scala: commit repairs 29-31 together.

---

<!-- source: agent-report-74.md -->

# Phase 14 agent report 74: infra-engineer (work order 20, check.sh rerun for repairs 29-31)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- target/check/20261119T002038Z-5d4d65fb5d65/check.log:2492 "==> [check] RESULT PASS all 11 gates passed".
- Every uncommitted change is under modules/rag, modules/services, prompts, infra/config or scripts.

Run: `PATH="/usr/bin:$PATH" ./scripts/check.sh` (system Python with PyYAML first; the previous G6 failure was environmental). G5 sbt check 844 s; G6 dataset validation PASS; G9 script self-tests 17 files PASS; G10/G11 terraform fmt and validate PASS.

Residual: check.sh depends on which python3 the launching shell resolves first.

---

<!-- source: agent-report-75.md -->

# Phase 14 agent report 75: infra-engineer (work order 21, deploy 3 plan)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- sha256sum plan.tfplan = plan.sha256 = 31a816ed1eeb1f519b1dc7e6eb7ac86a81368293f226d39edf4c41dd0621b644.
- metadata: git_sha 539dba9b5dc25ab2d97ce0fdd0fca134a8c749c4, tree_dirty false, image_tag = git_sha, 577638354140, us-east-1, s3, defaults, course.tfvars.
- "Plan: 10 to add, 10 to change, 10 to destroy."
- Actions: 9 task definitions replaced; aws_s3_object.pipeline_config replaced; 6 ECS services, state machine, config_guards and 2 IAM role policies updated in place.
- stateful_actions [], stateful_deletions_or_replacements [], high_cost_creations []. alb_https appears 0 times in plan.txt.
- The only IPv4 literals in the text files are 0.0.0.0 (the services' bind address from the config content).

Details: image 77bd7d2 to 539dba9 (revisions :11; skip_destroy keeps :10 registered as the rollback target); config object key afacc652... to fa43d143... (maxClaims 12 -> 9); the old config object is deleted by the replacement; earlier run manifests cite the old key and git holds identical content (sha256 afacc652... verified at 77bd7d2). Cost about USD 0 incremental; the environment stays at about USD 3.8/day.

Plan directory: infra/terraform/.terraform/plans/course/20261119T005941Z-defaults.

Human decision (2026-11-19, in session): accepted that plan 31a816ed replaces aws_s3_object.pipeline_config, deleting the old config object at config/course/afacc652.../scholarchain-config.yaml (earlier run manifests cite it; git holds identical content).

---

<!-- source: agent-report-76.md -->

# Phase 14 agent report 76: deploy-engineer (deploy 3, plan 31a816ed: FAILED, rollback failed)

Received 2026-11-19. Held outside the repository.

Deploy: deploy.sh 01:39:09Z, exit 61 at about 01:43:54Z. Gates 1-5 passed. Apply "10 added, 8 changed, 10 destroyed" (2 IAM re-renders no-op). pipeline_config replaced (afacc652... deleted, human-accepted; new key fa43d143...). Image sha256:f760138a7900f3bfe4824bbf79bb65a535f369034572b396c33cb5f572ead346 on every running task; 9 task definitions :11. Services stable 01:41:55Z-01:42:25Z. warmup_completed elapsedMs: query-api 798, explain-api 4906, evidence-api 3593, jobs-api 4795; no warmup_failed. 13 alarms OK; 4 target groups healthy.

Smoke (smoke-test-v4): 70 checks, 66 PASS, 4 FAIL (Q1, Q2, E1, H4 evidence-api), one cause. The cold-start 504s are gone (H2 404, X1 200, H4 jobs/explain pass).
- Q1 qry-cf00dc3a-2c8b-4db9-bf37-fe7f4c01f639: abstained, 0 claims; reasons SYNTHESIS_FAILED, DEADLINE_EXCEEDED, OUTPUT_INVALID; explain issue answer-synthesis:OUTPUT_INVALID; attempt 1 INVALID_OUTPUT, outputTokens 1051.
- query_abstained log: OUTPUT_INVALID, answer-synthesis, modelAttempts 1, stop end_turn, outputTokens 1051/2048, retriesStoppedByDeadline true.
- Bedrock: 1 invocation, OutputTokenCount 1051, InputTokenCount 4776, latency 6590 ms, no errors or throttles.
- So repair 29 fixed the truncation (2048 -> 1051, end_turn), but the reply failed schema validation or decode; the specific violation is not in the evidence (codes only).

Rollback: deploy.sh ran rollback.sh --from-deploy (target :10). The rollback state machine execution rollback-query-api-20261119T014347Z FAILED: CloudTrail UpdateService AccessDenied, role scholarchain-course-service-rollback-states lacks iam:PassRole on scholarchain-course-ecs-execution. Its only policy (inline service-rollback) has no iam:PassRole. deployment.json ROLLBACK_FAILED, exit 61. Nothing changed: all services on :11, steady, matching Terraform state. Not redriven; no manual mutation.

Evidence (untracked): reports/deployments/20261119T013909Z-539dba9b5dc2/, reports/releases/20261119T013909Z-539dba9b5dc2.md. 0 IPv4 literals.

Routing: infra-engineer (rollback IAM PassRole defect; S6 checks only that the state machine is ACTIVE); rag-engineer (OUTPUT_INVALID and the retry budget under the deadline); human (disposition).

---

<!-- source: agent-report-77.md -->

# Phase 14 agent report 77: infra-engineer (work order 22 / repair 32, rollback role iam:PassRole)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- target/check/20261119T021714Z-cf5421220e24/check.log:2523 "RESULT PASS all 11 gates passed".
- Changes under infra/terraform and scripts only (6 modified, 3 new); deploy-3 evidence untouched.

Diagnosis: the service-rollback state machine's ecs:updateService runs as service_rollback_states, which had no iam:PassRole. Each service task definition names the shared execution role and its own task role (verified for the six :10 targets by DescribeTaskDefinition). AWS docs (CodePipeline ECS action, ECS CodeDeploy role, AmazonECS_FullAccess) require iam:PassRole on those roles for UpdateService.

Fix: statement PassServiceTaskRoles in data.aws_iam_policy_document.service_rollback_states: iam:PassRole on exactly 7 ARNs (execution role + 6 task roles; loader role excluded), condition StringEquals iam:PassedToService = ecs-tasks.amazonaws.com. ecs:UpdateService unchanged.

Other paths: pipeline_states already has PassPipelineTaskRoles; release_deployer and pipeline_operator have no ECS write actions; incident rollback uses the same state machine. No other instance.

Tests: service_rollback_passrole.tftest.hcl (mocked provider) and test-terraform-service-rollback-passrole.sh (24/0, 7 mutations); helpers moved to scripts/tests/lib/tf-mutate.sh (KMS test 49/0). checkov 790/0/29 (= HEAD baseline).

Expected plan: at the deployed SHA, change 1 (the inline policy only); at a new commit, plus the usual task-definition replacements and re-renders.

Risks: UNVERIFIED whether PassRole is the only missing permission and whether ECS sends ecs-tasks.amazonaws.com as PassedToService for UpdateService; only a real rollback proves it.

---

<!-- source: agent-report-78.md -->

# Phase 14 agent report 78: infra-engineer (work order 23 / repair 33, per-service rollback binding)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- target/check/20261119T025117Z-cf5421220e24/check.log:2613 "RESULT PASS all 11 gates passed".
- Changes under infra/terraform and scripts only (on top of repair 32).

Changes:
- iam.tf: the single UpdateService statement (service/<cluster>/*, <prefix>-*:*) replaced by a dynamic statement per service: resource service/<prefix>-cluster/<svc> (the ECS service name is the bare key), conditions ArnEquals ecs:cluster and ArnLike ecs:task-definition = task-definition/<prefix>-<svc>:*. PassServiceTaskRoles unchanged. Policy about 4.2 KB of 10,240.
- scripts/rollback.sh: new gate "target families" (via scripts/lib/rollback-target.sh) after preflight reads, before authorization and any AWS call (also for --dry-run): each target must be arn:...:ecs:<region>:<account>:task-definition/<prefix>-<service>:<rev>; exit 62 otherwise (new code in common.sh). Argument grammar unchanged; cleanup.sh untouched.
- Tests: tftest asserts 6 per-service statements, exact shape, no wildcard, correct binding; script test 38/0 with mutations g-l (including the review-35 query-worker -> query-api case); test-rollback-target-lib.sh 69/0 (gate text and position checked in rollback.sh, an identical copy evaluated against fixtures, since tests may not run gated scripts). checkov 790/0/29.
- The deploy 3 pre-deploy-state.json has the shape the gate accepts.

Expected plan at the deployed image tag: change 1 (aws_iam_role_policy.service_rollback_states).

---

<!-- source: agent-report-79.md -->

# Phase 14 agent report 79: rag-engineer (work order 24 / repair 34, NOT_A_JSON_OBJECT synthesis replies)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- Changes confined to modules/rag/** and prompts/** (10 modified, 2 new); repairs 32-33 committed by the human as 91635f6 (and deploy-3 evidence as f13ff0b) before review.
- Reported sbt check exit 0 (rag 337 passed, 3 ignored).
- Prefill support: the claude-api skill reference lists assistant-turn prefill as returning 400 on Opus/Sonnet 4.6 and later, and as a breaking change only when moving from Haiku 4.5 to Haiku 5.5; so Haiku 4.5 supports a final assistant-turn prefill (Anthropic API). Bedrock Converse passing it through is not verified in this repository.

Diagnosis: the Converse request sent the 10.3 KB v3 prompt as system with one format sentence near its start, one user message ending with a data block, no prefill; checkReply rejected any trimmed reply not starting with { and ending with }. Exact deploy-3 reply shape unknown (text never stored); fence most likely.

Changes:
- answer-synthesis-v4 = v3 plus a closing "Reply format" paragraph (v3 kept, registered).
- Assistant prefill "{" on the synthesis request (ModelRequest.prefillObjectBrace); ReplyShape.reassemble adds "{" only when the reply continues with " or }.
- Opt-in fence acceptance (ModelRequest.acceptFencedJson) for synthesis only: exactly one ``` or ```json fence holding exactly one object, nothing outside; everything else rejected; strict default for other callers; schema, parse, decode and verification unchanged.
- Shape classes (reply-shape-v1): REPLY_JSON_OBJECT, REPLY_FENCED_JSON accepted; REPLY_EMPTY, REPLY_LEADING_PROSE, REPLY_NOT_AN_OBJECT, REPLY_TRAILING_TEXT, REPLY_MULTIPLE_OBJECTS, REPLY_UNTERMINATED_OBJECT, REPLY_FENCED_WITH_PROSE, REPLY_FENCE_UNCLOSED, REPLY_FENCE_NOT_JSON rejected. Reason "NOT_A_JSON_OBJECT (<shape>)"; Abstention.replyShape and an eighth query_abstained field; audit issues per non-bare shape (picked up by smoke explainIssues).
- Tests: ReplyShapeSuite 10/10 plus updated suites; adversarial suites unchanged and passing.

Risks: Bedrock Converse acceptance of the prefill unverified offline (if rejected: every synthesis MODEL_PERMANENT, fail-closed, visible in logs; undo requires a code change). Follow-ups: test-engineer adversarial cases for the synthesis request; service-engineer doc comment for the eighth log field; optional smoke replyShape recording. Recommended human pre-deploy check: sbt ragIntegration (real Bedrock, one call).

---

<!-- source: agent-report-80.md -->

# Phase 14 agent report 80: infra-engineer (work order 25, deploy 4 plan)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- sha256sum plan.tfplan = plan.sha256 = a7dcc529b1d3f420e93878c74aedcf987934ec05ee3e7889480f5e4759c2178d.
- metadata: git_sha f54ce9e35303f579c25b652c9753807de7be76ef, tree_dirty false, image_tag = git_sha, 577638354140, us-east-1, s3, defaults, course.tfvars.
- "Plan: 9 to add, 10 to change, 9 to destroy."
- Actions: 9 task definitions replaced; 6 ECS services, the pipeline state machine and 3 IAM role policies (pipeline_operator, pipeline_states, service_rollback_states) updated in place.
- stateful_actions [], stateful_deletions_or_replacements [], high_cost_creations []; alb_https 0 times; 0 IPv4 literals other than 0.0.0.0.
- service_rollback_states: PassServiceTaskRoles present; 6 per-service UpdateService Sids replace UpdateServiceTaskDefinitionOnly (agent detail: each bound to one service ARN and its own family; 7 PassRole resources with ecs-tasks.amazonaws.com).

Details: image 539dba9 to f54ce9e (:11 to :12, skip_destroy keeps :11); no pipeline_config change; rendered policy JSON known after apply (the document references replaced task-definition families). Cost about USD 0 incremental.

Plan directory: infra/terraform/.terraform/plans/course/20261119T040457Z-defaults.

---

<!-- source: agent-report-81.md -->

# Phase 14 agent report 81: deploy-engineer (deploy 4, plan a7dcc529: smoke FAILED, automatic rollback SUCCEEDED)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- deployment.json result ROLLED_BACK.
- smoke-test.json http.query: idempotencyKey smoke-f54ce9e35303-20261119T041312Z-2918363, SYNC, timeoutMs 20000 (allows a no-cost idempotent replay of the stored answer).

Deploy: deploy.sh 04:09:08Z to about 04:17:01Z, exit 50. Apply "9 added, 8 changed, 9 destroyed" (pipeline IAM re-renders no-op; service_rollback_states updated). Image sha256:2b379543ed1b1f6cb49975b061e2001a15bc6853a903828f06e6c3ad21ba4aeb on all :12 tasks. warmup_completed 665-4694 ms.

Smoke: 70 checks, 66 PASS, 4 FAIL (Q1, Q2, E1, H4 evidence-api), one cause.
- Q1 qry-be422860-0573-4628-95b8-0b4c60829d15: abstained, 0 claims; reasons SYNTHESIS_FAILED, DEADLINE_EXCEEDED, OUTPUT_INVALID; explain issue answer-synthesis:OUTPUT_INVALID only (no REPLY_* code); attempt 1 INVALID_OUTPUT, outputTokens 1340.
- query_abstained: OUTPUT_INVALID, stop end_turn, 1340/2048, retriesStoppedByDeadline true, no replyShape field. POST latency 10518 ms.
- Bedrock: 1 invocation, InputTokenCount 4856, OutputTokenCount 1340, latency 6807 ms, no errors. The prefill was accepted (no MODEL_PERMANENT).
- Inference: the reply passed the shape check as a bare object (no replyShape, no REPLY_* issue), so repair 34 fixed NOT_A_JSON_OBJECT; OUTPUT_INVALID now comes from a later step (malformed JSON, schema or decode). The specific violation is only in the answer summary text.

Rollback (first real use of the repairs 32-33 role): rollback.sh gates passed; 6 service-rollback executions SUCCEEDED (query-api, query-worker, evidence-api, explain-api, jobs-api, graph-api), CloudTrail UpdateService with no errorCode; steady 04:14:58Z-04:16:56Z; revision 539dba9 verified. Services now on :11 (539dba9, prompt v3).

Drift: Terraform state references :12 for the services; the pipeline task definitions, state machine and IAM changes stay applied. Plan a7dcc529 applied and stale; a fresh plan is needed for the next deploy.

Evidence (untracked): reports/deployments/20261119T040908Z-f54ce9e35303/, reports/releases/20261119T040908Z-f54ce9e35303.md.

---

<!-- source: agent-report-82.md -->

# Phase 14 agent report 82: rag-engineer (work order 26 / repair 35, researcherId schema drift)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- Changes confined to modules/rag/** and prompts/**; the human committed the deploy-4 evidence as 1b05f71.
- .claude/.last-test-run touched 23:15:10 local; reported sbt check exit 0 (rag 348 passed, 3 ignored).

Diagnosis: answer-synthesis-v4 itself wrote "one researcherId" for 7 assertion kinds (only one earlier definition of the researcherIds array), the RANKING rule named no fields, there was no literal example, and every metric-record-v2 evidence fact names its researcher `researcherId`; the decoder's own message said "needs one researcherId". Other likely misnamings: evidenceId vs evidenceIds, camelCase measure names vs the metric enum, evidenceType vs kind, graph-evidence schemaVersion vs output schemaVersion.

Changes:
- answer-synthesis-v5 (v4 kept, registered): researcherIds always an array, explicit field list (tested equal to the schema's properties), evidence-to-output name mapping, RANKING rule naming every field, one literal RANKING example that cannot verify (ev- + 64 zeros in no bundle; sc-researcher:EXAMPLE fails the ID grammar); decoder message now "needs researcherIds with one ID".
- Alias output-alias-v1, synthesis request only (opt-in flag): an assertion with a string researcherId that passes the core ID grammar and no researcherIds field is rewritten to researcherIds [id] before schema validation; anything else left for the schema to reject; each rewrite audited as ALIAS_RESEARCHER_ID with a count; listed in stageVersions.
- OutputViolations (output-violations-v1): violations de-duplicated by index-free path with counts, at most 8 kinds, safe codes only; digest first in the failure reason; summary bound 300 -> 1,600 chars; OUTPUT_VIOLATIONS audit issue per rejected attempt; abstention `violations` and an `outputViolations` log field when present.
- Tests: FieldNameSuite 11/11 (including the deploy-4 singular reply accepted with 5 rewrites when opted in, rejected with one x5 code when strict).

Follow-up recommended for infra-engineer (retry budget): synchronousDeadlineMs 15000 -> 21000, query.defaultTimeoutMs 20000 -> 25000, query.minTimeoutMs 16000 -> 23000, maxTimeoutMs 45000 unchanged, smoke timeoutMs 20000 -> 25000 (deploy 4: ~1.8 s pre-synthesis + 7.2 s attempt; a retry needs >= 16.1 s, ~20.3 s with latency variance).

Risks: v5 about 700-800 tokens longer; other field drift possible (named in the prompt and now diagnosable).

---

<!-- source: agent-report-83.md -->

# Phase 14 agent report 83: infra-engineer (work order 27 / repair 36, synchronous deadline for one retry)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- target/check/20261119T052137Z-1b05f71fe6ff/check.log:2630 "RESULT PASS all 11 gates passed" (tree including uncommitted repair 35).
- Changed: infra/config/scholarchain-config-course.yaml, scripts/README.md, scripts/smoke-test.sh (comment only), scripts/tests/test-config-rag-runtime.sh.

Change: operations.synchronousDeadlineMs 15000 -> 21000; servicesRuntime.query.minTimeoutMs 16000 -> 23000; defaultTimeoutMs 20000 -> 25000; maxTimeoutMs 45000 unchanged. The smoke test reads defaultTimeoutMs (now 25000) and its curl limit from maxTimeoutMs (60 s), so no logic change.

Constraints verified from source: core range and ordering rules, default > deadline, max - 2*timeoutMs > deadline, maxRequestSeconds and drainSeconds > max, worker last-delivery budget, services bulkhead (min 23000 > deadline 21000), Bedrock per-attempt 20000 ms < min client limit, ALB idle_timeout 130 s > max 45 s and > smoke curl 60 s. One-retry floor 16067 ms met.

Tests: test-config-rag-runtime.sh 15/0 (pins and rule checks, 5 refused mutations); test-smoke-test 280/0.

Next plan effect: replaces aws_s3_object.pipeline_config (new sha256 bf5e14fa...), changes config_guards, updates the state machine and outputs; services get the values only via a new image. Clients sending timeoutMs 16000-22999 now get 400.

---

<!-- source: agent-report-84.md -->

# Phase 14 agent report 84: rag-engineer (work order 28 / repair 37, review-38 findings 1, 2, 3, 5)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- .claude/.last-test-run touched 00:09:49 local, after the last source change; scratch probe suite removed; reported sbt check exit 0 (FieldNameSuite 16/16, BenchmarkSuite 24/24).

Item 1 (gate risk): the v5 example template did NOT verify. A top-5 RANKING bundle holds no researcher names (metric records carry only researcherId; Facts.names reads names only from identity, edge and path facts; resolvedResearchers is empty for a ranking). Filled with real names, every claim was UNSUPPORTED and the answer abstained NO_VERIFIED_CLAIM: deploy 5 with v5 would have failed. Fix: answer-synthesis-v6 (v5 kept): ranking claim text names the researcher by the record's researcherId unless an evidence item gives the full name; never a name no item gives; incomplete measures use "at least ... works above the pair-expansion limit are left out."; examples "sc-researcher:EXAMPLE ranks 1 with 42 distinct coauthors in 2001-2002." and its incomplete form. Tests: complete top-5 bundle -> 5 VERIFIED; incomplete bundle -> 5 PARTIALLY_SUPPORTED (verifier rule 5: lower bounds and ranks over lower bounds are partial); v5 with names -> 5 UNSUPPORTED (negative).

Item 2: CopiedExample (example-guard-v1): claims citing ev-+64 zeros, using sc-researcher:EXAMPLE in an assertion or text, or the exact registered example text are dropped before verification; EXAMPLE_COPIED audit issue with a count only.

Item 3: OutputViolations.KnownFieldNames allowlist (output-v2 properties, mapped evidence names, 8 camelCase measure names, plus `reasoning`); other names -> <other-field>.

Item 4: docstring names FieldNameSuite.

Risks: users see researcher IDs instead of names in ranking claims (names would need an evidence-builder change); Haiku following the ID form is unverified until deploy 5.

---

<!-- source: agent-report-85.md -->

# Phase 14 agent report 85: infra-engineer (work order 29, deploy 5 plan)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- sha256sum plan.tfplan = plan.sha256 = 87eadac4dfdb73f9ec5eabf82db745c268d886d175de9ab1e2db012d96a7b42c.
- metadata: git_sha eff5f23a9e4bf759970661794b12bcae5064be86, tree_dirty false, image_tag = git_sha, 577638354140, us-east-1, s3, defaults, course.tfvars.
- "Plan: 10 to add, 11 to change, 10 to destroy."
- resource_types: aws_ecs_service 6, aws_ecs_task_definition 9, aws_iam_role_policy 3, aws_s3_object 1, aws_sfn_state_machine 1, terraform_data 1. stateful_actions [], stateful_deletions_or_replacements [], high_cost_creations []. alb_https 0; 0 IPv4 literals other than 0.0.0.0.

Actions: 9 task definitions replaced (image f54ce9e to eff5f23, :12 to :13); 6 services updated (refresh shows the rollback drift: prior value :11); pipeline_config replaced (fa43d143 -> bf5e14fa; repair 36 deadline values); config_guards, state machine and 3 IAM role policies updated (re-renders, unchanged permissions). No other drift. Cost about USD 0 incremental.

Plan directory: infra/terraform/.terraform/plans/course/20261119T062028Z-defaults.

---

<!-- source: agent-report-86.md -->

# Phase 14 agent report 86: deploy-engineer (deploy 5, plan 87eadac4: SUCCEEDED)

Received 2026-11-19. Held outside the repository.

Orchestrator verification:
- deployment.json result SUCCEEDED; smoke-test.json 70 results, 0 failures.
- 0 IPv4 literals in the deployment directory and the release record.
- smoke http.query idempotencyKey smoke-eff5f23a9e4b-20261119T062909Z-3402693, SYNC, timeoutMs 25000 (no-cost replay possible).

Deploy: deploy.sh 06:25:10Z-06:29:29Z, exit 0. Gates 1-5 passed. Apply "10 added, 8 changed, 10 destroyed" (IAM re-renders no-op); pipeline_config bf5e14fa replaced fa43d143. Image sha256:a7e5239269e1fb18cf4c8d69ac521e01a4ecd688bb156abac502d3f7a2d5f99b on all running tasks; 9 task definitions :13. warmup_completed 677-4492 ms, no warmup_failed. Steady 06:26:01Z-06:28:13Z. State and live services agree on :13 (deploy-4 drift cleared). 13 alarms OK; 4 target groups healthy.

Smoke (smoke-test-v4): 70/70 PASS.
- Q1 qry-87aa294e-fd9e-4a6d-8dca-66898654e36c: 200 COMPLETED, abstained false; Q2 5 claims, all citing evidence, no cited ID missing; E1 200 evidence-response-v1 with provenance (example ev-a81ba1d6...); X1 plan within bounds; I1 same queryId and hash; I2 409; ERR 400; H4 all pass.
- Bundle bundle-81f13703...; answerHash sha256:9d675511...; POST 15798 ms (within 21 s); replay 472 ms.
- Bedrock: 1 invocation (no retry), InputTokenCount 5785, OutputTokenCount 1339, latency 11686 ms, no errors.
- Not observable from evidence: per-claim verification statuses and claim texts (smoke records counts only).

Rollback: none needed. Recorded target :11 (539dba9).

Notes: previousImageTag in pre-deploy-state.json shows the stale Terraform output (cosmetic); latency headroom 15.8 s of 21 s.

Evidence (untracked): reports/deployments/20261119T062510Z-eff5f23a9e4b/, reports/releases/20261119T062510Z-eff5f23a9e4b.md.

# Phase 14 code-reviewer reports 08-40 (condensed)

Assembled by the orchestrator on 2026-11-19 from review-report-08.md to review-report-40.md.
Each report is reproduced verbatim, in order, after a marker line naming the original file.
Reports 01-07 stay in their own committed files.

---

<!-- source: review-report-08.md -->

# Phase 14 review report 08: code-reviewer (repair 05, tag fix)

Received 2026-11-15. Held outside the repository until deployment ends.

VERDICT: APPROVE (no critical or major finding).
- Verified: no update or replacement of existing resources (180 created; the 7 failures are exactly aws_s3_bucket.data[*]; purpose feeds only their tags; tag_guards is a single input-less create). 281 - 180 = 101 expected creates.
- Guard evaluates at plan time; 36 carriers all covered; tests non-vacuous for value charset, aws: prefix and length; harness isolation OK except finding 1/4.

Minor findings (owner infra-engineer):
1. scripts/tests/test-terraform-tags.sh:146 copies all of infra/ (minus .terraform/) to temp on every G9 run, including the Git-ignored bootstrap terraform.tfstate, bootstrap.tfplan and backends/course.s3.hcl. State read/duplicated by an agent-run script. Fix: exclude those or copy only needed paths.
2. tags.tf:19/:98 allow 50 tags; aws_s3_object gets default tags and S3 objects allow only 10. No failure today (7 tags). Fix: cap or per-type limit.
3. tags.tftest.hcl never exercises the key branch (tags.tf:92) or the count branch (:98); deleting either passes all tests.
4. G9 "offline" claim: test runs terraform init twice before G11 creates the plugin cache; may download the provider and write into the repository cache path. Fix: private shared cache under SC_T_TMP; update wording.

Risks: coverage-scan residuals for constructs not present today; Budgets tag-key pattern UNVERIFIED; post-apply tag values would move the check to apply time.

---

<!-- source: review-report-09.md -->

# Phase 14 review report 09: code-reviewer (repair 06 re-review)

Received 2026-11-15. Held outside the repository until deployment ends.

VERDICT: APPROVE. Findings 1-4 of review 08 all CLOSED (allowlist copy with real fail-closed exit; S3 object limit 10 with all four objects audited; key and count branches tested non-vacuously; cache used only after a correct Go dirhash h1 check, else a private cache, never writing the repository cache). tag_guard_probes SAFE (no resource reads it; real entries win; probe keys cannot collide). check.sh wording only. No change or replacement of existing resources expected; review plan 281/0/0/0.

Minor, non-blocking (infra-engineer; orchestrator records as residuals for the human):
1. test-terraform-tags.sh:61 uses `xxd`, not listed in check.sh prerequisites; without it G9 always downloads the provider into a private cache (still passes, no repository write).
2. infra/terraform/README.md:21 tags row omits the count rule and the tag_guard_probes variable.

Risk: an explicit TF_PLUGIN_CACHE_DIR pointing at an empty repository cache lets G9 write there (caller's choice).

---

<!-- source: review-report-10.md -->

# Phase 14 review report 10: code-reviewer (repair 07, and coherence of repairs 05-07)

Received 2026-11-15. Held outside the repository until deployment ends.

VERDICT: APPROVE. FINDINGS: none.
- Only test-terraform-tags.sh and infra/terraform/README.md changed after the repair 06 check (mtimes); repair 07 check (target/check/20261115T213058Z-9a492dcc51cd, 11/11) ran after both edits.
- dir_h1 decoder correct (Go dirhash Hash1; digest validated to 64 lowercase hex; NUL-safe; every failure path refuses the cache, none trusts a wrong one). Repository cache h1 matched the lock in the check log.
- README row 21 accurate against tags.tf.
- Repairs 05-07 coherent; no repository writes by the test; no state or plan files read.
Non-blocking risks: README row does not mention the empty-key rule (tags.tf header does); find -printf (GNU) and awk not in the prerequisites list, failing safe to the private cache.

---

<!-- source: review-report-11.md -->

# Phase 14 review report 11: code-reviewer (build-engineer work order 06)

Received 2026-11-15. Held outside the repository.

VERDICT: APPROVE. Flags valid and effective (build log: single manifest, containerd store); platform matches compute.tf LINUX/X86_64; post-build inspection fails closed except finding 1; dockerLocal otherwise unchanged; self-tests non-vacuous; no ledger change; reading infra/terraform/*.tf accepted as an on-disk contract check. The reviewer's guard refused docker inspection, so the shape evidence is the author's logs.

Minor findings (build-engineer):
1. DeployConfig.scala:568-569 - an absent Descriptor is taken as proof of the classic store; on a containerd store whose inspect JSON lacks Descriptor an index would pass. Repair: confirm the store separately (docker info driver-type) and require a Descriptor on containerd; add a self-test.
2. DeployConfig.scala:578 - tfAttr is line-start anchored; a single-line `runtime_platform { cpu_architecture = "ARM64" }` would be missed. Repair: require unanchored match count to equal anchored count; self-test.

Risks: top-level *.tf only; cross-owner tripwire in sbt check; BUILDX_BUILDER env could select a container builder (pre-existing); deploy.sh pushes whatever local tag exists and skips if the tag is in ECR; rebuild at the ratified commit and confirm ECR media type and scan after the push.

---

<!-- source: review-report-12.md -->

# Phase 14 review report 12: code-reviewer (infra-engineer repair 08, R2:scan)

Received 2026-11-16. Held outside the repository.

VERDICT: APPROVE. Index resolution correct (both filters proven by stub cases); poll loop bounded (max 1 + wait/poll calls); only COMPLETE with CRITICAL 0 passes; CLI options cannot weaken deploy.sh; read-only ECR call set pinned; release-deployer IAM grants the three calls; stubs realistic; no schema consumers; not adding the registry scanning resource is sound. G5 failure plausibly host load (G5 5859 s vs 617-914 s before); no Scala in this repair.

Minor findings (infra-engineer):
1. test-smoke-test.sh:282-423 - untested branches: explicit CRITICAL 0, status PENDING, --scan-wait-seconds 0, failing batch-get-image / non-empty failures[], describe-images with no digest.
2. smoke-test.sh:240-241 - SCAN_OS/SCAN_ARCH fixed at linux/amd64 with no self-test tying them to compute.tf runtime_platform.

Manual action: rerun ./scripts/check.sh in full on the final tree with no edits during the run for 11/11 evidence.
Risks: worst-case wall time about 300 s + 31 x SC_AWS_TIMEOUT; persistent errors retried for the whole wait; enhanced-scanning statuses fail closed; check evidence spans an edit; BenchmarkSuite 30 s timeout flaky under load (rag-engineer).

---

<!-- source: review-report-13.md -->

# Phase 14 review report 13: code-reviewer (repairs 09 and 10, coherence of the scan fix)

Received 2026-11-16. Held outside the repository.

VERDICT: APPROVE. Review-11 findings 1 and 2 closed (store detection; full token accounting). Review-12 findings closed (all listed cases; failures[] message asserted exactly; wait-0 one call; platform self-test). Coherence: both platform checks read top-level infra/terraform/*.tf; compute.tf has two LINUX/X86_64 blocks; they agree; script-side check is looser but DeployConfig covers the gap; plain manifest and index both handled; release-deployer IAM verified. 8 modified tracked files, no untracked files; ownership correct.

Minor documentation findings:
1. project/DeployConfig.scala:464 - scaladoc says ECR scanned none of the three manifests; contradicts the verified inspection (image manifest scanned COMPLETE). build-engineer.
2. scripts/smoke-test.sh:43-44 - cites the deployment report, which says the opposite; should cite infra/terraform/README.md "ECR image scanning"; line too long. infra-engineer.

Risks: redeploying 2c20dbd fails R2:scan by design (CRITICAL 2); a new build from the same base image may too; repository-level scan_on_push retirement fails closed; *.tf.json and modules not read.

---

<!-- source: review-report-14.md -->

# Phase 14 review report 14: code-reviewer (rag-engineer BenchmarkSuite timeout fix)

Received 2026-11-16. Held outside the repository.

VERDICT: APPROVE. Skipping (kind, question) pairs verified sound: single synthesis model call per run; retries decided by the same first-occurrence blocks; uncorrupted replies identical to honest; no cross-run state that matters (narrowed counter only on corruption, order preserved, unique queryIds, clock never advances, no randomness); ModelRequest value equality checks the premise per run. Thresholds unchanged in meaning (only the printed leak denominator changes). munit: sequential tests, per-test timeout, thread-safe lazy val, clean failure isolation. Only BenchmarkSuite.scala changed; no production code, prompt, schema or model ID.

Minor (rag-engineer): BenchmarkSuite.scala:753-758 - the summary-injection run-count assertion is tautological (restates the selection rule); coverage is actually ensured by request equality.
Risk: a future second model request per run could make first-request selection miss pairs; suggested guard: assert every honest run makes at most one model request.
Note: the post-change sbt check output was not in target/check; attach the author's observed output (rag-engineer scratchpad check.log, 11:44-11:55, rag 313 passed, BenchmarkSuite 23 total 27.217 s).

---

<!-- source: review-report-15.md -->

# Phase 14 review report 15: code-reviewer (base-image CVE update and comment fixes)

Received 2026-11-16. Held outside the repository.

VERDICT: APPROVE. Ledger (Versions.scala:97) and Dockerfile:8 byte-identical, convention kept (tag + index digest); single-line changes within each owner's split; patch-level Java 17 update, same OS; dates consistent; dependency report labels sources. Comment fixes accurate; review 13 findings 1 and 2 closed.

Minor (dependency-updater): report status line and validation section still say "Dockerfile mirror pending" and sbt check failing (superseded); "Scala 3.3.8 runs on 17.0.21" stated as fact but only inferred.
Optional nit: DeployConfig.scala:465-466 "observed fact" vs README "observed once".
Risks: Java 17.0.21 CPU may change TLS/security defaults (first visible at runtime); jdk.httpserver module not re-checked in the new JRE; CRITICAL 0 only confirmed by ECR rescan after push; next deploy needs a new plan and approval (new image tag).

---

<!-- source: review-report-16.md -->

# Phase 14 review report 16: code-reviewer (BenchmarkSuite follow-up re-check)

Received 2026-11-16. Held outside the repository.

VERDICT: APPROVE. FINDINGS: none open. Finding 1 closed (per-run injectedReplies increase plus last attempt Valid; runs.size >= 10; probe uses its own model instance). Counter increments only on a returned reply. Finding 2 closed (distinct requests after stripping the retry note, all ModelRequest fields). Retry-note literal matches ModelPort.scala:168; drift fails safe (stricter). No production code touched.
Risk (not a defect): withoutRejectionNote cuts at the first occurrence; lastIndexOf would be stricter if a fixture ever contained the tag.

---

<!-- source: review-report-17.md -->

# Phase 14 review report 17: code-reviewer (repair 12, Step Functions KMS grants)

Received 2026-11-16. Held outside the repository.

VERDICT: APPROVE (no critical or major). New statements least-privilege (two actions, data key only, own state machine ARN context); old grant never matched; cross-use blocked by trust SourceArn and per-ARN condition; no versions/aliases/activities. Names/ARNs from locals render byte-identically; no cycle. Key policy unchanged; DecryptStageRecords (ViaService s3) and the operator/deployer ViaService states statements appropriate. Tests assert configured statement blocks (non-vacuous); lib refactor equivalent. check.sh 11/11 covers the final tree. Review plan artifact not found by the reviewer.

Minor (infra-engineer):
1. tftest:115-121/160-166 - an extra unconditioned data-key statement on an execution role would pass; add an assertion and a K3 mutation.
2. infra/terraform/README.md:22, scripts/README.md:220-223 - "never with kms:ViaService" is untrue (DecryptStageRecords uses ViaService s3); reword to "never with kms:ViaService naming Step Functions".
3. test-terraform-state-machine-kms.sh:44-52/:62 - K1 coverage only counts literal CUSTOMER_MANAGED_KMS_KEY top-level state machines and accepts any mention; require every aws_sfn_state_machine covered by the KMS assertions.

Risks: CloudWatch Logs delivery for CMK state machines not implemented (check the vended log group after the first run); read-only principal cannot DescribeStateMachine; account root activity in CloudTrail to review (type=Root without invokedBy, MFA, no root keys; /incident if unexplained).

---

<!-- source: review-report-18.md -->

# Phase 14 review report 18: code-reviewer (repair 13 re-check)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE. FINDINGS: none. Finding 1 closed (grant assertion selects every possible data-key grant incl. wildcards and NotAction/NotResource; DecryptStageRecords passes; mutation d fails on grant alone; e exercises wildcards). Finding 2 closed (READMEs accurate). Finding 3 closed (every aws_sfn_state_machine; six marked assertions bound to role, policy and document; five K1 mutations). No .tf resource file changed in repair 13 (mtimes). check.sh 11/11 at target/check/20261117T000058Z-cd0eda36c6c5 ran after the last edit.
Non-blocking observation: the tftest "Not modelled" list could also name a second inline policy on the role and source/override_policy_documents merges (neither exists today); NotAction/NotResource branch has no dedicated mutation.

---

<!-- source: review-report-19.md -->

# Phase 14 review report 19: code-reviewer (repair 14, EMR applications, tags, log-delivery KMS)

Received 2026-11-17. Held outside the repository.

VERDICT: REQUEST_CHANGES.
Verified OK: ownership; applications only via var.emr_applications (no literal Hadoop left); preconditions plan-time; S3A path keeps SSE-KMS; cluster tag accepted by CreateTaggedClusters; VPC tag bounded (only aws_vpc.main newly tagged; service role assumable only by EMR with SourceAccount) — policy v6 text UNVERIFIED by reviewer; KMS statements least-privilege and exact; tests non-vacuous, no repository writes or state reads; check.sh 11/11 on this tree.

Findings:
1. MAJOR - workflow.tf:238-245 (spark-defaults only), README.md:113-116: without Hadoop selected, mapred-site may lack mapreduce.framework.name=yarn; Hadoop default is "local"; PipelineDriver (ToolRunner, Job.getInstance) sets no override and nothing records the job ID, so HadoopStage could silently run in LocalJobRunner on the primary node and pass, breaking the distributed-MapReduce invariant without detection. Fix: mapred-site classification mapreduce.framework.name=yarn for both clusters, tftest pin, README correction; optional job-ID recording (hadoop-engineer).
2. minor - emr.tf:10-13 and iam.tf:594-596 comments still mention EMRFS and omit the VPC tag.
3. minor - README.md:148-151: EMR-created emr-service-vpce endpoint not inventoried by the cleanup dry-run; could block destroy and keep billing.
Risks: 9 GenerateDataKey denials cause UNVERIFIED; key-policy delivery.logs statement has no SourceAccount (assertion forbids adding it); EMR could create SGs outside Terraform; mapreduce_shuffle aux service may be needed (fails loudly).

---

<!-- source: review-report-20.md -->

# Phase 14 review report 20: code-reviewer (repair 15 re-review)

Received 2026-11-17. Held outside the repository.

VERDICT: REQUEST_CHANGES. Verified: ToolRunner -D placement correct; RAN heuristic sound for a fresh run; v2 additive members safe for all readers; F2 closed; T7 read-only, correct VPC selection, grammar unchanged; tests non-vacuous; no yarn-site reasonable; ownership respected. check.sh 11/11 (target/check/20261117T024133Z-02915409590c) ran after the edits.

Findings:
1. MAJOR - scholarchain-stage.sh:209-218: after an unverified (LocalJobRunner) attempt wrote complete outputs, a rerun with the same attempt skips every sub-stage (SKIPPED_ALREADY_COMPLETE), ran_jobs=0, check passes vacuously and the record claims mapreduceFramework "yarn" with empty IDs. Fix: skip-only runs must not record yarn, or require a durable verification marker written after a verified success; FAILED record should carry runId/runDirectory; die message should advise a new --attempt; test the rerun case.
2. minor - infra/terraform/README.md:190 (stale "cleanup.sh does not handle it yet") and :674-675 (dangling sentence).
3. minor - scripts/lib/vpc-endpoints.sh:62-65: an EMR-created endpoint carrying copied stack tags would be classified terraform; EMR-CREATED should force NOT-TERRAFORM; add a fixture.
Risks: JobHistory server/MR classpath on Spark-only cluster UNVERIFIED (counters may come back empty and pass); mapreduce_shuffle; standing-cluster concurrency.

---

<!-- source: review-report-21.md -->

# Phase 14 review report 21: code-reviewer (repair 16 re-review)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE. Finding 1 closed (marker written once after every check; yarn requires name-matched SUCCEEDED MAPREDUCE apps; no-job-submitted requires a matching marker; upload failure exit 5; partial skips covered; StepConcurrencyLevel 1; no JSON injection). Counter check matches the driver (report path, counter keys, LazyOutputFormat). IAM ReadHadoopYarnVerificationMarkers least-privilege. Finding 3 closed; README text matches code except minor 3. Tests non-vacuous; ownership respected; no file changed after the check run (target/check/20261117T033708Z-02915409590c).

Minor findings (carried as accepted residuals; repair loop closed by the orchestrator):
1. stage script:259-298, :486-491 - marker bound to the run, not to the output objects; a human deletion of a sub-stage output plus same-attempt reruns could let a stale marker cover recomputed output.
2. test-emr-stage-script.sh:419-425 - no R5 case varies configSha256.
3. scripts/README.md:216-219 - sentence suggests three plain NOT-TERRAFORM endpoints are EMR-CREATED.
Risks: WriteJobOutputs breadth (pre-existing; marker forgeable by cluster code); JobHistory server and mapreduce_shuffle UNVERIFIED (fail loudly); iam tripwire does not catch s3:Get*.

---

<!-- source: review-report-22.md -->

# Phase 14 review report 22: code-reviewer (repair 17, EMR log-encryption KMS)

Received 2026-11-17. Held outside the repository.

VERDICT: REQUEST_CHANGES.
1. MAJOR - iam.tf:1074-1092 (EmrLogEncryptionThroughEmr StringLike kms:EncryptionContext:aws:elasticmapreduce:clusterId = j-*), foundation.tf:117-121, 138-142, README:253-255: if EMR's creator call carries no clusterId context the condition is false and the next run fails the same way; the run report transcribed "encryptionContext: none".
2. minor - tests: no mutation for the prerequisites assertion, key-policy clusterId/ViaService-s3 conditions, or looser EMR shapes.
3. minor - iam.tf:644-648: EMR service role keeps unconditioned Decrypt/Encrypt/ReEncrypt*/GenerateDataKeyWithoutPlaintext (follow-up: ViaService ec2 after a successful run shows the path).
4. minor - README:222-233: EMR-created endpoint cost and cleanup ordering until a human decision.
Verified: creator statement EMR-only and trust-restricted; key-policy SourceArn pinned to account/region; CreateGrant conditioned; earlier guarantees hold; grant assertion EMR branch exact; audit table matches code; no repository writes; ownership respected.

Orchestrator read-only CloudTrail lookup (LookupEvents, GenerateDataKey, 04:31:50-04:32:10Z): the denied 04:32:01Z event (assumed-role/scholarchain-course-pipeline-states, invokedBy elasticmapreduce.amazonaws.com, errorCode AccessDenied) has NO requestParameters field at all; every successful event in the window has requestParameters with encryptionContext. So the run report's "encryptionContext: none" was a transcription of a missing field: the context EMR sent is unknown, not absent.

---

<!-- source: review-report-23.md -->

# Phase 14 review report 23: code-reviewer (repair 18 re-review)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE. FINDINGS: none. Major finding of review 22 resolved (role: mandatory ViaService EMR + StringLikeIfExists clusterId; key policy pairs). Not opened beyond EMR principals and this account (foreign SourceArn or SourceAccount denied in every combination; only widening when exactly one source key is sent, documented). Trade-offs documented; earlier guarantees hold; tests exact; mutations i-p traced and meaningful; minors 3-4 recorded as follow-ups.
Observation: no mutation removes the IfExists cross-check keys (covered by exact-count assertions by reading).
Risks: role-side mandatory ViaService must be present on EMR FAS calls; service principals sending neither source key are denied; BySourceAccount accepts this account's EMR in any Region when SourceArn absent (negligible, regional key). After the next run, check CloudTrail contexts and consider tightening.

---

<!-- source: review-report-24.md -->

# Phase 14 review report 24: code-reviewer (repair 19, EMR security-group egress)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE. No critical or major findings. The reviewer verified 12 instances under course.tfvars from the code; fmt, shellcheck and bash -n are clean. validate was not run (reviewer guard refusal; not retried).

Findings:
1. minor, network.tf:559-563 (with workflow.tf:823-826 and emr.tf:187-190).
   - The guard passes vacuously when enable_nat=false and interface endpoints are off; the transient pipeline cluster would then have no path to KMS, EMR, CloudWatch or SSM.
   - Also, the nat assertions are never exercised with enable_nat=false.
2. minor, emr_network.tftest.hcl:182-209 and README:24. The "narrow" and "ownership" assertions do not enforce "nothing broader": a TCP-all rule to an SG or prefix list, a UDP rule, or a new ingress resource on an EMR group would pass.
3. minor, network.tf:577-578, 615 and 243. Stale ingress: Neptune 8182 from the EMR groups, and endpoints 443 from emr_service, whose sources never initiate connections. Pre-existing.

Risks:
- The 12/0/0 plan shape is inferred only.
- Accepted residual: HTTPS egress through the NAT and the open S3 gateway policy.
- Post-network bootstrap behaviour is still unevaluated.

Orchestrator routing: per the user's standing instruction "fix the small findings", all three go to infra-engineer as repair 20.

---

<!-- source: review-report-25.md -->

# Phase 14 review report 25: code-reviewer (re-review of repairs 19-20)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE.
- All three review-24 findings are fixed.
- The guard fails closed in every toggle combination.
- The exact assertion is not tautological (mutations e, g and h fail).
- Removing the 3 ingress rules breaks nothing.
- No regressions.
- +12/-3/~0 with no replacement holds from the code.
- The reviewer observed terraform -chdir validate "Success!" and read check.log itself (24/0, 11/11).

Findings:
1. minor, test-terraform-emr-network.sh:77-80, 85, 110 and emr_network.tftest.hcl:225. N1 coverage-scan gaps:
   - resource names with a hyphen or uppercase letter;
   - `dynamic "ingress"/"egress"` blocks;
   - *.tf.json files and child modules;
   - EMR groups referenced by a literal sg- ID or a data source.
2. minor, emr_network.tftest.hcl:42-44, infra/terraform/README.md:24 and scripts/README.md:330-333. The documentation overstates the N1 guarantee.

Assumptions: state not read. Check-run timing: the last edits were 19-28 s after the start, before G7-G11 read the files.

Risks:
- With no NAT, the CloudWatch agent with a trimmed endpoint list.
- SSM and STS not needed (UNVERIFIED).
- The NAT branch allows HTTPS to 0.0.0.0/0 (accepted).

Orchestrator routing: per "fix the small findings", both go to infra-engineer as repair 21, scoped to the test script and docs (no plan delta).

---

<!-- source: review-report-26.md -->

# Phase 14 review report 26: code-reviewer (repair 21 re-review)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE. Both review-25 findings are fixed and the new checks are not tautological:
- Mutations n and o: their plan halves fail `exact`; the old filter would have passed them.
- The exclusion rule cannot drop a rule that names an EMR group, and the kept set is a strict superset of repair 20's.
- No false failures: N1 was clean on the real tree (check.log:1826).
- The docs match what is enforced.
- The deployable diff hash is unchanged (885703e9...).

Finding: one minor, comment-only, at emr_network.tftest.hcl:225-226. The parenthetical wrongly says literals and variables get random mock values. The orchestrator carries it as a residual for the gate (no new repair cycle; enforcement is correct).

Risks:
- An extra security group attached through AdditionalMaster/SlaveSecurityGroups would be classed as non-EMR (pre-existing; not used today).
- An attribute named data or module would fail closed.
- Root *.auto.tfvars files are outside the literal scan (none exist; `exact` still catches them).

---

<!-- source: review-report-27.md -->

# Phase 14 review report 27: code-reviewer (repair 22, S3A classpath)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE. Verified:
- parsing (exact key, separators, last occurrence wins, empty values fail closed);
- the shape check blocks commas;
- wildcards are never expanded;
- the set -e status is preserved;
- a FAILED record is published on every new path (except the ER python3 die 3, matching convention);
- the probe uses python zipfile with JVM-like wildcard handling;
- the -D reaches every Job (PipelineDriver.scala 711 -> 736 -> 151 -> 332), and the -D options come before --config;
- the fallback default is correct;
- no injection;
- no regressions;
- the only deploy delta is aws_s3_object.emr_stage.

Findings:
1. minor, infra/terraform/README.md:251. It says "neither list provides SdkException", but the code fails if either list lacks it; the jar list is printed only for the driver case.
2. minor, scholarchain-stage.sh:142, 475-492. The probe checks only SdkException, against the configured list rather than the launcher's effective classpath.
   - It misses lists that hold the SDK core without the S3 module, and a hadoop-env.sh that overwrites HADOOP_CLASSPATH.
   - Suggested fix: also probe services/s3/S3Client.class and S3AFileSystem.class, and probe `hadoop classpath --glob`.
3. minor, scholarchain-stage.sh:409 with 471-474. ENTRY rejects a colon-separated mapred-site base (a valid Hadoop form), which would make the stage exit 3 needlessly. Allow `:` in base entries; keep `,` forbidden.

Risks:
- The node content is UNVERIFIED (Spark 4 key names).
- The effective mapreduce.application.classpath may come from another resource.
- Spark jars may shadow classes in MR containers.
- HADOOP_CLASSPATH also reaches the yarn client.
- Primary-node probes stand in for the core nodes.

---

<!-- source: review-report-28.md -->

# Phase 14 review report 28: code-reviewer (repair 23 re-review)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE.
- All three review-27 findings are fixed.
- The `hadoop classpath --glob` step is safe: it runs inside `if !`, and its failure goes to s3_classpath_fail (FAILED record, exit 3).
- No injection or glob path.
- The container-side S3AFileSystem inference fails loudly if it is wrong.
- The mutations are meaningful.
- No regressions.
- The delta is only aws_s3_object.emr_stage.

Findings:
1. minor, scholarchain-stage.sh:588 (fed from 612-622).
   - A classpath line over 131072 bytes passed as a single argv string to python3 fails with E2BIG (exit 126).
   - The reason is discarded, so the stage misreports "no SdkException" plus the hadoop-env.sh hint.
   - It still fails closed. The same pattern was fixed in scripts/lib/metrics.sh:141-144.
2. minor, test-emr-stage-classpath.sh:126-130 and the stage-script stub. The "last non-empty line" filter is untested: the stubs print no banner or noise lines.
3. minor, scholarchain-stage.sh:107. The header states the container-side S3AFileSystem path as fact; the README labels it an inference.

Risks:
- hadoop-aws may be missing from both yarn.application.classpath and the executor list (loud exit 4).
- An optional warning probe was suggested.
- `${var@P}` via trusted EMR files: not a finding.

Orchestrator routing: per "fix the small findings", all three go to infra-engineer as repair 24, which is tightly scoped.

---

<!-- source: review-report-29.md -->

# Phase 14 review report 29: code-reviewer (repair 24 re-review)

Received 2026-11-17. Held outside the repository.

VERDICT: APPROVE.
- All three review-28 findings are fixed; Ml, Mo and Mn are meaningful.
- The file-based probe is safe: sequential steps, quoted, and rc 2 is never treated as success.
- s3a_container_diag cannot fail or alter the stage.
- No regressions: YARN verification, the marker and the schema are byte-identical to what reviews 27-28 approved.

Minor findings, carried as residuals for the gate (no repair cycle, per the orchestrator's stated cut-off):
1. scholarchain-stage.sh:603. probe_one does not check its printf write: an open() failure on /mnt could make a later probe read the previous list (very low likelihood). Fix: rm -f before writing, plus `|| return 2`.
2. test-emr-stage-classpath.sh. Untested branches: the container-probe rc=2 branch, the hint-probe rc=2, and the diag warning branches.

Risks:
- The node layout is still a model.
- A non-UTF-8 path on the node makes the stage fail closed with exit 3.

---

<!-- source: review-report-30.md -->

# Phase 14 review report 30: code-reviewer (repair 25)

Received 2026-11-18. Held outside the repository.

VERDICT: APPROVE. No critical or major findings. shellcheck and bash -n are clean. The reviewer did not run tests (read-only); it relied on the orchestrator-confirmed check.sh 11/11.

Checked and correct:
- JVM selection: no job runs before check_jvm. Errors are behind ||/if, so set -e cannot skip the check.
- jarmajor: handles the main class missing, bad headers, multi-release entries and module-info.
- run_teed: keeps the exit status, and stderr still reaches the step log.
- JSON fields and schema compatibility: CheckStageRecords at workflow.tf:662-682; jq at run-bounded-pipeline.sh:602-603.
- spark-submit arguments match GraphAnalyticsJob.
- ER publication path semantics, and that republishing fails closed.
- Hadoop stage unchanged.
- The test stubs are faithful.

Minor findings, carried as residuals for the gate per the orchestrator's stated cut-off (no repair cycle):
1. test-emr-stage-jvm.sh has no test of json_text escaping (stage.sh:346-352) for quotes, backslashes or control characters. If the escaping regressed, the FAILED record would be invalid JSON, and run-bounded-pipeline.sh:584 `jq --argjson` would abort before writing run-manifest.json. The reviewer believes json_text is correct.
2. stage.sh:180 claims failureDetail is built "from validated values only", but some messages embed raw tool, JVM or envvars stderr tails without redaction. Low exposure.
3. test-emr-stage-jvm.sh:414 and :443: the MJ4 and MJ7 bite conditions accept any different outcome; they should assert the exact one.
4. test-emr-stage-jvm.sh:363: the J8 static regex misses `java` as a wrapper argument (the MJ1 form). The behaviour is still covered by J1 and MJ1.
5. stage.sh:1018-1026: when `hadoop envvars` fails, its stderr is not logged on the fallback path. The stage still fails closed.

Risks:
- The Spark stage has never run in the cloud. The spark-env.sh model lacks the SPARK_HOME/SPARK_CONF_DIR that spark-class sets.
- Only scholarchain/ classes are version-checked.
- The jvm_tool excerpt has no timeout, and its email regex could be quadratic (tens of seconds at most).
- Redaction is pattern-based.
- A FAILED ER record can keep runDirectory set, so readers must check status.

---

<!-- source: review-report-31.md -->

# Phase 14 review report 31: code-reviewer (repair 26)

Received 2026-11-18. Held outside the repository.

VERDICT: APPROVE. No critical or major findings.

Observed: the DirectoryMarkerSuite test report shows 13 tests, 0 failures. .claude/.last-test-run (22:10:53) is newer than every changed source file.

Checked and correct:
- A marker requires a trailing "/" AND Size == 0; null or non-zero Size counts as data. Part files can never end in "/".
- `//` keys, sibling prefixes and markers above the prefix behave correctly.
- A `_temporary/` marker is accepted, but anything beneath it is still refused.
- SSE-KMS sizes behave correctly.
- Truncation boundary unchanged; markers count before they are dropped.
- The LimitExceeded mapping cannot misclassify.
- Port compatibility: all implementations enumerated.
- Listing audit confirmed: three call sites, one ListObjectsV2.
- No write-path, provenance or module-boundary change.
- The tests model ListObjectsV2 faithfully and would fail without the fix.

Minor finding, carried as a residual per the orchestrator's stated cut-off:
1. ObjectStore.scala:143: listObjects has a default, and rag ScopedObjectStore (IntegrationScope.scala:132-143) and the test BreakableObjectStore (RagFixtures.scala:203) do not forward it. The opt-in `sbt ragIntegration` AwsIngestionSuite (via BoundedIngestion.runScoped/runAws, test-only callers) would still refuse marker-bearing exports. This fails closed and is not on the pipeline or services path. Fix: rag-engineer forwards listObjects, or storage makes it abstract.

Pre-existing risks (not introduced by this diff):
- S3ObjectStore.listObjects ignores ListObjectsV2 IsTruncated and infers truncation from the count only.
- ErRunReader has no per-file manifest, so ER part-set completeness relies on the EMR stage's publication check (an entity-resolution/storage contract gap).

---

<!-- source: review-report-32.md -->

# Phase 14 review report 32: code-reviewer (repair 27, deploy 2 preparation)

Received 2026-11-18. Held outside the repository.

VERDICT: REQUEST_CHANGES.

Findings:
1. MAJOR, scripts/lib/ingress.sh:171-173 (leak scan :184-197). sc_redact_ingress resets the block state on the Terraform reason line `  # (because key [...] is not in for_each map)`, so an old CIDR on that line and in the following destroy block (`- cidr_ipv4 = "<old>" -> null`) is printed unredacted.
   - The leak scan only looks for the current TF_VAR values, so it misses this.
   - Triggers:
     - a changed client IP;
     - the recommended teardown plan (ingress off, variable unset);
     - cleanup.sh --execute with a mismatched variable, which writes committed cleanup-mode-plan.log.
   - The fixture at test-ingress-cidrs.sh:193-219 lacks the reason line.
2. minor, infra/terraform/README.md:891-895. The expected delta omits the 2 IAM policy re-renders seen in every previous plan; the likely line is 41 add / 4 change / 9 destroy.
3. minor, infra/terraform/README.md:982-1007. The pasted API-key block has no gating, so put-secret-value runs even after a STOP.

Checked with no finding:
- The Neptune-off audit is confirmed in code (startup, readiness, the query path).
- graph-api and query-worker at 0 are handled by smoke R4/H3/H4, and alb_unhealthy is notBreaching.
- Run IDs match.
- The ALB rule address and marks are unchanged; the tftest mutation bites.
- The cleanup grammar is unchanged.
- deploy.sh gates 2 and 5 are fail-closed and run before any mutation.
- No message echoes a value.
- The API-key procedure matches ApiKeys.scala and the scopes.
- shellcheck clean.

Risks:
- "Healthy and ready" with graph-api and query-worker at 0 is a human gate decision; /v1/graph/* returns 503.
- The exported TF_VAR and the API key can be printed by env/printenv; export them only for the deploy session.
- Haiku verification in the cloud is unverified.

---

<!-- source: review-report-33.md -->

# Phase 14 review report 33: code-reviewer (repair 28 re-review, deploy 2 preparation)

Received 2026-11-18. Held outside the repository.

VERDICT: APPROVE. All review-32 findings are fixed; no regressions.

Verified:
- Reason lines and -/+ openers no longer reset the block. All real Terraform 1.17 alb_https shapes on disk are redacted; no realistic output shape leaks.
- The leak scan is independent of the filter and fail-closed, with no false positives.
- The scrub keeps the mode and line count and is safe under errexit.
- The cleanup EXIT trap is evidence-directory only, keeps the exit status, and overwrites no trap. The dry-run grammar and output contract are unchanged.
- The deploy.sh apply.log scrub cannot alter apply_status, the rollback gate or deployment.json.
- The state match reads state via `terraform state list` only, prints nothing, and runs before X1.
- The API-key block skips put-secret-value on every failure, and the read-back prints only match or mismatch.
- The expected delta (41/4/9) is consistent.
- The CIDR literal is absent from all source outside docs/agent-runs and reports.

Minor findings, carried as residuals per the orchestrator's cut-off:
1. cleanup.sh:295 / ingress.sh:302: a failure of `terraform state list` makes the state-match check fail open. It is not a leak: the filter, the scrub and the X2 gate still hold.
2. test-ingress-cidrs.sh:83: test A scans tracked files only, not untracked ones (the untracked files were checked manually and are clean).
3. ingress.sh:117: the exit-11 message suggests --review-placeholders, which cleanup.sh rejects (wording only).

Residual risks:
- The terminal and transcript copy is filtered but not scanned.
- Non-environment values are recognised only in alb_https contexts.
- 78 gitignored pre-repair plan logs on disk still hold the literal (local only).

---

<!-- source: review-report-34.md -->

# Phase 14 review report 34: code-reviewer (repairs 29-31, after deploy 2)

Received 2026-11-18. Held outside the repository.

VERDICT: APPROVE. No critical or major finding.

Verified: the compact METRIC_VALUE-with-rank form expands to exactly the v1 pair and opens no grounding path (a false rank is never VERIFIED or PARTIALLY_SUPPORTED); v1-label acceptance is safe; new prompt and schema are new files, old ones unchanged and registered; a correct top-5 answer is about 900 tokens or less; the predictive retry stop is correct at the edges; abstention codes come from a fixed set and carry no text; warm-up is bounded, read-only, IAM-covered (GetItem on all tables, sqs_attrs for query-api), binds after warm-up and fits the 90 s grace period; graph-api without Neptune unchanged; query_abstained carries no question, summary, names, principal or key; tests/adversarial still compiles; smoke extraction uses static jq filters with grammar-checked values; pass/fail unchanged; maxClaims 9 within core bounds; cleanup.sh untouched. Every behaviour change has a feature test.

Minor findings (carried as residuals per the orchestrator's cut-off):
1. Synthesis.scala:282-297 with config defaultRankingSize 10 and maxClaims 9: a ranking question without "top N" (or top 10/20) gets claimBudget 9 < rankingSize; the model may emit 10 claims (decode rejects, retry, possible OUTPUT_INVALID) or silently list 9 of 10 with no gap note. Not a smoke blocker (Q1 is top 5).
2. Synthesis.scala:695-701: ClaimTokenBound 200 is not an upper bound for COAUTHOR_EDGE (about 222 tokens) or PATH claims, so a GENERAL answer with 9 such claims can truncate (fails closed). The per-claim size test covers ranking claims only.
3. OutputSizeSuite.scala:23-25, :156: test "course bounds" still use maxClaims 12, and the fixture researcher IDs lack the policyVersion segment.
4. scripts/README.md:645-649: the services-stable-before-smoke claim was unverifiable for the reviewer. Orchestrator verified it: scripts/deploy.sh:341 (`SC_AWS_TIMEOUT=900 sc_aws ecs wait services-stable`) precedes the smoke-test call at :357. Closed.

Risks for deploy 3: Q1 still depends on Haiku writing claim text that passes claim-text-v1 (now diagnosable via reason codes); first query to a new query-api task pays S3 Vectors/S3/Bedrock cold starts inside the 15 s deadline.

---

<!-- source: review-report-35.md -->

# Phase 14 review report 35: code-reviewer (repair 32, rollback role iam:PassRole)

Received 2026-11-19. Held outside the repository.

VERDICT: APPROVE.

Verified: resources are exactly the execution role and the 6 service task roles named by compute.tf:106-107; no wildcard; loader role absent; condition ecs-tasks.amazonaws.com matches the existing PassPipelineTaskRoles shape; no other caller permission needed for UpdateService with only Cluster/Service/TaskDefinition (ALB and Cloud Map via the service-linked role); helper refactor byte-identical; tests behavioural, mutations a-g each fail; cleanup.sh untouched; READMEs accurate; at the deployed image tag the plan is one in-place update of aws_iam_role_policy.service_rollback_states.

Finding (minor, security): iam.tf:1380-1393 with the new statement at 1408-1417 (and rollback.sh:139-155, which does not compare the target family with the service). UpdateService is allowed on service/<cluster>/* with task-definition ArnLike ${prefix}-*:*, so with PassRole now granted one runtime service can be switched to another service's task definition (for example query-worker running query-api code with query-api's task role). ECS rejects it for ALB-attached services (container-name mismatch), so with ingress on only query-worker is exposed. Pipeline families stay refused (loader role not passable). Suggested: one UpdateService statement per service binding service/<cluster>/<svc> to task-definition/${prefix}-<svc>:*; optionally rollback.sh refuses a mismatched family.

Risks: PassedToService value for UpdateService unproven in the cloud; only a real rollback proves the fix. Single in-place update holds only with plan.sh --image-tag <deployed SHA>.

Orchestrator decision: route the finding to infra-engineer now (it is a broadening introduced by this change and cheap to close), then re-review.

---

<!-- source: review-report-36.md -->

# Phase 14 review report 36: code-reviewer (re-review, repairs 32-33, rollback IAM)

Received 2026-11-19. Held outside the repository.

VERDICT: APPROVE. No finding.

Verified: per-service UpdateService statements cover all 6 services with exact new-format service ARNs (compute.tf name = each.key, <prefix>-cluster) and family-bound ArnLike conditions (a family cannot contain ":", so no cross-family match); the real deploy-3 pre-deploy-state.json satisfies both the IAM binding and the script gate; the rollback.sh gate runs before authorization, the first AWS call and the first start-execution (also --dry-run), fails closed on malformed keys and targets, and causes no false refusals; the identical-copy test detects drift in the gate block; Sids valid and unique; policy about 4.1 KB of 10,240; no other permission widened; cleanup.sh unchanged; READMEs accurate; expected plan effect one in-place update of aws_iam_role_policy.service_rollback_states.

Non-blocking risks: sc_rollback_prefix does not check the state machine's account/Region (a foreign ARN fails at start-execution); a short family:rev target sent directly to the state machine resolves to deny or same-family; repair 32's runtime effect remains unexercised until a real rollback (S6 checks only ACTIVE).

---

<!-- source: review-report-37.md -->

# Phase 14 review report 37: code-reviewer (repair 34, synthesis reply shape)

Received 2026-11-19. Held outside the repository.

VERDICT: APPROVE. No critical or major finding.

Verified: both accepted shapes (bare, fenced) go through strict ujson.read of the whole text, schema validation and decode, then unchanged claim verification; fence rules refuse a second ```, prose before/after, prose on the info line, 4-backtick and tilde fences; "{" reassembly only before " or }, never builds "{{"; CRLF handled; BOM and Unicode spaces fail closed; the only production ModelRequest is AnswerSynthesisAgent.modelRequest and the retry keeps both flags; prefill request [USER, ASSISTANT "{"] with no toolConfig, token accounting unchanged; a Bedrock rejection maps to MODEL_PERMANENT on attempt 1 and is visible in the summary and smoke codes; diagnostics are codes only and no model text is reflected in retry feedback; v3 unchanged, v4 = v3 prefix + paragraph, both byte-checked; tests behavioural.

Minor findings (carried as residuals per the orchestrator's cut-off):
1. CollaborationWorkflow.scala:160-178: audit stageVersions do not record reply-shape-v1 or reply-format-v1 (provenance of the acceptance policy). Owner rag-engineer.
2. QueryService.scala:80-82: doc says exactly seven query_abstained fields; an optional eighth (replyShape) now exists. Owner service-engineer.
3. tests/adversarial ModelOutputAdversarialSuite: covers only the strict default, not the deployed synthesis contract (prefill + one fence). Owner test-engineer.

Risks: Bedrock Converse prefill pass-through unverified (failure is loud: MODEL_PERMANENT); deploy 4 effectively gets one attempt within the 15 s deadline, so schema/decode or claim-text failures (never yet observed with the real model) would still abstain; output-v2 schema description still names prompt v3 (frozen artifact, informational).

Orchestrator decision: the opt-in real-Bedrock pre-check (sbt ragIntegration) needs a local properties flip, profile/region/model variables and config placeholders; not run. Deploy 4's smoke test is the verification; a prefill rejection is fail-closed and named.

---

<!-- source: review-report-38.md -->

# Phase 14 review report 38: code-reviewer (repair 35, field names, alias, violation digest)

Received 2026-11-19. Held outside the repository.

VERDICT: APPROVE. No critical or major finding.

Verified: the example claim cannot become VERIFIED or PARTIALLY_SUPPORTED (placeholder evidence ID in no bundle; sc-researcher:EXAMPLE fails ResearcherId.isValid; partial copies fail value/window checks); the alias is applied only for the synthesis request, after strict parsing and before unchanged output-v2 schema validation, decode and verification, only on assertions with a grammar-valid string and no researcherIds; all rejection cases tested; 0/2-ID kinds still rejected; audited and versioned; diagnostics built from schema keywords and declared property names; 1,600-char bound below AnswerPolicy.MaxSummaryChars 4000; v5 registered and byte-checked, v4 unchanged; prompt mapping matches the rendered facts.

Minor findings:
1. PromptTexts.scala:229 with Answer.scala:63-71: a copied example is shown to users as a labelled UNSUPPORTED claim and uses a claim slot; recommend dropping claims citing the placeholders, with an EXAMPLE_COPIED audit code.
2. ModelPort.scala:284/294/867: identifier-shaped model-invented field names (<= 40 chars) reach codes, logs, the summary and retry feedback; recommend an allowlist of schema and mapped evidence field names, others as <other-field>.
3. Synthesis.scala:1771: docstring names nonexistent AliasSuite/ModelOutputSuite coverage; should name FieldNameSuite.
4. PromptTexts.scala:236 / output-v2 schema description: the accepted wire language now includes the alias; needs a versioned documentation decision.
5. FieldNameSuite.scala:194-264 (test gap): no test that the example's text template, filled from a real top-5 record, is VERIFIED under claim-text-v1 (PARTIALLY_SUPPORTED with the "at least" form for incomplete records). If claim-text-v1 parsed the template differently, deploy 5 would abstain NO_VERIFIED_CLAIM and sbt check would not notice.

Risks: only one alias (other drift fails closed but is now named); ~750 more input tokens; top researchers may have incomplete degree measures, needing bound wording the example does not show.

Orchestrator decision: route findings 5 (gate risk), 1, 2 and 3 to rag-engineer as repair 37 after infra-engineer's check.sh run finishes (to avoid concurrent sbt runs in one tree); finding 4 carried as a residual.

---

<!-- source: review-report-39.md -->

# Phase 14 review report 39: code-reviewer (repair 36, synchronous deadline)

Received 2026-11-19. Held outside the repository.

VERDICT: APPROVE.

Verified: core rules hold (23000 <= 25000 <= 45000; default > deadline; max - 2*timeoutMs 39000 > 21000; maxRequestSeconds and drainSeconds > max); OperationsConfig and WorkflowConfig accept 21000; QueryService budget and bulkhead arithmetic fit; out-of-range timeoutMs gets 400; worker budget 39000 > 21000; Bedrock attempts capped at 20000 ms; retry rule unchanged by repair 35; one-retry floor 16067 correct; ALB idle 130 s and smoke curl 60 s; no caller sends a now out-of-range timeoutMs; test mutations traced and effective; cleanup.sh untouched; deadline does not feed readiness, health, drain or stop timeouts.

Minor finding (carried as a residual per the orchestrator's cut-off): comments in the config (217-220, 266-269), scripts/README.md:156, smoke-test.sh:128-130 and test-config-rag-runtime.sh:95-97 claim minTimeoutMs > deadline guarantees an audited abstention instead of a 504. It does not: the deadline is checked between stages and a retry started before the deadline is bounded only by apiCallAttemptTimeoutMs (e.g. 1.8 s + 9.0 s + a 14.6 s retry = 25.4 s > 25 s client limit -> 504, no persisted audit, idempotency record IN_PROGRESS, one breaker failure). Fix: reword (infra-engineer); optional behavioural fix: cap each structured attempt at the time left (rag-engineer).

Risks: a second synthesis call now usually fits (cost); bulkhead slots held up to ~21 s (throughput); the 2000 ms margin held only by pins; RetryFloorMs from one measurement.

---

<!-- source: review-report-40.md -->

# Phase 14 review report 40: code-reviewer (repair 37 on repair 35: prompt v6, example guard, field allowlist)

Received 2026-11-19. Held outside the repository.

VERDICT: APPROVE. No critical or major finding; neither minor affects the deploy-5 top-5 DISTINCT_COAUTHOR_COUNT smoke query.

Verified: ID-named ranking claims checked by exact token match (typos, prefixes, another researcher's ID and mismatched assertion IDs all fail); ID tokens removed before number extraction; incomplete-measure policy applied as documented (lower bounds and ranks over them PARTIAL, never VERIFIED; partial answers still answer); ranking bundles carry no names (Facts.names); CopiedExample guard correct, runs before verification and composition, count-only audit, cannot drop a legitimate claim (VersionLabel lowercase, so sc-researcher:EXAMPLE is never a substring of a valid ID); allowlist complete against output-v2 and mapped names, `reasoning` acceptable, raw field name never leaves the caller; v6 registered and byte-checked, v5 and v4 kept; tests behavioural. IDs instead of names is presentation, not a correctness failure.

Minor findings (carried as residuals per the orchestrator's cut-off):
1. Synthesis.scala:295-301 / OutputSizeSuite.scala:150-183, 234-236: the v6 incomplete ranking claim costs about 215 tokens (91-char ID in text and assertion), above ClaimTokenBound 200; 9 such claims could truncate (OUTPUT_TRUNCATED). Top-5 (~1.3k tokens) unaffected. The per-claim size test still uses the v3 form.
2. answer-synthesis-v6.txt:1 / PromptTexts.scala:231: the "at least ... left out" wording is keyed on degreeMeasuresComplete for every ranking metric; for team measures and BRIDGE_SCORE it hedges exact values on VERIFIED claims (misleading wording, no false number). Should be keyed by metric (new prompt version).

Observations: the prompt overstates that copied windows/numbers are discarded (they are shown labelled CONFLICTING); a stale variable name/comment in ReplyShapeSuite.

Remaining deploy-5 risks (model behaviour): backticks around the ID, possessives, names from semantic profiles: each fails closed per claim.

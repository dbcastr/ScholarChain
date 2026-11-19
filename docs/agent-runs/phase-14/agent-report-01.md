# Phase 14 agent report 01: infra-engineer (work order 01)

Archived verbatim by the orchestrator on 2026-11-14.

```text
STATUS: COMPLETE for commit C1 (deploy 1). Item 7 found one blocker for deploy 2 only; it belongs to another owner and is reported as BLOCKED-ON below. It does not block C1, its plan, or deploy 1.
OWNER: infra-engineer
WORK ORDER: Phase 14 work order 01 (docs/agent-runs/phase-14/work-order-01-infra.md). Ingress certificate, DNS, deploy-1 toggles. Author and plan only. Nothing was applied and nothing in AWS was changed.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/infra/terraform/dns.tf

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/infra/terraform/ingress.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/variables.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/locals.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/outputs.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/environments/course.tfvars
- /home/daniel/Projects/ScholarChain/infra/terraform/environments/course-all-toggles.tfvars
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md
- /home/daniel/Projects/ScholarChain/scripts/cleanup.sh (argument grammar unchanged)
- /home/daniel/Projects/ScholarChain/scripts/deploy.sh
- /home/daniel/Projects/ScholarChain/scripts/smoke-test.sh
- /home/daniel/Projects/ScholarChain/scripts/README.md
- /home/daniel/Projects/ScholarChain/scripts/tests/test-smoke-test.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-script-docs.sh
- Not touched: iam.tf, backends/course.s3.hcl, anything outside infra/** and scripts/**, any constitutional file.

WHAT CHANGED
1. Certificate and DNS (dns.tf)
- data "aws_route53_zone" "api" reads the human-owned public zone by name. It is never created, imported or owned.
- aws_acm_certificate.api is a DNS-validated, non-exportable public certificate (`export = "DISABLED"`, so it is free), with certificate transparency logging on and create_before_destroy.
- aws_route53_record.api_certificate_validation is keyed by the hostname variable, so its keys are known at plan time.
- aws_acm_certificate_validation.api uses `timeouts { create = "30m" }`.
- aws_route53_record.api_alias is an alias A record to the ALB, created only with enable_ingress (`evaluate_target_health = false`).
- Both records use `allow_overwrite = false`, so an existing record of the same name fails the apply instead of being taken over.
- New variables `api_hosted_zone_name` and `api_domain_name`, default "":
  - regex-validated: lowercase, no wildcard, no trailing dot;
  - the hostname must lie inside the zone (a cross-variable validation);
  - a new toggle guard requires both names or neither.
- Nothing is hardcoded in .tf files.
- course.tfvars and course-all-toggles.tfvars set the hostname to api.scholarchaindcast24.click and the zone to scholarchaindcast24.click.

2. Listener wiring and the old variable
- `certificate_arn = one(aws_acm_certificate_validation.api[*].certificate_arn)`.
- A listener precondition requires the validation resource, and the toggle guard now reads `!enable_ingress || (enable_services && api_dns_enabled)`. So enable_ingress fails closed at plan time without the managed certificate. The listener can only take the ARN from the validation resource, which exists only once ACM reports the certificate ISSUED.
- `ingress_certificate_arn` is removed, also from course-all-toggles.tfvars. A free-form ARN could name a certificate for another host, an expired one, or one still pending, and a plan cannot tell. Bringing back an imported certificate would be a separate reviewed change.

3. The certificate does not depend on enable_ingress (the human's preference)
- It exists whenever both names are set, so deploy 1 creates and validates it and deploy 2 attaches an already issued certificate.
- The validation wait starts right after the certificate and its CNAME exist, and runs in parallel with the rest of the apply.
- The 30-minute bound is well inside deploy.sh's SC_TF_TIMEOUT of 3600 s.
- If it times out, the apply fails (APPLY_FAILED). ACM keeps trying for up to 72 hours, and a later re-plan finds the certificate issued.
- Read-only check: the registrar name servers match the zone's delegation set exactly (4 of 4), so validation should succeed.

4. course.tfvars for deploy 1
- enable_nat = true and ingress_allowed_cidrs = ["IP"].
- services, ingress, neptune and emr stay false; all service counts stay 0.
- The header comment now says NAT is the one tier that is on.

5. Outputs
- `api_base_url`: https://api.scholarchaindcast24.click when ingress is on, empty otherwise.
- `api_certificate`: domain_name, certificate_arn, hosted_zone_name, hosted_zone_id, alias_record.

6. Scripts
- deploy.sh, gate 5 (only when services and ingress are on): the base URL now comes from the approved plan's `planned_values.outputs.api_base_url`. If SCHOLARCHAIN_API_BASE_URL is set and differs, deploy.sh refuses (exit 11). If the output is missing, it refuses (exit 23). The variable is now optional.
- smoke-test.sh base URL order: --base-url, then SCHOLARCHAIN_API_BASE_URL, then the outputs' api_base_url. The ALB DNS name is no longer used, because the certificate does not name it and TLS would fail. If API services run behind the ALB but no base URL is known, a new check `HTTP` fails instead of silently skipping.
- smoke-test.sh question (see item 7): the window was 2015-2024, which is not a configured window, so Q1 would always have abstained. The window is now the latest window in graph.windows of the deployment config (2015-2026), and the question uses the planner's "top 5" cue. It now reads: "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?". The recorded requestedWindow is derived from the config. This goes slightly beyond "investigation only", but smoke-test.sh is my own artifact and the old question could never pass Q1. It can be dropped if you prefer.
- cleanup.sh, new inventory section T6 (read-only): it lists ACM certificates for api_domain_name, locates the zone, and lists that hostname's records (the alias A record and the validation CNAME). The hostname and zone are read from the tfvars and --var-file files.
- cleanup.sh, T5: new categories `dns` (ACM, destroyed in X3) and `zone` (Route 53 or domains, kept).
- cleanup.sh, X4: the "kept on purpose" list now names the hosted zone and the domain registration.
- cleanup.sh makes no Route 53 or ACM write call. The Terraform destroy (X3) removes only the certificate and the records Terraform created; the zone is a data source and cannot be destroyed.
- The usage line and argument parsing are unchanged, as the constitution requires.

7. Tests
- test-smoke-test.sh: 121/121 pass. New assertions cover:
  - the window end year (2026);
  - the window being one of graph.windows;
  - the "top 5" question;
  - the environment variable taking precedence over the outputs URL;
  - the outputs' api_base_url being used when the variable is unset, and the ALB name never being called;
  - check HTTP failing with no curl call when no URL is known.
- test-script-docs.sh: 27/27 pass. New static checks:
  - no `resource "aws_route53_zone"` and no aws_route53domains anywhere in Terraform;
  - the zone is a data source;
  - ingress_certificate_arn is neither declared, referenced nor set;
  - the listener takes only the validated certificate;
  - cleanup.sh calls only list-/get- operations on route53, route53domains and acm, and makes no change-resource-record-sets, delete-hosted-zone or delete-certificate call;
  - cleanup.sh keeps its dry-run usage line, and its header documents T6;
  - both READMEs document the change.

8. Documentation
- infra/terraform/README.md:
  - dns.tf added to the layout table;
  - new section "Human prerequisites (outside Terraform)", with "Domain and hosted zone": an ownership table, the validation timing, the guard behaviour, and the actions each principal needs;
  - deploy-flow text: the base URL comes from the plan, and the smoke query window;
  - cleanup: T6, plus table rows for "API certificate and DNS records" (destroyed) and "Domain and hosted zone" (kept);
  - cost rows: ACM USD 0; records USD 0, queries USD 0.40 per million, alias queries free; zone USD 0.50 per month plus queries and the annual domain, human-paid and kept after cleanup;
  - a "Phase 14 deploy 1" NAT cost note.
- scripts/README.md: the environment-variable table, the approval points, and the self-test descriptions.

COMMANDS RUN
- terraform fmt -recursive -check (infra/terraform)
- terraform init -backend=false and terraform validate (private TF_DATA_DIR)
- terraform show -json of the review plan files, to confirm the JSON path deploy.sh reads
- scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders, with and without --all-toggles. Run twice; the final runs are reported below.
- bash -n on cleanup.sh, deploy.sh and smoke-test.sh
- shellcheck -x -P SCRIPTDIR -S style on those three scripts and the two test files
- bash scripts/tests/test-smoke-test.sh and bash scripts/tests/test-script-docs.sh
- checkov -d infra/terraform --framework terraform --skip-path bootstrap
- ./scripts/check.sh
- aws-mcp aws___run_script, two read-only calls under the human prompt:
  - route53 GetHostedZone and ListResourceRecordSets, acm ListCertificates, sts GetCallerIdentity;
  - route53domains GetDomainDetail and route53 GetHostedZone.

TEST RESULTS (./scripts/check.sh, observed)
    G1 PASS 14s agent constitution (validate-agent-files.sh)
    G2 PASS 163s hook regression cases (test-hooks.sh)
    G3 PASS 1s JSON configuration parse
    G4 PASS 0s hook syntax (bash -n)
    G5 PASS 844s sbt check (format, build policy, compile, tests, contract tests, markTestRun)
    G6 PASS 58s dataset validation (offline)
    G7 PASS 0s shell syntax (bash -n) of scripts/, stubs and infra/emr/
    G8 PASS 14s shellcheck -x -P SCRIPTDIR -S style
    G9 PASS 43s script self-tests (stub aws and curl)
    G10 PASS 0s terraform fmt -recursive -check
    G11 PASS 14s terraform init -backend=false and validate
CHECK RESULTS target/check/20261115T032858Z-b8e614c5eb50
==> [check] RESULT PASS all 11 gates passed
check exit 0
sbt suites in G5 (no failures in any): 381, 140, 196, 425 (2 ignored), 292 (3 ignored), 15, 286, 137, 116 and 5.

VALIDATION RESULTS
- fmt: `terraform fmt -recursive -check` exit 0, and G10 PASS.
- validate: "Success! The configuration is valid." (root and bootstrap; G11 PASS).
- bash -n: clean on cleanup.sh, deploy.sh and smoke-test.sh, and G7 PASS.
- shellcheck: no findings, and G8 PASS.
- Security scan (checkov 3.4.3): passed 764, failed 0, skipped 23 (existing inline skips), parsing errors 0.

PLAN SUMMARY (review plans: local backend, dirty tree, placeholder email; deploy.sh refuses these by design)

Defaults variant, compared with Phase 13 (270/0/0/0):
TARGET account 577638354140 Region us-east-1 environment course variant defaults commit b8e614c5eb50a4a1912f55e94b62b9ab3ec06279 (dirty tree)
add=280 change=0 destroy=0 replace=0
stateful resource actions: 40 {"create":40}
stateful deletions or replacements: 0
IAM resource changes: 32 {"create":32}
high-cost creations: 1
  - aws_nat_gateway.main[0]
PLAN CHECKSUM sha256:12728c6ce7fefbeb0f7296a0667b8541a891e94353891e58e018971ffb1b230a
PLAN DIRECTORY infra/terraform/.terraform/plans/course/20261115T032750Z-defaults

The 10 new resources:
- aws_acm_certificate.api[0]
- aws_acm_certificate_validation.api[0]
- aws_route53_record.api_certificate_validation["api.scholarchaindcast24.click"] (zone_id Z0575830390C9CIRGE45K)
- aws_eip.nat[0]
- aws_nat_gateway.main[0]
- aws_route.app_nat[0]
- aws_vpc_security_group_egress_rule.workload_https_nat["api"], ["loader"] and ["worker"]
- aws_vpc_security_group_ingress_rule.alb_https["IP"]

The plan also reads data.aws_route53_zone.api[0], which resolved under the read-only profile to id=Z0575830390C9CIRGE45K.

All-toggles variant, compared with Phase 13 (329/0/0/0):
add=333 change=0 destroy=0 replace=0
stateful resource actions: 45 {"create":45}
stateful deletions or replacements: 0
IAM resource changes: 32 {"create":32}
high-cost creations: 21 (unchanged list: 6 ECS services, standing EMR, ALB, NAT, Neptune instance, 11 interface endpoints)
PLAN CHECKSUM sha256:efac66895756ea3a3a4d79706ed6b2d396139fdf585dba05223c7b1775be6823
PLAN DIRECTORY infra/terraform/.terraform/plans/course/20261115T032821Z-all-toggles
- 4 new resources: the certificate, its validation, the validation record, and aws_route53_record.api_alias[0] (A api.scholarchaindcast24.click, alias to the ALB).
- The ALB ingress rule key changed from the placeholder 203.0.113.0/24 to IP (same count).
- Output api_base_url = "https://api.scholarchaindcast24.click".
- Stateful replacements: none in either variant.

IAM diff: none.
- iam.tf is unchanged. The IAM resource addresses are identical to Phase 13 (32 creates), and the plan contains no acm: or route53: grant.
- No IAM change is needed because iam.tf enumerates no Terraform-apply role: apply runs under the human-held administrative principal (iam.tf lines 26-27). release-deployer and pipeline-operator do not use ACM or Route 53, and smoke-test.sh makes no ACM or Route 53 call.
- The apply principal needs:
  - acm: RequestCertificate, DescribeCertificate, ListTagsForCertificate, AddTagsToCertificate, DeleteCertificate;
  - route53: ListHostedZones, GetHostedZone, ListTagsForResource, ChangeResourceRecordSets (this zone only), ListResourceRecordSets, GetChange.
- This list is in the README.

High-cost resources: the NAT gateway in deploy 1.

Cost impact:
- The certificate costs USD 0 and the records cost USD 0. Route 53 standard queries are USD 0.40 per million and alias queries are free (list price, UNVERIFIED).
- The zone costs USD 0.50 per month plus the annual domain. The human pays these, and they are kept after cleanup.
- Deploy 1 adds the NAT gateway at USD 0.050 per hour: USD 1.20 per day, USD 36.50 per month. Left on for a whole month, the NAT alone exceeds the USD 25 budget.

REQUIRED ENVIRONMENT VARIABLES (names only)
- TF_VAR_budget_notification_email
- AWS_PROFILE (the deployment principal)
- SCHOLARCHAIN_AWS_READONLY_PROFILE (review plans)
- SCHOLARCHAIN_SMOKE_API_KEY (deploy 2)
- SCHOLARCHAIN_API_BASE_URL (now optional for deploy.sh and smoke-test.sh; must equal the plan's api_base_url if set; still required by run-experiment.sh query-load)
- SC_TF_TIMEOUT and SC_AWS_TIMEOUT (optional)

ITEM 7: what deploy 2 needs for smoke checks Q1 and Q2 (from the code)
- Planning. The question is classified as RESEARCHER_RANKING with DISTINCT_COAUTHOR_COUNT, and no names (QueryPlanner.scala 767-808; the Breadth regex at 734 and RankingCue at 730). TopN only matches "top N" (373), so the old "Which 5" also got the default ranking size of 10.
- Name resolution: none happens, because no researcher is named.
- Stores read:
  - DynamoDB ResearcherMetricCache: the stored top-k ranking keyed by (graphRunId, window, metricVersion, metric) (GraphStages.scala 94-98 and 306; MetricsLoader.scala topK 729-752 with rankingPk), plus each ranked researcher's metric record and community size (GraphStages.scala 74-84; metricsWithCommunitySize in MetricsLoader.scala 633).
  - S3 Vectors: queried by the semantic agent (CollaborationWorkflow.scala 384). A failure there only adds an issue and is not needed for a non-abstaining answer.
  - Neptune: not read for this question. PathFinder runs only for DIRECT_COAUTHORS or SHORTEST_PATH (GraphStages.scala 465-486), and CommunityAnalyst only for COMMUNITY_COMPARISON or BRIDGE_RANKING (691).
  - With enable_neptune false, the query-api still starts: the Neptune client is built lazily against "neptune-disabled.invalid" (AwsStorage.scala 150-157; AwsClients.scala 210-229).
  - So enable_neptune and neptune_load: true are NOT needed. DynamoDB metrics plus Bedrock are enough; S3 Vectors are optional.
- Pipeline stages that fill these stores: Hadoop, then ER, then Spark on EMR, then MetricsLoad (DynamoDB metrics and rankings), then NameIndexLoad (EntityLinkCache; not used by this question), then EmbedEnqueue and EmbedWork (S3 Vectors) (workflow.tf 344-355).
- Window defect, fixed in smoke-test.sh:
  - Rankings exist only for graph.windows ["1936-2026","2003-2014","2015-2026"] (scholarchain-config-course.yaml line 148).
  - Any other window yields NO_RANKING, and the answer abstains with "No deterministic graph evidence" (GraphStages.scala 306-313; CollaborationWorkflow.scala 432; the test ResolverGraphSuite.scala 216-223 asserts exactly this).
  - The old 2015-2024 question could therefore never pass Q1.
- Sample data: the dblp input glob samples/*.xml (config line 377) covers both samples.
  - dblp-2026-10-03-head-sample.xml has one 2015 paper.
  - dblp-synthetic-coauthorship-sample.xml has multi-author papers from 2021 to 2023, including one with 12 authors.
  - So the 2015-2026 distinct-coauthor ranking should be non-empty. I did not run the pipeline to confirm this.
- Claim citations (Q2) depend on the Bedrock synthesis and the claim verifier at run time. This cannot be proven offline.

BLOCKED-ON OWNER: storage-engineer, for deploy 2 only (route through the orchestrator; it may need a pipeline stage from infra-engineer afterwards).

BLOCKED-ON EVIDENCE:
- The services refuse to start without a RunLedger MANIFEST item for the served graph run.
  - Composition.binding calls `storage.runLedger.getManifest(graphRunId)` and returns Left("the served graph run has no manifest in the run ledger") (modules/services/.../runtime/Composition.scala 350-353).
  - That failure aborts engine construction for query-api and query-worker (AwsRuntime.scala 54-65 and 75-81). ServiceProcess then logs startup_failed and calls sys.exit(1) (ServiceProcess.scala 90-96).
- No production code writes that item. `RunLedgerRepository.recordManifest` (modules/storage/.../dynamodb/Repositories.scala 100) is called only from tests (DynamoSuite.scala).
  - None of the pipeline stages calls it: Spark (it calls no AWS API, LoadManifests.scala line 10), MetricsLoad, NameIndexLoad and EmbedEnqueue.
- Result: in deploy 2, query-api would crash-loop, the services would never stabilize, and Q1 would fail.
- Needed: a storage CLI step that records the Spark graph run's RunManifest, with its datasetSnapshots, in RunLedger. infra-engineer would then wire that step into the state machine; the loader role already has a conditional PutItem on run-ledger.

HUMAN APPROVAL POINTS
- Review and sign the deployable S3-backend plan of C1 when it is made. The review checksums above are not deployable.
- Accept the NAT cost of deploy 1 and the time limit it implies.
- Accept the removal of ingress_certificate_arn.
- Accept the smoke-question change, which goes slightly beyond "investigation only".
- Accept the deploy.sh change: the base URL now comes from the plan, and SCHOLARCHAIN_API_BASE_URL is optional.

ASSUMPTIONS
- ACM DNS validation completes within 30 minutes once the CNAME exists. Delegation was verified.
- The human apply principal has the ACM and Route 53 actions listed above.
- Non-exportable public ACM certificates are free (list price, UNVERIFIED).

RISKS
- Variable-validation and guard failure paths (hostname outside the zone, only one of the two names set, ingress without names) were not exercised by a plan. Only the success paths were planned. They are worth a code-review read.
- An ACM certificate that is not attached to a load balancer may not be renewed automatically (UNVERIFIED). This does not matter over the course timeline.
- The read-only principal was shown to have route53 GetHostedZone and ListResourceRecordSets, and acm ListCertificates. acm DescribeCertificate and ListTagsForCertificate, which plans need once the certificate is in state, could not be exercised because no certificate exists yet. ReadOnlyAccess includes them.
- NAT left on past about two to three weeks breaks the USD 25 budget.

MANUAL ACTION REQUIRED
1. Human: make sure the apply principal holds the ACM and Route 53 actions above, scoped to zone Z0575830390C9CIRGE45K where possible. A read-only IAM change is needed only if a later plan.sh run fails on acm DescribeCertificate.
2. Human: after deploy 2, run cleanup, or make a reviewed change that turns enable_nat off, so the NAT does not run all month.
3. For deploy 2 (not C1):
   - fix the RunLedger manifest blocker above;
   - make sure Bedrock model access for Claude Haiku 4.5 (US inference profile) and Titan Text Embeddings V2 is enabled in the account (UNVERIFIED);
   - set services_graph_run_id and services_er_run_id from the pipeline run.
4. The hosted zone and domain charges continue after cleanup until the human removes them.

NEXT GATE: code review of the infrastructure diff and human sign-off of the plan; no apply.
```

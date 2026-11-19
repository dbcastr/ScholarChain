# Phase 14 review report 01: code-reviewer (work order 01 diff)

Archived verbatim by the orchestrator on 2026-11-14.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Review the uncommitted Phase 14 infrastructure diff against HEAD b8e614c (work order docs/agent-runs/phase-14/work-order-01-infra.md), read-only. Also check the author's deploy-2 blocker claim.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: git diff HEAD (stat; Terraform files; scripts; tests; READMEs), ls, grep and rg-style greps (recordManifest/getManifest/MANIFEST/runLedger callers, route53/acm/required_version, ingress_certificate_arn leftovers, import/moved/removed blocks, graph windows), jq on summary.json of both review plans, plus Read of dns.tf, deploy.sh, cleanup.sh, smoke-test.sh, common.sh, QueryPlanner.scala, WorkflowConfig.scala, Composition.scala, AwsRuntime.scala, ServiceProcess.scala, iam.tf, course.tfvars, plan.txt excerpts, the agent report, the work order and the step-01/02 notes. I did not read plan.tfplan or any state file.
TEST RESULTS: not run (reviewer is read-only). The work order reports ./scripts/check.sh 11/11 PASS (target/check/20261115T032858Z-b8e614c5eb50). I did not re-run it.
VALIDATION RESULTS: summary.json shows add=280 change=0 destroy=0 replace=0 for defaults and 333/0/0/0 for all toggles, matching the report. In plan.txt (defaults): aws_acm_certificate.api[0] has Project/Environment tags via default_tags, export DISABLED, and domain_validation_options.domain_name known at plan time. aws_route53_record.api_certificate_validation["api.scholarchaindcast24.click"] has zone_id Z0575830390C9CIRGE45K and allow_overwrite false. aws_acm_certificate_validation has a 30m timeout. All-toggles plan.txt: aws_lb_listener.https[0] gets certificate_arn "known after apply", aws_route53_record.api_alias[0] is created, and api_base_url = "https://api.scholarchaindcast24.click".

VERDICT: APPROVE (no critical or major findings; three minor findings below go to infra-engineer)

FINDINGS: severity | file:line | failure input | expected impact | owning agent
1. minor | scripts/deploy.sh:157-166 and scripts/cleanup.sh:111-123, 205-230 | No test runs gate 5's new branches: plan-derived base URL, refusal when the output is missing (exit 23), refusal when the env var differs (exit 11). No test runs cleanup's T6 code either (tfvar_name, dns_inventory, the JMESPath queries, the `awk '$2 == "False"'` zone parsing). Example: a wrong jq path in line 159, or a broken JMESPath literal in T6. | With a wrong jq path, gate 5 refuses every deploy-2 plan; this fails closed, with no mutation. With a broken T6 query, the dry-run prints "(... failed)" and still exits 0, so the before/after cleanup inventory silently lacks the certificate and records. This breaks Definition of Done item 2 and the work order's "script self-tests when scripts change". The harness policy is that tests never execute a gated script. Suggested fix: move the logic into scripts/lib functions, for example a plan-to-base-URL helper and the tfvars name reader, and test those with the stub aws. | infra-engineer
2. minor | scripts/tests/test-script-docs.sh:75-82 | The read-only check over cleanup.sh only sees calls written `sc_aws (route53|route53domains|acm) <op>` on one line. The verb deny list covers only change-resource-record-sets, delete-hosted-zone and delete-certificate. These would all pass the test: adding `aws route53domains delete-domain ...` or `aws route53 change-tags-for-resource ...` (raw `aws`), or writing `sc_aws route53 \` with the operation on the next line. | The test that backs the "cleanup makes no Route 53 or ACM write call" claim would pass if that behaviour broke. Suggested fix: grep for any `(aws|sc_aws)[[:space:]]+(route53|route53domains|acm)` token, joining continuation lines first, and require every operation to match `^(list|get|describe)-`. | infra-engineer
3. minor | infra/terraform/variables.tf:266-273 | api_domain_name may be up to 253 characters. Per the ACM RequestCertificate API reference (not re-fetched in this run), the first domain name of a certificate cannot exceed 64 octets. Example: a 65-character hostname inside the zone. | It passes variable validation and plan, then RequestCertificate fails partway through an apply that has already created other resources (APPLY_FAILED). That is the unplanned failure path the work order asked about. Suggested fix: `length(var.api_domain_name) <= 64`. | infra-engineer

The points the work order asked about, all checked against the code with no defect found:
- Hostname outside the zone: the endswith(".${zone}") check refuses it, so `badexample.org` against zone `example.org` fails. Wildcards and trailing dots fail the regex.
- Only the domain set: the api_domain_name validation refuses it.
- Only the zone set: api_dns_enabled is false, so no data-source lookup runs, and the toggle-guard precondition locals.tf:304-307 fails the plan.
- Ingress without names: both the toggle guard (locals.tf:300-303) and the listener precondition (ingress.tf:76-81) fail. certificate_arn is `one([])` = null, so it cannot silently attach anything.
- Cross-variable validation: it needs Terraform 1.9 or later; versions.tf pins ~> 1.17.0.
- for_each keys: toset([var.api_domain_name]) is known at plan time. domain_validation_options.domain_name is also known in the plan, so the map lookup only yields unknown record fields.
- allow_overwrite = false on both records: the zone holds only NS and SOA (step-01-domain.md line 14), so nothing conflicts, and an existing human record would fail the apply instead of being taken over.
- create_before_destroy on the certificate: on replacement, the new certificate is validated before the listener update (the listener depends on aws_acm_certificate_validation). The old certificate is destroyed after its dependents are updated. No cycle: create_before_destroy propagates only to dependencies, and the certificate has none.
- Validation timeout: the 30m create timeout sits inside SC_TF_TIMEOUT=3600 (common.sh:36, 102). Only the certificate and its record precede the wait.
- Zone safety: nothing can destroy or modify the zone. There is no `resource "aws_route53_zone"`, no aws_route53domains_*, and no import, moved or removed block. Terraform writes only the two records into the zone.
- cleanup.sh calls: on route53, route53domains and acm it makes only these calls: acm list-certificates, route53 list-hosted-zones-by-name, route53 list-resource-record-sets. The argument grammar (lines 85-99) is unchanged.
- deploy.sh gates: no gate is weakened. Gate 5's new checks (lines 153-167) run before the evidence directory, the pre-deploy reads, the image push and the apply. The base URL is now tied to the checksum-approved plan rather than a free environment value, which binds more tightly than before.
- smoke-test.sh fail-closed: the ALB DNS name is no longer used. Running APIs behind the ALB with no base URL now fail check HTTP (lines 483-485). A malformed or missing graph.windows makes the script die (exit 2), so verification fails.
- Planner: for "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?", QueryPlanner.scala gives Between (369) → window 2015-2026 and TopN (373) → graphLimit 5. Breadth (734-738) gives DistinctCoauthorCount, and RankingCue (730) gives RESEARCHER_RANKING (787-790). No name, cue name, topic or institution is extracted: "Who" is a stop word, the between-person cue has a (?![0-9]) lookahead (404), and "researchers" matches no topic cue. The old question had no TopN cue, so its ranking size was the default, and its window 2015-2024 is not in cfg.windows (WorkflowConfig.scala:231 reads graph.windows).
- Course config: infra/config/scholarchain-config-course.yaml:148 has windows ["1936-2026", "2003-2014", "2015-2026"], and the sort at smoke-test.sh:231 selects 2015-2026. The cited test exists: ResolverGraphSuite.scala:217, "a window without stored metrics abstains without calling the model".
- Documentation: I found no claim the code does not back. Cost figures are marked UNVERIFIED where they are list prices. iam.tf:26-27 confirms that no role defined in iam.tf runs the apply, and step-02-deploy-role.md:11 shows the deploy role holds AdministratorAccess.

DEPLOY-2 BLOCKER CLAIM: CONFIRMED (not a finding against this diff).
- Composition.scala:350-361: binding() calls storage.runLedger.getManifest(graphRunId); `case None => Left("the served graph run has no manifest in the run ledger")`. engine() calls binding at line 377.
- AwsRuntime.scala:55-65: engineFor ends in Composition.engine (line 64). It is used for QueryApi (line 79) and for worker() (line 114). jobs-api, evidence-api, explain-api and graph-api (lines 82-88) do not build the engine, so only query-api and query-worker fail.
- ServiceProcess.scala:110-115 and 136-139: an assemble or worker Left goes to fail(), which logs startup_failed and calls sys.exit(1) (lines 90-96).
- Repositories.scala:100 defines recordManifest, the only writer of recordKey "MANIFEST" (line 111). It is called only from tests (DynamoSuite.scala:221, 225, 228, 580, 630). No other main source mentions MANIFEST as a ledger key: SparkLoadExport.scala has only error-code strings, and TableDesigns.scala:95 is documentation. NeptuneBulkLoad takes a RunLedgerRepository but never calls recordManifest.
- No Terraform, state-machine or script writes run-ledger items: workflow.tf has no run-ledger or PutItem match.
- Consequence: in deploy 2, query-api crash-loops and `ecs wait services-stable` (deploy.sh:329) fails, so verification fails and the rollback gate runs.

ASSUMPTIONS:
- The ACM 64-octet first-name limit (finding 3) comes from the ACM API documentation as I know it; I did not fetch it in this run.
- I assume AWS provider 6.72's aws_route53_zone data source uses ListHostedZones, GetHostedZone and ListTagsForResource, as the README lists.
- AWS CLI text output renders booleans as "False"/"True", which cleanup's zone parsing relies on.

RISKS:
- Precedence carried over from before: smoke-test.sh still prefers SCHOLARCHAIN_API_BASE_URL over the outputs' api_base_url, and does not compare the two when run on its own (deploy.sh compares them only for services+ingress plans). A stale value from another environment would send the smoke API key to that host.
- The smoke window test only checks the result for the committed config (2015-2026). It does not test the selection logic against another window set.
- The NAT in deploy 1 costs about USD 36.50 per month against the USD 25 budget. This needs a human cost approval; it is not a code defect.
- The services exit at startup (see the blocker above), so deploy 2 cannot pass Q1 until storage-engineer adds a manifest-recording step and infra-engineer wires it into the pipeline.

MANUAL ACTION REQUIRED: none from this review. The author's own human approval points still stand: removal of ingress_certificate_arn, the deploy.sh base-URL change, the smoke-question change, and the NAT cost.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator routes the three minor findings to infra-engineer (optional before the C1 plan; none blocks deploy 1), and routes the confirmed deploy-2 RunLedger blocker to storage-engineer; re-review after repair.
```

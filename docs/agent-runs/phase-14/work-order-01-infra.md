# Phase 14 work order 01: infra-engineer (ingress certificate, DNS, deploy-1 toggles)

Routed by the orchestrator on 2026-11-14 after these human decisions: the certificate is managed in Terraform; the hosted zone is human-owned; the hostname is `api.scholarchaindcast24.click`; the allowlist is IP

```text
Use the infra-engineer agent for Phase 14 work order 01: prepare the Terraform change needed before the first deployable plan (commit C1). Author and plan only. Never apply. Make no AWS mutation.

Context:
- Phase 14 deploys in stages (docs/agent-runs/phase-14/step-00-preflight.md and step-01-domain.md).
  - Deploy 1: foundations plus NAT, services and ingress off.
  - Then a bounded pipeline run loads the course sample data.
  - Deploy 2: services and ingress on, and the full smoke test (scripts/smoke-test.sh Q1, Q2, E1, X1, I1, I2, ERR) runs against https://api.scholarchaindcast24.click.
- The ALB serves HTTPS only and needs an ACM certificate. Human decision: the certificate is managed in Terraform.
- The domain scholarchaindcast24.click was registered by the human through Route 53 Domains in account 577638354140. Its public hosted zone (id Z0575830390C9CIRGE45K, holding only NS and SOA) was auto-created by the registrar. The zone is human-owned and outside Terraform: Terraform reads it with a data source and must never create, import, or own it.

Required changes:
1. Certificate and DNS.
   - Add an ACM public certificate for the API hostname, validated by DNS: validation records in the existing zone, then aws_acm_certificate_validation.
   - When ingress is on, add a Route 53 alias A record from the hostname to the ALB.
   - The hostname and the zone (by name or id) are externalized variables set in environments/course.tfvars (api.scholarchaindcast24.click, scholarchaindcast24.click). Nothing is hardcoded in .tf files. Mirror the values in course-all-toggles.tfvars as the review-only file requires.
   - Wire the managed certificate to the HTTPS listener, replacing the manual ingress_certificate_arn input. Keep or remove that variable as you judge best, and justify the choice. Update the toggle guards so enable_ingress still fails closed without a valid, issued certificate.
   - Decide, and justify, whether the certificate exists independently of enable_ingress. The human's preference is that it is created and validated in deploy 1 (public ACM certificates are free), so it is already issued for deploy 2. Account for the validation wait inside deploy.sh's terraform timeout.
2. course.tfvars for deploy 1:
   - enable_nat = true;
   - ingress_allowed_cidrs =IP;
   - enable_services, enable_ingress, enable_neptune and enable_emr stay false, and service counts stay 0. The deploy-2 toggles are a later, separate change.
3. IAM.
   - Grant the deployment principal or role defined in iam.tf (if its actions are enumerated) exactly the ACM and Route 53 actions it needs, with record changes scoped to that zone.
   - Make sure plan-time reads (ACM and Route 53 describe, list and get) work under the read-only principal that plan.sh --readonly-profile uses. If that needs a human-side IAM change, list it under MANUAL ACTION REQUIRED.
4. Cleanup and inventory.
   - scripts/cleanup.sh (and its dry-run inventory) must remove the certificate and the records Terraform created, and must never touch the hosted zone or the domain.
   - Do NOT change cleanup.sh's argument grammar (constitutional dependency, docs/agents.md section 7).
5. Outputs: expose the API base URL (https://<hostname>) so the deployment evidence records it.
6. Documentation and tests.
   - Update infra/terraform/README.md: layout, the human prerequisite "domain and hosted zone", the cost rows (ACM free; Route 53 zone USD 0.50/month and query cost, human-paid), and cleanup.
   - Update scripts/README.md where a script's behaviour or inputs change, and the script self-tests when scripts change.
7. Investigation only, no change outside infra/** and scripts/**: answer from the code what must exist for the deploy-2 smoke test to pass Q1 and Q2 (a non-abstaining SYNC answer with at least one claim citing evidence).
   - Which stores does the query workflow read: DynamoDB metrics and the name index, S3 Vectors, Neptune?
   - Does it need enable_neptune and a pipeline run with neptune_load: true, or are DynamoDB and S3 Vectors enough?
   - Which pipeline stages populate those stores?
   - Does the course sample data contain the researcher or collaboration the smoke question targets?
   Cite file:line. If a change in another module is needed, return it as BLOCKED-ON with the owner named.

Do not touch: infra/terraform/backends/course.s3.hcl (the human writes it from the bootstrap output after creating the state bucket), any path outside infra/** and scripts/**, or any constitutional file.

Validation (paste exact output):
- terraform fmt -check and validate;
- scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders, with and without --all-toggles. Report add/change/destroy/replace counts versus Phase 13 (270/0/0/0 defaults, 329/0/0/0 all toggles) and every new resource and IAM change;
- ./scripts/check.sh (includes sbt check), which must pass.

Return the full report contract, plus: the new resources, the IAM diff, cost impact, the answer to item 7, and any MANUAL ACTION REQUIRED.
```

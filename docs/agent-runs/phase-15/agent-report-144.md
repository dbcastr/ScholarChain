# Phase 15 agent report 144: deploy-engineer, final evidence archive and cleanup before-inventory (work order 127, prompt-only)

Archived by the orchestrator on 2026-11-27, condensed from the agent's final report.

## Orchestrator verification
- reports/deployments/phase-15-final/evidence: `sha256sum -c --quiet SHA256SUMS` printed archive OK.
- reports/deployments/cleanup/20261127T001844Z/inventory-before.txt sha256 6c3889769c53355c712375430b2e9ce0227c7a67e551afd4dd95b8b3143946c2. Line 1498 lists vpce-040b14bba21f3edb2 as NOT-TERRAFORM EMR-CREATED.

STATUS: COMPLETE
OWNER: deploy-engineer

## Step 1: archive (scripts/archive-evidence.sh --kind deployment --id phase-15-final)
- **Sources:** deploy 13 (reports/deployments/20261126T075813Z-b4ac4421c8a4), pipeline runs p15-10k-07 and p15-10k-05, the last full check (target/check/20261126T223133Z-d21424efd82f), and a CloudWatch export (GetMetricData, read-only) for 2026-11-24T00:00Z to 2026-11-27T01:00Z, period 60.
- **Result:** PASS; 10 items, verified (11 entries OK).
- **metrics/cloudwatch.json:** 23 MB; 185 queries, 1,635 series, 1,047 non-empty, 452,636 datapoints.
- archive.json: gitSha 9167b318…, treeDirty true.

## Step 2: cleanup dry-run (`scripts/cleanup.sh --env course --dry-run --var-file infra/terraform/environments/course.tfvars`)
- **T1 state:** 394 addresses, 350 managed resources.
- **T2 tagged resources:** 442 ARNs.
- **T3:** only the 5 long-running ECS service tasks (jobs, evidence, query, explain APIs and query-worker, revision :26). 0 active EMR clusters, 0 running pipeline or rollback executions.
- **T4 buckets:** 8 buckets, 163,965 current objects, 165,453 versions, about 57.3 GB (raw 14.4 GB, curated 36.9 GB, graph 4.9 GB, …). The vector bucket has 10 indexes.
- **T5:** every category is destroyed by X3, apart from:
  - Terraform state: kept;
  - the KMS key: 7-day window;
  - the Route 53 zone and domain: human-owned.

  Secrets are deleted without a recovery window.
- **T6:** certificate 465e0d60… for api.scholarchaindcast24.click, plus 2 records in zone Z0575830390C9CIRGE45K; all destroyed by X3, and the zone is kept.
- **T7:** 2 Terraform gateway endpoints (s3, dynamodb), plus **vpce-040b14bba21f3edb2** (Interface, emr-service-cell01, Name=emr-service-vpce, NOT-TERRAFORM EMR-CREATED). X3 does not remove it; it can block the VPC, subnet and security-group destroy, and it bills hourly.

## Retained after --execute
1. vpce-040b14bba21f3edb2: human removal, before --execute.
2. **Neptune manual snapshot scholarchain-course-graph-final** (from the earlier cluster scholarchain-course-graph, 2026-11-26T04:08:28Z). It is not in Terraform state, so the destroy leaves it billing for storage. This is the agent's inference from T1 and DescribeDBClusterSnapshots.
3. The automated snapshot of g2 is expected to go with its cluster (not verified).
4. The KMS key, during its 7-day window.
5. The state bootstrap, the Route 53 zone and the domain, by design.

## To commit before --execute
reports/deployments/phase-15-final/evidence/**, reports/deployments/cleanup/20261127T001844Z/ (inventory-before.txt, plus init.log optionally), and the docs/agent-runs files.

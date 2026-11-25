# Phase 15 agent report 78: infra-engineer, Deploy A (bedrock-state) variant and worker concurrency (work order 45)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.

STATUS: COMPLETE
OWNER: infra-engineer

## Change
- **Course environment in bedrock state:**
  - course.tfvars: `embedding_provider = "bedrock"`, target 9250, `embedding_max_units = 20000` (the variables.tf default that applied before decision-14);
  - the 4 config files name the -v1 indexes;
  - the deployed file is byte-identical to the 10k input, **sha256 242b7b7ffc732fc31c917ce3884f93a7f9dc8340b2f754f29e58dc61822adde9**.
- **`embeddingWorker.concurrency` 4 → 10, in this commit.**
  - Visibility worst case 960000 → 320000 ms, against 1200 s.
  - Neutral under bedrock: the shared limiter keeps Titan at 60 requests per minute, one text per request.
  - Voyage: one receive batch becomes one request of up to 10 texts, about 1,025 requests for 10,250 units.
- **Tests are state-independent.**
  - course_inputs and emr_network follow whichever state course.tfvars selects.
  - test-terraform-embedding-provider.sh is rewritten:
    - P0: the committed state is consistent;
    - P1/P2: both states pass in private copies and differ only in the 5 index lines per file;
    - P3: the non-committed state also passes course_inputs and emr_network;
    - P4: placeholder and key scans;
    - P5: 5 mutations fail as intended.
- **Docs:** README "two course states" table, concurrency rationale, Deploy A/B steps. Descriptions and comments only in variables.tf and locals.tf.

## Voyage flip (work order 46): 23 value lines only
- course.tfvars:159-161: `"voyage"`, 10250, 10500.
- `-v1"` → `-v2"` on 5 index lines in each config file:
  - deployed and 10k and 50k: lines 98-102;
  - samples: lines 95-99.
- Expected deployed sha256 after the flip: 14db9f8a58fcc0c312d1c4d4ade37f13792f528486c90de1035c31219e4c182f (computed in memory).

## Validation
- **`scripts/check.sh`: RESULT PASS, all 12 gates passed** (target/check/20261125T004713Z-7653baea4572).
  - G5 sbt check 668 s: 402, 402, 159, 507, 436, 224, 125, 15, 137, 286, 5, all 0 failed; checkDeployConfig OK, sha 242b7b7f….
  - G9 script tests 1037 s: embedding-provider 47/0, course-inputs 26/0, emr-network 41/0.
- checkov: 810 passed, 0 failed, 30 skipped.

## Expected Deploy A plan (from code only; UNVERIFIED until plan.sh runs)
- Adds: the Voyage secret (empty) and 5 -v2 indexes.
- Changes: task-definition revisions (new env), config object, state machine (enqueue 1200 s, embed-work 3300 s), loader IAM paths covering both sets.
- No key injection, no ReadVoyageApiKey grant, no stateful replacement.

## Assumptions and risks
- The bedrock hard bound is 20000. The human may prefer a tighter value (one line plus 2 test expectations).
- Concurrency 10 has not been exercised against live Voyage.
- The flip was not simulated end to end on the committed files: a scratch-copy command was refused by the guard and not retried. The voyage state is covered in private copies on every check.sh.

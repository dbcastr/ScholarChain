# Phase 15 agent report 89: infra-engineer, review-21's three minor documentation findings fixed (work order 57)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- Orchestrator verification (read-only):
  - check57.log (scratchpad, sha256 55b4a0b7…) ends `RESULT PASS all 12 gates passed`, exit 0;
  - deployed config = 10k input sha256 b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd;
  - with comments filtered out, the deployed and 50k configs still change only `maxRecords` 1000000 → 1500000, and course.tfvars has no new value lines;
  - combined tracked diff (work orders 53, 54 and 57), `git diff --diff-filter=M HEAD -- infra scripts | sha256sum` = df64a53d80dd515723d8b50dc56ebdb1d0650baf52b3ed564c07d5c8691ffd83 (14 files).

STATUS: COMPLETE
OWNER: infra-engineer

## Fixes
1. README (about :1031): the validation cap now reads "at most 750 (720 before work order 54; course sets 750 for its 739-minute worst case)".
2. Cost figures at the README's rates (vCPU USD 0.04048/h, GB USD 0.004446/h):
   - course.tfvars: the extra 4 GB costs about USD 0.053 over 10,800 s (storage-loader 9,600 s plus embed-enqueue 1,200 s);
   - README: neptune-load 4,800 s, USD 0.101 (default-wait 0.063 kept in brackets); Fargate subtotal 0.44 with the course Neptune bound; the USD 0.75 sentence shows its parts.
3. The "shared by" list now covers the Neptune planner, metrics, name index, vector-load (LoaderCommands.scala:688), the embed-enqueue fallback (EmbeddingCommands.scala:234-235; both course inputs set the flag) and rag loadBatch (EmbeddingPipeline.scala:57; min with 20,000, unchanged). It is in the config comment and README:169.
   - 10k input re-copied; 50k regenerated per rule C1 (sha256 20b15057…); samples unchanged.

## Validation
- Targeted: 25/0, 26/0, 100/0, 47/0.
- **`scripts/check.sh`: RESULT PASS, all 12 gates** (target/check/20261125T083520Z-a9f2eafb9518). checkDeployConfig sha b5803b33….

Expected plan unchanged from agent-reports 86 and 87 (new config key b5803b33…).

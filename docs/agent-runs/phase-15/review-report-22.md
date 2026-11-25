# Phase 15 review report 22: code-reviewer, follow-up review of work order 57 (APPROVE)

Archived by the orchestrator on 2026-11-25, condensed from the reviewer's report.
- Scope: the combined tracked diff on HEAD a9f2eaf over infra/** and scripts/** (work orders 53, 54 and 57), sha256 df64a53d80dd515723d8b50dc56ebdb1d0650baf52b3ed564c07d5c8691ffd83 (confirmed by the reviewer).

VERDICT: APPROVE (no findings)

## Verified
1. **All three review-21 findings are closed:**
   - the cap reads 750 (README:1031, matching variables.tf:857);
   - the cost arithmetic is rechecked at the README's rates: neptune-load 0.1014 → 0.101; Fargate 0.337 + 0.101 = 0.44; total 0.75; extra 4 GB 3 h × 0.0178 = 0.053 (README:2303-2318; course.tfvars:189-191);
   - the "shared by" list matches the code (LoaderCommands.scala:688; EmbeddingCommands.scala:234-235; EmbeddingPipeline.scala:57, maxEnqueuePerRun 20000).
2. **Configs:**
   - the only non-comment change is still maxRecords 1500000;
   - deployed = 10k input, b5803b33…;
   - 50k follows rule C1 (20b15057…); samples unchanged.
3. **Nothing else changed:**
   - 9 files have blob hashes identical to the review-21 versions;
   - the other 5 files changed only at the fix locations.

Optional note (no change requested): `BoundedIngestion.runAws` (BoundedIngestion.scala:576) also reads the key. It is reached only from the opt-in AWS test suite and has no runtime effect. Editing the config comment again would change the sha, so the reviewer recommends leaving it.

Open items carried over from review-21: risks R1-R7, and the human's sign-off of the 720 → 750 validation cap.

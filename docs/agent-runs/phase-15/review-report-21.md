# Phase 15 review report 21: code-reviewer, 10K-rerun fix (work orders 53 and 54) (APPROVE)

Archived by the orchestrator on 2026-11-25, condensed from the reviewer's report (work order 55).
- Scope: the tracked diff on HEAD a9f2eaf over infra/** and scripts/**, 14 files, sha256 6b40edeaa63fa7c3f8faa8879837b26097dfcead1ed6384239104466d09d42f9 (confirmed by the reviewer).

VERDICT: APPROVE (3 minor documentation findings)

## Verified
1. **Bounds chain:**
   - Neptune bound 3600 + 900 = 4500 (workflow.tf:375, :451-455); state timeout 4800 (:507).
   - Worst case 44,340 s = 739.0 min against 750 × 60 = 45,000 (locals.tf:409; workflow.tf:859). 738 is refused.
   - Validation is 10-750 (variables.tf:857).
   - Script `max_wait=770` (run-bounded-pipeline.sh:198) passes :220 and outlasts the backstop by 20 minutes.
   - The poll guards hold (locals.tf:424; LoaderCommands.scala:161-165).
2. **Config:** exactly one value line in each file; deployed = 10k input (8c534ca9…); 50k follows rule C1; samples unchanged.
3. **Memory:** no defect.
   - The planner keeps RowRefs, not rows, and renders CSV in memory (NeptuneLoadPlanner.scala:330-333, :702-747). COAUTHORED_WITH rows are counted but not stored.
   - Linear projection from the 767k-row probe (1,727 MB peak): about 2.7 GB at 1.2M against about 6 GiB of heap. Unmeasured.
   - An out-of-memory failure happens before any Neptune, ledger or lock write (LoaderCommands.scala:247-254 before :316).
4. **Gated script:** only the default wait and comments change.
5. **The new tests would fail without the change** (course_values, the 738 run, the default-wait run, test-script-docs:238-253, config-inputs.py:109, course_inputs_filled:70).
6. No stale 740 anywhere.
7. **Expected plan:**
   - config object replaced;
   - 4 terraform_data in place;
   - 9 task definitions replaced (the loaders read the config baked into the image);
   - state machine in place;
   - no IAM content, stateful or cost-resource change.

## Findings (all minor, owner infra-engineer)
1. infra/terraform/README.md:1031 still says the validation cap is 720.
2. Worst-case cost figures still use the 2700 s Neptune bound (course.tfvars:188-189; README.md:2302, :2305, :2315). They understate the worst case by about USD 0.04 per run.
3. The "shared by" list is incomplete. It omits vector-load (LoaderCommands.scala:688), the embed-enqueue fallback (EmbeddingCommands.scala:235) and rag `loadBatch` (EmbeddingPipeline.scala:57), in the config comment and README.md:169. There is no runtime effect today.

## Risks
- R1: the planner heap at 1.2M real rows is unmeasured. An out-of-memory failure is safe but loses about 2 hours.
- R2: the 900 s planning margin inside the 4500 s bound is unmeasured.
- R3: db.t4g.medium bulk-load throughput is unmeasured (needs about 300 rows/s or more).
- **R4: after a NeptuneLoad exit 7, the graph lock stays held by that graph run** (LoaderCommands.scala:225-229).
  - run-bounded-pipeline.sh refuses `neptune_load: true` while the lock exists (:114-118).
  - A new pipeline run would get CONFLICT (exit 8).
  - Recovery needs a neptune-load rerun with the same graph run ID, which the state machine does not offer, or a human-approved lock reset.
- R5: 11 minutes of headroom. R6: the 50K Neptune input will exceed 1.5M. R7: vector reuse or duplication on rerun is unverified.
- The validation cap raise from 720 to 750 needs the human's sign-off (README:889-893).

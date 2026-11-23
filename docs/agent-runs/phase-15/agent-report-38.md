# Phase 15 agent report 38: infra-engineer, work order 17 (retrieval dates filled, 10K selected), interim before the final check

Archived by the orchestrator on 2026-11-23, verbatim from the agent's report. The BLOCKED-ON status is the work order's own sequencing: the final check.sh waits for dataset-engineer (work order 16).

STATUS: BLOCKED-ON (one gate left: the final `./scripts/check.sh`. You told me to run it only after you confirm that dataset-engineer has finished, and that confirmation had not arrived when I stopped. Everything else is done and passed.)
OWNER: infra-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-17-infra.md

## Summary
- **Dates filled:** both input files now say 2026-11-23 for crossref and openalex. That is the `snapshot_date` in all three retrieval records and in the uploaded prefixes. orcid is 2026-10-22 and dblp is 2026-10-03, as the work order expects.
- **Globs match the upload:** all 16 globs (8 per input) point to a prefix in `raw-zone-upload.yaml` and match real data files, never `meta/`.
- **10K selected for deploy 1:** the deployed config is a byte copy of the 10k input, and `pipeline_input = "10k"`.
- **Bounds:** none needed changing for 10K; one needs a decision before 50K (see item 3).
- **New durable check:** the date and glob checks are now a test, so they run on every check.

**Hashes.** Deployed config before: `666269ad87caaf5cbbda6709cc8c68ba377c481f80451eaae2ff2911760c61cf` (the samples input). After: `d6b42464b01cce917876d468de938a0151b9e5c6c13e932cc6446eda4816bb39`, the same as the 10k input. The 50k input is now `d29683fc083033446ef6f6eb9ba83cd270ae6bdfc955cd700340f9a5f20e5be0`. The file hashes I took (after my edits, before the final check.sh) are in the COMMANDS RUN list below. `datasets/dataset-manifest.yaml` was `4afc37d8...` at that moment, while dataset-engineer was still editing it.

## Item 3: bounds against the real ORCID size (nothing changed)
- **ORCID splits:** the ORCID input format sets its own 64 MiB split size, which overrides `hadoop_split_max_bytes`, and it never cuts a file. That gives at most 27 splits for 10K (1,753,021,665 B, 26.1 x 64 MiB) and 147 for 50K. The work order's "about 28" is consistent with this.
  - The other normalize inputs give 18 splits (10K) and 75 (50K) at 32 MiB, so normalize runs about 45 and 222 map tasks.
  - Each task holds one record at a time, at most 16 MiB.
- **EMR stage timeout (60 min per step):**
  - 10K holds. My estimate is 15-25 minutes; the samples run took about 6 minutes, mostly fixed per-job overhead.
  - **50K needs attention.** The estimate is 35-50 minutes, close to the limit. This is not measured, and the container count assumes EMR's default task configuration, which I did not re-read for emr-spark-8.1.0.
  - Use deploy 1's measured HadoopStage time to decide, before deploy 2, whether to raise `emr_stage_timeout_minutes` or `emr_max_capacity_instances`. Either is a reviewed, cost-approved change. A longer stage needs an equal cut elsewhere under the 720-minute cap, which the existing guards enforce.
- **EBS (64 GiB per node):** fine. Hadoop outputs go to S3, so only spill and shuffle data land on disk: about 2.3 GB in total for 10K and 12 GB for 50K, spread over the nodes.
- **Glob listing:** `*/*.xml` lists up to about 1,100 shard directories, twice per run (about 2,200 S3 LIST calls). That costs seconds to a minute; it is not a bound.

All of this is now written up in the infra README.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/scripts/tests/lib/config-upload.py (read-only check of the input files against `datasets/subsets/subset-v2/`: dates, uploaded prefixes, glob matches, and ORCID against the extract's layout and record count)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/infra/config/inputs/scholarchain-config-course-10k.yaml and -50k.yaml (the two dates, plus a comment citing where they come from; the two files still differ only in the input name)
- /home/daniel/Projects/ScholarChain/infra/config/scholarchain-config-course.yaml (byte copy of the 10k input)
- /home/daniel/Projects/ScholarChain/infra/terraform/environments/course.tfvars (`pipeline_input = "10k"`, comment)
- /home/daniel/Projects/ScholarChain/infra/terraform/config.tf and variables.tf (comments only; no guard logic changed)
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md (placeholder state replaced, upload table, current selection, scale section)
- /home/daniel/Projects/ScholarChain/infra/terraform/tests/course_inputs.tftest.hcl (expects 10k with the 2026-11-23 snapshots and the 10k checksum; the per-input maps are re-keyed so each run still tests what it says; the "declared but not deployed" run now uses 50k)
- /home/daniel/Projects/ScholarChain/infra/terraform/tests/course_inputs_filled.tftest.hcl and course_inputs_unfilled.tftest.hcl (expect 2026-11-23; comments)
- /home/daniel/Projects/ScholarChain/scripts/tests/test-terraform-course-inputs.sh: the refusal test now puts the placeholder back into a private copy (and checks that exactly two lines differ), and the filled test now runs on the committed files.
- /home/daniel/Projects/ScholarChain/scripts/tests/test-config-course-inputs.sh (new C5 check plus mutations u1-u4)
- /home/daniel/Projects/ScholarChain/scripts/README.md

COMMANDS RUN:
- `terraform fmt -recursive -check`
- `terraform init -backend=false` and `terraform validate`, with TF_DATA_DIR in the scratchpad
- `checkov -d infra/terraform --framework terraform --quiet --compact --skip-path infra/terraform/bootstrap`
- `bash -n` and `shellcheck -x -P SCRIPTDIR -S style` on the two changed test scripts
- These self-tests: test-config-course-inputs, test-terraform-course-inputs, test-script-docs, test-config-rag-runtime, test-smoke-test, test-experiment-lib, test-terraform-tags
- `python3 -I -B scripts/tests/lib/config-upload.py ...`
- `scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders`
- One aws-docs search about the EMR task configuration; I did not read the page.
- `sha256sum` of every changed file, taken after my edits and before the final check.sh:
  - deployed config and 10k input: `d6b42464b01cce917876d468de938a0151b9e5c6c13e932cc6446eda4816bb39`
  - 50k input: `d29683fc083033446ef6f6eb9ba83cd270ae6bdfc955cd700340f9a5f20e5be0`
  - course.tfvars: `730aca2697b7a95d4a289bbb8c4a04666dd47cc9bc05f2e684597f8a9c2276b2`
  - config.tf: `27c7070d0f66148b02faaba0533d7151aa3997bea82d39e297da9ea89b9c8ebc`
  - variables.tf: `6defa7c45c320731b2b296dcf19f4bdbbb94232bc40ef746f19b8463f882783e`
  - infra/terraform/README.md: `51160b129643db2325e2447fe3883d00725a69a493c6475e33212dbb3c4cc217`
  - course_inputs.tftest.hcl: `a89a1ee6d755477c7f3555f73fb6857fb60ac7940e3c3d2e6747b85f8da8ae85`
  - course_inputs_filled.tftest.hcl: `8b99fc855418f4cfd8809a2ed2050e066246fadde056119c1ec5d0602f90eea3`
  - course_inputs_unfilled.tftest.hcl: `f8c413ee2e231c7d8aa0adbd7fb4bed0f87024e7201ede239997c6cdf657fa8e`
  - scripts/README.md: `7c991cbfc32f2e9efaee06d1a87a9356f096806db25ccd77b78218f02be9e9b1`
  - test-config-course-inputs.sh: `1ba5922965fde002f80c4b8933e920838b16d7a77686a363c330f1f9e3d7b87d`
  - test-terraform-course-inputs.sh: `2e8d24762a69b1400c4afec744b5a30cb709570c8c43e49d470c42484c94f040`
  - config-upload.py: `ca01f6c7a86b1c483824d1237871c828e1792a1af113d2cc40ec0b0226b32002`
- The guard refused three commands; I did not retry any variant and used the Write or Edit tool instead:
  - a heredoc Python edit containing `${path.module}`;
  - a heredoc Python edit containing a `${R}` assignment;
  - a grep naming a gated script combined with another command.
- NOT run: `./scripts/check.sh` and sbt.

TEST RESULTS:
- test-config-course-inputs: 25 passed, 0 failed (C5: 18 rules, 16 globs; u1-u4 all reported). This read the manifest while dataset-engineer was still editing it.
- test-terraform-course-inputs: 25 passed, 0 failed.
  - course_inputs.tftest.hcl: 14 passed.
  - unfilled 10k and 50k: refused by exactly `config_dates`.
  - filled 10k and 50k: pass.
  - mutations t4a, t4b and t4c each make a test fail.
- test-script-docs: 97 passed. test-config-rag-runtime: 15 passed. test-smoke-test: 280 passed. test-experiment-lib: 146 passed. test-terraform-tags: 18 passed.

VALIDATION RESULTS:
- fmt: pass.
- validate: "Success! The configuration is valid."
- bash -n and shellcheck: no findings on the changed scripts.
- checkov: "Passed checks: 770, Failed checks: 0, Skipped checks: 23".
- check.sh (12 gates): NOT RUN, so `checkDeployConfig` has not yet loaded the 10k file through core's loader.

PLAN SUMMARY (local backend, empty state, review only; log at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/plan-wo17.log):
```
TARGET account 577638354140 Region us-east-1 environment course variant defaults commit 5c4c1dd52191b84f50849066529447d9498cc8e8 (dirty tree)
add=343 change=0 destroy=0 replace=0
stateful resource actions: 44 {"create":44}
stateful deletions or replacements: 0
IAM resource changes: 34 {"create":34}
high-cost creations: 8 (query-api, evidence-api, explain-api, jobs-api, query-worker; ALB; NAT gateway; Neptune instance)
high-cost capacity increases: 1 (aws_appautoscaling_target.service["query-api"] max_capacity none -> 2)
PLAN CHECKSUM sha256:fb1f084f471d5ac2b3dcc7819f8e31a337fa9305694a1770a346b27b5b979671
PLAN DIRECTORY infra/terraform/.terraform/plans/course/20261123T210609Z-defaults
```
- Spot-checked in the plan: `config_input_binding` has `pipeline_input = "10k"` and `config_sha256 = d6b42464...`, and the config object key is `config/course/d6b42464.../scholarchain-config.yaml`.
- No IAM file changed; the 34 IAM creates are the existing roles planned against an empty state.
- What I expect from an S3-backend plan (not run):
  - the config S3 object is replaced because its key changes, so the old config object shows as destroyed;
  - the state machine definition is updated with the new config key;
  - the two `terraform_data` guards update in place;
  - deploy-engineer's new services image carries the 10k file.
- No stateful replacement is expected. These are expectations, not observed.

REQUIRED ENVIRONMENT VARIABLES (names only): SCHOLARCHAIN_AWS_READONLY_PROFILE (review plan); TF_VAR_budget_notification_email and TF_VAR_ingress_allowed_cidrs (deploy plans).

HUMAN APPROVAL POINTS:
1. Sign off the input switch to 10K for deploy 1, including the config checksum `d6b42464...`. A deploy is an S3-backend plan, its approval, and a new services image.
2. The data volume grows to about 2.25 GB of raw input per 10K run, against KB-scale samples. EMR time and S3 request costs grow accordingly; my estimate is cents for S3 requests.
3. Before deploy 2 (50K), decide on `emr_stage_timeout_minutes` (or `emr_max_capacity_instances`) using deploy 1's measured HadoopStage time. I did not change it.
4. The new C5 test reads `datasets/subsets/subset-v2/`, which is currently untracked. It needs to be committed with this phase, or `check.sh` fails on a clean checkout.

ASSUMPTIONS:
- `CombineFileInputFormat`'s `setMaxSplitSize` takes precedence over `mapreduce.input.fileinputformat.split.maxsize`. This is from Hadoop's source behaviour; I did not run it on the cluster.
- About 4 map containers per m5.xlarge (EMR default task configuration, not re-read for emr-spark-8.1.0).
- The stage-time numbers are estimates, not measurements.

RISKS:
- The 50K Hadoop step may hit the 60-minute bound.
- ER memory with real ORCID records is unmeasured. The normalizer carries work DOIs, so its output grows with record size; the ER memory preflight refuses before running out of memory.
- `config-upload.py` and `config-inputs.py` read dataset-engineer files (the manifest and the return set), so a later change there could fail C3 or C5.
- The core loader has not yet been run on the deployed 10k file; check.sh G5 will do that.

MANUAL ACTION REQUIRED: tell me (or rerun me) once dataset-engineer has finished, so I can run the final `./scripts/check.sh` and report the 12 gate lines and the check path. Then code review of this diff.

BLOCKED-ON OWNER: orchestrator (your go-ahead for the final check.sh, which depends on dataset-engineer finishing)
BLOCKED-ON EVIDENCE: the work order's constraint: "Run the FINAL ./scripts/check.sh only after the orchestrator messages you that dataset-engineer has finished". `datasets/dataset-manifest.yaml` and `datasets/scripts/tests/test_acquire.py` were still modified in the tree, and no message had arrived.

NEXT GATE: the final `./scripts/check.sh` after your signal; then code review of the infrastructure diff and human sign-off of the plan. No apply.

# Phase 17 agent report 02: documentation-engineer, part A (verbatim)

```text
STATUS: COMPLETE
OWNER: documentation-engineer
WORK ORDER: Phase 17 part A. Write README.md, docs/architecture.md, docs/data-lineage.md, docs/api-reference.md and docs/deliverables.md from verified repository state, replaying the local commands first. Part B files were not touched.

Summary: all five documents are written. Every local command named in the work order was replayed and passed (exact output below). I also replayed `./scripts/check.sh`, which passed all 12 gates. Cloud commands are not replayed: each is labelled "not replayed in Phase 17" with its last observed date and evidence path. No relative link is broken.

Three things the human should know:
- The query examples are only the recorded smoke-test request and the recorded e0 response bodies. The README's curl line is a template I wrote and did not run.
- The cleanup was not as clean as "destroyed" suggests: the scripted destroy stopped at 347 of 350 resources, on an S3 Vectors DeleteIndex AccessDenied. The human finished the last 3 by hand.
- The local bounded pipeline was not rerun (decision-01). Its default configuration was changed after its last run (2026-11-12), so the current form has never been run.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/docs/architecture.md: five diagrams (the agent factory, the sbt module graph, the data pipeline state machine, the runtime query path, the AWS topology), the deployment path, and a table of what was not implemented or was done differently.
- /home/daniel/Projects/ScholarChain/docs/data-lineage.md: provenance fields, ID formulas, the raw zone and dataset snapshots, a mapping of the spec's J01-J09 onto the five MapReduce jobs, then entity resolution, Spark outputs, store loads, evidence types and answer/audit, with a worked example traced from claim to dblp snapshot.
- /home/daniel/Projects/ScholarChain/docs/api-reference.md: services and ALB routing, auth and scopes, the error-v1 codes, limits, all 9 routes from Routes.scala, recorded examples, and differences from the spec.
- /home/daniel/Projects/ScholarChain/docs/deliverables.md: D01-D20, the Phase 17 documentation list, factory artifacts, per-phase evidence counts, README requirements, test inventory, incident/rollback/cleanup, and the final-gate items.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/README.md (it held only a title). Identity lines are the literal placeholders `<STUDENT NAME>` and `<UNIVERSITY EMAIL>`. The agent catalog is a pointer to docs/agents.md section 9, not a copy.

COMMANDS RUN (all on 2026-11-28 at the repository root):
1. `sbt check`: EXIT=0.
   - `checkBuildPolicy: OK (14 projects; ...)`
   - Passed lines: 402, 402, 526 (Ignored 2), 159, 445 (Ignored 3), 224, 125, 137, 15, 286; contractTests 5. Total 2726 passed, 0 failed, 5 ignored.
   - `[success] Total time: 702 s (0:11:42.0)` for the test step.
   - `[info] markTestRun: all check steps passed; touched .../.claude/.last-test-run` (16:14:31).
2. `sbt Test/compile`: `[success] Total time: 5 s`, EXIT=0.
3. `sbt fmt`: exit 0. `git status` showed no Scala change.
4. Terraform, run in infra/terraform:
   - `terraform fmt -check -recursive`: exit 0.
   - `TF_DATA_DIR=<scratch>/tfdata TF_PLUGIN_CACHE_DIR=infra/terraform/.terraform/plugin-cache terraform init -backend=false -input=false`: "Terraform has been successfully initialized!" (aws 6.72.0 from the cache and the lock file).
   - `terraform validate`: "Success! The configuration is valid.", exit 0.
   - The same init and validate on bootstrap/state-backend: valid.
   - The exact README form (`TF_DATA_DIR="$PWD/../../target/tf-validate"`): fmt exit 0, "Success! The configuration is valid.", no change under infra/.
   - No backend or state was accessed. The guard did not refuse anything.
5. `bash -n` on the 10 scripts in scripts/, the 13 libraries in scripts/lib/, and both infra/emr scripts: all OK.
6. `--help`, exit 0 each: `scripts/plan.sh`, `./scripts/check.sh`, `scripts/package.sh`, `scripts/smoke-test.sh`.
   - I did not run `--help` on the gated scripts (deploy, cleanup, rollback, run-bounded-pipeline, run-experiment, archive-evidence). The guard treats any use by this actor as execution. I read their headers with `sed -n` instead; `--help` prints exactly that header (`sc_usage`).
7. `.claude/hooks/validate-agent-files.sh`: `RESULT: PASS`.
8. `./scripts/check.sh` (not required by the work order): EXIT=0, `RESULT PASS all 12 gates passed`.
   - Gate times: G1 9s, G2 81s, G3 1s, G4 0s, G5 663s, G6 80s, G7 0s, G8 24s, G9 1068s, G10 0s, G11 9s, G12 1s.
   - Results in target/check/20261128T224624Z-7533bfbb9891 (the tree was dirty with the Phase 17 docs).
9. Link check (scratchpad python, relative links and anchors) over the 5 files: "checked 317 relative links, 0 problems". The part B paths now exist and resolve.
10. Not run, as instructed: run-bounded-pipeline.sh (any mode), deploy.sh, cleanup.sh, plan.sh against AWS, sbt packageJobs, sbt dockerLocal, and anything that calls AWS.

TEST RESULTS: sbt check 2726 passed, 0 failed, 5 ignored. check.sh 12/12 gates passed.

VALIDATION RESULTS:
- Link check: 317 relative links, 0 problems.
- Command replay: as listed above.
- Secret and personal-data check: grep found no account ID, API domain or personal name in my five files. Only environment variable names appear.

UNREPLAYED OR UNSUPPORTED CLAIMS:
- Each cloud command is labelled "not replayed in Phase 17" with its last observed run:
  - Deploy and smoke test: 2026-11-26, reports/deployments/20261126T075813Z-b4ac4421c8a4/.
  - Plan: checksum 2fd39e49..., approved in docs/agent-runs/phase-15/plan-approval-13.md.
  - Cloud pipeline: p15-10k-07, from its run-report and agent-report-109.
  - Cleanup execute: reports/deployments/cleanup/20261127T041036Z/ (347 of 350 destroyed, then the human's targeted destroy). After-inventory: 20261127T044752Z/.
- The local pipeline is "not performed in Phase 17". Last observed 2026-11-12 (phase-13 gate-summary); that manifest sits in the Git-ignored target/ and is not committed.
- Packaging is cited from p15-10k-07's jarProvenance and the b4ac442 image digest.
- Query examples come from the archived smoke-test.json, which stores only summaries, and from experiments/e0-fused-retrieval raw responses, explain and evidence, which were recorded against the same deployment.
- The checkov scan (810/0/30) is cited from phase-15 agent-report-102; not replayed.
- data-lineage leaves the sourceUri of COAUTHOR_EDGE, COMMUNITY_RECORD and IDENTITY_RESOLUTION evidence "not traced here".

ASSUMPTIONS:
- "Build-time" diagrams cover both the agent factory and the data pipeline and module build, matching the spec's "High-level architecture" use of the term.
- Bucket names, account ID and API host are shown as placeholders (`<raw>`, `<api-host>`), even though the archived evidence contains them.
- The spec's Phase 0 has no phase-00 directory; I recorded that as a fact, not a defect.

RISKS:
- The orchestrator's prompt.md says only one release record exists. In fact reports/releases/ has 27 per-deployment records (the last is 20261126T075813Z-b4ac4421c8a4.md). deliverables.md lists them, plus the Phase 17 release manifest as "pending (deploy-engineer, Phase 17)". This needs correcting in the orchestrator's evidence, not in my files.
- Facts the reviewers may want to check:
  - graph-api was never served in the cloud: desired count 0 in every deployment whose outputs list service counts.
  - ASYNC mode appears in no archived cloud request.
  - No model-backed ER adjudicator exists (ResolveCli accepts only `none|fake`).
  - No OpenAPI document, no OpenSearch, no CI workflow, no demo video.
  - The 50K input and experiments b, b0 and e were not run.
- docs/evaluation.md shows as modified in the tree. That edit is part B's, not mine.
- No constitutional correction was needed. Nothing is BLOCKED-ON factory-engineer.

MANUAL ACTION REQUIRED:
- The human fills in `<STUDENT NAME>` and `<UNIVERSITY EMAIL>` in README.md and discloses it in human-gate.md (decision-01).
- The demonstration video link has to be added by the human.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: evidence review and code review (code-reviewer), test-engineer's `sbt clean check`, the release manifest (deploy-engineer), then human ratification.
```

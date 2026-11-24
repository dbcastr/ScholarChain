# Phase 15 agent report 67: infra-engineer, 10K embed-enqueue export bound (work order 33)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Orchestrator verification:
  - 5 files modified, all under infra/terraform, +42 / -20;
  - `git diff -- infra/terraform/{environments/course.tfvars,variables.tf,README.md,tests} | sha256sum` = 00248d748221db16731485e45fa06c57567da631a9435a07e41c33d6eaa8015a.

STATUS: COMPLETE
OWNER: infra-engineer

## Change
- **environments/course.tfvars:** a course override `embedding_max_export_records_by_input = { samples = 0, "10k" = 1500000, "50k" = 2500000 }`, with its rationale and a memory-estimate comment. The module defaults in variables.tf are unchanged (10k = 0). Only the comments and the description changed.
- **Tests:**
  - course_inputs.tftest.hcl: course_values now asserts that cmd_enqueue ends with `'--max-export-records', '1500000'`. selection_off_is_the_earlier_command pins 10k = 0 so its "exactly the earlier command" assertion still holds.
  - course_inputs_filled.tftest.hcl: the assertion is now 1500000 for 10k and 2500000 for 50k.
- **README.md:** the bound is updated at about lines 119, 214 and 804-809. The review-17 minor at :117 is fixed: the "derived" sentence moved back to the ER headroom paragraph. This was documentation only.

## Scope
- The variable is read only at workflow.tf:467, which feeds :468, then cmd_enqueue (:469-476), then the EmbedEnqueue state (:496).
- Expected plan: 1 in-place change to aws_sfn_state_machine.pipeline (one argument added). No task-size, IAM or other state change.
- The rag run ID is unaffected: EmbeddingCommands.scala:232 uses the bound only as `exportBound`, and RagRun.manifest (:256-264) does not take it.

## Memory estimate (from agent-report-24's probe, unverified at 10K)
| Rows | Synthetic | Real rows |
|---|---|---|
| 1,065,082 | about 2.2 GB | about 2.9-3.3 GB |
| 1,500,000 | about 3.1 GB | about 4.1-4.7 GB |

The heap is 6 GiB (75% of 8192 MiB).

## Validation
- terraform fmt -check: PASS.
- terraform validate: PASS.
- test-terraform-course-inputs: 26/26, after fixing one failure on the first run.
- checkov: 809 passed, 0 failed.
- `./scripts/check.sh` on the final tree: **RESULT PASS all 12 gates passed**. Results dir target/check/20261124T151256Z-9409ea9d422f; G5 sbt check 625 s, G9 810 s.

## Risks
- The 10K heap use is unmeasured, because p15-10k-03 exited before decoding. If memory runs out, the task exits (ExitOnOutOfMemoryError) instead of hanging.
- For 50K (out of scope), 2,500,000 real rows would need about 6.8-7.8 GB, which exceeds the 6 GiB heap. The claim "2,500,000 is the most an 8192 MiB task holds" looks optimistic. Re-check it against the 10K rerun's exportRecordsDeclared and its observed heap.

NEXT GATE: code review, then the human commits, then plan.sh from a clean tree, then plan approval, deploy 6 and p15-10k-04.

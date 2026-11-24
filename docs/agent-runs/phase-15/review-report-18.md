# Phase 15 review report 18: code-reviewer, work order 33 infra diff (APPROVE)

Archived by the orchestrator on 2026-11-24, condensed from the reviewer's report.
- Scope: the uncommitted infra/terraform diff, sha256 00248d748221db16731485e45fa06c57567da631a9435a07e41c33d6eaa8015a. The reviewer confirmed the hash.

VERDICT: APPROVE (no critical or major findings)

## Verified
- The override satisfies the variable's validation (exact key set, integers, 0 to 5000000; variables.tf:1048-1054).
- The value reaches only EmbedEnqueue (workflow.tf:467, then :468, then :469-476, then :496).
- No task-size, IAM or other-state use. The plan scope is one in-place update of aws_sfn_state_machine.pipeline.definition (workflow.tf:878).
- The rag run ID is unaffected (EmbeddingCommands.scala:217-221 and :232; RagRun.manifest :255-263).
- The tests are not vacuous: course_inputs.tftest.hcl:74 and course_inputs_filled.tftest.hcl:77. The selection_off override is needed for its assertion at :140.
- The memory figures in the comments match agent-report-24's arithmetic. The heap is 6 GiB (Dockerfile:38).
- The README:117 sentence move reads correctly.

## Findings (minor, owner infra-engineer)
1. scripts/README.md:584 still says T1 asserts "no export limit for 10k". The test now asserts 1500000.
2. scripts/tests/test-terraform-course-inputs.sh:11 has the same stale header comment.

## Risks (pre-existing, not introduced)
- The claim "2,500,000 is the most an 8192 MiB task holds" (README.md:808-809, variables.tf:1033) conflicts with the per-row arithmetic: 2.5M real rows need about 6.8-7.8 GB against a 6 GiB heap.
- 5 × the 10K export is about 5.3M rows, above the 5M cap.
- Revisit both before any 50K run (rag-engineer and infra-engineer).

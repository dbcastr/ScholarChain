# Phase 08 repair 03: re-review outcome and deferred items

## Re-review

- review-report-02.md: code-reviewer verdict **APPROVE**. All six phase gates hold. Round-1 findings 1, 2, 3, 5, 7, 8, 9 and 10 are resolved; finding 6 is partially resolved (see A below); finding 4 awaits human action.
- Last observed `sbt -batch check`: exit 0 at 2026-11-03 00:28:24 (agent-report-09.md). The reviewer confirmed no source, test, resource or build file changed after `.claude/.last-test-run`.

## Human decision (recorded by the orchestrator)

- Open item: rag-engineer's BLOCKED-ON storage-engineer for an S3 object-delete capability, needed only by rag's opt-in AWS ingestion cleanup (agent-report-09.md).
- Options presented: (1) let rag/Test see storage's test classes and reuse storage's test-only cleanup; (2) add a delete port to storage main code; (3) defer.
- Human decision, verbatim: "lets defer this to a later phase, each agent is only allowed to view it's own specific directories".
- Effect: option 1 is ruled out by the human's directory-isolation principle. The decision is deferred to a later (cloud) phase. Until then rag's AwsIngestionSuite refuses to start (fail-closed: "refusing to start: no scoped S3 object deleter"), which the reviewer judged acceptable.

## Remaining minor findings (not routed in this phase unless the human asks)

- A (storage-engineer, with rag-engineer): out-of-order SQS delivery can revert run-scoped vector facets to an older run; text, model and floats are unaffected and no gate breaks. Suggested fix: monotonic refresh by run order.
- B (build-engineer): build.sbt rag comment (lines 496-497) still describes the AWS suites as writing to deployment buckets and indexes; documentation drift only.
- C (human): delete `modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala` and its directory (1-byte leftover; agents are blocked from deleting).

## Carried into later phases

- The bounded 10,000-vector AWS ingestion (both harnesses) is deferred to the cloud phases (12, 14, 15), with the prerequisites listed in agent-report-08.md and agent-report-09.md: Terraform queue and DLQ with matching maxReceiveCount and longer DLQ retention, five production and five `it-*` S3 Vectors indexes with storage's non-filterable keys, Bedrock model access, and the IAM lists in agent-report-02.md, -05.md, -08.md and -09.md.
- The S3 object-delete decision (above).
- Abstract embedding permission: dataset manifest open question DQ-05 (human decision).

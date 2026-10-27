# Phase 05 repair 02: code-review round 2 minor findings

Assembled by the orchestrator. Trigger: review-report-02.md, VERDICT APPROVE with two minor findings (A, B) and one scaladoc nit. The reviewer marked the fixes as optional before ratification. The orchestrator routed them anyway because finding A protects the larger gold-label queue.

| Finding | Owner | Outcome | Evidence |
|---|---|---|---|
| A (minor): the synthetic-set loader failed open on a subdirectory root or a non-canonical `synthetic:` flag | entity-resolution-engineer | Fixed. The flag line is strict. ReviewQueueCli refuses a root that lacks a sidecar for any candidate source. EvaluationCli requires `--samples` and recomputes and verifies the synthetic-ID set hash, the count, source coverage, and every item's flag. | agent-report-03.md. Baseline before the fix: 8 of 22 targeted tests failed. `--samples datasets/samples/openalex` is now refused (exit 2) by both CLIs. |
| B (minor): the cannot-link through a no-ORCID bridge was untested | entity-resolution-engineer | Test added (OrcidGuardSuite). A mutation that removes the loop fails exactly this test (1 of 114). The file was restored and confirmed identical with `diff`. | agent-report-03.md |
| Nit: stale scaladoc report version | entity-resolution-engineer | Fixed (doc only). | agent-report-03.md |

Matching semantics are unchanged and no version label changed. The regenerated queue is byte-identical to the committed file (run-ee540a6d…).

## Rerun evidence (entity-resolution-engineer, `sbt --client check`)

```
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 123, Failed 0, Errors 0, Passed 123
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 303 s (0:05:03.0)
```

EvaluationCli on the committed queue: NOT_GOLD, 0 labels, and the manifest hash check passes.

Next: a focused code-reviewer check of the repair-02 main-code changes (ReviewQueue.scala, EvaluationCli.scala).

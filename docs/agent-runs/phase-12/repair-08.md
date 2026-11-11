# Phase 12, repair 08: routing domain-engineer's BLOCKED-ON items (step 4a)

Source: `agent-report-09.md`. domain-engineer's core contract change is done, including load-time glob validation that matches hadoop's. Core tests pass, and a mutation check showed the new test catches a missing validation.

`sbt check` is red for two causes:
- **2 hadoop tests (new).** `RawLayoutSuite` and `RawLayoutPipelineSuite` deliberately feed invalid globs through the core loader to exercise hadoop's own checks. Core now refuses those globs first.
- **14 adversarial tests (known).** `AdversarialPipelineSuite`, already routed as step 4b.

Decision (orchestrator): keep the stricter core validation. It catches an old-style config at load time, and it is consistent with D2. The hadoop tests are adjusted to bypass the core loader where they mean to test hadoop's checks, a pattern the suite already uses.

## Routing (sequential)

| Order | Owner | Work |
|---|---|---|
| 4a-2 | hadoop-engineer | Two test-only edits, as specified in agent-report-09: `RawLayoutSuite.scala` lines 90-97 and `RawLayoutPipelineSuite.scala` line 124. In each, build a valid config, then inject the bad glob with `.copy(...)`. Optionally assert that core refuses the YAML form. Run `hadoop/test` until it is green. |
| 4b | test-engineer | `AdversarialPipelineSuite` to raw-layout-v1 (agent-report-08, BLOCKED-ON item 1), then `sbt check` green. |

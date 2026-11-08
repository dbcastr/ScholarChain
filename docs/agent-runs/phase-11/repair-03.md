# Phase 11 repair 03: B1, the Scala 2.13 Spark cross-module test project (build-engineer)

## Human decisions recorded before this step (orchestrator records the human architect's words)

- After the factory-engineer hook diff (`agent-report-01.md`), the human restarted the Claude Code session and said: "I don't think we should commit, can we continue repairs, i restarted claude code?" and then "Continue with fixes".
- So the hook diff (F3–F6) stays uncommitted and is live in this session. The phase is planned as a single Phase 11 commit at the end.
- An explicit ratification statement for the constitutional diff has not been given in words. The human should record ratify or reject in `human-gate.md`.
- Consequence passed to every later work order: `format-scala.sh` no longer starts an sbt server, so agents run `sbt fmt` before `sbt check`.

## Finding routed

- B1 (from `test-report.md` BLOCKED-ON EVIDENCE): there is no Scala 2.13 cross-module test project. Bridge and k-core known-graph cases (and adversarial cases for Spark's degree, component and path algorithms) cannot be tested from `tests/**`.

## Owner and change

- build-engineer, fresh context. Add the project `sparkAdversarialTests` at `tests/spark-adversarial`, following the spec in test-report.md.
- build-engineer decides, based on the memory budget, whether its tests run in `sbt check` or only compile there, and states the reason.
- Edits only in build-engineer territory. It may add a `.gitkeep` under `tests/spark-adversarial/src/test/scala/`, but must write no test content.

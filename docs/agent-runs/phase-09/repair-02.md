# Phase 09 repair 02: storage ports for the runtime workflow

## Finding routed

- Source: domain-engineer, agent-report-02.md, `STATUS: BLOCKED-ON storage-engineer, rag-engineer`.
- domain-engineer completed all four core items from repair-01: `RagRuntimeConfig`, `QueryAuditRecord` (`query-audit-v1`), the `AnswerProvenance` rule, and `NameKey` (`name-key-v1`). Core tests: 287/287 on Scala 3 and on 2.13.
- Observed `sbt -batch check` exit=1. All 82 failure entries come from one cause, `ConfigError(ragRuntime,required key is missing)`, in fixtures owned by storage (`StorageComponentsSuite`) and rag (18 suites through `RagFixtures.config`). markTestRun did not run.
- Also disclosed by domain-engineer: one read-only `ls` of the `.claude` test-marker files was blocked by guard-dangerous and was not retried.

## Owner and change

- storage-engineer, fresh context:
  - add the `ragRuntime` section to the storage test config fixture (agent-report-02.md, item 1);
  - implement the four storage items from agent-report-01.md: `ResearcherNameIndex` and `ResearcherNameCandidate` keyed by core `NameKey`, community-size and community reads, public `GraphReader.works`, and `QueryAuditRepository` over core `QueryAuditRecord`.

## Pending routing

- entity-resolution-engineer, only if storage reports that the ER outputs lack display names or affiliations.
- rag-engineer, fresh context:
  - add the rag fixture `ragRuntime` section (agent-report-02.md, item 2);
  - adopt `config.ragRuntime`, core `QueryAuditRecord` and its parts, and `NameKey.of`;
  - drop the "no-model" sentinel;
  - adapt to the storage ports.
- code-reviewer reviews the whole phase diff.

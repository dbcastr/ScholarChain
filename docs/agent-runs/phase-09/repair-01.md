# Phase 09 repair 01: core prerequisites for the runtime workflow

## Finding routed

- Source: rag-engineer, agent-report-01.md, `STATUS: BLOCKED-ON domain-engineer; storage-engineer` (build-engineer: none).
- rag-engineer's independent work is complete. The observed `sbt -batch check` passed with exit=0 (rag 162 passed, 3 ignored opt-in AWS suites). The benchmark has 39 questions.
- Core needs (domain-engineer):
  1. `ragRuntime` configuration section (16 bounded fields, cross-check `semanticTopKPerIndex <= retrieval.vectorLimit`).
  2. `QueryAuditRecord` (`query-audit-v1`) with validator.
  3. `AnswerProvenance`: allow empty `modelIds` only when the answer abstained and no model was called.
  4. Shared frozen `name-key-v1` formula. rag listed it as optional, but the orchestrator made it required: storage builds the name index and rag queries it, and storage cannot import rag, so the formula must live in `core`.
- Optional items not routed (orchestrator scoping decision): `RESEARCHER_METRICS` operation, `QueryPlan.comparisonWindows`, core `GraphPathId`. rag has working local behavior for each (named-metric questions plan as `RESEARCHER_RANKING` with names; temporal comparison reads all configured windows; `graph-path-id-v1` is rag-local).

## Owner and change

- domain-engineer, fresh context. Work order: the four items above, with contract tests; edit only `modules/core/**`. Fixtures owned by other modules that break are listed as `BLOCKED-ON`, not edited.

## Pending routing

- storage-engineer, fresh context, after core lands. Items from agent-report-01.md:
  - `ResearcherNameIndex` and `ResearcherNameCandidate`, using core `name-key-v1`;
  - community-size and community reads;
  - public `GraphReader.works`;
  - `QueryAuditRepository` over core `QueryAuditRecord`.
- entity-resolution-engineer, only if storage reports that the ER outputs lack display names or affiliations.
- rag-engineer, fresh context, to adopt the core and storage ports.
- code-reviewer reviews the whole phase diff.

## Disclosed for the human gate

- rag-engineer had one Bash command blocked by guard-dangerous: a hostile test string containing literal AWS CLI S3 deletion text was passed as shell text. The agent did not retry it. The test sources now build such strings from fragments at run time, and they are never executed. The agent asks the human to confirm this is acceptable.
- The orchestrator's first attempt to write prompt.md was blocked by guard-dangerous, because one shell command both read `docs/assignment/` and redirected output to a file. It was not retried; prompt.md was written with the Write tool from text already read. Nothing under `docs/assignment/` was modified.

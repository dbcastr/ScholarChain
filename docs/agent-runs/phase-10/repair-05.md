# Phase 10 repair 05: rag stage-progress hook

## Finding routed

- Source: service-engineer, agent-report-01.md, BLOCKED-ON EVIDENCE → rag-engineer, item 1. Add a `StageListener` progress hook on `CollaborationWorkflow.run`, so the Jobs API can report the stage currently running. Item 2, per-query plan overrides, is not routed (repair-01).
- Prerequisites in place:
  - storage ports (agent-report-05). `sbt check` passed with EXIT=0: 1853 tests passed, 0 failed, and the marker was touched.

## Owner and change

- rag-engineer, fresh context, `modules/rag/**` only.
- Add an overload or parameter that does not break existing callers.
- Call the listener synchronously at each stage mark, using stage names valid under core's `isStageName`.
- Swallow and count listener exceptions. They must never change the workflow result, the audit record, or the deadline handling.
- Add tests.

## Disclosed for the human gate

- storage-engineer had one shell heredoc blocked by guard-dangerous.sh, with the message "Secret access denied". This is a likely false positive on Scala source. The agent did not retry it and made the edit with the Edit tool instead. This is the third guard false positive this phase (see repair-01 and repair-03), all in factory-engineer-owned hooks; none has been routed.
- Infra notes for Phase 12, from agent-report-05 MANUAL ACTION REQUIRED:
  - the `byEvidence` GSI on EvidenceBundle;
  - the QueryJob and Idempotency tables, with TTL on `expiresAt`;
  - redrive from the job queue to its DLQ;
  - runtime role permissions.
- Neptune openCypher features that storage relies on but has not verified against AWS documentation:
  - `type(e) IN $list`;
  - `labels()` and `properties()` in RETURN;
  - ORDER BY on result aliases;
  - string ordering.

## Pending routing

The service-engineer rerun, then code-reviewer.

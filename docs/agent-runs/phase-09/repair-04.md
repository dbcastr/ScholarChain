# Phase 09 repair 04: code-review findings

## Findings routed

- Source: code-reviewer, review-report.md, `VERDICT: REQUEST_CHANGES` (7 major, 5 minor).
- Routing, sequential because only one sbt process may run at a time:
  1. **domain-engineer**: finding 10. Add an upper range to `operations.maxWorkflowRetries`. The orchestrator chose 0..3, matching rag's first-pass hard cap (agent-report-01). Update core-owned fixtures if needed, and list any non-core fixture affected.
  2. **storage-engineer**: finding 1, index side. Researchers excluded from the name index (NOT_ACCEPTED, DECISIONS_INCOMPLETE, CONFLICTING_DUPLICATE, OVERSIZE, EXISTING_CONFLICT) still leave a non-resolvable marker under each of their name keys, so a homonym lookup can never return only the fully accepted researcher. Test the mixed case.
  3. **rag-engineer**:
     - finding 1, resolver side: any marker makes the name AMBIGUOUS;
     - findings 2-9, 11 and 12;
     - adopt the core range and the storage marker contract;
     - get a fresh passing `sbt check`.
- Then code-reviewer re-reviews in a fresh context.

## Disclosed for the human gate

- code-reviewer reports that guard-dangerous blocked several read-only commands: tokens inside grep patterns were matched as commands (`xargs`, `\|`, `test(`, "ORDER", "hadoop", "apiCallAttemptTimeout"). It did not retry the blocked text, but got the same read-only information with simpler rg and git invocations, and itself flags that this may count as a "variant".
- The guard false positives seen this phase are rag `x.key`, domain `ls` of the `.claude` markers, the reviewer's grep patterns, and the orchestrator's read of `docs/assignment` combined with a redirect. Any guard change is a constitutional change (factory-engineer, human ratification). It is not routed in this phase.
- Reviewer opinions on the gate items (the human decides):
  - CommunityReader gap: acceptable to defer once findings 7 and 9 are fixed;
  - in-place edit of the uncommitted v1 prompt and schema: acceptable, with v1 frozen after ratification;
  - fragment-built hostile strings: acceptable.

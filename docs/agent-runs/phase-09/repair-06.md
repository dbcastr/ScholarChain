# Phase 09 repair 06: third-review findings F1-F3

## Findings routed

- Source: code-reviewer, review-report-03.md, `VERDICT: APPROVE`. N1-N5 are FIXED and the gate holds.
- Four minor findings remain: F1 (undisclosed), and F2, F3 and F4 (disclosed in agent-report-09).
- Human architect decision, asked by the orchestrator and answered in this session: "Fix F1–F3 now". F4 (single-word topics after "about" cause an abstention; fail-safe) is tracked as a follow-up for Phase 10 or later.

## Owner and change

- **rag-engineer**, fresh context:
  - F1: number words ("once", "thrice", thirty through ninety, hyphenated compounds), plus a structural backstop. When a claim's text names its count-bearing assertion's measure, the asserted value must appear as a COUNT.
  - F2: superlatives imply rank 1 and need RANK_POSITION rank=1.
  - F3: a single year in the text must match the window semantics of the windowed count assertion.
  - Tests and adversarial-set cases for the reviewer's inputs.
  - A fresh `sbt check`.
- Then code-reviewer re-reviews, scoped to F1-F3 and this diff.

## Tracked follow-ups (not in this phase)

- F4: allowlist topic words, or check them against the topic index (rag-engineer).
- CommunityReader: spark-engineer exports community and community-edge records, then storage-engineer adds the reader.
- Store re-check for edge, path and publication facts (storage-engineer and rag-engineer).
- Optional upper ranges or config keys for the contract limits (domain-engineer).
- Phase 10:
  - issue query IDs server-side per attempt;
  - map AUDIT_FAILED and ANSWER_WRITE_FAILED to "retry with a new query ID";
  - serve only through `servableAnswer`, with `recheck` set.
- After ratification, freeze answer-synthesis-v1, its schema, and the claim-verification-v1 and claim-text-v1 labels. Any later change bumps the version.
- guard-dangerous false positives. Any fix is a constitutional change: factory-engineer prepares it, and the human ratifies it.

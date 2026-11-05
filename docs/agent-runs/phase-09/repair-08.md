# Phase 09 repair 08: final-review follow-ups FU-1 and FU-2

## Findings routed

- Source: code-reviewer, review-report-05.md. Verdict APPROVE with no blocking findings, and two minor follow-ups that the owner did not disclose:
  - **FU-1**: a single researcher's value or rank can be credited to another researcher. This works when the claim adds a true pairwise assertion that makes the other researcher "covered" (Synthesis.scala:634-637 and :1076).
  - **FU-2**: a CROSS_COMMUNITY_COAUTHORS claim may name a same-community coauthor, because the community-view coverage includes sameCommunityCoauthorIds (Synthesis.scala:792-793).
- Human architect decision in this session, after the orchestrator explained both fixes: "Lets fix these now." The fix lands inside Phase 09, before ratification, so the uncommitted v1 prompt, schema and stage labels are still edited in place. This reopens the last-round limit recorded in repair-07.md, at the human's request.
- Approach for FU-1: the orchestrator's recommended structural option (Option A), because the human did not choose the lexical subject-matching option (Option B).
  - A claim carrying a single-researcher value or rank assertion may not also carry a pairwise assertion; such claims must be split.
  - That value's researcher must be named in the text.
- Approach for FU-2: CROSS_COMMUNITY_COAUTHORS (and NEIGHBOR_COMMUNITIES) coverage is limited to the view's researcher and its crossCommunityCoauthorIds.

## Owner and change

- **rag-engineer**, fresh context:
  - FU-1 and FU-2 with tests for the reviewer's inputs;
  - a new adversarial kind, misattributed-via-pair;
  - an honest benchmark kept honest;
  - prompt and schema text updated;
  - a fresh `sbt check`.
- Then **code-reviewer** runs a scoped re-review of FU-1, FU-2 and this diff.

## Tracked follow-ups

These carry over from repair-06.md and review-report-05.md, apart from FU-1 and FU-2.

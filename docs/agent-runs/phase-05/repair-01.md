# Phase 05 repair 01: code-review round 1 findings

Assembled by the orchestrator. Trigger: review-report.md, VERDICT REQUEST_CHANGES (3 major, 4 minor). All findings were owned by entity-resolution-engineer and routed to it in one repair round.

| Finding | Owner | Outcome | Evidence |
|---|---|---|---|
| 1 (major): ORCID seeding merged mentions despite CONFLICT/REJECTED pair outcomes | entity-resolution-engineer | Fixed. New `OrcidGroupGuard`. A contested ORCID group is not seeded and its pairs become cannot-links. New rule `SAME_RECORD_ORCID_EQUAL` returns CONFLICT. The resolver throws on a cluster that contains a cannot-linked pair. | agent-report-02.md; OrcidGuardSuite; observed failing before the fix |
| 2 (major): equal ORCID accepted without a name check | entity-resolution-engineer | Fixed, conservatively (orchestrator direction, pending the human severity ruling). New versioned rule `er-name-compat-v1`. Equal ORCID with incompatible names returns CONFLICT and is not seeded. | agent-report-02.md; MatchPolicySuite, OrcidGuardSuite, NameVariantsSuite |
| 3 (major): review queue failed open without `--samples` | entity-resolution-engineer | Fixed. `--samples` is required. The manifest records the samples root and the synthetic-ID set hash. The committed flags are cross-checked against the sidecars. The queue was regenerated: run ID and item hashes changed, content and flags did not. | agent-report-02.md; ReviewQueueSuite |
| 4 (minor): weak leakage scan | entity-resolution-engineer | Fixed. The scan now covers sample and queue names and identifiers, and includes a planted-leak test. Three sample family names in doc comments were replaced. | agent-report-02.md; LeakageSuite |
| 5 (minor): gold mode decided across kinds | entity-resolution-engineer | Fixed. Each kind has its own mode (GOLD, PARTIAL_GOLD, NOT_GOLD), and each slice carries a sufficiency value. | agent-report-02.md; EvaluationSuite |
| 6 (minor): duplicate JSON keys accepted | entity-resolution-engineer | Fixed. `StrictJson` returns `DUPLICATE_KEY`. | agent-report-02.md; AdjudicationSuite |
| 7 (minor): cache key used only the version label | entity-resolution-engineer | Fixed. The key includes the template and schema content hashes, and the hashes are pinned to the version. | agent-report-02.md; AdjudicationSuite |

Version bumps: `er-policy-v2`, `er-features-v2`, `er-name-compat-v1` (new), `er-adjudication-cache-v2`, `er-evaluation-report-v2`.

Baseline before the fixes: 14 of 53 targeted tests failed (the new behaviour tests).

## Rerun evidence (entity-resolution-engineer, `sbt --client check`, one sbt JVM)

```
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 113, Failed 0, Errors 0, Passed 113
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 310 s (0:05:10.0)
```

Bounded-sample outcome counts were unchanged (none: 69/7/9/1; fake: 73/7/5/1). Pair decisions were byte-identical apart from version labels. There were 0 contested ORCID groups.

Next: code-reviewer re-review (round 2).

# Phase 04 repair 02: adversarial test gate loop

Assembled by the orchestrator. It covers the repair loop that followed the test-engineer gate (test-report.md, test-report-02.md and test-report-03.md), and continues from repair-01.md.

| Round | Findings | Routed to | Outcome | Evidence |
|---|---|---|---|---|
| Test round 1 | 10 hadoop defects (high: one dblp key emitted as two works, so mention IDs collided; medium-high: a self-closing record swallowed the records after it; medium: wrongly typed JSON fields were silently treated as absent, and Cf/Mc characters were treated as separators; lower: surrogate initials and excerpts, CDATA and comments in the entity pre-pass, phantom records in comments or CDATA at split boundaries, full-width homonym suffixes). The LocalJobRunner suite was not yet wired into the build. | hadoop-engineer (round 3); build-engineer (round 2) | All 10 fixed, along with the round-2 silent-filter risk and a nondeterministic identifier-group representative. The pipeline suite was wired into `sbt check`. | test-report.md, agent-report-03.md, agent-report-build-02.md |
| Test round 2 | The 6 stale pipeline counts were verified by hand and updated. New defects: hadoop (scanner bound, typed DOI and ORCID values, retained rejects on wholly rejected records) and core (RejectRecord accepted unpaired surrogates). | hadoop-engineer (round 4); domain-engineer (round 2) | Fixed. core added the MALFORMED_UNICODE rule for every String in every record. hadoop added typed reads in all normalizers, the reject-folding-v1 policy, and an exact scanner bound. | test-report-02.md, agent-report-04.md, agent-report-domain-02.md |
| Test round 3 | A contradiction between two of test-engineer's own tests was resolved in favour of folding. New defect: a work kept its abstractTextRef to an abstract that had been rejected. | hadoop-engineer (round 5) | Fixed for abstract, venue, institution and topic references. Indexed paths were added to array-element rejects. | test-report-03.md, agent-report-05.md |

## Intermediate failures (recorded honestly)

- The orchestrator ran `sbt check` several times because the Stop hook required it, while other agents were editing in parallel. All of these failed at scalafmtCheck or at parsing (`val given` in CrossrefNormalizer.scala:163) on files that were mid-edit. They were recorded as attempts only.
- Two agent runs (hadoop rounds 2 and 4) stopped because of API usage limits. Each was resumed and finished.

## Final rerun evidence (hadoop-engineer round 5, final tree)

```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 95, Failed 0, Errors 0, Passed 95
[success] Total time: 636 s (0:10:36.0), completed Oct 22, 2026, 6:18:15 AM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 1 s, completed Oct 22, 2026, 6:18:15 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```

The samples counters are unchanged since round 2. Two local runs of the final code produced identical masked output (74 files).

## Open items carried to code review

- Producer and normalizer versions are still `*-normalize-v1`, although reject shapes, typed-field rejects and derived references changed (for the reviewer to rule on).
- Two reject paths without an element index are pinned by tests: dblp `ee` and ORCID `works.external-id` (RejectFoldingAdversarialSuite.scala:112 and :321).
- guard-dangerous.sh false positives that agents reported: shell heredocs containing Scala code, and an `ls` of the .claude marker files. These are for factory-engineer, if the human routes them.
- `sbt check` now takes about 10 minutes, mostly the adversarial LocalJobRunner suite.

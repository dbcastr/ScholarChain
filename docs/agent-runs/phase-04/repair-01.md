# Phase 04 repair 01: contract promotion and build follow-up

Assembled by the orchestrator. Trigger: hadoop-engineer round 1 (agent-report.md) returned `STATUS: BLOCKED-ON domain-engineer` (required) and build-engineer (optional).

| Item | Routed to | Outcome | Evidence |
|---|---|---|---|
| Promote MatchCandidate, ExactIdGroup, ResearcherProfileEvidence, CitationLink, WorkAbstract and RejectRecord into core; add a typed `hadoop` config section; add `WorkRecord.externalIds` | domain-engineer | Done. Wire format is identical to the drafts, apart from the deliberate move of WorkRecord to `work-v2` (`work-v1` is still readable). core tests went from 137 to 175 on both Scala versions. | agent-report-domain.md |
| Test-scope SLF4J binding; forked `hadoop/runMain` | build-engineer | Done. slf4j-simple 1.7.36 is Test scope only; new policy checks keep logging out of job jars. Its own `sbt check` failed only because domain-engineer was editing core at the same time (orchestrator scheduling, not a build defect). | agent-report-build.md |
| Switch hadoop to the core types, populate externalIds, output work-v2, check all outputs with the core validators | hadoop-engineer (round 2) | Done. It stopped once on an API usage limit, then resumed and finished. hadoop has 53 tests. | agent-report-02.md |

## Intermediate failures (recorded honestly)

- An orchestrator `sbt check` run during domain-engineer's edits failed at `core`/`core2_12` scalafmtCheck (2 files); it was run because the Stop hook required it.
- An orchestrator `sbt check` run during hadoop-engineer round 2 failed at `hadoop` scalafmtCheck (1 file); it was run because the Stop hook required it.

## Rerun evidence (hadoop-engineer round 2, final tree)

```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175
[info] Passed: Total 53, Failed 0, Errors 0, Passed 53
[success] Total time: 86 s (0:01:26.0), completed Oct 22, 2026, 12:31:54 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```

Determinism: two local `hadoop/runMain` runs produced 74 identical files; the checksum-list sha256 was `7d5af901...51ca05` for both.

## Open items carried to the gates

- The OpenAlex normalizer silently filters derived Venue/Institution/Topic/WorkAbstract records that fail validation, with no reject or counter (hadoop-engineer risk; for code review).
- guard-dangerous.sh blocks shell heredocs containing Scala code as "secret access". domain-engineer and hadoop-engineer both reported it, and both used the Edit tool instead without retrying. The fix belongs to factory-engineer, and the human decides whether to route it.

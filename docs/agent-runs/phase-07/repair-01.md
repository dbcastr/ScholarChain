# Phase 07 repair loop 01: routing storage-engineer's BLOCKED-ON dependencies

Assembled by the orchestrator. Source: `agent-report.md` (storage-engineer, first run, `STATUS: BLOCKED-ON` build-engineer, domain-engineer, spark-engineer).

## Environment action before routing

- storage-engineer's `sbt check` was killed for low memory (7 GB machine). An sbt server started 13:47 (PID 446550, ~2.2 GB RSS) was idle in the repository. The human architect chose "Shut it down"; the orchestrator ran `sbt --client shutdown` (clean exit).
- A second server (PID 655267, started 16:53 during the domain-engineer run) was shut down the same way. build-engineer later identified the cause: the `format-scala.sh` PostToolUse hook runs `sbt --client scalafmtOnly` on each `.scala` edit, which starts an sbt server. Subsequent work orders told agents to run `sbt --client shutdown` before `sbt check`.

## Routing, in order (sequential because of the memory limit)

| Step | Owner | Finding routed | Result | Evidence |
|---|---|---|---|---|
| 01a | domain-engineer | `core` configuration contracts: `dynamodb` section, Neptune reader/load-role/parallelism, S3 Vectors dimension/metric/batch/topK, `storageRuntime` section, reports/logs buckets; optional METRIC_RECORD reference-ID formula | core work done (211/211 on Scala 3 and 2.13); `sbt check` FAILED at `storage / Test / compileIncremental` because storage test fixtures construct the extended case classes positionally (the orchestrator's pre-routing grep checked only `.from` call sites and missed them). `STATUS: BLOCKED-ON storage-engineer`. | `agent-report-02.md` |
| 01b | storage-engineer | Fix the three positional call sites; route `reports/` and `logs/` zones to the new buckets | `STATUS: COMPLETE`; `sbt check` passed on the second run (first failed scalafmt after a shell edit bypassed the format hook). | `agent-report-03.md` |
| 02 | build-engineer | AWS SDK v2 on `storage` (s3, dynamodb, s3vectors, neptunedata, one sync HTTP client), runtime-classpath policy, services-jar verification, `AwsIntegration` tag excluded from `sbt check`, `storageIntegration` alias; optional sso/ssooidc and DynamoDBLocal | `STATUS: COMPLETE`; SDK 2.57.6, apache-client; DynamoDBLocal declined. `sbt check` run 1 FAILED (three Hadoop adversarial timing tests timed out under memory pressure from a hook-started sbt server); run 2 passed on the unchanged tree. | `agent-report-04.md` |
| 03 | spark-engineer | JSON Lines (gzip) load export with `load-exports/_manifest.json`; fix the cross-window COAUTHORED_WITH graph-edge ID collision (storage-engineer RISKS bullet 1) | `STATUS: COMPLETE`; Spark-only fix (window-scoped `coauthorEdgeId` added to the graph edge's source evidence); revert-and-restore demonstrated the new tests fail on the old formula; `sbt check` and `sbt packageJobs` passed. New follow-up for storage-engineer: `NeptuneLoadPlanner` GraphEdges mode must filter source evidence to work IDs. | `agent-report-05.md` |

## Items surfaced to the human, not routed

- Hook behaviour reported by agents (factory-engineer territory, requires human ratification): one file left at 1 byte after a Write (format hook suspected); `guard-dangerous.sh` false positives on a read of `.claude/settings.json` and on heredoc edits of test files ("Secret access denied"); `format-scala.sh` starting an sbt server that competes with `sbt check` for memory.
- Ratification decisions from build-engineer: the same-day SDK pin 2.57.6, and apache-client versus the SDK's current default apache5-client.
- domain-engineer: the METRIC_RECORD reference-ID tightening changed three frozen `evidence-v1` wire examples without a schema version bump; to be confirmed by code-reviewer.

## Next

storage-engineer rerun in a fresh context to write the SDK adapters, consume `load-exports/_manifest.json`, wire the new `core` configuration, and fix the GraphEdges-mode evidence filter; then code-reviewer.

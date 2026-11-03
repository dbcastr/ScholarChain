# Phase 07 repair loop 02: routing storage-engineer's second BLOCKED-ON and code-reviewer findings

Assembled by the orchestrator. Sources: `agent-report-06.md` (storage-engineer rerun, `STATUS: BLOCKED-ON` domain-engineer and build-engineer) and `review-report.md` (code-reviewer, `REQUEST_CHANGES`, 2 major and 9 minor findings plus risks). code-reviewer ran concurrently with the domain-engineer step (read-only, no JVM).

## Human decision

- Finding 9 (contract changes without a version bump). The human asked why two versions exist; the orchestrator explained that `evidence-v1` is the evidence wire-format schema version and `coauthor-graph-v1` is the graph policy version, an input to every graph-edge and coauthor-edge ID. **Human decision: "Lets bump the graph policy."** Graph policy moves to `coauthor-graph-v2`; `evidence-v1` stays unchanged (the METRIC_RECORD tightening is recorded as a pre-release correction; nothing has produced METRIC_RECORD evidence).

## Routing, in order (sequential because of the memory limit)

| Step | Owner | Findings routed | Result | Evidence |
|---|---|---|---|---|
| 02a | domain-engineer | storage-engineer BLOCKED-ON item 1: `storageRuntime.http` config contract (HTTP pool and SDK timeouts) | Core contract added, core tests pass on both Scala versions. `sbt check` FAILED only at `StorageComponentsSuite.initializationError` because the storage-owned YAML fixture lacked the new required section; no compile breaks (pre-change consumer scan done as instructed). `STATUS: BLOCKED-ON storage-engineer`. | `agent-report-07.md` |
| 02b | storage-engineer | Fixture and `HttpClientBounds` from config; review findings F1–F8, F11; reviewer RISKS 2 (permissive fakes), 3 (`supportingWork = None` bypass), 4 (`s3:ListBucket`) | `STATUS: COMPLETE`; all verified and fixed with feature tests; revert-and-restore shown for F1 (2 of 5 new tests fail on old logic) and F2 (4 of 4 fail on old key); storage 189 passed, 1 ignored; `sbt check` passed. IAM requirements corrected for Phase 12. | `agent-report-08.md` |
| 03b | spark-engineer | Finding 9b, human decision: graph policy `coauthor-graph-v2` | `STATUS: COMPLETE`; config and Spark tests moved to v2; no hardcoded label in Spark main code; new tests prove the label flows into every ID and every manifest (hardcoding demonstration fails the test); local end-to-end run reproducible, 373/373 unique graph-edge IDs, zero IDs shared with the v1 run; `sbt check` and `sbt packageJobs` passed. | `agent-report-09.md` |
| 04 | build-engineer | Finding 10 and storage-engineer BLOCKED-ON item 2: forward all eight `SCHOLARCHAIN_STORAGE_IT*` names | `STATUS: COMPLETE`; eight names forwarded; new `checkBuildPolicy` drift guard against `IntegrationProfile.scala` (negative run fails as expected); `storageIntegration` selects only the 4 tagged tests and skips them with variables unset; `sbt check` passed. | `agent-report-10.md` |

## Not routed in this loop

- Finding 9a (`evidence-v1` METRIC_RECORD tightening): accepted without a version bump per the human decision; to be recorded in `human-gate.md`.
- Synthetic fixtures still labelled `coauthor-graph-v1` (core example config, storage test config and fixtures, core frozen ID known answers): no test consumes real Spark output with that label; they remain valid ID-formula inputs. Runtime configurations written in the cloud phases must name `coauthor-graph-v2`.
- Hook behaviour reported repeatedly by agents (factory-engineer territory, needs human ratification): `format-scala.sh` starts an sbt server on each `.scala` edit (memory pressure on `sbt check`) and is suspected of truncating newly written `.scala` files to 1 byte or replacing the first byte; `guard-dangerous.sh` false positives on heredoc file edits, `env` listing, and a read of `.claude/settings.json`.
- Reviewer RISKS 5–7 (runtime can construct loader adapters, IAM is the real control; path-template expansion bounded only by time on dense graphs; unverified service limits): carried as remaining risks.

## Next

code-reviewer re-review of the full Phase 7 tree, then human ratification.

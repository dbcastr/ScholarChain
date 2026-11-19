# Phase 14 repair 01: storage-engineer (review-report-02 findings 1-3)

Routed by the orchestrator on 2026-11-15. Owner: storage-engineer. Findings: review-report-02.md, all minor, verdict APPROVE. They are repaired before C1, following the Phase 13 precedent (the human fixed minor findings before ratification). Rerun evidence: agent-report-04.md, when it is returned.

Work order sent:

```text
Use the storage-engineer agent for Phase 14 repair 01: fix the three minor findings of docs/agent-runs/phase-14/review-report-02.md in your record-run-manifest change. Read the full findings there.

1. RunManifestRecorder.scala:206-210 relabels every LOAD_EXPORT_READ_FAILED from checkAnchor (graph-analytics-manifest.json) as StorageError.Transient.
   - A 403 must keep ACCESS_DENIED (exit 5).
   - An anchor over 4 MiB must be a contract refusal (exit 4), not a retryable store failure.
   - Keep the original StorageError, for example by reading the anchor through source.read directly before checkAnchor's content checks, without weakening those checks.
   - Add tests that inject failures on the anchor GET (a 403, an oversize object, a missing object) and on the commit-marker GET. Each must assert its exit code and problem code, and show nothing written.
2. RunManifestRecorder.scala:106 and :162: the NOT_CANONICAL check must compare bytes (canonical.getBytes(UTF_8) against the S3 object bytes, by content), so the stored content hash is always the sha256 of the S3 object. Add a test with an invalid UTF-8 byte in a parameters value that must now be refused as NOT_CANONICAL.
3. RecordRunManifestCommand.scala:21-22: reword the doc comment to "no secret and no configuration value other than the run directory URI" (or equivalent and accurate).

For each new test, show it failing against the unfixed code (revert the fix in a scratch copy or temporarily), then passing.

Do not touch anything outside modules/storage. infra/** and scripts/** belong to infra-engineer, whose work order 03 diff is uncommitted and under review. Leave it alone.
Definition of done: sbt check passes from the repository root (paste the exact output), and the report contract (docs/agents.md section 10) is complete, with finding-by-finding repair evidence.
```

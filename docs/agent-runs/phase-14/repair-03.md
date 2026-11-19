# Phase 14 repair 03: storage-engineer (review-report-04 finding 1, test gap)

Routed by the orchestrator on 2026-11-15. Owner: storage-engineer. Finding: review-report-04.md, finding 1 (minor, verdict APPROVE). The anchor content check (`checkAnchorBytes`) is now a separate branch that no recorder test exercises with a present-but-invalid anchor. Rerun evidence: agent-report-06.md, when it is returned.

Work order sent:

```text
Use the storage-engineer agent for Phase 14 repair 03: close the test gap in docs/agent-runs/phase-14/review-report-04.md finding 1 (read it there). Tests only; no production change is expected.

Add to modules/storage/src/test/scala/scholarchain/storage/cli/RecordRunManifestSuite.scala recorder tests with a graph-analytics-manifest.json anchor that exists but is invalid, each asserting exit 4, the exact problemCodes, written=false and an empty RunLedger:
1. a stale or mismatched loadExport.manifestSha256 (LOAD_EXPORT_MANIFEST_HASH_MISMATCH);
2. an anchor that names another run (LOAD_EXPORT_RUN_MISMATCH, or whatever code checkAnchorBytes returns for it);
3. optionally, a wrong anchor schemaVersion, with its exact code.
Each fixture must keep the commit marker valid for the run, so the anchor check is what refuses.

Show the tests failing against a mutant where the Right(Some(anchorBytes)) branch in RunManifestRecorder.scala (around lines 241-243) skips SparkLoadExport.checkAnchorBytes. Do it in a scratch copy or temporarily; restore the file byte-identically and show cmp. Then show the tests passing.

Do not touch anything outside modules/storage. infra/** and scripts/** belong to infra-engineer and are under review.
Definition of done: sbt check passes from the repository root (paste the exact output), and the report contract (docs/agents.md section 10) is complete.
```

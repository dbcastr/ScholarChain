# Phase 15 agent report 66: storage-engineer, rerun safety after p15-10k-03 (work order 34, read-only)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report. No files changed, and no AWS calls were made. The orchestrator spot-checked StableIds.scala:628-645: the run-ID digest covers stage, codeVersion, configHash, snapshots, input runs, parameters and attempt.

STATUS: COMPLETE
OWNER: storage-engineer

## Verdict: SAFE TO RERUN AS IS
- **New run IDs.** A run ID is SHA-256 over stage, codeVersion (the Git SHA), configHash, snapshots, input run IDs, parameters and attempt (StableIds.scala:597-645; Runtime.scala:497-530). No jar hash, image tag, execution name or clock goes into it.
  - codeVersion is the approval record's git_sha, P (run-bounded-pipeline.sh:349-352, :521-522).
  - The C..P gate (:386-409) forces P′ to descend from the new deploy commit C′.
  - So the hadoop, ER, spark and rag IDs of p15-10k-04 will all differ from p15-10k-03's (run-fe9eea10…, run-31771c68…, run-e59f99ab…).
- **Jars.** `sbt clean packageJobs` at P′ gives different jar sha256 values, because ScholarChain-Git-Sha is in MANIFEST.MF (build.sbt:352-366; provenance.sh:57-63). Run IDs are unaffected.
- **Idempotent if the IDs ever repeated.** All DynamoDB writes are conditional puts with a contentHash comparison: equal content gives Unchanged, counted as skipped and not against `--max-rejects` (DynamoStore.scala:231-280). S3 reports are put-if-absent with a hash comparison (S3ObjectStore.scala:79-99).
  - Tests: RecordRunManifestSuite.scala:288-298; LoaderCliSuite.scala:372-410, :704-722 and :826-899.
  - The run-83b49299 hazard (agent-reports 59 and 60) came from rejects bytes written by older code. It does not apply to run-31771c68.
- **Isolation.** Every key includes the run ID (TableDesigns.scala:141-185, :283-305), so p15-10k-03 items are never read or overwritten.
  - Services bind only to the configured graph run (course.tfvars:95, run-ca9c3d30…).
  - No pipeline stage needs loader items from the same execution: EmbedEnqueue reads the Spark export only, and NeptuneLoad uses its own claims and lock.
- **Cost of the rerun's extra items.** About 144,539 immutable items (58,077 metric, 2,400 ranking, 40,672 candidates, 41,426 name entries, 1,963 markers, 1 manifest). That is well under USD 0.5 one-time plus cents per month (list-price estimate).

RISKS:
- The p15-10k-03 items stay as harmless orphans. Removing them would be data destruction, so it is a human decision.
- The script's lock gate re-checks the Neptune lock under neptune_load: true and fails closed if the lock is held.

BLOCKED-ON OWNER: none

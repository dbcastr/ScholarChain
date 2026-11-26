# Phase 15 agent report 131: experiment-engineer, e0-fused-retrieval ID and ground-truth export commands (work order 118 part A, prompt-only; no files changed)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

STATUS: COMPLETE
OWNER: experiment-engineer

- **Experiment:** ID `e0-fused-retrieval`, directory experiments/e0-fused-retrieval/, kind `query-set`. The name follows the `<spec letter><n>-<slug>` convention (b0). `e-retrieval-modes` stays blocked (G9).
- **Paths verified:**
  - p15-10k-07 run manifest `outputLocations.stages.spark` = s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-ae9b974a…/;
  - layout `<runDir>/load-exports/<dataset>/part-NNNNN.jsonl.gz` plus `load-exports/_manifest.json`, which holds per-file path, recordCount, bytes and sha256 over the compressed bytes (LoadExport.scala:96-97, 130-146, 333-338, 356).
- **Datasets:** researcher-metrics, coauthor-edges and semantic-summaries (chunkId to entityId and documentType). The agent found no institution field in any export; the orchestrator required institutions anyway (decision-20 item 6) and routed the question to part B.
- **KMS:** the graph bucket is SSE-KMS (data_lake.tf:52-57), so `aws s3 cp` needs kms:Decrypt through the broader role.
- **Commands:** docs/agent-runs/phase-15/e0-ground-truth-export-commands.md.
  - Size rule: 50 MiB or less is committed in-repo; above that, a scratch folder outside the repo plus a committed extract.
  - Generated outputs: SHA256SUMS, s3-head-objects.tsv, and provenance.json, which exits with MISMATCH against _manifest.json.
  - The inputs are committed before the manifest and the approval record.
- **Test:** steps 3a-3c were tested AWS-free on synthetic files: 7 objects matched, and an appended byte gave MISMATCH.
- **Cost:** under USD 0.05.

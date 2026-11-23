# Phase 15 work order 13: infra-engineer, configuration and Terraform for the 10K and 50K runs

Issued by the orchestrator on 2026-11-22. Decisions: decision-07, decision-08 (read all of it). Evidence: agent-reports 18, 19, 20, 21, 22, 23 and 24 (docs/agent-runs/phase-15/). Each item below cites its source; read the cited section before you change anything.

## Constraints

- Author only: infra/** and scripts/**.
- No S3-backend plan, no apply, no commits. Use the local-backend review plan as before.
- The download has not happened yet, so the OpenAlex and Crossref retrieval dates are unknown. Design the configuration so that the only later edit is filling in those dates, once the return set exists (datasets/subsets/subset-v2/). Make the placeholder fail closed: a configuration with an unfilled date must be refused by validation or by plan.sh, never deployed.
- The human limits parallel agents to 2 because WSL has about 11 GB of RAM. experiment-engineer runs alongside you. Run at most one sbt or check.sh process at a time.

## Configuration (infra/config)

1. **Two inputs, 10K and 50K.** They differ only in `hadoop.inputs.*` globs (agent-report-18 section 4). Choose and document how a deploy selects one: two configuration files plus a Terraform variable, or another reviewed mechanism. Each has its own configuration checksum. Take the globs and prefixes from datasets/dataset-manifest.yaml `storage.course_run_prefix` and `hadoop_globs_recommended`, never from `raw_prefix` (agent-report-23 RISKS).
2. **Both configurations:**
   - `hadoop.snapshots`: dblp "2026-10-03", orcid "2026-10-22"; crossref and openalex are the retrieval-date placeholders; the opencitations key is removed.
   - `hadoop.inputs.opencitations: []` (agent-report-18 section 3).
   - `storageRuntime.load.maxRecords: 1000000` (agent-report-21).
   - Keep `storageRuntime.http.maxConnections` at 8 or more.
   - `hadoop.partitions`: normalize 6, identifiers 3, blocking 6, candidates 6, teams 6 (decision-08).
   - Check `sparkAnalytics.shufflePartitions` and `graphPartitions` (8 today). Adjust them only with a stated reason, identical on both inputs.

## Terraform and step scripts

3. **Embedding timeouts, deploy 1** (decision-08):
   - `embed_work_max_duration_seconds` 900 → 3600;
   - `embed_enqueue_timeout_seconds` 3600 → 900.

   Verify and report the worst-case stage sum with Neptune (expected 719 against the 720 cap) and without. Confirm 900 s is enough for enqueue at about 9,250 units plus the 50K export read (agent-report-24 memory probe timings).
4. **Embedding selection** (agent-report-19 section 2), as new variables passed in `cmd_enqueue`:
   - `--selection-policy`: default "none", course value `embedding-selection-v1`;
   - `--selection-target`: course value 9250, validation 1..10000;
   - `--max-candidate-units`: 400000.
5. **Export limit** (agent-report-24): an optional `--max-export-records`, unset for 10K and 2500000 for 50K.
6. **Task memory**, flagged as scale changes for the human in the plan summary:
   - `pipeline_task_size["storage-loader"]` = { cpu 1024, memory 8192 } for the 10K Neptune run (agent-report-21);
   - `pipeline_task_size["embed-enqueue"]` = { cpu 1024, memory 8192 } for 50K (agent-report-24).

   Say whether one setting for both runs is simpler and costs little (about USD 0.02 per run each).
7. **ER heap** (agent-report-22): pass `-Xmx` to ResolveCli in infra/emr/steps/scholarchain-stage.sh through a variable (for example `er_jvm_max_heap`), 10g on m5.xlarge. Surface the stderr `er-memory-preflight-v1` verdict line in the stage record if it is cheap. Do not change the instance type, `emr_stage_timeout_minutes` or the EBS size now. Option (a) decides those after the 10K run, but make them easy to change for 50K.
8. **dblp splits** (agent-report-20): add `-D mapreduce.input.fileinputformat.split.maxsize=33554432` to the Hadoop stage step, or check `fs.s3a.block.size`, so that a 70-250 MB uncompressed dblp subset uses several mappers. State the effect on the JSONL inputs.
9. **Docs:** update infra/terraform/README.md and scripts/README.md for every change, and keep the cost section honest.

## Gate

- `terraform fmt -check` and `validate` pass. A tftest covers each new validation (the target bound, the placeholder refusal).
- checkov passes.
- A local-backend review plan summary is in your report.
- `./scripts/check.sh` passes in full, with its path and exact gate lines.

End with the common report contract (docs/agents.md section 10), including HUMAN APPROVAL POINTS for the scale changes.

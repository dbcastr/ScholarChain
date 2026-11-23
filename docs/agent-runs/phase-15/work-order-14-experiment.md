# Phase 15 work order 14: experiment-engineer, update the experiment manifests for the 10K and 50K inputs

Issued by the orchestrator on 2026-11-22. Decisions: decision-06, decision-07, decision-08 (read all of them). Evidence: agent-reports 18 to 24 (docs/agent-runs/phase-15/), especially 18 (counts and costs), 19 (selection), 20 (partitions), 21 (loaders), 22 (ER counters, option (a)) and 24 (export limit).

## Context

- The baseline is now the **10K run** (`neptune_load: true`, about 9,250 selected vectors, partitions 6/3/6/6/6).
- The burst is the **50K run** (`neptune_load: false`, same configuration except the input).
- Under option (a), the 50K run goes ahead only after the 10K run's ER and export counters project that it fits (agent-report-22 Q4 and the go/no-go rule; agent-report-24 `exportRecordsDeclared` × 5 ≤ 2.5M).
- OpenCitations is not ingested. ORCID comes from the 2026 data file.
- infra-engineer is changing the configuration and Terraform at the same time (work-order-13-infra.md). Do not edit infra/** or scripts/**. If you need a value they have not fixed yet, write it as an explicit dependency in the manifest notes.

## Work (experiments/** only; no runs, no AWS calls)

1. **A (a-pipeline-baseline):** the input is the 10K run. Update the notes, the dataset snapshots (dblp 2026-10-03, ORCID 2026-10-22, OpenAlex and Crossref by API retrieval date, no OpenCitations), the expected scale, and a cost bound from agent-report-18 section 1. Remove the stale fallback text where it no longer applies, and keep p14-sample-08 as a stated comparison if useful.
2. **B (b-pipeline-burst):** unblock it. The input is the 50K run, with identical configuration apart from the input. Add:
   - the option (a) go/no-go precondition, with the exact counters;
   - the A-against-B comparison (a 5x input step);
   - a note that a larger primary node, if the fallback is used, affects only the ER stage;
   - a cost bound.
3. **C (c-embedding-backlog):** about 9,250 units and a drain of about 2.5-3 h at 60 requests per minute. Note that there is no backlog autoscaling (G3 justified, not built), and give the series to read.
4. **D (d-query-load, d-query-scaling) and F:** the notes now point at the 10K-loaded services (Neptune plus about 9k vectors). The design, bounds and the Haiku quota of 10 stay unchanged. Fix any stale text about the corpus.
5. **b0:** unchanged. Confirm it is still valid.
6. **derive.py:** check whether the new counters and fields should appear in derived summaries. Add them with tests (test_derive.py) only where an experiment needs them:
   - `orcid.INPUT_SPLITS`;
   - `embeddingSelection.selected` and `.shortfall`;
   - loader `storeCalls`;
   - the ER preflight and resources lines;
   - `exportRecordsDeclared`.

   Bump the generator version if the output changes.
7. **experiments/README.md:** update it to match.

## Gate

- `python3 -I experiments/tools/test_derive.py` passes.
- Any manifest-validation step that exists passes.
- If `./scripts/check.sh` or `sbt check` is needed, run at most one such process, because infra-engineer runs alongside you on a machine with about 11 GB of RAM.
- No commits.

End with the common report contract (docs/agents.md section 10).

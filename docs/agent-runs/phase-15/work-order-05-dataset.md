# Phase 15 work order 05: dataset-engineer, scope a larger experiment dataset

Issued by the orchestrator on 2026-11-22. Decision: decision-06-larger-dataset.md.

## Goal

Produce a scoping report for moving the Phase 15 experiments from the bounded 256 KiB sample corpus to a larger input. The human approves the scope before any bulk download. Targets are the spec's recommended minimums (docs/assignment/scholarchain-spec.md:455-467):
- at least 100,000 DBLP works in the functional run;
- at least 1,000,000 coauthor graph edges in the scale experiment (subject to course budget);
- at least 10,000 text chunks embedded in S3 Vectors.

## Scope: read-only investigation plus metadata requests

- Allowed:
  - reading the repository, especially datasets/dataset-manifest.yaml (dblp-subset-v1, openalex-subset-v1, the crossref, opencitations and orcid entries), datasets/scripts/**, how the Phase 14 runs got their input into the S3 raw zone (reports/deployments/**, scripts/run-bounded-pipeline.sh, infra/terraform/README.md), the pipeline configuration (functionalRunMaxWorks, maxTeamSize, yearStart, yearEnd and any input-path values), and experiments/*/manifest.json;
  - HTTP HEAD requests or listing pages to confirm current source sizes and snapshot dates.
- Not allowed: bulk downloads, uploads, AWS calls, editing any file outside datasets/**, and commits. Write the report as your final message; the orchestrator archives it.
- Add nothing to datasets/** in this pass unless a small manifest correction is needed. If you make one, list it.

## Questions to answer

1. Input options. Give at least two tiers: (a) the functional tier, about 100,000 works; (b) a scale tier toward 1,000,000 edges, or the largest tier you consider responsible. For each tier give:
   - which sources and which subset rule;
   - download size and local disk needed;
   - download time under the documented rate limits (OpenAlex and Crossref DOI lookups especially);
   - the expected works, edges and embedding text units;
   - licenses and privacy notes.
2. How the input reaches the S3 raw zone. Give the exact route used before (a script or a human upload) and who runs it. Agents cannot write to S3.
3. Configuration and code changes. Give the exact files and values that change (for example functionalRunMaxWorks), and the owning agent for each, per docs/agents.md. Also say whether the configuration checksum that binds a pipeline run changes, which forces a reviewed deploy.
4. Downstream effects, as estimates marked UNVERIFIED:
   - EMR duration at the current managed scaling bounds (1 core m5.xlarge, scaling 1..3);
   - Neptune bulk-load size and time;
   - the embedding drain under the Titan quota of 60 requests per minute (L-26C560CE, not adjustable), given the embed_work_max_iterations limit;
   - S3 Vectors size;
   - DynamoDB writes.
   - Flag any limit the larger input would hit, such as a step timeout, task memory or iteration caps.
5. A cost estimate per tier for one pipeline run, plus the extra cost of the experiments that reuse it (A, C, and B as a burst run).
6. Your recommendation: one tier, with the reasons.

## Report

Use the common report contract (docs/agents.md section 10). Mark anything you could not verify as UNVERIFIED.

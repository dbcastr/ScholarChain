# Phase 15 decision 07: 10K and 50K DBLP inputs, with ORCID

Recorded by the orchestrator on 2026-11-22 from the human architect's instruction in the Phase 15 session.

- Human instruction (verbatim): "Ok lets go with the 10k and 50k data sets. The instructor already gave the approval. Also we need to include Orcid since that was part of the original plan."
- Earlier proposal, now superseded: agent-report-16, with tier A at about 100K works and tier B at about 300K, dblp only.
- What is decided:
  - Two integrated inputs of real DBLP works, about 10,000 and about 50,000, each enriched with OpenAlex, Crossref and ORCID.
  - Orchestrator mapping: 10K is the baseline (experiment A, with the run's Neptune load; C, D and F run against it). 50K is the burst input (experiment B, compared with A as a 5x size step).
- Instructor approval: the human states that the instructor approved a final scale below the spec's recommended minimums (docs/assignment/scholarchain-spec.md:459-467: 100,000 works, 1,000,000 edges, 10,000 embedded chunks). The written explanation of the limiting factors is still owed in the final write-up. The orchestrator's framing:
  - the Titan V2 quota of 60 requests per minute (not adjustable) limits the embedded chunk count;
  - budget, run time and the 720-minute pipeline cap limit the works per run;
  - the Haiku quota of 10 requests per minute limits query load, not dataset size.
- ORCID: the original plan included it, but ingestion left it out (`orcidSummaries: []`, the tar.gz limitation in agent-report-16). dataset-engineer scopes a bounded route by iD (work-order-06-dataset.md).
- Orchestrator defaults (reversible):
  - The embedding selection rule sits with rag-engineer at embed-enqueue (work-order-07-rag.md), not in Spark summary generation. Spark keeps writing every unit to S3, and the selection is recorded in the RAG run manifest.
  - The embedding target is about 10,000 units on the 50K run, so that the chunk minimum is met.
- Human addition (2026-11-22, verbatim): "Also remember we need about 10,000 S3 vectors or a little less if the results are meaningful. I believe the datasets we use is DBLP, Orcid, OpenAlex, and Crossref? We probably don't have to download the complete snapshot. We can make them DOI-driven subsets of OpenAlex, Crossref, and ORCID rather than downloading complete datasets". This was passed to both running agents:
  - The S3 Vectors target is an upper bound near 10,000, and may be a little lower if still meaningful. The actual count is recorded in the run manifest.
  - OpenAlex, Crossref and ORCID are DOI-driven subsets of the selected DBLP works; no complete snapshot is downloaded.
  - OpenCitations, which is still listed in the manifest and the course configuration, is assessed for removal from ingestion.
- Checked by the orchestrator: entity resolution makes no Bedrock call in the pipeline. `--adjudicator` takes only `none` or `fake` (modules/entity-resolution/src/main/scala/scholarchain/er/pipeline/ResolveCli.scala:172, :213), so the Haiku quota does not affect ER at either size.

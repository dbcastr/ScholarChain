# Phase 15 decision 08: ORCID bulk file, e-mail redaction, embedding timeouts in deploy 1

Recorded by the orchestrator on 2026-11-22 from the human architect's instruction in the Phase 15 session.

- Human instruction (verbatim): "For the decisions, For oricd route, lets download the bulk file. for emails in orcid records, lets just remove them with a versioned rule. For embedding timeouts lets go with the recommendation."
- Evidence: agent-report-17.md and agent-report-18.md.

## Decisions

1. **ORCID route: the ORCID Public Data File 2026.**
   - Summaries archive `ORCID_2026_10_summaries.tar.gz`, figshare article 34697766, DOI 10.23640/07243.34697766.v1, CC0.
   - 57,290,954,546 bytes, MD5 a55a16fe0b292bda03cc6016546c8984.
   - It is downloaded once. One streaming pass keeps only the iDs collected from the dblp, OpenAlex and Crossref records of the selected works. Only the extracted records are uploaded, never the archive.
   - This is an explicit exception, for ORCID only, to the human's earlier "no complete snapshot" clarification (decision-07). OpenAlex and Crossref stay DOI-driven API subsets.
   - `hadoop.snapshots.orcid` is "2026-10-22".
2. **E-mail redaction: approved.** A versioned rule, orcid-redact-v1, removes `email:email` elements before upload. It records the SHA-256 before and after, and the count of elements removed.
3. **Embedding timeouts: the orchestrator's recommendation.**
   - The rebalance goes into deploy 1, so that the 10K baseline run carries about 10,000 vectors.
   - `embed_work_max_duration_seconds` goes from 900 to about 3600.
   - `embed_enqueue_timeout_seconds` is trimmed from 3600 to 900, so that the worst-case stage sum with Neptune stays under the 720-minute cap (719). infra-engineer confirms that 900 s is enough for enqueue.

## Disk check, read-only by the orchestrator

- `df -h`: the WSL root filesystem shows 927G available. That is a dynamically growing virtual disk backed by C:, so the real limit is C:, which has 282G free (459G size).
- The ORCID file route needs a peak of about 62-64 GB (agent-report-17). Download location: this laptop's WSL filesystem is sufficient. The human asked about it and has not yet confirmed the location.

## Resolved later on 2026-11-22

- Human instruction (verbatim): "Lets drop OpenCitations. For Vector targets. have 9000-9500 meaningful vectors is fine. For the 50k run that's fine too. We want to measure scaling."
- **OpenCitations is dropped from ingestion.** The configuration gets `hadoop.inputs.opencitations: []` and loses the `hadoop.snapshots.opencitations` key (infra-engineer). The manifest says "not ingested in course runs" (dataset-engineer). entity-resolution-engineer confirms that er-policy-v2's thresholds stay valid without the citation features.
- **Vector target is 9,000-9,500 selected units on both the 10K and the 50K run.**
  - The orchestrator reads "that's fine too" as the same target on 50K, so the two runs differ only in input size, which is the scaling comparison.
  - Cost: about 3 h more of standing environment on the 50K run (about USD 0.85, agent-report-18).
  - The actual count is recorded in each RAG run manifest.

- Human refinement (verbatim): "For the Vector target I think that is fine. the goal should be up to 10k real vectors". So 10,000 is the upper bound, and only real (eligible, non-padded) units count. 9,000-9,500 is the intended operating value, leaving slack for Titan throttling. If fewer eligible units exist, the shortfall is recorded, not padded.

- Human instruction (verbatim): "Lets go with the 6/3/6/6/6 on both runs. I think my WSL crashes when there is too much RAM being used. Only run 2 subagents at a time in parallel."
  - **Hadoop partitions `hadoop.partitions` normalize 6, identifiers 3, blocking 6, candidates 6, teams 6, on both the 10K and the 50K configuration** (hadoop-engineer's advice in agent-report-20, applied to both runs). The runs then still differ only in input size. infra-engineer sets it.
  - **Process: at most 2 subagents run in parallel.** The previous session ended with storage-engineer, entity-resolution-engineer, dataset-engineer and rag-engineer (work orders 09-12) unfinished. Their partial edits are in the working tree, and they are resumed in pairs.

- Human instruction (verbatim): "I think we should go with option a for the 50k input."
  - **50K entity resolution: option (a).** Measure on the 10K run first: read the blocking and candidate counters listed in agent-report-22 Q4, and project the 50K candidates through the er-memory-preflight-v1 formula.
  - The 50K run goes ahead on m5.xlarge if the projection fits a heap of about 12 GiB. Otherwise the fallback is (b): a larger primary node for the 50K run only, plus a longer step timeout and more disk, as a separate plan and cost approval.
  - A streaming resolver (c) is not pursued now.
- Abstracts (DQ-11): dataset-engineer's default abstract-drop-v1 stays in place unless the human decides otherwise. Orchestrator recommendation: keep it.

- Human instruction (verbatim): "Scale change is good. We will see the timeout when we run the 10k. The input selection design is good." This covers the agent-report-26 approval points:
  - **Approved:** storage-loader and embed-enqueue go from 4096 to 8192 MiB (cpu 1024), set once for both runs. This is the source-level approval; the S3-backend plan approval still records the checksum and cost.
  - **Accepted:** the 900 s enqueue timeout is an estimate, to be checked against the 10K run's EmbedEnqueue duration before the 50K run.
  - **Approved:** the input-selection design: input files under infra/config/inputs/, a byte-identical deployed copy, `pipeline_input`, and fail-closed guards on the retrieval-date placeholder.

- Human instruction (verbatim), on the graph windows after the venue-list proposal (agent-report-35): "Lets just keep it as is."
  - The graph windows stay `["1936-2026", "2003-2014", "2015-2026"]`.
  - With the 2010-2026 selection window, the 2003-2014 graph window holds 2010-2014 data in practice: about 21% of each list. The write-up must state this.
  - The selection window stays 2010-2026.
  - The V50 and V10 venue lists in agent-report-35 are adopted. The human copied both files into `$W`, and the orchestrator verified them read-only: venues-v50.txt sha256 7bf0f734c802a19feefb69683a5b5ee4b901a10fe66d7d2b90b09f91b4c5be84 and venues-v10.txt sha256 3958324585dffa8cb26660781179089f635a0eee6418eeb4a2af77ea597420ea, identical to the proposal. DQ-10 is resolved.

## Still open

- The venue lists, after the count pass.
- Download location: this laptop's WSL filesystem is sufficient (282 GB free on C:).

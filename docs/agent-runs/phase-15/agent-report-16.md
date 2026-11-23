# Phase 15 agent report 16: dataset-engineer, work order 05 (scope a larger experiment dataset)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report (including the addendum on downloading from the human's other PC).

STATUS: COMPLETE (scoping only; no file was written)
OWNER: dataset-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-05-dataset.md (decision-06-larger-dataset.md), plus the orchestrator's addendum about bulk download on the human's other PC

## Summary

**What I recommend.** Tier A first: a dblp venue-family subset of about 100,000 works, enriched through the OpenAlex and Crossref APIs. It feeds the baseline run that experiments A and C reuse. Tier B (about 300,000 works, aiming at 1,000,000 or more edges) is a dblp-only extension of the same rule, for burst run B. Start Tier B only after Tier A has succeeded.

**Three things would make a Tier A run fail today, after the EMR money is already spent.** All three must be fixed before any download:
1. **The embedding unit count is too high.** Spark writes about 2 researcher-profile units per researcher (one per window), plus one per work, plus communities and topics. For 100k works that is roughly 350k to 550k units (UNVERIFIED estimate). `embed-enqueue` refuses the whole run when the count is above min(`--max-units` 20000, `embeddingQueue.maxEnqueuePerRun` 20000) (`modules/rag/.../EmbeddingCommands.scala:201-221`). It does not truncate. Even if the cap were raised, Titan at 60 requests per minute could not drain that many units: 450k units is about 125 hours.
2. **The loaders refuse inputs above 100,000 rows.** `storageRuntime.load.maxRecords` is 100000, and MetricsLoad, NameIndexLoad and the Neptune load planner each refuse a larger input instead of loading part of it. MetricsLoad writes one row per researcher per window, which is about 200k to 350k rows for Tier A.
3. **There is no `functionalRunMaxWorks` setting.** The manifest's "first N in file order" rule was never built (`docs/agent-runs/phase-04/agent-report.md:145`: "size the input instead"). The input files decide how many works go in.

## 1. Input tiers

Common facts, checked today with HEAD requests:
- **dblp pinned release dblp-2026-10-03:** 1,107,081,001 bytes compressed, ETag "41fcb729-65d1396c59225", Last-Modified 2026-10-05. This is unchanged from the manifest. License CC0 1.0 (verified 2026-10-21).
- **A newer dblp release exists:** dblp-2026-11-01, 1,116,142,729 bytes, Last-Modified 2026-11-03. I recommend staying on 2026-10-03, because the configuration, the DTD pin and the er-gold samples are all tied to it.
- **OpenAlex snapshot manifest:** unchanged (Last-Modified 2026-10-14), CC0.
- **Crossref:** bibliographic metadata is "facts, not subject to copyright".
- **Decompressed dblp size:** about 6.2 GB (UNVERIFIED). I measured a 5.58x ratio on the cached 6 MiB head (35,074,173 / 6,291,456 bytes). That head is mostly encyclopedia records, so the ratio may not hold for the whole file.
- **dblp record count:** about 12 million records in total, of which roughly 7.5 to 8 million are publications (UNVERIFIED). The dblp statistics page sits behind a bot challenge, and the release landing page gives no counts.

**Subset rule (proposed dblp-subset-v2).**
- Keep article and inproceedings records whose key starts with one of an approved list of `journals/<x>/` or `conf/<x>/` venue streams, with year in an approved window (for example 2010-2026).
- Copy each record byte for byte, with the original prolog and DOCTYPE, into one uncompressed XML file. Uncompressed matters: the Hadoop input format splits only uncompressed files, so a gzip file is read by a single mapper (`DblpRecordInputFormat.scala:118`).
- Exclude `journals/corr`. CoRR records are arXiv preprints with DataCite DOIs that duplicate published papers, so they would inflate the edge count.
- Do not use hash or random sampling: it removes edges roughly with the square of the sampling rate.
- Choose the venue list from a count-only pass (venue by year histogram) over the downloaded file. The human approves the list before the extract pass.

**Tier A (functional): dblp subset of about 100k works, plus OpenAlex and Crossref by DOI.** Expected counts, all UNVERIFIED:
- 100k works, chosen by the count pass;
- 100k to 180k researchers;
- 0.3 to 0.8 million unique coauthor pairs, and about 1.6 to 2 times that many per-window edge rows (an edge appears in 1936-2026 and in one sub-window);
- 350k to 550k text units generated, of which 12,000 would be embedded once a selection rule exists (see section 3).

Tier A sources and transfer:

| Source | Transfer | Time |
|---|---|---|
| dblp | 1.1 GB | minutes |
| Crossref, about 90k DOIs | about 0.9 GB (about 10 KB per work, from the samples) | Polite pool (10 requests/s, 3 concurrent; needs SCHOLARCHAIN_CONTACT_EMAIL): ideal 2.5 h, realistic 3-8 h. Public pool (5/s, 1 concurrent): about 8-12 h. The current script's sequential `--delay 1` would take 25-35 h |
| OpenAlex works, about 90k DOIs | about 1 GB (about 9.4 KB per work) | Single-DOI lookups are free ($0) at 10 requests/s without a key: ideal 2.5 h, about 5-7 h with the script's 0.2 s sleep. A batched filter (100 DOIs per request, $0.0001 each) is about 900 requests, roughly $0.09. That is close to the keyless daily budget, which I estimate at about $0.10/day (the page does not state it). A free key gives $1/day and 30 requests/s |
| OpenAlex referenced authors, institutions, sources, topics | about 0.5-1 GB | a few hours of single lookups, or under 1 h batched with a free key |

Rate limits were checked today: help.openalex.org (updated 2026-11-17) and the Crossref access page. Crossref and OpenAlex can run in parallel overnight.

**Tier B (scale): the same rule widened to about 300k works, dblp only, reusing Tier A's enrichment files.** Expected counts, all UNVERIFIED:
- 250k to 450k researchers;
- 1.0 to 2.0 million unique pairs;
- about 1 to 1.5 million units generated, 12,000 embedded.

Extra transfer is none: the same dblp file and one more filter pass. If the human wants full enrichment for Tier B as well, multiply the Tier A API times by about 3 (Crossref 8-25 h). OpenAlex then needs a free key to stay practical.

**Tier C (full dblp): rejected.** About 7.5 to 8 million works and tens of millions of edges (UNVERIFIED). That breaks every loader, embedding, Neptune t4g.medium and timeout bound, and the USD 25/month budget.

**Licenses and privacy.**
- dblp, OpenAlex and ORCID are CC0. Crossref metadata is facts; its abstracts keep publisher copyright and must stay excluded.
- Author names, ORCID iDs and affiliations are personal data. Use them only for bibliographic analysis, and never store the polite-pool e-mail address in outputs.
- API pulls are live data, not the 2026-10-14 snapshot. They must land under `snapshot_date=<retrieval date>` for both OpenAlex and Crossref. Do not mix them with the snapshot-format OpenAlex entity files, because `hadoop.snapshots.openalex` holds a single date.
- ORCID stays out of ingestion (`orcidSummaries: []`, the known tar.gz limitation).

## 2. Route into the S3 raw zone

- **What happened before:** the human uploaded the committed samples by hand with the deployment principal (SSE-KMS by bucket default), following infra/terraform/README.md "Raw-zone inputs" (lines 71-95) and docs/agent-runs/phase-14/gate-summary.md:80.
- **What runs the pipeline:** deploy-engineer runs `scripts/run-bounded-pipeline.sh`. It uploads only the job jars, never raw data.
- **New layout:** keep the raw-layout-v1 pattern `<dataset_id>/snapshot_date=<d>/<subdir>/`:
  - `dblp/snapshot_date=2026-10-03/subset-v2/dblp-subset-v2-<tier>.xml`, next to the existing DTD;
  - `crossref/snapshot_date=<retrieval date>/works/*.jsonl[.gz]`;
  - `openalex/snapshot_date=<retrieval date>/{works,authors,institutions,sources,topics}/*.jsonl[.gz]`.
- **Who uploads:** the human, from the big PC, with the deployment principal. No repository script uploads raw data. If a scripted upload is wanted, it belongs to infra-engineer under `scripts/`.

## 3. Configuration and code changes, with owners

**infra-engineer: `infra/config/scholarchain-config-course.yaml`.** Its sha256 binds the run, so any change here needs a new Terraform plan (S3 object and state machine), a new services image (the configuration is baked in), and a reviewed deploy. Values that change:
- `hadoop.inputs.*` globs: point to the new subdirectories and drop the `samples/` globs. `opencitations` can be `[]` (empty lists are accepted for `orcidSummaries`; UNVERIFIED for the other keys).
- `hadoop.snapshots.crossref` and `hadoop.snapshots.openalex`: set to the API retrieval dates.
- `storageRuntime.load.maxRecords`: 100000 -> at least 1,000,000 for Tier A, at least 3,000,000 for Tier B (Neptune planner rows). Core sets no upper bound. Whether the loaders hold rows in memory within 4 GB is UNVERIFIED (storage-engineer).
- `hadoop.partitions.*` (now 4/2/4/2/4) and `sparkAnalytics.shufflePartitions`/`graphPartitions` (now 8): raise them for Tier B so that managed scaling has work to react to. Values on advice from hadoop-engineer and spark-engineer.
- `graph.windows`: optionally re-cut to fit the subset's year window. Current value: 1936-2026, 2003-2014, 2015-2026.

**infra-engineer: `infra/terraform/environments/course.tfvars` (or the variable defaults).**
- `embed_work_max_duration_seconds` 900 -> 3600. Three sessions of 3600 s at 60 requests/min is about 10,800 units, just over 10,000 with roughly 8% slack.
- The time limits do not fit together:
  - That change adds 135 minutes to the worst-case stage sum: 576 -> 711 minutes without Neptune, 629 -> 764 with Neptune.
  - `pipeline_timeout_minutes` is capped at 720.
  - So a Neptune-load run with 10k embeddings does not fit unless other bounds are trimmed (for example `embed_enqueue_timeout_seconds` 3600).
  - `loader_task_timeout_seconds` 1800 may also be too short for about 300k conditional writes (UNVERIFIED throughput).
  - infra-engineer has to choose the trade-off.
- `emr_stage_timeout_minutes` 60: probably enough for Tier A, at risk for Tier B's Spark stage (UNVERIFIED).
- `embedding_max_units` 20000 can stay.

**rag-engineer (`modules/rag`) or spark-engineer (`modules/spark` Summaries.scala): mandatory.** Add a deterministic, versioned selection rule that keeps the embedded units at about 12,000, either at embed-enqueue (type quotas and ranking, recorded in the RAG run manifest) or by narrowing summary generation. The decision is the orchestrator's. Without it, EmbedEnqueue fails the run. This needs a new image and deploy.

**dataset-engineer (me, `datasets/**`), in a follow-up implementation pass:**
- a new `datasets/scripts/subset-dblp.sh` with `--count` and `--extract` modes (streaming, verbatim records, provenance);
- a bulk lookup mode for `fetch-crossref.sh` and `fetch-openalex.sh`. Today `--max` has a hard limit of 200. The new mode needs an explicit confirm flag, resume from the cache, polite-pool concurrency of at most 3, and an optional OpenAlex batch filter when a key is present;
- batch JSONL output with SHA-256 and a retrieval log;
- manifest updates and tests;
- correcting the manifest's unimplemented "first functionalRunMaxWorks" wording.

**Others:**
- hadoop-engineer: optional. No code change is needed if the input is sized; confirm the uncompressed split behaviour at 70-250 MB.
- entity-resolution-engineer: the ER stage runs as a single JVM on the primary node (stage record `jvm`). Its memory and time for 0.5 to 2 million candidates are UNVERIFIED.
- storage-engineer: confirm loader memory and throughput at 1 to 3 million rows.
- experiment-engineer: update the A, B and C manifests (cost bounds, input notes).
- deploy-engineer: the runs.
- domain-engineer: nothing expected.

## 4. Downstream effects (all UNVERIFIED estimates)

**EMR** (1 core m5.xlarge, managed scaling 1-3; p14-sample-08 took 16.6 minutes, mostly fixed overhead):
- Tier A: cluster lifetime about 60-120 minutes.
- Tier B: about 90-180 minutes, with a risk of hitting the 60-minute step timeout on Spark.
- With 4-8 partitions, scale-out may never trigger.
- `sparkAnalytics.maxDriverRows` 2000 refuses any larger driver-side materialization. The design keeps graph-scale results distributed, but this is untested at this scale.
- A burst run gives no guarantee of a capacity change.

**Neptune** (db.t4g.medium):
- Tier A: about 0.3 million vertices and 1.5 to 2 million edges plus authorships, roughly 200-400 MB of CSV. Load time on the order of 10-30 minutes, against `neptune_load_max_wait_seconds` 1800.
- One graph run per cluster. Tier A should be the run with `neptune_load: true`, if the lock is still free (UNVERIFIED). Tier B should use `false`.

**Embedding:**
- Quota is 60 requests per minute (L-26C560CE) and 300k tokens per minute. About 12,000 units at about 125 tokens each is about 1.5 million tokens, so the token quota does not bind.
- The drain takes about 200 minutes over 3 sessions of 3600 s. Today's bounds (3 x 900 s) give at most about 2,700 units.
- This backlog is also a real one for experiment C.

**S3 Vectors:** 12k vectors at 1024 float32 dimensions is about 50-75 MB including metadata.

**DynamoDB:**
- Tier A: about 0.5-0.8 million writes (metric rows per researcher and window, about 800 ranking items, about 2 name-index items per researcher).
- Tier B: about 1.5-2.5 million writes.

**Limits Tier A would hit as configured today:** enqueue cap, loader `maxRecords`, embed session duration and iterations, the pipeline timeout cap of 720 minutes with Neptune, possibly the loader timeout, and possibly the ER JVM memory.

## 5. Cost per run (UNVERIFIED list prices; raw downloads are free)

**Tier A run with Neptune load:**

| Item | Estimate |
|---|---|
| EMR | $0.50-1.50 |
| Fargate | about $0.30 |
| Titan | about $0.03 |
| DynamoDB | about $0.35-0.50 (at $0.625 per million writes, UNVERIFIED) |
| S3 Vectors | under $0.05 |
| Neptune load I/O and storage | about $0.20-2 |
| Standing environment for the 6-8 h execution (about $6.65/day) | about $1.70-2.20 |
| **Total** | **about $3-6** |

Raw S3 storage is under $0.10/month.

**Experiments that reuse the run:** A and C add only collection, at most $0.25 and $0.10.

**B as a Tier B burst run (`neptune_load: false`):**

| Item | Estimate |
|---|---|
| EMR at up to $0.99/h | $1.50-3.00 |
| Fargate | $0.30-0.50 |
| DynamoDB | $1.00-1.60 |
| Titan | $0.03 |
| Standing environment | about $2 |
| Collection | $0.25 |
| **Total** | **about $5-8** |

B on Tier A data with more partitions would cost about $3-5.

**Budget:** the standing environment ($6.65/day) is the main cost against the USD 25/month bound, not the data.

## 6. Recommendation

Tier A for the functional baseline (experiments A and C), then Tier B as a dblp-only extension for B.
- Tier A meets the 100k-works and 10k-chunks minimums at modest cost, with full enrichment.
- Tier B reaches 1M or more edges without days of extra API time.

Order of work:
1. Human approves the scope.
2. The code and configuration changes from section 3 land and are reviewed and deployed. One deploy can cover Neptune, the new input and the G6 baseline/burst profile.
3. The PC downloads dblp and runs the count pass.
4. Human approves the venue list.
5. Extract and enrich.
6. Human uploads.
7. Pipeline runs.

## Addendum: running the bulk download on the other PC

**(1) Peak local disk.** Download, decompression and filtering are listed separately.

| Tier | Download | Decompression | Filtering and enrichment | Peak | Free space to have |
|---|---|---|---|---|---|
| A | dblp 1.11 GB | 0 when streamed (`gzip -dc` into the filter); 6.2 GB if decompressed to disk first | dblp subset 0.05-0.1 GB; Crossref per-DOI cache 0.9 GB plus batch JSONL 0.9 GB (plus about 0.15 GB gz); OpenAlex works 1.0 plus 1.0 GB; authors and other entities about 1-1.5 GB | about 6-7 GB (about 13 GB if decompressed first) | 20 GB |
| B (dblp only) | none extra | 0 when streamed | subset 0.15-0.25 GB | Tier A plus 0.25 GB | 20 GB |
| B with full enrichment | | | | about 17-20 GB | 40 GB |
| C | | 6.2 GB | | 7.3 GB local | not recommended |

**(2) Tools.**
- bash 4 or newer (`mapfile` is used). curl, recommended 8.4.0 or newer (byte cap on bodies of unknown length; older versions still work through `head -c`).
- gzip, sha256sum, md5sum, stat, awk, sed, tr, head (GNU coreutils; a BSD `stat` fallback exists).
- python3, 3.9 or newer advised (the exact minimum is UNVERIFIED; the scripts use only the standard library).
- AWS CLI v2, only for the human's upload with the deployment principal, and for anonymous `fetch-openalex.sh --full`, which is not needed here. aria2c only for the Crossref torrent, which is not recommended. No JDK or sbt.
- The scripts need a checkout of the repository: they source `common.sh` and `lib/sc_datasets.py` by relative path. Use a clean tree at the commit that contains the approved new subset and bulk scripts (they do not exist yet), and record that SHA.
- Set `SCHOLARCHAIN_DATASET_CACHE` to the big disk. It must be outside the repository; the scripts refuse otherwise.
- Optional: `SCHOLARCHAIN_CONTACT_EMAIL` (polite pool) and `SCHOLARCHAIN_OPENALEX_API_KEY`.

**(3) Streaming straight into S3.**
- It is technically possible: `curl … | tee >(md5sum) | gzip -dc | filter | tee >(sha256sum) | aws s3 cp - s3://…`. `aws s3 cp` accepts stdin; above 50 GB it needs `--expected-size` (UNVERIFIED for the installed version).
- It does not have to break provenance, provided the checksums are computed in the stream and recorded. But it weakens it in four ways:
  - the published MD5 is verified only after the object is already in S3, so a bad object needs a human deletion (data destruction);
  - there is no resume;
  - a multipart ETag is not an MD5, so the locally computed SHA-256 is the only content hash;
  - the fetch scripts are deliberately download-only, so the streaming command would be hand-built, or a new script under `scripts/` (infra-engineer).
- At Tier A and B sizes (7-20 GB) it is not needed. Download, verify, then upload. An S3-to-S3 copy from the OpenAlex bucket is irrelevant for the API route.

**(4) Files that must come back into the repository.** The data itself never comes back. I would validate and format these in a follow-up pass. None may contain absolute local paths, hostnames, usernames, e-mail addresses or profile names.
- `datasets/dataset-manifest.yaml`:
  - dblp: `retrieval_date`, `size.observed`, `integrity.sha256` of the .gz, the dblp-subset-v2 entry (rule, venue list, years, record count, bytes, sha256), and the added storage objects;
  - crossref and openalex: `snapshot_date` = retrieval date, plus batch sha256 values and counts;
  - open questions DQ-01 and DQ-07 resolved.
- A new directory such as `datasets/subsets/dblp-subset-v2-<tier>/`, holding:
  - `provenance.yaml`: source URL, MD5 and SHA-256, script commit SHA with "tree clean", parameters, tool versions, UTC start and end;
  - the count-pass histogram TSV;
  - `SHA256SUMS` of every uploaded object, keyed by relative S3 key, with byte sizes;
  - the sha256 of the DOI request list, and the gzipped list itself (about 1 MB; needs a new size cap in the manifest);
  - per-source retrieval logs: requested, 200, 404 and retry counts;
  - `raw-zone-upload.yaml`: keys with the bucket as `${SCHOLARCHAIN_RAW_BUCKET}`, sizes, sha256, and a read-only head-object size check.
- Why this keeps the run machine-independent: the dblp subset is byte-verbatim and deterministic given the source MD5, script commit and parameters, so any machine reproduces its sha256. API pulls cannot be re-fetched identically later, so their record is the sha256 of the uploaded bytes plus the retrieval date.
- The configuration change itself is infra-engineer's file.

FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- Read-only reads of the repository: the manifest, configuration, Terraform README, variables, course.tfvars, the p14-sample-07 and p14-sample-08 run records, experiment manifests, and the Hadoop, Spark, rag, storage and core sources.
- HEAD requests: dblp-2026-10-03.xml.gz (200, 1107081001 bytes, ETag unchanged); dblp.org/xml/dblp.xml.gz (1122680761 bytes); dblp-2026-11-01.xml.gz (200, 1116142729 bytes); OpenAlex data/jsonl/manifest.json (Last-Modified 2026-10-14).
- WebFetch: the dblp statistics page (bot challenge, no data); the dblp release landing page (1.03 GB, CC0, no counts); OpenAlex rate limits; Crossref access and authentication.
- `zcat` of the cached 6 MiB dblp head (35,074,173 bytes decompressed).
- `bash datasets/scripts/validate-datasets.sh`; `bash -n datasets/scripts/common.sh`; `sbt -batch check`.
- Three of my read-only grep commands were refused by guard-dangerous and were not retried. Two were known over-blocks (a pattern text containing `aws`, and a `${…}` regex). The third was a grep that named `scripts/run-bounded-pipeline.sh` (D4 rule).
TEST RESULTS: `sbt -batch check` exited 0. Final lines: "[info] Passed: Total 116 / 15 / 137 / 286, Failed 0", "[success] Total time: 667 s", contract suites "Passed: Total 5, Failed 0", "markTestRun: all check steps passed; touched .claude/.last-test-run".
VALIDATION RESULTS: `validate-datasets: OK` (bounded-transfer tests 28 passed, 0 failed; bounded-by-default OK; no-bytecode OK). `bash -n common.sh` gave no output (OK).
VERIFIED SOURCES AND LICENSES:
- dblp-2026-10-03: size, ETag and Last-Modified re-verified today; CC0 (landing page).
- dblp-2026-11-01 exists (not adopted).
- OpenAlex snapshot manifest still 2026-10-14. API: 10 requests/s without a key, 30 with a free key; single lookups $0, list requests $0.0001; up to 100 OR values; `per_page` at most 100; free key $1/day (page updated 2026-11-17).
- Crossref: public pool 5/s with concurrency 1, polite pool 10/s with concurrency 3, for DOI lookups.
UNVERIFIED ITEMS:
- dblp record and publication counts: https://dblp.org/statistics/recordsindblp.html (bot challenge).
- dblp decompressed size, from the head ratio.
- The keyless OpenAlex daily budget (inferred about $0.10): https://help.openalex.org/how-to-use-the-api/rate-limits-and-authentication.
- All works/researchers/edges/units ratios.
- EMR, Neptune, loader and ER durations and memory.
- DynamoDB, S3 Vectors and Neptune I/O prices.
- Sustained Titan throughput (sample-08 briefly exceeded 60 per minute).
- Whether the Neptune lock is still free.
- `aws s3 cp -` behaviour for the installed CLI version.
- Whether empty `hadoop.inputs` lists are accepted for keys other than `orcidSummaries`.
- The minimum Python version.
ASSUMPTIONS:
- The Phase 15 baseline run has not loaded Neptune yet (decision-06 sequencing).
- About 90% of subset works carry a DOI.
- An embedding target of about 12k units is acceptable, with full summaries kept in S3.
RISKS:
- Without the selection rule and the `maxRecords` change, a Tier A run fails after the EMR spend.
- The 720-minute cap conflicts with a 10k-unit drain plus Neptune.
- B may show no scale-out.
- API pulls are not byte-reproducible later.
- The standing environment cost dominates the monthly budget.
MANUAL ACTION REQUIRED:
- Human: approve the tier and scope; approve the venue list after the count pass; optionally obtain a free OpenAlex key and set a polite-pool contact address (variable names only in the repository); run the downloads on the big PC and upload with the deployment principal; return the provenance files listed in addendum (4).
- Orchestrator: route the section 3 changes to rag-engineer or spark-engineer, infra-engineer, storage-engineer, entity-resolution-engineer, experiment-engineer, and dataset-engineer (subset and bulk scripts) before any download.
BLOCKED-ON OWNER: none for this scoping pass. Implementation depends on rag-engineer or spark-engineer (embed selection) and infra-engineer (configuration and tfvars).
BLOCKED-ON EVIDENCE: `modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCommands.scala:201-221` (refuses above the unit cap); `infra/config/scholarchain-config-course.yaml` (`storageRuntime.load.maxRecords: 100000`, `maxEnqueuePerRun: 20000`); `infra/terraform/variables.tf` (`embed_work_max_duration_seconds` 900, `embed_work_max_iterations` 3, `pipeline_timeout_minutes` at most 720).
NEXT GATE: dataset validation tests and manifest review, then human ratification of the chosen tier before any bulk download.

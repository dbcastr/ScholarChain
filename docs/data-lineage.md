# ScholarChain data lineage

Owner: documentation-engineer (Phase 17). This document traces one fact from a source dataset
snapshot to an answer claim: raw S3, the Hadoop outputs, the entity-resolution outputs, the Spark
outputs, the store loads, the evidence items and the answer. Paths, schema versions, ID formulas
and provenance fields are taken from the code; the concrete run IDs are those of the last complete
pipeline run, p15-10k-07 (2026-11-26), and the last deployment, b4ac442 (2026-11-26).

Bucket names are shown as `<raw>`, `<curated>`, `<graph>`, `<rag>`, `<reports>`, `<artifacts>`.
The real names follow `scholarchain-<env>-<zone>-<account>` and appear in the archived run
manifest
([`reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json`](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json)).

## 1. Identity and provenance rules that every stage follows

**Provenance record.** Every data record carries a `Provenance`
([`modules/core/src/main/scala/scholarchain/core/model/Provenance.scala`](../modules/core/src/main/scala/scholarchain/core/model/Provenance.scala)):

| Field | Meaning | Rule enforced by core's validator |
|---|---|---|
| `sources[]` | `{source, snapshot}`: dataset and `YYYY-MM-DD` snapshot | non-empty, distinct, sorted by `<source>/<snapshot>` |
| `sourceRecordIds[]` | the immediate upstream records: source record keys for parsed records, upstream ScholarChain IDs for derived records | non-empty, distinct, sorted |
| `runId` | the run that produced the record | `run-<hex64>` |
| `producer` | job, stage or policy name, for example `hadoop.dblp-normalize`, `spark.researcher-metrics` | non-blank |
| `producerVersion` | version label, for example `dblp-normalize-v1`, `graph-metrics-v1` | `<words>-v<n>` |
| `contentHash` | `sha256:<hex64>` of the source content where applicable | optional, checked when present |

A record without provenance is rejected (`MISSING_PROVENANCE`), never defaulted.

**Run IDs.** Every stage's run ID is the content address of its immutable run manifest
(`run-manifest-v1`): `run-` + SHA-256 over `["scholarchain:run:v1", pipelineStage, codeVersion
(40-hex Git SHA), configHash, sorted "<source>/<snapshot>", sorted inputRunIds, sorted parameter
keys, parameter values, attempt]`. No wall-clock input, so the same code, configuration, inputs and
attempt give the same run ID and the same output directory
([`StableIds.scala`](../modules/core/src/main/scala/scholarchain/core/ids/StableIds.scala), `RunId`).

**Stable ID formulas** (all in `StableIds.scala`, frozen by core contract tests):

| ID | Formula |
|---|---|
| Work | `doi:<canonical DOI>`, else `dblp:<key>`, else `openalex:W<digits>`, else `omid:br/<digits>`, else `sc-work:<policy>:<sha256(["scholarchain:work:v1", policy, normalizedTitle, year, authorNames])>` |
| Author mention | `mention:<source>:<sourceRecordId>#<1-based position>` |
| Researcher | `orcid:<iD>` when an ORCID is validated for the cluster, else `sc-researcher:<ER policy>:<sha256(["scholarchain:researcher:v2", policy, "anchor-source-priority-v1", anchorMentionId])>`; the anchor is the smallest mention ID of the highest-priority source present (dblp > openalex > crossref > orcid > opencitations) |
| Venue | `openalex:S<digits>`, else `sc-venue:<policy>:<sha256(["scholarchain:venue:v1", policy, normalizedVenueName])>` |
| Institution | `ror:<suffix>` or `openalex:I<digits>` |
| Topic | `openalex:T<digits>` |
| Coauthor pair | the two researcher IDs ordered by code point (`IdOrdering`); self-pairs dropped |
| Coauthor edge | `coauthor-` + SHA-256 over `["scholarchain:coauthor-edge:v1", researcherA, researcherB, windowStartYear, windowEndYear, graphPolicyVersion]`, A < B, start <= end |
| Graph edge | `edge-` + SHA-256 over `["scholarchain:graph-edge:v1", edgeType, endpoint1, endpoint2, policyVersion, sorted sourceEvidence]` |
| Match candidate | `cand-` + SHA-256 over `["scholarchain:match-candidate:v1", entityKind, keyA, keyB, blockingPolicyVersion]` |
| Chunk (vector key) | `chunk-` + SHA-256 over `["scholarchain:chunk:v1", entityId, sourceVersion, documentType, ordinal, textHash]` |
| Metric record | `metric-` + SHA-256 over `["scholarchain:metric-record:v1", researcherId, windowStartYear, windowEndYear, metricVersion]` |
| Evidence | `ev-` + SHA-256 over `["scholarchain:evidence:v1", evidenceType, referenceId, runId]` |
| Evidence bundle | `bundle-` + SHA-256 over `["scholarchain:evidence-bundle:v1", queryId, sorted evidence IDs]` |
| Query, job, claim | `qry-<id>`, `job-<id>`, `claim-<id>` (minted at run time, not content-derived) |

## 2. Overview

```text
Dataset snapshot (datasets/dataset-manifest.yaml)
  -> raw S3   s3://<raw>/<dataset_id>/snapshot_date=YYYY-MM-DD/<input glob>
  -> Hadoop   s3://<curated>/curated/hadoop/run=<hadoopRun>/snapshot=<tag>/<stage>/<dataset>/part-r-NNNNN
              + graph-export-manifest.json + run-manifest.json
  -> ER       s3://<curated>/curated/entity-resolution/run=<erRun>/{assignments,researchers,decisions/accepted}/
  -> Spark    s3://<graph>/graph/spark-graph-analytics/run=<graphRun>/<dataset>/ (Parquet)
              + load-exports/<dataset>/part-NNNNN.jsonl.gz + load-exports/_manifest.json
  -> stores   DynamoDB (run-ledger, researcher-metric-cache, entity-link-cache),
              Neptune (bulk load from s3://<graph>/graph/neptune-load/run=<graphRun>/plan=<hash>/),
              S3 Vectors (vector key = chunk ID) + s3://<rag>/semantic-context/<index>/run=<ragRun>/<chunkId>.json
  -> query    evidence items (evidence-v1) -> evidence bundle (evidence-bundle-v1, DynamoDB)
              -> answer (answer-response-v1) -> query audit (query-audit-v2, DynamoDB)
```

Zone prefixes are fixed per bucket and every derived object lives under `<zone>/<stage>/run=<runId>/`
([`modules/storage/src/main/scala/scholarchain/storage/s3/S3Layout.scala`](../modules/storage/src/main/scala/scholarchain/storage/s3/S3Layout.scala)).
Derived writes are put-if-absent, so a run directory is written once.

## 3. Source datasets and raw S3

| Dataset | Snapshot used in course runs | License | Ingested in course runs | Raw-zone input (10k input) |
|---|---|---|---|---|
| dblp | 2026-10-03 monthly XML release (DTD `dblp-2023-06-28.dtd`) | CC0 1.0 (ODC-BY also granted) | yes | `dblp/snapshot_date=2026-10-03/subset-v2-10k/*.xml` |
| OpenAlex | 2026-11-23 (API retrieval date) | CC0 1.0 | yes | `openalex/snapshot_date=2026-11-23/subset-v2-10k/{works,authors,institutions,sources,topics}/*.jsonl` |
| Crossref | 2026-11-23 (API retrieval date) | facts, not subject to copyright; Crossref-generated data CC0 | yes | `crossref/snapshot_date=2026-11-23/subset-v2-10k/works/*.jsonl` |
| ORCID | 2026-10-22 (2026 public data file) | CC0 1.0 | yes | `orcid/snapshot_date=2026-10-22/subset-v2-10k/*/*.xml` |
| OpenCitations | 2026-09-08 (samples only) | CC0 1.0 | **no** (`opencitations: []`) | none |

Sources: [`datasets/dataset-manifest.yaml`](../datasets/dataset-manifest.yaml) (`portfolio`,
each dataset's `license` and `course_run`), [`datasets/licenses/license-records.md`](../datasets/licenses/license-records.md),
and `hadoop.snapshots` and `hadoop.inputs` of
[`infra/config/scholarchain-config-course.yaml`](../infra/config/scholarchain-config-course.yaml).
The 10K input is about 10,621 dblp works with their DOI-driven OpenAlex and Crossref subsets and
the ORCID records of their iDs; the upload put 77,400 objects (14.41 GB) in the raw zone, checked
read-only afterwards (manifest `conventions.subset_v2.course_run`;
[`docs/agent-runs/phase-15/acquisition-record-01.md`](agent-runs/phase-15/acquisition-record-01.md)).

The raw layout is `raw-layout-v1`: `<inputRoot>/<dataset_id>/snapshot_date=<snapshots[dataset_id]>/<glob>`.
The Hadoop driver checks that every input path carries the dataset and snapshot of the records
read from it; a mismatch (`<source>.PROVENANCE_PATH_MISMATCH`) fails the run
([`RawLayout.scala`](../modules/hadoop/src/main/scala/scholarchain/hadoop/io/RawLayout.scala),
[`NormalizeJob.scala`](../modules/hadoop/src/main/scala/scholarchain/hadoop/jobs/NormalizeJob.scala)).
Committed bounded samples, the same records a local run reads, are under
[`datasets/samples/`](../datasets/samples/) and
[`modules/hadoop/local-raw-zone/`](../modules/hadoop/local-raw-zone/).

## 4. Hadoop MapReduce (pipeline stage `hadoop`)

Driver: [`PipelineDriver.scala`](../modules/hadoop/src/main/scala/scholarchain/hadoop/pipeline/PipelineDriver.scala).
Run directory: `<hadoop.outputRoot>/run=<runId>/snapshot=<tag>/`, where `<tag>` lists every
dataset snapshot (p15-10k-07: `s3://<curated>/curated/hadoop/run=run-a4dbf1a6.../snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22`).
Run manifest parameters: `stages`, `partitionPolicy` (`partition-sha256-v1`), `rawLayout`
(`raw-layout-v1`), `textNormalization`.

Common to all five jobs:
- Partitioner: `StablePartition` (`partition-sha256-v1`), a SHA-256 of the partition key, so
  reducer assignment does not depend on JVM hash codes
  ([`Keys.scala`](../modules/hadoop/src/main/scala/scholarchain/hadoop/mr/Keys.scala)).
- Compression: map output `org.apache.hadoop.io.compress.DefaultCodec`; job output uncompressed
  (`hadoop.mapreduce` in the course configuration).
- Reducers: `hadoop.partitions` (course: normalize 6, identifiers 3, blocking 6, candidates 6,
  teams 6).
- Idempotency: each stage writes `<stage>/<dataset>/part-r-NNNNN` and `_SUCCESS`. A stage whose
  directory has `_SUCCESS` is skipped (same run ID means same inputs); a stage directory without
  it stops the run for human inspection, and nothing is deleted.
- Output format: JSON Lines of core records.

### 4.1 Mapping from the specification's J01-J09 chain

| Spec job | Implemented as |
|---|---|
| J01 DblpExtractJob, J02 SourceNormalizeJob | job 1 `normalize` (one MapReduce job, one mapper per dataset input via `MultipleInputs`) |
| J03 ExactIdentifierIndexJob, J04 ExactIdentifierJoinJob | job 2 `identifiers` (the map emits one key per exact identifier; the reduce emits the joined groups and conflicts) |
| J05 BlockingKeyJob | job 3 `blocking` |
| J06 CandidateJoinJob | job 4 `candidates` |
| J07 PublicationTeamJob, J08 CoauthorPairExpansionJob | job 5 `teams` |
| J09 GraphCandidateExportJob | no separate job: the driver writes `graph-export-manifest.json` (`graph-export-manifest-v1`), which names every dataset Spark and ER read, with path, schema version, partition key and reducer count |

### 4.2 Per job

| Job | Input | Map output key | Reduce | Outputs (path under the run directory: schema) | Main counters |
|---|---|---|---|---|---|
| 1 `normalize` | dblp XML via `DblpRecordInputFormat` (synchronizes on complete top-level records; `maxRecordBytes` 1 MiB); OpenAlex, Crossref JSONL via `TextInputFormat`; ORCID XML via `CombineWholeFileInputFormat` | `<kind>\t<entity key>\u0000<sort key>` | identical copies of a source record emitted once; differing versions quarantined to `conflicts`; venues, institutions, topics consolidated by rank and support | `normalize/works`: `work-v2`; `normalize/mentions`: `author-mention-v1`; `normalize/venues`: `venue-v1`; `normalize/institutions`: `institution-v1`; `normalize/topics`: `topic-v1`; `normalize/profiles`: `researcher-profile-evidence-v1`; `normalize/citations`: `citation-link-v1`; `normalize/abstracts`: `work-abstract-v1`; `normalize/rejects`: `reject-record-v1`; `normalize/conflicts`: `conflict-record-v1` | `<kind>.DUPLICATE`, `<kind>.CONFLICT`, `reject.EMITTED`, `reject.DUPLICATE`, `work.WORK_ID_SHARED_WITHIN_SOURCE`, `dblp.RECORD_TRUNCATED`, `dblp.RECORD_OVERSIZE`, `orcid.INPUT_SPLITS`, `<source>.PROVENANCE_PATH_MISMATCH` |
| 2 `identifiers` | works, profiles, citations from job 1 | `<idKey>\u0000<member ref>\t<sourceRecordId>`; ID keys `doi:`, `dblp:`, `openalex:W`, `omid:br/`, `orcid:`, `openalex:A` | an `ExactIdGroup` for every key held by two or more distinct members | `identifiers/groups`: `exact-id-group-v1` | `SINGLETON_KEY`, `DUPLICATE`, `CONFLICT`, `OVERSIZE_ID_GROUP` (`maxGroupMembers` 1000) |
| 3 `blocking` | works from job 1 (one work member and one member per author mention) | `<blockKey>\u0000<member sort key>` | at most `maxBlockSize` (50) members buffered; a larger block produces no pairs and is written with its size and a sample; bounded blocks emit every pair with match features, except work pairs that already share a work ID | `blocking/drafts`: `candidate-draft-v1` (internal to jobs 3 and 4); `blocking/oversize-blocks`: `oversize-block-v1` | `OVERSIZE_BLOCK`, `SINGLETON_BLOCK`, `EXACT_ID_PAIR_SKIPPED` |
| 4 `candidates` | drafts from job 3 | `<entityKind>\|<key(a)>\|<key(b)>\u0000<blockKey>` (sides in canonical order) | one `MatchCandidate` per record pair; block keys merged | `candidates/match-candidates`: `match-candidate-v1` | `DUPLICATE`, `CONFLICT` |
| 5 `teams` | works from job 1 whose source is in `hadoop.teams.sources` (`[dblp]`) | `<workId>\u0000<source>\|<sourceRecordId>` | the smallest source record is the team basis (`team-basis-smallest-source-record-v1`); others to `conflicts`; n authorships and n(n-1)/2 pairs, or an oversize record above `maxPairExpansionTeamSize` (100) | `teams/teams`: `publication-team-v1`; `teams/authorships`: `authorship-v1`; `teams/pairs`: `coauthor-pair-candidate-v1`; `teams/oversize-teams`: `oversize-team-v1`; `teams/conflicts` | `TEAMS`, `AUTHORSHIPS`, `EMITTED_PAIR`, `LARGE_AUTHOR_TEAM`, `OVERSIZE_AUTHOR_TEAM`, `SINGLE_AUTHOR_TEAM`, `SKIPPED_NON_TEAM_SOURCE`, `TEAM_SIZE_<range>`, `DUPLICATE`, `CONFLICT` |

Sources: the scaladoc header of each job in
[`modules/hadoop/src/main/scala/scholarchain/hadoop/jobs/`](../modules/hadoop/src/main/scala/scholarchain/hadoop/jobs/),
the export manifest of a recorded run
([`experiments/p16-er-gold/raw/p16-er-gold-r1/hadoop/graph-export-manifest.json`](../experiments/p16-er-gold/raw/p16-er-gold-r1/hadoop/graph-export-manifest.json)),
and the course configuration's `hadoop` section. Test fixtures: the suites under
[`modules/hadoop/src/test/scala/scholarchain/hadoop/`](../modules/hadoop/src/test/scala/scholarchain/hadoop/)
(for example `DblpRecordBoundarySuite`, `SourceNormalizerSuite`, `PairExpansionSuite`,
`PipelineIntegrationSuite`) and the Hadoop adversarial suites under
[`tests/adversarial/`](../tests/adversarial/).

In p15-10k-07 all five sub-stages ran on YARN (applications `..._0001` to `..._0005`), in 15 min
06 s (run report, stage timeline).

## 5. Entity resolution (pipeline stage `entity-resolution`)

Input: the Hadoop run directory (works, author mentions, profiles, exact ID groups, match
candidates via the export manifest). Program: `ResolveCli`
([`modules/entity-resolution/src/main/scala/scholarchain/er/pipeline/ResolveCli.scala`](../modules/entity-resolution/src/main/scala/scholarchain/er/pipeline/ResolveCli.scala)).
Policy `er-policy-v2` with accept threshold 0.90, reject threshold 0.15 and an LLM band of
0.35-0.85 (course configuration `entityResolution`). The run manifest's `inputRunIds` names the
Hadoop run; its parameters include `policyVersion`, `featurePolicyVersion` (`er-features-v2`),
`nameCompatibilityVersion`, `adjudicator`, `promptVersion` and the prompt and response-schema
hashes. `ResolveCli` accepts only `--adjudicator none|fake` (no model-backed adjudicator exists),
and every course run used `none`.

Output: `s3://<curated>/curated/entity-resolution/run=<erRun>/`:

| Path | Schema | Content |
|---|---|---|
| `run-manifest.json` | `run-manifest-v1` | identity of the run |
| `assignments/` | `match-decision-v1` | one mention-to-researcher decision per clustered mention |
| `researchers/` | `canonical-researcher-v1` | canonical researchers |
| `decisions/accepted/` | `match-decision-v1` | accepted pairwise link decisions (identity evidence) |

Only an `ACCEPTED` assignment resolves a mention; any other outcome (for example `CONFLICT` from
the ORCID group guard) leaves the mention unresolved, as an AuthorMention node in the graph
([`EntityResolutionRun.scala`](../modules/spark/src/main/scala/scholarchain/spark/input/EntityResolutionRun.scala)).
p15-10k-07: 842,092 candidates and 139,941 mentions, ER run `run-5ca9b969...`, 8 min 06 s at
`-Xmx6g` (run manifest `stages[1]`). Gold-set evaluation: [`docs/evaluation.md`](evaluation.md)
section 1.

## 6. Spark graph analytics (pipeline stage `spark-graph-analytics`)

Inputs: the Hadoop run (only through `graph-export-manifest.json`: `works`, `author-mentions`,
`publication-teams`, `authorships`, `coauthor-pair-candidates`, `oversize-teams`, `venues`,
`institutions`, `topics`, each at the schema version Spark expects, otherwise the run fails) and
the ER run above. The ER run must name the Hadoop run among its `inputRunIds`
([`HadoopExport.scala`](../modules/spark/src/main/scala/scholarchain/spark/input/HadoopExport.scala),
[`GraphAnalyticsPipeline.scala`](../modules/spark/src/main/scala/scholarchain/spark/pipeline/GraphAnalyticsPipeline.scala)).

Run manifest: `inputRunIds` = [Hadoop run, ER run]; parameters include `graphPolicyVersion`
(`coauthor-graph-v2`), `metricVersion` (`graph-metrics-v1`), `summaryVersion`
(`graph-summary-v2`), the ER policy and the algorithm settings. Windows: `1936-2026`, `2003-2014`,
`2015-2026` (`graph.windows`). Partitioning: `shufflePartitions` 8, `graphPartitions` 8,
`outputPartitions` 2 (`sparkAnalytics`).

Output: `s3://<graph>/graph/spark-graph-analytics/run=<graphRun>/`, Parquet per dataset plus the
JSON Lines load export of the six datasets the loaders read:

| Dataset | Schema | Partition columns | Load export |
|---|---|---|---|
| `graph-nodes` | `graph-node-v1` | `nodeType` | yes |
| `graph-edges` | `graph-edge-v1` | `edgeType` | yes |
| `coauthor-edges` | `coauthor-edge-v1` | `windowStartYear`, `windowEndYear` | yes |
| `supporting-work-ids` | `supporting-work-v1` | window | yes |
| `researcher-metrics` | `researcher-metrics-v2` | window | yes |
| `semantic-summaries` | `semantic-summary-v1` | `documentType` | yes |
| `work-identity-links` | `work-identity-v1` | none | no |
| `components` | `graph-component-v1` | window | no |
| `communities` | `graph-community-v1` | window | no |
| `community-edges` | `graph-community-edge-v1` | window | no |
| `bridges` | `graph-bridge-v1` | window | no |
| `path-evidence` | `graph-path-evidence-v1` | window | no |
| `distance-estimates` | `graph-distance-estimate-v1` | window | no |
| `edge-measure-exclusions` | `edge-measure-exclusion-v1` | window | no |
| `temporal-changes` | `graph-temporal-change-v1` | none | no |
| `integrity-violations` | `graph-integrity-violation-v1` | `stage` | no |
| `input-rejects` | `graph-input-reject-v1` | `dataset` | no |

Manifests in the run directory: `run-manifest.json`, `graph-analytics-manifest.json`
(`graph-analytics-manifest-v1`, with each dataset's Spark schema), `load-exports/_manifest.json`
(`graph-load-export-v1`, per-file record counts and SHA-256; written last, it is the commit
marker), `load-manifests/*.json` (`graph-load-manifest-v1`) and the run report
(`spark-run-report-v1`). Producers in provenance: `spark.canonical-graph`, `spark.coauthor-graph`,
`spark.researcher-metrics`, `spark.connected-components`, `spark.communities`, `spark.k-core`,
`spark.bridges`, `spark.bounded-paths`, `spark.temporal-analysis`, `spark.semantic-summaries`.

Works whose team exceeds the Hadoop pair-expansion limit are not expanded into pairs; their
authors' edge-derived measures are marked incomplete (`edge-measure-exclusions`, metric
completeness fields), and answers label such values as lower bounds (see the answer in section 9).

## 7. Store loads (Fargate tasks after the EMR cluster terminates)

| Stage | Command | Reads | Writes | Provenance and identity |
|---|---|---|---|---|
| RecordRunManifest | `storage-loader record-run-manifest --graph-run-id <id> --graph-run-dir <dir>` | Spark `run-manifest.json` and commit marker | DynamoDB **run-ledger** `MANIFEST` item, put-if-absent | services start only for a graph run with this item |
| MetricsLoad | `storage-loader metrics-load` | `researcher-metrics` load export | DynamoDB **researcher-metric-cache**: `pk=R#<researcherId>`, `sk=R#<runId>#M#<metricVersion>#W#<start>-<end>`; top-k items `pk=K#<runId>#<window>#<metricVersion>#<METRIC>`, `sk=<rank>` | item keyed by graph run and metric version |
| NameIndexLoad | `storage-loader name-index-load` | the ER run directory (`--er-run-id`, `--er-run-dir`) and, when given, the graph run's `graph-nodes` load export | DynamoDB **entity-link-cache**: `sourceId=N#<nameKey>` or `R#<researcherId>`, `policyRun=<policyVersion>#<erRunId>...` | name keys `name-key-v1` |
| EmbedEnqueue | `rag embed-enqueue` | the six load exports; selection `embedding-selection-v1` | SQS **embedding** queue; run-ledger `EMB#` items of the rag run | rag run ID; units keyed by chunk ID |
| EmbedWork | `rag embed-work` | embedding queue | **S3 Vectors** (vector key = chunk ID, compact metadata) and **S3** `s3://<rag>/semantic-context/<indexName>/run=<ragRun>/<chunkId>.json` (the text) | metadata: `entityId`, `documentType`, window, `sourceDatasets`, `modelVersion`, `textHash`, `runId`, researcher, topic, institution and community IDs, `summaryVersion`, `metricVersion`, `textRef`, `chunkOrdinal` |
| NeptuneLoad (opt-in) | `storage-loader neptune-load` | `graph-nodes`, `graph-edges`, `coauthor-edges`, `supporting-work-ids` load exports | openCypher CSV under `s3://<graph>/graph/neptune-load/run=<graphRun>/plan=<planHash>/`, then the **Neptune** bulk loader; lock item `neptune-graph/<cluster>`, `CURRENT` in DynamoDB **artifact-registry** | edges carry `sc_` provenance properties |

Sources: stage list in [`infra/terraform/README.md`](../infra/terraform/README.md) "Bounded
pipeline stages"; key designs in
[`TableDesigns.scala`](../modules/storage/src/main/scala/scholarchain/storage/dynamodb/TableDesigns.scala);
vector metadata in
[`VectorModel.scala`](../modules/storage/src/main/scala/scholarchain/storage/vectors/VectorModel.scala);
loader commands in [`LoaderCommands.scala`](../modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCommands.scala)
and [`EmbeddingCommands.scala`](../modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCommands.scala).

Recorded counts of p15-10k-07
([`run-report.md`](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md)):
- Neptune load plan `7649fe00...`, 17 files: 195,491 nodes (AuthorMention 139,941, Researcher
  42,633, Work 10,633, Institution 1,397, Venue 468, Topic 419) and 491,875 relationships
  (COAUTHORED_WITH 242,251, RESOLVES_TO 137,980, AUTHORED 49,064, HAS_TOPIC 29,349,
  AFFILIATED_WITH 22,598, PUBLISHED_IN 10,633); rejected 0; both bulk loads LOAD_COMPLETED.
- Embedding: rag run `run-8e86f0a8...`, model version `voyage-4-lite/voyage-codec-v1/dim-1024/norm/float`;
  78,785 units prepared, 10,250 selected; the run enqueued 0 and refreshed the metadata of
  10,250, because the identical selection had already been embedded by earlier runs
  (content-based vector keys).

## 8. Query time: evidence items and bundle

The workflow reads only the stores above and builds `EvidenceItem`s (`evidence-v1`,
[`Runtime.scala`](../modules/core/src/main/scala/scholarchain/core/model/Runtime.scala)). The
evidence ID is `EvidenceId.of(evidenceType, referenceId, provenance.runId)`, checked by core's
validator.

| Evidence type | Deterministic | `referenceId` | `sourceUri` | Store |
|---|---|---|---|---|
| `METRIC_RECORD` | yes | `metric-<hex64>` | `dynamodb:researcher-metric-cache/R#<researcherId>/R#<graphRun>#M#<metricVersion>#W#<window>` | DynamoDB |
| `COAUTHOR_EDGE` | yes | `coauthor-<hex64>` | set by the graph stages (not traced here) | Neptune |
| `GRAPH_PATH` | yes | path ID, `graphPath` of at least 2 nodes | `neptune:paths-depth-<d>-v1` | Neptune |
| `PUBLICATION` | yes | work ID | `neptune:works-by-ids-v1/<workId>` | Neptune |
| `COMMUNITY_RECORD` (community view facts), `IDENTITY_RESOLUTION` (identity and name-marker facts) | yes | record ID | set by the graph and resolver stages (not traced here) | DynamoDB or Neptune |
| `RESEARCHER_PROFILE`, `COMMUNITY_SUMMARY`, `PATH_SUMMARY`, `TOPIC_INSTITUTION_SUMMARY`, `TEXT_CHUNK` | no | chunk ID (the vector key) | the S3 text object (`textRef`) | S3 Vectors + S3 |

Semantic hits are accepted only when the vector key binds the text (`VectorKeys.bindsText`), the
S3 document names the same chunk and index, and the document's text hashes to the vector's
`textHash`; otherwise the hit is dropped
([`SemanticContext.scala`](../modules/rag/src/main/scala/scholarchain/rag/context/SemanticContext.scala)).
Source URI formats: [`GraphStages.scala`](../modules/rag/src/main/scala/scholarchain/rag/workflow/GraphStages.scala).

The bundle (`evidence-bundle-v1`) keeps `graphEvidence` and `semanticContext` apart, records
`graphRunId` and `builderVersion`, and its ID is `bundle-` + SHA-256 over the query ID and the
sorted evidence IDs. It is stored in the DynamoDB **evidence-bundle** table (`HEADER` plus one
`EV#<evidenceId>` item per item; no TTL).

## 9. Answer and audit

The answer (`answer-response-v1`) cites evidence IDs per claim; core rejects an answer whose claim
cites an ID that is not in the bundle. Its `provenance` names `graphRunId`, `plannerVersion`,
`promptVersions`, `modelIds` and `answerHash`. The audit record (`query-audit-v2`, DynamoDB
evidence-bundle table, `bundleId=QA#<queryId>`, `recordKey=QUERY_AUDIT`) adds the question hash,
plan, stage timings and versions, model attempts, claim verdicts and issues; it never records
prompt text or model replies ([`Audit.scala`](../modules/core/src/main/scala/scholarchain/core/model/Audit.scala)).
The plan and answer copies go to **query-session** with a 86400 s TTL.

### Worked example (archived, not replayed in Phase 17)

Question q02 of experiment e0 (deployment b4ac442): "Who are the top 5 researchers by number of
coauthors between 1936 and 2026?"
([`experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/`](../experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/)).

```text
claim-1  "orcid:0000-0002-7547-7204 ranks 1 with 237 distinct coauthors in 1936-2026."  VERIFIED
   cites ev-cfad4fd9...  (METRIC_RECORD, referenceId metric-09d05074...)
     sourceUri  dynamodb:researcher-metric-cache/R#orcid:0000-0002-7547-7204/
                R#run-ae9b974a...#M#graph-metrics-v1#W#1936-2026
     provenance runId run-ae9b974a... (Spark graph run of p15-10k-07)
                producer spark.researcher-metrics / graph-metrics-v1
                sources crossref 2026-11-23, dblp 2026-10-03, openalex 2026-11-23, orcid 2026-10-22
                contentHash sha256:fbe476a1...
   -> loaded by MetricsLoad from s3://<graph>/graph/spark-graph-analytics/run=run-ae9b974a.../
      load-exports/researcher-metrics/
   -> computed by Spark from coauthor-edges of window 1936-2026, built from
      teams/pairs and normalize/works of Hadoop run run-a4dbf1a6... and the
      assignments of ER run run-5ca9b969...
   -> parsed from dblp/snapshot_date=2026-10-03/subset-v2-10k/*.xml and the enrichment snapshots
answer provenance: graphRunId run-ae9b974a..., planner query-planner-v1,
   prompt answer-synthesis-v6, model us.anthropic.claude-haiku-4-5-20251001-v1:0,
   answerHash sha256:a819bca9...
```

The run IDs in the chain are those recorded in the p15-10k-07 run manifest (`stageRunIds`) and the
services binding of the deployment (`SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID`,
`SCHOLARCHAIN_SERVICES_ER_RUN_ID` in
[`reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md)).
The step from the metric record back to individual pair candidates is by construction (Spark's
input contract and run manifest `inputRunIds`), not stored per metric value. The provenance audit
of graph outputs is in [`docs/evaluation.md`](evaluation.md) section 2.

## 10. Where each run is recorded

| Record | Location |
|---|---|
| Pipeline run manifest (stage run IDs, output locations, jar checksums, config checksum) | `reports/deployments/pipeline-runs/<stamp>-<sha12>-<run_id>/run-manifest.json` (`bounded-pipeline-run-v5`) |
| Stage records | `s3://<reports>/reports/pipeline/<execution>/<stage>.json` (`pipeline-stage-record-v2`); copied into the run manifest's `stages[]` |
| Job jars | `s3://<artifacts>/releases/<P>/` with `SHA256SUMS` |
| Deployed configuration | `s3://<artifacts>/config/<env>/<sha256>/scholarchain-config.yaml` |
| Graph run servable by the services | DynamoDB run-ledger `MANIFEST` item |
| Deployment, smoke test, image digests | `reports/deployments/<stamp>-<sha12>/` |
| Archived evidence sets | `reports/deployments/phase-15-final/evidence/` (with `SHA256SUMS`) |

The cloud copies were deleted with the environment on 2026-11-27; the repository copies above
are what remains.

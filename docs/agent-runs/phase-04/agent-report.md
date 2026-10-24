# Phase 04 agent report: hadoop-engineer, round 1 (verbatim)

STATUS: BLOCKED-ON
(All seven Phase 04 job areas are implemented, tested, and run locally. The only open item is moving the draft data contracts and the `hadoop` config section into `core`, which is domain-engineer's work. That item does not stop the test-engineer or code-reviewer gates.)
OWNER: hadoop-engineer
WORK ORDER: Phase 04, docs/agent-runs/phase-04/prompt.md. Raw ingestion and Hadoop MapReduce for DBLP extraction, one normalizer per dataset, exact-ID join preparation, bounded blocking, candidate features, teams/pairs, and graph-export preparation.

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/hadoop/):
- config/hadoop-local-bounded.yaml: local bounded-run config (scholarchain-config-v1, `hadoop` section). Roots are `${SCHOLARCHAIN_...}` placeholders.
- src/main/scala/scholarchain/hadoop/
  - config/HadoopJobConfig.scala
  - text/TextNormalization.scala
  - contracts/HadoopRecords.scala
  - mr/Keys.scala, mr/JobSupport.scala
  - io/WholeFileInputFormat.scala
  - dblp/DblpRecordInputFormat.scala, dblp/DblpXml.scala, dblp/DblpNormalizer.scala
  - sources/Normalized.scala, sources/JsonFields.scala, sources/OpenAlexNormalizer.scala, sources/CrossrefNormalizer.scala, sources/OrcidNormalizer.scala, sources/OpenCitationsNormalizer.scala
  - features/MatchFeatures.scala, teams/PairExpansion.scala
  - jobs/NormalizeJob.scala, jobs/IdentifierJob.scala, jobs/CandidateJobs.scala, jobs/TeamJob.scala
  - pipeline/PipelineDriver.scala
- src/test/scala/scholarchain/hadoop/
  - TestSupport.scala, KeysAndTextSuite.scala
  - config/HadoopJobConfigSuite.scala
  - dblp/DblpRecordBoundarySuite.scala, dblp/DblpParseNormalizeSuite.scala
  - sources/SourceNormalizerSuite.scala
  - features/FeaturesAndIdentifiersSuite.scala
  - teams/PairExpansionSuite.scala
  - pipeline/PipelineIntegrationSuite.scala
- src/test/resources/scholarchain/hadoop/dtd/dblp-2023-06-28.dtd: a test fixture, not the dblp DTD. It declares the HTML Latin-1 entities and its header says it is a fixture.

FILES MODIFIED: none. A throwaway spike test was created and then deleted. No file outside modules/hadoop was touched.

COMMANDS RUN:
- `sbt hadoop/compile`, `hadoop/Test/compile`, `hadoop/test`, `hadoop/testOnly ...`, `hadoop/scalafmtAll`, `hadoop/scalafmtCheckAll`
- `sbt hadoop/verifyJobJar`: OK, scholarchain-hadoop-0.1.0.jar, 4981 entries, Scala runtime shaded, org/apache/hadoop/=0.
- `sbt "export hadoop/Test/fullClasspath"`, then `java ... scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=local -D fs.defaultFS=file:/// --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version <HEAD sha> --attempt 1`
  - This was the local bounded run, using wrapper scripts in the scratchpad. Inputs were datasets/samples; the DTD was the real cached ~/.cache/scholarchain/datasets/dblp/snapshot_date=2026-10-03/dblp-2023-06-28.dtd (sha256 03ec35cb...).
- Extended local run on the first 1 MiB of the real dblp release (decompressed into scratch, 22,225 records) with `-D mapreduce.input.fileinputformat.split.maxsize=1048576`, which forces about 9 input splits.
- `sbt check`

TEST RESULTS (`sbt check`, exit 0, output observed):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 51, Failed 0, Errors 0, Passed 51
[success] Total time: 85 s (0:01:25.0), completed Oct 21, 2026, 8:59:01 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```

The 51 hadoop tests by suite:

| Suite | Tests |
|---|---|
| HadoopJobConfigSuite | 3 |
| PairExpansionSuite | 6 |
| SourceNormalizerSuite | 8 |
| FeaturesAndIdentifiersSuite | 4 |
| PipelineIntegrationSuite | 3 |
| DblpRecordBoundarySuite | 8 |
| KeysAndTextSuite | 7 |
| DblpParseNormalizeSuite | 12 |

What they cover:
- **Record boundaries:** splits at every byte boundary of both DBLP samples, every split size from 1 to 400, real Hadoop FileSplits of 256 bytes through DblpRecordInputFormat, gzip not split, truncated and oversize records, comments and look-alike tags.
- **Pair generation:** hand-checked papers with 1, 2, 3, 4 and 12 authors (0/1/3/6/66 pairs), `#10` sorting before `#2`, provenance on every pair, no overflow at n = 100000.
- **Key functions:** stable partition known answers computed independently with Python hashlib.
- **Integration (LocalJobRunner, all five real Job API jobs):** exact counters on the samples, every output decoded with the core validators, idempotent rerun, byte-identical rerun, an incomplete stage stops the run, and an edge fixture with a 120-author team, a 60-paper common-name block, a shared DOI, a conflicting and a duplicate source record, and a truncated tail.

VALIDATION RESULTS:

**Job graph** (`hadoop` pipeline stage; 5 real MapReduce jobs, each with mappers, a shuffle, a custom partitioner and grouping comparator, and reducers):
```
raw inputs -> [1 normalize] -works-> [2 identifiers] <- profiles, citations
                            -works-> [3 blocking] -drafts-> [4 candidates]
                            -works-> [5 teams]
```

**Mapper and reducer key-value contracts.** All shuffle keys are `Text "<group>\u0000<sort>"`. Partitioning and grouping use `<group>`; the sort is byte order, which is the same as core's IdOrdering. Map output values are JSON Text. Reducers write NullWritable/JSON lines through MultipleOutputs with LazyOutputFormat.

1. **normalize.** Input formats: DblpRecordInputFormat (key LongWritable byte offset, value DblpRawRecord), TextInputFormat for OpenAlex works/authors/institutions/sources/topics, Crossref and OpenCitations, and WholeFileInputFormat for ORCID. There is one mapper class per dataset entity.
   - Shuffle keys:

     | Kind | Group key | Sort key |
     |---|---|---|
     | work | `work\t<workId>` | `<source>\|<srid>\|sha256(json)` |
     | venue, institution, topic | `venue\|institution\|topic\t<id>` | `<rank>\|sha256(content without provenance)\|<src>\|<ids>` |
     | profile, citation, abstract | `profile\|citation\|abstract\t<source record key>` | `sha256(json)` |
     | reject | `reject\t<source>\|<file>\|<locator>` | `sha256(json)` |

   - Reducer: identical copies of a source record are emitted once (DUPLICATE). Differing versions of the same source record are all QUARANTINED to `conflicts` (CONFLICT). For shared entities the lowest rank wins, then the version with the most support; provenance is merged and capped, and alternatives go to `conflicts`.
   - Outputs: works, mentions, venues, institutions, topics, profiles, citations, abstracts, rejects, conflicts.
2. **identifiers.** Group `<idKey>`: doi:, dblp:, openalex:W, omid:br/, orcid:, openalex:A. Sort `<member ref>`; value IdMember. The reducer emits ExactIdGroup for keys held by two or more members, with DUPLICATE (two or more records from the same source), CONFLICT (members disagree on another exact ID of the same level), and OVERSIZE_ID_GROUP.
3. **blocking.** Group `<blockKey>` (`R|<surname>|<initial>` in both name orders; `W|<first 3 non-stopword title tokens>`). Sort is the member key; value BlockMember. The reducer buffers at most maxBlockSize members. A larger block is written to `oversize-blocks` with no pairs. Otherwise it writes CandidateDraft records with features for i < j.
4. **candidates.** Group `<kind>|<keyA>|<keyB>`, sort `<blockKey>`. The reducer merges block keys and emits one MatchCandidate (`cand-<sha256>`).
5. **teams.** Group `<workId>`, sort `<source>|<srid>`. The first record in that order is the team basis; the others go to `conflicts` as DUPLICATE or CONFLICT. Outputs: teams, authorships, n(n-1)/2 pairs (or `oversize-teams` above the limit), and stats.

**Partitioning.** Policy `partition-sha256-v1`: the first 4 bytes of SHA-256 of the group key, mod the reducer count. Reducer counts come from config: normalize 4, identifiers 2, blocking 4, candidates 2, teams 4.

**Determinism evidence:**
- Samples: two independent runs with the identical config (same output-root string; the first tree was moved aside) gave 74 files, all byte-identical. The sha256 of the sorted per-file checksum list was `940ca00ea4b80650a5c7ed603367e20d026cdb685fed3871469954d3e6260e57` for both runs.
- 22k-record dblp head with about 9 splits: 61 files identical, list hash `a9f2fb3f4ae77e2cae96e9622b2fcb1757bb27ddda0d36fa6d846dd972b410b3` for both runs, and pipeline-report.json identical too.
- A rerun into an existing run directory skipped all 5 stages (SKIPPED_ALREADY_COMPLETE).
- PipelineIntegrationSuite asserts the same properties.

COUNTERS AND REJECTS (final samples run, run-012874a3...):
- **normalize:**
  - dblp: INPUT 30, ACCEPTED 21, REJECTED 9 (6 UNSUPPORTED_RECORD: book/proceedings/www; 3 MISSING_REQUIRED_FIELD: 2 NO_AUTHORS and 1 MISSING_YEAR), INVALID_IDENTIFIER 1 (the INVALID-BY-DESIGN ORCID; record kept).
  - openalex: INPUT 19, ACCEPTED 19.
  - crossref: INPUT 11, ACCEPTED 11.
  - orcid: INPUT 7, ACCEPTED 5, REJECTED 2 (locked-record error document; name not public).
  - opencitations: INPUT 134, ACCEPTED 134, INVALID_IDENTIFIER 2 (endpoints with two DOIs; no work ID guessed).
  - Consolidation: venue.DUPLICATE 30, institution.DUPLICATE 5, topic.DUPLICATE 1.
  - Written: works 42, mentions 85, venues 12, institutions 12, topics 32, profiles 7, citations 134, rejects 14, conflicts 0.
- **identifiers:** INPUT 183, GROUPS 23, SINGLETON_KEY 477, REPEATED_MEMBER 387, DUPLICATE 0, CONFLICT 0.
- **blocking:** INPUT 42, BLOCKS 102, SINGLETON_BLOCK 47, CANDIDATE_DRAFTS 163, EXACT_ID_PAIR_SKIPPED 27, OVERSIZE_BLOCK 0.
- **candidates:** INPUT 163, DUPLICATE 77, RESEARCHER.MATCH_CANDIDATES 86.
- **teams:** INPUT 42, SKIPPED_NON_TEAM_SOURCE 21, TEAMS 21, AUTHORSHIPS 47, EMITTED_PAIR 92 (equal to the hand count), LARGE_AUTHOR_TEAM 1, OVERSIZE_AUTHOR_TEAM 0, SINGLE_AUTHOR_TEAM 12. Team-size buckets: 1:12, 2:4, 3-5:4, 11-20:1.
- **Rejects** are written as `reject-record-v1` JSON with stage, source, snapshot, input file relative to the input root, `byte:`/`line-byte:` locator, sourceRecordId, reasonCode, violations, recordRetained, a 2000-character excerpt, raw sha256, runId and producer.
- **Extended 22k run:**
  - normalize: dblp INPUT 22,225 (matches the dataset doc's 22,224 complete records plus 1 truncated tail), ACCEPTED 13,325, NO_AUTHORS 8,795, UNSUPPORTED 104, TRUNCATED 1, venue.PROVENANCE_CAPPED 31.
  - teams: EMITTED_PAIR 16,825.
  - blocking: OVERSIZE_BLOCK 4 (R|bleumer|g 69, R|gerrit|b 69, R|alex|b 68, R|biryukov|a 64; 270 members).
  - candidates: 59,758 RESEARCHER and 3,338 WORK candidates.
- The edge fixture exercises OVERSIZE_AUTHOR_TEAM 1 (120 authors, PAIRS_NOT_EXPANDED 7140) and the oversize block R|wang|w with 60 members.

**Maximum observed team size:** 12 in the samples (doi:10.5555/scholarchain-synthetic.0004); 29 in the 22k run (doi:10.3233/978-1-60750-837-3-652); 120 in the edge fixture (oversize).
**Largest pair expansion:** 66 in the samples; 406 in the 22k run; the edge fixture's 7,140 potential pairs were not expanded.
**Largest observed blocking group:** 7 in the samples (R|ilsa|v); 69 in the 22k run (R|bleumer|g, oversize; the largest group actually expanded was 48, R|david|b); 120 in the edge fixture (R|member|n).

OUTPUT PATHS: `<outputRoot>/run=<runId>/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20/` containing:
- run-manifest.json (core RunManifest)
- `{normalize,identifiers,blocking,candidates,teams}/<dataset>/part-r-NNNNN` plus `_SUCCESS`
- reports/<stage>-counters.json and reports/pipeline-report.json
- graph-export-manifest.json, which lists works, author-mentions, venues, institutions, topics, profile evidence, citations, abstracts, teams, authorships, pair candidates, oversize teams, id groups, match candidates and oversize blocks, with schema, partition key, reducers and files.

The local runs are in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/bounded-final and .../bounded-final-run1.

ASSUMPTIONS:
- The DBLP subset is article, inproceedings and incollection (the real head sample is all reference/incollection), with years 1936 to 2026. Teams come from dblp only. Team thresholds are large 10 and pair-expansion limit 100; maxBlockSize is 50. These are bounded-run values that need human approval for EMR.
- The crossref snapshot is set to 2026-10-21, the sample retrieval date, because the manifest says TBD. The OpenAlex API-response samples are labelled with the 2026-10-14 snapshot.
- When two records share a work ID, the team basis is the smallest `<source>|<srid>` (`team-basis-smallest-source-record-v1`); the other record is written to conflicts.
- arXiv and Semantic Scholar are not selected datasets and have no core normalizers, so they are not implemented. OpenAlex pmid and mag IDs are not carried because WorkRecord has no field for them.
- The `functionalRunMaxWorks` rule (first N in file order) is not implemented, because it needs global file order; size the input instead.

RISKS:
- The run ID includes core's canonical config hash, which covers the resolved input and output roots. It also uses the git HEAD SHA, so a run from a dirty working tree reuses the run ID of its commit.
- gzip DBLP input is read whole by one mapper (not splittable). The EMR raw zone should hold the release decompressed. The cached 1 MiB head .gz is itself truncated and fails `gzip -t`, so that job fails.
- An XML comment that straddles a split start would not be detected (none exist after the dblp prolog).
- MatchCandidate, ExactIdGroup, ResearcherProfileEvidence, CitationLink and WorkAbstract are hadoop-local DRAFT contracts until they move to core.
- Venue and id-group provenance is capped at 100 source record IDs (counted as PROVENANCE_CAPPED).
- No SLF4J binding is on the classpath, so a LocalJobRunner failure only shows "NA". I diagnosed one failure by adding reload4j at runtime. The task-diagnostics code helps only on YARN.
- A defect found and fixed during the scale run: Scala's StringBuilder.append(text, i, j) auto-tupled and corrupted any record containing `&amp;` or a numeric character reference. A regression test now covers this. All StAX exceptions are now rejects, never a task crash; there is also a NORMALIZER_ERROR guard. Parsing is pinned to the JDK's StAX implementation.

MANUAL ACTION REQUIRED:
- Human: approve the bounded-run thresholds and subset parameters, and the crossref snapshot date.
- infra-engineer (Phase 13): scripts/run-bounded-pipeline.sh --local should set SCHOLARCHAIN_HADOOP_INPUT_ROOT, SCHOLARCHAIN_HADOOP_OUTPUT_ROOT and SCHOLARCHAIN_DBLP_DTD_DIR, then run `scholarchain.hadoop.pipeline.PipelineDriver --config <yaml> --code-version <sha> --attempt <n>` with the JVM 17 add-opens flags.
- The EMR smoke run will need:
  - the job jar from `sbt packageJobs`
  - the DTD stored under the dblp raw prefix
  - DBLP in the raw zone decompressed (or recompressed in a splittable form)
  - ORCID summaries extracted from the tarball to one XML per file
  - config placeholders pointing to S3 prefixes

BLOCKED-ON OWNER: domain-engineer (contract promotion). Optional: build-engineer.
BLOCKED-ON EVIDENCE:
- domain-engineer:
  1. Add a core `MatchCandidate` record (`match-candidate-v1`). Fields: schemaVersion, candidateId `cand-<hex64>` = SHA-256 core preimage over `["scholarchain:match-candidate:v1", entityKind, key(a), key(b), blockingPolicyVersion]`, entityKind: MatchEntityKind, a and b: CandidateRef{id, source, sourceRecordId, workId} with key = `id|source|srid` and a < b by IdOrdering, features: Map[String, Double] (sorted codec), blockKeys (canonical set), blockingPolicyVersion, featurePolicyVersion, provenance. The draft is in modules/hadoop/src/main/scala/scholarchain/hadoop/contracts/HadoopRecords.scala.
  2. Promote or approve these drafts in the same file: ExactIdGroup (`exact-id-group-v1`), ResearcherProfileEvidence (`researcher-profile-evidence-v1`, for ORCID and OpenAlex authors), CitationLink (`citation-link-v1`), WorkAbstract (`work-abstract-v1`; `WorkRecord.abstractTextRef` = its content hash).
  3. Add a typed `hadoop` section to scholarchain-config-v1, mirroring HadoopJobConfig.scala.
  4. Optionally, an `externalIds` field on WorkRecord so OpenAlex pmid and mag IDs are not lost.
- build-engineer (optional): a Test-scope SLF4J binding for readable LocalJobRunner failures, and a forked `hadoop/runMain` with the jvm17Opens flags, so a local run needs no exported classpath.

NEXT GATE: test-engineer adversarial cases (XML, Unicode, missing fields, duplicate IDs, common names, giant teams) under tests/**; code-reviewer verdict; promotion of the core contracts; EMR sample run via infra-engineer and deploy-engineer; human ratification.

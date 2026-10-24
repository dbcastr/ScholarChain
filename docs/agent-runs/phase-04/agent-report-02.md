# Phase 04 agent report: hadoop-engineer, round 2, core contract adoption (verbatim)

This round stopped partway through because of an API usage limit, then resumed and finished. The report below is its final hand-back.

STATUS: COMPLETE
OWNER: hadoop-engineer
WORK ORDER: Phase 04, round 2 (docs/agent-runs/phase-04/prompt.md). Switch modules/hadoop/** to the core contracts domain-engineer promoted: drop the hadoop draft types, use core HadoopConfig, fill WorkRecord.externalIds from OpenAlex, output work-v2, check every output with the core validators, and repeat the local bounded run with a determinism check.

Summary: all six items are done. `sbt check` passes (hadoop now has 53 tests). Two local `hadoop/runMain` runs with the same config gave byte-identical output (74 files). All 42 works are now `work-v2`. The two sample works that have an OpenAlex `mag` ID now keep it in `externalIds`. Nothing in core or outside modules/hadoop was edited, and nothing more is needed from domain-engineer.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/config/LocalConfigSuite.scala
  - Replaces HadoopJobConfigSuite. Same 3 tests, now run through core `HadoopConfig.from` against the committed modules/hadoop/config/hadoop-local-bounded.yaml.

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/hadoop/src/):
- main/scala/scholarchain/hadoop/contracts/HadoopRecords.scala
  - Keeps only the operational records: ConflictRecord, OversizeBlock, OversizeTeam, StatEntry.
  - Removed the drafts now in core: RejectRecord/RejectViolation, ResearcherProfileEvidence, CitationLink/CitationEndpoint, WorkAbstract, IdValue (now core ExternalId), IdMember, ExactIdGroup, CandidateRef, MatchCandidate.
- main/scala/scholarchain/hadoop/jobs/CandidateJobs.scala: the candidate reducer now builds candidates with core `MatchCandidate.create`, which orders the sides, canonicalizes blockKeys and computes the ID.
  - A `Left` fails the task loudly instead of dropping the pair. It can only happen on a defect, because drafts are distinct members of one block.
- main/scala/scholarchain/hadoop/jobs/IdentifierJob.scala
  - Uses core `ExternalId`.
  - `idKey` now delegates to core `ExactIdGroup.keyOf`, so there is one key mapping. An invalid value is a loud defect: inputs are this run's outputs, which have already been validated.
- main/scala/scholarchain/hadoop/pipeline/PipelineDriver.scala
  - Uses core `HadoopConfig` and the 3-tuple `inputs.all`.
  - The stale "work-v1" literal is gone. Every graph-export schema version now comes from a constant (`WorkRecord.SchemaVersion`, `MatchCandidate.SchemaVersion`, `OversizeTeam.SchemaVersion`, ...), so none can go stale again.
- main/scala/scholarchain/hadoop/sources/OpenAlexNormalizer.scala: new `externalIds` step that reads OpenAlex `ids`.
  - Every key except `doi` and `openalex` (those have their own fields) goes through `WorkExternalId.normalize`. Values may be strings or whole numbers.
  - The result is written to `WorkRecord.externalIds` via `ExternalId.canonical`.
  - A value that does not normalize, or an ID type core does not allow (outside the grammar, or reserved such as `omid`), becomes a counted value reject: INVALID_EXTERNAL_ID, recordRetained=true, counter `openalex.INVALID_IDENTIFIER`. Nothing is dropped silently.
- main/scala/scholarchain/hadoop/mr/JobSupport.scala: `ConfKeys.write` now takes core `HadoopConfig`.
- Import-only changes (now point at core `scholarchain.core.model`):
  - jobs/NormalizeJob.scala
  - sources/Normalized.scala, CrossrefNormalizer.scala, OrcidNormalizer.scala, OpenCitationsNormalizer.scala
  - features/MatchFeatures.scala
- test/scala/scholarchain/hadoop/TestSupport.scala: uses core HadoopConfig.
- test/scala/scholarchain/hadoop/sources/SourceNormalizerSuite.scala: 2 new feature tests.
  - (a) Real sample W2635008134 comes out as `work-v2` with `externalIds=[mag:2635008134]`, is valid, and its JSON contains the exact `externalIds` array.
  - (b) Synthetic record:
    - pmid from a PubMed URL normalizes to `12345678`.
    - pmcid from a lowercase PMC URL normalizes to `PMC998877`.
    - Numeric mag `42` normalizes to `"42"`.
    - The result is in canonical order.
    - `bad_type` and reserved `omid` become valid INVALID_EXTERNAL_ID rejects with the record kept.
    - A bad pmid gives empty externalIds plus a reject.
- test/scala/scholarchain/hadoop/features/FeaturesAndIdentifiersSuite.scala: the candidate-ID test now uses the core API.
  - `idOf` returns `Right` and does not depend on argument order.
  - It changes with the blocking policy, and a self-pair is `Left`.
  - `create` orders and deduplicates blockKeys and passes the core validator.
- test/scala/scholarchain/hadoop/pipeline/PipelineIntegrationSuite.scala: new `validateAllOutputs` helper, used in both LocalJobRunner tests.
  - It reads graph-export-manifest.json and decodes every listed dataset with `CoreJson.decode` and the validator for the schema version the manifest declares.
  - It also decodes rejects (core RejectRecord) and the normalize and teams conflicts.
  - An unknown schema version fails the test.
  - New assertions: all works are work-v2; exactly the two OpenAlex works W2635008134 and W973186634 carry `mag` externalIds; every `abstractTextRef` resolves to a written WorkAbstract.
- Deleted:
  - main/scala/scholarchain/hadoop/config/HadoopJobConfig.scala (and its now-empty directory)
  - test/.../config/HadoopJobConfigSuite.scala (replaced by LocalConfigSuite)
  - There is no longer a config schema in hadoop.

COMMANDS RUN:
- `sbt hadoop/Test/compile`. The first attempt failed on an unused `IdOrdering` import in CandidateJobs, which I removed.
- `sbt hadoop/scalafmtAll hadoop/test`. 1 failure: my new test pointed at the wrong sample file (the mag work is in snapshot-2026-10-14-works-sample.jsonl). I fixed the path, and `hadoop/testOnly ...SourceNormalizerSuite` then passed 10/10.
- Local bounded run, twice, with SCHOLARCHAIN_HADOOP_INPUT_ROOT=<repo>/datasets/samples, SCHOLARCHAIN_HADOOP_OUTPUT_ROOT=<scratchpad>/r2-out, and SCHOLARCHAIN_DBLP_DTD_DIR=~/.cache/scholarchain/datasets/dblp/snapshot_date=2026-10-03 (the real cached dblp-2023-06-28.dtd):
  `sbt "hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=local -D fs.defaultFS=file:/// --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version $(git rev-parse HEAD) --attempt 1"`
  - Both exited 0. All 5 stages printed `RAN`, `[success] Total time: 30 s` and `28 s`.
  - `--code-version` resolved to f212c958cd5be743a5edc89829c559f6ac0b8555.
  - Between the runs, run 1's tree was moved to <scratchpad>/r2-run1, so run 2 started from nothing with identical config strings.
- `find . -type f ! -name '*.crc' | sort | xargs sha256sum` on both trees, then `diff`.
- `sbt check`.
- One shell heredoc was blocked by guard-dangerous.sh as "secret access". It was a python edit script containing Scala code, so this looks like the false positive domain-engineer already reported. I did not retry it in any form and made those two edits with the Edit tool.

TEST RESULTS (`sbt check`, exit=0, output observed):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175
[info] Passed: Total 53, Failed 0, Errors 0, Passed 53
[success] Total time: 86 s (0:01:26.0), completed Oct 22, 2026, 12:31:54 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```
The two 175 lines are core (Scala 3 and 2.12); 53 is hadoop.

| Suite | Tests |
|---|---|
| LocalConfigSuite | 3 |
| PairExpansionSuite | 6 |
| SourceNormalizerSuite | 10 (+2 externalIds) |
| FeaturesAndIdentifiersSuite | 4 |
| PipelineIntegrationSuite | 3 |
| DblpRecordBoundarySuite | 8 |
| KeysAndTextSuite | 7 |
| DblpParseNormalizeSuite | 12 |

VALIDATION RESULTS:
- Determinism:
  - Run 1 and run 2 have the same runId, `run-632eeb0b1d07c4e0950440d04f87590c0816efbe35b9d99bdbc335439bdf7c92`.
  - Both trees have 74 files, and `diff` of the per-file sha256 lists printed IDENTICAL. The comparison includes run-manifest.json, graph-export-manifest.json, every part file, and every report, pipeline-report.json among them.
  - The sha256 of the sorted checksum list is `7d5af90182a96c27ce1df776791bee0360da8da3821515623bc293805851ca05` for both runs.
- Contracts:
  - All 42 written works are `work-v2`.
  - externalIds: W973186634 → mag:973186634 and W2635008134 → mag:2635008134. The samples contain no pmid or pmcid; the unit test covers those.
  - The integration suite decodes every exported dataset with the core validators, including the promoted types: ResearcherProfileEvidence, CitationLink, WorkAbstract, ExactIdGroup, MatchCandidate and RejectRecord.
- Job graph (unchanged from round 1): 5 real MapReduce jobs.
  ```
  raw -> [1 normalize] -works-> [2 identifiers] <- profiles, citations
                       -works-> [3 blocking] -drafts-> [4 candidates]
                       -works-> [5 teams]
  ```
- Key-value contracts (unchanged): shuffle key is Text `<group>\u0000<sort>`; partitioning and grouping use `<group>`; sorting is byte order, which equals IdOrdering. Values are JSON Text. Reducers write NullWritable/JSON lines through MultipleOutputs.

  | Job | Group key | Sort key / value |
  |---|---|---|
  | normalize | `work\t<workId>`, `venue\|institution\|topic\t<id>`, `profile\|citation\|abstract\t<record key>`, `reject\t<src>\|<file>\|<locator>` | — |
  | identifiers | `<idKey>`, now built by core `ExactIdGroup.keyOf` | sort `<member ref>`; value core IdMember |
  | blocking | `<blockKey>` | value BlockMember |
  | candidates | `<kind>\|<keyA>\|<keyB>` | sort `<blockKey>`; output core MatchCandidate via `create` |
  | teams | `<workId>` | sort `<source>\|<srid>` |

- Partition counts: policy `partition-sha256-v1` (first 4 bytes of SHA-256 of the group key, mod reducers). Reducers per job: normalize 4, identifiers 2, blocking 4, candidates 2, teams 4.
- Part files per exported dataset:
  - works 4, author-mentions 4, venues 4, institutions 4, topics 4
  - profiles 3, citations 4
  - teams 4, authorships 4, pairs 4
  - id-groups 2, match-candidates 2
  - abstracts 0, oversize-teams 0, oversize-blocks 0 (all three LazyOutputFormat; no records in the samples)

COUNTERS AND REJECTS (run-632eeb0b..., same in both runs and same as round 1):

| Stage | Counters |
|---|---|
| normalize | dblp INPUT 30 / ACCEPTED 21 / REJECTED 9 (UNSUPPORTED_RECORD 6, MISSING_REQUIRED_FIELD 3), INVALID_IDENTIFIER 1 |
| | openalex INPUT 19 / ACCEPTED 19 |
| | crossref INPUT 11 / ACCEPTED 11 |
| | orcid INPUT 7 / ACCEPTED 5 / REJECTED 2 (MISSING_REQUIRED_FIELD 1, UNSUPPORTED_RECORD 1) |
| | opencitations INPUT 134 / ACCEPTED 134, INVALID_IDENTIFIER 2 |
| | venue.DUPLICATE 30, institution.DUPLICATE 5, topic.DUPLICATE 1 |
| | written: works 42, mentions 85, venues 12, institutions 12, topics 32, profiles 7, citations 134, rejects 14 |
| identifiers | INPUT 183, GROUPS 23, SINGLETON_KEY 477, REPEATED_MEMBER 387, DUPLICATE 0, CONFLICT 0 |
| blocking | INPUT 42, BLOCKS 102, SINGLETON_BLOCK 47, CANDIDATE_DRAFTS 163, EXACT_ID_PAIR_SKIPPED 27, OVERSIZE_BLOCK 0 |
| candidates | INPUT 163, DUPLICATE 77, RESEARCHER.MATCH_CANDIDATES 86 |
| teams | INPUT 42, SKIPPED_NON_TEAM_SOURCE 21, TEAMS 21, AUTHORSHIPS 47, EMITTED_PAIR 92, LARGE_AUTHOR_TEAM 1, OVERSIZE_AUTHOR_TEAM 0, SINGLE_AUTHOR_TEAM 12; sizes 1:12, 2:4, 3-5:4, 11-20:1 |

- Rejects: 14 lines of reject-record-v1, all core-valid.
  - dblp: UNSUPPORTED_RECORD_TYPE 6, NO_AUTHORS 2, MISSING_YEAR 1, INVALID_ORCID 1 (record retained)
  - opencitations: IDENTIFIER_CONFLICT 2 (record retained)
  - orcid: ORCID_ERROR_DOCUMENT 1, MISSING_NAME 1
- Conflicts: normalize 0, teams 0.
- Maximum observed team size: 12 (doi:10.5555/scholarchain-synthetic.0004).
- Largest pair expansion: 66, the same work; the largest potential expansion is also 66.
- Largest blocking group: 7 (R|ilsa|v); the largest expanded block is 7. Largest exact-ID group: 6 (orcid:0000-0000-0000-001X).
- Edge fixture (integration suite, still asserted): OVERSIZE_AUTHOR_TEAM 1 (120 authors, 7,140 pairs not expanded), oversize block R|wang|w of 60, and 1 conflict plus 1 duplicate source record. All are now also decoded with the core and hadoop validators.
- The round-1 22k-record dblp head run was not repeated this round. Its round-1 figures are a team of 29, a pair expansion of 406 and an oversize block of 69.

OUTPUT PATHS:
- Run 2: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r2-out/run=run-632eeb0b1d07c4e0950440d04f87590c0816efbe35b9d99bdbc335439bdf7c92/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20/
- Run 1 (moved aside): the same relative path under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r2-run1/
- Logs:
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r2-run1.log
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r2-run2.log
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r2-check.log
- Checksum lists:
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r2-run1.sha
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r2-out.sha
- Layout: `<outputRoot>/run=<runId>/snapshot=<tag>/` containing:
  - run-manifest.json
  - `{normalize,identifiers,blocking,candidates,teams}/<dataset>/part-r-NNNNN` and `_SUCCESS`
  - reports/<stage>-counters.json and reports/pipeline-report.json
  - graph-export-manifest.json (works schemaVersion is now `work-v2`)

ASSUMPTIONS:
- I treat any OpenAlex `ids` key other than `doi` and `openalex` as a work external ID and send it to core `WorkExternalId`. Today that means pmid, pmcid and mag. A type core rejects (reserved, or outside the grammar) becomes a value reject rather than being dropped.
- The ORCID and Crossref normalizers carry no external work IDs. The work order only asked for OpenAlex, and their samples have no such fields.

RISKS:
- The tree is dirty and HEAD is f212c958, so the run ID is tied to a commit that does not contain this code; the round-1 run-ID caveat still holds.
- The OpenAlex work normalizer keeps a round-1 behaviour: a derived Venue, Institution, Topic or WorkAbstract that fails its validator is filtered out (`filter(Validator.isValid)`) without a reject or counter. It has never fired on the samples or the 22k run, and the integration suite would not detect it. Making these counted rejects is a candidate follow-up for code review.
- The samples have no abstracts, pmid or pmcid, so these paths are covered by unit tests only.
- The guard-dangerous false positive on heredocs that contain Scala code (factory-engineer may want to look at the pattern).

MANUAL ACTION REQUIRED:
- Human: same as round 1. Approve the bounded-run thresholds, the subset, and the crossref snapshot date; confirm the work-v2 bump.
- infra-engineer (Phase 13): scripts/run-bounded-pipeline.sh --local can now wrap the `sbt "hadoop/runMain ..."` command above. It needs the three SCHOLARCHAIN_* variables and a full 40-hex `--code-version`.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer verdict on the modules/hadoop diff (together with the modules/core diff), test-engineer adversarial cases under tests/**, an EMR sample run through infra-engineer and deploy-engineer, and human ratification.

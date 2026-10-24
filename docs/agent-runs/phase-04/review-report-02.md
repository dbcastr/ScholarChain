# Phase 04 review report: code-reviewer, round 2 (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 04 code review, round 2 (docs/agent-runs/phase-04/prompt.md). This re-reviews the repairs in repair-03.md for round-1 findings 1-4 and ruling (c), using agent-report-06.md, agent-report-06b.md, agent-report-domain-03.md, agent-report-build-03.md and test-report-04.md as evidence.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `find <repo> -newer .claude/.last-test-run -type f`, excluding target, .git, .bsp, .metals and .bloop. Only two files are newer: docs/agent-runs/phase-04/test-report-04.md and repair-03.md. No source, test, build or config file is newer than the passing marker (2026-10-22 10:46:28).
- `git status --porcelain --untracked-files=all`.
- rg and grep over modules/hadoop, modules/core, project/ and tests/.
- Read PipelineDriver, NormalizeJob, TeamJob, IdentifierJob, CandidateJobs, HadoopRecords, DblpXml, DblpNormalizer, OrcidNormalizer, core HadoopConfig, Candidates and Bibliographic, BuildPolicy, PipelineIntegrationSuite, RejectIndexSuite and RepeatedRejectFixtures.
- grep and head over the r6/out-a outputs: works part files, graph-export-manifest.json, reports/pipeline-report.json.
- `diff r6/a.sums r6/b.sums`: identical, 74 lines.
- The hook blocked several patterns that contained `|`, `(`, `[]` or `>`. I reran them as plain rg -F or with the Read tool and did not retry blocked variants.
TEST RESULTS: Not run; the reviewer is read-only. I cite the final sbt check from test-report-04.md and repair-03.md, which exited 0 with markTestRun touched: core 185/185 on both Scala versions, hadoop 101/101, adversarialTests 135/135, contractTests 3/3. The marker check above shows no source changed after that run.
VALIDATION RESULTS:
- Finding 1 (major), manifest partition keys: RESOLVED.
  - PipelineDriver.scala:465-578 now declares `work\t{source}|{sourceRecordId}` for works and author-mentions, `abstract\t{source}|{sourceRecordId}` and `profile\t{source}|{sourceRecordId}`. These match NormalizeJob.shuffleOf (NormalizeJob.scala:168, 197, 200) exactly. The venue, institution and topic keys match the group part of NormalizeJob.scala:236, and the citation key matches :198.
  - Mentions carry their work's source and sourceRecordId: core Bibliographic.scala:279 enforces `a.source == w.source && a.sourceRecordId == w.sourceRecordId`, and NormalizeJob.scala:575 writes mentions from the work's group.
  - The four teams datasets use `{workId}`, which matches TeamJob.scala:74. exact-id-groups uses `{idKey}`, which matches IdentifierJob.scala:188/232.
  - match-candidates uses `{entityKind}|{a.id}|{a.source}|{a.sourceRecordId}|{b...}`. This matches CandidateJob.pairKey (CandidateJobs.scala:227-231), which orders the sides with the same IdOrdering over CandidateRef.key as MatchCandidate.create (Candidates.scala:26, 83). The written a and b therefore render back to the shuffle key.
  - oversize-blocks uses `{blockKey}`, which matches CandidateJobs.scala:83/123.
  - In r6/out-a, doi:10.1007/978-0-387-31439-6_283 has its crossref and openalex records in normalize/works/part-r-00002 and its dblp record (reference/vision/ShenGCB14) in part-r-00000. That split fits source-record keying, and the manifest in out-a declares that key.
  - PipelineIntegrationSuite.scala:131-151 is an independent check. It has its own template renderer and its own SHA-256 partition function, both written from the spec. It checks every record of every exported dataset (:166-179), requires a multi-source work ID split across part files (:208-214), confirms the old key would misplace records (:219), and checks the abstract key against shuffleOf (:236-241).
- Finding 2 (minor), reject indexing: RESOLVED.
  - dblp: DblpXml.scala:220-222 records the ordinal of every `<ee>`, including empty ones, and DblpNormalizer.scala:153 emits `ee[i]`. MULTIPLE_DOIS stays `ee` (:163), as ruled.
  - ORCID: OrcidNormalizer.scala:90-96, 115 and 200-207 index `works.external-id[k]` (ordinal among external-id elements inside `works`) and `organization[k]`.
  - The reject reducer uses emitDistinct and counts collapsed copies as reject.DUPLICATE (NormalizeJob.scala:506-507). reject.EMITTED is counted at the only reject emission point (:311).
  - rejectReconciliation (PipelineDriver.scala:606-617) appears in pipeline-report.json. In out-a it shows emitted 14, written 14, duplicatesCollapsed 0, reconciled true.
  - The pins and the code agree on every fixture: RejectFoldingAdversarialSuite expects ee[0] and works.external-id[0], and RepeatedValueRejectAdversarialSuite expects ee[1]/[2], organization[1]/[2] and works.external-id[1]/[2]. The only gap is a wording mismatch in a test comment (finding A below).
- Finding 3 (minor), provenance and sample size: RESOLVED.
  - ConflictRecord (HadoopRecords.scala:24-55) and OversizeBlock (:65-101) carry a validated Provenance.
  - BlockingReducer (CandidateJobs.scala:125-166) keeps the smallest maxSourceRecordIds+1 source record IDs in a TreeSet, so memory stays bounded. It sets sourceRecordIdsCapped and the OVERSIZE_BLOCK_PROVENANCE_CAPPED counter, and reads the sample size from config (:107, :155).
  - Core HadoopConfig.scala:95-102 and 326-354 make `hadoop.blocking.oversizeSampleMembers` required, with no default, and enforce 1..maxBlockSize at that path. ConfigSuite.scala:273-286 and LocalConfigSuite.scala:43-46 test this.
  - PendingConfig and the TEMPORARY default are gone from modules/hadoop/src/main. JobSupport.scala:79 reads `c.blocking.oversizeSampleMembers`.
  - PipelineIntegrationSuite.scala:467 and 551-552 use a value of 7 to show the value comes from config. Lines 494-506 and 553-569 check the provenance contents.
- Finding 4 (minor), Scaladoc placement: RESOLVED. In BuildPolicy.scala the isAutoScalaLibrary doc and definition are at :243-246, and the checkTestProjectDependencies Scaladoc at :248-255 sits directly above its def at :256.
- Ruling (c), dblpRecordBoundary: MET.
  - PipelineDriver.scala:585-600 writes truncated, oversize, truncatedRecordRejects and maxRecordBytes. The escalation reads "REQUIRED..." when OVERSIZE > 0.
  - The section comes right after runId in pipeline-report.json (:657). The CLI prints it as well (:717-723).
  - The mapper counts come from NormalizeJob.scala:354-355.
  - PipelineIntegrationSuite.scala:593-602 pins the values 1, 1, 2, 8192 and REQUIRED.
- Regressions:
  - Ruling (a) shape change: the only consumers of ConflictRecord and OversizeBlock are typed decoders in modules/hadoop (NormalizeJob, TeamJob, CandidateJobs, PipelineIntegrationSuite) and AdversarialPipelineSuite.scala:22, 506, 566 and 740. All of them compile against the new shape. A repo-wide search, excluding target and agent-runs, finds no other code, schema or dataset file that reads the removed runId, producer or producerVersion fields.
  - Ownership: every changed path is in its owner's territory. build.sbt and project/** belong to build-engineer, modules/core/** to domain-engineer, modules/hadoop/** (including config/) to hadoop-engineer, tests/** to test-engineer, and docs/agent-runs/** to the orchestrator.
  - Hardcoding: none introduced. The sample size, the provenance cap, maxRecordBytes and the reducer counts all come from config. The remaining literals are versioned labels (partition-key-template-v1 and the policy versions).
  - Determinism: the masked checksums of runs a and b are identical (74 files).
VERDICT: APPROVE
FINDINGS: severity | file:line | failure input | expected impact | owning agent
A. minor (non-blocking) | tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/RepeatedRejectFixtures.scala:11 (and test-report-04.md ASSUMPTIONS), against OrcidNormalizer.scala:21-24 and :96 | Failure input: an ORCID summary with a funding `<common:external-id>` before `<activities:works>`, which is the normal ORCID activities order. | The test text defines `works.external-id[k]` as the "ordinal among all external-id elements of the document". The production code counts only external-id elements inside `works`, which fits the path name. For this input the two definitions give different k. No current fixture tells them apart, so all tests pass. Expected impact: a future test written from the comment would fail against correct code, or someone tracing a reject would go to the wrong element. Fix: change the comment to "inside works", or pin a fixture with a non-works external-id. | test-engineer
ASSUMPTIONS:
- I could not recompute SHA-256 partitions myself (no hashing tool is on the read-only allowlist). For finding 1, I rely on the independent per-record test in PipelineIntegrationSuite, which passed in the cited sbt check, plus my own code trace of every shuffle key against the manifest.
- The sbt check counts are taken from the evidence files. The marker timestamp check confirms nothing changed after that run.
RISKS:
- The reject.DUPLICATE counting in NormalizeReducer (NormalizeJob.scala:507) is covered only by a unit test of emitDistinct. No pipeline test produces a collapsed reject: input paths are deduplicated (PipelineDriver.scala:191), and the indexed paths make collapse rare. If someone deleted that counter line, no test would fail. However, rejectReconciliation.reconciled would show false in any run where a collapse happens.
- No sample data has abstracts, so the abstract partition key is checked against the shuffle key function, not against real part files.
- The round-1 risks still apply: maxBlockSize 50 will make many real researcher blocks oversize, hot block keys concentrate shuffle volume, and overlapping inputs quarantine works.
MANUAL ACTION REQUIRED: none from this review. The ruling (c) condition stays in force: the EMR smoke run and full-release runs must report dblpRecordBoundary and escalate any non-zero OVERSIZE count.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator may route minor finding A to test-engineer as a non-blocking follow-up. The human architect then ratifies and commits phase 04.

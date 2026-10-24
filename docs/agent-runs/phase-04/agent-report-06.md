# Phase 04 agent report: hadoop-engineer, round 6, code-review repair (verbatim)

This round stopped partway through because of an API usage limit, then resumed and finished. Its first `sbt check` timed out because of concurrent sbt load. Its final `sbt check` ran alone.

STATUS: BLOCKED-ON
OWNER: hadoop-engineer
WORK ORDER: Phase 04, round 6, code-review repair (docs/agent-runs/phase-04/prompt.md; review-report.md findings 1-3 and rulings (a), (b), (c)). I changed files only under modules/hadoop/**.

Summary: findings 1, 2 and 3 are fixed, each with feature tests. The final `sbt check` exited 0: core 184/184 twice, hadoop 101/101, adversarialTests 135/135, contractTests 3/3, and markTestRun ran. No adversarial test fails. test-engineer's pins already expect the indexed paths. Two bounded runs produced byte-identical masked outputs. The only open item is the oversize-block sample size: it needs a new core HadoopConfig field, which only domain-engineer can add. That is why the status is BLOCKED-ON. All other work is complete.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/sources/RejectIndexSuite.scala (5 tests)

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/hadoop/):
- src/main/scala/scholarchain/hadoop/pipeline/PipelineDriver.scala
  - Finding 1: `graphExport` now returns `ExportDataset` records. Each partitionKey is a `partition-key-template-v1` template that matches the real shuffle key. The manifest gains a `partitionKeySyntax` field.
  - Ruling (c): pipeline-report.json now has a `dblpRecordBoundary` section and a `rejectReconciliation` section, placed directly after runId. The CLI also prints a line `dblp records cut short: truncated=N oversize=N escalation=...`.
- src/main/scala/scholarchain/hadoop/contracts/HadoopRecords.scala
  - ConflictRecord: the `runId`, `producer` and `producerVersion` fields are replaced by `provenance: Provenance`. It is validated with Provenance.check.
  - OversizeBlock: the `runId` field is replaced by `provenance: Provenance`. New field `sourceRecordIdsCapped: Boolean`. New checks on the sample and on the policy version.
- src/main/scala/scholarchain/hadoop/jobs/NormalizeJob.scala
  - Reject reducer: uses the new `NormalizeJob.emitDistinct` and counts collapsed copies as `reject.DUPLICATE`.
  - New mapper counters: `reject.EMITTED`, `dblp.RECORD_TRUNCATED` and `dblp.RECORD_OVERSIZE`.
  - Conflict records now carry the version's own sources, source record IDs (capped) and contentHash.
- src/main/scala/scholarchain/hadoop/jobs/TeamJob.scala: team conflicts carry the work's provenance (its sources, the sourceRecordId and the contentHash).
- src/main/scala/scholarchain/hadoop/jobs/CandidateJobs.scala
  - OversizeBlock is built with provenance: the datasets and snapshots of all members, and the smallest maxSourceRecordIds source record IDs. Memory stays bounded. When the cap applies, the record sets the flag and the counter `OVERSIZE_BLOCK_PROVENANCE_CAPPED` is incremented.
  - The sample size is read from configuration.
  - New `CandidateJob.pairKey` builds the candidate key with the two sides in canonical order, so the key can be recomputed from the written MatchCandidate.
- src/main/scala/scholarchain/hadoop/mr/JobSupport.scala: new `PendingConfig.OversizeSampleMembers = 20`, marked TEMPORARY with BLOCKED-ON domain-engineer. New key `ConfKeys.OversizeSampleMembers`, which the driver sets.
- src/main/scala/scholarchain/hadoop/dblp/DblpXml.scala: new `DblpEe(ordinal, value)`. The ordinal is the 0-based position among all `<ee>` children, counting empty ones.
- src/main/scala/scholarchain/hadoop/dblp/DblpNormalizer.scala: INVALID_DOI path is now `ee[<ordinal>]`. MULTIPLE_DOIS stays `ee`.
- src/main/scala/scholarchain/hadoop/sources/OrcidNormalizer.scala
  - INVALID_DOI path is `works.external-id[k]`. k is the 0-based ordinal among all `external-id` elements inside `works`, in document order, counting every type and relationship.
  - INVALID_ROR path is `organization[k]`. k is the 0-based ordinal of the enclosing `organization` element among all organization elements, recorded during parsing.
- src/test/scala/scholarchain/hadoop/pipeline/PipelineIntegrationSuite.scala: a new graph-export partition-key test, and edge-case extensions (details under VALIDATION RESULTS).
- src/test/scala/scholarchain/hadoop/dblp/DblpParseNormalizeSuite.scala:85 and DblpRound4Suite.scala:105: my own pins moved to `DblpEe(0, ...)` and `ee[0]`.

COMMANDS RUN:
- A heredoc edit was blocked by guard-dangerous ("secret-file policy"). It was a false positive on Scala text. I did not retry it as a shell variant and made those edits with the Edit tool.
- Mutation check on finding 1: I put back the old works key `work\t{workId}`. The new partition-key test failed (PipelineIntegrationSuite.scala:175). I restored the file from the scratchpad backup and confirmed the old key was gone.
- First `sbt -batch check` (log check-r6.log): exit 1.
  - DblpRecordBoundarySuite timed out after 4473 s. This was CPU contention from other agents' parallel sbt runs.
  - DblpRound4Suite:106 failed on my own stale `"ee"` pin.
  - adversarialTests passed 135/135 in that run.
- Process cleanup: `ps` showed one leftover sbt 2 server (pid 1571035, cwd is the repo, started 08:13 at my first sbt call). I stopped it with `sbt --client shutdown`. No other sbt or pipeline processes of mine were running.
- Fixed the DblpRound4Suite pin.
- `sbt -batch hadoop/scalafmtAll hadoop/scalafmtCheckAll "hadoop/testOnly RejectIndexSuite DblpRound4Suite DblpParseNormalizeSuite PipelineIntegrationSuite"`: formatted 1 file; 25/25 passed.
- Final `sbt -batch check`: one process, no other sbt running, exit 0. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/check-r6b.log
- Bounded runs a and b, run one after the other: `sbt -batch "hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version <HEAD sha> --attempt 1"`. Inputs: SCHOLARCHAIN_HADOOP_INPUT_ROOT=datasets/samples and SCHOLARCHAIN_DBLP_DTD_DIR set to the test-resources dtd directory. Both exited 0.

TEST RESULTS (final sbt check, exact filtered output):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 295 s (0:04:55.0), completed Oct 22, 2026, 10:29:02 AM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```

| Project | Passed / total | Notes |
|---|---|---|
| core | 184/184 | |
| core2_12 | 184/184 | |
| hadoop | 101/101 | 95 before, plus 6 new tests |
| adversarialTests | 135/135 | |
| contractTests | 3/3 | |

Adversarial pins: none fail.
- RejectFoldingAdversarialSuite already expects `ee[0]` (line 114) and `works.external-id[0]`.
- RepeatedValueRejectAdversarialSuite (test-engineer's) asserts that no bare `ee`, `works.external-id` or `organization` paths remain, and it passes.
- Both sides use the same 0-based ordinal semantics.

VALIDATION RESULTS:
- Finding 1, graph-export manifest keys:
  - The new test renders each manifest partitionKey against every record of every export. It uses its own template interpreter and its own SHA-256 partition function, written from the spec rather than the job code. It asserts the result names the record's part-r file.
  - It also checks that the samples contain a multi-source workId split across part files.
  - It checks that the old key `work\t<workId>` would misplace at least one record.
  - It checks that mentions sit in their work's part file.
  - The abstract key, which has no sample data, is checked against `NormalizeJob.shuffleOf`.
  - The edge-case run also passes the same per-record check, which covers oversize-blocks and oversize-teams.
- Finding 2, reject indexing and collapse:
  - RejectIndexSuite covers: dblp `ee[2]`/`ee[4]`, where an empty and a non-DOI `<ee>` still count toward the ordinal; dblp MULTIPLE_DOIS staying unindexed; ORCID `works.external-id[0]`/`[2]`; ORCID `organization[1]`/`[3]`; and an `emitDistinct` collapse count.
  - In every case the two rejects are distinct bytes and INVALID_IDENTIFIER = 2.
  - Edge run: the same bad DOI twice gives `ee[0]` and `ee[1]`, with reject.EMITTED = written.rejects = 5.
- Finding 3, provenance and sample size:
  - Edge run with maxSourceRecordIds set to 50: the R|wang|w oversize block has sources dblp/2026-10-03, its 60 source record IDs are capped to the canonical first 50 with the flag set, the sample has 20 entries (the temporary default), and the producer is hadoop.blocking.
  - The giant block is not capped.
  - Normalize conflicts carry the version's own srid and contentHash. The team conflict carries journals/edge/DupB.
- Ruling (c): the edge run with maxRecordBytes set to 8192 reports truncatedRecords 1, oversizeRecords 1, truncatedRecordRejects 2, and an escalation line starting "REQUIRED".
- Determinism: runs a and b produced identical masked checksums for all 74 output files. The masking replaces the run ID, the output root and configHash.
- Sample outputs compared with round 5 (out-c): every data part file is byte-identical after masking. Only three files changed:
  1. graph-export-manifest.json: the new `partitionKeySyntax` field and the corrected keys (listed below).
  2. reports/normalize-counters.json: the new counter `reject.EMITTED` = 14.
  3. reports/pipeline-report.json: the new sections `dblpRecordBoundary` {truncatedRecords 0, oversizeRecords 0, truncatedRecordRejects 0, maxRecordBytes 1048576, escalation "none"} and `rejectReconciliation` {emitted 14, written 14, duplicatesCollapsed 0, reconciled true}.
  - The samples have no conflicts, oversize blocks or repeated bad values, so the record-shape changes do not show up in the sample data.
  - Match-candidate partitioning is unchanged. Drafts were already in canonical order; `pairKey` now guarantees it.
- Manifest partition keys now (tab = U+0009):
  - works and author-mentions: `work\t{source}|{sourceRecordId}`
  - venues: `venue\t{venueId}`
  - institutions: `institution\t{institutionId}`
  - topics: `topic\t{topicId}`
  - profiles: `profile\t{source}|{sourceRecordId}`
  - citations: `citation\t{oci}`
  - abstracts: `abstract\t{source}|{sourceRecordId}`
  - teams, authorships, pairs and oversize-teams: `{workId}`
  - exact-id-groups: `{idKey}`
  - match-candidates: `{entityKind}|{a.id}|{a.source}|{a.sourceRecordId}|{b.id}|{b.source}|{b.sourceRecordId}`
  - oversize-blocks: `{blockKey}`

COUNTERS AND REJECTS (samples, run a): same as round 5, plus normalize `reject.EMITTED` 14.
- dblp: INPUT 30, ACCEPTED 21, REJECTED 9, INVALID_IDENTIFIER 1
- written: works 42, rejects 14
- teams: TEAMS 21, EMITTED_PAIR 92
- dblp records cut short: truncated 0, oversize 0
- Stats: maxTeamSize 12 and largestPairExpansion 66 (doi:10.5555/scholarchain-synthetic.0004); largestBlock 7 (R|ilsa|v); largestIdGroup 6 (orcid:0000-0000-0000-001X)

OUTPUT PATHS (all under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/):
- Run a: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/out-a/run=run-5601e49b314f46ac63267124b96574c597fa304553a05ce972a25525225594c2/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20/
- Run b: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/out-b/run=run-68b31ad876881bd167e007f60db19f8da75affee5dceab0f264c8ff932f84c18/ (same snapshot directory)
- Masked checksums: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/a.sums, /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/b.sums, /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/r5c.sums
- Run logs: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/run-a.log, /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r6/run-b.log
- The run IDs differ because the output root is part of the config hash. That is expected and is why the masking replaces it.

ASSUMPTIONS:
- ConflictRecord and OversizeBlock change shape while keeping their `-v1` labels, per ruling (a) (labels freeze at this phase's commit). The top-level runId/producer fields are dropped because provenance now carries them. No test in tests/** reads those fields.
- OversizeBlock provenance uses the members' source record IDs as `sourceRecordIds` and `blockingPolicyVersion` as `producerVersion`.
- A `disambiguated-organization` outside any `organization` element (not valid ORCID) gets the unindexed path `disambiguated-organization` rather than being dropped.

RISKS:
- `PendingConfig.OversizeSampleMembers` is outside the config hash. A change to it is covered only by the code version in the run ID.
- The samples have no abstracts, so the abstract partitionKey is checked only against the shuffle key function, not against real part files.
- The first sbt check failed by timeout under CPU contention from other agents' runs, and DblpRecordBoundarySuite is sensitive to load. The final check ran alone and passed in 295 s.

MANUAL ACTION REQUIRED: Route the field request below to domain-engineer. After core adds the field, hadoop-engineer replaces `PendingConfig` with a one-line change in `ConfKeys.write` and adds the key to hadoop-local-bounded.yaml.

BLOCKED-ON OWNER: domain-engineer

BLOCKED-ON EVIDENCE: The oversize-block sample size must come from the core-owned HadoopConfig (review finding 3). Requested field:
- Scala: `HadoopBlockingConfig.oversizeSampleMembers: Int`
- YAML: `hadoop.blocking.oversizeSampleMembers`, required, no default
- Validation: integer with `1 <= value <= hadoop.blocking.maxBlockSize`; the error is reported at that path
- Add it to the example config scholarchain-config-v1.example.yaml and to ConfigSuite.

Until then, modules/hadoop/src/main/scala/scholarchain/hadoop/mr/JobSupport.scala `PendingConfig.OversizeSampleMembers = 20` is a clearly marked TEMPORARY default. Tasks already read the value from the job configuration key `scholarchain.blocking.oversizeSampleMembers`.

NEXT GATE: domain-engineer adds the field; hadoop-engineer then switches to it. code-reviewer re-reviews the round 6 repair diff (findings 1-3 and ruling (c)). Deterministic output checks are done (runs a and b identical).

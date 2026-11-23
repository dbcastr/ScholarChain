# Phase 15 agent report 20: hadoop-engineer, work order 08 (H-1, combined ORCID splits)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report.

Orchestrator note: the BLOCKED-ON status concerns only the repository gate. storage-engineer and entity-resolution-engineer were editing their modules at the same time (work orders 09 and 10). The gate is rerun after the round.

STATUS: BLOCKED-ON
OWNER: hadoop-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-08-hadoop.md (H-1: combine the per-iD ORCID files into bounded splits; check how dblp splits; partition advice for experiment B)

**Summary.** H-1 is implemented and tested inside modules/hadoop. The new ORCID path gives normalize output byte-identical to the old one-file-per-task path, in a number of map tasks bounded by bytes. All 125 hadoop tests pass and the hadoop format check passes. But `sbt check` has not passed. I ran it 5 times between 15:44 and 15:59, and every run stopped at the format check on 3 files outside modules/hadoop that other agents are editing. So the cross-module tests, including the adversarial Hadoop pipeline tests, did not run. The work is complete from my side; only the repository gate is waiting.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/io/CombineWholeFileInputFormat.scala
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/io/CombineWholeFileInputFormatSuite.scala
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/dblp/DblpSplitSizeSuite.scala

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/jobs/NormalizeJob.scala
  - `Inputs` gains `orcidGlobs: Vector[Path]`.
  - `configure` registers ORCID through `CombineWholeFileInputFormat.register` instead of one `addInputPath` per file.
  - `OrcidMapper.setup` counts `orcid.INPUT_SPLITS`.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/pipeline/PipelineDriver.scala: `expandInputs` also fills `orcidGlobs` (snapshot prefix + each configured glob). The existing expansion and all its checks are unchanged.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/io/WholeFileInputFormat.scala: doc only. It is kept as the per-file reference the tests compare against.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/pipeline/PipelineIntegrationSuite.scala: added an assertion that `orcid.INPUT_SPLITS` is 1. The 7 sample files across 2 globs now run in one map task, not 7.

**How H-1 works** (format `combine-whole-file-v1`):
- **Records:** it extends `CombineFileInputFormat[Text, BytesWritable]` with files never split. It delivers one record per file, keyed by the file path with the whole file's bytes, so `JobWiring.relativeName`, provenance and `OrcidMapper` behave as before.
- **Registration:** one `MultipleInputs` entry per configured glob. 45 files give 1 entry; at 50K, 1 entry instead of 25-65k.
- **File pin:** the driver still expands and validates every glob: no empty glob, every file under its snapshot prefix. `register` then records the validated file set in the job configuration as `<count>:<sha256 of sorted qualified paths>` (key `scholarchain.wholeFile.pin`). At submission the format expands the globs the same way (files only, distinct, sorted) and fails the job before any task runs if the set differs or there is no pin. A glob containing `,` or `;` is refused, because MultipleInputs cannot carry those characters.
- **Split bound:** every split except the last holds at least `maxSplitBytes`, so N files totalling T bytes give at most max(1, ceil(T / maxSplit)) splits.
  - Choice: a documented constant, `DefaultMaxSplitBytes = 64 MiB`, with an optional Hadoop `-D scholarchain.wholeFile.maxSplitBytes=<bytes>` override. I did not return BLOCKED-ON domain-engineer.
  - Why: the bound only affects performance. The parity test shows normalize output does not depend on how files are grouped into splits, so the value does not belong in the run-ID config hash.
  - Optional later step: if the human wants it in the config contract, domain-engineer could add `hadoop.mapreduce.wholeFileMaxSplitBytes` (positive Long, bytes, required, suggested 67108864). It is not needed now.
- **Locked records:** `error:error` documents still reach `OrcidNormalizer` and become ORCID_ERROR_DOCUMENT rejects, counted as `orcid.UNSUPPORTED_RECORD` and `orcid.REJECTED`.
- **Other inputs:** dblp, OpenAlex, Crossref and OpenCitations are unchanged.

COMMANDS RUN:
- `sbt -batch "hadoop/testOnly scholarchain.hadoop.io.CombineWholeFileInputFormatSuite scholarchain.hadoop.dblp.DblpSplitSizeSuite"`: 9 passed, 0 failed.
- `sbt -batch "hadoop/scalafmtCheckAll" "hadoop/test"`: exit 0, "Passed: Total 125, Failed 0, Errors 0, Passed 125".
- `sbt check`, 5 runs (15:44, 15:48, 15:52, 15:55, 15:59): all exit 1 on the format check of other modules. Exact output of the last run:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[success] Total time: 0 s, completed Nov 22, 2026, 3:59:29 PM
[info] scalafmt: Checking 4 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[success] Total time: 10 s, completed Nov 22, 2026, 3:59:39 PM
[warn] scalafmt: /home/daniel/Projects/ScholarChain/modules/entity-resolution: 1 files aren't formatted properly:
[warn] src/test/scala/scholarchain/er/scale/ScaleWorld.scala
[warn] scalafmt: /home/daniel/Projects/ScholarChain/modules/entity-resolution: 1 files aren't formatted properly:
[warn] src/main/scala/scholarchain/er/resolve/Resolver.scala
[warn] scalafmt: /home/daniel/Projects/ScholarChain/modules/storage: 1 files aren't formatted properly:
[warn] src/main/scala/scholarchain/storage/dynamodb/DynamoStore.scala
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain/modules/storage)...
[error] scalafmt: 1 files must be formatted (/home/daniel/Projects/ScholarChain/modules/entity-resolution)
[error] scalafmt: 1 files must be formatted (/home/daniel/Projects/ScholarChain/modules/entity-resolution)
[error] scalafmt: 1 files must be formatted (/home/daniel/Projects/ScholarChain/modules/storage)
[error] (entityResolution / Test / scalafmtCheck) scalafmt: 1 files must be formatted (/home/daniel/Projects/ScholarChain/modules/entity-resolution)
[error] (entityResolution / Compile / scalafmtCheck) scalafmt: 1 files must be formatted (/home/daniel/Projects/ScholarChain/modules/entity-resolution)
[error] (storage / Compile / scalafmtCheck) scalafmt: 1 files must be formatted (/home/daniel/Projects/ScholarChain/modules/storage)
[error] Total time: 2 s, completed Nov 22, 2026, 3:59:41 PM
```
- `sbt -batch "adversarialTests/testOnly scholarchain.adversarial.hadoop.*"`: exit 1. It failed to compile storage: `ResearcherNameIndexLoader.scala:243/245 "Reference to max is ambiguous"` (storage-engineer's in-progress file), so the adversarial Hadoop suites did not run.

TEST RESULTS:
- hadoop module: 125/125 passed. That includes `CombineWholeFileInputFormatSuite` (6), `DblpSplitSizeSuite` (3), `PipelineIntegrationSuite` (4) and `RawLayoutPipelineSuite` (5).
- `CombineWholeFileInputFormatSuite` fixture: per-iD layout `orcid/snapshot_date=<s>/subset-v2-10k/<last3>/<iD>.xml` with 40 valid records of varied size, 3 locked `error:error` documents, 1 malformed file and 1 empty file. Two decoy files the glob must not match are never read. Its tests check:
  - **Split bound:** with a 16 KiB bound, the split count is at most ceil(T/max) and is between 2 and N-1. Every split but one reaches the bound, no file is cut, and each file is read exactly once with its exact bytes, keyed by its path. The 64 MiB default gives 1 split.
  - **Registration and pin:** `NormalizeJob.configure` writes exactly 1 MultipleInputs entry for 45 files. A file added after validation fails `getSplits` ("changed after validation"), an unpinned job fails ("no file pin"), and globs without files are refused.
  - **Byte-identical output:** the real normalize job (LocalJobRunner, 3 reducers) gives byte-identical files, including the empty one, compared with the old per-file `WholeFileInputFormat` wiring. Every counter except `orcid.INPUT_SPLITS` is equal. Splits went from 45 to at most ceil(T / 24 KiB).
  - **Locked records:** the 3 rejects carry the right iDs, `orcid.UNSUPPORTED_RECORD`=3 and `orcid.REJECTED`=5 (3 locked + malformed + empty). Nothing is dropped.
  - **Names and provenance:** reject `inputFile` equals `orcid/snapshot_date=2025-10-20/subset-v2-10k/<last3>/<iD>.xml` with locator `file`, snapshot and run ID. Each profile's provenance has sources [orcid 2025-10-20], sourceRecordIds [iD] and the run ID.
  - **Driver end-to-end:** `PipelineDriver.run` registers the configured glob: `orcid.INPUT_SPLITS`=1, INPUT_RECORDS=45, `written.profiles`=40.
- These tests would fail under the old wiring: it gives 45 or 7 splits and 45 registry entries where the tests expect at most ceil(T/max), 1 and 1.

VALIDATION RESULTS:
- Determinism: the parity test compares two different split layouts (45 single-file splits against several combined ones) and gets byte-identical output. The existing determinism and idempotency checks in `PipelineIntegrationSuite` pass.
- **dblp split check (item 5), answered by a test:** `DblpSplitSizeSuite` uses sparse files, so only `getSplits` runs. `DblpRecordInputFormat` is an uncompressed-splittable `FileInputFormat` (`DblpRecordInputFormat.scala:118-119`), so the split size is the block size unless `split.maxsize` is set. Correct reading at any split boundary is already covered by `DblpRecordBoundarySuite` and `DblpMarkupSuite`.

| Block size | 70 MiB file | 250 MiB file |
|---|---|---|
| 32 MiB (Hadoop and S3A `fs.s3a.block.size` default) | 3 splits | 8 splits |
| 64 MiB | 1 split (10% slop) | 4 splits |
| 128 MiB | 1 split | 2 splits |
| 128 MiB with `split.maxsize` = 32 MiB | 3 splits | 8 splits |
| `.xml.gz` (any size) | 1 split | 1 split |

COUNTERS AND REJECTS:
- New counter `scholarchain.normalize/orcid.INPUT_SPLITS`: ORCID map tasks, one per split. `orcid.INPUT_RECORDS` still counts files.
- Fixture run: INPUT_RECORDS=45, ACCEPTED=40, UNSUPPORTED_RECORD=3, REJECTED=5. `reject.EMITTED` equals `written.rejects`.
- Local samples: `orcid.INPUT_RECORDS`=7, `orcid.REJECTED`=2, INPUT_SPLITS=1.

OUTPUT PATHS: unchanged: `<outputRoot>/run=<runId>/snapshot=<tag>/normalize/<dataset>/part-r-NNNNN`. The run ID is unaffected, because the split bound is not a config value.

ASSUMPTIONS:
- ORCID record XML averages about 15-40 KB; the committed samples are 2-38 KB, average about 15 KB. At the 64 MiB default that is roughly 4-12 ORCID map tasks for 10K and 15-40 for 50K.
- On emr-spark-8.x, `s3://` goes through S3A (`infra/emr/steps/scholarchain-stage.sh:68-70`), so block sizes come from `fs.s3a.block.size`. Whether EMR overrides the Hadoop default of 32M is UNVERIFIED.
- On S3A, `getFileBlockLocations` should give a local "localhost" location without a network call (UNVERIFIED on EMR). The format lists the globs a second time at submission, which at 50K means one more round of S3 LIST calls.

RISKS:
- **dblp parallelism depends on the cluster block size.** If EMR's `fs.s3a.block.size` is 64 or 128 MiB, a 70 MB dblp subset runs in 1 mapper. infra-engineer can check with `hdfs getconf -confKey fs.s3a.block.size`, or pass `-D mapreduce.input.fileinputformat.split.maxsize=33554432` in the stage step. That setting also splits the JSONL inputs and does not change the ORCID format, which sets its own bound. A `.xml.gz` dblp upload is never split, so dataset-engineer should upload it uncompressed.
- **Item 3, reported rather than changed:** OpenAlex, Crossref and dblp are still registered one entry and at least one split per file. At these sizes that only matters if the not-yet-built bulk fetch modes write hundreds or thousands of small JSONL files, for example one per API page. Recommendation to dataset-engineer: write a few JSONL files per entity, each 64 MB or less. If that is not possible, a later H-2 could switch the JSONL inputs to a combining text input format.
- **Pin failures:** if the raw zone changes between validation and submission, the normalize job fails fast. That is intended.

**Partition advice for experiment B** (50K burst run; I did not edit infra/config):
- **Recommended:** `hadoop.partitions` normalize 6, identifiers 3, blocking 6, candidates 6, teams 6.
- **Why:** an m5.xlarge runs about 2 reducers at once under EMR's default container sizes (UNVERIFIED), and managed scaling goes up to 3 instances, so about 6 reducer slots at most. 6 reducers is one wave at full scale and three waves on 1 core node. That leaves YARN work pending, which is what managed scaling reacts to, and keeps each reducer's share of about 0.5-2 GB of shuffle and 1.5-10M candidate pairs moderate.
- **Identifiers** groups only exact IDs and is light, so 3 is enough.
- **If B must differ from A only in input size** (decision-08's "scaling comparison" reading), keep 4/2/4/2/4 on both runs. That is a choice for the orchestrator or human.
- **ORCID map parallelism**, if wanted: `-D scholarchain.wholeFile.maxSplitBytes=33554432` (32 MiB) roughly doubles the ORCID map tasks. That would be an infra-engineer step-script change.

MANUAL ACTION REQUIRED: none from the human for H-1. The orchestrator should rerun `sbt check` once storage-engineer and entity-resolution-engineer have formatted their files and storage compiles again.

BLOCKED-ON OWNER: storage-engineer and entity-resolution-engineer (in-progress files outside modules/hadoop).

BLOCKED-ON EVIDENCE:
- scalafmt fails on `modules/storage/src/main/scala/scholarchain/storage/dynamodb/DynamoStore.scala`, `modules/entity-resolution/src/main/scala/scholarchain/er/resolve/Resolver.scala` and `modules/entity-resolution/src/test/scala/scholarchain/er/scale/ScaleWorld.scala` (output above).
- `modules/storage/src/main/scala/scholarchain/storage/loaders/ResearcherNameIndexLoader.scala:243,245` does not compile ("Reference to max is ambiguous"), which also blocks the adversarial tests.
- I did not touch any of these files.

NEXT GATE: rerun `sbt check` at the repository root once those modules are clean (this also runs the adversarial Hadoop pipeline suites); a local bounded run (`scripts/run-bounded-pipeline.sh --local`) and an EMR sample run with ORCID inputs, checking `orcid.INPUT_SPLITS` and deterministic output; code review.

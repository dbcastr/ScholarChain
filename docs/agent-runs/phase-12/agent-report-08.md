# Phase 12, agent report 08: hadoop-engineer (repair 05 step 4: D2 raw layout in Hadoop)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: hadoop-engineer
WORK ORDER: Phase 12 (reopened), repair 05, step 4. Decision D2: the Hadoop inputs read the canonical raw layout `<inputRoot>/<dataset_id>/snapshot_date=YYYY-MM-DD/`.

SUMMARY:
- The hadoop work is done. All 116 hadoop tests pass, and a local bounded Hadoop run succeeds on the new layout.
- `sbt check` FAILS. The only failing suite is test-engineer's `AdversarialPipelineSuite` (14 tests). Its fixtures are still written in the old layout, and each failure is the new layout check refusing them, as intended.
- So this step is BLOCKED-ON test-engineer for that suite. domain-engineer needs to make a wording-only contract change, which blocks no test.
- No sbt process is left running. No AWS calls were made.

DESIGN CHOSEN: option (A), resolve the paths in hadoop code. The snapshot date has one source of truth, `hadoop.snapshots`. Policy `raw-layout-v1`, in `scholarchain.hadoop.io.RawLayout`:
- **Input root:** `hadoop.inputRoot` is the root of the raw zone.
  - On S3 it must be the bucket root (`s3://<raw-bucket>/`, or `s3a://`). Any key prefix is refused.
  - Locally it is an absolute path. Other schemes (hdfs, https, ...) are refused, and so are a query, a fragment, or a `.`/`..` segment.
- **Snapshot prefix:** each dataset resolves to `<inputRoot>/<dataset_id>/snapshot_date=<hadoop.snapshots[dataset_id]>`.
  - The dataset ID must match the grammar `[a-z][a-z0-9]*` and be one of the manifest's selected IDs (the SourceType wire values).
  - The date must be a real ISO date (`SnapshotDate.isValid`).
- **Globs:** each `hadoop.inputs` glob is relative to that snapshot prefix. A glob is refused if it:
  - is absolute or has a scheme or `:`;
  - has an empty, `.` or `..` segment, or contains `..` anywhere;
  - has a brace (Hadoop alternation could hide `..`), a backslash, whitespace or a control character;
  - has a `snapshot_date=` segment, or starts with a dataset ID (an old-style glob gets a clear error instead of silently doubling the prefix).
- **Expanded files:** every file a glob matches must lie strictly under its snapshot prefix (same scheme, same bucket, path boundary). A glob that matches no file is an error.
- **DTD directory:** `hadoop.dblpDtdDirectory` must name exactly the dblp snapshot prefix. The DOCTYPE system ID must be a plain file name (no `:`, `/`, `..` or brace) and resolve inside that prefix, never over the network. The DTD must exist there.
- **Order of checks:** the layout, the input expansion and the DTD are all checked before anything is written. A refused layout leaves no run directory. Before this change, `run-manifest.json` was written before the inputs were expanded.
- **Provenance:** for each new input file, `NormalizeMapperBase.input` checks that the path relative to the input root starts with `<source>/snapshot_date=<snapshot written on the record>/` and has safe segments below it. On a mismatch it increments `<source>.PROVENANCE_PATH_MISMATCH` and throws, which fails the task and the run.
- `JobWiring.relativeName` now also compares scheme and bucket.
- **Run manifest:** it gains the parameter `rawLayout=raw-layout-v1`. That changes run IDs, deterministically.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/io/RawLayout.scala
- /home/daniel/Projects/ScholarChain/modules/hadoop/local-raw-zone/ - the canonical layout on the local filesystem.
  - It holds only relative symlinks to the committed samples, which stay in `datasets/samples/`, plus the fixture DTD.
  - Snapshot directories: `dblp/snapshot_date=2026-10-03/{samples,er-gold-v1,dblp-2023-06-28.dtd}`, `openalex/snapshot_date=2026-10-14/{samples,er-gold-v1}`, `orcid/snapshot_date=2025-10-20/samples`, `crossref/snapshot_date=2026-10-21/{samples,er-gold-v1}`, `opencitations/snapshot_date=2026-09-08/samples`.
  - It also has a README.md.
  - Nothing under `datasets/**` was moved or edited.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/io/RawLayoutSuite.scala (7 tests)
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/pipeline/RawLayoutPipelineSuite.scala (5 tests)
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/config/LocalRawZoneSuite.scala (3 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/pipeline/PipelineDriver.scala:
  - layout validation runs first, and the inputs and DTD are checked before any write;
  - `expandInputs(conf, cfg)` and `expandInputs(conf, layout)` resolve each glob under its snapshot prefix;
  - new public `resolveDblpDtd`;
  - the `rawLayout` manifest parameter;
  - Scaladoc and CLI doc.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/jobs/NormalizeJob.scala: the mapper provenance and path check, the counter constant `ProvenancePathMismatch`, and `relativeName`.
- /home/daniel/Projects/ScholarChain/modules/hadoop/config/hadoop-local-bounded.yaml and hadoop-local-er-gold.yaml: globs are now relative to the snapshot prefix (for example `samples/*.xml` and `er-gold-v1/*.xml`), and the headers document the layout and the placeholder values.
- Test files: TestSupport.scala (`localRawZone`, `erGoldConfig`, `Snapshots`, `snapshotDir`, `rawZone`, `fixtureDtd`; the default DTD directory is now the dblp snapshot prefix), PipelineIntegrationSuite.scala, LocalConfigSuite.scala, DblpParseNormalizeSuite.scala, DblpRound4Suite.scala, RejectIndexSuite.scala.

COMMANDS RUN:
- `sbt -batch hadoop/Test/compile`: first failed on two test type errors, which I fixed; then passed.
- `sbt -batch "hadoop/testOnly ..."` for the new suites, iterated.
- `sbt -batch hadoop/test`: Passed: Total 116, Failed 0, Errors 0, Passed 116.
- `sbt -batch hadoop/scalafmtAll hadoop/scalafmtCheckAll hadoop/Test/compile`: success.
- Local bounded Hadoop run:
  - `SCHOLARCHAIN_HADOOP_INPUT_ROOT=<repo>/modules/hadoop/local-raw-zone SCHOLARCHAIN_DBLP_DTD_DIR=<repo>/modules/hadoop/local-raw-zone/dblp/snapshot_date=2026-10-03 SCHOLARCHAIN_HADOOP_OUTPUT_ROOT=<scratchpad>/hadoop-local-out sbt -batch "hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=local -D fs.defaultFS=file:/// --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version 0123456789abcdef0123456789abcdef01234567 --attempt 1"`
  - I ran the Hadoop stage directly, not `scripts/run-bounded-pipeline.sh --local`. That script passes one `--config` file to all three stages, and the hadoop-only YAML would not serve the ER and Spark stages.
- Negative local run with the old values (input root `datasets/samples`, DTD directory = the test resources directory): refused with exit 1, and no output root was created.
- `sbt -batch check` (no timeout, 595 s): exit 1. Output below.

TEST RESULTS:
Final `sbt -batch check` output, exact lines:
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (14 projects; ...)
[info] Passed: Total 380, Failed 0, Errors 0, Passed 380
[info] Passed: Total 380, Failed 0, Errors 0, Passed 380
[info] Passed: Total 140, Failed 0, Errors 0, Passed 140
[info] Passed: Total 422, Failed 0, Errors 0, Passed 422, Ignored 2
[info] Passed: Total 196, Failed 0, Errors 0, Passed 196
[info] Passed: Total 290, Failed 0, Errors 0, Passed 290, Ignored 3
[info] Passed: Total 116, Failed 0, Errors 0, Passed 116      <- hadoop
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[error] Failed: Total 285, Failed 14, Errors 0, Passed 271
[error] Failed tests:
[error] 	scholarchain.adversarial.hadoop.pipeline.AdversarialPipelineSuite
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 595 s (0:09:55.0), completed Nov 10, 2026, 6:57:04 PM
- `markTestRun` did not run, so `.claude/.last-test-run` was not updated.
- All 14 failures come from AdversarialPipelineSuite.scala:254, with messages of the form "hadoop.inputs.dblp glob 'dblp/*.xml' starts with a dataset ID; globs are relative to the dataset's snapshot prefix (raw-layout-v1)".

New feature tests (each would fail under the old layout):
- **Path resolution per dataset:**
  - RawLayoutSuite checks all five prefixes for `s3://raw-bucket/`, `s3a://` and a local root.
  - RawLayoutPipelineSuite checks that every expanded file is under `<root>/<ds>/snapshot_date=<date>/` for both committed configs, including the er-gold-v1 links.
  - A changed snapshot date moves every path with it.
- **Snapshot/path mismatch refused:**
  - files present only under `snapshot_date=2026-09-01` while the config says 2026-10-03;
  - a DTD directory at another snapshot, at the old `raw/` layout, in another bucket or under another scheme;
  - globs that name `snapshot_date=` or start with a dataset ID;
  - a real LocalJobRunner normalize job whose task snapshot differs from the path fails and writes no `works` or `_SUCCESS`. The control run with the matching snapshot succeeds, and its 3 works carry `crossref/2026-10-21`.
  - LocalJobRunner exposes no task diagnostics, so the refusal message is asserted in the `checkProvenance` unit test.
- **Traversal refused:** `..`, `.`, brace alternation, backslash, scheme and absolute globs; input roots with `..`, `.`, a key prefix, no bucket, hdfs/https, a query or a fragment; bad dataset IDs; impossible dates; a traversing glob even when core validation is bypassed.
- **DTD from the snapshot prefix:**
  - `resolveDblpDtd` returns `local-raw-zone/dblp/snapshot_date=2026-10-03/dblp-2023-06-28.dtd`;
  - a DTD present only outside the prefix is refused;
  - a DOCTYPE system ID `https:dblp.dtd` is refused;
  - `dtdPath` refuses `..`, `.`, `http://...`, `sub/x`, `{a,b}` and the empty string.
- **Provenance snapshot equals the path:**
  - in PipelineIntegrationSuite, every reject (dblp, opencitations and orcid) has `snapshot == configured` and an `inputFile` that starts with `<source>/snapshot_date=<snapshot>/` and exists;
  - every work's provenance is `[(source, configured snapshot)]`;
  - the run manifest has `rawLayout=raw-layout-v1`.
- **Local raw zone:** LocalRawZoneSuite checks that:
  - the manifest's `raw_prefix` lines equal the RawLayout prefixes and the local snapshots (crossref's is TBD);
  - `portfolio.selected` equals the accepted IDs;
  - each dataset has exactly one snapshot directory;
  - every entry is a relative symlink that resolves inside `datasets/samples` or to the committed fixture DTD.

VALIDATION RESULTS:
- Local bounded Hadoop run (hadoop stage only), exit 0.
  - stdout: `runId=run-634f0af5ad197d8724d5d8ce06c04d8eaac522b5bbc5c9ca6aa2c8f95580de07`. All five stages ran: normalize, identifiers, blocking, candidates, teams.
  - `dblp records cut short: truncated=0 oversize=0 escalation=none`
  - The counters are identical to the pre-change integration expectations, so the layout change did not alter the data.
  - Run manifest parameters include `"rawLayout":"raw-layout-v1"`.
- Negative run with the old local values: `scholarchain-hadoop: hadoop.dblpDtdDirectory '.../src/test/resources/scholarchain/hadoop/dtd' must be the dblp snapshot prefix .../datasets/samples/dblp/snapshot_date=2026-10-03 (the DOCTYPE system ID is resolved there, never over the network)`. Exit 1; no output root.
- Determinism: the PipelineIntegrationSuite determinism and idempotency test passes on the local raw zone (byte-identical trees from two independent runs; the rerun skips every stage).

COUNTERS AND REJECTS (local run):
- **normalize:**
  - dblp: INPUT_RECORDS 30, ACCEPTED 21, REJECTED 9.
  - orcid: INPUT_RECORDS 7, ACCEPTED 5, REJECTED 2.
  - openalex: ACCEPTED 19 of 19. crossref: 11 of 11. opencitations: 134 of 134.
  - written.works 42, written.rejects 14.
  - No PROVENANCE_PATH_MISMATCH.
- **teams:** TEAMS 21, EMITTED_PAIR 92, LARGE_AUTHOR_TEAM 1. No oversize team.
- **Stats:** maxTeamSize 12 and largestPairExpansion 66 (both `doi:10.5555/scholarchain-synthetic.0004`), largestBlock 7.
- **Reject reconciliation:** emitted 14, written 14, collapsed 0, reconciled true.
- **Rejects by input file** (each `inputFile` carries the path that was read):

| Count | Input file |
|---|---|
| 6 | `dblp/snapshot_date=2026-10-03/samples/dblp-2026-10-03-head-sample.xml` |
| 4 | `dblp/snapshot_date=2026-10-03/samples/dblp-synthetic-coauthorship-sample.xml` |
| 2 | `opencitations/snapshot_date=2026-09-08/samples/citations-and-references-of-dblp-sample.jsonl` |
| 2 | `orcid/snapshot_date=2025-10-20/samples/summaries-2025/...` (1 each in two files) |

OUTPUT PATHS:
- Local run directory: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/hadoop-local-out/run=run-634f0af5ad197d8724d5d8ce06c04d8eaac522b5bbc5c9ca6aa2c8f95580de07/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20/
- sbt check log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/check1.log
- The output layout is unchanged: `<outputRoot>/run=<runId>/snapshot=<tag>/`.

FOR INFRA-ENGINEER (step 6), what the EMR step must pass:
- **CLI (unchanged):** `HADOOP_CLASSPATH=<hadoop.jar> hadoop scholarchain.hadoop.pipeline.PipelineDriver [-D k=v ...] --config <config file> --code-version <40-hex sha> --attempt <n> [--stages normalize,identifiers,blocking,candidates,teams]`.
  - stdout gives `runId=`, `runDir=`, and `stage <s>: <status>`.
  - A refused layout gives exit 1 and `scholarchain-hadoop: <message>` on stderr.
  - No new flags. `infra/emr/steps/scholarchain-stage.sh` lines 89-90 need no change.
- **Environment placeholders:**
  - `SCHOLARCHAIN_HADOOP_INPUT_ROOT=s3://<raw-bucket>/`: the bucket root, with no key prefix (a prefix is refused).
    - In `infra/terraform/locals.tf` line 213, drop `${var.hadoop_input_prefix}`.
    - Remove `hadoop_input_prefix` from `variables.tf` lines 254-262, or pin it to empty.
  - `SCHOLARCHAIN_DBLP_DTD_DIR=s3://<raw-bucket>/dblp/snapshot_date=<hadoop.snapshots.dblp>/`, today `s3://<raw-bucket>/dblp/snapshot_date=2026-10-03/`.
    - `dblp_dtd_prefix` (`variables.tf` lines 264-272) becomes `dblp/snapshot_date=2026-10-03/`, with a validation like `^dblp/snapshot_date=[0-9]{4}-[0-9]{2}-[0-9]{2}/$`.
    - It must equal the config's `hadoop.snapshots.dblp`, or Hadoop refuses the run. Deriving both from one value is safest.
  - `SCHOLARCHAIN_HADOOP_OUTPUT_ROOT`: unchanged.
- **Cloud config** (`infra/config/scholarchain-config-course.yaml`, D1):
  - `hadoop.inputs` globs must be relative to each snapshot prefix, for example dblp `["dblp-2026-10-03.xml.gz"]`.
  - They must not start with a dataset ID or contain `snapshot_date=`, `..`, braces or `:`.
  - Raw objects must sit under `<dataset_id>/snapshot_date=<date>/`, with `dblp-2023-06-28.dtd` in the dblp prefix.
  - A bounded sample set can live in a subdirectory of the snapshot prefix (like `samples/` locally), not under a separate key prefix.
- **IAM:** the EMR read grant on the raw bucket must cover `<dataset_id>/snapshot_date=*/*` for dblp, openalex, orcid, crossref and opencitations. Today it is `.../raw/*` (`iam.tf` line 576, as storage-engineer noted).
- **Local env file for `scripts/run-bounded-pipeline.sh --local`:** `SCHOLARCHAIN_HADOOP_INPUT_ROOT=<repo>/modules/hadoop/local-raw-zone`, `SCHOLARCHAIN_DBLP_DTD_DIR=<repo>/modules/hadoop/local-raw-zone/dblp/snapshot_date=2026-10-03`.

ASSUMPTIONS:
- The canonical layout means the bucket root on S3. A key prefix before `<dataset_id>/` is therefore refused, so the S3 path and `hadoop.snapshots` cannot disagree.
- The local raw zone uses committed relative symlinks into `datasets/samples`. This follows the work order's "point local config at its current location" without moving dataset-engineer files. It needs a checkout with symlink support (Linux/WSL: yes).
- The local DTD stays the test-fixture DTD, as before. The real DTD is expected in the S3 dblp prefix.
- `crossref` keeps the local snapshot 2026-10-21 (the manifest says TBD-at-retrieval).

RISKS:
- `sbt check` stays red until test-engineer updates AdversarialPipelineSuite. The Phase 12 gate depends on it.
- In the manifest, the full ORCID input is a tar.gz (`ORCID_2025_10_summaries.tar.gz`), which WholeFileInputFormat cannot read directly. This predates D2 and is outside its scope, but the cloud config's orcid globs need a decision.
- The task-level refusal message is visible only in task logs; LocalJobRunner gives no diagnostics, while on EMR the task diagnostics carry it. Driver-level checks catch every case the configuration can express, so the mapper check is defense in depth.
- Run IDs change because of the new `rawLayout` parameter. Any stored expectation of an old Hadoop run ID would differ. None was found in the repository.

MANUAL ACTION REQUIRED: none. The human commits the symlinks under `modules/hadoop/local-raw-zone/` as symlinks (git does this by default).

BLOCKED-ON OWNER: test-engineer (blocking `sbt check`); domain-engineer (contract wording, non-blocking)

BLOCKED-ON EVIDENCE:
1. **test-engineer**, `tests/adversarial/src/test/scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala`. 14 tests fail at line 254 (the `run` helper). Required changes:
   - **Fixture roots:** write the fixtures under `<root>/<ds>/snapshot_date=<snapshot from the suite's yaml>/` instead of `<root>/<ds>/`. The snapshots are dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20, crossref 2026-10-21, opencitations 2026-09-08. Affected fixtures:
     - mixedRoot, lines 307-410 (`dblp/adv.xml`, `openalex/works.jsonl`, `crossref/works.jsonl`, `orcid/good.xml`, `orcid/xxe.xml`, `opencitations/citations.jsonl`);
     - scaleRoot, lines 640-659;
     - the repeated-citation fixture, lines 797-811;
     - the repeated-value fixture, lines 857-883.
   - **Globs:** drop the leading `<ds>/`. Lines 416-420, 666, 769, 815 and 891-894: for example `"*.xml"`, `"works.jsonl"`, `"*"`.
   - **DTD:** lines 148-159 write `adversarial-1.dtd` into one shared directory. Write it into each input root's `dblp/snapshot_date=2026-10-03/` instead. At line 239, set `SCHOLARCHAIN_DBLP_DTD_DIR` to `<inputRoot>/dblp/snapshot_date=2026-10-03`.
   - **Reject paths:** any assertion on a reject's `inputFile` must expect `<ds>/snapshot_date=<date>/<file>`.
   - **Run IDs:** these change (new manifest parameter `rawLayout`). Determinism comparisons within one run are unaffected.
2. **domain-engineer**, contract wording in `modules/core`. Hadoop no longer means "relative to inputRoot".
   - `modules/core/src/main/scala/scholarchain/core/config/HadoopConfig.scala`:
     - line 13, replace "Input globs are relative to `inputRoot`." with "`inputRoot` is the raw-zone root (`s3://<raw-bucket>/`); input globs are relative to each dataset's snapshot prefix `<inputRoot>/<dataset_id>/snapshot_date=<snapshots[dataset_id]>/` (raw-layout-v1, the dataset manifest's raw_prefix_pattern); `dblpDtdDirectory` is the dblp snapshot prefix."
     - line 38, change "relative to `inputRoot`" to "relative to the dataset's snapshot prefix".
     - line 221 comment, and line 234 error text: "input globs are relative to the dataset snapshot prefix <inputRoot>/<dataset_id>/snapshot_date=<snapshot>/ (no absolute path, scheme, or '..')".
     - Optional validation mirroring hadoop: refuse a glob segment starting with `snapshot_date=`, and a first segment equal to a SourceType wire value.
   - `modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml`, lines 324-333: drop the leading dataset directory from every glob (`dblp/*.xml` becomes `*.xml`, `openalex/*-works-sample.jsonl` becomes `*-works-sample.jsonl`, `orcid/*/*.xml` becomes `*/*.xml`, and so on). Hadoop would now refuse these globs, although no test currently feeds this example to hadoop. Document the input root and DTD directory values near line 11.

NEXT GATE: test-engineer repairs AdversarialPipelineSuite, then `sbt check` is re-run green; domain-engineer contract wording; then infra-engineer step 6 using the values above; code review of the Phase 12 diff; deterministic output checks on the EMR sample run.
```

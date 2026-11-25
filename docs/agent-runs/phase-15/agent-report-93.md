# Phase 15 agent report 93: storage-engineer, Neptune bulk-load failure diagnosis and loader-error observability (work order 61)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- **Orchestrator verification:**
  - the working tree holds only modules/storage changes from this agent: 5 modified files and 3 new ones;
  - the agent's final `sbt -batch check` exited 0 at 14:01:25 local time with markTestRun.
- **Orchestrator doc check** (load-api-reference-load.html, "Special considerations for loading openCypher data", read 2026-11-25): the loader merges duplicate node IDs rather than erroring, and does not update existing property values unless updateSingleCardinalityProperties is TRUE. The doc gives no backslash or semicolon rule for openCypher String values.

STATUS: COMPLETE
OWNER: storage-engineer

## Diagnosis (root cause not proven from the code)
1. **Most likely: a row-level value in the real text fields that Neptune's openCypher parser rejects** (unproven). Sub-hypotheses:
   - a backslash treated as an escape (DBLP titles carry TeX);
   - C0 control characters other than CR and LF, or U+FEFF;
   - `;` read as a multi-value separator.

   The writer already quotes every string, doubles quotes, refuses CR, LF, NaN and Infinity, and writes UTF-8 with no BOM (OpenCypherCsv.scala:57-68).
2. **Vertex source is the plan root:** refuted. The source is `.../plan=<hash>/nodes/` (NeptuneBulkLoad.scala:214-216, 292-293). Pinned by a new test, and the live layout agrees.
3. **Duplicate `:ID` values:** refuted. The planner collapses or rejects conflicting duplicates (NeptuneLoadPlanner.scala:390-434). Core forbids one ID under two labels. Parts are disjoint. The run showed duplicatesCollapsed 0.
4. **Datatypes and headers:** refuted for the vertex load. Every node column is String, and the headers are valid.
5. **Role, S3 or KMS access:** unlikely, since those surface as LOAD_S3_* or LOAD_FAILED. Not fully excluded.
6. **Request parameters:** consistent (opencypher, queueRequest TRUE, dependencies, failOnError TRUE, `:ID` present in relationship files).

## Change (observability only; planner, CSV, request, IDs, lock and exit codes unchanged)
- **Fetching the errors:** `NeptuneBulkLoader.diagnostics(loadId, maxErrors)` is a new port method; its default returns the status only. The AWS adapter calls GetLoaderJobStatus with details and errors, page 1 and errorsPerPage clamped to 1..10.
- **What a failed load logs:**
  - neptune-load polls the dependent jobs that are still running up to 3 more times, never past --max-wait-seconds;
  - it logs counters, failed feeds (up to 20) and errorLogs (up to 10: code, message, file, record) to stderr and to `details.loadDiagnostics`;
  - the exit-6 message gains a suffix listing the loader error codes.
- **Privacy:** messages are flattened to one line, with s3:// URIs and ARNs redacted and a 120-code-point limit. File names keep only their last 2 path segments.
- **Rerun after exit 6:** resubmits nothing (claims are recorded) and logs the stored errors again.
- **Files:**
  - new: LoadDiagnostics.scala, LoadDiagnosticsSuite (6 tests), NeptuneLoadFormatSuite (6 tests);
  - modified: NeptuneBulkLoad.scala, AwsNeptune.scala, LoaderCommands.scala, AwsAdaptersSuite, LoaderCliSuite.
- **Tests:** the new LoaderCliSuite and AwsAdaptersSuite tests fail on the old code. NeptuneLoadFormatSuite passes on the old code; it is conformance evidence, not a fix.
- **`sbt check`:** exit 0. Per-module totals 402, 159, 522 (+2 ignored), 224, 445 (+3 ignored), 125, 137, 15, 286 and 5, all with 0 failures. "Total time: 892 s".

## Risks
- The cluster probably holds partial vertices from cb882447. A reload over them would not update existing properties (default behaviour). A clean retry needs the human-only graph reset.
- A truncated loader message may still contain a fragment of a row value.
- The root cause stays open until the loader errorLogs are read. The agent's suggested route: deploy this build and rerun neptune-load for run-cdd1c95b… without a reset, which resubmits nothing and logs the stored errors. No approved script path for running neptune-load alone exists yet (orchestrator note).

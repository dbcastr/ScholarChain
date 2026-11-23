# Phase 15 agent report 29: experiment-engineer, repair 05 item 6 (README and B notes match the landed infra values)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: docs/agent-runs/phase-15/repair-05.md item 6 (review-report-07b finding 6), on top of work order 14.

## Summary
The README and B's notes now match what infra landed (agent-report-26):
- **Same on both inputs:** storage-loader and embed-enqueue tasks are 8192 MiB.
- **The only per-input differences** (10K / 50K):
  - the input globs;
  - `--max-export-records`: unset / 2,500,000;
  - the ER heap: 10 / 12 GiB.
- **Status:** the infra values are marked as landed, but not yet deployed. Deploy 1 still needs the date fill, the 10k input file copied over the deployed configuration, and `pipeline_input = "10k"`.

I checked every value I state read-only in `course.tfvars` (task sizes line 139-140, `service_autoscaling_request_target = 4` line 88, `pipeline_input = "samples"` line 119) and `variables.tf`:
- `er_jvm_max_heap_gib_by_input`: 10 / 12;
- `embedding_max_export_records_by_input`: 0 / 2500000;
- `embedding_selection_target` 9250, `hadoop_split_max_bytes` 33554432, `emr_primary_instance_type` default empty.

Both gates pass: the manifest validator (8 of 8 valid) and `test_derive.py` (30 of 30).

## FILES CREATED
None.

## FILES MODIFIED
- /home/daniel/Projects/ScholarChain/experiments/b-pipeline-burst/manifest.json (notes only, now 1985 characters). It says the configuration matches A except three per-input values (agent-report-26): the input globs, `--max-export-records` 2500000 (unset on 10K), and the ER heap 12 GiB (10 on 10K). Task sizes match: embed-enqueue and storage-loader are 8192 MiB on both. "if surfaced" became "(erStderr)". I also trimmed "experiment-engineer," and "(as A)" to stay within 2000 characters.
- /home/daniel/Projects/ScholarChain/experiments/README.md:
  - **Manifest table, B row:** "the same configuration as A except the input globs, the export limit and the ER heap".
  - **10K/50K runs table** (the line-56 finding): a "Configuration (both)" row that includes the 8192 MiB tasks, and a "Per-input values (the only differences)" row.
  - **"A against B" section:** it no longer says the runs "differ only in input size". It lists the two values that follow the input:
    - the export limit only bounds what enqueue may open;
    - the larger heap gives ER more GC headroom, so the ER step time is compared with that caveat;
    - fallback (b) would add the primary node as a third difference.
  - **Dependency table** (the line-146 and line-158 findings): retitled "landed: agent-report-26", with an intro saying the values are not yet deployed. It is rewritten with the real variable names and values:
    - `pipeline_input`, with `config_input_binding` and `config_dates`;
    - `pipeline_task_size` 8192 MiB on **both** inputs;
    - `embedding_max_export_records_by_input` 0 / 2500000;
    - `er_jvm_max_heap_gib_by_input` 10 / 12;
    - `emr_primary_instance_type`, `hadoop_split_max_bytes`;
    - the ER stage record `erStderr`, `memoryPreflight`, `resources`, `jvmMaxHeap`;
    - request target 4.
  - **Other wording:**
    - the go/no-go readings and the derive v8 table row now say that the ER record carries the preflight and resources lines (`erStderr`);
    - G6 now says "landed ... `pipeline_input`" instead of "in progress";
    - execution-order step 6 (Go) now reads: copy the 50k input file and set `pipeline_input = "50k"`; the heap and export limit follow the input, and embed-enqueue is already 8192 MiB.
  - **Fallback (b) paragraph:** I added infra's finding that the stage passes no `--driver-memory`, and that EMR's default follows the smaller of the primary and core instance types, so a larger primary alone leaves the driver default unchanged. It is attributed to agent-report-26 and marked UNVERIFIED for emr-spark-8.1.0.
- Not changed in this repair: the A, C, D and F notes (checked byte-equal to the drafted text), derive.py and test_derive.py. Those files' work-order-14 changes from earlier this session are still uncommitted.

## COMMANDS RUN
- Read tool: repair-05.md, review-report-07b.md, agent-report-26.md, experiments/README.md, the scratch notes.py.
- `grep` of `infra/terraform/environments/course.tfvars` and `infra/terraform/variables.tf` (read-only).
- `grep` of experiments/README.md and the manifests for stale text. After the edits, the only hits are two accurate lines: line 164 (the 10k and 50k config files do differ only in globs) and line 946 (unrelated history).
- `python3 -I <scratch>/notes.py` (length and forbidden-character check), plus one inline python3 that wrote only B's notes line and asserted that the other five match their drafts.
- `bash <scratch>/validate-manifests.sh` (the runner's own `sc_experiment_manifest_errors`).
- `python3 -I experiments/tools/test_derive.py`.
- `git status --short` and `git diff --stat` on experiments/.
- Guard refusal: one Bash command combining a grep over docs/agent-runs/phase-15/review-report-07b.md and agent-report-26.md was BLOCKED ("docs/agent-runs/** is human-owned phase evidence"). I did not retry any shell variant; I read both files with the Read tool instead.
- No sbt: no Scala changed.

## TEST RESULTS
`python3 -I experiments/tools/test_derive.py`, exact tail:
```
----------------------------------------------------------------------
Ran 30 tests in 0.106s

OK
exit 0
```

## VALIDATION RESULTS
Manifest validator, exact output:
```
VALID a-pipeline-baseline
VALID b-pipeline-burst
VALID b0-emr-scaling-sample-07
VALID c-embedding-backlog
VALID d-query-load
VALID d-query-scaling
VALID e-retrieval-modes
VALID f-failure-recovery
exit 0
```
Note lengths, all at most 2000 characters: A 1881, B 1985, C 1856, D-load 1985, D-scaling 1995, F 1992. None contains a backquote, `$(`, a backslash or `://`.

## RUN RECORDS
None: no experiment ran.

## RAW RESULT LOCATIONS
None.

## DERIVED RESULTS AND LIMITATIONS
None produced. The ER heap difference (10 against 12 GiB) is now stated as a caveat on the ER step-time comparison.

## COST
USD 0. No AWS calls.

## ASSUMPTIONS
- The landed values in course.tfvars and variables.tf are the ones the deploy plans will bind. They are not deployed yet.
- infra's EMR driver-memory rule is as they report it; I did not re-check it.

## RISKS
- If infra changes these maps or task sizes again before the commit, the README dependency table must follow.
- The EMR driver-memory rule for emr-spark-8.1.0 is UNVERIFIED.

## MANUAL ACTION REQUIRED
- Re-review of the repaired lines.
- The human ratifies commit C2. No commits were made by me.

## BLOCKED-ON OWNER
None.

## BLOCKED-ON EVIDENCE
None.

## NEXT GATE
code-reviewer re-review of repair 05 item 6 (experiments/README.md and the b-pipeline-burst notes), then the human ratifies C2. After that: a reproducible run with immutable raw results, reviewed by the human.

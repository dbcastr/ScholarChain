# Phase 15 work order 107: experiment-engineer, recover the MapReduce job index from job-history file names (derive.py v12)

Issued by the orchestrator on 2026-11-26. The human approved closing experiment A's task-count gap without a new AWS run.

## Background
- Experiment A run a-p15-10k-07-r1 (agent-report-123) has 5 collection errors. The runner's jhist reader (scripts/lib/experiment.sh:314-316) found no job-level event in any of the 5 job-history files, so mapreduce_jobs.csv is header only and the MapReduce task counts are missing. Probable cause, unverified: binary Avro or gzip versus a text reader.
- Each error message in raw/a-p15-10k-07-r1/run-record.json `collectionErrors` carries the job-history file name. Hadoop's job index (FileNameIndexUtils / JobIndexInfo) encodes in that name, `-`-separated, with a `-` inside a field escaped as `%2D`:
  - jobId, submitTime (ms), user, jobName, finishTime (ms);
  - numMaps and numReduces: the finished map and reduce counts written at job finish;
  - jobStatus, queueName, jobStartTime (ms).

  Example: `job_1795667600839_0001-1795667717200-hadoop-scholarchain%2Dnormalize-1795668222696-44-6-SUCCEEDED-root.default-1795667726604.jhist.gz`.

## Task (experiments/tools/derive.py, test_derive.py, README.md only)
1. **Parse job-history file names.** For pipeline-baseline and pipeline-burst, parse every job-history file name that appears in run-record.json (collectionErrors messages, and any other field that records the files read). Use the Hadoop job-index format above, decoding `%2D` and any other percent-escapes.
   - Write `mapreduce_job_index.csv` with the columns jobId, jobName, user, queue, status, submitTime, startTime, finishTime (ISO-8601 UTC and ms), durationMsSubmitToFinish, durationMsStartToFinish, finishedMaps, finishedReduces, and source (`jhist-file-name-index`).
   - Add totals to summary.json and summary.md: jobs, finished maps and reduces, and the sum of durations.
   - A name that does not match the format is reported, never guessed. Record it in collection_errors.csv, or under a parse-skipped key, with the reason.
2. **Keep it distinct from event-based data.** mapreduce_jobs.csv (from events) stays as is. The index file is a separate, labelled source. Shuffle bytes and the JobCounter/TaskCounter totals stay null with a reason, because the file name does not carry them. Never write 0.
3. **Shuffle statement.** In summary.md, state plainly for A/B:
   - MapReduce shuffle bytes were not collected: the job-history events were unreadable by the runner's reader.
   - Spark shuffle metrics were not collected: no source outlives the transient cluster.
   - Partition counts are what is recorded.
4. **Capacity statement.** Add a line to A's summary.md giving the EMR capacity actually used: the managed-scaling bounds and the measured maximum core/task count from the instance timeline. If the configured minimum differs from the measured maximum, say so. The spec asks for "minimum EMR capacity", and the human records this as a deviation.
5. **Version.** Bump the generator to v12 and update the README v12 section.
6. **Tests:**
   - a name with a `%2D` job name;
   - a FAILED or KILLED status;
   - a malformed name, which must be reported and not guessed;
   - totals;
   - nulls for shuffle;
   - existing tests still pass.

## Re-derive
- Re-derive A into its existing, not yet committed, directory experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/. Then re-derive into the scratchpad and check reproducibility with `diff -r`.
- **Do not touch:** raw files, C's derived directories (r1 stays v10, r2 stays v11), scripts/** and infra/**.

## Constraints
- No AWS. Do not run scripts/run-experiment.sh. No commit.
- Run test_derive.py and report its output. Do not run scripts/check.sh; the orchestrator sequences review and a check.
- Report:
  - `git diff HEAD -- experiments/tools experiments/README.md | sha256sum`;
  - the sha256 of A's new summary.md;
  - the mapreduce_job_index.csv contents.

# Phase 15 decision 18: how experiment A's recording gaps are closed and documented

Recorded by the orchestrator on 2026-11-26 from the human's instruction ("That's fine, lets make the fixes so we can get all the data we need").

## Context
- Spec line 2017 asks experiment A to record input records, output records, task counts, duration, shuffle, failures and estimated cost, and to run "at minimum EMR capacity".
- Run a-p15-10k-07-r1 (agent-report-123) recorded input records, output records, duration, failures and the EMR cost estimate.
- It is missing:
  - MapReduce task counts: the runner's jhist reader found no job-level event in any of the 5 files;
  - Spark task counts;
  - all shuffle metrics.
- The source pipeline run p15-10k-07 used managed scaling 1-3 and reached 3 core nodes.

## Decision
1. **MapReduce task counts and per-job durations** are recovered from the job-history file names that A's raw results already hold, through Hadoop's job index format, with a derive.py change (work order 107). No new AWS run and no new approval.
2. **Shuffle is documented as not collected:**
   - MapReduce shuffle bytes, because of the runner's jhist reader limitation;
   - Spark shuffle and task counts, because no source outlives the transient cluster.

   Partition counts are what is recorded. The reader fix and a new A run are not pursued.
3. **"Minimum EMR capacity" is a recorded deviation.** A measures a default-capacity run with managed scaling 1-3, not a run fixed at the minimum.
4. **The cost estimate is EMR only.** Neptune, ECS and Voyage costs for the run are outside A.

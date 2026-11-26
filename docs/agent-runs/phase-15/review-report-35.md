# Phase 15 review report 35: code-reviewer, derive.py v12 and A's re-derivation (work order 108, prompt-only; APPROVE, 5 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.

- **Scope:**
  - diff 922c5bd2…e853, confirmed before and after;
  - derive.py 3f69a1a1…cb6d, summary.md be5e1117…a742, mapreduce_job_index.csv 4c6a7843…d185 and raw run-record.json ffa4e581…c373, all matching agent-report-124.
- **Tests not run by the reviewer:** the guard refuses python3 for code-reviewer, although the work order permitted it. Changing that is for factory-engineer and the human.

VERDICT: APPROVE

## Verified
- **Parsing:**
  - The field order matches Hadoop FileNameIndexUtils as recalled.
  - Decoding `+` as a space is correct for URLEncoder; `%2D` decodes to `-`.
  - Malformed, old 9-field and unescaped-`-` names are reported, not guessed.
  - The reviewer recomputed all 5 rows by hand: durations (sum 772,499 ms submit to finish, 740,273 start to finish), 97 maps, 27 reduces and all 15 UTC timestamps.
  - The jobs fall inside the hadoop-normalize EMR step, and the cluster timestamp agrees.
- **No invented values:** shuffle and counter totals are null with reasons. Every count is labelled with its jhist-file-name-index source.
- **Capacity:** managed scaling min 1, max 3. The rebuilt CORE timeline peaks at 3, and the comparison is like-for-like.
- **Unchanged outputs:** the new code does not run for C; scripts/infra are unchanged; v12 appears consistently in the generator, README and manifest.

## Minor findings (owner experiment-engineer; none affects A's outputs)
1. **derive.py:1409-1411:** `peak != lo` claims "scaled above its minimum" when the peak is below the minimum (for example 0 versus 1). Use `peak > lo` and word the below-minimum case separately; add a test.
2. **derive.py:1401 (limits at 1775):** a readable managed-scaling file without ManagedScalingPolicy gives the false reason "holds a collection error".
3. **derive.py:1366-1367:** when events were kept but carry no REDUCE_SHUFFLE_BYTES, the shuffle statement wrongly says no events are in the raw results. Check jobCounters.mapreduce first.
4. **test_derive.py:2441:** removing only the `finish < start` clause is not caught. The "files were not read" shuffle branch (derive.py:1364-1365) is untested.
5. **derive.py:1323-1346 and summary_md:** index totals carry no coverage note. Add, for example, namesRecorded against filesAttempted and filesKept, so partial totals are not read as run totals.

## Risks
- The root cause of the unreadable jhist events (Avro or gzip) is unverified.
- "Finished" counts can be below the total task count when failure-percentage settings are non-zero.
- Job names can be truncated at 50 characters.
- collectionErrors entries are cut at 300 characters, so a very long name could be cut.

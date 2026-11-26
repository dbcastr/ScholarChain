# Phase 15 agent report 117: experiment-engineer, derive.py v11 flags empty or unparseable raw files (work order 96)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = 29c6b46169d88ad59aec5630b2d0853eef3bb0b57b0c148cb6e8dae5c6596050 (derive.py, test_derive.py, README.md; 398 insertions and 40 deletions).
- test_derive.py: "Ran 39 tests … OK".
- r1 is untouched: run-record.json 586c70ca…, summary.md 132e81f3….

STATUS: COMPLETE
OWNER: experiment-engineer

## Change (generator scholarchain-experiment-derive-v11)
- **Unreadable files are flagged.** Every raw file listed in run-record.json that is 0 bytes, invalid JSON, invalid JSON Lines (line N), or non-UTF-8 becomes a "Collection errors" row (source `unreadable raw file`). It counts toward INCOMPLETE COLLECTION and is listed in collectionErrors.unreadableRawFiles.
- **Values stay empty.** Readers get null through the raw_json, load_data and unavailable helpers, so values are empty, never 0. v10 stopped the whole derivation when a reader opened such a file.
- **A/B without readable instance groups:** the fallback cost and the CORE/TASK counts are null, with a rolesUnknown explanation, instead of a primary-only estimate.
- **Source key:** the new instance-groups shape with `Source` is read as an ordinary document; summary.json gets emr.instanceGroupsSource.
- **Tests:** 4 new cases plus one extended assertion. All fail against v10, and 9 mutants were each caught.

## Deviation from the work order (stated by the agent)
- A 0-byte .jsonl is not flagged. The runner creates mapreduce-job-events.jsonl and observations.jsonl empty and appends to them, so 0 bytes is a valid empty stream, and job-history gaps already get runner collectionErrors entries. Every other 0-byte file is flagged.

## r1 under v11 (scratch only; the committed r1 derived directory stays the v10 output)
- summary.md opens with "INCOMPLETE COLLECTION: 1 read(s)" and has the row `emr-instance-groups.json | empty file (0 bytes)`.
- Every measured C value is unchanged.

## Limitations
- A file that parses but has the wrong top-level type is not flagged.

# Phase 15 agent report 124: experiment-engineer, derive.py v12 recovers the MapReduce job index from job-history file names (work order 107, decision-18)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments/tools experiments/README.md | sha256sum` = 922c5bd25f831a5c14878d63ac2afa41d404a91e9b4fba44a80d0e25e3f6e853.
- `python3 -I experiments/tools/test_derive.py`: Ran 51 tests, OK.
- A derived/a-p15-10k-07-r1:
  - summary.md be5e11176dd4bfc841026fd9b5d0e5978dc590f6159b93fc781513dfa552a742 (v11 was 14070fbe…2ce6c);
  - mapreduce_job_index.csv 4c6a78431ba1c1cb8f97529e1f2b1571aab056d14c8e159f5cfed787487ad185.
- A's raw run-record.json is unchanged (ffa4e581…c373).

STATUS: COMPLETE
OWNER: experiment-engineer

## Change
- **derive.py v12** (sha256 3f69a1a1…cb6d), with test_derive.py and the README v12 section:
  - It parses Hadoop job-index file names (FileNameIndexUtils field order, percent-decoded) from run-record.json collectionErrors. That is the only field that records them.
  - Output: `mapreduce_job_index.csv`, source `jhist-file-name-index`, with a provenance column `fileName`.
  - Totals go into summary.json and summary.md. A refused name goes under `mapreduceJobIndex.parseSkipped` with its reason.
  - Shuffle bytes and the counter totals stay null with a reason. A plain shuffle-not-collected statement is added; the recorded partition counts are 8/8/2.
  - A's summary.md opens with "EMR CAPACITY USED": managed scaling 1-3 and a measured maximum of 3 core/task instances, so the run was **not at minimum EMR capacity** (decision-18).
- **Tests:** 51 OK (4 new); 10 mutants caught.
- **Re-derive of A:** in place, then into the scratchpad; byte-identical. Compared with v11, only summary.md, summary.json and derived-manifest.json differ, and mapreduce_job_index.csv is new. Raw files and C's derived directories are unchanged (fingerprints taken before and after).

## Result (A, from file names)
| Job | Maps | Reduces | Submit to finish (ms) |
|---|---|---|---|
| normalize | 44 | 6 | 505,496 |
| identifiers | 12 | 3 | 51,395 |
| blocking | 6 | 6 | 52,826 |
| candidates | 29 | 6 | 124,365 |
| teams | 6 | 6 | 38,417 |

5 jobs, all SUCCEEDED; 97 maps and 27 reduces; 772,499 ms in total. The jobs ran 04:35:17Z-04:48:32Z.

## Limitations and risks
- The file names carry no counters: shuffle bytes, launched, failed and killed counts, and record counts stay null.
- numMaps and numReduces are finished counts. That rests on the Hadoop source as recalled, not checked in-repo.
- Hadoop may truncate job names in the file name.
- The index is not merged with the event-based mapreduce_jobs.csv.

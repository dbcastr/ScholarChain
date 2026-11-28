# Factory evidence (factory-metrics-v5), run p16-factory-evidence-r1

761 evidence files, 300 agent reports, 107 review reports, 27 deployment records, 127 commits. Parse warnings: {'approval file name matches no name rule; classified neptune-load-approval by its key line': 1, 'no OWNER line': 5, 'no STATUS line': 4}.

Counts are deterministic parses of committed text. Reliability per table. No count of hook blocks, disclosures, failing checks or agent runs that hit a block is reported: a phrase list over free text cannot be shown to have no false positives. hook_block_candidates.csv gives, per phase, the candidate lines by class (329 in total; hook block, by hook named; failing sbt check), the lines excluded by negation or design phrases, and guard mention lines (mentions, not events). Every candidate line is listed in disclosure_candidates.csv for the human to read; only the human's reading can confirm a disclosure.

Phase cadence (factory-metrics-v5): a commit is in the phase cadence only if its subject starts with "phase-NN" (hyphen, two digits) followed by ":" or whitespace, or with "human-gate: phase NN"; every other subject (including "phase N: ...", approval commits whose subject does not start with "phase-NN", and a subject with leading whitespace) is listed in commits_outside_cadence.csv for the human to classify. 41 of 127 commits are outside the cadence (classification open, decision D8).

First-pass proxy: report-level COMPLETE share per owner with the Wilson (n >= 10) and Clopper-Pearson 95 % intervals; rows with n < 10 are marked descriptive (PLAN.md section 1).

| phase | reviews | APPROVE | REQUEST_CHANGES |
|---|---|---|---|
| 01 | 0 | 0 | 0 |
| 02 | 3 | 3 | 0 |
| 03 | 3 | 2 | 1 |
| 04 | 2 | 1 | 1 |
| 05 | 3 | 2 | 1 |
| 06 | 2 | 1 | 1 |
| 07 | 3 | 2 | 1 |
| 08 | 2 | 1 | 1 |
| 09 | 6 | 4 | 2 |
| 10 | 8 | 5 | 3 |
| 11 | 7 | 1 | 6 |
| 12 | 6 | 4 | 2 |
| 13 | 4 | 3 | 1 |
| 14 | 8 | 8 | 0 |
| 15 | 44 | 39 | 5 |
| 16 | 6 | 3 | 3 |


Files that need manual reading (PLAN.md 7.2; 6; also manual_reading.csv):

- docs/agent-runs/phase-14/agent-report.md
- docs/agent-runs/phase-15/agent-report-108.md
- docs/agent-runs/phase-15/agent-report-114.md
- docs/agent-runs/phase-15/agent-report-120.md
- docs/agent-runs/phase-15/agent-report-45.md
- docs/agent-runs/phase-15/neptune-load-only-approval-p15-10k-06-diag-01.md

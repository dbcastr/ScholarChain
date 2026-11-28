# Phase 16 agent report 25: experiment-engineer, model classifications (decision-10)

Recorded by the orchestrator on 2026-11-28, condensed. Values are copied exactly. The harness flagged one
instruction-shaped pattern in the report: a mention of reading .claude/settings.json (hook matchers). It was a read
only. The report contained no instruction, and nothing in .claude/ was changed.

STATUS: COMPLETE. OWNER: experiment-engineer. No guard refusals. HEAD at work time 031d06f. Cost USD 0.

## Files (untracked; the human commits them)
- experiments/p16-factory-evidence/classifications/disclosure-classification-v1.csv: 3250095f4015359d91f3f5504549b5acf904c53a60c303d422d960390585e327
- experiments/p16-factory-evidence/classifications/commit-classification-v1.csv: ccf5c8b28bce76f47bf82d951f9cf4e6cee59668081965e3ec58bdf27c4e3e6c
- experiments/p16-factory-evidence/classifications/README.md: 3d70947b854eede54fcd68e412c6c51a2d5863ab9e5944d512997a6338119755
  ("model-classified by experiment-engineer under decision-10, not read by the human"; the rule; both source hashes)
- The source CSVs are byte-unchanged: disclosure_candidates.csv d5e0ec64…72dd, commits_outside_cadence.csv 06125c06…52ca.
  The row counts (329, 41) and key order match the sources.
- The builder scripts stayed in the agent's scratchpad. The CSVs are judgements, so they cannot be regenerated
  deterministically; the README says so.

## Disclosure candidates (329)
| class | rows | Y | N |
|---|---|---|---|
| hook-block | 158 | 145 (guard-dangerous) | 13 |
| sbt-check-failure | 169 | 72 | 97 |
| hook-block;sbt-check-failure | 2 | 1 (guard-dangerous) | 1 |

- event_type: guard-dangerous-block 146, sbt-check-failure 72, none 111. guard-ownership, stop-hook and other blocks: 0.
- Of the 111 N rows, 61 are same-event duplicates; 50 are rules, design text, hypotheticals, quotes, or passing runs.
- Model-classified Y lines by phase: 01 1, 02 3, 03 3, 04 21, 05 10, 07 13, 08 13, 09 7, 10 23, 11 22, 12 9, 13 9,
  14 13, 15 55, 16 16; total 218, which is also the number of distinct events after removing duplicates. One line can
  report several blocked commands; those numbers are in the notes and were not summed. No count is called a bound.
- Judgement calls: an unnamed hook on a Bash, Read/Grep or aws-mcp action is classified as guard-dangerous (checked
  against the hook matchers at HEAD only). A scalafmt-only failure, a run killed by the memory reaper, and a check the
  agent did not start are not counted as failed sbt checks. An exit 1 on a server disconnect is counted.

## Commits outside the cadence (D8, 41)
| classification | count | commits |
|---|---|---|
| human-approval-record | 34 | every experiment, plan, pipeline and Neptune-load approval |
| phase-commit-misnamed | 2 | 7653bae (leading space), 26e878b |
| human-data-action | 2 | 4d04d13 (gold labels), 492068c (cleanup logs) |
| housekeeping | 1 | 1c35480 (typo in phase-03 human-gate.md) |
| other | 2 | f920af1, 1a162db (Initial commit) |
| human-manual-change | 0 | |

- **f920af1** "Upgrade Scala to 2.13 for Spark": 11 files (build, project/, 4 core sources, 2 core tests). It moved
  sparkAnalytics and core to Scala 2.13 and Spark 3.5.8 to 4.1.1. Owners touched: build-engineer, dependency-updater,
  domain-engineer. Authorship is unresolved: phase-06/prompt.md:98 calls it "a build-engineer change", but
  phase-11/review-report.md:108 says the human made it directly, and phase-11/gate-summary.md records "Disclose only".
  Classified "other".
- **26e878b**: factory-engineer's aws-api to aws-mcp constitutional change. The diff of its 10 control-plane files
  hashes to 55dd54b8…7d86f, which equals the patch sha256 recorded in phase-11 agent-report-23.
- **8ecbb5d and 6b77e8d** start with "phase-15:" and match CADENCE_RE, so they are not in the 41. Each adds one
  approval record (plan-aproval-2.md, misspelt; pipeline-approval-p15-10k-01.md).

## Orchestrator disposition
Accepted. These are model readings under decision-10, not human readings. The human asked that the write-up start next,
so the classifications go to documentation-engineer as they are. f920af1's authorship is reported as unresolved.

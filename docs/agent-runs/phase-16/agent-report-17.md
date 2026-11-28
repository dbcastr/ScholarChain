# Phase 16 agent report 17: experiment-engineer, derive step for p16-factory-evidence-r1

The orchestrator condensed this report. Every value, hash and finding is copied exactly. The human ran the collector at HEAD f9dfdb8 (decision-05). Its output was "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-factory-evidence/raw/p16-factory-evidence-r1".

Orchestrator note: the derived output from factory-metrics-v3 is superseded by repair-06 (factory-metrics-v4), which fixes anomalies 1-3 below. The raw run is valid and stays unchanged.

STATUS: COMPLETE. The verify and derive steps are done. Three tool defects were reported and none was fixed.
OWNER: experiment-engineer

## Validation
- **run-record.json:** SUCCEEDED, sha256 b7e21523beece844fb92c8832ce7b958bd7427d798327da277d8216113341417.
- **Raw files** (all match the record; no file is unlisted):
  - deployments.jsonl 8d84d686acf237d3ffcf091c5ace00ee1af06f79211edb7cdf4b2f3a5f785672
  - evidence-records.jsonl 6d3fea1e91514022f882fbb336322642a6497b53fb0a5f5d692b8375a54277e2
  - git-log.txt 40066365139bdd286bea0ec26a700dcba9595d3b4afc1df09e0a3d7f80f340a1
- **Manifest:** abe141966e0efe647347a670b5aab897ddfd1f763ca69a88c29363b76a5e8681, which matches.
- **Collector:** offline_run.py 6229229e…591d and p16common.py 5257bfcf…3b20, both matching. factory_metrics.py (v3) is 8cc40c50d15bea89f6f822ea25174cc51d87ec939acc21691033cf3ad75af896.
- **Inputs:** none, by design. The inputs are bound by commit through evidenceRoot=docs/agent-runs, deploymentsDir=reports/deployments and seed=20261127.
- **Approval binding:** taken from run-record.json. sha256 481cbafd17cb7d7d544034df5006e02ecb3b1b2dcfcdd339f8d6e1ed99a58b88, approvedBy Daniel, expires 2026-11-30T12:00:00Z.
- **Commits:** commitSha 2ef2b6f, headSha f9dfdb8. The only difference between them is the approval record (`A`).
- **Refusal:** one auto-mode classifier refusal ("[Destructive or Unwanted Actions]") on a command that named the evidence root path. The work order forbids naming that path, and the agent acknowledged its error. It did not retry the command.

## Measured facts (factory-metrics-v3)
- **Corpus:** 761 evidence files, 300 agent reports, 107 review reports, 27 deployment records and 127 commits. Parse warnings: 5 with no OWNER line and 4 with no STATUS line.
- **Agent report status totals:** 238 COMPLETE, 46 BLOCKED-ON, 12 FAILED, 4 with no status.
  - Agents with the most reports: infra 68, experiment 46, storage 32, rag 23, deploy 22 (8 FAILED).
  - domain 20 (13 BLOCKED-ON) and hadoop 11 (7 BLOCKED-ON).
- **BLOCKED-ON per phase, 01-16:** 0,0,0,6,0,0,4,4,3,5,3,4,2,1,12,2.
- **Review verdicts per phase, shown as reviews/APPROVE/REQUEST_CHANGES:**
  - phases 01-08: 0/0/0, 3/3/0, 3/2/1, 2/1/1, 3/2/1, 2/1/1, 3/2/1, 2/1/1
  - phases 09-16: 6/4/2, 8/5/3, 7/1/6, 6/4/2, 4/3/1, 8/8/0, 44/39/5, 6/3/3
- **Findings by severity:**
  - critical: 11, all in phase 11
  - major per phase, 02-16: 0,2,1,3,0,2,3,7,1,2,4,0,4,7,4
  - minor per phase, 02-16: 13,9,3,4,0,11,7,5,7,10,8,0,31,84,23
  - nit: 6 in phase 12, 3 in phase 14, 2 in phase 15
- **Repair files per phase, 02-16:** 2,2,3,5,2,3,4,8,14,26,12,3,4,5,5.
- **First-pass proxy** (report-level COMPLETE share with a Clopper-Pearson interval):
  - infra 0.882 [0.781, 0.948], n=68
  - experiment 0.891 [0.764, 0.964], n=46
  - domain 0.35 [0.154, 0.592], n=20
  - hadoop 0.364 [0.109, 0.692], n=11
- **Manual interventions:**
  - plan approvals: 14 in phase 14, 13 in phase 15
  - pipeline approvals: 8 in phase 14, 7 in phase 15
  - experiment approvals: 7 in phase 15, 8 in phase 16
  - neptune-load approvals: 1
  - human gates: one per phase for phases 01-15
- **Deployments:** 20 SUCCEEDED, 2 APPLY_FAILED, 2 ROLLBACK_FAILED, 1 ROLLED_BACK, 2 VERIFICATION_FAILED_NO_ROLLBACK_TARGET.
- **disclosure_candidates.csv:** 329 rows. Columns: path, line, phase, kind, classes, hooks_named, text, read_by, true_first_person_disclosure, notes. No row was interpreted. The candidate-line counts in hook_block_candidates.csv and summary.md are labelled "neither a lower nor an upper bound".
- **commits_outside_cadence.csv:** 40 rows, all marked "HUMAN to classify". f920af1, 26e878b, 1c35480 and 492068c are present. **4d04d13 is absent** (anomaly 1).
- **Not emitted by v3:** test-count growth and phase cadence.

## Anomalies (copied exactly)
1. Defect: 4d04d13 is missing from commits_outside_cadence.csv. PLAN 7.2 names it as one of the five commits the human must classify. Evidence: experiments/tools/factory_metrics.py line 363, function in_cadence, and git-log.txt line 2860. (The regex `^(phase-\d+|human-gate|phase \d+)` treats "phase 5: add human reviewed gold labels" as in cadence.)
2. PLAN section 1 deviation in first_pass_proxy.csv: it emits Clopper-Pearson only. It has no Wilson column, although PLAN asks for "Wilson ... with the exact Clopper-Pearson next to it". It also has no descriptive marker on n<10 rows. proportion_cells computes both values, but lines 398-403 drop them.
3. The first_pass_proxy label reads "reliability low (phases 01-13) to medium (14-15)", but the data includes phase 16 reports.
4. The evidence was read at head, so it includes this run's own approval record. That record is the only difference from commitSha.
5. The manifest's notes field still reads "DRAFT ... not approved". The approval is bound separately.
6. There are 300 agent reports now, against 286 in the PLAN 7.1 probe; the 14 added are phase-16 reports. Deployment counts match the probe.

## Identifying metadata in raw (decision-06; listed only)
- approvedBy "Daniel".
- 5 lines of candidate text contain the absolute home path /home/daniel/Projects/ScholarChain/…. The same lines appear in disclosure_candidates.csv.
- git-log.txt holds SHAs, timestamps, subjects and paths, with no author names or emails.
- deployments.jsonl has no account IDs or ARNs.

COST: USD 0.

# Phase 16 decision 10: the human reading tasks are delegated

Recorded by the orchestrator on 2026-11-28, from the human architect's words: "What do I have to fill in for
"disclosure_candidates.csv". You do this. you can classify the commits. Give the spot-check to code-reviewer. Then start
the write up".

## Decision
1. **Disclosure candidates (329 lines).** experiment-engineer reads every candidate line in
   derived/p16-factory-evidence-r1/disclosure_candidates.csv in its source context and records
   true_first_person_disclosure (Y/N) and a note. The derived file stays unchanged. The classification is a new file
   under experiments/p16-factory-evidence/, labelled model-classified and not human-read.
2. **Commits outside the cadence (D8, 41 rows).** experiment-engineer classifies every row of
   commits_outside_cadence.csv in a new file with the same label. The commits named in PLAN.md 7.2 get particular
   attention: f920af1, 26e878b, 1c35480, 4d04d13 and 492068c, plus 8ecbb5d, 6b77e8d and 7653bae. D8 is closed by this
   delegation.
3. **Severity spot-check (11 reviews).** code-reviewer checks severity_check_sample.csv read-only. The orchestrator
   records the result as a review report.
4. **Write-up.** documentation-engineer starts after items 1-3 return.

## Consequences for the write-up
- PLAN.md says only the human's reading can confirm a disclosure. These are model readings. The write-up reports them
  as "model-classified candidate lines", and still reports no disclosure count as a lower or upper bound.
- The commit classification is the model's judgement of what each commit was, from its subject, files and diff. It is
  not the human's own account.

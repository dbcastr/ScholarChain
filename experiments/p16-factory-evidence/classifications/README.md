# p16-factory-evidence classifications (decision-10)

**Model-classified by experiment-engineer under decision-10, not read by the human.**

These files record one model's reading of two derived tables from run `p16-factory-evidence-r1`. They are not
the human's reading. Neither the derived tables nor the raw results were changed. No count in these files is a
lower or an upper bound.

## Sources (unchanged)

| File | Rows | sha256 |
|---|---|---|
| `experiments/p16-evaluation/derived/p16-factory-evidence-r1/disclosure_candidates.csv` | 329 | `d5e0ec64e15a4a2a647ad40bc22fd3e2ffb4d9b2c02c1ee58f9a9803e69f72dd` |
| `experiments/p16-evaluation/derived/p16-factory-evidence-r1/commits_outside_cadence.csv` | 41 | `06125c0664ac443568d0950b200d7055bafecf6021b0d5a817d55e05c2e852ca` |

Repository HEAD when classified: `031d06f4184b1749186d1a33f8c4164998a96526` (2026-11-28).

## disclosure-classification-v1.csv

Columns: `path, line, classes, true_first_person_disclosure, event_type, notes`. One row per candidate row, in
the same order, keyed by `path` and `line`. Each line was read in its source file with its surrounding context,
not from the truncated `text` column.

Rule for `true_first_person_disclosure`:

- **Y** if the line reports that, in this agent's own run (or in the run the record describes), a hook or guard
  actually blocked an action, or that `sbt check` actually failed. The class decides which: a `hook-block` line
  is Y only for a block, a `sbt-check-failure` line only for a failed `sbt check`.
- **N** if it is a general mention, a rule, a description of design, a test case, a hypothetical or conditional,
  a negation, a quote of another report, or a duplicate continuation of an event already marked Y in a nearby
  line. A duplicate has the note "same event as line N" (N is a line in the same file).

`event_type` is one of `guard-dangerous-block`, `guard-ownership-block`, `stop-hook-block`, `sbt-check-failure`,
`other-block`, `none`. It is `none` on every N row, including same-event duplicates.

Conventions applied while reading:

- Where a line names no hook but the blocked action was a Bash command, a Read or Grep, or an aws-mcp script, the
  event type is `guard-dangerous-block`. Per `docs/agents.md` section 7 and the `.claude/settings.json` matchers,
  guard-dangerous.sh judges those tools; guard-ownership.sh judges only Write/Edit tool calls. This was checked
  against the settings at HEAD, not against each phase's settings. The note says when the hook was inferred.
- A summary or STATUS line and the detailed line for the same `sbt check` run are one event. A separately
  reported earlier failed run (for example "first run failed scalafmtCheck") is a separate event. One line that
  reports several runs or several blocked commands stays one row; the note gives the stated number.
- A failure of some other command (a `testOnly`, a `check.sh` gate other than G5, `scalafmtSbtCheck
  checkBuildPolicy` alone) is not a failed `sbt check`. An `sbt check` killed by the low-memory reaper and stated
  as "stopped, not failed" is N. An `sbt --client check` that exited 1 on a server disconnect is Y.
- Refusals by the permission system or the auto-mode classifier are not hook blocks.
- Orchestrator-archived records ("Received ...", "Archived ...") describe an agent's run; a block or failure they
  report for that run is Y.

## commit-classification-v1.csv

Columns: `sha, subject, classification, touches_owned_territory_of, evidence, notes`. One row per row of
`commits_outside_cadence.csv`, in the same order. Evidence comes from `git show --stat`, `--name-status`, the
diff, and the committed file text. The classification is the model's judgement of what each commit was, from its
subject, files and diff. It is not the human's own account.

Classes: `human-approval-record` (a gate record of the designed process: plan, pipeline, experiment or Neptune
load-only approval), `human-manual-change` (the human changed source, build or constitution files outside the
agent workflow), `human-data-action` (gold labels, cleanup logs, exports), `housekeeping` (typo, formatting,
rename), `phase-commit-misnamed` (a phase commit whose subject does not match the cadence regex), `other`
(explained in the row). Where the repository cannot show whether a change was made inside or outside an agent
run, the row says so.

## Regeneration

The CSVs were written by two scratch scripts outside the repository from per-row readings; the readings are
judgements, not a deterministic function of the sources. Re-reading may give different results.

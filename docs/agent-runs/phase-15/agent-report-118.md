# Phase 15 agent report 118: experiment-engineer, review-report-32 findings 1, 5 and 6 fixed in derive.py v11 (work order 98)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = 2d774fd5f479e4dff1a51daecb9316cf2115fc67d8629d3806d54b3369aca6b4.
- test_derive.py: OK (45 tests per the agent).
- derive.py mtime 03:30:04 CST, after the start of infra-engineer's check 20261126T092717Z (03:27:17 CST). A fresh check.sh is needed after both work orders (finding 7).

STATUS: COMPLETE (finding 7 deferred until infra-engineer finishes)
OWNER: experiment-engineer

## Fixes
- **Finding 1:** history_events, the emr-steps list and load_requests return None when the source is absent, unreadable, a placeholder or has no list. The dependent counts become null with a reason field: execution failureEvents and states; C sessions, re-runs, active seconds and the history column; A/B steps and failedSteps; D requests, ok, errors, outcomeUnknown, levels and recomputed outcomes. A readable empty list is still a measured 0.
- **Audit of other readers:** the same pattern was fixed in:
  - ER preflight counts and versions, and burstProjection preflight versions;
  - jobCounters;
  - A/B scale-event counts;
  - C backlog pairing;
  - D periods above target and the scale flags;
  - F samples, episodes and dead-letter counts;
  - Neptune stateWindows.

  Placeholders no longer crash or refuse; wrong-shape records are refusals.
- **New omittedOutputs mechanism:** a table whose only source gives no data is not written empty. It is listed with its reason in summary.json, derived-manifest.json and summary.md.
- **Finding 5:** with instance groups unavailable, emr_instances.csv role and added/removed cells are empty, removalReasonCodes is null, and emr_instance_events.csv is omitted with the rolesUnknown reason.
- **Finding 6:** every listed raw file, .csv included, is decoded as UTF-8 in the unreadable-file check (a NUL byte in a .csv also counts). A csv.Error in requests.csv is a refusal. main catches UnicodeDecodeError, csv.Error and OSError ("FAILED unexpected …", exit 4).
- **Generator:** stays v11 (never used for a committed derivation).

## Tests
- 45 OK; 39 before.
- Against the reviewed v11, 10 test methods fail (the 6 new plus 4 updated). All 12 mutants were caught.

## r1
- The raw files and the derived directory are byte-unchanged.
- Under the final v11 in scratch, output is deterministic. queue_timeline.csv and queue.svg are omitted (no cloudwatch.json; v10 wrote header-only files). stages, failures and embed_sessions are byte-identical.

## Risks
- Consumers must check omittedOutputs, because the set of output files can vary.
- The diff is large because of the audit: derive.py +780/−191.

# Phase 11 repair 16: code-reviewer re-review of the complete Phase 11 diff

## Rerun evidence from the previous step

- `agent-report-13.md` (dataset-engineer, F7): `STATUS: COMPLETE`.
- `sc_capped_curl` limits every sample, metadata and API download two ways: `curl --max-filesize` and a `head -c cap+1` sink that does not depend on the curl version.
- `sc_fetch_range` refuses anything except a 206 with exactly the requested bytes.
- Two more gaps found and fixed:
  - `sc_curl` returned 0 after a failed curl when called inside `if`.
  - Full downloads had no byte cap; they now use `sc_fetch_full`.
- New offline suite `datasets/scripts/tests/test-bounded-transfers.sh`: 28/28 pass, using a loopback stub server. Against the HEAD `common.sh`, 25 of 28 fail, which reproduces F7.
- `validate-datasets.sh`: OK. Validator self-tests 48/0, fetch-script tests 12/0, bounded-transfer tests 28/0.
- **`sbt check`: exit 0** (537 s), markTestRun touched. Counts are unchanged from test-report-02.
- New risk, not routed (does not block): `aws s3 sync` in `fetch-openalex.sh --full` can copy objects outside the manifest.

## Status of first-pass findings

Every first-pass finding now has an owner report and rerun evidence:

| Finding | Owner | Reports |
|---|---|---|
| F1 | domain → storage → rag → spark, then services and test follow-ups | agent-report-07 to 12, test-report-02 |
| F2 and D2 | entity-resolution-engineer | agent-report-06 |
| D1 | storage-engineer | agent-report-05 |
| D3 | domain-engineer | agent-report-03 |
| B1 | build-engineer | agent-report-02 |
| F3 to F6 | factory-engineer (diff prepared for human ratification) | agent-report-01 |
| F7 | dataset-engineer | agent-report-13 |

## Owner and change

- code-reviewer, fresh context, read-only.
- Scope: the complete uncommitted diff against HEAD 96654ed, including untracked files. That covers `tests/**`, the hook diff and every repair.
- No sbt or JVM run and no writes.
- The verdict is archived as `review-report-02.md`.

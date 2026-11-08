# Phase 11 repair 22: human decisions after review-report-04; last bounded guard round and R2-4

## Rerun evidence from the previous step

`review-report-04.md` (code-reviewer, fourth pass): `VERDICT: REQUEST_CHANGES`.

- **F3, the reviewer's read-only fence:** CLOSED.
- **Shared floor:** NOT CLOSED.
  - Critical findings 1–8:
    1. The wrapper depth limit fails open.
    2. Option arguments of xargs, flock and timeout are not handled.
    3. A shell -c string can take its command name from a positional parameter.
    4. Only the first find action is checked.
    5. `VAR=` assignments with quoted values are stripped wrongly.
    6. git config injection is not refused.
    7. The R4-4 glue relaxation reopened R3-1 for non-empty fragments.
    8. Brace prefix, suffix and sequence forms, and the ANSI-C escaped-quote crossing, are not covered.
  - Major findings 11–12: docs/agents.md overstates the coverage, and test cases are missing.
  - Minor findings 9–10: section 6 over-blocks the reviewer's grep, and docs/agents.md still gives the wrong residual example.
- **Production diff:** approved since review-report-03; no production file changed after it.

## Human decisions (AskUserQuestion answers, this session)

| Item | Decision |
|---|---|
| Hook diff | **"One last bounded round"**: factory-engineer fixes the cheap fail-open and soundness items and rewrites the docs to state that section 7 is best-effort and the permission prompt is the boundary. code-reviewer does one final review. The human then ratifies, with the remaining gaps documented. |
| R2-3, ER policy label | **"Accept and record"**: keep `er-policy-v2`; record that the confidence cap belongs to it. No change routed. |
| R2-4, OpenAlex full sync | **"Fix now"**: dataset-engineer limits `aws s3 sync` to the manifest's files, with offline tests. |
| GET /v1/explain uncertainty label | **"Keep status only"**: explain is the audit view, and answer-bearing responses carry the label. No change routed. |

## Owners and changes (in parallel; only dataset-engineer may run sbt)

**R5, factory-engineer.** Findings 1–12 of review-report-04, bounded:
- Depth over the limit refuses.
- An option not known to take no argument refuses (xargs, flock, timeout, and git_gate's qwords).
- An inner or outer command word containing `$` or `__CMDSUBST__` anywhere refuses.
- `VAR=` assignments are stripped with quotes taken into account.
- Every find action is checked; a segment whose first word is a find action word is a continuation or refuses.
- git config injection (`-c`, `--config-env`, `GIT_CONFIG_*`) refuses for agents, apart from a short list of safe keys.
- Unquoted braces refuse in floor-family segments, or the brace variants are dequoted and prefix, suffix and sequence forms refuse.
- The ANSI-C regex is fixed.
- Cases are added for every item.
- docs/agents.md §7 says plainly that section 7 is best-effort and the permission prompt is the boundary, and the expansion-class table is made accurate.
- The section 6 over-block of the reviewer's grep is fixed if that is cheap and safe.

**R2-4, dataset-engineer.** `datasets/scripts/fetch-openalex.sh --full` transfers only the objects listed in the manifest (an include list, or one `aws s3 cp` per object), with the total bounded by the manifest size. Offline tests cover this, and the `common.sh` header claim is made accurate.

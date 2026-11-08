# Phase 11 repair 24: human decisions after review-report-05; small guard fix set (R6) and N10 wording

## Rerun evidence from the previous step

`review-report-05.md` (code-reviewer, final review) returned `VERDICT: REQUEST_CHANGES`, for the constitutional hook diff only.

- **Production diff:** approved (review-report-03, unchanged since).
- **Datasets R2-4:** CLOSED. Only minor N10 remains.
- **Hook diff:** strictly stronger than HEAD; F3 holds. Open findings:
  - N1, critical: floor-family detection is not normalised (path or quoted command names), and comma braces glued to a prefix are not refused.
  - N2, N3, N5 and N6, major: wrapper forms that are not resolved, the assignment-escape forms, a GIT_CONFIG_PARAMETERS regression from R4, and missing cases.
  - N4, major: options after `bash -n`, and the residual of allow-listed build commands.
  - N7–N9, minor.

## Human decisions (AskUserQuestion answers, this session)

| Item | Decision |
|---|---|
| Hook diff | **"Small fix set + docs, then gate"**. factory-engineer fixes the listed items, adds cases and makes the docs exact. A narrow code-reviewer review then checks only those items. The phase then goes to the human whatever that review finds. |
| N10 | **"Fix wording now"**. dataset-engineer clarifies the docs only; validate-datasets is the gate. |

## Owners and changes (in parallel; neither runs sbt)

### R6, factory-engineer

| Finding | Change |
|---|---|
| N1 | Normalise the command word once (dequote, basename) for FLOOR_FAMILY_RE, seg_floor_family, glue_floor_check and the brace test. Do not delete quoted spans before the family test. Refuse comma braces glued to a prefix. |
| N2 | Take the basename in normalize_segment, extract_inners and the rm gate. Treat any short-option bundle containing `c` as `-c` for shells and `script`, and for flock after the lock file. Fail closed on an unparsed timeout duration, an unresolved find continuation, and an empty xargs inner command. |
| N3 | ASSIGN_RE handles backslash escapes. Run the quote-aware walker whenever a quote is present. |
| N4(a) | Refuse any option after `bash -n` / `sh -n` for every actor. |
| N4(b), N4(c) | Document agent-authored code that runs through allow-listed build commands, and script files or Makefiles, as a named residual covered by review. |
| N5 | Refuse `GIT_CONFIG_*=` by prefix, and GIT_EXEC_PATH. Name the repo-config route as a residual. |
| N6 | Add cases for every item above, plus the missing R5 cases listed in N6. |
| N7, N8 | Fix if cheap (stop the `-c` scan at the git subcommand; make seg_floor_family per segment). |
| N9 | Document core.pager as a command-string carrier. |

docs/agents.md §7 must match the code exactly.

### N10, dataset-engineer

Wording only in the fetch-openalex.sh header, common.sh:31-35 and README.md:34:
- the byte bound depends on S3 honouring the Range request, checked after receipt;
- "stops before any transfer" applies per object.

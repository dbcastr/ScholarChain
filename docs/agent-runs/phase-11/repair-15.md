# Phase 11 repair 15: F7, byte cap for range downloads (dataset-engineer)

## Rerun evidence from the previous step

- `test-report-02.md` (test-engineer rerun): `STATUS: COMPLETE`.
- **`sbt check`: exit 0** in 549 s, ending "markTestRun: all check steps passed".
- Results by project:

  | Project | Result |
  |---|---|
  | core | 380 |
  | core2_13 | 380 |
  | entityResolution | 140 |
  | storage | 399 (2 ignored) |
  | rag | 270 (3 ignored) |
  | services | 196 |
  | hadoop | 101 |
  | sparkAnalytics | 137 |
  | adversarialTests | 285 |
  | sparkAdversarialTests | 15 |
  | contractTests | 5 |

- 26 new tests: Spark known-graph suites (bridge, k-core, degree, components, paths, oversize teams at, below and above the limit, empty input) and the F1/F2 cross-module suites.
- The first-pass D1, D2 and D3 tests now pass. No production defect was found and no expectation was loosened.

## Finding routed

- **F7 (minor, `review-report.md`):**
  - `datasets/scripts/common.sh:101-121`: `sc_fetch_range` has `--max-time` but no byte cap.
  - A mirror or proxy that ignores Range and returns 200 with the full body (the ORCID summaries tarball, or dblp.xml.gz) streams for up to 120 s before the size check rejects it.

## Owner and change

- dataset-engineer, fresh context.
  - Cap range transfers: either `--max-filesize`, or abort unless the response is 206. Check the other fetch helpers for the same gap.
  - Add a dataset-validation test that needs no network, for example a local stub server, or shell-level tests of the helper's guard.
- Edits only under `datasets/**`.
- Gate: the dataset validation tests, `bash -n` on the changed scripts, and `sbt check` (currently green) still green.

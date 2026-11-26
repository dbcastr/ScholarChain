# Phase 15 work order 89: experiment-engineer, fix review-report-30's four minor findings

Issued by the orchestrator on 2026-11-26. The human prefers fixing minor findings over deferring them.

## Fixes (experiments/README.md only, unless stated)
1. README.md:1055-1060 ("Budget"): state that D (both parts) needs the services rebind to p15-10k-07 (work order 88, then plan and deploy) and that A, C and F do not. Or mark the section superseded by "Current system and readiness (work order 86)". Do not leave a contradiction.
2. README.md:178-181: approval records name `git_sha` = the current HEAD at approval time (the commit holding the earlier runs' committed evidence), with the record committed alone as its child. Cite common.sh:78-83 and 189-196.
3. README.md:82-83: cite CollaborationWorkflow.scala:1120 (`storage.researcherNameIndex(erRunId)`) and StorageComponents.scala:115 for the ER binding, instead of ResearcherResolver.scala:238.
4. README.md:18: restate the manifest rule as the enforced one (lib/experiment.sh:113-116: no URL, backquote, `$(` or backslash; bounds only, the runner never executes notes text).

**Keep the manifests unchanged** so their sha256 values stay as reviewed:
- A e868084c…
- C 82fc90b3…
- F 575ded2a…
- d-query-load e3132b9c…
- d-query-scaling 83e4ec0c…

## Constraints
- Write only experiments/README.md.
- infra-engineer is concurrently working in infra/ and scripts/ (work order 88); do not touch them.
- No gated scripts, no AWS, no commit.
- Re-run `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` and report its output.
- Report `git diff HEAD -- experiments | sha256sum` and the sha256 of each manifest, to show they are unchanged.

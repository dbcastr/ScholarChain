# Phase 15 review report 34: code-reviewer, confirmation of the review-report-33 minor fixes (work order 104, prompt-only; APPROVE, no findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.
- **Scope:** against HEAD 80743fd, on the frozen tree.
  - experiments diff d4224004…eb89 and infra+scripts diff 8a2163bd…c247, both confirmed;
  - untracked test 857a67c8… and fixture fb619c1a…;
  - r1 run-record.json 586c70ca… and summary.md 132e81f3… unchanged, with every r1 file dated 02:14-02:15.

VERDICT: APPROVE

## Verified fixed
1. **The A/B and D diagnostic counts** are null without an export, with reasons (derive.py:1620-1625, 1682-1683, 1701, 2080-2084). An empty-series export keeps measured zeros. Deterministic.
2. **Re-derive removal** (derive.py:2756-2778):
   - candidates are only out.omitted keys, which are literals, and each is checked as a plain basename;
   - out_dir is already checked against raw trees;
   - a symlink is unlinked, not followed;
   - a non-file is refused (exit 3) before any write;
   - removal is sorted.

   Tests at test_derive.py:1529-1587. r1 was not re-derived.
3. **The three CloudWatch tables** are listed in omittedOutputs (derive.py:665-674); the neptune.svg exclusion is justified.
4. **write-through:** sc_retry is unwrapped, so each attempt truncates `.partial`. "$@" passes through intact, exit codes are unchanged, and retry warnings go to stderr. All six retried call sites pass sc_retry directly; s3_get retries into its own temp file. The comments are accurate.
5. **Comment stripper** (test-experiment-cli-ops.sh:138-177, cases 192-232): it handles #, // and /* */ outside strings and nested templates. The ways to fool it fail closed or need constructs the policy does not use.

## Risks
- derive's symlink branch is correct by inspection but untested.
- The stripper's residuals (heredocs, single-line blocks, comment tokens inside ${}) are backstopped by the tftest pin.
- A retry hidden behind another function is not unwrapped; the static check covers the runner's call sites only.
- The IAM change still needs a human-approved plan (1 in-place aws_iam_role_policy update) before A and B can run under the approved role.

# Phase 15 decision 13: defer the two review-18 comment minors; proceed to deploy 6 (recorded by the orchestrator, 2026-11-24)

- Review-report-18 returned APPROVE for the work order 33 diff (00248d74…) with two stale-comment minors:
  - scripts/README.md:584;
  - scripts/tests/test-terraform-course-inputs.sh:11.
- The orchestrator recommends deferring them, as in decision-12:
  - Both are comment-only and change no behaviour.
  - Fixing them now would invalidate the 12/12 scripts/check.sh pass on this tree (about 27 min to rerun) a day before the deadline.
- They join the deferred fix batch, together with the review-17 minors at experiments/README.md:172 and :829.
- The 50K export-bound and memory claim (review-18 risks; agent-report-67) must be revisited before any 50K run. It does not affect the 10K rerun.

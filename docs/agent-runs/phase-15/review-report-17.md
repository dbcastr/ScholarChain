# Phase 15 review report 17: code-reviewer, change set of work orders 27-30

Archived by the orchestrator on 2026-11-24, condensed from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: read-only adversarial review of the uncommitted change set against HEAD b79ca9c; combined `git diff | sha256sum` 685f42ee1ef67e80de1cd10713674287322d80ba1a19a6b35e041a132b5ecdf9 (verified), 17 files, +1244/-162.

TEST RESULTS: not run (read-only). target/check/20261124T080318Z-b79ca9ce0d47/summary.json: gitSha b79ca9c, treeDirty true, passed true, 12/12 gates. `find -newer` found no source change after the check started.

VALIDATION RESULTS: every documented number was recomputed and matches:
- v2: floor 3,828,338,800 B, recommendation 5.35 GiB;
- v1: 2.66 GiB, 16.8% below the observed 3280 MiB;
- the factor 1.1622;
- the 50K projections 17.83 / 26.74 / 30.57 / 45.86 GiB;
- 6 GiB = 1.12× the recommendation.

VERDICT: APPROVE (3 minor documentation findings)

FINDINGS:
1. minor | experiments/README.md:172 | The table says the 10k heap is 10; variables.tf:843 says 6. It predates this change, but the same table is edited. Owner: experiment-engineer. Fix: "10k: 6; 50k: 12".
2. minor | experiments/README.md:829 | The new v9 limits bullet says the stage script accepts only v1. Work order 29 in the same change set accepts v2, so the bullet is stale on arrival. Owner: experiment-engineer. Fix: say v2 is recorded since work order 29, or remove the bullet.
3. minor | infra/terraform/README.md:117 (the sentence "The other types are derived …") | It now ends the new "10K heap evidence" paragraph instead of the ER-headroom paragraph. Owner: infra-engineer. Fix: move it back after line 824.

VERIFIED (no defect):
- **Integrity before policy:**
  - ResearcherNameIndexLoader.scala:708-765 checks tainted, then DECISIONS_INCOMPLETE, then NOT_ACCEPTED;
  - row-level RUN_MISMATCH, POLICY_MISMATCH and MISSING_PROVENANCE leave the researcher incomplete;
  - MatchOutcome has exactly 4 values.
- **Ordering and idempotency:** the exclusions report is written put-if-absent before the gate and before DynamoDB (LoaderCommands.scala:589-606); the rerun is idempotent; the zero-candidate guard gives exit 4 with no write.
- **IAM:** iam.tf:385 and 438-447 cover the key; no key collision is possible.
- **Contract:** the Scala line, the stage regex, the derive regexes and half-up rounding agree; the mirror test pins them; no v1 literal remains outside the historical notes; no consumer of the `rejected` or `rejectCodes` fields exists.
- **Tests:** they would fail on regression in all four parts.
- **Ownership:** every part stays inside its owner's paths.

RISKS:
- No bound on the excluded share (human decision; agent-reports 60 and 62).
- Do not rerun NameIndexLoad alone on ER run run-83b49299….
- One-point calibration; thin 10K margin; 50K at 12 GiB is INSUFFICIENT under v2.
- A rare `%.2f` tie could raise a false INCONSISTENT flag.
- Known-version lines with a malformed body are not flagged in summary.md.

NEXT GATE: route the minor findings (no re-review needed for documentation-only repairs); the human commits.

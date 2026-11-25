# Phase 15 decision 15: defer review-21's three minor documentation findings (orchestrator proposal; the human ratifies at commit)

Recorded by the orchestrator on 2026-11-25.

**Superseded on 2026-11-25:** the human declined the deferral ("Lets also fix the three minor findings"). All three findings are routed to infra-engineer in work order 57. The cap sign-off point below still stands.

- Review-report-21 approved the 10K-rerun fix (work orders 53 and 54) with three minor documentation findings: a stale 720 cap in README:1031, worst-case cost figures at the old Neptune bound, and an incomplete "shared by" list. None has a runtime effect.
- Fixing finding 3 in the config comment would change the deployed config sha again. Fixing the others would change the reviewed diff sha and need another check.sh run, which costs time against the Sunday deadline.
- The human asked to hold documentation work until the 10K run succeeds.
- **Proposal:** commit the reviewed diff (sha256 6b40edea…) as it is, and route the three findings to infra-engineer in the documentation pass after the 10K run.
- The human must still sign off on the pipeline_timeout_minutes validation cap raise from 720 to 750 (a cost decision per infra/terraform/README.md:889-893). The worst-case Fargate cost grows by about USD 0.04 per run.

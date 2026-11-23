# Phase 15 decision 06: run the experiments on a larger dataset

Recorded by the orchestrator on 2026-11-22 from the human architect's instruction in the Phase 15 session.

- Human instruction (verbatim): "Yes get a bigger data set to run the experiments."
- Context:
  - Every Phase 15 manifest used the bounded 256 KiB sample corpus. B was blocked for lack of a larger input.
  - The spec's "Required dataset scope" (docs/assignment/scholarchain-spec.md:455-467) recommends at least 100,000 DBLP works in the functional run, 1,000,000 graph edges in the scale experiment (subject to course budget), and 10,000 text chunks embedded. A smaller final scale requires instructor approval and a written explanation.
- Commit state: C1' is committed as 5c60817 ("phase-15 experiment-engineer: data pipeline and elasticity experiments") and not pushed. The orchestrator advised against a soft reset: the dataset change lands as a follow-up commit, and the S3-backend plan and deploy run at the newest commit.
- First step (orchestrator default): a scoping pass by dataset-engineer (work-order-05-dataset.md). It reports sizes, time, cost, the configuration values that change and their owners, and the upload route. No bulk download happens until the human approves the scope.
- Human addition (2026-11-22): "I probably don't have enough storage on my laptop. I want to probably download on my bigger PC." The bulk download will run on the human's other machine. Work order 05 was extended by message: give disk space per tier, the tools that machine needs, whether data can stream straight to S3, and which files must come back to the repo.
- Sequencing consequence: the plan, deploy and baseline pipeline run wait until the larger input and its configuration are committed, so that one deploy covers Neptune, autoscaling and the new input.

# Phase 15 decision 22: experiment B and the 50K run are not performed; both are reported as limitations

Recorded by the orchestrator on 2026-11-27 from the human architect's words: "Yeah that's fine we just have to mention to put B as a limitor."

## Context
- Experiment A (a-p15-10k-07-r1, agent-report-123) computed derive's burstProjection under the decision-08 rule. allConditionsMet is false:
  - **ER heap:** 26.74 GiB linear (103.21 GiB quadratic sensitivity) against the 12 GiB burst heap;
  - **export:** 5,325,410 records against the 2,500,000 limit.
- B (Hadoop and Spark burst) depends on the 50K run.

## Decision
- **No 50K run and no experiment B in this project.** Both are reported as limitations, B explicitly, as the human asked.
- The write-up presents A's measured projection as the evidence, with the paths to 50K the orchestrator outlined, cheapest first:
  1. a larger EMR primary node (capacity, not a fix);
  2. a compact in-memory representation in entity resolution;
  3. partitioned or distributed resolution;
  4. tighter blocking.

  The separate export-limit or streaming change is needed in every case.
- Spec scale (docs/assignment/scholarchain-spec.md:467): "A smaller final scale requires instructor approval and a written explanation of the limiting factor." The human owns the instructor-approval step. The written explanation is A's projection.
- documentation-engineer carries this into the Phase 17 limitations, next to E (decision-16), the minimum-capacity deviation (decision-18) and the planner defect (decision-21).

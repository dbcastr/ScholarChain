# Phase 15 agent report 133: experiment-engineer, e0-fused-retrieval tooling and derive.py v13 (work order 118 part B; questions, labels and manifest wait on the human's export)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = 6992600203b0e9304f67bd64ec5369dae0466572b9d0a40d50d2e817c1e7f52c (tracked files).
- **New files:**
  - build_labels.py d100cc3f…e6e7
  - extract_inputs.py c31afc9b…c043
  - inputs_provenance.py 145487ef…3b57
  - test_build_labels.py 31d1cb3a…1f
- derive.py v13 is 2c89872e…cad6.
- test_derive.py: OK (56 tests). test_build_labels.py: OK (8 tests).

STATUS: COMPLETE for the code, tests, README and re-derive. BLOCKED-ON the human's export for the questions, labels and manifest.
OWNER: experiment-engineer

## Change
- **derive.py v13:**
  - **query-set scoring:**
    - graph: set precision and recall (@K on the served order, plus a recall variant that counts omitted items);
    - semantic: P@K, Hit@K, RR and nDCG@K by distance; recall not measured;
    - per-question checks: plan, identity, abstention, exact top-N, path validity;
    - answer by-products: claim support, identifier and numeric accuracy;
    - seeded bootstrap 95% CI.
  - Only httpStatus 200 with bodyKind json is judged. Others are counted as `evidenceLinesNotJudged`, never 0.
  - **review-report-35 minor findings 1-5:** fixed and tested.
  - **Per-experiment synthesis bound:** d-query-load 8, d-query-scaling 10; null for an experiment without one.
- **d-query-scaling r1 re-derived with v13:** raw sha256s unchanged; reproducible under `diff -r`. The misleading "ABOVE THE DESIGN BOUND" line is gone (bound 10, 0 minutes above). A, C, D-load and F stay at their generator versions, per the README rule.
- **New tools:** build_labels.py (deterministic; enforces the runner's questions.json rules; binds labels through `labels.questionsSha256`), extract_inputs.py (scratch case) and inputs_provenance.py (any dataset list).
- **README:** the review-report-37 deferred items (options-table banner, stale A and F rows) and the e0 sections.

## Findings
- **Planner defect (owner rag-engineer; not blocking).** A researcher ID right after a person cue ("coauthors of sc-researcher:…", "research of …", "communities of …", "coauthored with …") is read as an unparsed name, so the workflow abstains.
  - The cue regex stops at ":" and captures only "sc-researcher". That fragment fails coveredBy, becomes an unparsed name, and causes an abstention.
  - Code: QueryPlanner.scala Ref/PersonCues (about lines 396-411), coveredBy (about 270-275), the unparsed branch (about 285), CollaborationWorkflow.scala:292.
  - Confirmed with the same Java regexes in jshell; not observed in the cloud.
  - Mitigation in e0: subjects are named by unique display name. Probes q11 (ID after "coauthors of") and q33 (ID with no cue) keep the defect measured.
- **Institutions are measurable:** institution names are in graph-nodes, and AFFILIATED_WITH, AUTHORED and HAS_TOPIC edges are in graph-edges, so both datasets are added to the export. semantic-summaries is unused: runtime vectors are rag-rendered units with other chunk IDs.

## Planned question set (33; all 11 spec categories)
- coauthor-breadth 3; collaboration-intensity 1; maximum-team-size 3; direct-collaboration 4 (incl. probe q11); shortest-path 3 (incl. a no-path control);
- components 2; communities 3; bridge-researchers 2; coreness 1; temporal-change 2; topics 2; institutions 2;
- evidence-semantic 2; evidence-identity 2 (unknown name, ID probe q33); evidence-window 1 (abstention expected).
- Topic and institution filters select only semantic summaries in the planner's documented rules. So q26 and q27 graph scores measure that gap, and q25 and q28 graph scores are "not measured".

## Planned manifest
- questionCount 33; costBoundUsd 3.30 (expected about USD 0.5); maxDurationMinutes 75 (expected about 25 min, worst case about 60.5).
- pause 20 s; maxEvidenceReadsPerQuery 250 (up to 200 graph plus 45 semantic, so every semantic item is judged); evidenceReadsPerSecond 5; metricPeriodSeconds 60.

## Risks
- A display name unique in the graph may still be AMBIGUOUS in the ER name index.
- The runner's CIDR leak rule could flag evidence text.
- The labels measure serving fidelity against the same Spark run, not real-world truth. The name-key rule is ASCII-only.

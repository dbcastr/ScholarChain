# Phase 15 agent report 130: experiment-engineer, fused-retrieval evaluation design proposal (work order 116, prompt-only; design only, no files changed)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report (decision-19).

STATUS: COMPLETE
OWNER: experiment-engineer

## API (read-only code review)
- **POST /v1/query** returns `answer.evidenceIds` (graph IDs first, then semantic) and per-claim evidence IDs, with no types or scores (Wire.scala:100-113; Answer.scala:175-183).
- **GET /v1/explain/{queryId}** returns `graphEvidenceIds`, `semanticEvidenceIds`, `omittedEvidenceIds`, `scoreComponents` (type, section, score), plan, operations, identity outcomes and per-claim verification (ReadServices.scala:219-269).
  - It is principal-scoped (the asker only), and the plan expires after 24 h (QuerySession TTL 86,400 s), so the runner must read explain immediately.
- **Semantic list:** truly ranked by cosine distance (lower is better) after the 12,000-token budget. Hits cut by the budget appear only as a count.
- **Graph list:** not relevance-ranked. It is ordered by (fact-type priority, referenceId) and cut to 200 items and 6,000 tokens, with the rest in omittedEvidenceIds. Ranking facts carry their rank in the fact text.
- **GET /v1/evidence/{id}?bundleId=…** returns the type, referenceId, researcherIds, workId, window, graphPath, score and content (up to 4,000 code points). It does not return communityId or topicIds.
- The smoke-test key holds query:write, explain:read and evidence:read.

## Proposed design
- **Questions:** 36, from templates filled deterministically, mostly with `sc-researcher:` ID tokens: rankings 5; bridge, team-size and coreness 3; direct coauthors 5; shortest path 4; community or component 5; temporal 3; semantic explanation 5; topic and institution 4; abstention controls 2. Plans are pre-registered, and plan accuracy is scored.
- **Ground truth:**
  - the p15-10k-07 Spark load exports (JSONL gz) in s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-ae9b974a…/load-exports/ (researcher-metrics, coauthor-edges, semantic-summaries);
  - optionally the DynamoDB ranking items and an S3 Vectors catalog (`list-vectors` availability is UNVERIFIED).
  - **No agent principal can read these** (operator role, read-only profile KMS-denied). The human exports them with the broader role (a decision-17 deviation) into experiments/<id>/inputs/ with SHA256SUMS and provenance.
- **Labels:** deterministic rules in a committed `build_labels.py`:
  - rankings recomputed with value descending and ID ascending;
  - coauthor neighbour sets graded by weight;
  - BFS path length;
  - community or component membership;
  - semantic relevance by researcherIds, workId, communityId and topic.
  - Optionally, about 60-90 items labelled by the human (rubric 0/1/2, blind to rank), about 45-60 min.
- **Execution:** a new runner kind `query-set` (infra-engineer: scripts/run-experiment.sh, scripts/lib/experiment.sh, tests).
  - A committed questions.json bound by `questionsSha256` in the manifest.
  - One question at a time: POST query, then GET explain, then evidence reads, then a pause.
  - Raw files: responses.jsonl, explain.jsonl and evidence.jsonl. **Response bodies are kept, unlike D; this needs explicit human approval.**
  - No Terraform, IAM or deploy change, and no new AWS CLI operation.
- **Scoring (derive v13):**
  - P@K, R@K, Hit@K, RR and nDCG@K for K ∈ {1, 3, 5, 10};
  - set metrics for the graph list, and rank metrics only for ranking facts;
  - exact top-N, path validity, identity, plan and abstention accuracy;
  - seeded bootstrap 95% confidence intervals;
  - answer-quality by-products: claim support, identifier and numeric accuracy, abstention quality, and an optional human 1-5 rating.
- **Cost:** bound 36 × 0.10 = USD 3.60; expected about USD 0.5-0.7. Pacing is about 25 s per question (at most about 2.4 first attempts per minute); the run takes about 15 min, at most about 35.
- **Time:** about 14-18 h elapsed (runner 3-4 h plus review 2-3 h; labels, questions, manifest and derive 4-5 h plus review 1.5-2 h; human export about 1 h; run about 1 h; labelling about 1 h; derive and review about 0.75 h).

## Minimum version (recommended if time is short)
- 20 ID-form questions: rankings 6, direct coauthors 4, paths 3, community 3, semantic explanation 2, abstention 2.
- Deterministic labels only. Ground truth is only the researcher-metrics and coauthor-edges exports. No catalog export and no human labelling.
- Semantic results are P@K, MRR and nDCG by rules; semantic Recall is reported as not measured.
- The `query-set` runner kind is still required. It saves about 3 h and removes the S3 Vectors uncertainty.

## Limitations (for the write-up)
- Fused only.
- The graph labels come from the same Spark run, so they measure serving and planning fidelity, not real-world truth.
- The graph list is unranked; profile retrieval is filter-based; semantic recall is measured after the budget cut.
- 10,250 of about 78K units are embedded; n is small; there is one run.
- Direct-coauthor graph truncation is ordered by edge ID, not weight, so graph recall should be low for high-degree researchers. That is a finding to report.

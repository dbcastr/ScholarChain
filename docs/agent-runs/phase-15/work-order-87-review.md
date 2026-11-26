# Phase 15 work order 87: code-reviewer, review the experiments refresh (work order 86)

Issued by the orchestrator on 2026-11-26 after agent-report-110.

## Scope
Read-only review of the uncommitted experiments/** diff against HEAD b90f754. `git diff HEAD -- experiments | sha256sum` = fd50d0ed3e763cc18b364124206fb2215b0f221f2d17c09835abe39998430c20. Confirm the hash.

## Focus
- **derive.py v10 and test_derive.py:**
  - correctness of the PIPELINE EXECUTION line;
  - null-not-zero for missing embedding-model series;
  - the burstProjection text change keeps the numbers unchanged;
  - byte-identical output on a re-run;
  - the raw-tree refusal is still intact;
  - do the new tests bite?
- **Manifest notes:** every factual claim checks against committed evidence:
  - the p15-10k-05 and p15-10k-07 run manifests and reports;
  - deploy 8 and deploy 12 outputs.json (non-secret keys only);
  - course.tfvars;
  - the cited Scala lines (QueryJobQueue.scala, QueryWorker.scala, Composition.scala, GraphStages.scala, ResearcherResolver.scala, SemanticContextBuilder.scala, Evidence.scala);
  - run-experiment.sh:258-271 and 567;
  - metrics.sh:104-110.
- **The readiness finding:** is the services binding really what the D queries depend on, and is the rebind of services_graph_run_id and services_er_run_id sufficient?
- **C on a FAILED source run:** is it accepted by the runner, and reported honestly?
- Do the notes respect the manifest schema (sc_experiment_manifest_errors in scripts/lib/experiment.sh): length, forbidden characters, no command, path or URL?
- Ownership.

## Constraints
- No sbt, no gated scripts (do not run scripts/run-experiment.sh, not even --validate-manifest), no AWS.
- Never print the client CIDR, the budget address or any secret.
- Return APPROVE or REQUEST_CHANGES with file:line findings.

# Phase 15 agent report 54: incident-responder, diagnosis of the deploy 3 explain-api 504

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Full report: docs/incidents/2026-11-24-deploy3-explain-504.md (INC-20261124-deploy3-explain-504).

STATUS: COMPLETE
OWNER: incident-responder
WORK ORDER: /incident, read-only. Diagnose the X1/H4 explain 504 in deploy 3 (agent-report-53); assess the mixed state and drift; give the path to a consistent release.

## Root cause
- **A thin timeout budget, not a regression (VERIFIED mechanism).**
  - ExplainService (ReadServices.scala:191-211) makes 4 sequential DynamoDB round trips: audit GetItem, PLAN GetItem, bundle HEADER GetItem, and a Query of the EV# items. It also runs hash verification and decode/encode.
  - All of this runs under one `servicesRuntime.explain.timeoutMs: 2500` (course config :396), which maps to 504 (Resilience.scala:224-227).
  - explain-api has 0.25 vCPU.
  - The warmup (Composition.scala:239-244) only touches GetItem on probe keys, never the Query or decode paths.
- **History (VERIFIED, all 7 retained explain requests):** 1558-2765 ms against 2500 ms, with 2 of 7 timed out (77bd7d2 on 11-18 at 2765 ms; deploy 3 at 2678 ms). Deploy 2 took 1944 ms.
- **What separates pass from fail (VERIFIED observation; cause UNVERIFIED):**
  - "Cold" tasks read about 1.5 MB from task storage during the first request and take 2.2-2.7 s.
  - "Hot" tasks are CPU-bound and take 1.5-1.9 s.
  - The class varies per task, not per image.
  - Deploy 3's explain task was cold; deploy 2's was hot.
- **Ruled out (VERIFIED):**
  - DynamoDB: at most 46 ms per call, 0 throttles.
  - Code, configuration and task definition: :15 and :16 differ only in the image tag.
  - Bedrock and Neptune: explain does not call them.
  - X-Ray: no traces exist.
- **f8b4c93, now serving, has the same exposure.** A new or restarted explain task can 504 on its first request.

## Recommended fixes
- **F1 (primary, smallest; infra-engineer):** raise `servicesRuntime.explain.timeoutMs` from 2500 to about 6000 in infra/config/scholarchain-config-course.yaml, with a config headroom check. It stays below the smoke curl limit (15 s), maxRequestSeconds (120 s) and the ALB idle timeout (130 s). Optionally raise evidence.timeoutMs.
- **F2 (durable; service-engineer):** warmup that covers the Query and decode/encode paths, per-stage timing logs, and feature tests.
- **F3 (optional scale change; infra-engineer, human cost approval):** explain-api cpu 256 → 512, about USD 0.24/day (UNVERIFIED). It helps hot tasks only.
- **F4 (optional; storage-engineer and domain-engineer):** a configurable SDK idle-connection time.
- **Not recommended:** a smoke-test retry or warm-up request, because it hides a real user-facing 504; or an unchanged redeploy.

## Path to a consistent release
1. Commit the evidence.
2. F1, plus the rollback.sh rolloutState wait fix (agent-report-53); F2 if the human wants it now.
3. Review and checks; commit N.
4. plan.sh at N. Expected: 9 task definitions replaced, 6 services moving from the live :15, and the configuration object updated.
5. Deploy N with the full smoke test.
6. The bounded pipeline run against deploy N's outputs.
- **Drift:** benign. The next plan's refresh converges; no state surgery is needed.
- **Pipeline run on the current mixed state: wait.**
  - It is safe for data, but the outputs.json provenance would be wrong either way (deploy 3 names 5960e05 while the services run f8b4c93).
  - F1 changes the config sha256.
  - The 6g heap is UNVERIFIED live.
  - A RUNNING execution would block the fix deploy.

## Notes
- **Data integrity:** none affected (VERIFIED).
- The guard refused one Bash grep naming a gated script. It was not retried; the Read tool was used.
- **Risk:** until F1 is deployed, any new explain-api task can 504 on its first request. The per-task Container Insights logs expire after 1 day; the report preserves the values.

NEXT GATE: the human decides on F1, F2 and F3. Then infra-engineer (F1 and the rollback.sh wait) and optionally service-engineer (F2), then review, commit, plan, approval and deploy 4.

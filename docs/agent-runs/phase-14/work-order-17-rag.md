# Phase 14 work order 17: rag-engineer (repair 29, synthesis truncation)

Routed by the orchestrator on 2026-11-18 after deploy 2 failed its smoke test (agent-report-70). The human chose "keep them up for now": the services stay running while the fix is prepared.

Work order summary:
- Diagnose why Haiku 4.5 synthesis reaches exactly 2048 output tokens (the maxOutputTokens cap) for the top-5 ranking smoke question.
- Fix within modules/rag/** and prompts/** so a bounded ranking answer stays at or under about 1000 tokens and fits the 15 s deadline, keeping validation, verification and the fail-closed truncation rejection.
- Surface a machine-readable abstention reason code; logging in modules/services and config changes in infra/config are returned as follow-ups for service-engineer and infra-engineer.
- Feature tests and sbt check.

Planned next (sequential, to avoid concurrent sbt runs in one tree): service-engineer for the first-request dependency TIMEOUT (504 at about 2.8 s against timeoutMs 3000) and the abstention log line; infra-engineer for any config change and for smoke-test.sh recording the abstention reason; then code review, commit, package, plan, deploy 3.

# Phase 15 work order 24: infra-engineer (F1: explain timeout headroom after deploy 3)

Routed by the orchestrator on 2026-11-24 on the human instruction "do F1 now". Basis: agent-report-54 and docs/incidents/2026-11-24-deploy3-explain-504.md.

Scope: **F1 only**, as the human instructed.
- Not in scope: the rollback.sh rolloutState wait fix (agent-report-53), F2 (explain warmup, service-engineer) and F3 (CPU scale change). They are recorded as follow-ups.

## Evidence (from agent-report-54, VERIFIED by incident-responder)
- ExplainService makes 4 sequential DynamoDB calls plus hash verification and decode/encode, all under `servicesRuntime.explain.timeoutMs: 2500` (infra/config/scholarchain-config-course.yaml:396). A timeout maps to 504.
- All 7 retained explain requests took 1558-2765 ms; 2 of 7 timed out. Tasks with a "cold" first request take 2.2-2.7 s. The limits above the explain timeout are the smoke curl limit (15 s), maxRequestSeconds (120 s) and the ALB idle timeout (130 s).

## Work order
1. Raise `servicesRuntime.explain.timeoutMs` in infra/config/scholarchain-config-course.yaml from 2500 to about 6000. Justify the value against the evidence and the outer limits. Document the reason and the incident path in a comment.
   - Check whether evidence.timeoutMs (also 2500; evidence-api measured 954 ms cold) needs a change, and change it only if the evidence supports it.
   - Check that the timeout stays consistent with any client-side or upstream timeout that calls explain (query-api, the ALB, smoke-test.sh), so a raised server timeout is not cut short elsewhere.
2. Add a check that would have caught this, for example in the config validation or contract tests owned by infra-engineer under infra/** or scripts/**: the explain timeout must exceed a documented headroom floor (for example ≥ 2× the observed worst case) and stay below the outer limits.
   - If the right place for the check is a module test (modules/**), do not edit it. Report BLOCKED-ON with the owner instead.
3. Update any README or documentation rows in infra/** or scripts/** that state the old value.
4. Run `scripts/check.sh` and quote the exact gate lines. Report the `git diff | sha256sum` and the new config sha256.

## Constraints
- Edit only infra/** and scripts/**.
- No plan, apply, deploy or pipeline execution.
- No commits.
- Do not retry guard-refused variants, and do not combine gated script names with non-read-only commands.
- Never print the client CIDR, the budget e-mail, the smoke API key or credentials.

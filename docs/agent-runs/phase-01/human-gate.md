# Phase 01 human gate: agent constitution

## What I reviewed
- Complete constitutional diff in commit d710b17: CLAUDE.md, docs/agents.md,
  .claude/agents/* (18 agents), .claude/hooks/*, .claude/commands/* (5),
  .claude/settings.json, .mcp.json.
- factory-engineer report (agent-report.md).
- `.claude/hooks/validate-agent-files.sh` output: RESULT: PASS
  (45 one-writer probes, 21 floor deny rules, all guard probes as expected).

## Checks performed
- Every artifact class has exactly one writer.
- Every agent declares an explicit tools field
- Orchestration is separated from implementation: the orchestrator writes
  only docs/agent-runs/**; subagents do not invoke one another.
- Destructive commands are blocked: observed guard-dangerous.sh blocking
  `echo 'terraform` in a live session.
- Reads of .env are refused by policy.
- Every lifecycle stage in docs/agents.md section 4 maps to one existing agent
  or human gate.

## Decision
ACCEPTED without change to agent-authored artifacts.

## Remaining risk
- No sbt check exists yet; the test-marker Stop hook is untested until
  build-engineer delivers Phase 2.
- We still have to verify the correct agents works throughout the phases.
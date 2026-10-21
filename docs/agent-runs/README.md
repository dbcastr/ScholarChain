# Agent run evidence

This directory is human-owned evidence of the agentic build. The orchestrator assembles it;
no implementation agent writes or rewrites it. One directory per phase: docs/agent-runs/phase-NN/.

## Required files per phase

| File | Content | Author |
|---|---|---|
| prompt.md | The exact phase work order given to the orchestrator, verbatim | Human |
| agent-report.md | The owning agent's final structured report, verbatim (all report-contract fields) | Agent, archived by orchestrator |
| review-report.md | code-reviewer verdict and verified findings (when required) | code-reviewer, archived by orchestrator |
| test-report.md | test-engineer exact pass/fail report (when required) | test-engineer, archived by orchestrator |
| repair-NN.md | Each repair loop: findings routed, owner, change summary, rerun evidence | Orchestrator |
| human-gate.md | What was reviewed; accepted or rejected; manual changes (disclosed); remaining risk; approvals (plan checksum, account, Region, environment, cost bound) when applicable; ratification statement | Human |
| commit.txt | The accepted commit hash | Human |
| versions.md (optional) | Claude Code version, model configuration if known, JVM, sbt, Scala, Terraform, AWS CLI versions | Human or orchestrator |

## Rules

- Store only the work order, final agent reports, deterministic command output, review findings,
  and human decisions. Hidden model reasoning and chain-of-thought are never stored.
- Command output is pasted verbatim; nothing is reported as passing without observed output.
- Secrets are never recorded; reference environment-variable names only.
- Manual edits are disclosed in human-gate.md, distinguishing: accepted without change,
  repaired by another agent, manually edited, and human-authored.
- Evidence is append-only: a correction is a new repair-NN.md, never an edit of a prior report.

---
description: Route a rollback of an accepted ScholarChain release to incident-responder with strict limits on autonomous action
argument-hint: <environment> <target-release-or-revision> <reason> [approval-record-path]
---

# /rollback

**Responsible agent:** `incident-responder`. (deploy-engineer rolls back only its own failed in-progress deployment, inside `/deploy`.) You are the orchestrator: do not run rollback commands yourself.

Arguments: `$ARGUMENTS`

## Gates the orchestrator must confirm before delegating

1. The human architect has approved this rollback, naming the environment and the target revision (approval record path in the arguments or a human message in this session that you quote verbatim in the work order).
2. The target revision is a previously deployed release with a release record under `reports/releases/`.
3. The rollback is non-destructive: it changes service revisions or image tags only. Any data deletion, schema change, index rebuild, or Terraform destroy is out of scope and goes to the human.

## Limits on autonomous action

The agent may only:

- Inspect read-only (logs, metrics, describe/list/get, smoke tests).
- Run `scripts/rollback.sh` with the approved parameters, then `scripts/smoke-test.sh`.
- Write the incident report under `docs/incidents/`.

The agent must not: edit any source, script, or Terraform; scale clusters or services directly; redrive or purge queues; repair or delete data; access secrets. These are blocked by hooks and are human decisions.

## Work order to send

```text
Use the incident-responder agent to roll back ScholarChain in the approved environment.
Environment, target revision, reason, approval: $ARGUMENTS
Execute only scripts/rollback.sh with the approved parameters, then scripts/smoke-test.sh.
Collect read-only evidence before and after. Do not perform destructive data repair or schema changes.
Write the incident report under docs/incidents/ and return the incident-responder report contract.
```

## After the agent returns

Present the report to the human; route code or script follow-ups to their owners; archive the report under `docs/agent-runs/`.

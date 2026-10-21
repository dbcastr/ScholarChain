---
description: Route diagnosis of a ScholarChain incident to incident-responder (read-only diagnosis, escalation for data, security, and destructive actions)
argument-hint: <symptom-or-alarm> [environment] [trace-or-run-id]
---

# /incident

**Responsible agent:** `incident-responder`. You are the orchestrator: do not diagnose or repair inline.

Arguments: `$ARGUMENTS`

## Gates

1. Diagnosis is read-only. No approval is needed to start diagnosis in an approved environment.
2. Any recovery action other than an approved rollback requires the human; a rollback goes through `/rollback`.
3. Data-integrity, security, or destructive situations are escalated to the human immediately, with evidence.
4. Destructive incidents are never manufactured in a shared course account.

## Work order to send

```text
Use the incident-responder agent to diagnose this ScholarChain incident.
Symptom, environment, IDs: $ARGUMENTS
Use only read-only inspection (CloudWatch logs and metrics, describe/list/get, smoke tests).
Build the timeline, identify the root cause, assess data integrity, and name follow-up owners.
Do not edit source, scripts, Terraform, or data. Recommend recovery actions; do not execute them unless
an approved rollback is named in this work order.
Write the incident report under docs/incidents/ with: incident ID, start and end time, detection source,
user-visible impact, trace and run IDs, timeline, root cause, recovery action, data-integrity assessment,
follow-up owner, preventive test or control.
Return the incident-responder report contract.
```

## After the agent returns

Route each follow-up to its owner (code to the module owner, scripts and Terraform to infra-engineer, preventive tests to test-engineer or the module owner, runbook updates to documentation-engineer). Present escalations to the human.

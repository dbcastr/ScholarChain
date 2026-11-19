# Phase 14 work order 16: infra-engineer (deploy 2 plan)

Routed by the orchestrator on 2026-11-18 on the human instruction "run the plan".

Preconditions checked by the orchestrator (read-only):
- HEAD 77bd7d22837614845f4d8f7df1d598ab68584bc6 (repairs 27-28, review 33 APPROVE), working tree clean.
- Session environment: AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs and SCHOLARCHAIN_SMOKE_API_KEY set (tested with `test -n` only; no value read).
- A first attempt was not routed: the session had none of the four variables; the human relaunched Claude Code from the deploy terminal.

Work order: run exactly `scripts/plan.sh --env course`, after confirming read-only that the image for 77bd7d2 exists. Expected delta 41 to add, 4 to change, 9 to destroy; alb_https no change; leak scan pass. Never print the allowed client CIDR or any credential.

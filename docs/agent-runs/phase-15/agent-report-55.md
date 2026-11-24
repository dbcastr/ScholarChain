# Phase 15 agent report 55: infra-engineer, work order 24 (F1: explain timeout headroom)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Orchestrator verification (read-only):
  - `git diff | sha256sum` = 91263044f1e26f81624f735cbcd70b58b4681824f0cfc0104c9444ab75ec1606 (5 tracked files, +107/−4);
  - new untracked scripts/tests/test-config-read-timeouts.sh, sha256 a624ebbd…;
  - infra/config/scholarchain-config-course.yaml and inputs/…-10k.yaml are both a01f5d0f…;
  - target/check/20261124T045530Z-d6c3c27c7900/check.log: "[check] RESULT PASS all 12 gates passed".

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: work-order-24-infra.md (F1 only).

## Change
- **`servicesRuntime.explain.timeoutMs`: 2500 → 6000** in infra/config/scholarchain-config-course.yaml and the three input copies (10k byte-identical, as the C2 rule requires; 50k by the C1 substitution rule; samples by hand). The justification and the incident path are in a comment.
- **evidence.timeoutMs unchanged (2500).** Its worst recorded request was 954 ms, and 2500 is 2.6× that, above a 2× floor. The reason is in a comment.
- **Justification for 6000:**
  - 2.17× the worst explain request (2765 ms) and 3.85× the fastest (1558 ms); covers both the cold and hot classes.
  - The X1 curl limit of 15 s minus a 5 s transport margin allows at most 10 s.
  - A larger value would only hold bulkhead permits (8) longer during a real DynamoDB outage.
- **Consistency:**
  - Above: X1 and E1 curl at 15 s; drainSeconds 60; maxRequestSeconds 120; ALB idle timeout 130 s (ingress.tf).
  - Callers: no service calls explain over HTTP; query-api and jobs-api only build the link.
  - Below: the SDK attempt and call timeouts (20 s and 60 s) are larger, so the bulkhead limit is the one that fires.
- **New check:** scripts/tests/test-config-read-timeouts.sh (runs in G9, 14/0).
  - Covers explain and evidence in all 4 config files: core's range, ≥ 2× the worst observed latency, value + 5 s ≤ the curl limit, and below the drain, request and ALB limits. It pins 6000 and 2500.
  - Mutations that fail as they should: explain 2500 (the deploy 3 value), 5000, 10001 and 300001; evidence 1500; X1 curl 10 s; ALB idle 5 s.
- scripts/README.md: new section "Read API time limits (Phase 15 work order 24)".
- Nothing under modules/**; smoke-test.sh unchanged.

## Validation
- scripts/check.sh: G1-G12 PASS (G5 sbt check 634 s, including core checkDeployConfig on the new file; G9 818 s, 26 test files).
- New config sha256: a01f5d0f1ae78b05c89dbac28d75659266d121132d41d7d4abece1d4103028bf (was d6b42464…). 50k: 32315dc7…; samples: 44c2363a….
- The guard refused one Bash for-loop. It was not retried.

## Expected next plan (inferred, UNVERIFIED)
- **From the config sha:**
  - aws_s3_object.pipeline_config replaced (content-addressed key);
  - aws_sfn_state_machine.pipeline updated (it names the config key);
  - terraform_data config_guards, config_dates and config_input_binding updated.
- **From the new image tag:** 9 task definitions replaced, 6 services moving from the live :15.
- No IAM, stateful or high-cost change.

RISKS:
- During a DynamoDB fault each explain request holds a permit for up to 6 s (about 1.3 req/s before queueing).
- The first request is still slow until F2.
- The rollback.sh rolloutState wait fix (agent-report-53) is still open.

NEXT GATE: code-reviewer, then the human commit, sbt dockerLocal, plan.sh, approval and deploy 4.

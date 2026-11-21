# Human decision: query-api request target 4 (recorded by the orchestrator, 2026-11-19)

Question presented: set `service_autoscaling_request_target = 4` in infra/terraform/environments/course.tfvars (default 10), so that d-query-scaling (2 clients x 120 requests) scales query-api from 1 to 2 tasks and back with every query answered, under the Haiku quota of 10 per minute (agent-report-09, review-report-05). Trade-off: in normal use, more than 4 queries per minute for 3 minutes adds a second query-api task (maximum 2).

Human reply, verbatim: "For the decision lets go with yes."

Recorded as approval of the request target 4. Routed to infra-engineer (work-order-04-infra.md). The plan checksum and cost are still approved separately in plan-approval-15.md.

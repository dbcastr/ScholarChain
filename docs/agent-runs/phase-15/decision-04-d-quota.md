# Human decision: adapt experiment D to the Haiku quota (recorded by the orchestrator, 2026-11-19)

Human reply, verbatim: "For experiment D run we can alter the experiment a little bit due to the quota"

Context: decision-03 recorded "the haiku quota is fine". L-CCA5DF70 (cross-region Claude Haiku 4.5 requests per minute) is applied at 10 (agent-report-04 GetServiceQuota; decision-02 listing).

Recorded as: no quota increase. Experiment D is redesigned to measure the system within 10 Haiku calls per minute, instead of requiring at least 30. Routed to experiment-engineer (step 1e). Any infrastructure change the redesign needs, for example the request-count target of the query-api scaling policy, is a separate infra-engineer change and needs the human's approval.

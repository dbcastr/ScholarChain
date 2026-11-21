# Human decision: enable Neptune in Phase 15 (recorded by the orchestrator, 2026-11-19)

Question presented: enable Neptune this phase (db.t4g.medium writer, USD 0.093/h, about USD 2.23/day plus storage and I/O; about USD 3.45/day together with the NAT gateway; turning it off later destroys the cluster and needs human approval), via two plan and deploy cycles: (1) `enable_neptune = true` with graph-api still at 0; a pipeline run with `neptune_load: true` (the experiment A baseline); (2) graph-api to 1 and `services_graph_run_id` to that run.

Human question, verbatim: "Can we also turn on neptune this phase?"
Human reply, verbatim: "Yes we should have neptune on to test experiments"

Recorded as acceptance of the Neptune running cost and of the staged path. The plan checksum, account, Region and cost bound are still approved separately in plan-approval records.

# Human decisions on budget, query-worker, D bounds, example-query-load and quotas (recorded by the orchestrator, 2026-11-19)

Human reply, verbatim: "Don't worry too much about the cost of the infrastructure hitting $25 fast. I'm more concerned looking at the price of the runs. 2. one worker is fine. 3. experiment D bounds is fine. 4. If it is safe to delete just delete it. 5.check the quotas. 6. Why do you need PyYAML?"

Recorded as:
1. Budget: the human accepts that the standing environment (about USD 6.65/day after cycle 1) may exceed the USD 25 monthly budget. The per-run experiment and pipeline costs are the human's main cost concern.
2. `query-worker = 1` in course.tfvars is accepted, for Experiment F's dead-letter path. Plan approval is still separate.
3. Experiment D bounds are accepted: d-query-load USD 6.40 and d-query-scaling USD 12.00. Per-run approval records are still separate.
4. Delete experiments/example-query-load if it is safe (no references). Routed to its owner, experiment-engineer.
5. The orchestrator checked the Bedrock quotas read-only (aws-mcp, service-quotas ListServiceQuotas, ServiceCode bedrock, us-east-1; first page of 1000 quotas, filtered to Claude Haiku 4.5 and Titan Text Embeddings V2). Relevant values:
   - Cross-region model inference requests per minute for Anthropic Claude Haiku 4.5 (L-CCA5DF70): 10, adjustable
   - Cross-region model inference tokens per minute for Anthropic Claude Haiku 4.5 (L-58BE175A): 5,000,000, adjustable
   - Global cross-region model inference requests per minute for Anthropic Claude Haiku 4.5 (L-E5084BBA): 10, adjustable
   - Global cross-region model inference tokens per minute for Anthropic Claude Haiku 4.5 (L-9A11C666): 5,000,000, adjustable
   - On-demand model inference requests per minute for Amazon Titan Text Embeddings V2 (L-26C560CE): 60, not adjustable
   - On-demand model inference tokens per minute for Amazon Titan Text Embeddings V2 (L-DE641971): 300,000, not adjustable
   - The listing was partial (NextToken present). In-region on-demand Haiku 4.5 quotas were not on the first page.
6. PyYAML: explained to the human (datasets validation, check.sh gate G6). Pending the human's action.

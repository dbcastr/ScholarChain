# Phase 15 agent report 115: experiment-engineer, experiment C run c-p15-10k-05-r1 FAILED at runner exit 72 (work order 94, prompt-only)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- experiments/c-embedding-backlog/raw/c-p15-10k-05-r1/run-record.json: status FAILED, reason "list-instance-groups failed", collectionErrors [].
- The local CLI is aws-cli/2.39.6. `aws emr help` lists list-instance-fleets and list-instances, but no list-instance-groups.
- The raw and derived directories are untracked, awaiting the human's commit (failed runs are kept).

STATUS: FAILED (BLOCKED-ON infra-engineer)
OWNER: experiment-engineer

## Run
- **Approval:** experiment-approval-c-p15-10k-05-r1 (80743fd, git_sha aa15999). All runner gates passed. The approval file's missing final newline caused no problem.
- **Command:** `scripts/run-experiment.sh --manifest experiments/c-embedding-backlog/manifest.json --approval-record docs/agent-runs/phase-15/experiment-approval-c-p15-10k-05-r1.md --outputs-file reports/deployments/20261125T042437Z-7042af6c08c7/outputs.json --pipeline-run-manifest reports/deployments/pipeline-runs/20261125T064433Z-1948e70bdbdb-p15-10k-05/run-manifest.json`, exit 72.
- **Collected before the failure:** execution.json, execution-history.json (813,792 bytes; G1 KMS denial did NOT occur), emr-cluster.json and emr-steps.json.
- **Failure:** scripts/run-experiment.sh:596 `sc_retry 3 10 sc_aws emr list-instance-groups --cluster-id …`. The installed CLI rejects the operation client-side ("ParamValidation: Found invalid choice 'list-instance-groups'"), so no request was sent, and `fail_run` ended the run.
  - This is the first live run of this code path.
  - The same line runs for kinds A and B, so A is blocked too.
- **Not collected:** cloudwatch.json (the SQS and ECS series at 60 s).
- Collection window 2026-11-26T08:14:30Z to 08:14:55Z. Cost about USD 0.00.

## Derived (derive.py v10, byte-identical on a second run)
- PIPELINE EXECUTION FAILED (source run p15-10k-05, ScholarChain.LoadStageFailed).
- **From the execution history:** drain time (enqueue exit to the last session's exit) 3,236.936 s; 2 embed-work sessions; 1 session re-run; 2,036.823 active seconds.
- **Not measured** (left empty, never 0): messagesSent, peakBacklog, drainTimeS_cloudwatch, redeliveries, throughput, maximum DLQ depth and task count.
- **derive.py limitation:** the 0-byte emr-instance-groups.json is not flagged under "Collection errors". The agent proposes a reviewed fix.

## Raw and derived files
- Raw: experiments/c-embedding-backlog/raw/c-p15-10k-05-r1/. run-record.json sha256 586c70cac0ca59b9540ce79ceaa06eaae98449925a864b4b6329c90bdab971c7.
- Derived: experiments/c-embedding-backlog/derived/c-p15-10k-05-r1/. summary.md sha256 132e81f392ad7f91e0a856e9764eb671ea4535a9bee680627bcf6b2da6649941.

## Next
1. infra-engineer fixes the runner (work order 95), and code-reviewer reviews it.
2. experiment-engineer adjusts derive.py if the raw format changes, and makes it flag empty or unparseable raw files.
3. The human commits the failed run, the fixes and a new approval record (new run_id, for example c-p15-10k-05-r2, git_sha = that HEAD).
4. The re-run happens before 2026-12-09, when the 60 s data expire.

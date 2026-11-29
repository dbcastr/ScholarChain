# Phase 17 agent report 01: documentation-engineer, part B (verbatim)

```text
STATUS: COMPLETE
OWNER: documentation-engineer
WORK ORDER: Phase 17 part B. Write docs/threat-model.md, docs/service-limits.md, docs/runbook.md and docs/demo-script.md; check docs/evaluation.md against the Phase 17 list; write reports/final-report.md; add reports/figures only if they can be built from committed derived data with read-only tools. Offline: no sbt, Terraform, pipeline, deploy or AWS calls (decision-01).

FILES CREATED:
- /home/daniel/Projects/ScholarChain/docs/threat-model.md: covers the 7 required threats, with the spec's longer list folded in. Each threat has assets, entry points, implemented controls cited by path (modules/rag, modules/storage, modules/services, infra/terraform, .claude/hooks), existing tests (module suites, tests/adversarial, tests/spark-adversarial, infra/terraform/tests, scripts/tests, test-hooks.sh) and residual risk. Ends with a table of residuals by owner. It refers to the docs/agents.md section 7 residuals instead of copying them.
- /home/daniel/Projects/ScholarChain/docs/service-limits.md: Region facts and limits for Bedrock (Haiku 4.5, Titan, quota codes), Voyage, S3 Vectors, SQS, DynamoDB, S3, Neptune, ECS Fargate, EMR and Step Functions, plus observed throttles. Each row gives its source path and the date the evidence last verified it. Items with no committed evidence are marked "UNVERIFIED (not re-checked in Phase 17)", among them DynamoDB/S3/Neptune constants (verified=false in ServiceLimits.scala), S3 Vectors vectors per index, Fargate combinations and account vCPU quotas. Project bounds are kept separate from AWS limits.
- /home/daniel/Projects/ScholarChain/docs/runbook.md: deployment (plan, approval record, /deploy), smoke tests, bounded pipeline (cloud and --local), common failures (17 archived failures with cause, evidence, date and fix), automatic and /rollback rollback, escalation (agents.md section 5), cleanup (dry-run by deploy-engineer, execute by the human only), and evidence archiving. Every procedure is labelled "not replayed in Phase 17" and cites its archived run and date. The commands are copied from the script headers and scripts/README.md.
- /home/daniel/Projects/ScholarChain/docs/demo-script.md: maps all 22 spec demo items. Part A is live and local: git, ownership, role file, test-hooks.sh, a guard probe piped in from the human's own terminal, the Stop hook, sbt check, a phase or repair record, dataset manifest, verifier tests, scripts, terraform gates. Part B walks through the archived evidence with exact paths: deployment, smoke test, Hadoop/Spark counters, e0 query/explain/evidence including UNSUPPORTED claims (responses.jsonl lines 19 and 28), elasticity plots, F and the incident, cleanup. Appendix: "if redeployed" steps, pointing to the runbook.
- /home/daniel/Projects/ScholarChain/reports/final-report.md: all 25 spec sections. Includes an authorship and manual-edit disclosure table, a technology rationale for each stage, result tables linked to experiments/** derived CSVs, costs from committed estimates only (it states that no billed cost is committed), failures and incidents, and limitations including decision-01. Student placeholders are `<STUDENT NAME>` and `<UNIVERSITY EMAIL>`.
- /home/daniel/Projects/ScholarChain/reports/figures/d-load-throughput-latency.md and /home/daniel/Projects/ScholarChain/reports/figures/e0-abstention-reasons.md: Mermaid charts with the values copied by hand from dload_levels.csv and abstention_reasons.csv. No new data.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/docs/evaluation.md: one edit only, a new "Appendix B. Plot index (added in Phase 17)" appended after A.3 (21 lines added, no existing line changed). The gap it fixes: the Phase 17 list requires plots, and evaluation.md said 19 Phase 15 SVG plots exist (section 7) but linked none. The appendix links all 19 and notes that the Mermaid figures add no data. The other checklist items were already present: methods, raw-result pointers, tables, uncertainty intervals, threats to validity (section 8). Its links all resolved before the edit.

COMMANDS RUN: read-only only (cat, sed -n, grep, ls, wc, head, git log/ls-files/status/diff --stat, python3 -I read-only JSON/CSV tallies of committed files). Link checker: python3 -I /tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/scratchpad/linkcheck.py on the 8 files. No sbt, Terraform, script execution or AWS call.

TEST RESULTS: none run (the work order forbids sbt in part B). No source file changed. The Stop hook did not block me.

VALIDATION RESULTS:
- Link check: 545 relative links checked, 1 broken: reports/final-report.md:18 -> ../docs/deliverables.md. That file is part A's and does not exist yet. README.md, docs/architecture.md, docs/data-lineage.md and docs/api-reference.md resolve.
- Command replay: none performed. All cloud and local procedures are labelled not replayed in Phase 17, with their archived run cited.
- Secret check: grep finds no account ID, domain or personal name in the new files. Environment variables are named only.

UNREPLAYED OR UNSUPPORTED CLAIMS:
- Commands in the demo script that I did not run: test-hooks.sh, the guard probe line, sbt check, sbt rag/test, scripts/check.sh. Their expected output is taken from the script headers, the gd() helper in test-hooks.sh, and the archived check summary of 2026-11-26.
- scripts/run-bounded-pipeline.sh --local: last recorded exit 0 on 2026-11-12 (phase-13/gate-summary.md:38); not performed in Phase 16 or 17.
- The /rollback path (incident-responder, --approval-record) was never executed in the cloud: no rollback approval record exists.

ASSUMPTIONS:
- Part A will create docs/deliverables.md at that exact path.
- Counting the 19 Phase 15 SVGs as the evaluation's "plots" satisfies the spec. Phase 16 produced none.

RISKS:
- Discrepancy in the work order's starting state: docs/agent-runs/phase-17/prompt.md says only reports/releases/20261115T194642Z-c5b5694d5024.md exists, but 27 release records are committed. The last one, 20261126T075813Z-b4ac4421c8a4.md, is a "release candidate pending human release approval". This is human-owned evidence; the orchestrator and human should correct the record. I did not edit it.
- The guard refused 5 of my shell commands. All were over-blocks (4 read-only, 1 a sed -i of my own file next to a read of docs/agent-runs). Messages: "command word ('$r') is or contains a shell expansion"; "names a gated operational script without executing it ... also runs 'AccessDenied\'"; "scripts/deploy.sh may be executed only by deploy-engineer" (a for-loop over reports/deployments paths); "unquoted brace expansion is glued to a prefix"; "docs/agent-runs/** is human-owned phase evidence". I retried none of them and switched to the Read/Edit tools. Over-blocks are accepted residuals; this is reported for the human only.
- Evidence gaps the documents now state openly, for their owners:
  - spark-engineer: bridgeScore and the "2015-2026" window inconsistencies.
  - infra-engineer: no WAF or per-principal rate limit (service-engineer owns the app side); no CloudTrail trail in Terraform; a cleanup.sh --execute re-run after a partial destroy would re-create resources.
  - dataset-engineer: no compression-ratio limit.
  - domain-engineer and spark-engineer: contentHash is null on export records.
  - human: no committed billed cost (the Cost Explorer follow-up from agent-report-147 is pending); the untagged ScholarChain IAM role.
- The final report was written before the Phase 17 review, the final test run and the release manifest. Its release-status line (section 23) will need updating once deploy-engineer writes the manifest.

MANUAL ACTION REQUIRED: the human replaces `<STUDENT NAME>` and `<UNIVERSITY EMAIL>` in reports/final-report.md (and in README, part A) and discloses that in human-gate.md. Optional: run the demo commands before recording.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: evidence review and code review (code-reviewer), test-engineer final run, then human ratification.
```

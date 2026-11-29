# Phase 17 work order

Owning agents:
- `documentation-engineer` writes `README.md`, `docs/**` (except `docs/agents.md`, `docs/agent-runs/**`, `docs/incidents/**` and `docs/assignment/**`), `reports/final-report.md`, `reports/figures/**` and the demo script. It replays every command before documenting it.
- `deploy-engineer` writes the release manifest under `reports/releases/**`, runs the local bounded pipeline replay (`scripts/run-bounded-pipeline.sh --local`), and produces the cleanup `--dry-run` inventory if the human approves one.
- `code-reviewer` does the final read-only repository review.
- `test-engineer` does the final test run, including `sbt clean check`.

Gate: the human architect.

Source: the course specification, "Phase 17: produce documentation, final review, and release" (`docs/assignment/scholarchain-spec.md` lines 2141-2188).

## Work order (verbatim from the specification)

```text
Use the documentation-engineer agent to create the complete ScholarChain documentation from verified repository state and archived experiment evidence.

Required documentation:
- README.md with student name, university email, project summary, architecture, prerequisites, exact build commands, exact local test commands, exact Terraform plan commands, deployment path, bounded data-run path, query examples, cleanup path, and known limitations.
- docs/architecture.md with build-time and runtime diagrams.
- docs/agents.md already owned by factory-engineer and referenced, not rewritten.
- docs/data-lineage.md tracing source dataset to Hadoop output, Spark output, stores, evidence, and answer.
- docs/threat-model.md covering prompt injection, data poisoning, credential exposure, over-permission, denial of service, destructive commands, and provenance tampering.
- docs/service-limits.md recording the current verified limits and Region availability used by the implementation.
- docs/runbook.md covering deployment, smoke tests, common failures, rollback, incident escalation, and cleanup.
- docs/evaluation.md with methods, raw-result pointers, tables, plots, uncertainty, and threats to validity.
- reports/final-report.md with problem, motivation, architecture, implementation, agentic workflow, experiments, results, costs, failures, lessons, and limitations.
- docs/demo-script.md for the final demonstration.
- An API specification or route reference.
- A complete deliverable index.

Rules:
- Replay commands before documenting them.
- Do not invent successful results.
- Link every result table to raw or derived evidence.
- State when an optional component was not implemented.
- Do not edit docs/agents.md or constitutional artifacts; route corrections to factory-engineer.

After documentation, use code-reviewer for a final read-only repository review and test-engineer for a final test run.
Create a release manifest containing commit SHA, image digests, Terraform plan checksum, dataset snapshots, run IDs, prompt versions, model versions, test counts, and artifact checksums.
```

## Final gate (verbatim from the specification)

- `sbt clean check` succeeds from a clean checkout.
- Terraform validates and the archived plan matches the deployed environment or documented final state.
- README commands have been replayed.
- The bounded pipeline can be rerun.
- Query and evidence examples work.
- Final reviewer returns APPROVE.
- Cleanup script has been rehearsed in a safe environment.
- Release manifest is complete.

## Starting state (from committed evidence)

- Phase 16 was ratified at 7533bfb (accepted commit cc2d6b8). `docs/evaluation.md` exists and was approved by review in Phase 16.
- `README.md` contains only a title. `docs/` has no architecture, lineage, threat-model, service-limits, runbook, demo-script or API documents. `reports/final-report.md` does not exist and `reports/figures/` is empty.
- The Phase 15 cleanup (`reports/deployments/cleanup/20261127T044752Z/`) left **0 managed AWS resources** in Terraform state. One untagged IAM role named `ScholarChain`, outside Terraform, was observed.
- The last successful deployment was 20261126T075813Z-b4ac4421c8a4: commit b4ac442, image digest sha256:a9d266bc..., plan sha256 2fd39e49..., smoke test 77/77 PASS. The cleanup destroyed that environment.
- Phase 16 decision-07 dropped the local bounded pipeline replay from Phase 16. The Phase 17 final gate requires it ("The bounded pipeline can be rerun").
- Only `reports/releases/20261115T194642Z-c5b5694d5024.md` exists, and it records a failed attempt (NOT RELEASED). No release manifest of an accepted release exists yet.

## Orchestrator staging

1. **Human inputs and scope decision.** The human supplies the student name and university email for README, and decides whether the final gate is met against the documented destroyed final state (offline) or against a fresh redeploy.
2. **documentation-engineer** writes the documentation set. It replays the local commands (build, tests, Terraform `fmt`/`validate`, local pipeline) and uses archived evidence for the cloud paths.
3. **deploy-engineer** runs the local bounded pipeline replay and writes the release manifest from the committed evidence.
4. **test-engineer** runs the final test run (`sbt clean check` and the cross-module suites) and reports exact counts.
5. **code-reviewer** does the final read-only repository review. Findings go to their owners, then the review is re-run until it returns APPROVE.
6. **Human gate**: the human writes `human-gate.md` and commits the phase.

# Phase 15 review order 07: code-reviewer, review of the 10K/50K round before commit C2

Issued by the orchestrator on 2026-11-22.

## Context

- The base is HEAD 5c60817 (C1'). Every uncommitted change since then belongs to this round.
- Decisions: decision-06, decision-07 and decision-08.
- Work orders: work-order-05 to work-order-14.
- Agent reports: agent-report-16 to agent-report-26 (agent-report-17 is superseded by 18).
- The final full check passed 12/12 at `target/check/20261123T002100Z-5c6081785bc1` (agent-report-26).

The review is split in two, run in parallel, each read-only.

## Review 07a: Scala modules

Scope: modules/hadoop, modules/entity-resolution, modules/storage, modules/rag. Reports 19, 20, 21, 22 and 24.

Focus on:
- determinism and byte-identity claims (H-1 parity, ER outputs, CSV rendering);
- the CombineWholeFileInputFormat file pin;
- loader concurrency: idempotency, conditional writes, ordering, failure handling, throttling counts;
- the ER memory preflight, which must never drop candidates;
- the embedding selection: determinism, no padding, the 10,000 bound, provenance and run ID;
- the retrieval change: the injection defences and the graph-only rule for exact values;
- the export-limit flag;
- tests that would actually fail if the behaviour broke;
- ownership, so that no file is outside its owner's module.

## Review 07b: datasets, infra, scripts, experiments

Scope: datasets/**, infra/**, scripts/**, experiments/**. Reports 23, 25 and 26.

Focus on:
- **The acquisition scripts:** bounded by default, the confirm flags, rate limits, resume, provenance, and orcid-redact-v1 being fail-closed. No secret or e-mail address may be written to a returned file. upload-set.sh must have no write path.
- **The return-set validator:** its privacy scan.
- **The infra input-selection design:** `config_input_binding`, `config_dates` and the placeholder fail-closed behaviour. The 719-minute timeout arithmetic. The selection, export-limit and ER heap variables and their guards. 8192 MiB is a flagged scale change. The split size. `run-bounded-pipeline.sh --local` default change.
- **checkov and IAM:** no IAM change is expected.
- **derive.py v8:** the go/no-go logic, `allConditionsMet` never true on missing inputs, and the honesty of the manifest notes and cost bounds.
- **Docs:** the claims in infra/terraform/README.md, scripts/README.md, datasets/README.md and experiments/README.md must match the code.

## Rules

- Read-only. Report findings with file, line, failure input, expected impact and owning agent.
- Verdict APPROVE or REQUEST_CHANGES.
- Do not run sbt or check.sh. The machine has about 11 GB of RAM, and the other reviewer runs in parallel.

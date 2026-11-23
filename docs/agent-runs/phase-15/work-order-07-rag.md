# Phase 15 work order 07: rag-engineer, deterministic embedding unit selection at embed-enqueue

Issued by the orchestrator on 2026-11-22. Decisions: decision-06-larger-dataset.md, decision-07-10k-50k-orcid.md. Evidence: agent-report-16.md, sections 3 and 4 (docs/agent-runs/phase-15/).

## Problem

- Spark writes one text unit per researcher per window, one per work, and units for communities and topics.
- At about 10,000 works that is roughly 35,000-55,000 units. At about 50,000 works it is roughly 175,000-275,000 (UNVERIFIED).
- `embed-enqueue` refuses the whole run when the count is above min(`--max-units`, `embeddingQueue.maxEnqueuePerRun`), both 20,000 today (modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCommands.scala:201-221).
- The Titan V2 quota (60 requests per minute, not adjustable) also makes embedding every unit impractical.

## Goal

Add a deterministic, versioned selection rule at embed-enqueue. It chooses which units to embed when more exist than the per-run target. The target is about 10,000 on the 50K run, so that the spec's 10,000-chunk minimum is met. The 10K run may use the same target or fewer if fewer exist.

## Requirements

1. **Determinism.** The same unit set, policy version and parameters always select the same units, in the same order. No randomness and no dependence on file listing order.
2. **Coverage.**
   - The selection serves the runtime query workflow.
   - Explain your type quotas and ranking (for example by researcher degree or work recency) and why they fit the benchmark question classes in prompts and modules/rag.
   - Exact counts, paths, components and similar values still come from graph and metric stores, never from vectors (CLAUDE.md architecture invariant). Selection affects semantic context only.
3. **Provenance.** Record the selection policy version, its parameters, the total units seen, the units selected per type, and a hash of the selected unit-ID list in the RAG run manifest. Units not selected stay in S3 untouched.
4. **Safety.**
   - Keep the existing refusal for inputs that are malformed or over a hard cap.
   - Selection must not silently mask an error.
   - Make the behaviour explicit: when the selection policy is absent or disabled, today's behaviour stays unchanged.
5. **Configuration.**
   - If the target or policy needs a configuration value that does not exist in the core configuration contract (modules/core, owner domain-engineer), do not edit modules/core. Return `STATUS: BLOCKED-ON domain-engineer` with the exact field name, type, default, validation and scaladoc wording. Implement against it only after the orchestrator routes it.
   - Values in infra/config/scholarchain-config-course.yaml belong to infra-engineer. List the values to set and do not edit that file.
6. **Tests.** Write feature tests in modules/rag/src/test/** that would fail if the behaviour broke:
   - determinism across input order;
   - the exact selected set on a known fixture;
   - type quotas;
   - the manifest fields;
   - the disabled policy keeping the old behaviour;
   - the hard-cap refusal still firing.
7. **Done.** `sbt check` passes, with its exact output in your report (CLAUDE.md definition of done).

## Out of scope

- Spark summary generation;
- Terraform and configuration files;
- the query workflow's retrieval logic, beyond reading what it needs for the ranking rationale;
- commits.

End with the common report contract (docs/agents.md section 10).

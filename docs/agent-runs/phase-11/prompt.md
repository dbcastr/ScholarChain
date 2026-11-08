# Phase 11 work order

Owning agents: `test-engineer` (`tests/**`) and `code-reviewer` (read-only, no artifacts). Production owners receive findings only through the repair loop: `domain-engineer`, `hadoop-engineer`, `entity-resolution-engineer`, `spark-engineer`, `storage-engineer`, `rag-engineer`, `service-engineer`, `build-engineer`, `dataset-engineer`, `documentation-engineer`, and `factory-engineer` (constitutional findings need human ratification). Gate: the human architect. Source: the course specification, "Phase 11: adversarial testing and full repository review".

## Testing work order (verbatim from the specification)

```text
Use the test-engineer agent on the complete ScholarChain repository produced through Phase 10.

Add adversarial tests without modifying production code.

Required categories:
- Malformed and truncated DBLP XML.
- Unicode normalization and confusable characters.
- Duplicate and conflicting DOI records.
- Common author names and reordered author lists.
- Very large blocking groups.
- Coauthor edges with unresolved or conflicting researcher endpoints.
- Empty and disconnected graphs.
- Distinct-degree, component, shortest-path, bridge, and k-core known-graph cases.
- Large-team pair expansion and common-name researcher-resolution cases.
- Missing topic, institution, abstract, or researcher-profile metadata.
- Duplicate vector keys and stale model versions.
- Prompt injection in title, abstract, and full-text chunks.
- LLM malformed JSON and fabricated identifiers.
- Unsupported answer claims.
- Neptune timeout.
- DynamoDB conditional-write conflict.
- S3 Vectors throttling or transient failure.
- Replayed workflow and idempotency.
- API authentication, authorization, malformed bodies, and timeouts.
- Logging redaction.
- Configuration omissions.

Run all tests that do not require live AWS. Run bounded AWS integration tests only under the approved profile.
Leave any production defect exposed by a failing test. Report it to the owning agent instead of changing production code.
Report exact test counts, failures, coverage by requirement, and residual risks.
```

## Review work order (verbatim from the specification)

```text
Use the code-reviewer agent to perform an adversarial read-only review of the complete repository and the full current diff.

Review in this order:
1. Correctness and data loss.
2. Contract and schema drift.
3. Artifact ownership violations.
4. Security, secrets, IAM assumptions, and injection risks.
5. Hadoop and Spark distribution mistakes.
6. Entity-resolution over-merging and unreported uncertainty.
7. Storage idempotency and provenance.
8. RAG grounding and unsupported claims.
9. API behavior and failure handling.
10. Tests that would pass even if the behavior were broken.
11. Documentation claims not supported by implementation.
12. Cost and cleanup risks.

Verify every candidate finding against the actual files before reporting it.
For each finding provide severity, file and line, concrete failure input, expected impact, and owning agent.
Return APPROVE or REQUEST_CHANGES. Do not edit any file.
```

## Repair loop (from the specification)

```text
1. Orchestrator groups findings by owner.
2. Each owning agent receives only its findings plus necessary context.
3. Agent fixes its owned artifacts and runs its gate.
4. Test engineer reruns relevant adversarial tests.
5. Code reviewer rereads the complete diff.
6. Repeat until APPROVE or human escalation.
```

Gate (from the specification):

- No critical or major verified finding remains.
- Every production behavior has a relevant test.
- All tests pass under their declared profiles.
- No reviewer wrote production code.
- Repair records identify owners and rerun evidence.

## Orchestrator sequencing

1. **test-engineer and code-reviewer run concurrently** in fresh contexts. test-engineer owns the only sbt process. code-reviewer must not start sbt or any other JVM; it reads files and uses read-only shell commands only.
2. **Repair loop:** findings and failing tests are grouped by owner, and each owner gets a fresh context and a repair record (`repair-NN.md`). Owners run sequentially because only one sbt process may run at a time on this machine.
3. **test-engineer rerun** of the relevant adversarial tests, then a **code-reviewer re-review** of the complete diff. Repeat until `APPROVE` or human escalation.

## Orchestrator constraints added to every work order

### Repository state at the start of the phase

- Phase 10 is ratified and committed (`493ad36` service-engineer, `96654ed` human-gate). The tree is clean.
- Cross-module test projects (build.sbt, "Cross-module tests"): `contractTests` (`tests/contracts`) and `adversarialTests` (`tests/adversarial`, which has the Hadoop LocalJobRunner test runtime and an extra `src/test/scala-hadoop` root) run in `sbt check`. `integrationTests` (`tests/integration`) and `endToEndTests` (`tests/end-to-end`) are format-checked and compiled by `sbt check`, but their tests run only when invoked explicitly.
- Test projects are Scala 3 and depend on `core`, `hadoop`, `entityResolution`, `storage`, `rag`, `services` (`test->compile`). They **cannot** depend on `sparkAnalytics` or `core2_13` (Scala 2.13).
- Existing cross-module tests are Hadoop adversarial suites under `tests/adversarial/.../adversarial/hadoop/` and one contract suite under `tests/contracts/.../contracts/core/`. Extend these; do not duplicate them.
- No ScholarChain AWS infrastructure exists yet (Terraform is Phase 12, deployment Phase 14), and the AWS CLI is not installed. There is no approved AWS profile for this phase, so **no live AWS integration tests are run**. Report them as not run, with this reason.

### Boundaries (test-engineer)

- Write only under `tests/**`. Never edit `modules/**`, `build.sbt`, `project/**`, `prompts/**`, `datasets/**`, or any other owner's file, including test fixtures inside `modules/*/src/test/**`.
- A test that exposes a production defect stays in the tree and stays failing. Report it with the owning agent, file and line, the failing input, and the observed output. Do not mark it ignored, flaky, or pending to make `sbt check` green. If keeping a failing test in a `check`-run project would leave `sbt check` red, keep it anyway. The orchestrator routes the defect.
- Spark known-graph cases (distinct degree, components, shortest paths, bridges, k-core): Scala 3 test projects cannot reach `sparkAnalytics`. Test what you can across module boundaries through versioned data contracts and through the runtime graph ports, for example storage's `InMemoryGraph` and bounded path templates. If running Spark code from `tests/**` requires a new Scala 2.13 test project, request it as `BLOCKED-ON build-engineer`, giving the project id, directory, Scala version, dependencies and scopes, and whether it runs in `check`.
- Any other build change, such as a dependency or a test-project setting, is also `BLOCKED-ON build-engineer`. Do all independent work first, then return `BLOCKED-ON` **once**, listing every dependency together. Do not create stand-in copies of production code under `tests/**`.
- Tests must assert real behavior: exact values, error codes, rejection reasons, counter values, and invariants. A test that would still pass if the behavior were broken does not count. Each category needs at least one test that would fail if the defended behavior were removed. Name that behavior in the report.

### Boundaries (code-reviewer)

- Read-only. No Write or Edit. Do not run sbt, Java, or any build; use read-only shell commands only (`git`, `grep`, `find`, `cat`, `sed -n`, and similar).
- "Full current diff": the tree is clean at the start, so review the complete repository at HEAD (`96654ed`). For orientation, use the history since the Phase 1 constitution (`git log`, `git diff <first-commit>..HEAD --stat`).
- Severity scale: `critical` (data loss, security breach, wrong exact answers served as fact), `major` (contract violation, unverified claim served, missing provenance, ownership violation, untested production behavior on a gate), `minor`, `nit`. Every finding names exactly one owning agent from `docs/agents.md` and gives file:line, a concrete failure input, and the expected impact. Report findings you could not verify separately as `UNVERIFIED`, or drop them.
- Constitutional findings (`.claude/**`, `CLAUDE.md`, `docs/agents.md`) are owned by factory-engineer and need human ratification. Report them; they are not routed autonomously. Also re-check the Phase 10 disclosure that the PostToolUse format hook (`.claude/hooks/format-scala.sh`) once left a newly written Scala file empty.

### Evidence

- Report the exact observed output of `sbt check`, plus every explicitly invoked test command (for example `integrationTests/test`, `endToEndTests/test`), with pass, fail, and ignore counts per project. A command is reported as passing only when its successful output was observed in that run.
- Only one sbt process may run at a time. Machine memory is tight (about 11 GB), so avoid parallel JVMs and shut down idle sbt servers when finished.
- Do not commit, tag, or push. The human architect commits the phase.

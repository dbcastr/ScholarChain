# Phase 15 work order 03: rag-engineer, enforce operations.maxConcurrentLlmCalls (R6)

Human decision: decision-03-quota-r6.md ("fix r6"). Finding: agent-report-05.md, risk R6.

## Problem

`operations.maxConcurrentLlmCalls` (8 in the course config) is parsed in core (ScholarChainConfig.scala:379/388) but read by no main code in modules/rag or modules/services. Concurrent Bedrock model calls per task are bounded only by the query dependencyConcurrency of 16.

## Required

- Enforce a per-process bound on concurrent model invocations equal to `operations.maxConcurrentLlmCalls`, at the model call boundary in modules/rag: ModelPort, StructuredCaller or AnswerSynthesisAgent; choose the narrowest point that every model call passes through. If embedding calls (Titan) are meant to be covered by the same setting, say so from the config contract and justify the choice either way.
- Waiting for a permit must respect the workflow deadline. A call that cannot get a permit before the remaining time is used up fails closed through the existing deadline or abstention path (no unbounded wait, no new error type that escapes the schema). Count and log permit waits without secrets, so they can be observed.
- Validate the value (at least 1) where the config contract requires it. If core needs a change (validation, a default or documentation), that is domain-engineer's: return BLOCKED-ON domain-engineer with the exact change, and do not edit modules/core.
- If the bound must be constructed or shared in runtime composition (modules/services Composition.scala), that is service-engineer's: return BLOCKED-ON service-engineer with the exact wiring needed. Prefer a design where modules/rag owns the limiter and services only passes the config value, if that already happens.
- Feature tests in modules/rag/src/test/** that fail if the bound is not enforced:
  - with limit N and more than N concurrent callers, at most N invocations are in flight, observed with a fake model port that records peak concurrency;
  - a waiter that exceeds the deadline fails closed through the expected path;
  - permits are released on success, failure and cancellation.
- `sbt check` from the repository root must pass. Paste its exact output.

## Constraints

- Write only modules/rag/** (and prompts/** if needed, which it should not be).
- No infrastructure, scripts, experiments, core or services edits.
- No prompt or model-ID change.
- End with the common report contract, including the exact sbt check output.

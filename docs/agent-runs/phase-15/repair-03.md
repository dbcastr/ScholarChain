# Phase 15 repair 03: review-report-04 findings to rag-engineer

Routed by the orchestrator on 2026-11-19.

- Trigger: review-report-04.md, verdict REQUEST_CHANGES (1 major, 1 minor) on the R6 limiter (agent-report-10.md).
- Owner: rag-engineer. Fresh context.

| # | Severity | Location | Change |
|---|---|---|---|
| 1 | major | modules/rag/.../ModelPort.scala:774 (retry rule 646-649, 712) | For a retry (n > 1), bound the permit wait by remainingMs minus the last attempt's latency, so a granted permit always leaves at least that latency (the documented retry rule). Add a test: a ManualWorkflowClock-advanced latency plus a held permit. |
| 2 | minor | modules/rag/.../ModelCallLimiter.scala:103-104 with ModelPort.scala:774-777 | After a waited acquisition, re-check deadlinePassed() and remainingMs() > 0 before invoking. Otherwise release the permit and return NoPermit (TIMED_OUT). Add a test. |
| R | optional, small | ModelCallLimiter, StructuredCaller | Mark the two-argument StructuredCaller constructor as cross-module-test-only (scaladoc, and @deprecated if it compiles cleanly under the build's flags). Make an interrupted timed wait record an outcome, so waits equals acquired plus timeouts plus interrupted. |

Rerun evidence: agent-report-11.md (rag-engineer repair, with the exact sbt check output), then review-report-05.md.

# Phase 16 repair 03: review-report-04 findings A-D routed to experiment-engineer

Recorded by the orchestrator on 2026-11-27.

- Trigger: review-report-04 (code-reviewer) REQUEST_CHANGES. One major finding:
  - A: the factory_metrics phrase lists count negative statements ("No guard blocked any command"), the word "guarded", and quoted phrase-list text as block disclosures, so the stated lower bound is false on known inputs.
  
  Three minor findings:
  - B: no per-guard split for "ownership violations caught", and no phrase for failing sbt check runs;
  - C: the self-test wording claims that sbt and java are never started, but the version probe runs them;
  - D: SEMANTIC_* codes are unmapped.
- Owner: experiment-engineer.
- Scope: as in repair 02. Files under experiments/** only, nothing run on real inputs, no raw results, no cloud traffic, no gated scripts, no production change. The factory-evidence manifest's sha256 may change again.
- Orchestrator note: if the phrase-list approach cannot give an honest figure, the agent may drop reports_with_disclosure entirely. It would then report only mention counts, plus a list of candidate lines for a human to read. That is acceptable for the spec's "tests or hooks that prevented an unsafe action".
- Validation: code-reviewer re-review (review-report-05).

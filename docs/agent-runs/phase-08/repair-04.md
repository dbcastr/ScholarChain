# Phase 08 repair 04: preamble file restore

## Trigger

- agent-report-10.md: build-engineer's `sbt -batch check` (completed 2026-11-03 11:28:01) failed only on `scholarchain.rag.context.PromptArtifactsSuite`, "the preamble file under prompts/ is byte-identical to the runtime copy" (SemanticContextSuite.scala:477). rag: Total 117, Failed 1, Passed 116, Ignored 2. Every other module passed.
- Cause: `prompts/semantic-context/semantic-context-preamble-v1.txt` was modified at 2026-11-03 11:19:22 -0600. It held the same seven sentences as the runtime copy (`PromptFragments.scala`), but one per line instead of one line.

## Human decision (recorded by the orchestrator)

- Question: was the 11:19 edit intentional, and should the file be restored or the runtime copy changed to match?
- Human answer, verbatim: "Yeah I did change it but now restore it to one line"

## Routing

- rag-engineer (owner of `prompts/**` and `modules/rag/**`): make the file byte-identical to the runtime preamble in `PromptFragments.scala`. Do not change `PromptFragments.scala`, the test, or the prompt version. Run `sbt -batch check` once.
- Result: see agent-report-11.md.

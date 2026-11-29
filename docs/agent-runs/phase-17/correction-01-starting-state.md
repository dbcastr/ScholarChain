# Phase 17 correction 01: release records in the starting state

Recorded by the orchestrator on 2026-11-28. Source: agent-report-01-docs-B, RISKS. The orchestrator verified the claim with `ls reports/releases`.

`prompt.md` ("Starting state", last bullet) says only `reports/releases/20261115T194642Z-c5b5694d5024.md` exists. That is wrong. **27 release records are committed**, one per Phase 14 and Phase 15 deployment. The last one, `reports/releases/20261126T075813Z-b4ac4421c8a4.md`, reads: "Deployment status: SUCCEEDED. This is a release candidate pending human release approval."

The following still holds: no committed record documents a human release approval, and the environment that record describes was destroyed in the Phase 15 cleanup. The Phase 17 release manifest (deploy-engineer) must therefore build on the existing records, in particular the b4ac442 candidate. It must state the destroyed final state, and must not imply that a human approved the release.

`prompt.md` is left unchanged because evidence is append-only.

# Phase 15 review report 43: code-reviewer, cleanup X2 gate exception for task-definition replacements (work order 129, prompt-only; APPROVE, 3 minor findings)

Archived by the orchestrator on 2026-11-27, condensed from the reviewer's report.

- **Scope:** the uncommitted diff against c32f8f4. All four hashes matched work order 128:
  - cleanup.sh cb9aa4b7…
  - lib/x2-gate.sh 25da1575…
  - tests/test-x2-gate-lib.sh 49d43783…
  - README.md cd8caac1…
- **Checks run:** bash -n and shellcheck -x clean. The gate test was not run, because `bash FILE` is not on the reviewer allowlist.

VERDICT: APPROVE

## Minor findings (owner infra-engineer)
1. **x2-gate.sh:36:** `(.mode // "managed")` defaults open when mode is missing or null. Real Terraform plans always emit mode. Fix: `.mode == "managed"`, plus a test.
2. **x2-gate.sh:27-31 and cleanup.sh:347:** if `terraform show -json` exits 0 with empty stdout, jq exits 0, nothing is refused and X2 applies. This was also open in the old inline gate, so it is pre-existing. Fix: `jq -n 'input | …'`, or require format_version; add an empty-input test.
3. **cleanup.sh:88-89:** the header's redaction list omits the new tolerated list. The tolerated list is redacted, so this is a documentation omission only.

## Verified
- **Classifier:** every condition (type, deposed, mode, exact actions, delete filter) is pinned by a test.
- **Edge cases:** string or extra actions fail closed or are refused. Instance keys containing spaces or quotes cannot turn a refuse line into a tolerate line.
- **Fail closed:** pipefail is inherited, and exit codes 30 and 80 are unchanged.
- **Refusal path:** its redaction and the refused.txt write are unchanged. The tolerated list is redacted and scrubbed by the EXIT trap (`$evidence/*.txt`).
- **Secrecy:** the plan JSON is never held in a variable or written to disk. The classifier outputs only addresses and actions. The .tfplan is git-ignored.
- **Evidence:** the 9 destroys are exactly the 9 normalization-drift task definitions.
- **The rule itself:** judged right and safe. skip_destroy = true, and deploys already replace task definitions routinely.

## Consequences (can X3 fail?)
- **Services rolling to new revisions during X2:** no. wait_for_steady_state = false and a circuit breaker are set, the service destroy does not wait for a deployment to finish, and the state machine and IAM policies stay valid.
- **skip_destroy leaving revisions:** no. It adds 9 ACTIVE revisions to the 468 already registered, at zero cost.

## Risks
- A task-definition replacement caused by a real var-file or image mismatch (for example the image_tag fallback at cleanup.sh:301) is no longer flagged. It has no data effect.
- **Pre-existing documentation gaps:**
  - infra/terraform/README.md:2679 says task definitions are "destroyed (X3)";
  - the "kept on purpose" list at cleanup.sh:370 omits them.

## Orchestrator disposition (2026-11-27)
All three minors were routed to infra-engineer as work order 130, following the human's standing preference to fix minor findings. The documentation gaps are recorded for the Phase 17 round.

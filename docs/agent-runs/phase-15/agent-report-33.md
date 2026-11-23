# Phase 15 agent report 33: dataset-engineer, review-report-09 finding 1 (recompute SHA256SUMS from the inline list)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report. The human asked for this fix before C2 ("Fix it now").

STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: review-report-09 finding 1 (minor), which the human asked to fix before C2. This is a follow-up to review-report-08 findings 1-2, repair-05 items 1-3 and work order 11.

## Summary

The finding is fixed in `_cross_checks` (datasets/scripts/lib/sc_acquire.py), in the per-prefix `objects_inline` block:

1. **SHA256SUMS is recomputed from the inline list.** For every prefix with `objects_inline`, validate-return rebuilds the SUMS content exactly as `cmd_upload_manifest` writes it:
   - one `"<sha256>  <key>\n"` line per inline entry except `meta/SHA256SUMS`;
   - in inline-list order, which is upload-manifest's sorted file order, with `meta/SHA256SUMS` appended last;
   - joined by `lines_bytes`, the same helper `write_lines` uses.

   The SHA-256 of that content must equal `sha256sums_sha256`, and its length must equal the inline `meta/SHA256SUMS` size. A renamed, added, dropped or reordered key can no longer keep the recorded digest. Error: "objects_inline does not reproduce meta/SHA256SUMS …".

2. **Non-JSONL keys are refused in Crossref and OpenAlex prefixes.** Any key there that is outside `meta/` and not `.jsonl` is refused. The honest generator writes only `<entity>/<entity>-NNNNN.jsonl` and `meta/*`, so this costs nothing on the honest path. Error: "… holds keys outside meta/ that are not .jsonl batches".

Tests:
- Tamper case: a 50K Crossref inline JSONL key renamed to `meta/notes.txt`, with bytes and sha256 kept. It is refused with "does not reproduce meta/SHA256SUMS".
- Tamper case: a 10K OpenAlex inline JSONL key renamed to `<entity>/<batch>.txt`. It is refused with "that are not .jsonl batches".
- The honest path still validates: "PASS validate-return accepts the generated return set".

**sbt:** not run, as instructed. Only `datasets/scripts/**` changed, which the Stop hook does not count, and no Scala changed.

FILES CREATED: none
FILES MODIFIED:
- datasets/scripts/lib/sc_acquire.py: `_cross_checks`, the inline SUMS recomputation and the non-JSONL key rule
- datasets/scripts/tests/test-subset-v2.sh: 2 tamper cases

COMMANDS RUN:
- `python3 -I -B -c 'import ast…' lib/sc_acquire.py` (parse ok)
- `bash -n tests/test-subset-v2.sh`
- `bash datasets/scripts/tests/test-subset-v2.sh` (twice: full run, then a grep of the honest-path and new cases)
- `shellcheck -x tests/test-subset-v2.sh`
- `bash datasets/scripts/validate-datasets.sh`
- No network, AWS call, sbt or commit.

TEST RESULTS:
- subset-v2 end-to-end tests: "subset-v2 tests: 46 passed, 0 failed" (44 before, plus 2 tamper cases).
- "PASS validate-return accepts the generated return set" and "PASS validate-return rejects an inline JSONL key renamed to meta/notes.txt with bytes and sha256 kept".
- subset-v2 unit tests: 22 passed, 0 failed.
- `sbt check`: not run (instructed; no relevant source changed).

VALIDATION RESULTS:
- `validate-datasets.sh` exit 0:
  - validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)
  - validate-samples: OK (21 sample files; hashes, provenance, identifiers, and privacy checks pass)
  - validator self-tests: 48 passed, 0 failed; subset-v2 unit tests: 22 passed, 0 failed; fetch-script tests: 24 passed, 0 failed; bounded-transfer tests: 28 passed, 0 failed; subset-v2 tests: 46 passed, 0 failed
  - bounded-by-default OK; no-bytecode OK
  - validate-return: OK (templates; 11 provenance files)
  - final line "validate-datasets: OK"
  - 168 PASS lines in total.
- `bash -n`: OK (also step 1 of the gate). `shellcheck -x tests/test-subset-v2.sh`: exit 0.

VERIFIED SOURCES AND LICENSES: unchanged (agent-report-23).
UNVERIFIED ITEMS: unchanged.
ASSUMPTIONS:
- The inline list order is upload-manifest's write order (sorted files, then `meta/SHA256SUMS`). The honest return set validating confirms this.
- Prefixes with more than 200 objects (ORCID only) carry no inline list. Their SHA256SUMS digest is checked against the raw-zone listing by raw-zone-check, as before.
RISKS:
- None new.
- Still open from earlier (outside the routed findings): `fetch-openalex.sh` cannot pass `--max-requests` through; it fails closed above 150,000 entity keys.
MANUAL ACTION REQUIRED:
- Orchestrator: re-review of the changed lines (the `objects_inline` block in `_cross_checks` and the 2 tamper cases).
- infra-engineer: re-run the final ./scripts/check.sh, since datasets/scripts changed during the running one.
- Human: none new.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer re-review of the repaired lines, infra-engineer's re-run of ./scripts/check.sh, then human ratification of commit C2

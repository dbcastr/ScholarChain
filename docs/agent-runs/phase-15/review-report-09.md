# Phase 15 review report 09: code-reviewer, re-review of the validate-return fixes (agent-report-32)

Archived by the orchestrator on 2026-11-22, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 re-review of the fix for review-report-08 findings 1 and 2 (agent-report-32). Scope: `_cross_checks` in datasets/scripts/lib/sc_acquire.py and the 3 new tamper cases in datasets/scripts/tests/test-subset-v2.sh.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: grep and cat on review-report-08.md and agent-report-32.md; Read of sc_acquire.py:1806-2296 (upload-manifest, raw-zone-plan/compare, validate_return, _cross_checks); grep of the constants (LABELS, ENTITY_SETS, INLINE_OBJECTS_MAX, write_lines, lines_bytes); Read of test-subset-v2.sh:330-414; `git diff` and `git status --porcelain` (both files are untracked, so there is no diff; I reviewed the current text).
TEST RESULTS: Not run, because I am read-only. agent-report-32 says: subset-v2 end-to-end tests 44 passed, 0 failed; unit tests 22 passed, 0 failed; validate-datasets.sh exit 0. I did not see that output myself.
VALIDATION RESULTS:
- Finding 1 (10K filter prefix escapes the cross-check) is fixed.
  - sc_acquire.py:2249-2250 now requires `fd["prefix"] == "{ds}/snapshot_date={fd.snapshot_date}/subset-v2-10k/"`. :2150 already ties `fd.snapshot_date` to the 50K retrieval snapshot.
  - :2261-2263 turns the old `continue` into an error.
  - :2256-2258 requires every crossref or openalex upload prefix to be a key of `expected`, so its batch comparison and stray-JSONL check always run.
  - The wrong comment is gone.
- Finding 2 (an entry dropped from `objects_inline`) is fixed for the stated failure input. :2211-2216 now requires all of these:
  - `len(inline) == objects`;
  - distinct keys;
  - sizes summing to `bytes`;
  - exactly one `meta/SHA256SUMS` entry, whose sha256 equals `sha256sums_sha256`.
  - The `or` short-circuit protects the `sums[0]` access.
- The 3 tamper cases would fail on the previous code.
  - :391-396: both cases edit only the filter prefix. The old code reached `if p is None: continue` and nothing else checked that prefix, so validate-return exited 0 and both cases would report a failure.
  - :397-399: the old code also rejected this input, but with a different message ("differs from its record ... or is missing"), because the dropped key is a recorded batch. The fragment "objects_inline must list exactly its" did not exist before, so the case fails on the old code and does pin the new check.
- The honest generator path still validates, judging by the code (I did not run it).
  - cmd_upload_manifest (:1834-1847) builds `objects_inline` from the same `objs` list as `objects` and `bytes`.
  - It appends exactly one `meta/SHA256SUMS` entry, with `sums_sha`, the value it writes as `sha256sums_sha256`.
  - It deletes the SUMS file before the walk, so SUMS is never listed twice.
  - The honest filter prefix is built in this exact format, and the honest retrieval and filter records name every crossref and openalex prefix.
- The specific bypasses you asked about are not present:
  - **Empty `expected` set:** an entry is created only through `setdefault` when a batch exists, so `expected[pfx]` is never empty. A record with zero batches leaves its prefix out of `expected`, and :2257 then reports it (fails closed).
  - **Prefix named by two records:** only the OpenAlex 50K prefix is named twice, by the works retrieval and the entities retrieval. Their keys cannot collide: works uses `works/*`, and ENTITY_SETS (:847) is authors, institutions, sources and topics, enforced at :2128. :2143 requires equal snapshots. The filter cannot name a 50K prefix, because of :2249. An extra `flt.datasets` key only adds checks or errors.
  - **SHA256SUMS entry outside `meta/`:** a key such as `SHA256SUMS` or `x/meta/SHA256SUMS` is not `.jsonl` and does not satisfy the exactly-one `meta/SHA256SUMS` rule. A missing or duplicated `meta/SHA256SUMS` is refused. Relabelling an upload entry's `dataset` field does not escape the check, because :2259-2268 iterate over `expected` and do not depend on that field.
VERDICT: APPROVE (no critical or major finding; one minor residual in the same single-field-edit class as finding 2, which the human can route now or as a follow-up)
FINDINGS:
1. minor | datasets/scripts/lib/sc_acquire.py:2211-2216 (with :2269) | dataset-engineer
   - Failure input: an honest return set whose OpenAlex 10K prefix really holds an unrecorded `works/works-99999.jsonl`, both in S3 and in `objects_inline`. Edit one field in raw-zone-upload.yaml: rename that entry's `key` to a non-JSONL name such as `meta/notes.txt`. Keep its `bytes` and `sha256`.
   - Mechanism:
     - Count, distinct keys, byte sum and the SUMS entry are all unchanged, so the new completeness check passes.
     - The stray check at :2269 considers only keys ending in `.jsonl` outside `meta/`, so it no longer sees the file.
     - raw-zone-check compares only listed count, listed bytes and the `sha256sums_sha256` copied from the upload manifest. The S3 key list lives in work/upload-manifest.tsv, which is not in the return set.
   - Impact: validate-return passes, and the Hadoop glob `works/*.jsonl` ingests an unrecorded file. As with finding 2, this needs a hand edit of a return file; the generator output is correct by construction.
   - Fix: also recompute the SHA256SUMS digest from the inline list, in inline order, which upload-manifest writes in the same order as the SUMS lines (:1835-1840). Require `sha256_bytes(lines_bytes([f"{o['sha256']}  {o['key']}" for o in inl if o['key'] != 'meta/SHA256SUMS'])) == p['sha256sums_sha256']`. A rename would then also need consistent edits to the SUMS hash in both raw-zone files. Add a tamper case that renames an inline JSONL key.
ASSUMPTIONS:
- As in review-report-08, validate-return's threat model is single-field or careless hand edits of return files. A deliberate editor who keeps every hash consistent across files cannot be detected from text alone, because no return field is checked against S3 content beyond count and size.
- I verified all behaviour by reading the code. I ran nothing that executes it.
- Hadoop ingests only `<entity>/*.jsonl` in the crossref and openalex prefixes (manifest :316 and :614, carried over from review-report-08 and not re-read in this pass).
RISKS:
- The tamper case at :397-399 drops a recorded batch, which the old code also caught. It pins the new message but does not exercise the case of an unrecorded file whose totals were left unchanged. The rename case in finding 1 would cover that.
- The final ./scripts/check.sh by infra-engineer is still pending. No gate result covers this tree yet.
MANUAL ACTION REQUIRED: The human decides whether to fix minor finding 1 before commit C2 or accept it as a follow-up.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes minor finding 1 to dataset-engineer, now or as a follow-up. infra-engineer's final ./scripts/check.sh must pass, and then the human ratifies C2.

Files reviewed:
- /home/daniel/Projects/ScholarChain/datasets/scripts/lib/sc_acquire.py
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test-subset-v2.sh
- /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-15/review-report-08.md
- /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-15/agent-report-32.md

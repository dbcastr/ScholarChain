# Phase 15 review report 10: code-reviewer, re-review of the SHA256SUMS recomputation (agent-report-33)

Archived by the orchestrator on 2026-11-22, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15. Read-only re-review of the fix for review-report-09 finding 1. Scope: the `objects_inline` block of `_cross_checks` in datasets/scripts/lib/sc_acquire.py (SHA256SUMS recomputation and the non-JSONL key rule) and the 2 new tamper cases in datasets/scripts/tests/test-subset-v2.sh. Author report: docs/agent-runs/phase-15/agent-report-33.md.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: grep, sed-free reads (Read tool), git diff --stat (no output: the files are not tracked yet). Nothing that executes the code. No sbt and no check.sh.
TEST RESULTS: Not run, because the reviewer is read-only. The author reports these results in agent-report-33: "subset-v2 tests: 46 passed, 0 failed" (44 before, plus 2), "PASS validate-return accepts the generated return set", and "PASS validate-return rejects an inline JSONL key renamed to meta/notes.txt with bytes and sha256 kept". I did not observe these myself.
VALIDATION RESULTS:
- Finding 09-1 is fixed (sc_acquire.py:2217-2223). The check rebuilds the SHA256SUMS content from the inline list and requires both of these:
  - its SHA-256 equals `sha256sums_sha256`;
  - the size recorded on the `meta/SHA256SUMS` entry equals the rebuilt length.
  In the failure input from 09-1, a key is renamed to `meta/notes.txt` with `bytes` and `sha256` kept. The rebuilt line `<sha>  meta/notes.txt` then differs from the original `<sha>  works/works-99999.jsonl`, so the digest no longer matches and validate-return fails. Passing would also need the SUMS hash and size edited consistently in both raw-zone files. That is outside the single-field threat model agreed in reports 08 and 09.
- The rebuild matches the writer, `cmd_upload_manifest` (:1832-1847):
  - Line format: the writer emits `f"{h}  {rel}"` (:1838) and the check builds `f"{o['sha256']}  {o['key']}"` (:2220), with the same two spaces.
  - Joining: both use `lines_bytes`, defined at :121-122 as one `"\n"`-terminated line per entry, encoded as UTF-8. `write_lines` (:132-135) hashes those same bytes, and the file size is `len(data)`, so comparing the recorded size with `len(sums_data)` is correct.
  - Order: `objs` is built in sorted path order (:1835), and `meta/SHA256SUMS` is appended last (:1840) after the SUMS lines were written from the earlier entries (:1838-1839). `objects_inline` is `objs` in the same order (:1847). So "inline order minus meta/SHA256SUMS" is exactly the order of the SUMS lines. `yaml.safe_dump` keeps list order.
  - Exclusion: the writer deletes any stale SUMS file before it walks the directory (:1833). So the only `meta/SHA256SUMS` entry is the appended one, and the check leaves out exactly that key (:2220). Other files under `meta/` stay in the rebuild, as they do in the writer.
- The non-JSONL key rule (:2224-2227) cannot break the honest path. In Crossref and OpenAlex prefixes, the entity directories get only `{ent}-NNNNN.jsonl` files (from `assemble` at :1234-1235 and `_filter_entity` at :1439-1440). All other files go under `meta/` (:1256-1258, :1398, :1455-1457, :1503).
- Both tamper cases would fail on the previous code. The old code would still have rejected each edit, but through a different error, and each test requires a specific message:
  - :400-402 renames a recorded Crossref 50K batch. The old code would have reported only "differs from its record ... or is missing", not the required "does not reproduce meta/SHA256SUMS".
  - :403-405 renames a recorded OpenAlex 10K batch to `.txt`. The old code had no "that are not .jsonl batches" message.
- Honest path: the check on that path (:353-357) is unchanged, and the author reports it still passing (not observed by me).
- No new bypass found:
  - Adding, dropping, reordering or renaming any non-SUMS inline entry, or changing its sha256, changes the rebuilt digest.
  - Removing the SUMS entry or duplicating it is still caught by :2213-2214.
  - A tampered size on the SUMS entry is now caught by :2221 as well.
  - A key with an odd extension outside `meta/` is caught by both the digest and the new rule. A `.gz` key is still caught at :2232.
VERDICT: APPROVE
FINDINGS: none
ASSUMPTIONS:
- Same threat model as reports 08 and 09: single-field or careless hand edits of return files. An editor who keeps every hash consistent across files cannot be detected from text alone.
- I judged behaviour by reading the code only. I did not run anything.
RISKS:
- Low: the rename case at :400-402 renames a recorded batch, not the unrecorded stray file from the 09-1 failure input, which the generator does not produce. The new check does not depend on whether a key is recorded, and the required message proves the new check fired. So the coverage is adequate, but the exact 09-1 input is not reproduced end to end.
- The final ./scripts/check.sh by infra-engineer is still pending, and no gate result covers this tree yet.
MANUAL ACTION REQUIRED: none from this review. The human ratifies C2 after infra-engineer's final ./scripts/check.sh passes.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: infra-engineer's final ./scripts/check.sh must pass, then the human ratifies C2.

Files reviewed:
- /home/daniel/Projects/ScholarChain/datasets/scripts/lib/sc_acquire.py (:117-135, :1825-1848, :2200-2282)
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test-subset-v2.sh (:353-407)
- /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-15/review-report-09.md
- /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-15/agent-report-33.md

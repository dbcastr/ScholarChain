# Phase 15 agent report 32: dataset-engineer, review-report-08 findings 1-2 (validate-return tamper resistance)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report. Before this repair the orchestrator stopped the idle sbt server (`sbt --client shutdown`), with the human's approval, to free memory for the final check.

STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: review-report-08 findings 1 and 2 (minor), approved by the human for fixing before commit C2. This is a follow-up to repair-05 items 1-3 and work order 11.

## Summary

Both findings are fixed in `_cross_checks` (datasets/scripts/lib/sc_acquire.py), each with tamper tests. The honest generator output still validates (the positive end-to-end case passes).

**Finding 1: the 10K filter prefix could escape the batch cross-check. Fixed.**
- validate-return now requires `fd["prefix"] == f"{ds}/snapshot_date={fd['snapshot_date']}/subset-v2-10k/"` for the crossref and openalex entries of filter-subset-v2-10k.yaml.
- The old `if p is None: continue` is now an error: "a retrieval or filter record names prefix …, which raw-zone-upload.yaml does not hold".
- Every crossref and openalex upload prefix must be named by a retrieval or filter record, so its batch comparison and stray-JSONL check always run. Otherwise: "… is not the prefix of any retrieval or filter record; its JSONL files cannot be checked".
- The wrong comment ("reported by the prefix-set check above") is gone.
- Two tamper cases edit the 10K Crossref filter prefix to `subset-v2-10K`. One expects the prefix-format error. The other expects that the real 10K upload prefix is flagged as unchecked.

**Finding 2: an entry could be dropped from `objects_inline`. Fixed.**
- For every prefix with `objects_inline`, validate-return requires:
  - exactly `objects` entries;
  - distinct keys;
  - sizes summing to `bytes`;
  - exactly one `meta/SHA256SUMS` entry, whose SHA-256 equals `sha256sums_sha256`.
- Tamper case: one JSONL entry is removed from the OpenAlex 50K prefix's `objects_inline` while `objects`, `bytes` and the SUMS hash stay unchanged. It is refused with "objects_inline must list exactly its …".

**sbt.** Not run this round. I changed no Scala and touched only `datasets/scripts/**`, which the Stop hook does not count as relevant source (only `datasets/samples|schemas/` and the manifest count). The last `sbt --client check` passed at 19:20:04 (my previous report); my edits since then are outside the relevant set. If the Stop hook asks for a run, it will be run once and reported.

FILES CREATED: none
FILES MODIFIED:
- datasets/scripts/lib/sc_acquire.py: `_cross_checks` (inline completeness; filter-prefix format; every crossref/openalex prefix needs a record; missing prefix is an error)
- datasets/scripts/tests/test-subset-v2.sh: 3 tamper cases

COMMANDS RUN:
- `python3 -I -B -c 'import ast…' lib/sc_acquire.py` (parse ok)
- `bash -n tests/test-subset-v2.sh`
- `bash datasets/scripts/tests/test-subset-v2.sh`
- `python3 -I -B datasets/scripts/tests/test_acquire.py`
- `shellcheck -x` on 13 scripts
- `bash datasets/scripts/validate-datasets.sh`
- No network, AWS call, sbt or commit.

TEST RESULTS:
- subset-v2 end-to-end tests: 44 passed, 0 failed (41 before, plus 3 tamper cases).
- subset-v2 unit tests: 22 passed, 0 failed.
- `sbt check`: not run this round (reason above).

VALIDATION RESULTS:
- `validate-datasets.sh` exit 0:
  - validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)
  - validate-samples: OK (21 sample files; hashes, provenance, identifiers, and privacy checks pass)
  - validator self-tests: 48 passed, 0 failed; subset-v2 unit tests: 22 passed, 0 failed; fetch-script tests: 24 passed, 0 failed; bounded-transfer tests: 28 passed, 0 failed; subset-v2 tests: 44 passed, 0 failed
  - bounded-by-default OK; no-bytecode OK
  - validate-return: OK (templates; 11 provenance files)
  - final line "validate-datasets: OK"
  - 166 PASS lines in total.
- `bash -n`: 17 scripts OK, run inside step 1 of the gate.
- `shellcheck -x`: exit 0 on 13 scripts.

VERIFIED SOURCES AND LICENSES: unchanged (agent-report-23).
UNVERIFIED ITEMS: unchanged (agent-report-23 and the repair-05 report).
ASSUMPTIONS:
- As the reviewer stated, validate-return's threat model includes hand edits of return files. These checks harden against that; the honest generator path was already correct.
- Hadoop ingests only `<entity>/*.jsonl` in the crossref and openalex prefixes, so the stray check covers non-`meta/` `.jsonl` keys.
RISKS:
- None new.
- Still open from earlier (a reviewer RISK, outside the routed findings): `fetch-openalex.sh` cannot pass `--max-requests` through. It fails closed above 150,000 entity keys.
MANUAL ACTION REQUIRED:
- Orchestrator: re-review of the changed lines (`_cross_checks` in sc_acquire.py and the 3 tamper cases).
- infra-engineer: the final full ./scripts/check.sh, as planned.
- Human: none new.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer re-review of the repaired lines, infra-engineer's final ./scripts/check.sh, then human ratification of commit C2

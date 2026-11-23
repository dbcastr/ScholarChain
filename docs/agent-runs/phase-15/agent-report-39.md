# Phase 15 agent report 39: dataset-engineer, work order 16 (manifest recorded from the returned subset-v2 set)

Archived by the orchestrator on 2026-11-23, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-16-dataset.md (C3: record the returned subset-v2 set in the manifest)

## Summary
- **Returned set validated.** All 11 provenance files carry `script_commit: 5c4c1dd52191b84f50849066529447d9498cc8e8` and `tree_state: clean`. That commit is the current HEAD. So this is the C2.1 set.
- **Independent checks agree:**
  - venues-v50.txt sha256 is 7bf0f734… and venues-v10.txt is 3958324…. Both equal the dblp-extract.yaml values and decision-08.
  - The gunzipped DOI lists have 48,953 lines (sha256 e759480c…) and 9,802 lines (sha256 7b50204f…). Both equal dblp-extract.yaml.
  - The returned set is 326,085 bytes.
- **Manifest updated from the returned files only.** Each fact names the return file it came from.
- **Estimates the data contradicts are corrected.**
- **The early-break test is added**, plus a test that fails if any manifest course-run fact drifts from the returned files.
- I mutation-checked both new tests in scratch copies. Removing the `break` fails the early-break test with members_read (15, 15). Removing the drain-loop hashing fails it on the MD5 refusal. Changing one OpenAlex batch record count, or setting residual 83 to 80, fails the manifest test.

## Decisions for you
1. **dblp and ORCID download dates are not recorded.** The return set does not hold them, because `fetch-*.sh --full` writes no return file. I did not invent them.
   - I recorded `retrieval_date: "UNVERIFIED: <data URL>"`, plus `local_verification_date: "2026-11-23"` and a note. On that date, size, MD5 and SHA-256 were recomputed on the local file (dblp-count.yaml, orcid-extract.yaml).
   - acquisition-record-01 places the ORCID download in C2 (ae04d88). If the human knows the exact download dates, they can be filled in.
2. **The 83 residual e-mail-like records are recorded as accepted** (new resolved DQ-15, the ORCID privacy bullet, and `orcid.course_run.redaction.residual_decision`). acquisition-record-01 says the human may still override.
3. **DQ-11 is recorded as "default kept"**, as decision-08 says. The uploaded data was built with abstract-drop-v1. DQ-05 (whether abstracts may be embedded) stays open.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/datasets/dataset-manifest.yaml
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test_acquire.py
- /home/daniel/Projects/ScholarChain/datasets/README.md (portfolio retrieval dates, DQ-10 and DQ-11 status, observed upload size, return-set size)
- datasets/subsets/subset-v2/ is unchanged. It is still untracked, for the human to commit.

## Manifest changes
- **conventions.subset_v2:**
  - `inputs` now give the observed counts: 10,621 and 50,781 works.
  - New `course_run` block:
    - return-set commit;
    - API request window 04:52:32Z to 09:37:23Z;
    - raw-zone upload: 8 prefixes, 77,400 objects, 14,408,497,959 bytes, full_object_list_sha256 977cc818…;
    - per-dataset bytes: dblp 37,223,505, Crossref 655,349,030, OpenAlex 2,117,089,571, ORCID 11,598,835,853;
    - raw-zone check: pass, aws:kms;
    - the InvalidPart retry of authors-00009.jsonl.
- **dblp:**
  - size.observed.bytes 1,107,081,001; integrity.sha256 20e45961…;
  - `course_run`: count pass, venue lists with sha256 and streams, years 2010-2026, both tiers (records, bytes, sha256, types, mentions, DOI and ORCID counts and list hashes), exclusions, nested check;
  - `storage.uploaded` per prefix; subset status set to run and approved.
- **crossref:**
  - snapshot_id `crossref-rest-api-2026-11-23`; snapshot and retrieval date 2026-11-23;
  - new `course_run_prefix` with that date. `raw_prefix` keeps YYYY-MM-DD, because LocalRawZoneSuite needs it;
  - size.observed 655,349,030; integrity.sha256 = SHA256SUMS of the 50K prefix (8d833e45…);
  - `course_run`: 49,591 requests in total, counts and HTTP figures, all 9 + 2 batch sha256/records/bytes;
  - settings: runs 1-2 used the polite pool. The C2.1 header says public pool, but that run sent 0 requests; the manifest explains this.
- **openalex:**
  - retrieval_date and course_run_snapshot_date 2026-11-23. `course_run_prefix` is dated, and `raw_prefix` 2026-10-14 is kept;
  - size.observed 2,117,089,571; integrity.sha256 = SHA256SUMS of the 50K prefix (69d28834…);
  - `course_run`: works 48,956 requests and entities 85,532 (total 134,488), all single lookups (batch_requests 0, so USD 0 under the documented pricing), all 30 + 9 batch hashes.
- **orcid:**
  - size.observed 57,290,954,546; integrity.sha256 9862de6b…;
  - `course_run`:
    - iD collection per source, union 65,005 and 12,438;
    - extract: 31,152,265 members read, peak 235 MiB, 1 oversize;
    - tiers: 50K has 65,005 requested, 64,877 records, 22 missing, 106 malformed, 9,836,992,398 bytes. 10K has 12,438 requested, 12,416 records, 1 missing, 21 malformed, 1,753,021,665 bytes;
    - redaction: 5,226 records, 7,176 entries, 0 failures, digests, residual_email_like_records 83 accepted;
  - `storage.uploaded`: 12,420 and 64,881 objects, which is the records plus 4 meta objects each.
- **hadoop_globs_recommended** is unchanged for every dataset. I added a note confirming it matches the uploaded prefixes. ORCID meta/ holds no .xml; dblp prefixes hold one .xml each; the JSONL files sit only in the entity directories.
- **Questions:** DQ-10 resolved (decision-08 lists and hashes). DQ-11 resolved with the default kept. DQ-15 added for the residual records. DQ-08 updated with the observed 14.41 GB.

## Estimates corrected
| Item | Earlier estimate | Observed |
|---|---|---|
| ORCID record size | about 15 KB, 0.4-1.6 GB in total | about 152 KB (50K) and 141 KB (10K) per record; 9.84 GB and 1.75 GB |
| ORCID 64 MiB splits (arithmetic on the bytes) | — | about 27 (10K) and 147 (50K) |
| Raw-zone upload | under 5 GB | 14.41 GB; about USD 0.33/month at the same unverified price |
| dblp bytes per record | about 1.2 KB | about 600-620 bytes |
| Crossref DOIs in the 50K input | 42,000-47,500 | 48,953 (96.4%) |
| Crossref size and time | about 10 KB per work, 0.4-0.5 GB, 1.5-2 h | about 11.0 KB per work, 527 MB of works JSONL, 4 h 09 min request window |
| OpenAlex | snapshot-based figure only | API route: about 16.6 KB per work |

## Tests
- **Early-break test (review-report-11 follow-up):** `orcid_extract_early_break_reads_fewer_members_and_still_hashes_the_whole_archive`.
  - All 3 requested iDs come first in the archive, followed by 12 incompressible 1 MiB filler members. The compressed tail is longer than 3 × 4 MiB, so the drain loop runs after GunzipReader has buffered part of the file.
  - It asserts:
    - the early-break log line was printed;
    - members_read == 3, below the archive's 15 file members;
    - the counting reader served exactly len(archive) bytes;
    - md5_computed equals the archive MD5, which equals md5_published, and sha256 equals the archive SHA-256;
    - the tier counts are (3, 3, 0, 0, 1) and the 3 files are promoted.
- **Manifest drift test:** `manifest_course_run_facts_match_the_returned_set`. It does nothing if datasets/subsets/subset-v2/ is absent.
- `manifest_raw_prefixes_match_the_local_raw_zone` now asserts the 2026-11-23 course-run prefixes for OpenAlex and Crossref, instead of the YYYY-MM-DD placeholder.

COMMANDS RUN:
- `python3 -I -B datasets/scripts/lib/sc_acquire.py validate-return datasets/subsets/subset-v2` (before any edit)
- sha256sum and gzip line counts on the returned venue lists and DOI lists; script_commit and tree_state check on every return file
- `python3 -I -B datasets/scripts/tests/test_acquire.py` (also in scratch mutation copies under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/)
- `python3 -I -B datasets/scripts/lib/sc_datasets.py validate-manifest`; duplicate-key scan of the manifest
- `datasets/scripts/validate-datasets.sh` (full gate, after the edits)
- `bash -n` on all 17 dataset shell scripts
- `shellcheck -x` on all 17 dataset shell scripts
- `sbt check` (once)

TEST RESULTS:
- `validate-return` (before edits): `validate-return: OK (return set; 11 provenance files, cross-file checks, privacy scan)`, exit 0.
- `test_acquire.py`: `subset-v2 unit tests: 29 passed, 0 failed`.
- `validate-datasets.sh` (2m36s, exit 0, 0 FAIL lines in the log):
  ```
  == 2/7 manifest required fields
  validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)
  == 3/7 samples
  validate-samples: OK (21 sample files; hashes, provenance, identifiers, and privacy checks pass)
  == 4/7 validator self-tests
  validator self-tests: 48 passed, 0 failed
  subset-v2 unit tests: 29 passed, 0 failed
  fetch-script tests: 24 passed, 0 failed
  bounded-transfer tests: 28 passed, 0 failed
  subset-v2 tests: 53 passed, 0 failed
  == 5/7 bounded-by-default static check
  bounded-by-default OK (...)
  == 6/7 no Python bytecode under datasets/
  no-bytecode OK (no __pycache__, .pyc or .pyo under datasets/)
  == 7/7 subset-v2 return set (templates, and the returned provenance files when present)
  validate-return: OK (templates; 11 provenance files)
  validate-return: OK (return set; 11 provenance files, cross-file checks, privacy scan)
  validate-datasets: OK
  ```
  Step 1 printed 17 `bash -n OK` and 7 `python parse OK` lines.
- `bash -n`: OK for all 17 scripts.
- `shellcheck` (version 0.11.0): no findings, exit 0.
- `sbt check`: exit 0, total time 922 s. It ended with:
  ```
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] Total time: 0 s, completed Nov 23, 2026, 3:27:51 PM
  ```
  Per-suite summaries, all with Failed 0 and Errors 0: 381, 381, 153, 492 (2 ignored), 405 (3 ignored), 215, 125, 15, 286, 137, 5. The marker timestamp is 2026-11-23 15:27:51 -0600.

VALIDATION RESULTS: The manifest validates. The returned set validates. The new manifest-to-return-set test passes. There are no duplicate YAML keys.

VERIFIED SOURCES AND LICENSES: No license changed. No network access was used. Every new fact comes from datasets/subsets/subset-v2/*.yaml, the decision records, or acquisition-record-01.

UNVERIFIED ITEMS:
- dblp and ORCID download dates (marked UNVERIFIED with the data URL).
- Decompressed size of the dblp release (not recorded; about 6.2 GB estimated).
- Peak local disk during the run (not in the return set).
- S3 price used for the DQ-08 cost figure.

ASSUMPTIONS:
- Crossref and OpenAlex `integrity.sha256` holds the SHA-256 of the 50K prefix's meta/SHA256SUMS. It covers every object of that prefix transitively, and `sha256_of` explains this.
- `size.observed.bytes` for Crossref and OpenAlex means the uploaded course-run bytes of both tiers, as stated in each `source`.
- The 1 oversize ORCID record is in the 50K tier, per acquisition-record-01.

RISKS:
- `fetch-openalex.sh` cannot pass `--max-requests` and fails closed above 150,000 requests (acquisition-record-01 follow-up). This run used 85,532 entity requests. A larger run would hit the ceiling. Not in this work order.
- The ORCID records are about 10x larger than hadoop-engineer H-1 assumed (about 27 and 147 splits of 64 MiB). This is for hadoop-engineer and infra-engineer to note.

MANUAL ACTION REQUIRED:
- Commit datasets/subsets/subset-v2/ together with these changes.
- Optionally supply the dblp and ORCID download dates.
- Confirm or override the residual-record acceptance (DQ-15) and the DQ-11 default.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: dataset validation tests and manifest review, then infra-engineer's final check.sh, then human ratification

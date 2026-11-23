# Phase 15 review report 11: code-reviewer, review of the ORCID extract memory repair (agent-report-36)

Archived by the orchestrator on 2026-11-23, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15, short read-only review of dataset-engineer's urgent repair of the ORCID extract memory growth (agent-report-36). Scope is the uncommitted datasets/** diff against HEAD ae04d88.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- git diff --stat; git diff of sc_datasets.py, sc_acquire.py, fetch-orcid.sh, test_acquire.py, test-fetch-scripts.sh, test-subset-v2.sh, templates/*, README.md
- sed -n / grep reads of sc_acquire.py (gunzip_stream, DropCacheReader, GunzipReader, preflight, header, cmd_bulk_fetch, cmd_orcid_extract, validate_return, _cross_checks, RETURN_FILES, atomic_write), sc_datasets.py (_iter_tar_prefix), fetch-orcid.sh, test-subset-v2.sh, README.md
- grep and sed reads of the CPython 3.15 stdlib /home/linuxbrew/.linuxbrew/lib/python3.15/tarfile.py (TarFile.open, next, __iter__, _load, every use of `members`)
- bash -n datasets/scripts/fetch-orcid.sh (OK); bash -n datasets/scripts/tests/test-subset-v2.sh (OK)
- One grep was refused by the guard as a gated-script false positive. I did not retry it and got the same coverage from narrower greps.
TEST RESULTS: not run (the reviewer is read-only). The work order cites these results from dataset-engineer's run: validate-datasets OK; subset-v2 unit tests 27/0; subset-v2 tests 53/0; and on the old-code copy, 2 regression failures.
VALIDATION RESULTS:
- Root cause confirmed in the 3.15 stdlib. tarfile.open "r|" calls `cls(name, filemode, stream, **kwargs)` (tarfile.py:2029), which passes the _Stream as fileobj. `self.stream` stays False, so next() runs `self.members.append(tarinfo)` (tarfile.py:2987-2988).
- Clearing tf.members is safe in stream mode. `members` is read only by getmembers, _getmember, __iter__ and _load (tarfile.py:2228, 3015, 3078, 3093). The extract calls extractfile with a TarInfo, and only for isfile() members, so no member-list lookup happens. next() does not use the list: firstmember is held separately, and advancing the offset uses only `offset` and `tell()`. iter_tar_stream (sc_datasets.py:536-552) clears the list before each next() and once more at the end of the archive.
- Memory is bounded on every path that reads the archive:
  - Normal end: the list is empty.
  - Early break (sc_acquire.py:1862-1864): at most one TarInfo. The drain loop (1865-1870) reads 4 MiB chunks.
  - Error-document path: one record, capped by max_record_bytes, the same as the record path.
  - Oversize members are skipped without being read.
  - found, malformed, red_failed and redaction_rows grow only with the requested iDs.
  - _iter_tar_prefix uses the same helper.
  - No other tarfile iteration exists under datasets/scripts.
- Hashing: gunzip_stream hashes every chunk as it reads it from fh. After the tar pass, the drain loop reads the rest of the file from the same DropCacheReader and hashes it. Every compressed byte is therefore hashed exactly once on both the full-pass and early-break paths. DropCacheReader returns the bytes unchanged; there is a test for this.
- Nothing is promoted on an MD5 mismatch (raised at 1872-1873) or on the RSS stop (raised inside the loop at 1824-1827). Both happen before old upload/ trees are cleared and before any promotion or return-file write (1880 onward). The memory-stop test asserts that neither upload/ nor orcid-extract.yaml exists afterwards. The e2e test still covers the MD5-mismatch case.
- The regression tests would fail on the old code:
  - orcid_extract_keeps_no_tar_member_list... drives cmd_orcid_extract itself through a spy on tarfile.open and asserts `len(members) <= 1`. With the old `for m in tf` on 3.14/3.15, the list ends with every member.
  - The helper test checks both list length and the tracemalloc peak.
- Re-run truthfulness holds:
  - snapshot_date still comes from `state.setdefault` (unchanged), and a different --snapshot-date is still refused.
  - started_at_utc is state["first_started_at_utc"].
  - requests_this_run = total minus the attempts-log count before the run, so it is 0 on a cached re-run. The e2e test asserts 0 requests and identical JSONL.
  - The legacy entry is seeded before any request, from the meta/ copy, before this run overwrites that copy.
  - The `finally` block records every run that sent requests, including interrupted and refused runs.
- validate-return's new checks are consistency checks on top of the old gates. They cannot rescue a stale or mixed set:
  - ae04d88 return files lack retrieval.* and fail KIND_KEYS as missing keys.
  - The mixed-commit check (sc_acquire.py:2211-2213) and the tree_state and HEX40 header checks are untouched.
  - A malformed request_runs raises inside the existing try, which reports "cross-file check could not complete" and fails closed.
- The same-commit and clean-tree checks are not weakened. preflight, _validate_header and the commit check are unchanged. The new tests use the existing tests-only SCHOLARCHAIN_ALLOW_DIRTY_TREE, which still records the true tree_state.
- README re-run sequence:
  - The flags match runbook steps 1-4.
  - Only $W/work/dblp-extract and $W/work/orcid-ids are read as inputs. The only readers of return/ are raw-zone-plan and raw-zone-compare (reading raw-zone-upload.yaml), which steps 5-8 regenerate.
  - The recommended `mv "$W/return/subset-v2" "$W/old-return-..."` moves only the return set, which write_return/atomic_write recreate. It touches neither work/bulk, upload/ nor the archive.
  - The README explicitly forbids deleting the cache and the archive.
- fetch-orcid.sh: --max-rss-mib is checked against ^[0-9]+$ and appended only to the orcid-extract argument array. The help range 2,42 ends exactly at the header.
VERDICT: APPROVE
FINDINGS: severity | file:line | failure input | expected impact | owning agent
- minor | datasets/scripts/tests/test_acquire.py:235-243 (with sc_acquire.py:1862-1870) | No test reaches the early-break branch ("every requested iD was seen") followed by the raw drain loop. Both new extract tests add an absent iD to force a full pass, and the e2e ORCID case has 1 missing iD. A break in the drain loop would go undetected: for example, draining raw_fh after GunzipReader has buffered part of it, or a hasher left out of the drain. | The early-break path is bounded and correct today by construction (verified above). It is rare with the real 50K list, since some iDs are missing from the archive. If it regressed, the computed MD5 would differ from the published one and the extract would fail closed, so no wrong data would be promoted. Low impact, non-blocking. Add a case where every requested iD is present, then assert members_read is below the archive's member count and md5_computed equals the archive MD5. | dataset-engineer
ASSUMPTIONS:
- The running Python is 3.14/3.15, as the return files record. The fix does not depend on the version.
- The cited test output is from dataset-engineer's run. I did not run any test.
RISKS:
- The legacy request_runs entry for Crossref (runs [1, 2]) attributes all 49,591 requests to the settings in run 2's return file. Run 1's settings were never logged. The entry's note says this explicitly, and the e2e test shows the mechanism records the later run's settings. Honest but coarse; acceptable as disclosed.
- peak_rss_mib uses ru_maxrss, which excludes page cache. Whether DONTNEED reduces the WSL host's memory use is UNVERIFIED, as the report says. The README points to `free -m` for watching the VM total.
- Single-allocation growth inside tarfile, such as a huge PAX header, would not be caught by the every-10,000-members RSS check. This applies only to an untrusted archive. The archive is gated by the .sha256 marker, which fetch-orcid.sh --full writes only after its MD5 matches.
- The fetch-orcid.sh help says "0.5-2 h" and the README says "hours". Both are marked UNVERIFIED and roughly consistent.
MANUAL ACTION REQUIRED: none from this review beyond the human's ratification and commit, and then the README re-run at the fixed commit, as dataset-engineer's report describes.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator may route the minor test-gap finding to dataset-engineer; it is optional and does not block. Then infra-engineer's check.sh result, and human ratification.

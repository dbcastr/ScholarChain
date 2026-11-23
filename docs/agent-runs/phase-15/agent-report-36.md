# Phase 15 agent report 36: dataset-engineer, urgent repair of the ORCID extract memory growth

Archived by the orchestrator on 2026-11-23.

## Context (orchestrator)
- On the human's laptop, `fetch-orcid.sh --extract-ids` over the real 57.3 GB ORCID archive crashed the WSL VM. The human reported "I think running the script just causes wsl to crash" and a terminal "heartbeat" message.
- The orchestrator inspected the run read-only. No process was left, and nothing was promoted. Staging had stopped near shard 423. The cause found in the code: `for m in tf` over `tarfile.open(mode="r|")` appends every TarInfo to `tf.members`.
- The repair was routed by message; this report is verbatim from the agent.
- The acquisition at C2 (ae04d88) is abandoned. The return set must be regenerated at the commit that contains this fix (C2.1).

## Report (verbatim)

STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: Phase 15 urgent repair. `fetch-orcid.sh --extract-ids` crashed the WSL VM through unbounded memory growth. Bound its memory and audit the other stream loops. Add a regression test that fails on the old code. Answer whether the steps re-run at a new commit reuse the cache without new requests, and keep that reuse truthful. Update the runbook, including a tmux and stay-awake note. Work only in datasets/**. No downloads, no AWS, no commits; nothing run over the real archive; docs/agent-runs not touched.

### Summary

The orchestrator's root cause is right, and I confirmed it on this machine.

- **Python version.** The run used Python 3.15.2 (every return file records `tools.python: 3.15.2`).
- **Why the list grows.** CPython 3.14 and 3.15 do have an "only keep members outside stream mode" guard in `TarFile.next()`. But it only switches on when `TarFile` is built with `stream=True`. `tarfile.open(mode="r|")` passes its `_Stream` in as `fileobj` instead, so `TarFile.stream` stays False and every TarInfo is appended to `tf.members`.
- **Measured on 3.15.2 and 3.14.4.** Reading 20,000 PAX members left `len(tf.members) == 20000` and used 13.4 MB.
- **Real cost.** The real `cmd_orcid_extract` peaked at 154 MiB with 50K members and 393 MiB with 400K. That is about 0.7 KB per member, so roughly 17 GB at 25M members (the archive's member count is UNVERIFIED).
- **After the fix.** Peak RSS is 131 MiB at 50K members, 171 MiB at 400K and 172 MiB at 1.6M (measured in fresh processes on synthetic archives). It stays flat around 172 MiB, held by the fixed decompression buffers.

What the staging directory shows (read-only):
- It holds 28,732 files, written 2026-11-23T15:07:12Z to 16:03:23Z, shards 000 to 43X.
- `work/orcid-extract/` was created at 13:09Z (07:09 local, UTC-6), and `files.tsv` was rewritten at 15:07Z. So there were two extract attempts. Each attempt clears staging when it starts, so the 27,658 records and shard 423 you were given were most likely the first attempt.
- In the second attempt the write rate fell from about 7,000 per 10 minutes to 601 and then 121 before it stopped. That fits memory thrashing.

### Fix

1. **Bounded tar iteration.** New helper `sc_datasets.iter_tar_stream(tf)` empties `tf.members` before each `tf.next()`, so it holds at most one TarInfo. This works on every Python version. It is used in `cmd_orcid_extract` (sc_acquire.py, replacing `for m in tf`) and in `sc_datasets._iter_tar_prefix`; there are no other tarfile loops. Never write `for m in tf` over a large archive (the helper's docstring says why).
2. **Memory stop.** `orcid-extract` checks its peak RSS every 10,000 members. If it passes `--max-rss-mib` (default 2048, minimum 256; also accepted by `fetch-orcid.sh`), it stops with a clear error and promotes nothing.
   - The log prints peak memory every million members.
   - The return file records `peak_rss_mib` and `parameters.max_rss_mib`.
3. **Page cache.** `DropCacheReader` calls `posix_fadvise` DONTNEED every 256 MB of archive read, so the 57 GB stream does not fill the VM's page cache. This is a precaution; its effect on the Windows host's memory use is UNVERIFIED.
4. **Other per-member state in the extract.** `found`, `malformed`, `red_failed` and `redaction_rows` only grow for requested iDs, which is O(wanted). The other counters are plain integers, and the staging clean-up is O(staged files).
5. **Other large-stream loops: none grow with the input.**
   - `dblp_scan` holds at most one decompressed block plus the current record.
   - `dblp-count` keeps tables per stream and per (stream, year).
   - `dblp-extract` (`seen_keys`, `acc`) grows only with the selected records.
   - The bulk assembly (`seen`, `index`, `status_rows`) and the attempts logs grow only with the requested keys.
   - `filter-subset` and `collect-orcid-ids` read JSONL line by line.
6. **Truthful re-runs (item 4).** Each bulk-retrieval return file gets a new `retrieval:` block:
   - `first_request_at_utc` and `last_request_at_utc`, taken from the attempts logs;
   - `requests_total` and `requests_this_run`;
   - `request_runs`: every run that sent requests, with its own settings (pool, concurrency, rate, batch, max_retries), outcome and commit. It is written even when a run is interrupted or stops.

   Why `request_runs` is needed: the header `parameters` describe the run that writes the file. Without it, re-running Crossref without `SCHOLARCHAIN_CONTACT_EMAIL` would have recorded `pool: public`, but the data was fetched through the polite pool.

   Jobs started before this change have no per-run log. Their earlier runs are summarised once, from the copy of their last return file under `upload/.../meta/`. `validate-return` now requires the block and checks it:
   - the request total equals the sum of the per-entity `http.requests`;
   - `request_runs` adds up to that total;
   - the request window lies inside `started_at_utc`..`ended_at_utc`;
   - a run that sent requests is the last entry.

### Item 4 answers (from reading the code and the cache, read-only)

**Does each re-run reuse the cache with no new requests? Yes, for every step, as long as `--refresh` is not passed.**
- **`fetch-dblp.sh --full`:** reuses the `.md5`, the DTD and its `.md5`, and `headers.txt` (each skipped when the file is non-empty). It reuses the 1,107,081,001-byte release because its size matches, then re-checks the MD5, `gzip -t` and the DOCTYPE locally. It writes no return file, so it is not needed.
- **`subset-dblp.sh --count` and `--extract`:** never use the network; they read the cached release. The outputs are byte-identical; only the return-file headers change.
- **Crossref, OpenAlex works and OpenAlex entities bulk:** every key is cached. That is 48,953 works items each and 85,525 entity items (`.json` or `.404`), and all three return files show `failed: 0`. So nothing is pending and no request is sent.
  - The entity keys are recomputed from the re-assembled works JSONL, which comes out byte-identical. Run works before entities.
  - The end-to-end test checks that a re-run sends zero requests and writes identical JSONL.
- **`filter-subset.sh` and `collect-orcid-ids.sh`:** local files only.
- **`fetch-orcid.sh --full`:** reuses `article.json`, rebuilds `files.tsv` locally, and reuses the archive because its `.sha256` exists and the size matches; the MD5 is not recomputed. `--extract-ids` runs the same metadata step without network and recomputes the MD5 during its pass.

**What dates will the re-run record?**
- `snapshot_date` stays `2026-11-23` for Crossref and OpenAlex. It comes from `state.json`, set once when each job started; a different `--snapshot-date` is refused.
- `started_at_utc` stays the job's first start: 04:52:27Z for Crossref, 04:52:42Z for works, 06:38:21Z for entities.
- `ended_at_utc` becomes the time of the re-run, as before (it means "this generator run ended").
- `runs` becomes 3 for Crossref and 2 for works and entities.
- The new `retrieval` block will record (checked read-only against the cached logs; every window is inside its job's start and end):

| Job | Request window (UTC, 2026-11-23) | requests_total | Equals recorded http.requests | requests_this_run |
|---|---|---|---|---|
| Crossref | 04:52:32Z to 09:01:36Z | 49,591 | yes | 0 |
| OpenAlex works | 04:52:47Z to 06:35:02Z | 48,956 | yes | 0 |
| OpenAlex entities | 06:38:27Z to 09:37:23Z | 85,532 | yes | 0 |

- `request_runs` will be seeded from the `meta/` copies:

| Job | runs | Settings recorded |
|---|---|---|
| Crossref | [1, 2] | polite, 3, 8.0 (from run 2's return file; run 1's settings were never logged, and the note says so) |
| OpenAlex works | [1, 1] | keyless, 3, 8.0 |
| OpenAlex entities | [1, 1] | keyless, 3, 8.0 |

**Must anything be deleted or moved? Nothing is required.**
- Each step overwrites its own outputs.
- The extract clears the stale `$W/work/orcid-extract/staging/` itself when it starts.
- A half-finished re-run cannot slip through: `validate-return` refuses a set that mixes commits.
- One move is recommended. It touches no cache and no archive, and nothing reads the old return set as input:
  `mv "$W/return/subset-v2" "$W/old-return-ae04d88"`
- Do not move or delete `$W/upload/` or `$W/work/bulk/` before the bulk re-runs. They hold the cached responses and the `meta/` copies the `request_runs` summary is built from.

### Files

FILES CREATED: none in the repository. Throwaway probe scripts are in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/ (members_probe.py, rss_probe.py, staging_times.py, window_check.py, legacy_preview.py, and oldcode/, a copy of datasets/ with the old loop put back).

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/datasets/scripts/lib/sc_datasets.py: `iter_tar_stream`, used by `_iter_tar_prefix`.
- /home/daniel/Projects/ScholarChain/datasets/scripts/lib/sc_acquire.py: `DropCacheReader`, `peak_rss_mib`, `RSS_CHECK_EVERY`, the bounded orcid-extract loop with the memory stop, `--max-rss-mib`, `_attempt_window`, `BULK_SNAPSHOT_RULE`, `RUN_PARAM_KEYS`, `_legacy_request_runs`, the `request_runs` logging in `cmd_bulk_fetch`, and the new `validate-return` checks.
- /home/daniel/Projects/ScholarChain/datasets/scripts/fetch-orcid.sh: `--max-rss-mib` passed through; help text.
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test_acquire.py: 5 new cases (2 regression tests, memory stop, page-cache reader, request window and legacy seeding).
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test-subset-v2.sh: re-run truthfulness checks, legacy-state seeding, 3 tamper cases.
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test-fetch-scripts.sh: line 135, `ls` replaced by `find` (an older shellcheck SC2012 finding).
- /home/daniel/Projects/ScholarChain/datasets/subsets/templates/{crossref,openalex-works,openalex-entities}-retrieval-subset-v2-50k.yaml: new `retrieval` block.
- /home/daniel/Projects/ScholarChain/datasets/subsets/templates/orcid-extract.yaml: `max_rss_mib`, `peak_rss_mib`.
- /home/daniel/Projects/ScholarChain/datasets/README.md: the tmux and stay-awake note under step 4, and a new "Re-running the return set at a new commit" section with the exact commands.

### Commands and results

COMMANDS RUN:
- `python3 -I -B datasets/scripts/tests/test_acquire.py`
- `bash datasets/scripts/tests/test-subset-v2.sh`
- the old-code check (scratch copy with the old loop): `python3 -I -B oldcode/datasets/scripts/tests/test_acquire.py`
- the RSS probes (`rss_probe.py` at 50K, 400K and 1.6M members, new and old code)
- `bash datasets/scripts/validate-datasets.sh`, twice; the final run was after the last edit
- `shellcheck -x` on all 17 dataset shell scripts
- read-only inspection of $HOME/scholarchain-cache (ls, find, counts, YAML greps, and probe scripts that only read)

TEST RESULTS (the final run, observed):
```
validate-datasets exit 0
validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)
validate-samples: OK (21 sample files; hashes, provenance, identifiers, and privacy checks pass)
validator self-tests: 48 passed, 0 failed
subset-v2 unit tests: 27 passed, 0 failed
fetch-script tests: 24 passed, 0 failed
bounded-transfer tests: 28 passed, 0 failed
subset-v2 tests: 53 passed, 0 failed
bounded-by-default OK (...)
no-bytecode OK (no __pycache__, .pyc or .pyo under datasets/)
validate-return: OK (templates; 11 provenance files)
validate-datasets: OK
```
- bash -n: OK for all 17 scripts (13 under scripts/, 4 under tests/).
- Python parse: OK for all 7 Python files.
- `shellcheck -x exit 0` (ShellCheck 0.11.0).
- **Old code fails the regression tests** (scratch copy with `for m in tf` put back):
  ```
  FAIL tar_stream_iteration_holds_at_most_one_member_and_bounded_memory
       tf.members reached 30000 entries (30000 left at the end)
  FAIL orcid_extract_keeps_no_tar_member_list_over_a_many_member_archive
       tf.members kept 31004 TarInfo objects
  subset-v2 unit tests: 25 passed, 2 failed
  ```
- The unit tests take about 9 s and the end-to-end test about 22 s. Neither uses the network.
- sbt was not run. The Stop hook's RELEVANT pattern covers only datasets/samples, datasets/schemas and dataset-manifest.*, and none were changed.

VALIDATION RESULTS: as above. `validate-return` passes on the templates. The real return set in the cache was not re-validated; it is about to be regenerated.

VERIFIED SOURCES AND LICENSES: no source facts changed and no web pages were fetched. The pins stay as they are in the manifest. The figshare size and MD5 match the cached archive on disk (57,290,954,546 bytes; `.sha256` present).

UNVERIFIED ITEMS:
- The number of members in the ORCID 2026 summaries archive, and so how long the full pass takes. The runbook says "hours", based on the 2026-11-23 attempts.
- Whether DONTNEED reduces the Windows host's memory use for the WSL VM.
- The Windows sleep setting names, and whether WSL stops an idle VM once its last window closes (both marked in the README).
- The settings of Crossref run 1 (never logged; the return file states this).

ASSUMPTIONS:
- The human re-runs every step at one new commit, from a clean checkout, after this change is committed. The fixed code only helps once it is committed.
- Today's synthetic peak of about 172 MiB holds for real ORCID records, which are larger. Each wanted record is read whole, up to `--max-record-bytes` of 16 MiB.

RISKS:
- The ORCID pass must still read up to 57 GB. A sleep, shutdown or VM restart means starting again from the beginning; it does not resume partway.
- The 2048 MiB memory stop fails closed: the run fails cleanly instead of crashing the VM.
- Three guard over-blocks on my read-only or scratch commands: a sed `$p`, the `1024 * 1024` glob heuristic, and a sed `$/`. I did not retry them as variants. I used the Edit tool and scratch Python scripts instead.

MANUAL ACTION REQUIRED (human):
1. Review and commit this change. The tree must be clean for the re-run.
2. Optional but recommended: `mv "$W/return/subset-v2" "$W/old-return-ae04d88"`
3. Run the sequence in datasets/README.md, "Re-running the return set at a new commit". Run the ORCID extract in tmux with the laptop plugged in and kept awake, logging through `tee "$W/work/orcid-extract.log"`.
4. Then continue with steps 5 to 8 of the runbook.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: dataset validation tests and manifest review, then human ratification; after that, the human regenerates the return set at the fixed commit.

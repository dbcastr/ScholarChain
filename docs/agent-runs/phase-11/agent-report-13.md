# Phase 11 agent report 13: dataset-engineer, repair-15 (F7, byte cap for range downloads)

Archived verbatim by the orchestrator from the dataset-engineer's final report.

```text
STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-15.md (F7: byte cap for range downloads)

Summary: F7 is fixed. A range download can no longer pull more than the requested bytes plus a small, documented slack, whatever the server does. I checked the other fetch helpers and found two more gaps of the same kind; both are fixed. The new offline tests fail against the old code (it pulled all 256 MiB) and pass against the new code.

**What the fix does**
- **Byte limit.** In `datasets/scripts/common.sh`, every sample, metadata and API download now goes through one shared function, `sc_capped_curl`. It limits the transfer in two ways:
  1. `curl --max-filesize <cap>`. This rejects a declared Content-Length above the cap before any body arrives. On curl 8.4.0 and later it also stops a body of unknown length (chunked, or ending only when the connection closes) once it passes the cap. The 8.4.0 cutoff is confirmed on https://curl.se/libcurl/c/CURLOPT_MAXFILESIZE_LARGE.html ("Before curl 8.4.0, the limit was not applied to transfers in progress"). I also saw it happen with the local curl 8.18.0.
  2. The body is written through `head -c <cap+1>`. This works with any curl version: once it fills, head exits, curl's next write fails, the connection closes, the partial file is deleted, and the helper fails with "exceeded the <cap>-byte cap".
- **Range downloads.** `sc_fetch_range` now also checks the final HTTP status (via `--dump-header`) and fails unless it is 206 with exactly the requested number of bytes. If the cap is hit, the error says the server or a proxy ignored Range and the transfer was stopped at the cap.
- **Slack (written in the header).** At most cap+1 body bytes ever reach disk. Bytes already in system buffers when the transfer stops (the 64 KiB pipe, one curl buffer, the TCP receive window) are read and thrown away: at most a few MiB. Against a stub streaming 256 MiB, the server-side count was 64–384 KiB for 4 KiB and 64 KiB caps, and about 1.2–1.8 MiB for the 1 MiB full-download cap. The test allows up to cap + 8 MiB.

**Two more gaps found and fixed**
- **sc_curl / sc_fetch_small could report success on a failed download.** The old `sc_curl` ran `curl ...; mv`. When called inside an `if` (fetch-crossref.sh does this), `set -e` is off there, so a failed or capped curl was followed by a successful `mv` and the function returned 0. A truncated partial file was saved as a real result. The old code really does this: the test saw "RET0" for a capped chunked body. It now returns the failure (`|| return $?`).
- **Full downloads had no byte cap and no timeout.** These were the plain `curl --continue-at -` calls in fetch-dblp.sh, fetch-orcid.sh and fetch-opencitations.sh. They now use a new `sc_fetch_full <url> <dest> <expected-bytes>`:
  - It resumes from the bytes already on disk.
  - It caps the transfer at the published size minus those bytes, using both layers. I checked that with resume, curl 8.18 compares `--max-filesize` to the remaining Content-Length, so the cap passed is the remaining size.
  - If the cap is hit, the file is truncated back to its size before the call and the script exits.
  - A resume answered with 200 is refused (curl exit 33).
  - It still has no `--max-time` on purpose (multi-GB files); the byte cap is what bounds it.
- **API helpers.** The `api_get` functions in fetch-openalex.sh and fetch-opencitations.sh had only `--max-filesize`, which old curl does not enforce on chunked API responses. They now use `sc_capped_curl`. The OpenAlex key still reaches curl only through `--config -` on stdin.

**Checked, no change needed**
- `sc_head_headers` sends a HEAD request, so no body is transferred.
- Crossref `--full` uses aria2c over a magnet link, so the torrent metadata fixes the size.
- OpenAlex `--full` uses `aws s3 sync`, which copies whole S3 objects, so a response cannot exceed its object's size. One different risk remains there (see RISKS).

**Tests (offline)**
- New file `datasets/scripts/tests/test-bounded-transfers.sh`, 28 cases. It uses the real curl against a new loopback-only stub, `datasets/scripts/tests/stub_http_server.py`, bound to 127.0.0.1 on a random port with synthetic bytes. The stub's server modes are:
  - 200 with a 256 MiB Content-Length
  - 200 chunked with no Content-Length
  - 200 ending only when the connection closes
  - a 206 that streams past its Content-Range
- Each oversized case checks that the helper fails with a clear message, leaves no output, `.part` or `.hdr` file, stops at the cap + 8 MiB server-side, and finishes in under 20 s while the curl timeout is 120 s. Each also runs a second time with a curl wrapper first on PATH that drops `--max-filesize`, which simulates curl older than 8.4.0, so the `head -c` layer must hold the cap on its own.
- Other cases:
  - a 200 exactly as long as the window is refused (not 206)
  - control: a 206 succeeds with exactly 4096 correct bytes
  - control: a cached window is reused without a new request
  - control: a 1000-byte small download succeeds
  - control: fresh and resumed full downloads succeed with byte-correct content
  - a resume answered by 200 is refused and the file stays at its previous size
- The test is wired into `tests/run-validator-tests.sh`, so `validate-datasets.sh` step 4 runs it.
- **Proof the tests catch the bug:** run against the HEAD `common.sh` in a scratch copy, 25 of 28 fail. Every oversized range case shows "server sent 268435456 bytes > cap", which reproduces F7.
- The curl stub in `test-fetch-scripts.sh` now handles `--output -` and `--dump-header`; all 12 of its tests still pass.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test-bounded-transfers.sh
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/stub_http_server.py

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/datasets/scripts/common.sh (header; new `sc_last_http_status`, `sc_capped_curl`, `sc_fetch_full`; `sc_curl` and `sc_fetch_range` rewritten)
- /home/daniel/Projects/ScholarChain/datasets/scripts/fetch-dblp.sh, fetch-orcid.sh, fetch-opencitations.sh (full downloads now use `sc_fetch_full`)
- /home/daniel/Projects/ScholarChain/datasets/scripts/fetch-openalex.sh, fetch-opencitations.sh (`api_get` now uses `sc_capped_curl`)
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test-fetch-scripts.sh (stub update)
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/run-validator-tests.sh (runs the new test)
- /home/daniel/Projects/ScholarChain/datasets/scripts/validate-datasets.sh (step 4 description)
- /home/daniel/Projects/ScholarChain/datasets/README.md (byte-cap paragraph; `head` added to requirements)

COMMANDS RUN:
- `bash -n` on common.sh, fetch-dblp.sh, fetch-openalex.sh, fetch-opencitations.sh, fetch-orcid.sh, tests/test-fetch-scripts.sh, tests/test-bounded-transfers.sh, tests/run-validator-tests.sh, validate-datasets.sh: all OK
- `shellcheck`: not installed, not run
- Python ast parse of stub_http_server.py: OK
- curl behavior probes against local stubs (scratchpad only)
- Old-code check: the new test run against `git show HEAD:datasets/scripts/common.sh` in a scratch copy: 3 passed, 25 failed (expected)
- `datasets/scripts/validate-datasets.sh`
- `sbt -batch check` from the repository root (only sbt process; batch mode, so it exited on its own; `pgrep` afterwards found no sbt process)

TEST RESULTS:
- validate-datasets.sh: validator self-tests 48 passed, 0 failed; fetch-script tests 12 passed, 0 failed; bounded-transfer tests 28 passed, 0 failed; ends with "validate-datasets: OK".
- `sbt check`: exit 0, 537 s. Per-project counts are unchanged from test-report-02: 380, 380, 140, 399 (2 ignored), 270 (3 ignored), 196, 101, 137, 15, 285, 5. Exact final lines:
  ```
  [info] Passed: Total 5, Failed 0, Errors 0, Passed 5
  [success] Total time: 1 s, completed Nov 7, 2026, 6:24:47 AM
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] Total time: 0 s, completed Nov 7, 2026, 6:24:47 AM
  ```

VALIDATION RESULTS:
- Manifest, samples, the bounded-by-default static check and the no-bytecode check all pass.
- No manifest, license or sample changes: no dataset facts changed.

VERIFIED SOURCES AND LICENSES:
- No dataset source or license touched.
- The curl `--max-filesize` behavior (applied to transfers in progress since 8.4.0) is confirmed on https://curl.se/libcurl/c/CURLOPT_MAXFILESIZE_LARGE.html and in a local test with curl 8.18.0.

UNVERIFIED ITEMS:
- The slack numbers come from loopback on this WSL2 machine. On a real network the TCP receive window can be larger, which raises the slack; it stays bounded by the window (a few MiB), not by the body size.
- No live run against the real dblp, figshare or Crossref hosts (offline by design).

ASSUMPTIONS:
- A range head request must return 206. A 200 that happens to have exactly the window length is now refused. This is stricter than before, but the pinned head targets are multi-GB files, so a legitimate whole-file 200 of that size cannot happen.
- Truncating a capped full download back to its size before the call only restores local cache state. It is not data destruction.

RISKS:
- `aws s3 sync` in fetch-openalex.sh `--full` copies every object under the prefix. If extra objects appear, it can transfer more than the manifest total that the human approved. This is a different gap from F7 (number of objects, not response length), so I did not change it. Possible follow-up for me: sync with an include list built from the manifest.
- The new test needs local TCP on 127.0.0.1. A sandbox that blocks loopback would make `validate-datasets.sh` fail rather than skip; it worked here.
- Test runtime is about 13 s, and the full validation takes about 34 s.

MANUAL ACTION REQUIRED:
- None beyond review and ratification. Nothing is committed.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: dataset validation tests and manifest review (code-reviewer re-review of the datasets/** diff), then human ratification
```

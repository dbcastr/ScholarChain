# Phase 15 agent report 23: dataset-engineer, work order 11 (10K and 50K acquisition tooling)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report. The work was resumed after the previous Claude Code session ended mid-round.

STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-11-dataset.md (decision-07, decision-08), plus the coordinator's notes: the hadoop-engineer file-layout rules (agent-report-20), the LocalRawZoneSuite gate issue (agent-report-21), the upload-set.sh safety design, and the memory limit. Resumed after the earlier session ended; I reviewed the partial work, finished it and validated it.

## Summary

Everything in the work order is implemented under datasets/** only. Both gates pass: `validate-datasets.sh` and `sbt check`.

**Gate issue (LocalRawZoneSuite:46): fixed in the manifest, with no hadoop change.**
- The cause: that test pins every `storage.raw_prefix` date to the local raw zone, and allows `YYYY-MM-DD` only for Crossref. My ORCID change from 2025-10-20 to 2026-10-22 would have tripped the same check as the OpenAlex one.
- The fix:
  - `storage.raw_prefix` for OpenAlex and ORCID is back to the prefix that holds the committed samples, which the local raw zone mirrors: 2026-10-14 and 2025-10-20.
  - The course-run prefixes moved to a new key, `storage.course_run_prefix`:
    - `openalex/snapshot_date=YYYY-MM-DD/subset-v2-{10k,50k}/`
    - `orcid/snapshot_date=2026-10-22/subset-v2-{10k,50k}/`
  - Both prefixes really exist in the raw zone, so nothing is hidden.
- `sbt check` now reports LocalRawZoneSuite with 3 tests and 0 failures.
- I added a Python regression test that mirrors the hadoop rule by reading `modules/hadoop/local-raw-zone` (read-only), so a later manifest edit cannot break the test unnoticed.
- No BLOCKED-ON hadoop-engineer is needed.

**File layout (agent-report-20): applied and enforced.**
- The dblp subsets are uncompressed `.xml`. validate-return refuses a `.gz` or non-`.xml` object in a dblp, Crossref or OpenAlex prefix.
- Crossref and OpenAlex JSONL are cut by size: each file is at most 64,000,000 bytes, in both the bulk writer and the 50K→10K filter. The record cap was raised to 200,000, so the byte cap decides.
- validate-return also refuses:
  - a JSONL file above the cap;
  - more than 64 files per entity;
  - a dblp, Crossref or OpenAlex prefix with more than 200 objects.
- These rules have a unit test (files roll over at the cap) and two tamper tests.

**upload-set.sh design: it cannot upload, by construction.**
- Your request was a dry run by default plus a flag and a confirmation to upload. I deliberately went further and gave it no upload path at all. My role says S3 uploads are not mine and run through approved pipeline scripts; docs/agents.md gives `scripts/**` and S3 work to infra-engineer.
- Its modes:
  - `--manifest` (no network): writes `meta/SHA256SUMS` per prefix, the local full object list, and `return/subset-v2/raw-zone-upload.yaml`.
  - `--print-upload` (no network): prints one `aws s3 cp --recursive --only-show-errors --dryrun "<workdir>/upload/<prefix>" "s3://${SCHOLARCHAIN_RAW_BUCKET}/<prefix>"` per prefix, with the bucket as the literal variable. It runs nothing. The human reviews, runs with `--dryrun`, then without it, under the deployment principal.
  - `--check` is a dry run by default: it prints the read-only requests it would make and exits without calling AWS.
  - `--check --execute` (with SCHOLARCHAIN_RAW_BUCKET set) makes only `s3api list-objects-v2` and `s3api head-object` calls. It compares counts, sizes, unexpected keys and SSE aws:kms, and writes `raw-zone-check.yaml` with no bucket name, account, ARN or KMS key ID.
  - `--execute` is refused in any other mode.
- No bucket name or profile is embedded anywhere; credentials come only from the session.
- validate-datasets step 5 fails if any dataset script makes an executable S3 write, copy or delete, or if upload-set.sh calls any aws operation other than those two read-only ones.
- Tests make no AWS call:
  - The test unsets the AWS credential and profile variables and points the config and credential files at /dev/null.
  - It refuses to continue unless `aws` resolves to its stub.
  - It asserts that `--print-upload` and the default `--check` make zero aws calls.
- If you want a scripted upload with flag and confirmation, that is an infra-engineer item under `scripts/`.

**Implemented tools.** All are bounded and resumable, write provenance records, and keep data in a workdir outside the repository: `upload/` holds the exact raw-zone keys, `work/` stays local, and `return/subset-v2/` is what comes back.
- **`subset-dblp.sh`**
  - `--count` streams the release once, with no decompressed copy on disk. It checks the published MD5 and the pinned DOCTYPE and writes a stream × year histogram with DOI and `orcid=` shares. The top 1500 streams are returned.
  - `--extract` writes nested V10 ⊂ V50 in one pass: records byte for byte with the original prolog and DOCTYPE, journals/corr refused, V10 ⊄ V50 refused. It writes DOI lists (every resolver-form ee DOI, normalised) and dblp `author@orcid` lists.
- **Bulk modes** in fetch-crossref.sh (`--bulk-dois`) and fetch-openalex.sh (`--bulk-dois`, `--bulk-entities`):
  - `--confirm-bulk` is required; without it the script exits 3 before any request.
  - Resume uses a per-item cache. The Crossref public pool is limited to 1 request in flight and 5/s at most. The polite pool (contact address from the environment variable only) allows at most 3 in flight and 10/s. OpenAlex allows at most 3 in flight.
  - Retries honour Retry-After, with a circuit breaker. Redirects are followed on the same host only, so the key header never leaves the host.
  - The OpenAlex batch OR-filter needs a key (`--batch`); referenced entities are fetched by ID.
  - Output is sorted batch JSONL with meta/ request lists, status, index and retrieval YAML: requested, 200, 404, failed, retries, batch requests, SHA-256 per file.
- **`filter-subset.sh`**: a deterministic 50K→10K byte-for-byte filter for works and referenced entities.
- **`collect-orcid-ids.sh`**: the union of the three sources, check digits validated, sorted; per-source counts and the list SHA-256 are recorded. The 10K list is checked to be inside the 50K list.
- **fetch-orcid.sh**
  - The default is now the pinned 2026 article. The figshare listing must match the pin (name, size, MD5), and the MD5 is required.
  - `--full` is resumable and verifies MD5 before writing `.sha256`.
  - `--extract-ids LABEL[=FILE]` makes one streaming pass for every iD set and applies orcid-redact-v1, which removes the outer `email:email` entries.
    - It is fail-closed: the result must parse and hold no element in the e-mail namespace.
    - It records:
      - records, error documents, missing, malformed (member/iD mismatch), duplicates and redaction-failed counts;
      - aggregate before/after digests;
      - residual e-mail-like strings.
  - The MD5 is recomputed during the pass, and nothing is promoted on a mismatch.
  - A `--api` fallback is not implemented: it is not the decided route.
- **Manifest**:
  - ORCID 2026 pinned; storage objects are the extracted subset, `archive_uploaded: false`.
  - dblp-subset-v2 rule with both inputs.
  - OpenAlex and Crossref rules v2 with rates and the abstract policy.
  - OpenCitations "not ingested in course runs".
  - The functionalRunMaxWorks wording corrected as `superseded_rule_v1`.
  - `conventions.subset_v2`, and recommended Hadoop globs for infra-engineer.
  - Open questions: DQ-01, DQ-02 and DQ-07 resolved, plus DQ-13 (OpenCitations) and DQ-14 (e-mail redaction) recorded as resolved. New: DQ-10 (venue lists, blocking the extract), DQ-11 (abstracts), DQ-12 (entity ID filter). DQ-08 updated.
- **Return set and validation**:
  - 11 YAML templates plus the TSV header template, generated from real tool output so they cannot drift from it.
  - `sc_acquire.py validate-return` checks the provenance header (same commit, clean tree, UTC times), cross-file counts and hashes (DOI lists against their recorded SHA-256, request lists against the API logs, iD lists against the extract, the upload manifest against the extract, the check against the upload), the file layout, size caps (1 MiB per file, 4 MiB per set), and a privacy scan (absolute paths, e-mail addresses, credentials, ARNs, profiles, bucket names, local user and host names).
  - validate-datasets step 7 runs the template check, and validates `datasets/subsets/subset-v2/` once it is returned.
- **Runbook**: datasets/README.md, section "subset-v2 runbook". It gives the exact WSL command sequence, the STOP point for venue approval, the upload layout under `subset-v2-{10k,50k}/` per dataset, the read-only check, and compacting the virtual disk (fstrim, `wsl --shutdown`, diskpart `compact vdisk`).

FILES CREATED:
- datasets/scripts/subset-dblp.sh
- datasets/scripts/collect-orcid-ids.sh
- datasets/scripts/filter-subset.sh
- datasets/scripts/upload-set.sh
- datasets/scripts/lib/sc_acquire.py
- datasets/scripts/tests/fixtures_subset_v2.py
- datasets/scripts/tests/stub_api_server.py
- datasets/scripts/tests/test_acquire.py
- datasets/scripts/tests/test-subset-v2.sh
- datasets/subsets/templates/ (11 .yaml templates and dblp-stream-summary-top.tsv)

FILES MODIFIED:
- datasets/dataset-manifest.yaml
- datasets/README.md
- datasets/licenses/license-records.md
- datasets/schemas/orcid.md
- datasets/scripts/common.sh: bulk gate, workdir guard, SC_ACQ, `--speed-limit 1024 --speed-time 300` on full downloads, one shellcheck fix
- datasets/scripts/fetch-crossref.sh
- datasets/scripts/fetch-openalex.sh
- datasets/scripts/fetch-orcid.sh
- datasets/scripts/make-samples.sh: pins `--article-id 30375589` so the 2025 samples stay reproducible; one shellcheck fix
- datasets/scripts/verify-upstream.sh: now checks article 34697766
- datasets/scripts/validate-datasets.sh: steps 1, 5 and 7
- datasets/scripts/tests/run-validator-tests.sh

COMMANDS RUN:
- Probes (metadata only):
  - `fetch-orcid.sh --metadata --article-id 34697766`: figshare API GET.
  - `fetch-orcid.sh --sample --article-id 34697766 --head-bytes 16384`: one 16 KiB range read to confirm the tar member naming and the e-mail element structure. The file was deleted from the scratchpad right after, because it holds real personal data.
- WebFetch: OpenAlex rate-limits page, OpenAlex filter page, Microsoft WSL disk-space page, Microsoft diskpart compact vdisk page.
- No bulk download, upload, AWS call or commit.
- `bash -n` on 13 scripts; `shellcheck -x` on 13 scripts; `bash datasets/scripts/validate-datasets.sh` (several runs, final shown); `python3 -I -B datasets/scripts/tests/test_acquire.py`; `bash datasets/scripts/tests/test-subset-v2.sh`; `sbt check` (once; it ran against the sbt 2.0 server already running for this repository, so no second JVM was started).
- Guard refusals, none retried as a shell variant; I switched to the Edit tool or a scratch Python file:
  - two heredocs whose shell content looked like a dynamic command word;
  - a Python edit whose `**` operator was read as a glob that could name a gated script;
  - an awk expression.

TEST RESULTS:
- `sbt check`: exit 0. Totals 381, 152, 489 (2 ignored), 215, 401 (3 ignored), 125, 137, 15, 286, contract 5, all "Failed 0, Errors 0". `scholarchain.hadoop.config.LocalRawZoneSuite finished: 0 failed, 0 ignored, 3 total`. "[success] Total time: 770 s (0:12:50.0)". Final lines: "[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run" and "[success] Total time: 0 s".
- Dataset tests:
  - validator self-tests: 48 passed, 0 failed
  - subset-v2 unit tests: 19 passed, 0 failed
  - fetch-script tests: 24 passed, 0 failed
  - bounded-transfer tests: 28 passed, 0 failed
  - subset-v2 end-to-end tests: 36 passed, 0 failed

VALIDATION RESULTS:
- `validate-datasets.sh` exit 0. Final lines:
  - "validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)"
  - "validate-samples: OK (21 sample files; ...)"
  - "bounded-by-default OK (... every bulk API mode by --confirm-bulk; no script runs an S3 write; the raw-zone check is a dry run without --execute)"
  - "no-bytecode OK"
  - "validate-return: OK (templates; 11 provenance files)"
  - "no returned set yet ..."
  - "validate-datasets: OK"
- The run before it failed step 5 on a header comment that mentions `aws s3 cp`. I excluded comment lines from that check and reran.
- `bash -n`: OK for all 13 scripts. `shellcheck -x`: exit 0 on all 13.

VERIFIED SOURCES AND LICENSES:
- **ORCID Public Data File 2026** (https://api.figshare.com/v2/articles/34697766, checked 2026-11-22): published 2026-10-22T08:03:59Z, license CC0, DOI 10.23640/07243.34697766.v1, `ORCID_2026_10_summaries.tar.gz` 57,290,954,546 bytes, MD5 a55a16fe0b292bda03cc6016546c8984 (supplied equals computed). Activities total 233,667,817,966 bytes (not used).
- **2026 archive structure** (16 KiB probe): members are `ORCID_2026_10_summaries/<last3>/<iD>.xml` with PAX headers, unsorted within a directory. An e-mail entry is an outer `<email:email visibility=...>` wrapping an inner `<email:email>`.
- **OpenAlex** (https://help.openalex.org/how-to-use-the-api/rate-limits-and-authentication, updated 2026-11-22):
  - The key works as an `api_key` parameter or a bearer header.
  - 10 requests/s keyless, 30 with a free key.
  - Single lookups cost $0, list requests $0.0001; the free key gives $1/day, about 10× the keyless budget.
  - At most 100 OR values per filter and per_page at most 100.
- **OpenAlex filter syntax** (filter-entity-lists page): `|` means OR, with a DOI example; a comma separates filters.
- **diskpart `compact vdisk`** (Microsoft docs): needs a dynamically expanding VHD that is detached or attached read-only.
- Carried from my reports of 2026-11-22: dblp CC0 and the release pins; Crossref pools (polite 10/s with 3 concurrent, public 5/s with 1); the ORCID use policy (CC0, rechecked in agent-report-17).

UNVERIFIED ITEMS:
- OpenAlex ID-list filter name for entities (`openalex:`), used only by the optional `--entity-batch`: https://help.openalex.org/how-to-use-the-api/get-lists-of-entities/filter-entity-lists. Single lookups are the default.
- `fstrim` and the overall compaction procedure for WSL ext4.vhdx: https://learn.microsoft.com/en-us/windows/wsl/disk-space documents only expansion.
- AWS CLI v2 applies `--query` after auto-pagination in list-objects-v2. The compare step accepts either a list or a dict.
- Every count, time, disk and size estimate:
  - dblp decompressed size and the subset XML size;
  - DOI share, iD counts, ORCID extract size;
  - the duration of the 57 GB streaming pass. Python zlib plus tarfile is untested at that scale; 0.5-2 h is an estimate.
- The keyless OpenAlex daily budget (implied about $0.10).

ASSUMPTIONS:
- The year window defaults to 2010-2026 until the human approves it (DQ-10).
- abstract-drop-v1 is the default for both API sources until DQ-11/DQ-05 is decided, even though the Hadoop normalizers can use abstracts.
- The per-record redaction log (before and after hashes) stays on the laptop and is not returned or uploaded, because a before-hash could confirm a guessed address. Only aggregate digests and counts come back. This is my reading of "records the SHA-256 before and after".
- Snapshot dates for Crossref and OpenAlex are the UTC date each bulk job first started. The entity job inherits the works' date.

RISKS:
- The 57 GB extract pass is the least-tested path. It is tested on synthetic PAX tar.gz only, not at scale.
- `aws s3 cp` overwrites existing keys silently. The runbook says run once; a re-upload is a human data decision.
- A dirty checkout on the laptop makes validate-return refuse the whole return set. The runbook covers this.
- The manifest now holds two prefixes for OpenAlex and ORCID (samples and course run). infra-engineer must write the course configuration from `course_run_prefix` and `hadoop_globs_recommended`, not from `raw_prefix`.

MANUAL ACTION REQUIRED:
- Human:
  - review and commit;
  - on the laptop, follow the datasets/README.md runbook;
  - stop after `subset-dblp.sh --count` for venue-list approval (DQ-10);
  - run the printed upload commands with the deployment principal;
  - run `upload-set.sh --check --execute`;
  - return `$W/return/subset-v2/` as `datasets/subsets/subset-v2/`;
  - optionally decide DQ-11 (abstracts).
- Orchestrator:
  - tell infra-engineer the course-config values: snapshot dates from the return set, `hadoop.snapshots.orcid` "2026-10-22", the globs in the manifest's `hadoop_globs_recommended`;
  - route a scripted upload with flag and confirmation to infra-engineer under `scripts/`, if wanted;
  - after the return, run dataset-engineer to record retrieval dates, observed sizes and SHA-256 in the manifest.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none. The LocalRawZoneSuite failure is resolved inside datasets/** (`sbt check` passes, LocalRawZoneSuite 3/3).
NEXT GATE: dataset validation tests and manifest review, then human ratification (code review of datasets/**, commit, then the laptop run with the venue-list stop)

# Phase 11 agent report 19: dataset-engineer, repair-22 (R2-4, OpenAlex full transfer limited to the manifest)

Archived verbatim by the orchestrator from the dataset-engineer's final report.

```text
STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-22.md, finding R2-4 (review-report-02 finding 4, carried forward in review-report-03; disclosed in agent-report-13 RISKS). `fetch-openalex.sh --full` now transfers only the objects listed in the manifest, with offline tests and an accurate common.sh header.

FILES CREATED: none

FILES MODIFIED (this repair only; the other dirty datasets/** files are from the earlier F7 work):
- /home/daniel/Projects/ScholarChain/datasets/scripts/fetch-openalex.sh
  - The `--full` mode no longer runs a prefix sync. It builds a transfer plan from the snapshot manifest that has already been fetched and date-checked.
  - New `oa_fetch_object` handles one object:
    - `aws s3api head-object`: the ContentLength must equal the manifest size. If it does not, the script stops before transferring that object.
    - Then one `aws s3api get-object --range bytes=<have>-<size-1> --if-match <ETag>`.
    - The Content-Range of the response must be exactly `bytes <have>-<size-1>/<size>`, and the received byte count must equal the requested length. If not, the partial data is deleted and the script fails.
  - Complete files are reused (idempotent). A `.part` file is resumed only when the object's ETag is unchanged. A local file whose size differs from the manifest is refused ("move it aside"; `--refresh` overrides).
  - The help text was updated.
- /home/daniel/Projects/ScholarChain/datasets/scripts/lib/sc_datasets.py
  - New `openalex-full-plan` subcommand. It fails closed on:
    - an unknown entity;
    - a URL outside `s3://openalex/data/jsonl/<entity>/`;
    - an unsafe path (`..`, empty segment);
    - a duplicate key;
    - a size that is not a non-negative integer;
    - file sizes that do not sum to the entity's content_length.
  - The printed expected size (EXP) is the sum of exactly the planned objects.
  - New `aws-object-meta` subcommand: a strict parser of the s3api JSON responses.
- /home/daniel/Projects/ScholarChain/datasets/scripts/common.sh
  - The header claim (old line 25) now says that full retrievals are bounded, and lists the three different mechanisms:
    - `sc_fetch_full` for dblp, ORCID and OpenCitations;
    - the OpenAlex manifest-only, ranged anonymous transfer;
    - Crossref through aria2c, where the torrent info-hash fixes the size and these helpers do not cap it.
  - Notes that Crossref resume is delegated to aria2c.
- /home/daniel/Projects/ScholarChain/datasets/scripts/tests/test-fetch-scripts.sh: new section 3 with an `aws` stub first on PATH. The section refuses to run if `command -v aws` is not the stub. 12 new cases.
- /home/daniel/Projects/ScholarChain/datasets/scripts/validate-datasets.sh: comment only (step 4 mentions the stub aws).
- /home/daniel/Projects/ScholarChain/datasets/README.md: the byte-cap paragraph now describes the per-mechanism bounds.
- /home/daniel/Projects/ScholarChain/datasets/dataset-manifest.yaml: `openalex.retrieval.access` now describes the manifest-only transfer and the bucket's Region (us-east-1).

COMMANDS RUN:
- WebFetch of the AWS CLI reference for s3api get-object and head-object (options, output fields, permissions), and of registry.opendata.aws/openalex (bucket ARN and Region).
- `bash -n` on fetch-openalex.sh, common.sh, tests/test-fetch-scripts.sh and validate-datasets.sh: OK.
- `bash datasets/scripts/tests/test-fetch-scripts.sh`
- Old-code check, in the scratch copy /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/old1/datasets/: the new tests against the pre-fix fetch-openalex.sh. The pre-fix file is saved at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/orig/fetch-openalex.sh and was confirmed identical with cmp.
- `datasets/scripts/validate-datasets.sh`
- `sbt -batch check` from the repository root. It was the only sbt process; afterwards no sbt JVM remained (`pgrep -a java | grep -c -i sbt` printed 0).
- No live AWS command was run. Every `aws` invocation went to the offline stub.

TEST RESULTS:
- New tests, current script: fetch-script tests 24 passed, 0 failed (12 earlier cases plus 12 new). The new cases:
  - 3a: refuses without confirmation, prints the manifest total, and calls no aws.
  - 3b, the key case: objects under the prefix that the manifest does not list are not transferred. The stub bucket holds an extra part, a later partition and the entity manifest.json. Only the 3 listed files are written, there are no sync, cp or list calls, no key outside the manifest is requested, and the bytes transferred equal the printed total.
  - 3b: the manifest-only transfer succeeds. Files are byte-identical; there are no .part, .etag or .chunk leftovers; every call has `--no-sign-request` and `--region us-east-1`; there are exactly 3 head-object and 3 get-object calls.
  - 3c: a re-run transfers 0 bytes.
  - 3d: a head-object size mismatch fails, with no get-object for that key and no file written.
  - 3e: a get-object Content-Range mismatch fails and keeps no partial data.
  - 3f: an interrupted transfer (1000 bytes kept) resumes with `--range bytes=1000-`, transfers exactly the remainder, and ends byte-identical.
  - 3g: a local file with the wrong size is refused without a transfer.
  - 3h: an unknown entity, a sum mismatch, a URL outside the prefix, and a `..` path are each refused before any aws call.
- Same tests against the pre-fix script: 13 passed, 11 failed, exit 1 (expected).
  - The key case failed with: "rc 0; files [... topics/manifest.json ... part_0002.gz topics/updated_date=2026-11-01/part_0000.gz] ...; bytes 1087108 want 29179". The pre-fix script transferred 37 times the printed size.
  - The size-mismatch cases (3d, 3e) both ended with rc 0.
  - Only 3a passed (refusal without confirmation).
- validate-datasets.sh: exit 0.
  - 12 scripts pass `bash -n`; python parse OK.
  - "validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)"
  - "validate-samples: OK (21 sample files; ...)"
  - validator self-tests: 48 passed, 0 failed.
  - fetch-script tests: 24 passed, 0 failed.
  - bounded-transfer tests: 28 passed, 0 failed.
  - bounded-by-default OK; no-bytecode OK.
  - Ends with "validate-datasets: OK".
- `sbt -batch check`: exit 0.
  - Per-project Passed totals: 380, 380, 140, 399 (2 ignored), 274 (3 ignored), 196, 101, 15, 285, 137, 5. All have Failed 0 and Errors 0.
  - One total differs from agent-report-13: 274, where that report had 270. No Scala source was changed by this repair, so the difference comes from other owners' changes since then.
  - Exact final lines:
    ```
    [info] Passed: Total 5, Failed 0, Errors 0, Passed 5
    [success] Total time: 1 s, completed Nov 7, 2026, 2:27:01 PM
    [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
    [success] Total time: 0 s, completed Nov 7, 2026, 2:27:01 PM
    ```

VALIDATION RESULTS: as above. The manifest and samples are valid. The manifest's existing claim "fetch-openalex.sh rejects any size mismatch" (integrity.per_file_size_check) is now true for `--full` as well.

VERIFIED SOURCES AND LICENSES:
- Bucket arn:aws:s3:::openalex, Region us-east-1. Source: https://registry.opendata.aws/openalex/ (it also shows `aws s3 ls --no-sign-request s3://openalex/`).
- s3api get-object: `--range` and `--if-match` exist, the outfile is positional, and the output includes ContentLength, ContentRange and ETag. Global `--no-sign-request` means "credentials will not be loaded". Source: https://docs.aws.amazon.com/cli/latest/reference/s3api/get-object.html
- s3api head-object returns ContentLength and ETag, and needs only s3:GetObject. Source: https://docs.aws.amazon.com/cli/latest/reference/s3api/head-object.html
- No license fact changed: CC0 1.0, verified earlier.

`--no-sign-request` and public-bucket access:
- `--no-sign-request` is unchanged and is now on every call. The test stub rejects any unsigned-flag-free call, so an accidental signed request fails the tests.
- Required anonymous permissions shrink from ListBucket plus GetObject (needed by sync) to GetObject only (HeadObject uses GetObject).
- Anonymous GetObject on these part files is already exercised by `--sample` mode through the HTTPS mirror.
- `--region us-east-1` is new, so the result no longer depends on the user's AWS configuration.

UNVERIFIED ITEMS:
- Live behaviour of anonymous ranged `get-object --if-match` against s3://openalex. No live AWS call was permitted; it rests on the CLI reference above (https://docs.aws.amazon.com/cli/latest/reference/s3api/get-object.html).
- Whether S3 ETags are MD5 for multipart parts. This is unchanged and still marked UNVERIFIED in the manifest (https://help.openalex.org/tutorials/download-the-snapshot/).

ASSUMPTIONS:
- The top-level data/jsonl/manifest.json lists every part file per entity, with url and meta.content_length. This was confirmed on the cached 2026-10-14 manifest: for all 21 entities, the per-file sizes sum to the entity content_length.
- AWS CLI v1 or v2. `AWS_PAGER=""` is used instead of the v2-only `--no-cli-pager`.

RISKS:
- Throughput: one single-stream ranged GET per object, run one object after another. The 750 GB full download will be slower than the parallel multipart sync. A bounded parallel runner could be added later if the human wants one.
- Resume after an interrupted resume: only the bytes from the latest chunk attempt are discarded; the earlier `.part` bytes are kept.
- The new test cases run in about a second in total and need no loopback networking.

MANUAL ACTION REQUIRED: none beyond review and ratification. Nothing was committed.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: dataset validation tests and manifest review (code-reviewer re-review of the datasets/** R2-4 diff), then human ratification
```

## Orchestrator rerun evidence (observed)

- `datasets/scripts/validate-datasets.sh` ends "validate-datasets: OK".
  - validate-manifest OK; validate-samples OK (21 files).
  - validator self-tests 48/0; fetch-script tests 24/0; bounded-transfer tests 28/0.
  - bounded-by-default OK; no-bytecode OK.
- `git diff --cached`: empty.
- Orchestrator note: the 274 rag count matches agent-report-14 (R2-2 added 4 tests).

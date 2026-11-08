# Phase 11 agent report 20: dataset-engineer, repair-24 (N10, OpenAlex byte-bound wording)

Archived verbatim by the orchestrator from the dataset-engineer's final report.

```text
STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-24.md, finding N10 (minor, wording only; the human chose "Fix wording now"). Source finding: docs/agent-runs/phase-11/review-report-05.md:126-129.

FILES CREATED: none

FILES MODIFIED (comments and docs only; no behaviour change):
- /home/daniel/Projects/ScholarChain/datasets/scripts/fetch-openalex.sh
  - Header `--full` block (lines 10-18). I rewrote it and kept it at exactly 9 lines, so `--help` (`sed -n '2,29p'`) still prints the whole header, ending on the API-key paragraph. I checked this by running `--help`.
  - The new text says:
    - the run stops before THAT object's transfer, and objects already downloaded are kept;
    - one ranged get-object --if-match asks only for the missing bytes;
    - the aws CLI has no client byte cap like curl --max-filesize, so the bound relies on S3 honouring the Range;
    - Content-Range and the byte count are checked after receipt; on a mismatch that object's partial data is deleted and the run stops.
  - The "can never exceed the printed size" claim is gone.
  - Two inline comments in the same file made the same overstatement, so I corrected them too:
    - the oa_fetch_object comment (was "Transfers at most <size>...");
    - the `full)` case comment (was "each object is capped at its size").
- /home/daniel/Projects/ScholarChain/datasets/scripts/common.sh
  - The full-retrievals intro now reads "target a published size ... not all with a client-side byte cap" (was "are bounded by a published size").
  - The OpenAlex bullet (formerly :30-34) now covers four points:
    - stops are per object, and objects already downloaded are kept;
    - there is no client-side byte cap, so the bound relies on S3 honouring the Range;
    - checks run only after receipt, and a mismatch deletes that object's partial data and stops the run;
    - "The printed size (sum of the listed sizes) bounds what is requested; it is not a client-enforced limit on bytes received." This replaces "The total is at most the printed size."
- /home/daniel/Projects/ScholarChain/datasets/README.md:34
  - The OpenAlex sentence no longer says "capped at its manifest size". It now says:
    - each object gets a ranged get-object for at most its missing bytes;
    - that is not a client-side cap: the bound relies on S3 honouring the Range, and checks run after receipt (on a mismatch, partial data deleted, run stops);
    - a head-object size mismatch stops the run before that object's transfer, and objects already downloaded are kept.
- /home/daniel/Projects/ScholarChain/datasets/dataset-manifest.yaml (openalex.retrieval.access, line 261)
  - It made the same overstatement ("one ranged get-object capped at its manifest content_length"), so I corrected it in the same way.

COMMANDS RUN:
- `bash -n datasets/scripts/fetch-openalex.sh`: OK
- `bash -n datasets/scripts/common.sh`: OK
- `datasets/scripts/fetch-openalex.sh --help | tail -3`: ends with the two API-key lines, as before.
- `datasets/scripts/validate-datasets.sh`: exit 0
- `sbt -batch check`: exit 0. The work order said sbt was not needed, but the Stop hook's RELEVANT pattern includes `datasets/dataset-manifest.*`, so the manifest edit made the marker stale.
- One command was refused by guard-dangerous: an `ls` of the marker file appended to the sbt command (marker-path policy). I did not retry it and ran sbt by itself. An earlier awk one-liner using `$0` was also refused (expansion in the command word); I used Read instead. Both refusals were caused by my own command wording. Neither is a defect.

TEST RESULTS:
- `sbt -batch check`: every suite passed:
  - Passed: Total 380 (reported twice), 140, 399 (Ignored 2), 274 (Ignored 3), 196, 101, 15, 137, 285 and 5;
  - all with Failed 0, Errors 0;
  - "[success] Total time: 546 s";
  - "markTestRun: all check steps passed; touched .../.claude/.last-test-run".

VALIDATION RESULTS (validate-datasets.sh, exact counts):
- 1/6 script syntax: bash -n OK on 12 scripts; python parse OK on lib/sc_datasets.py.
- 2/6 manifest: "validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)".
- 3/6 samples: "validate-samples: OK (21 sample files; hashes, provenance, identifiers, and privacy checks pass)".
- 4/6 self-tests:
  - validator self-tests: 48 passed, 0 failed;
  - fetch-script tests: 24 passed, 0 failed;
  - bounded-transfer tests: 28 passed, 0 failed.
  - Total: 100 PASS lines, 0 FAIL lines.
- 5/6 bounded-by-default: OK.
- 6/6 no bytecode: OK.
- Final line: "validate-datasets: OK".

VERIFIED SOURCES AND LICENSES: unchanged by this repair. No source fact, license, identifier, snapshot, checksum or size was edited.

UNVERIFIED ITEMS (carried forward, not new):
- A live anonymous ranged get-object with --if-match against s3://openalex has not been exercised (carried from agent-report-19).
- That S3 ETags are MD5 for multipart parts.

ASSUMPTIONS:
- Correcting the two inline comments in fetch-openalex.sh is in scope: they are comments in datasets/** with the same N10 overstatement, and no code changed.

RISKS:
- Line 149's runtime log message still says "(cap ${want} bytes; ...)". It is a log string, not a comment, so changing it would change output; I left it untouched under the no-behaviour-change rule. If wanted, the wording could later become "requesting ${want} bytes".
- The rewritten header lines are about 115 characters wide, within the existing maximum of about 120 in this header.

MANUAL ACTION REQUIRED: the human reviews the wording diff and commits it with the phase. Agents do not commit.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: dataset validation tests and manifest review, then human ratification
```

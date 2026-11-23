# Phase 15 review report 08: code-reviewer, re-review of repair 05

Archived by the orchestrator on 2026-11-22, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 re-review of repair 05 (docs/agent-runs/phase-15/repair-05.md), covering review 07a findings 1-2 and 07b findings 1-6. I read the repair reports agent-report-27 to -31. Scope was only the repaired lines and their tests.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: Read-only commands only.
- `git status --porcelain` and `git diff datasets/README.md`.
- cat, sed -n, grep and jq over the following files (several are untracked, so I read them in full rather than as a diff):
  - BoundedParallel.scala and LoaderScaleSuite.scala
  - ResolveCli.scala and ScaleIoSuite.scala
  - sc_acquire.py, test_acquire.py, test-subset-v2.sh, subset-dblp.sh, upload-set.sh and the fetch-*.sh call sites
  - dataset-manifest.yaml and subsets/templates/orcid-extract.yaml
  - experiments/README.md and the b-pipeline-burst notes
  - infra/terraform/README.md, variables.tf, course.tfvars, workflow.tf
  - run-bounded-pipeline.sh, scripts/README.md, test-terraform-course-inputs.sh
- I ran no sbt and no check.sh. The guard refused none of my commands.
TEST RESULTS: not run (the reviewer is read-only). The authors' results are cited, not re-observed:
- sbt check exit 0 in agent-reports 27, 28 and 30.
- test-subset-v2: 41/41.
- test_acquire: 22/22.
- test_derive: 30/30.
- Mutation runs: storage 3 failed on the old `NonFatal` catch; ER 1 failed with MalformedInputException on the old writer.
- The final full ./scripts/check.sh for C2 did NOT finish. agent-report-31: the memory reaper stopped it inside G5, after G1-G4 passed.
VALIDATION RESULTS: all 8 findings are fixed. For each fix with a behavioural test, I checked that the test would fail on the old code.
1. **07b-1 (major), fixed.** sc_acquire.py:239-276 `preflight()` runs as the first step after `check_workdir` in all 8 return-file generators (:575, :683, :1291, :1474, :1523, :1652, :1827, :1904).
   - Input paths are resolved and compared with the resolved REPO_ROOT. The tree is judged by `git status --porcelain`.
   - Runbook steps 0, STOP, 2 and 4 now put the venue lists under `$W`. Step 4 runs the preflight before the 57 GB download.
   - No normal runbook path gets around it:
     - every generator wrapper (subset-dblp.sh, fetch-crossref.sh, fetch-openalex.sh, fetch-orcid.sh, filter-subset.sh, collect-orcid-ids.sh, upload-set.sh) calls sc_acquire directly, with no long step before it;
     - the workdir is refused inside the repository;
     - `SCHOLARCHAIN_ALLOW_DIRTY_TREE` appears only in tests, the header still records the true tree_state, and validate-return still refuses it;
     - raw-zone-compare's `--plan` and `--responses` are not passed as inputs, but any untracked file in the checkout still fails the tree check.
   - The tests would fail on the old code. The stub-git dirty-tree case (test-subset-v2.sh:53-70) would have run the count pass. The README-as-venue-list case looks for "inside the repository checkout", a message that did not exist before.
2. **07b-2, fixed.** The text now matches the code in three places: `REDACT_RULE_TEXT` (sc_acquire.py:73-75, used at :1786), the template rule_text and manifest :495. The behaviour is unchanged.
   - test_acquire.py:359 asserts the absence of "of that namespace", which the old text contained.
   - It also pins two behaviours: the container is kept, and an email:email under another prefix fails redaction.
3. **07b-3, fixed for the stated failure input.** sc_acquire.py:2231-2252 now cross-checks every 50K retrieval batch and every 10K filter batch by SHA-256 and size. It also refuses a stray JSONL file.
   - A file edited in upload/ before `--manifest` is caught: upload-manifest hashes every file under upload/ into objects_inline (:1835-1847).
   - The three tamper tests (test-subset-v2.sh:382-390) would pass validate-return on the old Crossref-50K-only check, so they fail on the old code. See findings 1-2 for two remaining tamper gaps.
4. **07a-1, fixed.** BoundedParallel.scala:129-134 catches every Throwable, sets `stopped`, and rethrows after join (:157).
   - The scaladoc at :84-88 now describes this.
   - Tests LoaderScaleSuite.scala:683-733 use StackOverflowError, LinkageError and InternalError through the real loaders, at concurrency 1 and 8.
   - On the old code a dead worker leaves None results and the loader returns Right, so `thrown` fails with "returned".
5. **07a-2, fixed.** ResolveCli.scala:57-70 now uses a UTF-8 encoder with REPLACE.
   - ScaleIoSuite.scala:95-121 compares the written bytes with `getBytes(UTF_8)` for lone, reversed and split surrogates, including at the 8 KiB and 64 KiB buffer boundaries.
   - The old writer throws MalformedInputException on this input, so the test fails on the old code.
6. **07b-6, fixed.** experiments/README.md:36, :56-57, :107, :169 and :904, and B's notes, now state:
   - 8192 MiB on both inputs;
   - globs, export limit unset/2,500,000, ER heap 10/12 GiB.
   - These match course.tfvars:139-141 and variables.tf:826-829 and :1024-1027.
7. **07b-4, fixed.** README.md:713-717, variables.tf:948-950, run-bounded-pipeline.sh:193-196 and scripts/README.md:494 now call 720 this project's validation bound and say a Standard workflow may run up to a year. No value changed. No "Step Functions maximum/cap" wording is left.
8. **07b-5, fixed.** infra/terraform/README.md:108-116 has the three-row per-input table. workflow.tf:319 and :424 are the only `_by_input` lookups, so "exactly three values" is true. The course.tfvars:133-134 comment agrees.
VERDICT: APPROVE (no critical or major finding; two minor tamper-resistance gaps in the new batch cross-check, routable as follow-ups)
FINDINGS:
1. **minor** | datasets/scripts/lib/sc_acquire.py:2240-2249 | dataset-engineer
   - **Failure input:** a filter-subset-v2-10k.yaml in which only `datasets.<crossref|openalex>.prefix` is edited, for example to `crossref/snapshot_date=<d>/subset-v2-10K/`.
   - **Mechanism:**
     - Nothing validates `fd["prefix"]`. The 50K retrieval prefixes are checked at :2126; the filter prefix is not.
     - At :2248-2249 the loop hits `if p is None: continue`, so that dataset's 10K batches are never compared.
     - The real 10K upload prefix then has no `expected` entry, so its stray-JSONL check never runs either.
     - The prefix-set check at :2220 compares only the upload prefixes, so it stays silent. Its comment, "reported by the prefix-set check above", is true only for the retrieval prefixes.
   - **Impact:** an unrecorded or altered JSONL file in that 10K prefix passes validate-return, and the Hadoop glob `works/*.jsonl` would ingest it. This needs a hand edit of one return field; files written by the generator are correct by construction (:1483).
   - **Fix:** require `fd["prefix"] == f"{ds}/snapshot_date={fd['snapshot_date']}/subset-v2-10k/"`. Turn the `continue` into an error. Require every crossref and openalex upload prefix to have an `expected` entry. Add a tamper test.
2. **minor** | datasets/scripts/lib/sc_acquire.py:2202-2213 and :2247 | dataset-engineer
   - **Failure input:** a raw-zone-upload.yaml edited to remove one JSONL entry from `objects_inline` while `objects`, `bytes` and `sha256sums_sha256` are left unchanged.
   - **Mechanism:**
     - No check ties `len(objects_inline)` to `objects`, or the inline byte sum to `bytes`.
     - raw-zone-check (:2262-2268) compares only the listed count, the bytes and the SUMS hash. The SHA256SUMS content is not in the return set.
     - So the S3 listing still matches, and the stray check never sees the removed key.
   - **Impact:** an unrecorded JSONL file that really is in the raw zone passes validate-return. Again this needs a hand edit of a return file; upload-manifest lists every file inline on the honest path.
   - **Fix:** for each prefix with `objects_inline`, require exactly `objects` entries with distinct keys, summing to `bytes`, including meta/SHA256SUMS. Add a tamper test.
ASSUMPTIONS:
- The threat model of validate-return includes hand edits of return files, because the existing tamper tests edit them the same way. If it does not, findings 1-2 are hardening only.
- I traced the effect of findings 1-2 by reading the code. I did not run them; I am read-only.
- Hadoop ingests only `<entity>/*.jsonl` in the crossref and openalex prefixes (manifest :316, :614). The `meta/` exclusion and the stray check's `.jsonl` filter rely on this.
RISKS:
- BoundedParallel.scala:144-155 and :159: if the calling thread is interrupted while it waits in join, `run` sets `stopped` and returns None for the elements that never started, without throwing. The callers treat None as "skipped", so the scaladoc's sentence at :88, "Callers therefore never see a partial result as a success", does not hold for that path.
  - The interrupt behaviour itself is from before this repair. Only the scaladoc sentence is new.
  - I found no code that interrupts the loader CLI's main thread, so I did not raise it as a finding.
- The final 12-gate ./scripts/check.sh for C2 has not completed (agent-report-31). Until it runs on this tree, no gate result covers the infra and scripts comment edits or the combined tree.
- agent-report-31 says the Terraform plan file predates the comment-only edits; re-plan before approval.
MANUAL ACTION REQUIRED: The orchestrator or human re-runs the final ./scripts/check.sh, for example after stopping the idle sbt server. The human decides whether findings 1-2 are fixed before C2 or accepted as follow-ups.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes minor findings 1-2 to dataset-engineer, either now or as follow-ups. The final full ./scripts/check.sh then has to pass all 12 gates, and the human ratifies commit C2.

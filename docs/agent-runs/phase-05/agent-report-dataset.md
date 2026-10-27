# Phase 05 follow-up report: dataset-engineer (enlarged real sample, er-gold-v1)

Archived verbatim by the orchestrator.

STATUS: COMPLETE (human gate DQ-09 open; Hadoop input config change needed from hadoop-engineer before the candidates grow)
OWNER: dataset-engineer
WORK ORDER: Phase 05 follow-up. Add real, redistributable, cross-source sample files so entity-resolution gold labeling can reach 200 eligible pairs.

FILES CREATED (all under datasets/samples/er-gold-v1/, 9 files, 897,544 bytes in total, group cap 1,572,864):
- dblp/dblp-2026-10-03-er-sample-v1.xml, .ids.tsv, .xml.provenance.yaml
- crossref/works-er-sample-v1.jsonl, .ids.tsv, .jsonl.provenance.yaml
- openalex/works-er-sample-v1.jsonl, .ids.tsv, .jsonl.provenance.yaml
FILES MODIFIED (all under datasets/):
- datasets/dataset-manifest.yaml: sample entries with per-sample max_bytes, conventions.sample_group_caps, dblp.subset.er_sample_rule, open question DQ-09 (blocking: true).
- datasets/scripts/make-samples.sh: new opt-in `--only er-gold` step. It is excluded from the default run.
- datasets/scripts/lib/sc_datasets.py: new commands dblp-er-candidates, dblp-er-extract, er-keep-found, er-estimate. The validator now supports an optional per-sample `max_bytes` (at most 1 MiB, never below the 256 KiB default) and `sample_group_caps` (at most 4 MiB per group).
- datasets/scripts/tests/test_validators.py: 3 new tests.
- datasets/schemas/dblp.md, datasets/schemas/linkage-keys.md, datasets/licenses/license-records.md, datasets/README.md: notes only.
No existing sample, sidecar or ids.tsv changed. I hashed every pre-existing file under datasets/samples before and after the run, and the hashes are identical. `git status` shows no modified or deleted path under datasets/samples.

NEW FILES (path, size, records, source, license):
- dblp/dblp-2026-10-03-er-sample-v1.xml: 23,182 B, 46 records, dblp-2026-10-03 (6 MiB Range prefix), CC0-1.0. Ids: 5,530 B. Sidecar: 2,602 B.
- crossref/works-er-sample-v1.jsonl: 367,925 B, 46 works, Crossref REST API by DOI (retrieved 2026-10-24/25), facts not subject to copyright, abstracts removed. Ids: 1,342 B. Sidecar: 2,658 B.
- openalex/works-er-sample-v1.jsonl: 494,978 B, 46 works, OpenAlex API by DOI, CC0-1.0, abstract_inverted_index removed. Ids: 3,597 B. Sidecar: 2,730 B.
- Mention counts: 85 dblp, 106 Crossref, 106 OpenAlex. Caps proposed in the manifest: dblp 256 KiB (default), Crossref 384 KiB, OpenAlex 512 KiB, group total 1.5 MiB. Both Phase 05 limits (5 MiB per file, 20 MiB in total) are met with a wide margin.
- All three sidecars carry the exact line `synthetic: false`, and a test asserts it.

SELECTION RULE (id er-sample-v1; full text in the manifest at dblp.subset.er_sample_rule):
- Input: the first 6,291,456 bytes of the pinned dblp-2026-10-03 release, fetched by one HTTP Range request. The prefix holds 67,949 complete records, of which 24,272 are eligible.
- Eligible: type article, inproceedings or incollection, with at least one author, a year, and a valid doi.org DOI in an `<ee>` element. The dblp key must not be in the existing head sample's ids.tsv. That exclusion only avoids duplicating real records.
- Order: ascending SHA-256 of "scholarchain-er-sample-v1|" + dblp_key. The seed is that fixed string, and each record's rank is stored in the ids.tsv column selection_rank_sha256.
- Take: the first 46 ranked records whose DOI Crossref resolves, examining at most the first 60 ranked. In the observed run all 60 resolved, so the 46 are exactly ranks 1 to 46. Records are byte-identical to the source and written in file order.
- Cross-source: the Crossref and OpenAlex API records for those same 46 DOIs. All 46 resolved in both.
- Independence: the rule uses only record structure and the key hash. It reads no names, matcher scores, decisions, thresholds, review queue or synthetic record.
- How N=46 was set: from a name-equality count over cached Crossref and OpenAlex responses, never from matcher output. Counts for the first N ranked works were 217 at N=40, 268 at N=44, 274 at N=46, and 362 at N=48. The jump comes from one or two works with very long author lists. 46 gives 274 and stays near the 250 to 300 target.
- Hard cases occur at their natural rate and were not picked by hand: 2 of 85 dblp mentions carry a homonym number, 16 have initials, 26 ORCID attributes, and authors appear in only one source (85 dblp, 106 Crossref, 106 OpenAlex mentions).
- Reproduce with `datasets/scripts/make-samples.sh --only er-gold`. About 3 MB of transfer, all cached outside the repository. A second run from the cache produced byte-identical output, which I checked.

LAYOUT:
- The files sit in a subtree, datasets/samples/er-gold-v1/{dblp,crossref,openalex}/, using the usual per-dataset layout, file names and sidecar conventions.
- I used a subtree on purpose. The committed Hadoop globs (`dblp/*.xml`, `crossref/*.jsonl`, relative to datasets/samples) do not match it, so the committed Hadoop tests are untouched. PipelineIntegrationSuite asserts `perDataset("works") == 42`, and flat files would have broken it. No test was edited.
- ER tools: `--samples datasets/samples` finds the new sidecars through `Files.walk`, which is recursive. No ER change is needed there. The synthetic set hash does not change, because the new sidecars are `synthetic: false`.
- What hadoop-engineer must change (I do not own it): modules/hadoop/config/hadoop-local-bounded.yaml is not modified by me. Hadoop needs a new config file or an edit (for example hadoop-local-er-gold.yaml) with input root = datasets/samples and these globs:
  - dblp: ["dblp/*.xml", "er-gold-v1/dblp/*.xml"]
  - crossrefWorks: ["crossref/*.jsonl", "er-gold-v1/crossref/*.jsonl"]
  - openalexWorks: add "er-gold-v1/openalex/works-er-sample-v1.jsonl" to the existing two entries.
  - Every other input stays as it is. The driver errors on a glob that matches nothing, so the other globs must keep matching the existing files.
  - A run on datasets/samples with the existing config ignores the new files.
- Then ER owner: regenerate the review queue with `ReviewQueueCli --samples datasets/samples`. This changes the run ID and every itemHash. Labeling must start only against the newly committed queue. No labels exist yet.

ESTIMATE:
- Estimated eligible candidate researcher pairs from the new files: about 274 same-work cross-source pairs (83 Crossref-dblp, 108 Crossref-OpenAlex, 83 dblp-OpenAlex).
- Together with the 45 existing same-work pairs without a synthetic side, about 319 eligible pairs. A few more may come from cross-work same-name pairs.
- Method: count author-mention pairs on the same DOI in two different sources with equal folded family name and first initial. This reads only the sample files and uses no matcher, scores or queue.
- Calibration: the same count on the existing 8-work samples gives 15/15/15 = 45. The committed review queue has exactly 15/15/15 same-work pairs without synthetic records. So the proxy matched there, with no mismatch.
- Risks: blocking caps (maxBlockSize 50) and ambiguous pairs may lower the final number. Even a 25% loss leaves more than 200 eligible pairs, but that is unverified until Hadoop and the ER queue are run. I did not run them.

COMMANDS RUN:
- `fetch-dblp.sh --sample --head-bytes 6291456`; `fetch-crossref.sh --lookup-dois` (110 DOIs while sizing, then 60 in the script); `fetch-openalex.sh --lookup-dois` (110, then 46).
- `make-samples.sh --only er-gold`, run twice (idempotency check).
- `datasets/scripts/make-samples.sh` syntax check with `bash -n`.
- `datasets/scripts/validate-datasets.sh`.
- `sbt --client check`, on the one existing sbt server (checked first with pgrep).
- Early in the work, a Bash call was blocked by guard-dangerous because the command text contained `rm -rf "$WORK"`. Nothing ran. I rewrote the script step to use a scratch directory in the download cache and made no further attempt.
TEST RESULTS: validator self-tests 48 passed, 0 failed (3 new). Fetch-script tests 12 passed, 0 failed. The new tests cover: sample is real, linked by DOI, disjoint from the existing and synthetic samples, bounded; rank is deterministic, excludes keys and depends on the seed; cap overrides and group cap are enforced.
VALIDATION RESULTS: `validate-datasets.sh` printed `validate-datasets: OK`. All six steps passed: script syntax, manifest (5 datasets, 35 required fields each), samples (hashes, provenance, identifiers, privacy), self-tests, bounded-by-default, no bytecode.
`sbt --client check` final lines (exit code 0):
```
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total 0.112s
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 367 s (0:06:07.0)
```
The ER LeakageSuite, ReviewQueueSuite and Hadoop PipelineIntegrationSuite all passed with the new files in place.

VERIFIED SOURCES AND LICENSES (no new source or endpoint):
- dblp: CC0 1.0, as already verified in the manifest.
- OpenAlex API works: CC0 1.0 (https://openalex.s3.amazonaws.com/LICENSE.txt).
- Crossref API works: facts, not subject to copyright; abstracts removed (https://www.crossref.org/documentation/retrieve-metadata/).
- Crossref was queried without a mailto, so it was the public pool at 1 request per second. OpenAlex was queried without a key. No credentials were used or recorded.
UNVERIFIED ITEMS: none new. The existing UNVERIFIED markers in the manifest are unchanged.
ASSUMPTIONS:
- The 6 MiB range prefix is the only bounded way to reach dblp records with the existing endpoints, because gzip cannot be sampled mid-stream. So the sample is reference-work heavy.
- Hadoop and ER treat candidate pairs per work and per name block as described in the committed config and tests. This is unconfirmed until they run.
RISKS:
- The sample is not representative of dblp as a whole. All 46 keys are reference/... or series/..., none under journals/ or conf/, with years 2003 to 2025. Gold metrics from it should be quoted with that limit. This is stated in the manifest.
- Crossref and OpenAlex answers are live API responses and may change over time. The committed files are the frozen copy.
- Adding the new ids.tsv files adds tokens to the ER LeakageSuite scan. It passed.
MANUAL ACTION REQUIRED:
- Human architect: confirm the sources and licenses for er-gold-v1, namely dblp CC0 1.0, OpenAlex CC0 1.0 and Crossref "facts, not subject to copyright", and confirm the reference-work-heavy 46-work sample is acceptable for gold labeling (manifest DQ-09, blocking).
- Commit the new files after ratification.
BLOCKED-ON OWNER: hadoop-engineer, for the Hadoop input config described under LAYOUT. After that, entity-resolution-engineer must regenerate the review queue. No committed test needed editing, so there is no test-based blocker.
BLOCKED-ON EVIDENCE: modules/hadoop/config/hadoop-local-bounded.yaml has `dblp: ["dblp/*.xml"]`, `crossrefWorks: ["crossref/*.jsonl"]` and an explicit openalexWorks list. None of them matches datasets/samples/er-gold-v1/**. The driver fails on a glob that matches no file (PipelineDriver.scala around line 185).
NEXT GATE: dataset validation tests and manifest review, then human ratification (DQ-09), then hadoop-engineer config, a Hadoop bounded run, an ER queue regeneration and hand labeling.

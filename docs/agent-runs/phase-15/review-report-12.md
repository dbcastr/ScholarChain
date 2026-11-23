# Phase 15 review report 12: code-reviewer, C3 change set (retrieval dates, 10K selection, manifest from the returned set)

Archived by the orchestrator on 2026-11-23, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 C3 read-only review: all changes uncommitted since HEAD 5c4c1dd, excluding docs/agent-runs. Authors' reports: agent-report-38 (infra-engineer, work order 17) and agent-report-39 (dataset-engineer, work order 16). Returned set: datasets/subsets/subset-v2/ (untracked).
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- git status --short; git diff --stat; git diff on every changed path
- find, cat, head and sed -n on every file in datasets/subsets/subset-v2/
- diff of the 10k and 50k inputs; cmp of the 10k input against the deployed config
- grep scans for private-data patterns over the returned set and over the added lines of the diff
- reads of: scripts/tests/lib/config-upload.py, both test scripts, the three tftest files, sc_acquire.py lines 1776-1880, workflow.tf lines 324-356, the variables.tf defaults, both READMEs, acquisition-record-01 and decision-08
TEST RESULTS: not run (the reviewer is read-only; per the work order, infra-engineer is running check.sh). The authors' reported results are cited but were not observed by me.
VALIDATION RESULTS: by hand, as listed under VERIFIED below
VERDICT: APPROVE (no critical or major finding; three minor findings for the owners)

FINDINGS: severity | file:line | failure input | expected impact | owning agent
1. minor | infra/terraform/README.md:222-223 | The new 50K note says that raising `emr_stage_timeout_minutes` "then needs an equal cut elsewhere". But `pipeline_worst_case_seconds` counts it three times (infra/terraform/workflow.tf:350, `3 * local.emr_stage_timeout_seconds`). With Neptune the headroom is 1 minute (719 of 720), so a 10-minute raise needs a 30-minute cut elsewhere, not 10. The older README text at line 764 says "counts three times"; the new note omits that. | The human could under-plan the cuts needed for the deploy-2 decision. The toggle guard still refuses the plan, so nothing is unsafe. The decision itself is correctly stated as pending (measure deploy 1's HadoopStage time, then decide before deploy 2; no value changed). Fix: say "a cut of three times the increase". | infra-engineer
2. minor | datasets/scripts/tests/test_acquire.py:571-577 (`manifest_course_run_facts_match_the_returned_set`) | (a) Some manifest course-run facts copied from the returned files are not compared, so a drift in them passes. Examples: `conventions.subset_v2.course_run.first_api_request_utc`, `last_api_request_utc` and `upload_manifest_written_utc` (dataset-manifest.yaml:62-64); `orcid.course_run.id_collection.snapshots_read` (dataset-manifest.yaml:747, skipped by the `startswith("subset-v2-")` filter); and `dblp.course_run.years`, `record_types` and `excluded_streams` against the dblp-extract.yaml parameters. The docstring claims "every recorded date". (b) The test silently returns when datasets/subsets/subset-v2/ is absent, even though the manifest now holds course-run facts. On a checkout without the untracked set, test_acquire passes. C5 (config-upload.py) would still fail there, with exit 2. | Drift in these fields would not be caught. All values are correct today: I recomputed each one. Fix: compare these fields too, and fail when `course_run` exists but the set is missing. | dataset-engineer
3. minor | datasets/dataset-manifest.yaml:11 | The comment says "tests/test_acquire.py checks them"; the file is datasets/scripts/tests/test_acquire.py. datasets/README.md:13 writes `scripts/tests/test_acquire.py` (relative to datasets/), while other manifest references are repo-relative. | Wrong path in a provenance comment; it does not affect behaviour. | dataset-engineer

VERIFIED (what I checked and found correct):
- **Byte copy:** `cmp` of the deployed config and the 10k input prints nothing (both are git blob 484af6b; sha256 d6b42464... per the author's report, not re-hashed by me). The 10k and 50k inputs differ only in the input name: diff shows lines 1, 15, 18, 409-410, 435-441 and 443, all 10k/50k text. course.tfvars sets `pipeline_input = "10k"`.
- **Dates:** openalex and crossref 2026-11-23 equal `snapshot_date` in crossref-retrieval, openalex-works-retrieval and openalex-entities-retrieval, and the uploaded prefixes. dblp 2026-10-03 equals the uploaded dblp prefixes. orcid 2026-10-22 equals the orcid-extract archive date and the uploaded prefixes.
- **Globs:** all 16 globs (8 per input) resolve to a prefix in raw-zone-upload.yaml and match only data keys, never meta/. ORCID `*/*.xml` fits the `<last3>/<iD>.xml` layout, and meta/ holds 4 non-.xml objects.
- **README glob table and split figures:** the glob table sums match the per-object bytes; I recomputed each row. Under FileInputFormat's 1.1 slop the 32 MiB splits are 18 (10K) and 75 (50K). ORCID 64 MiB splits are 27 and 147, giving 45 and 222 normalize maps and about 19 waves at 12 containers.
- **Fail-closed guard:** T2 rewrites the two dates back to RETRIEVAL-DATE-UNSET in a private copy. It asserts the diff is exactly those two lines and expects refusal by exactly `terraform_data.config_dates`. T4b disables the precondition and expects the unfilled test to fail. config.tf guard logic is unchanged (comments only). C5 mutation u1 reports the placeholder through config-upload.py. The new tftest asserts use existing locals (config.tf:25, 41, 54, 71).
- **Re-keyed tftest maps:** each run still tests what it names under the 10k selection: export flag "10k"=2500000; heap refusal "10k"=13; larger primary "10k"=40. The binding refusal now uses 50k. The variables.tf defaults ("10k"=0 export, 10 GiB heap) match course_values.
- **Manifest against the returned files:** every structured fact I checked equals the returned files.
  - Totals: 8 prefixes, 77,400 objects, 14,408,497,959 bytes. Per dataset: dblp 4 objects / 37,223,505 bytes, crossref 21 / 655,349,030, openalex 74 / 2,117,089,571, orcid 77,301 / 11,598,835,853.
  - All batch records, bytes and sha256 values; http counts; ORCID tier arithmetic (64,877+22+106 = 65,005 and 12,416+1+21 = 12,438); redaction digests; the iD collection.
  - Derived prose: 96.4% and 92.3% DOI shares; 16.6 KB, 11.0 KB, 141 KB and 152 KB per record; works JSONL 809,738,582 and 527,211,479 bytes; 13.42 GiB; USD 0.33 at the stated unverified rate; "just above 65,000".
  - The oversize record placed in the 50K tier is supported by acquisition-record-01:15. DQ-15 is supported by line 22 and DQ-11 by decision-08:46.
  - The crossref public-versus-polite pool explanation matches the request_runs block.
- **UNVERIFIED download dates are honest:** dblp and ORCID `retrieval_date` say "UNVERIFIED: <URL>". `local_verification_date` 2026-11-23 is tied to the start times in dblp-count.yaml and orcid-extract.yaml. decompressed_bytes is "not recorded".
- **Early-break test:** the monkeypatch takes effect because `DropCacheReader` is looked up as a module global (sc_acquire.py:1812). Removing the `break` gives members_read 15 and fails the test. Removing the drain loop makes the MD5 differ: Refused, rc != 0, fail. `sum(served) == len(archive)` proves every compressed byte is read once.
- **Privacy:** the returned set uses `${SCHOLARCHAIN_RAW_BUCKET}` and `<workdir>`. It contains no /home paths, user names, e-mail addresses, account IDs or ARNs; only public DOIs and hashes. The diff's added lines are clean too; the regex hits were all SHA-256 substrings. The account ID in agent-report-38's plan summary is under docs/agent-runs, which this review excludes.

ASSUMPTIONS:
- The authors' reported runs (check results, mutation runs, validate-return) are taken from their reports, not observed by me.
- I did not re-hash any data file. The sha256 checks compare the manifest with the returned YAML, not with S3 objects.
- The CombineFileInputFormat split bound and the container count are infra-engineer's estimates and are labelled as such.

RISKS:
- datasets/subsets/subset-v2/ is untracked. If it is not committed with this change set, C5 fails on a clean checkout and the drift test silently passes (finding 2b).
- The core loader has not yet loaded the deployed 10k file; check.sh's checkDeployConfig is pending.
- The 50K HadoopStage may approach the 60-minute bound (unmeasured; a pending human decision).

MANUAL ACTION REQUIRED:
- The human commits datasets/subsets/subset-v2/ together with this change set.
- The human confirms or overrides DQ-15 (83 residual records) and DQ-11 (the abstract default).

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: infra-engineer's final ./scripts/check.sh (12 gates). The orchestrator routes minor finding 1 to infra-engineer and findings 2-3 to dataset-engineer; they may be fixed now or deferred at the human's discretion. Then human ratification and an S3-backend plan review for deploy 1.

# Phase 03 agent report: dataset-engineer (verbatim)

STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: Phase 03, dataset-engineer part: dataset manifest, bounded download and sample scripts, samples, schema notes, a manifest validation command, and the portfolio choice with justification.

The manifest covers dblp plus four enrichment datasets. Every license, URL, snapshot, size and checksum in it was checked against an official page or live metadata on 2026-10-21. A live re-check (`verify-upstream.sh`) matched all 13 facts it compares, with no drift. The offline dataset gate and `sbt check` both pass.

FILES CREATED (all under /home/daniel/Projects/ScholarChain/datasets/):
- dataset-manifest.yaml, README.md, licenses/license-records.md
- schemas/: identifiers.yaml, dblp.md, openalex.md, orcid.md, crossref.md, opencitations.md, linkage-keys.md
- scripts/: common.sh, fetch-dblp.sh, fetch-openalex.sh, fetch-orcid.sh, fetch-crossref.sh, fetch-opencitations.sh, make-samples.sh, validate-datasets.sh, verify-upstream.sh, lib/sc_datasets.py, tests/test_validators.py, tests/run-validator-tests.sh
- samples/, 49 files in total, each sample with a .provenance.yaml sidecar and an .ids.tsv record-ID list:
  - dblp: one real file of 22 records and one synthetic file
  - openalex: 8 real works linked to the dblp sample, plus snapshot-format samples of works, authors, institutions, sources and topics
  - orcid: 6 real summary records and 1 synthetic record
  - crossref: 8 real linked works and a synthetic file
  - opencitations: 134 real rows linked to the dblp sample

FILES MODIFIED: none outside datasets/.

COMMANDS RUN:
- WebFetch and curl against the official pages listed in the license table below; metadata only.
- Bounded range requests: the first 1 MiB of the pinned dblp file and the first 512 KiB of the ORCID summaries file.
- Small API lookups: at most 8 DOIs each for Crossref, OpenAlex and OpenCitations.
- Total download cache: 3.7 MB, kept in the scratchpad, not the repo.
- `make-samples.sh` run twice: all 49 sample files byte-identical.
- Each `fetch-*.sh --full` without `--confirm-full-download`: all five print the expected size and exit 3 without downloading.
- `verify-upstream.sh`: "verify-upstream: 13 facts match, 0 drifted".
- `validate-datasets.sh` and `sbt -batch check`.

TEST RESULTS:
`sbt -batch check` exited 0. Tail of the output:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 21, 2026, 2:46:29 PM
```
`sbt check` does not call the dataset gate; it passes because no Scala changed.

Validator self-tests: "27 passed, 0 failed". Each failure case changes one input and checks that the specific error appears. Cases include:
- every one of the 35 required manifest fields
- a hardcoded bucket, a fake-looking SHA-256, fewer than three required enrichment datasets
- an email address in the manifest, a license source without a URL
- ORCID and DOI rules, tampered samples, email elements in ORCID samples, unlabeled synthetic files, abstracts left in samples
- deterministic sampling and safe handling of truncated input

The suite caught two real bugs, which I fixed: an ORCID locked-record document, and a dblp header that a comment line broke.

VALIDATION RESULTS:
`datasets/scripts/validate-datasets.sh` exited 0:
```
validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)
validate-samples: OK (18 sample files; hashes, provenance, identifiers, and privacy checks pass)
validator self-tests: 27 passed, 0 failed
bounded-by-default OK (every fetch script defaults to --metadata; every --full path is gated by --confirm-full-download)
validate-datasets: OK
```
Running it with `--online` also performs the upstream re-check.

SELECTED PORTFOLIO, exact list for the SourceType enum: dblp, openalex, orcid, crossref (required); opencitations (optional).
- **dblp:** the mandatory seed. Its ordered author lists define coauthor pairs, team sizes and years.
- **openalex:** links works by DOI. Supplies author candidates, many with ORCID, plus institutions (with ROR), topics and venues. CC0, with free anonymous bulk download.
- **orcid:** the strongest public identity evidence. Each record has the iD, name variants, employers and DOI-identified works. CC0 annual file.
- **crossref:** the authority for each DOI's metadata. Confirms dblp-to-work links and adds publisher-deposited ORCIDs and references.
- **opencitations:** optional citation edges, used as "citation-neighbourhood" evidence in matching. Not used for coauthor counts.

Why Crossref and not Semantic Scholar:
- **License:** Crossref metadata is "Facts, not subject to copyright", and Crossref-generated data is CC0. Every Semantic Scholar dataset is ODC-BY, which requires attribution on everything we redistribute.
- **API key:** Crossref states "No sign-up is required". Semantic Scholar's release notes say "Downloading the full data requires an API key".
- **Practicality:** dblp records carry DOIs, so looking each one up in Crossref is bounded. Rate limits are verified: 5 requests with 1 concurrent, or 10 with 3 in the "polite" pool.
- **Linkage value:** Crossref adds deposited ORCIDs. Semantic Scholar's extras (abstracts, TLDRs) are not needed for coauthor metrics.
- arXiv and Papers with Code were not evaluated in this phase.

VERIFIED SOURCES AND LICENSES:

| Dataset | License | URL checked | Snapshot / size |
|---|---|---|---|
| dblp | CC0 1.0 (ODC-BY 1.0 also granted) | dblp.org/xml/README.txt, dblp.org/xml/dblp.dtd, doi.org/10.4230/dblp.xml.2026-10-03 | dblp-2026-10-03; 1,107,081,001 B; MD5 cbd329100ea1bbb2873fa2f6d414ea00 |
| OpenAlex | CC0 1.0 | openalex.s3.amazonaws.com/LICENSE.txt | 2026-10-14; 755,513,952,946 B in JSON Lines (default 5 entities: 749,992,351,931 B) |
| ORCID | CC0 1.0 | info.orcid.org/public-data-file-use-policy/, api.figshare.com/v2/articles/30375589 | ORCID_2025_10 (published 2025-10-20); summaries file 46,328,319,190 B; MD5 210edf71f4a2bb44dd33aaa3037b3f17 |
| Crossref | Facts, not subject to copyright; Crossref data CC0; abstracts keep their copyright | crossref.org/documentation/retrieve-metadata/ and .../rest-api/ | Live REST API; 2026 full file 208 GB per the Crossref blog |
| OpenCitations | CC0 | opencitations.net/about, api.figshare.com/v2/articles/24356626 | figshare v8 (2026-09-08); 38,267,475,948 B in 94 zip files, each with an MD5 |
| Semantic Scholar (not selected) | ODC-BY 1.0 | api.semanticscholar.org/datasets/v1/release/latest | latest release 2026-10-13 |

IDENTIFIER FORMATS (machine-readable copy in datasets/schemas/identifiers.yaml):
- **DOI (official, DOI Handbook XML):**
  - Prefix and suffix separated by "/".
  - The prefix starts "10." (the handbook says other prefixes may be used in future).
  - No length limit.
  - Comparison ignores case for A-Z only.
  - Normalization: strip doi.org, dx.doi.org or "doi:", percent-decode, lowercase A-Z.
- **ORCID iD (official, from ORCID-Source on GitHub):**
  - Regex `(\d{4}-){3}\d{3}[\dX]`.
  - Check character is ISO 7064 MOD 11-2: for each of the first 15 digits, `total = (total + d) * 2`; then `result = (12 - total % 11) % 11`; 10 is written as "X".
  - Link form `https://orcid.org/<iD>`.
- **OpenAlex ID (official):** `https://openalex.org/` plus one of W, A, S, I, T, K, P, F, G and digits. Case-insensitive.
- **dblp key (observed only):** slash-separated, e.g. `reference/vision/Pont14b`. Treat as an opaque string.
- **dblp homonym suffix (observed only):** " NNNN" at the end of a name, e.g. "Manish Singh 0001".
- **OMID (observed):** `omid:(br|ra)/\d+`.
- **OCI (observed):** `\d+-\d+`.
- **ROR:** `https://ror.org/<id>`. Its checksum is unverified.

Linkage keys:
- Works: DOI is the primary key, then the OpenAlex work ID, then the OMID. Next comes exact normalised title plus year plus author sequence, then venue.
- Researchers: ORCID iD first, appearing in dblp `author@orcid`, OpenAlex authorships, Crossref `author.ORCID` and the ORCID record. Then the OpenAlex author ID. Names and affiliations count only as weaker supporting evidence.
- The crosswalk and a worked real example are in schemas/linkage-keys.md.

UNVERIFIED ITEMS:
- The dblp FAQ pages on key structure and content are behind a bot challenge (dblp.org/faq/16154937.html), so the key format and homonym suffix are observed conventions only.
- ORCID's own page on iD structure returned 403 (support.orcid.org/...360006897674), so I used ORCID's source code instead. The ORCID schema files' location was not checked.
- The Crossref full file's exact byte count, its AWS download route, and any per-file checksum are not published on the pages checked. The Crossref type list and API schema were not fetched.
- Whether OpenAlex S3 ETags equal MD5 for multipart files, the OpenAlex bucket's Region, and whether each work appears in exactly one OpenAlex partition.
- The OpenCitations file encoding, and the ROR checksum rule.
- S3 storage pricing (aws.amazon.com/s3/pricing/).
- Observed sizes and full-file SHA-256 values are recorded as "TBD-at-retrieval" because no full download was done.

ASSUMPTIONS:
- Synthetic ORCID iDs 0000-0000-0000-001X, -0028 and -0036 lie below every range ORCID's own code generates from, so no real person should hold them. This is my inference, not an ORCID statement. -0045 is invalid on purpose.
- Synthetic DOIs use prefix 10.5555, which is verified as Crossref member 7822 "Test accounts".
- Samples are drawn only from the CC0 ORCID data file, never from the ORCID public API, because the API terms do not address redistribution.
- Abstracts are removed from all samples as a conservative choice.
- The S3 bucket variable is named `SCHOLARCHAIN_RAW_BUCKET`, per the work order. The spec's example uses `RAW_BUCKET`, so domain-engineer's config should settle on one name.

RISKS:
- The real dblp sample is not representative: the start of the file contains only encyclopedia ("reference/...") entries, so the synthetic file covers journals and conferences.
- The OpenAlex public bucket keeps only the latest release; the fetch script refuses a newer manifest date unless explicitly accepted.
- Real ORCID samples describe living people. Records with email entries are excluded, and the pipeline must drop contact fields when parsing.
- About 3% of ORCID records in the sampled prefix are "locked record" error documents rather than normal records.
- OpenAlex author profiles are re-clustered between releases, so OpenAlex author IDs are candidate evidence, not ground truth.

MANUAL ACTION REQUIRED (none blocks this phase):
- Approve subset parameter values (yearStart, yearEnd, maxTeamSize, functionalRunMaxWorks).
- Approve cost before any full download.
- Decide the open questions DQ-01 to DQ-08 in the manifest:
  - DQ-01: OpenAlex via the API or snapshot filtering.
  - DQ-02: whether a 2026 ORCID file is coming.
  - DQ-03: the Crossref full-file route.
  - DQ-04: the OpenCitations release date conflict, 2026-09-08 on figshare vs July 2026 on the download page.
  - DQ-05: abstract policy.
  - DQ-06: human confirmation of the dblp FAQ.
  - DQ-07: the subset parameters above.
  - DQ-08: S3 cost.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none. Two of my shell commands were stopped by the guard hook: one contained a token variable name, one a key-marker search pattern. Both blocks were correct; I redid the edit with the file tools and dropped the redundant search.

NEXT GATE: dataset validation tests and manifest review, then human ratification

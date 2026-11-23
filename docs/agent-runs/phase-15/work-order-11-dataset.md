# Phase 15 work order 11: dataset-engineer, implement the 10K and 50K acquisition tooling

Issued by the orchestrator on 2026-11-22. Decisions: decision-07, decision-08 (read both). Evidence: your agent-report-16, -17 and -18 (docs/agent-runs/phase-15/).

## Decided by the human

- Two nested inputs, built with dblp-subset-v2: about 10,000 works (V10) and about 50,000 works (V50), with V10 a subset of V50. The venue lists and years are approved after the count pass.
- OpenAlex and Crossref are DOI-driven API subsets of the 50K DOIs. The 10K copies are a deterministic filter of the 50K files.
- **ORCID comes from the ORCID Public Data File 2026** (figshare article 34697766, `ORCID_2026_10_summaries.tar.gz`, 57,290,954,546 bytes, MD5 a55a16fe0b292bda03cc6016546c8984). It is downloaded once, and one streaming pass keeps the iDs collected from the dblp, OpenAlex and Crossref records. Only the extracted records are uploaded.
- E-mail redaction is approved: orcid-redact-v1 removes `email:email` before upload and records the SHA-256 before and after and the count.
- OpenCitations is not ingested in course runs.
- The download runs on the human's laptop under WSL, with `SCHOLARCHAIN_DATASET_CACHE` on the WSL filesystem (not /mnt/c). About 282 GB is free on C:, against a peak of about 64 GB.

## Implement (datasets/** only)

Everything is bounded by default, with explicit confirm flags for bulk transfers, resume from the cache, and a provenance record of the source URL, MD5 and SHA-256, script commit and tree state, parameters, tool versions and UTC times. No absolute local paths, hostnames, usernames, e-mail addresses or profile names may appear in any output that comes back to the repository.

1. `subset-dblp.sh`:
   - `--count`: a streaming venue-stream by year histogram, with DOI and `orcid=` shares per stream;
   - `--extract`: nested V10 and V50 lists, checking that V10 is inside V50. It copies records verbatim with the original prolog and DOCTYPE into uncompressed XML, excludes journals/corr, and writes the DOI lists and the dblp iD lists.
2. Bulk modes for `fetch-crossref.sh` and `fetch-openalex.sh`:
   - confirm flag and resume;
   - polite pool at most 3 concurrent requests, with the contact address only from the environment variable name;
   - the OpenAlex batch filter when a key is present, and the referenced-entity fetch;
   - batch JSONL with SHA-256 and a retrieval log (requested, 200, 404 and retry counts);
   - a deterministic filter tool from 50K to 10K.
3. `collect-orcid-ids`: the union of dblp `author@orcid`, OpenAlex `authorships[].author.orcid` and Crossref `author[].ORCID`. Normalise, validate check digits, sort, and record the hash of each list.
4. `fetch-orcid.sh`:
   - a pinned full-download mode for article 34697766, with a confirm flag and MD5 verification;
   - `--extract-ids FILE`: a streaming tar filter that matches the iD basenames, writes shards as `<last3>/<iD>.xml`, applies orcid-redact-v1, and counts found, missing and error records. One pass serves both iD sets;
   - keep or add a small `--api` fallback only if it costs little. It is not the decided route.
5. The manifest (datasets/dataset-manifest.yaml):
   - pin the ORCID 2026 file; storage objects are the extracted subset, not the archive;
   - dblp-subset-v2 entries for both inputs;
   - OpenCitations marked "not ingested in course runs";
   - correct the unimplemented `functionalRunMaxWorks` wording;
   - the open questions that are now resolved.
6. Return-file templates and validation for the provenance set in agent-report-16 addendum (4), plus the iD-list hashes, the ORCID counts and the redaction record. `validate-datasets.sh` must check them.
7. A short runbook section (datasets/README or the manifest notes): the exact command sequence for the human on the laptop, including where to stop for the venue-list approval, the upload layout under `subset-v2-{10k,50k}/` per dataset, the read-only head-object check, and compacting the WSL virtual disk after deleting the archive.

## Gate

- `validate-datasets.sh` passes, including tests of the new scripts using small synthetic fixtures (no network in tests).
- `bash -n` and shellcheck on the new scripts.
- `sbt check` passes from the repository root, with its exact output in your report. Other agents are editing Scala modules at the same time. If the check fails only on files outside datasets/**, wait a few minutes and rerun it. Report the exact output.
- No downloads beyond small HEAD or metadata probes, no uploads, no AWS calls, no commits.

End with the common report contract (docs/agents.md section 10).

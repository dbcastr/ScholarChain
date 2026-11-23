# Phase 15 acquisition record 01: subset-v2 laptop run (human)

Assembled by the orchestrator on 2026-11-23 from the human's console output and read-only inspection of the returned set. The data itself stays outside the repository. The returned provenance is at datasets/subsets/subset-v2/ (copied by the human in runbook step 8).

## Timeline
- **C2 (ae04d88):** count pass, venue approval (agent-report-35; decision-08), extract, Crossref and OpenAlex bulk fetches (retrieval date 2026-11-23), filter, iD collection, ORCID download (57,290,954,546 bytes, MD5 a55a16fe0b292bda03cc6016546c8984 verified).
- **Two ORCID extract attempts at C2 crashed the WSL VM:** `tarfile` stream mode kept every member. Nothing was promoted. Repaired in C2.1 (agent-report-36; review-report-11; check 12/12, agent-report-37).
- **C2.1 (5c4c1dd):** the whole return set was regenerated from the cache with zero new requests, then the ORCID extract ran and the upload followed. One OpenAlex batch (authors-00009.jsonl) failed its multipart completion with InvalidPart and was retried.
- **Step 7:** `upload-set.sh --check --execute` passed, and `validate-return` printed OK. **Step 8:** `validate-datasets.sh` ended with "validate-return: OK (return set; 11 provenance files, cross-file checks, privacy scan)" and "validate-datasets: OK".

## Key results
- **Inputs:** V10 has 10,621 works and V50 has 50,781 (dblp-subset-v2, 2010-2026, journals/corr excluded). DOI lists: 9,802 and 48,953.
- **ORCID extract:**
  - archive: 31,152,265 members read; peak memory 235 MiB; MD5 computed equals MD5 published;
  - 50K: 65,005 iDs requested, 64,877 records, 22 missing, 106 malformed (1 of them oversize);
  - 10K: 12,438 requested, 12,416 records, 1 missing, 21 malformed;
  - 0 redaction failures. orcid-redact-v1 removed 7,176 e-mail entries from 5,226 records.
- **ORCID upload size:** 9,836,992,398 bytes (50K) and 1,753,021,665 bytes (10K), about 150 KB per record. That is about 10x the earlier estimate from the samples.

## Human decisions in this step
- The venue lists and the 2010-2026 window were adopted (decision-08). The graph windows stay as they are.
- **Residual e-mail-like text:** 83 records still contain e-mail-like strings in free-text fields after orcid-redact-v1, which removes only email:email elements. The orchestrator recommended accepting this: the pipeline does not read those fields, the data is public ORCID data in the private KMS-encrypted raw bucket, and the count is recorded in the provenance. A stricter orcid-redact-v2 would require a full re-run. The human proceeded to the upload after the orchestrator said it was treating this as accepted, and did not object. **Recorded as accepted; the human may still override.** The write-up must state it.

## Follow-ups
- review-report-11 minor: no test of the early-break path of the ORCID extract (dataset-engineer).
- `fetch-openalex.sh` cannot pass `--max-requests` (it fails closed above 150,000).
- H-1 split estimates assumed 15-40 KB records. At about 150 KB, 10K is about 28 ORCID splits and 50K about 150 (64 MiB each). Still bounded.

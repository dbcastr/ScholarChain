# ScholarChain datasets

Owner: dataset-engineer. This directory holds the dataset manifest, bounded retrieval scripts, schema notes, license records, and small redistributable samples. It never holds raw corpora: downloads go to a cache outside the repository.

| Path | Content |
|---|---|
| `dataset-manifest.yaml` | One entry per dataset: source, license (with the URL it was verified from), snapshot, format, sizes, S3 raw prefix pattern, integrity, schema, identifiers, subset rule, linkage fields, update strategy, privacy, limitations, samples, validation. Open questions are at the end. |
| `schemas/identifiers.yaml` | Identifier formats and check rules (DOI, ORCID, OpenAlex ID, dblp key, OMID, OCI, ROR). |
| `schemas/<dataset>.md` | Schema notes per dataset. `schemas/linkage-keys.md` gives the cross-dataset key crosswalk. |
| `licenses/license-records.md` | Verbatim license evidence with source URLs. |
| `samples/<dataset>/` | Real samples, byte-identical or minimally cleaned, plus files labeled SYNTHETIC. Every sample has a `.provenance.yaml` sidecar. |
| `scripts/` | `fetch-<dataset>.sh`, `make-samples.sh`, `validate-datasets.sh`, `verify-upstream.sh`, and `lib/sc_datasets.py`. |

## Portfolio

| Dataset | Required | License | Snapshot |
|---|---|---|---|
| dblp | yes (seed) | CC0 1.0 | dblp-2026-10-03 |
| OpenAlex | yes | CC0 1.0 | 2026-10-14 |
| ORCID Public Data File | yes | CC0 1.0 | ORCID_2025_10 (2025-10-20) |
| Crossref (REST API by DOI) | yes | facts, not subject to copyright; abstracts excluded | retrieval date |
| OpenCitations Index | optional | CC0 | figshare v8 (2026-09-08) |

## Commands

```bash
datasets/scripts/validate-datasets.sh            # offline gate: syntax, manifest, samples, self-tests, bounded-by-default
datasets/scripts/validate-datasets.sh --online   # also re-verifies sizes, MD5s, licenses, and snapshot dates upstream (metadata only)
datasets/scripts/make-samples.sh                 # regenerate the real samples (about 3 MB of transfer)
datasets/scripts/make-samples.sh --only er-gold  # opt-in: the 46-work entity-resolution gold-candidate sample under samples/er-gold-v1 (about 3 MB)
datasets/scripts/fetch-dblp.sh --metadata        # every fetch script defaults to --metadata
```

Every sample, metadata, and API transfer is byte-capped whatever the server does (a 200 that ignores Range, a chunked body without Content-Length, a 206 longer than its Content-Range): `curl --max-filesize` plus a `head -c` cutoff that works with any curl version. Range requests must return HTTP 206 with exactly the requested bytes. Opt-in full downloads over HTTP (dblp, ORCID, OpenCitations) are capped at the published size. OpenAlex `--full` requests only the objects listed in the snapshot manifest, each by a ranged anonymous `get-object` for at most its missing bytes; extra objects under the bucket prefix are never requested. That bound is not a client-side cap: the AWS CLI has nothing like `curl --max-filesize`, so it relies on S3 honouring the requested Range, and the received Content-Range and byte count are checked after receipt (on a mismatch, that object's partial data is deleted and the run stops). A `head-object` size mismatch stops the run before that object's transfer; objects already downloaded are kept. Crossref `--full` uses aria2c, where the torrent metadata fixes the size. `scripts/common.sh` documents the slack. `scripts/tests/test-bounded-transfers.sh` tests the HTTP caps offline against a loopback stub server, and `scripts/tests/test-fetch-scripts.sh` tests the OpenAlex transfer list with a stub `aws`.

Full retrieval is never the default. It requires `--full --confirm-full-download`, prints the expected size first, and exits with status 3 without the confirmation flag. No script uploads to S3. Raw-zone uploads belong to the approved pipeline scripts under `scripts/` (infra-engineer).

Environment variables (names only; nothing is stored in the repository):

- `SCHOLARCHAIN_DATASET_CACHE`: download cache. The default is `~/.cache/scholarchain/datasets`, and the scripts refuse a cache inside the repository.
- `SCHOLARCHAIN_CONTACT_EMAIL`: optional Crossref polite-pool `mailto`.
- `SCHOLARCHAIN_OPENALEX_API_KEY`: optional; sent as a bearer header and never logged.
- `SCHOLARCHAIN_RAW_BUCKET`: the raw-zone bucket that the S3 prefixes in the manifest refer to. Configuration supplies it.

Requirements: bash, curl, head, python3 with PyYAML, gzip, md5sum, and sha256sum. Full OpenAlex retrieval also needs the aws CLI, and full Crossref retrieval needs aria2c.

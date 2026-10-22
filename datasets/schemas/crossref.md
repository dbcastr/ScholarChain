# Crossref REST API work messages: schema notes

Owner: dataset-engineer. Schema version: `crossref-rest-api-message-version-1.0.0` (the `message-version` observed in responses).

Sources checked on 2026-10-21: https://www.crossref.org/documentation/retrieve-metadata/rest-api/, https://www.crossref.org/documentation/retrieve-metadata/rest-api/access-and-authentication/, https://www.crossref.org/documentation/retrieve-metadata/, https://www.crossref.org/services/metadata-retrieval/public-data-file/, and https://www.crossref.org/blog/2026-public-data-file-now-available/.

## Access

- `GET https://api.crossref.org/works/{doi}` needs no sign-up. The response is `{"status":"ok","message-type":"work","message-version":"1.0.0","message":{...}}`.
- Pools: public allows rate 5 and concurrency 1; polite allows rate 10 and concurrency 3. To join the polite pool, add `mailto` (fetch-crossref.sh reads it only from `SCHOLARCHAIN_CONTACT_EMAIL`). The interval is given in the `x-rate-limit-interval` header.
- Full corpus: the 2026 Public Data File, 208 GB compressed, nearly 180 million records, in JSON Lines inside .tar.gz, distributed over BitTorrent (DOI 10.13003/nggf-vt1j).

## Message fields used (observed)

`DOI`, `type` (`book-chapter` observed in the real sample; the synthetic sample uses `journal-article` and `proceedings-article`, and the full type vocabulary is UNVERIFIED: https://api.crossref.org/types), `title[]`, `container-title[]`, `issued.date-parts`, `published-print`, `published-online`, `author[]` (`given`, `family`, `sequence` = first/additional, `affiliation[]` with optional `id[]` such as ROR and `name`, `ORCID` as `https://orcid.org/<iD>`, `authenticated-orcid` boolean), `prefix`, `member`, `publisher`, `ISBN`/`isbn-type`, `page`, `reference[]`, `reference-count`, `is-referenced-by-count`, `indexed.date-time`, and `license[]` (the work's own content licenses, not a license on the metadata).

`abstract` is removed from every sample because abstracts keep the publisher's or author's copyright.

## Licensing (verified)

The Crossref licence table lists bibliographic metadata, including references, as "Facts, not subject to copyright". Crossref-generated data is CC0, and abstracts keep their original license.

## Identifiers

- DOI: the `DOI` field, in its registered case. Compare after normalization (lowercase ASCII; see `identifiers.yaml`).
- ORCID: `author[].ORCID` is a full URI and may be null. `authenticated-orcid` tells whether the iD was authenticated by the depositor.
- Prefix 10.5555 belongs to member 7822 "Test accounts" (https://api.crossref.org/prefixes/10.5555). Synthetic samples use it.

## Observed quirks

- Name forms differ from dblp: dblp `Sylvia C. Pont`, Crossref `given: "S. C."`, OpenAlex `Sylvia Cornelia Pont`.
- None of the 8 real Springer reference-work chapters carry an author ORCID in Crossref, while OpenAlex has ORCIDs for all 8. ORCID absence in Crossref is not negative evidence.
- Reference lists can be long. The 8 real samples hold 11 to 40 references each, about 10 KB per message.

## Samples

- `works-linked-to-dblp-sample.jsonl`: 8 real messages, one JSON object per line, unwrapped from `message`, keys sorted.
- `works-synthetic-sample.jsonl`: SYNTHETIC. Each record carries a `_scholarchain_synthetic` field and includes DOI-case, name-variant, and truncated-author-list cases.

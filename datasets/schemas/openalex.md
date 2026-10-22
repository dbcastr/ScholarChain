# OpenAlex snapshot: schema notes

Owner: dataset-engineer. Schema version: `openalex-jsonl-2026-10-14`. Snapshot: manifest date `2026-10-14`.

Sources checked on 2026-10-21: https://help.openalex.org/tutorials/download-the-snapshot/, https://help.openalex.org/how-to-use-the-api/get-single-entities, https://help.openalex.org/how-to-use-the-api/rate-limits-and-authentication, https://openalex.s3.amazonaws.com/data/jsonl/manifest.json, https://openalex.s3.amazonaws.com/LICENSE.txt, and https://openalex.s3.amazonaws.com/RELEASE_NOTES.txt.

## Layout

```text
s3://openalex/
  LICENSE.txt  RELEASE_NOTES.txt  browse.html  legacy-data/  data/
  data/jsonl/manifest.json                     # date, meta.record_count, meta.content_length, entities[].files[]
  data/jsonl/<entity>/manifest.json            # url, meta.content_length, meta.record_count per part
  data/jsonl/<entity>/updated_date=YYYY-MM-DD/part_NNNN.gz
  data/jsonl/works/deleted_ids.csv.gz
  data/parquet/...                             # same entities in Parquet (not used)
```

`content_length` is the compressed object size. It matched the HTTP Content-Length for `works/updated_date=2025-10-30/part_0000.gz` (1078 bytes).

## Entities ScholarChain uses

| Entity | Records | Compressed bytes | Use |
|---|---|---|---|
| works | 464,765,485 | 675,298,563,638 | DOI link, authorships, topics, year |
| authors | 101,066,311 | 74,121,890,690 | author candidates, ORCID |
| institutions | 143,455 | 200,441,980 | affiliation, ROR, country |
| sources | 268,629 | 364,324,898 | venue cross-check |
| topics | 4,516 | 7,130,725 | topic filters and summaries |

The counts come from `data/jsonl/manifest.json` dated 2026-10-14.

## Work fields used (observed in samples)

`id`, `doi`, `title` / `display_name`, `publication_year`, `publication_date`, `type`, `authorships[]` (`author_position`, `author.id`, `author.display_name`, `author.orcid`, `raw_author_name`, `institutions[].id/ror/country_code`, `raw_affiliation_strings`, `is_corresponding`), `primary_topic`, `topics[]`, `primary_location.source`, `ids`, `referenced_works`, `updated_date`.

`abstract_inverted_index` is removed from every sample; see open question DQ-05.

## API versus snapshot

The samples contain both shapes. Observed differences in work records: `content_urls` and `sustainable_development_goals_aurora` appear only in API responses, and `authors_count` appears only in snapshot lines. Normalizers must ignore unknown fields and tolerate missing ones.

## Identifiers

- OpenAlex IDs: `https://openalex.org/<letter><digits>`. Letters are W, A, S, I, T, K, P, F, G. Case-insensitive (official).
- DOI: `https://doi.org/...`, lowercase in observed records.
- ORCID: `https://orcid.org/<iD>` in `authorships[].author.orcid`.
- ROR: `https://ror.org/<id>`.

## Observed quirks

- Snapshot works include `paratext` items and DOIs from non-journal registrants, for example `10.13140/rg.2.2.36202.38084`.
- Author profiles are re-clustered between releases (release notes for 2026-04-29 and 2026-05-22). An OpenAlex author ID is therefore candidate evidence, versioned by snapshot.
- Each partition holds the records updated on that date. One work appears in exactly one partition per snapshot (UNVERIFIED: https://help.openalex.org/tutorials/download-the-snapshot/ does not state it).

## Samples

- `works-linked-to-dblp-sample.jsonl`: 8 API works for the dblp head-sample DOIs. Every one has an ORCID on at least one author.
- `snapshot-2026-10-14-{works,authors,institutions,sources,topics}-sample.jsonl`: decompressed from the 2 smallest complete part files of each entity.

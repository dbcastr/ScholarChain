# OpenCitations Index: schema notes

Owner: dataset-engineer. Schema version: `opencitations-index-csv-v8`. Optional enrichment.

Sources checked on 2026-10-21: https://download.opencitations.net/, https://opencitations.net/about, https://api.figshare.com/v2/articles/24356626, https://api.figshare.com/v2/articles/24427156, and https://api.opencitations.net/index/v2.

## Dump (figshare 24356626 v8)

94 zip files, 38,267,475,948 bytes in total. The description gives about 36 GB zipped, about 250 GB unzipped, and 2,559,460,009 citations. CSV columns, as listed in the figshare description:

| Column | Meaning |
|---|---|
| `oci` | Open Citation Identifier of the citation |
| `citing` | OMID of the citing entity |
| `cited` | OMID of the cited entity |
| `creation` | publication date of the citing entity |
| `timespan` | interval between the cited and citing publication dates (ISO 8601 duration, e.g. `P8Y`) |
| `journal_sc` | journal self-citation flag (only `no` observed in the samples) |
| `author_sc` | author self-citation flag (only `no` observed in the samples) |

The dump keys entities by OMID only. To join on DOIs, use the OMID index (figshare 24427156 v4: `meta_br_202609.zip` is 3,656,327,312 bytes and `meta_ra_202609.zip` is 119,978,580 bytes). Each line maps a PID to OMIDs, for example `doi:10.1016/j.ymeth.2014.07.008,omid:br/06230199640`.

## API v2 (used for samples)

`GET https://api.opencitations.net/index/v2/citations/doi:{doi}` and `.../references/doi:{doi}` return JSON arrays with the same seven fields. Here `citing` and `cited` are space-separated identifier lists, for example `omid:br/06703289943 openalex:W4230827018 doi:10.1007/978-0-387-31439-6_559`. The order of identifiers within the list varies.

## Observed quirks

- `creation` precision varies: `2015`, `2017-12`, `2022-01-17`.
- OMIDs and OCIs vary in digit length (`06102217277` versus `061902629842`).
- Release dating is inconsistent: figshare v8 says 2026-09-08, while the download page says July 2026 (2026-07-28). See DQ-04.

## Samples

- `citations-and-references-of-dblp-sample.jsonl`: real API v2 citation and reference rows for the 8 dblp head-sample DOIs, with keys sorted.

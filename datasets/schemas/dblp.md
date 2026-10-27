# dblp XML: schema notes

Owner: dataset-engineer. Schema version: `dblp-dtd-2023-06-28`. Snapshot: `dblp-2026-10-03` (DOI 10.4230/dblp.xml.2026-10-03).

Sources checked on 2026-10-21: https://drops.dagstuhl.de/storage/artifacts/dblp/xml/2023/dblp-2023-06-28.dtd (and its published `.md5`), https://dblp.org/xml/dblp.dtd (rolling, for comparison only), https://dblp.org/xml/CHANGES.txt, https://dblp.org/xml/README.txt, and the first 1 MiB of the pinned release.

## File

- One gzip file, `dblp-YYYY-MM-DD.xml.gz`, which needs an external DTD. The prolog of release `dblp-2026-10-03` is `<?xml version="1.0" encoding="ISO-8859-1"?>` followed by `<!DOCTYPE dblp SYSTEM "dblp-2023-06-28.dtd">`. This is observed in the release bytes; see line 2 of `datasets/samples/dblp/dblp-2026-10-03-head-sample.xml`.
- The system ID is a dated file name, not `dblp.dtd`. The dated DTD is published at https://drops.dagstuhl.de/storage/artifacts/dblp/xml/2023/dblp-2023-06-28.dtd. https://dblp.org/xml/release/dblp-2023-06-28.dtd redirects there with HTTP 301.
  - Facts for the pinned DTD: 13134 bytes; sha256 `03ec35cb34a4227572a0e89da407b06b6e44a6cc23e19cabc3b49b702a5f897d`; md5 `96e4283e71886dec2173718957293648`, which matches the published `.md5`.
  - Its comment says "Date of this DTD file: Jun 28, 2023".
- The rolling https://dblp.org/xml/dblp.dtd is not used. It differs from the dated file only in its date comment ("May 10, 2023"), but its content is not pinned and its name does not match the system ID.
- Non-ASCII characters appear as entity references defined in the DTD (for example `M&eacute;ridan`). A parser that does not load the DTD fails on them.
  - Store the DTD under the same snapshot prefix, using exactly the DOCTYPE system ID as the file name: `s3://${SCHOLARCHAIN_RAW_BUCKET}/dblp/snapshot_date=2026-10-03/dblp-2023-06-28.dtd`.
  - Resolve the system ID against that prefix, never over the network during a job.
  - A parser must read the system ID from the DOCTYPE rather than assume a fixed name. A later release may name a different dated DTD, and `fetch-dblp.sh` refuses a release whose DOCTYPE differs from the pin.
- The synthetic sample declares the same system ID as the real release, so tests exercise the real resolution path.
- Root `<dblp>` holds a flat sequence of record elements.

## Record elements (DTD)

`article`, `inproceedings`, `proceedings`, `book`, `incollection`, `phdthesis`, `mastersthesis`, `www`, `person`, `data`.

Record attributes: `key` (required), `mdate`, `publtype` (NMTOKENS), `cdate`. `article` also has `reviewid` and `rating`.

Field elements (`%field;`): `author`, `editor`, `title`, `booktitle`, `pages`, `year`, `address`, `journal`, `volume`, `number`, `month`, `url`, `ee`, `cdrom`, `cite`, `publisher`, `note`, `crossref`, `isbn`, `series`, `school`, `chapter`, `publnr`, `stream`, `rel`.

- `author` and `editor` have optional attributes `orcid`, `aux`, `label`, `type`, plus `bibtex` on author. Document order is the author sequence.
- `title` may contain inline markup `sub`, `sup`, `i`, `tt`, `ref`.
- `ee` holds electronic-edition URLs, possibly several; `type` may be `oa`. DOIs appear as `https://doi.org/<doi>`.
- `crossref` points to the key of the containing proceedings or book record.
- `rel` (added 2023) links related records; `sort` gives their order.

## Fields ScholarChain uses

| Use | Source |
|---|---|
| work identity | `@key` (opaque string), `ee` DOI |
| work type | element name, `@publtype` |
| author mentions | `author` text in document order, `author/@orcid` |
| venue | `journal` (article) or `booktitle` (inproceedings), `crossref` |
| year | `year` (records without one are rejected with a counter) |
| change detection | `@mdate` |

## Identifier formats

See `datasets/schemas/identifiers.yaml` (`dblp_key`, `dblp_person_name`, `doi`, `orcid`).

- dblp key: slash-separated segments such as `reference/vision/Pont14b`. This is an observed convention; the DTD only says `key CDATA #REQUIRED`. Treat it as an opaque, case-sensitive string.
- Homonyms: a trailing space plus four digits (`Manish Singh 0001`), also an observed convention. The suffix belongs to the name string. Removing it to compare names is allowed, but the suffix must never be used as identity evidence across datasets.

## Observed quirks (from the real sample)

- The first 1 MiB (compressed) of `dblp-2026-10-03.xml.gz` decompresses to 22,224 complete records, and every key starts with `reference/` (element counts: 22,121 incollection, 102 book, 2 proceedings, counting one truncated tail record). Prefix samples are therefore not representative of journals or conferences. The synthetic sample covers those types instead.
- Records with no `author` and no `editor` exist (`reference/vision/X14bd`).
- Records with no DOI exist (`reference/mediated/OkdieG08`).
- Some records have several `ee` values (`reference/cn/NowotnyL14`).
- The same DOI prefix repeats across a whole reference work, for example `10.1007/978-0-387-31439-6_*`.

## Samples

- `datasets/samples/dblp/dblp-2026-10-03-head-sample.xml`: 22 real records, byte-identical to the source. Categories are listed in `.ids.tsv`.
- `datasets/samples/dblp/dblp-synthetic-coauthorship-sample.xml`: SYNTHETIC. Contains article, inproceedings, proceedings, and www records; homonyms; a duplicate author within one record; a 12-author team; a missing year; DOI case variants; and an invalid ORCID marked INVALID-BY-DESIGN.

## Entity-resolution gold-candidate sample (er-sample-v1)

`datasets/samples/er-gold-v1/` holds 46 real `incollection` records chosen by rule `er-sample-v1`
from a 6 MiB range prefix of `dblp-2026-10-03`, with the Crossref and OpenAlex API records for the
same DOIs. The rule, the seed, and the observed counts are in the manifest
(`dblp.subset.er_sample_rule`). The ids file has three columns: `dblp_key`, `doi`, and
`selection_rank_sha256` (SHA-256 of `scholarchain-er-sample-v1|<dblp_key>`). Observed in the
sample: 85 author mentions, 2 with a dblp homonym number, 16 with an initial, 26 `orcid`
attributes. Records are byte-identical to the source and use the same pinned DTD header.

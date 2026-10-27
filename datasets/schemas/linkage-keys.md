# Cross-dataset linkage keys

Owner: dataset-engineer. This file describes which fields can link which datasets and how each field is normalized for comparison. Match features, thresholds, and the gold-set policy belong to entity-resolution-engineer (`modules/entity-resolution/**`) and are not defined here. The order of evidence follows the spec's "Entity linkage policy".

## Work linkage

| Level | Key | dblp | OpenAlex | Crossref | ORCID | OpenCitations |
|---|---|---|---|---|---|---|
| 1 exact ID | DOI | `ee` `https://doi.org/...` | `doi` | `DOI` | work `external-id` with type `doi` | `doi:` in citing/cited (API) or via the OMID index |
| 1 exact ID | OpenAlex work ID | - | `id` | - | - | `openalex:` in citing/cited (API) |
| 1 exact ID | OMID | - | - | - | - | `omid:br/...` |
| 2 exact normalized | title + year + author sequence | `title`, `year`, `author`* | `title`, `publication_year`, `authorships[]` | `title[]`, `issued`, `author[]` | `work:title`, `publication-date` | - |
| 3 blocked probabilistic | venue | `journal` / `booktitle` | `primary_location.source` | `container-title[]` | `journal-title` | - |

## Researcher linkage

| Level | Key | dblp | OpenAlex | Crossref | ORCID |
|---|---|---|---|---|---|
| 1 exact ID | ORCID iD | `author/@orcid` | `authorships[].author.orcid`, authors `orcid` | `author[].ORCID` (+ `authenticated-orcid`) | `common:path` |
| 1 exact ID | OpenAlex author ID | - | `authorships[].author.id` | - | - |
| 3 evidence | name forms | `author` text (homonym suffix `NNNN`) | `display_name`, `raw_author_name` | `given` + `family` | `given-names`, `family-name`, `other-name` |
| 3 evidence | affiliation | - | `institutions[].ror`, `raw_affiliation_strings` | `affiliation[].name`, `id[]` | employment `disambiguated-organization` |
| 3 evidence | coauthors, works | other `author`s of the same record | other authorships | other `author[]` | listed work DOIs |

## Normalization (data contract)

- DOI: follow the `identifiers.yaml` `doi.canonical_form` (identifiers-v2).
  - Strip one resolver prefix. Percent-decode (once, as UTF-8) only the four resolver URL forms `https://doi.org/`, `http://doi.org/`, `https://dx.doi.org/` and `http://dx.doi.org/` (prefix matched folding ASCII A-Z only); a malformed escape or invalid UTF-8 is rejected.
  - Take bare names and the `doi:` label verbatim.
  - Use ASCII digits only and lowercase ASCII A-Z only (the DOI Handbook equivalence rule).
  - Implemented as `doi_normalize` in `datasets/scripts/lib/sc_datasets.py`. domain-engineer owns the production implementation (`Doi.normalize` in `core`), and the two must agree.
  - Local API-lookup cache files are named by `doi_cache_key` (the normalized DOI percent-encoded with only RFC 3986 unreserved characters literal, `/` included in the encoded set; SHA-256 fallback above 200 characters), so distinct DOIs never share a cache entry and variants of one DOI share one.
- ORCID: bare 16-character form with uppercase `X`, validated by the MOD 11-2 check. Reject on failure, never repair.
- OpenAlex ID: strip `https://openalex.org/`; uppercase the entity letter.
- dblp key: verbatim.
- Name strings are never identity keys. A dblp homonym suffix is source-local.

## Worked example (real samples)

DOI `10.1007/978-0-387-31439-6_539` links the following records:

- dblp `reference/vision/Pont14b`: author `Sylvia C. Pont`, orcid `0000-0002-9834-9600`.
- OpenAlex `https://openalex.org/W4239821858`: author `Sylvia Cornelia Pont`, `https://orcid.org/0000-0002-9834-9600`, institution ROR `https://ror.org/02e2c7k09`.
- Crossref: author `given: "S. C.", family: "Pont"`, with no ORCID deposited.

The ORCID agrees between dblp and OpenAlex; that is level-1 evidence. The Crossref name form agrees only at level 3.

## Cross-source overlap in `samples/er-gold-v1`

All 46 works share a DOI across dblp, Crossref, and OpenAlex (the OpenAlex `doi` field is the
`https://doi.org/` form, which `identifiers.yaml` normalizes to the same key). Author lists differ by
source: 85 dblp, 106 Crossref, and 106 OpenAlex mentions, so some authors exist in one source only. A
name-equality count (family name plus first initial, same DOI, two different sources) over the files
gives 83 Crossref-dblp, 108 Crossref-OpenAlex, and 83 dblp-OpenAlex mention pairs. That count is a
sizing aid; it is not the matcher and not a gold label.

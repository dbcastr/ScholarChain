# Dataset license records

Owner: dataset-engineer. Verified 2026-10-21. Quotations are copied verbatim from the cited page. If a page changes, re-verify it and update `datasets/dataset-manifest.yaml` (`license.*`) together with this file.

## dblp: CC0 1.0 (primary), ODC-BY 1.0 (secondary)

- https://dblp.org/xml/README.txt ("dblp - Legal Information, Version of November 22nd, 2019"): "The metadata provided by dblp on its webpages, as well as their XML, JSON, RDF, RIS, BibTeX, and text export formats available at our website, is released under the CC0 1.0 Public Domain Dedication license." and "all metadata is also released under Open Data Commons ODC-BY 1.0 license as a secondary license."
- https://drops.dagstuhl.de/storage/artifacts/dblp/xml/2023/dblp-2023-06-28.dtd, which is the DTD named by the release DOCTYPE: the same CC0 statement in its header comment (re-read 2026-10-21). The rolling https://dblp.org/xml/dblp.dtd carries the same statement.
- https://doi.org/10.4230/dblp.xml.2026-10-03 (release landing page): `"license": "https://creativecommons.org/publicdomain/zero/1.0/legalcode"`.
- Attribution is not required. dblp asks: "we are always happy if you provide a link to us as the source of the data."
- Not verified: https://dblp.org/db/about/copyright.html (bot challenge).

## OpenAlex: CC0 1.0

- https://openalex.s3.amazonaws.com/LICENSE.txt is the full "Creative Commons Legal Code / CC0 1.0 Universal" text, shipped at the root of the snapshot bucket.
- https://help.openalex.org/tutorials/download-the-snapshot/: the snapshot is "free to download", and AWS Open Data covers the transfer fees.

## ORCID Public Data File: CC0 1.0

- https://info.orcid.org/public-data-file-use-policy/: "The Public Data File is available under a Creative Commons CC0 1.0 Universal public domain dedication." and "ORCID does not impose any conditions on access to and use of the Public Data File."
- Requests and obligations on the same page: "Please give attribution to ORCID as the source of the Public Data File and link back to this page."; "Do not modify any data so as to make it false, incomplete, defamatory, or misleading."; "Respect the rights of privacy and publicity of the individuals featured in the Public Data File."
- https://api.figshare.com/v2/articles/30375589: license field `CC0`.
- 2026 file (course-run source since 2026-11-22): https://api.figshare.com/v2/articles/34697766 (checked 2026-11-22) gives title "ORCID Public Data File 2026", published 2026-10-22T08:03:59Z, license "CC0", DOI 10.23640/07243.34697766.v1, and `ORCID_2026_10_summaries.tar.gz` with size 57290954546 and supplied and computed MD5 a55a16fe0b292bda03cc6016546c8984. The use policy above was rechecked on 2026-11-22 (agent-report-17). The extracted records are redacted with orcid-redact-v1 (e-mail entries removed, approved in decision-08); the removal is versioned and counted, so the data is not presented as complete.
- Public API (not used for samples), https://info.orcid.org/public-client-terms-of-service/: grants a "limited license to use any Registry data marked 'public'" and says "you may not make use of the public APIs in connection with any revenue-generating product or service." The terms do not address redistribution, so ScholarChain samples come only from the CC0 data file.

## Crossref: metadata facts, not subject to copyright; Crossref-generated data CC0; abstracts keep their license

- https://www.crossref.org/documentation/retrieve-metadata/: "Almost all of the metadata we hold is reusable without restriction". Licence table: bibliographic metadata including references is "Facts, not subject to copyright", and Crossref-generated data is CC0. "We release any Crossref-generated data, including aggregations, as public domain material." Abstracts: "they retain the license under which they were published."
- https://www.crossref.org/documentation/retrieve-metadata/rest-api/: "No sign-up is required to use the REST API." and "almost none of the metadata is subject to copyright, and you may use it for any purpose."
- The site footer license (CC BY 4.0) covers the website's own content, not the metadata.

## OpenCitations: CC0

- https://opencitations.net/about: "The data held in any of the OpenCitations datasets are available under a Creative Commons public domain dedication (CC0)."
- https://api.figshare.com/v2/articles/24356626 and https://api.figshare.com/v2/articles/24427156: license field `CC0`.

## Semantic Scholar (not selected): ODC-BY 1.0, full download key-gated

- https://api.semanticscholar.org/datasets/v1/release/latest: every dataset README states "This collection is licensed under ODC-BY. (https://opendatacommons.org/licenses/by/1.0/)". The release README says "Downloading the full data requires an API key".

## Synthetic samples

Files labeled SYNTHETIC under `datasets/samples/**` were written by the ScholarChain project and are dedicated under CC0 1.0. They contain no third-party records.

## Samples under `datasets/samples/er-gold-v1` (added 2026-10-24)

No new source or license. Each file keeps the license of its source as recorded above and in its
provenance sidecar: dblp records CC0 1.0 (byte-identical), OpenAlex API works CC0 1.0 (abstracts
removed), Crossref API works "facts, not subject to copyright" (abstracts removed). The human architect
confirms this choice (manifest open question DQ-09).

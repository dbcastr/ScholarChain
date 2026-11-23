# ORCID Public Data File: schema notes

Owner: dataset-engineer. Schema version: `orcid-message-v3.0-summaries-2025`. Snapshot: `ORCID_2025_10` (figshare 30375589, published 2025-10-20).

Sources checked on 2026-10-21: https://info.orcid.org/documentation/integration-guide/working-with-bulk-data/, https://info.orcid.org/public-data-file-use-policy/, https://api.figshare.com/v2/articles/30375589, and ORCID-Source on GitHub (OrcidCheckDigitGenerator.java, OrcidStringUtils.java, OrcidGenerationManager.java).

## Files

| File | Bytes | Published MD5 |
|---|---|---|
| ORCID_2025_10_summaries.tar.gz | 46,328,319,190 | 210edf71f4a2bb44dd33aaa3037b3f17 (supplied) |
| ORCID_2025_10_activities_{0..9,X}.tar.gz | 191,405,674,118 in total | per file in the figshare record |

ScholarChain uses the summaries file only. The tar layout is `ORCID_2025_10_summaries/<last three digits of the iD>/<iD>.xml`, one UTF-8 XML document per record with root `record:record`. Because a gzip stream decodes from the start, a prefix read gives complete members; fetch-orcid.sh `--sample` relies on this.

Course runs (subset-v2) use the 2026 file: `ORCID_2026_10_summaries.tar.gz`, figshare 34697766, published 2026-10-22, 57,290,954,546 bytes, MD5 a55a16fe0b292bda03cc6016546c8984. Its first 16 KiB (read on 2026-11-22) showed the same layout, `ORCID_2026_10_summaries/<last3>/<iD>.xml`, with a PAX header before each member and members not sorted within a directory. A public e-mail entry there is an outer `<email:email visibility=...>` element that wraps the address in an inner `<email:email>`. `fetch-orcid.sh --extract-ids` keeps only the collected iDs in one streaming pass and applies orcid-redact-v1, which removes each outer entry, inner element included, before upload.

## Elements used

- `common:orcid-identifier/common:path`: the iD. `common:uri` is `https://orcid.org/<iD>`.
- `person:person/person:name/personal-details:given-names`, `family-name`, `credit-name`: these can be absent when the name is not public.
- `other-name:other-names/other-name:other-name/other-name:content`: name variants.
- `activities:employments` and `activities:educations`: `common:organization/common:name`, `common:address`, and `common:disambiguated-organization` (identifier and `disambiguation-source`; values observed in the samples are `RINGGOLD` and `ROR`).
- `activities:works/activities:group/work:work-summary`: `work:title/common:title`, `work:type`, `common:publication-date`, and `common:external-ids/common:external-id` (`external-id-type` such as `doi`, `external-id-value`, `external-id-normalized`, `external-id-relationship`).
- `history:*` records claim and verification status and dates.

Not used, and dropped at parse time for privacy: `email:emails/email:email`, `address:addresses`, `researcher-url:researcher-urls`, and `keyword:keywords`.

## ORCID iD rule (verified)

- Regex `(\d{4}-){3}\d{3}[\dX]`, from ORCID-Source `OrcidStringUtils.ORCID_STRING`.
- The check character is ISO/IEC 7064 MOD 11-2 over the first 15 digits, from ORCID-Source `OrcidCheckDigitGenerator.generateCheckDigit`. The algorithm is in `datasets/schemas/identifiers.yaml`. A remainder that maps to 10 is written `X`.
- Display and links use `https://orcid.org/<iD>` (ORCID display guidelines).

## Synthetic iD range (assumption)

ORCID-Source `OrcidGenerationManager` generates base numbers in `[15000000, 35000000]` and `[900000000000, 900100000000]`, which format to `0000-0001-5xxx...` through `0000-0003-5xxx...` and `0000-0009-...`. The synthetic samples use bases 1 to 4 (`0000-0000-0000-001X`, `-0028`, `-0036`, and the invalid-by-design `-0045`, whose valid form would be `-0044`). These are below both ranges. That no real person holds them is an inference from the generator code, not an ORCID statement.

## Observed quirks

- Every record has an `email:emails` container. Actual `email:email` entries appeared in 4 of the first 181 records. The sampler excludes those records entirely and the validator rejects them.
- Some records have no public name. `0000-0001-5148-9000` has no `person:name` element.
- Locked records appear as `error:error` documents instead of `record:record`: `error:response-code` 409, `error:error-code` 9018, and `developer-message` "The ORCID record is locked and cannot be edited. ORCID https://orcid.org/<iD>". 3 of the first 181 members are like this, including `0000-0001-5029-1000`.
- Records range from about 2 KB to over 200 KB, depending on how many works they list.

## Samples

- `summaries-2025/*.xml`: 6 real records, byte-identical tar members from the first 512 KiB, chosen by feature (employment and works, education only, other names, external identifier, locked-record error document, name not public). Each has a `.provenance.yaml`.
- `synthetic/0000-0000-0000-001X.xml`: SYNTHETIC record for the fictitious dblp author `Ilsa Varnquist 0001`.

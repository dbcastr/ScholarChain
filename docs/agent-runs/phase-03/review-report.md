# Phase 03 review report: code-reviewer, round 1 (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 03 read-only adversarial review of the uncommitted datasets/** and modules/core/** changes, against the spec's "Phase 3" work order and gate (docs/agent-runs/phase-03/prompt.md, agent-report-dataset.md, agent-report-domain.md).
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN: git status, git diff --stat, ls, find, wc, cat, head, grep, `bash -n` on all 10 dataset shell scripts (all OK), `python3 -m json.tool` on work-v1.json. I read every new core main and test source, the wire fixtures, the config example, the oracle, the manifest, license records, identifiers.yaml, dblp.md, all fetch scripts, common.sh, make-samples.sh, validate-datasets.sh, the relevant parts of sc_datasets.py, and the sample sidecars.

TEST RESULTS: not run. The reviewer's read-only allowlist does not include `sbt` or `datasets/scripts/validate-datasets.sh`. The only evidence that they pass is the two agent reports: `sbt check` exit 0 with 124/124 on core and on core2_12, and validate-datasets OK with 27/27 self-tests. I did not observe either run myself. test-engineer or the orchestrator should replay both and archive the output.

VALIDATION RESULTS (gate items):
1. Provenance: 16 data records carry `Provenance` and are rejected when it is null or empty (Checks.record plus Provenance.check). AnswerResponse carries AnswerProvenance: graphRunId, plannerVersion, promptVersions, modelIds, answerHash. EvidenceBundle carries graphRunId and builderVersion, and every item carries full Provenance. RunManifest is the provenance root. I accept this audit-provenance approach for runtime records against the CLAUDE.md "rejected, not defaulted" rule, because absence is rejected rather than defaulted. QueryPlan is the weak spot (finding 9).
2. Wire freezing: `WireContractSuite.frozen` asserts `CoreJson.encode(record) == Right(<exact file bytes>)` and a decode round-trip, for all 18 versioned records. A field rename changes a key, a reorder changes macroRW output order, and an enum string change changes the bytes; the enum lists are also frozen explicitly. Any of these would fail the suite. Unknown keys, absent optional keys, and nulls are rejected.
3. Manifest validation: the validator logic was reviewed, and the 35 required fields, the S3 prefix pattern, the sha256/TBD rule and the secret/email scan are present. I did not run it (allowlist).
4. Bounded fetches: all five fetch-*.sh scripts default to `MODE=metadata`. Every `--full` path calls `sc_require_full_optin`, which prints the expected size and exits 3 without `--confirm-full-download`. Sample paths are byte-capped: Range requests up to 8 MiB, OpenAlex parts up to `--max-part-bytes` (default 256 KiB), API lookups at most 200.
5. Pair and time-window tests: they exist (ValidationSuite:194-286, StableIdContractSuite:148-182, ConfigSuite:146-155) and use code-specific assertions that would fail if the behavior broke. Not run by me.
6. Licenses, identifiers and sources: internally consistent, with no placeholder that imitates a real value. Checks I did:
   - The OpenAlex per-entity bytes sum exactly to `full_command_selection_bytes` (749,992,351,931).
   - The dblp ETag "41fcb729-65d1396c59225" decodes to exactly the recorded Content-Length (1,107,081,001) and to Mon 2026-10-05 08:22:55 GMT, matching the recorded Last-Modified.
   - The ORCID sample iDs pass MOD 11-2, and the tar paths `<last 3 digits>/` are consistent with the stated archive layout.
   - Synthetic files are labeled SYNTHETIC, use the 10.5555 test prefix, and use sub-range ORCIDs.
   - There are no email elements or addresses in any sample. The only person-level address is `address:country BR`, which is not contact data.
   - Real ORCID samples come from the CC0 data file, not the API, and are byte-identical tar members. That is justified.
   - Not verifiable offline: the upstream URLs, MD5s and infohash.
   - One source claim is contradicted by the repository's own real data (finding 1).

Other review items:
- Ownership: clean. `git diff` on tracked files is empty, and untracked files sit only under datasets/**, modules/core/** and docs/agent-runs/phase-03/.
- Secrets: none. There are no credential-shaped strings, and only variable names appear.
- Stable IDs: they match the spec's six principles. The same sources compile for Scala 3 and 2.12, and there is an independent Python oracle.
- IdOrdering: correct code-point ordering, consistent with Hadoop Text, Spark UTF8String and Python str.
- ORCID MOD 11-2: correct (also hand-checked against 0000-0002-1825-0097).
- Config: no hardcoded buckets, endpoints, model IDs, account IDs, windows or bridge parameters in main sources, and errors name keys and variables but never values (tested at ConfigSuite:93-99). There is a partial-placeholder loophole (finding 4).

VERDICT: REQUEST_CHANGES (one unresolved major finding)

FINDINGS: severity | file:line | failure input | expected impact | owning agent

1. major | datasets/dataset-manifest.yaml:120,128,131,159; datasets/schemas/dblp.md:3,9; datasets/scripts/fetch-dblp.sh:47,52
   - Failure input: the real pinned release declares `<!DOCTYPE dblp SYSTEM "dblp-2023-06-28.dtd">`. This header is copied verbatim by dblp-select (sc_datasets.py:171-175) into datasets/samples/dblp/dblp-2026-10-03-head-sample.xml:2.
   - What the docs claim: dblp.md:9 says the prolog is `SYSTEM "dblp.dtd"`. The manifest pins the schema to the rolling https://dblp.org/xml/dblp.dtd ("Date of this DTD file: May 10, 2023") under schema_version `dblp-dtd-2023-05-10`, and stores it as the object `dblp.dtd`.
   - Impact: a Hadoop parser that resolves the system ID locally ("resolve it locally, never over the network", dblp.md:10) will not find `dblp-2023-06-28.dtd` under the raw prefix. It will then fail on entity references such as `&uuml;` and lose or reject records with non-ASCII names.
   - Further impact: the DTD is fetched from an unpinned rolling URL, so the "schema version" is not the snapshot's own declared DTD. The synthetic sample uses `dblp.dtd`, so the tests would pass while real data breaks.
   - Fix: fetch and pin the DTD named by the snapshot's DOCTYPE, record its sha256 and source, store it under that name, and correct dblp.md and schema_version.

2. minor | modules/core/src/main/scala/scholarchain/core/ids/ExternalIdentifiers.scala:37,41 (used by StableIds.scala:86,154)
   - Failure input: `WorkId.fromDoi("10.5555/a%2541")` returns `doi:10.5555/a%41`. Then `WorkId.isValid("doi:10.5555/a%41")` is false, because isCanonical decodes again to `a`+`A` and folds to `aa`.
   - Impact: a WorkRecord built with core's own normalizer is rejected by core's validator (MALFORMED_ID), so that work is lost.
   - A related problem: bare DOIs (no URL prefix) are percent-decoded too, so a literal `%xx` in a DOI name is altered.
   - Fix: make normalization idempotent, for example by decoding only URL-form inputs, or by rejecting a decoded result that still contains `%`. Add a fixed-point test.
   - Owner: domain-engineer.

3. minor | datasets/scripts/lib/sc_datasets.py:94-107; datasets/schemas/identifiers.yaml:45
   - Failure input: `doi_normalize("10.5555/a%zz")` returns `10.5555/a%zz` (valid in Python), while core returns None. `10.١٢٣٤/x` with Arabic-Indic digits is accepted by Python's Unicode `\d` and rejected by core's ASCII grammar.
   - Impact: the dataset gate accepts identifiers that Hadoop and core reject. Linkage DOI lists diverge (dblp-dois feeds the Crossref, OpenAlex and OpenCitations lookups). identifiers.yaml does not state its regex dialect (ASCII versus Unicode `\d`/`\S`).
   - Fix: align with core (reject malformed escapes and invalid UTF-8, use ASCII digits) and state the dialect in identifiers.yaml.
   - Owner: dataset-engineer.

4. minor | modules/core/src/main/scala/scholarchain/core/config/ConfigLoader.scala:153,186-199
   - Failure input: `storage.rawBucket: "scholarchain-raw-${SCHOLARCHAIN_ENVIRONMENT}"` passes `envString`, because any embedded placeholder sets fromEnvironment=true.
   - Impact: a hardcoded bucket stem passes the "never hardcode buckets" guard.
   - Fix: have envString require the whole scalar to be a single placeholder, and add a test.
   - Owner: domain-engineer.

5. minor | modules/core/src/main/scala/scholarchain/core/model/Bibliographic.scala:76,178 (and the other record validators)
   - Failure input: `WorkRecord(source = dblp, provenance.sources = [SourceSnapshot(crossref, …)])` validates cleanly.
   - Impact: a record's provenance can name a dataset other than its own source, so it cannot be located to its source dataset record (spec "Research graph model": provenance must locate the source record).
   - Fix: require `provenance.sources` to contain the record's `source` for source-parsed records (WorkRecord, AuthorMention).
   - Owner: domain-engineer.

6. minor | modules/core/src/main/scala/scholarchain/core/model/Runtime.scala:471-515 (RunId canonicalization at StableIds.scala:532-533)
   - Failure input: a RunManifest whose datasetSnapshots or inputRunIds are reordered or duplicated validates, and yields the same runId as the canonical manifest.
   - Impact: two different manifest byte strings share one content-addressed run ID. Conditional DynamoDB audit writes keyed by runId would see conflicting bodies. Provenance.sources ordering is also not enforced (Provenance.scala:47-110), so equal records can serialize differently.
   - Fix: the validator should require canonical, distinct order (as `create` produces).
   - Owner: domain-engineer.

7. minor | modules/core/src/main/scala/scholarchain/core/ids/StableIds.scala:190; test StableIdContractSuite.scala:110-116
   - Failure input: a dblp-anchored cluster `{mention:dblp:…#2}` gains `mention:crossref:10.x/y#1`. Because "crossref" < "dblp" under IdOrdering, the anchor changes and so does the sc-researcher ID.
   - Impact: when Crossref, a required source, enriches a cluster, every non-ORCID researcher ID changes, along with every coauthor edge, metric key and evidence ID that depends on it. The "depends only on the anchor" test grows the cluster only with mentions that sort after dblp, which hides this.
   - Fix: decide and document the anchor policy (for example, prefer dblp mentions, or anchor per source priority) and add a test where a smaller-sorting mention joins.
   - Owner: domain-engineer. The policy choice is for entity-resolution-engineer or a human decision.

8. minor | datasets/scripts/fetch-opencitations.sh:81
   - Failure input: a SICI DOI such as `10.1002/(sici)1097-4571(199806)49:8<693::aid-asi4>3.0.co;2-0`, or any DOI containing `#` or `?`, is put into the URL unencoded. Crossref and OpenAlex do encode it (fetch-crossref.sh:70, fetch-openalex.sh:126).
   - Impact: the request is wrong or truncated, so citation edges are silently missed or the wrong resource is cached under the DOI's file name.
   - Owner: dataset-engineer.

9. minor | modules/core/src/main/scala/scholarchain/core/model/Runtime.scala:185-200
   - Failure input: a QueryPlan produced by an LLM planner (spec Phase 9 QueryPlannerAgent "parse the question") carries only queryId and plannerVersion: no model ID, no prompt version, no question hash.
   - Impact: a stored plan, a model output, cannot be traced to the model and prompt that produced it. That conflicts with "every model output is schema-validated" plus versioned prompts and models.
   - Fix: add optional modelId and promptVersion fields, set together, or record an explicit audit-provenance justification.
   - Owner: domain-engineer.

10. minor | modules/core/src/main/scala/scholarchain/core/model/Graph.scala:276-278
   - Failure input: `MatchDecision(entityKind = RESEARCHER, targetId = "x")` or `"openalex:A123"` validates. Only nonBlank is checked.
   - Impact: the "malformed stable IDs" rule is not applied to researcher match targets, so ER can emit decisions pointing at non-IDs.
   - Fix: constrain targetId to ResearcherId or AuthorMentionId (whatever the ER contract intends).
   - Owner: domain-engineer, after confirming with entity-resolution-engineer.

ASSUMPTIONS:
- Upstream facts (URLs, MD5s, figshare IDs, the Crossref infohash, license quotations) could not be fetched by the reviewer. I judged them only for internal consistency and plausibility, and none failed.
- The sample DOCTYPE line is real source text, because dblp-select copies the header verbatim.

RISKS:
- Two dblp records sharing one DOI get the same workId. PublicationTeam and CoauthorPairCandidate carry only workId, not sourceRecordId, so Spark could double-count joint publications unless Hadoop deduplicates per workId. Route to hadoop-engineer and spark-engineer for Phase 4/6 design.
- Work IDs change when a dblp-only work later gains a DOI (acknowledged in the domain report).
- RunId is content-addressed: re-running identical inputs without bumping `attempt` reuses the run ID and output prefix.
- The `sbt check` and dataset-gate results are unobserved by the reviewer.

MANUAL ACTION REQUIRED:
- Replay `sbt check` and `datasets/scripts/validate-datasets.sh` (offline) and archive the exact output in docs/agent-runs/phase-03/.
- Human decisions already raised by the agents: openalex:A as a researcher ID, the work-ID preference order, and DQ-01 to DQ-08.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: the orchestrator routes finding 1 (major) and findings 3 and 8 to dataset-engineer, and findings 2, 4, 5, 6, 7, 9 and 10 to domain-engineer (7 and 10 after confirming with entity-resolution-engineer). Then code-reviewer re-reviews, test-engineer replays `sbt check` and the dataset gate, and the human ratifies.

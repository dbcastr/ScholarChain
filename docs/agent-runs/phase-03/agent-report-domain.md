# Phase 03 agent report: domain-engineer (verbatim)

STATUS: COMPLETE
OWNER: domain-engineer
WORK ORDER: Phase 03, domain-engineer part. Domain records, stable IDs, enums, configuration loader, serialization and schema-version tests, frozen JSON wire examples, validation. Territory: modules/core/** only.

Summary: the work is done and `sbt check` passes. Both `core` (Scala 3.3.8) and `core2_12` (Scala 2.12.18) build from the same sources, and all 124 tests pass on each. The JSON written by the two compilers is byte-identical. The stable-ID hashes match a separate Python oracle. No build change and no new dependency were needed: hashing uses the JDK (MessageDigest SHA-256), JSON uses uPickle, and the config reader uses only the JDK.

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/core/):
Main sources, src/main/scala/scholarchain/core/:
- ids/Hashing.scala: preimage encoding, SHA-256, ContentHash
- ids/ExternalIdentifiers.scala: Doi, Orcid, OpenAlexId/OpenAlexEntity, DblpKey, Omid, Ror
- ids/StableIds.scala: IdOrdering, VersionLabel, GitSha, WorkId, ResearcherId, AuthorMentionId, VenueId, InstitutionId, TopicId, DatasetSnapshotId, SnapshotDate, CoauthorPair, CoauthorEdgeId, GraphEdgeId, ChunkId, EvidenceId, EvidenceBundleId, RunId, QueryId, ClaimId
- model/Enums.scala: the enums (listed below)
- model/Provenance.scala: SourceSnapshot, Provenance, TimeWindow
- model/Bibliographic.scala: AuthorMention, WorkRecord, CanonicalResearcher, AuthorshipRecord, PublicationTeam, CoauthorPairCandidate, Venue, Institution, Topic
- model/Graph.scala: CoauthorEdge, ResearcherMetrics, MatchDecision, GraphNode, GraphEdge
- model/Runtime.scala: EvidenceItem, EvidenceBundle, QueryBounds, QueryPlan, AnswerClaim, AnswerProvenance, AnswerResponse, RunManifest
- json/CoreJson.scala: CoreJson.decode/encode, CodecError, MapCodecs (map keys written in sorted order)
- validation/Validation.scala: Violation, ViolationCode, Validator, NullScan, Checks
- config/ConfigYaml.scala: strict YAML-subset reader
- config/ConfigLoader.scala: ConfigLoader, ConfigDocument
- config/ScholarChainConfig.scala: typed config sections

Tests, src/test/scala/scholarchain/core/:
- Fixtures.scala, TestResources.scala
- ids/HashingContractSuite.scala, ids/ExternalIdentifierSuite.scala, ids/StableIdContractSuite.scala
- json/WireContractSuite.scala
- validation/ValidationSuite.scala
- config/ConfigSuite.scala

Test resources, src/test/resources/scholarchain/core/:
- wire/<schemaVersion>.json: 18 frozen wire examples
- config/scholarchain-config-v1.example.yaml
- stable-id-oracle.py: separate Python version of the ID formulas (run with `python3 -I`)

FILES MODIFIED: none outside modules/core. The build-engineer's empty .gitkeep files in modules/core/src/{main,test}/scala were left in place.

COMMANDS RUN:
- `sbt --client "core/compile; core2_12/compile"`, run repeatedly during development, passing at the end.
- `sbt --client "core/test; core2_12/test"`: Passed 124/124 on each.
- `python3 -I stable-id-oracle.py`: produced the known-answer vectors.
- `sbt --client core/scalafmtAll`
- `sbt --client check`: exit 0.
- A temporary test printed fixture JSON so I could review it before freezing. It was deleted with a non-recursive `rm`. My first attempt used `rm -r`, which the guard blocked, so I did not retry that form.

TEST RESULTS (sbt check output, with per-test lines removed):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 8 Scala sources (/home/daniel/Projects/ScholarChain/.sbt/matrix/core2_12)...
[info] scalafmt: Checking 13 Scala sources (/home/daniel/Projects/ScholarChain/.sbt/matrix/core2_12)...
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
Test run scholarchain.core.ids.HashingContractSuite finished: 0 failed, 0 ignored, 8 total   (x2: Scala 3 and 2.12)
Test run scholarchain.core.ids.ExternalIdentifierSuite finished: 0 failed, 0 ignored, 12 total (x2)
Test run scholarchain.core.config.ConfigSuite finished: 0 failed, 0 ignored, 18 total (x2)
Test run scholarchain.core.ids.StableIdContractSuite finished: 0 failed, 0 ignored, 21 total (x2)
Test run scholarchain.core.validation.ValidationSuite finished: 0 failed, 0 ignored, 30 total (x2)
Test run scholarchain.core.json.WireContractSuite finished: 0 failed, 0 ignored, 35 total (x2)
[info] Passed: Total 124, Failed 0, Errors 0, Passed 124
[info] Passed: Total 124, Failed 0, Errors 0, Passed 124
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 4 s
```

VALIDATION RESULTS (each rule has negative tests that check the exact violation code):
- **Missing provenance (MISSING_PROVENANCE).** Rejected when provenance is null or absent, and on all 16 record types that carry it. Also rejected when it has no sources, no or blank source record IDs, a bad runId, no producer, or a bad producerVersion. Provenance nested in author mentions is checked too. AnswerProvenance needs graphRunId, plannerVersion, promptVersions, modelIds and answerHash.
- **Confidence (CONFIDENCE_OUT_OF_RANGE, NON_FINITE_NUMBER).** Must be in [0,1]. NaN and Infinity are rejected separately.
- **Schema versions (UNSUPPORTED_SCHEMA_VERSION).** Checked before the typed read, so a v2 record with new fields is reported as unsupported rather than malformed. Nested schema versions are checked too.
- **Stable IDs (MALFORMED_ID, ID_MISMATCH).** Malformed IDs are rejected. Each ID is recomputed from its formula and must match: mention, coauthor edge, graph edge, evidence, bundle, run ID, and the work ID preference rule.
- **Pair order (UNORDERED_PAIR, SELF_PAIR).** Applies to CoauthorEdge, CoauthorPairCandidate and undirected GraphEdge.
- **Time windows (INVALID_TIME_WINDOW).** A window with start year > end year is rejected in edges, metrics, query plans, evidence, COAUTHORED_WITH properties and config windows. Collaboration years must also fall inside the edge window.
- **Other invariants:**
  - Metrics: A_r = T_r/P_r and T_r >= C_r.
  - A claim may only cite evidence that is in the answer.
  - Graph evidence and semantic evidence must sit in their own lists (MISPLACED_EVIDENCE).
  - Query plans are checked against configured bounds (BOUND_EXCEEDED).
- **Strict decoding.** Unknown keys, missing keys, an absent optional key (null must be written explicitly), unknown enum values, and JSON null in a required field (NULL_FIELD) are all rejected.

CONTRACT CHANGES AND AFFECTED CONSUMERS (this is the first version of the contract):

**Schema versions.** Each record type supports exactly one version:
- work-v1, author-mention-v1, canonical-researcher-v1, authorship-v1
- publication-team-v1, coauthor-pair-candidate-v1, coauthor-edge-v1, researcher-metrics-v1
- venue-v1, institution-v1, topic-v1, match-decision-v1
- graph-node-v1, graph-edge-v1, evidence-v1, evidence-bundle-v1
- query-plan-v1, answer-response-v1, run-manifest-v1
- Config files: scholarchain-config-v1.

AnswerClaim has no version of its own; it is covered by answer-response-v1.

**Enums.** Wire strings are frozen in tests:
- SourceType: dblp, openalex, orcid, crossref, opencitations
- MatchOutcome: ACCEPTED, REJECTED, UNRESOLVED, CONFLICT
- MatchEntityKind: RESEARCHER, WORK
- EvidenceType: 6 deterministic graph types and 5 semantic types
- CollaborationMetric: 8 values
- QueryOperation: 11 values (the Phase 9 list)
- VerificationStatus: VERIFIED, PARTIALLY_SUPPORTED, UNSUPPORTED, CONFLICTING
- GraphNodeType: the 8 required node classes
- GraphEdgeType: the 8 required edge classes; COAUTHORED_WITH is undirected

**Stable ID formulas, byte-exact.**

Preimage encoding:
- Each field is written as `<decimal UTF-8 byte length>:<UTF-8 bytes>`, with no separators between fields.
- The first field is a versioned domain tag.
- A sequence is written as a count field followed by one field per element. An Option is a sequence of 0 or 1 elements.
- Integers are plain decimal ASCII.
- The digest is SHA-256 in lowercase hex (64 characters).

Ordering: IdOrdering compares by Unicode code point, which is the same as unsigned UTF-8 byte order. This is not `String.compareTo`; a test covers the difference with characters outside the Basic Multilingual Plane.

Content hash: `sha256:<hex>` of the exact UTF-8 text.

The formulas:
- **Work ID.** One of `doi:<canonical DOI>`, `dblp:<key>`, `openalex:W<n>`, `omid:br/<n>`. Preference order is DOI, then dblp key, then OpenAlex, then OMID. A supplied identifier that is invalid is an error; the code does not fall back to the next one. The fallback ID is `sc-work:<policyVersion>:` + H("scholarchain:work:v1", policyVersion, normalizedTitle, opt(year), seq(normalizedAuthorNames)).
- **Researcher ID.** `orcid:<iD>` when the ORCID checksum is valid. Otherwise `sc-researcher:<policyVersion>:` + H("scholarchain:researcher:v1", policyVersion, anchorMentionId), where the anchor is the smallest member mention ID under IdOrdering.
- **Mention ID.** `mention:<sourceType>:<sourceRecordId>#<1-based position>`.
- **Coauthor edge ID.** `coauthor-` + H("scholarchain:coauthor-edge:v1", a, b, windowStart, windowEnd, policyVersion), with a < b.
- **Graph edge ID.** `edge-` + H("scholarchain:graph-edge:v1", edgeType, e1, e2, policyVersion, seq(sorted distinct sourceEvidence)). Endpoints are put in order only for undirected types.
- **Chunk or profile ID.** `chunk-` + H("scholarchain:chunk:v1", entityId, sourceVersion, documentType, opt(ordinal), textHash).
- **Evidence ID.** `ev-` + H("scholarchain:evidence:v1", evidenceType, referenceId, runId).
- **Bundle ID.** `bundle-` + H("scholarchain:evidence-bundle:v1", queryId, seq(sorted distinct evidenceIds)).
- **Run ID.** `run-` + H("scholarchain:run:v1", pipelineStage, codeVersion (40-hex Git SHA), configHash, seq(sorted "source/snapshot"), seq(sorted inputRunIds), seq(sorted param keys), seq(values in key order), attempt). It is a content address of the RunManifest and uses no clock. `attempt` keeps deliberate re-runs distinct.

Known-answer example: CoauthorEdgeId(orcid:0000-0000-0000-001X, orcid:0000-0000-0000-0028, 2015, 2026, coauthor-graph-v1) = coauthor-57dac54bf83f092430550c0a977045bdea21c3a6ee97b849c28a12165e1dfcb8. The result is the same whichever order the two IDs are passed in.

**Pair rule.** CoauthorPair.canonical(x, y) returns (min, max) under IdOrdering, or None for a self-pair, which is dropped. Before identity resolution, pair candidates are ordered by mention ID. Mention IDs compare as text, so `#10` sorts before `#2`. Positions are carried explicitly on each side.

**Configuration precedence.**
1. The file is the explicit path argument, otherwise the path in `SCHOLARCHAIN_CONFIG_FILE`. There is no default file and no classpath fallback.
2. Values come from the file, except that every `${SCHOLARCHAIN_...}` placeholder is replaced by that environment variable. An unset or empty variable is an error. Placeholders have no defaults.
3. Nothing else can override a value.

Rules the typed readers enforce:
- These keys must be written as placeholders, and a literal value is rejected: application.environment, application.region, application.awsAccountId, storage.*Bucket, neptune.endpoint, s3Vectors.vectorBucket, models.*.
- Every key is required; none has a default.
- Error messages name the key and the variable, never the value.
- ConfigDocument.canonicalHash gives a sha256 of the resolved config for RunManifest.configHash.

Naming: I settled on the `SCHOLARCHAIN_` prefix. This matches the manifest's SCHOLARCHAIN_RAW_BUCKET; the spec's RAW_BUCKET is rejected. Recommended names: SCHOLARCHAIN_ENVIRONMENT, _AWS_REGION, _AWS_ACCOUNT_ID, _RAW_BUCKET, _CURATED_BUCKET, _GRAPH_BUCKET, _RAG_BUCKET, _NEPTUNE_ENDPOINT, _VECTOR_BUCKET, _EMBEDDING_MODEL_ID, _SYNTHESIS_MODEL_ID, _VERIFICATION_MODEL_ID.

Typed sections: application, storage, neptune, s3Vectors, entityResolution (reject <= llmBandMin <= llmBandMax <= accept), graph (policyVersion, windows "YYYY-YYYY", maxRepresentativeWorkIds, bridge and community each as {name, version, parameters}), retrieval (.bounds gives QueryBounds), models, operations.

**Sample serialized records.** These are frozen; the full set is in src/test/resources/scholarchain/core/wire/.

coauthor-edge-v1:
```json
{"schemaVersion":"coauthor-edge-v1","edgeId":"coauthor-57dac54bf83f092430550c0a977045bdea21c3a6ee97b849c28a12165e1dfcb8","researcherA":"orcid:0000-0000-0000-001X","researcherB":"orcid:0000-0000-0000-0028","windowStartYear":2015,"windowEndYear":2026,"policyVersion":"coauthor-graph-v1","jointPublicationCount":2,"firstCollaborationYear":2021,"lastCollaborationYear":2022,"representativeWorkIds":["doi:10.5555/scholarchain-synthetic.0001","doi:10.5555/scholarchain-synthetic.0002"],"supportingWorkIdsRef":null,"provenance":{"sources":[{"source":"dblp","snapshot":"2026-10-03"},{"source":"openalex","snapshot":"2026-10-14"}],"sourceRecordIds":["doi:10.5555/scholarchain-synthetic.0001","doi:10.5555/scholarchain-synthetic.0002"],"runId":"run-4681bc852c6de2aa809f72084d95d973eb17626090b523defa22c9cecddf1115","producer":"spark.coauthor-graph","producerVersion":"coauthor-graph-v1","contentHash":null}}
```
match-decision-v1 (provenance omitted here; it is present in the file):
```json
{"schemaVersion":"match-decision-v1","entityKind":"RESEARCHER","sourceId":"mention:dblp:journals/scholarchain-synthetic/VarnquistQO21#2","targetId":"sc-researcher:er-v1:abab...ab","features":{"coauthorOverlap":0.5,"nameSimilarity":0.92,"yearDistance":1},"rulesFired":["BLOCK_NAME_INITIALS","COAUTHOR_OVERLAP"],"decision":"UNRESOLVED","confidence":0.71,"reasonCodes":["NO_EXACT_IDENTIFIER","AMBIGUOUS_NAME"],"policyVersion":"er-v1","modelVersion":null,"promptVersion":null,"decidedAt":"2026-10-21T12:00:00Z","runId":"run-4681bc85...","provenance":{...}}
```
run-manifest-v1:
```json
{"schemaVersion":"run-manifest-v1","runId":"run-4681bc852c6de2aa809f72084d95d973eb17626090b523defa22c9cecddf1115","pipelineStage":"hadoop.dblp-extract","codeVersion":"0123456789abcdef0123456789abcdef01234567","configHash":"sha256:b79606fb3afea5bd1609ed40b622142f1c98125abcfe89a76a661b0e8e343910","datasetSnapshots":[{"source":"dblp","snapshot":"2026-10-03"},{"source":"openalex","snapshot":"2026-10-14"}],"inputRunIds":[],"parameters":{"maxTeamSize":"500","partitions":"64"},"attempt":1}
```

**Affected consumers.**
- **hadoop:** WorkRecord, AuthorMention, PublicationTeam, CoauthorPairCandidate, AuthorshipRecord, Provenance, RunManifest/RunId, WorkId, AuthorMentionId, Doi, Orcid, OpenAlexId.
- **entityResolution:** MatchDecision, CanonicalResearcher, ResearcherId.forCluster, EntityResolutionConfig.
- **sparkAnalytics** (via core2_12): CoauthorEdge, CoauthorEdgeId, ResearcherMetrics, GraphNode, GraphEdge, GraphEdgeId, Venue, Institution, Topic, GraphConfig.
- **storage:** CoreJson codecs for every record; StorageConfig, NeptuneConfig, S3VectorsConfig.
- **rag:** EvidenceItem, EvidenceBundle, QueryPlan with checkBounds, AnswerClaim, AnswerResponse, ChunkId, EvidenceId, RetrievalConfig, ModelsConfig.
- **services:** AnswerResponse, QueryId, OperationsConfig. The REST shapes in the spec must be mapped onto these.
- **dataset-engineer:** the SCHOLARCHAIN_ naming scheme.
- **test-engineer:** can reuse the wire example files and the oracle.

ASSUMPTIONS:
- OpenAlex author IDs are not accepted as researcher IDs, following datasets/schemas/linkage-keys.md ("candidate evidence"). The spec's API example uses "openalex:A123", so the two disagree.
- The dblp key sits second in the work-ID preference order, after DOI. linkage-keys.md does not place it. One consequence: a dblp work that later gains a DOI gets a new work ID.
- WorkRecord has no arxivId field because arXiv is not a selected source. I added dblpKey, openAlexWorkId and omid instead.
- core does not normalize titles or names. The fallback sc-work ID hashes whatever normalized text the producer supplies.
- Runtime records (QueryPlan, AnswerClaim, AnswerResponse, EvidenceBundle) carry audit provenance (run IDs, versions, evidence IDs) instead of dataset Provenance.
- Doubles with whole values are written without a fraction, for example `"weightedDegree":6`. This is frozen.

RISKS:
- The config reader is a hand-written YAML subset that rejects anything it does not support. The alternative is a library such as Typesafe Config, which needs a build change by build-engineer. A sequence must be indented under its key.
- My DOI normalization is stricter than the dataset scripts' Python `doi_normalize`. It rejects malformed or invalid-UTF-8 percent escapes, where Python substitutes U+FFFD. It also uses ASCII-only digits and checks for Unicode whitespace. Records that the dataset validator accepts could therefore be rejected by core.
- MatchDecision.decidedAt is a wall-clock field. It is never an input to any ID, but it means reruns are equal in content rather than byte-identical.
- A researcher cluster ID changes if its anchor mention leaves the cluster.
- Phase 4 mentions "MatchCandidate records". They are not in this work order, so core does not define them.

MANUAL ACTION REQUIRED:
- Decide who owns deployment configuration value files and where they live (for example a `config/` directory, which is currently unowned). Only the test example exists so far.
- Rule on whether openalex:A IDs may ever be canonical researcher IDs (decision for the human or entity-resolution-engineer).
- Confirm the work-ID preference order.
- Ask dataset-engineer to align the Python DOI normalizer, or to accept that core is stricter.
- Ask dataset-engineer to use the SCHOLARCHAIN_ variable names if the manifest refers to any beyond SCHOLARCHAIN_RAW_BUCKET.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests, sbt check, code review, human ratification

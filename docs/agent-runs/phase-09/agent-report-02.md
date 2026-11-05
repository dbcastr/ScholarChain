# Phase 09 agent report 02: domain-engineer (core prerequisites)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: Phase 09 prerequisite for domain-engineer (modules/core/** only): (1) the `ragRuntime` config section with the cross-field rule, (2) `QueryAuditRecord` query-audit-v1, (3) AnswerProvenance allows empty modelIds for a no-model abstention, (4) the frozen `name-key-v1` formula. Source: docs/agent-runs/phase-09/agent-report-01.md, "BLOCKED-ON EVIDENCE / domain-engineer".

All four items are done, and all 287 core tests pass on Scala 3 and on 2.13. `sbt -batch check` still exits 1. The only cause is that two fixture files owned by other agents lack the new required `ragRuntime` section. I did not edit them. Both edits are listed below.

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/core/):
- src/main/scala/scholarchain/core/config/RagRuntimeConfig.scala
- src/main/scala/scholarchain/core/ids/NameKey.scala
- src/main/scala/scholarchain/core/model/Audit.scala: QueryAuditRecord, IdentityOutcome, IdentityOutcomeStatus, ModelAttempt, ModelAttemptOutcome, StageTiming, ClaimVerification, StageIssue
- src/test/scala/scholarchain/core/config/RagRuntimeConfigSuite.scala (9 tests)
- src/test/scala/scholarchain/core/ids/NameKeyContractSuite.scala (7 tests, 56 golden values)
- src/test/scala/scholarchain/core/validation/QueryAuditSuite.scala (15 tests)
- src/test/resources/scholarchain/core/wire/query-audit-v1.json
- src/test/resources/scholarchain/core/wire/query-audit-v1-abstained.json
- src/test/resources/scholarchain/core/wire/answer-response-v1-abstained-no-model.json

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/core/):
- src/main/scala/scholarchain/core/config/ConfigYaml.scala: `ConfigValue.Scalar` gained `containsPlaceholder: Boolean = false`.
- src/main/scala/scholarchain/core/config/ConfigLoader.scala: sets that flag on any scalar that contained a placeholder; doc updated.
- src/main/scala/scholarchain/core/config/ScholarChainConfig.scala: new `Collect.literal`, new field `ragRuntime`, and the cross rule.
- src/main/scala/scholarchain/core/model/Runtime.scala: the AnswerProvenance rule.
- src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml: `ragRuntime` section added.
- src/test/scala/scholarchain/core/Fixtures.scala: AbstainedAnswer, AuditPlan, Audit, AbstainedAudit.
- src/test/scala/scholarchain/core/json/WireContractSuite.scala: 3 new frozen examples, new enum wire strings, schema-version declaration.
- src/test/scala/scholarchain/core/validation/ValidationSuite.scala: the AnswerProvenance test.

COMMANDS RUN:
- `sbt --client` against the server the format hook started: core/compile, core2_13/compile, core/test, core2_13/test, core/scalafmtAll, core/scalafmtCheckAll.
- A temporary test that wrote the 3 wire files to the scratchpad. I inspected the output, copied it into resources, and deleted the test file.
- One mutation check: I reverted the case-fold order in NameKey. The golden "capital sharp s" failed as expected, and I restored the file.
- `sbt --client shutdown`. No sbt JVM is running now.
- `sbt -batch check`, run once, alone. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check.log
- One Bash command was blocked by guard-dangerous because it listed the `.claude` test-marker files (read-only `ls`). I did not retry it.

TEST RESULTS (exact observed lines from `sbt -batch check`):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 287, Failed 0, Errors 0, Passed 287      (core, Scala 3)
[info] Passed: Total 287, Failed 0, Errors 0, Passed 287      (core2_13)
[error] Failed: Total 128, Failed 81, Errors 0, Passed 47, Ignored 3      (rag)
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[error] Failed: Total 236, Failed 1, Errors 0, Passed 235, Ignored 2      (storage)
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[error] (storage / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] (rag / Test / test) sbt.TestsFailedException: Tests unsuccessful
exit=1
markTestRun did not run.

All 82 failure entries have the same cause: `java.lang.IllegalStateException: ConfigError(ragRuntime,required key is missing)`. No failure had any other cause (checked by grep).
- storage: scholarchain.storage.StorageComponentsSuite (initializationError at StorageComponentsSuite.scala:83, ConfigFixture).
- rag: AuditSuite, VerifierSuite, PlannerInjectionSuite, ResolverGraphSuite, SemanticContextSuite, ModelOutputSuite, BoundedIngestionSuite, EmbeddingPipelineSuite, BedrockEmbedderSuite, ThroughputSuite, TextSuite, TitanV2CodecSuite, ScopedIngestionSuite, SemanticUnitsSuite, RetrievalSmokeSuite, BenchmarkSuite, ChunkingSuite, EmbeddingModelVersionSuite. All load RagFixtures.config.

VALIDATION RESULTS:
- scalafmt check passed for all projects.
- core compiles and passes on Scala 3 and Scala 2.13.
- The wire files are byte-frozen and round-trip.
- The NameKey golden suite is shown to fail when the case-fold order is broken.

CONTRACT CHANGES AND AFFECTED CONSUMERS:

1. `ragRuntime` (RagRuntimeConfig, field `ScholarChainConfig.ragRuntime`)
- Fields and ranges are exactly as requested, in rag's order:
  - defaultRankingSize 1..100
  - maxResearcherNames 1..10
  - maxNameLength 8..200
  - maxFilterTermLength 8..200
  - resolverCandidateLimit 1..50
  - coauthorContextSize 0..25
  - maxEdgeEvidenceFetches 0..50
  - maxWorksPerEdge 1..20
  - maxPaths 1..10
  - maxGraphEvidenceItems 1..500
  - maxGraphEvidenceTokens 64..200000
  - semanticTopKPerIndex 1..100
  - maxInputTokens 256..1000000
  - maxOutputTokens 64..32768
  - maxClaims 1..50
  - temperature, a decimal in [0, 1]
- No defaults.
- An unknown key is an error at `ragRuntime.<key>`.
- A missing or non-mapping section gives one error at `ragRuntime`.
- The section is literal-only: any scalar that contained a `${SCHOLARCHAIN_...}` placeholder, whole or partial, is rejected at its own path.
- Cross rule (`RagRuntimeConfig.checkRetrieval`): semanticTopKPerIndex <= retrieval.vectorLimit. The error is at `ragRuntime.semanticTopKPerIndex`, checked only when both sections read cleanly.
- `RagRuntimeConfig.IntBounds` and `Keys` are exposed and frozen by a test.
- Config precedence is unchanged: explicit path, then SCHOLARCHAIN_CONFIG_FILE; placeholders resolve from the environment; nothing else overrides a value.
- Consumers:
  - rag: replace RagRuntimeSettings with `config.ragRuntime`.
  - storage and rag test fixtures need the section (below).
  - Any future deployment config file needs the section too.
- `ConfigValue.Scalar` now has 4 fields. No module outside core pattern-matches on it.

2. QueryAuditRecord, schema `query-audit-v1`
- Has a ReadWriter and a Validator, with strict JSON.
- Fields, in order: schemaVersion, queryId, questionHash, plannerVersion, operations: Vector[QueryOperation], resolvedResearcherIds, identityOutcomes: Vector[IdentityOutcome(query, status, researcherId: Option)], evidenceBundleId, graphEvidenceIds, semanticEvidenceIds, omittedEvidenceIds, metricVersions, graphRunId, graphPolicyVersion, promptVersions, schemaVersions, stageVersions, modelIds, modelAttempts: Vector[ModelAttempt(modelId, attempt, outcome, inputTokens: Option[Int], outputTokens: Option[Int], latencyMs)], inputTokens: Option[Long], outputTokens: Option[Long], inputTokenEstimate: Option[Int], stageTimings: Vector[StageTiming(stage, millis)], latencyMs, verification: Vector[ClaimVerification(claimId, status: VerificationStatus)], abstained, answerHash, issues: Vector[StageIssue(stage, code, message)], recordedAt.
- Enums:
  - IdentityOutcomeStatus: RESOLVED, AMBIGUOUS, LOW_CONFIDENCE, NOT_FOUND, LOOKUP_FAILED.
  - ModelAttemptOutcome: VALID, INVALID_OUTPUT, MODEL_FAILURE.
  - The existing VerificationStatus is reused.
- `QueryAuditRecord.checkAgainst(record, plan: Option[QueryPlan], bundle, answer)` checks the record against the persisted plan, bundle and answer. Among other things it requires answerHash to equal the answer's, verification to equal the answer's claims, and a model-produced plan's modelId to be in modelIds.
- Sample record: /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/wire/query-audit-v1.json. The abstained variant (null token totals, empty modelIds) is in query-audit-v1-abstained.json.
- Consumers:
  - rag: replace its local QueryAuditRecord, ModelAttempt, StageTiming and StageIssue; map NameResolution.chosen to `researcherId`; add `modelId` to each attempt; set recordedAt.
  - storage: QueryAuditRepository (rag's storage item 4).

3. AnswerProvenance
- `modelIds` may be empty only when the answer abstained and has no claims ("no model was called", since claims are model output).
- All other rules are unchanged. A non-abstaining answer with empty modelIds is still rejected at `provenance.modelIds` (tested), and so is an abstained answer with claims and no model IDs.
- `AnswerProvenance.check` now takes `abstained` and `hasClaims`. It is only called inside core.
- answer-response-v1 keeps its shape, so the schema version is unchanged. The frozen example is answer-response-v1-abstained-no-model.json.
- Consumer: rag can drop the "no-model" sentinel.

4. `NameKey.of(name): Option[String]`, Version "name-key-v1", plus `NameKey.isKey(key)`
- Steps:
  1. A null or malformed-Unicode name gives None.
  2. NFKD, then remove Mn and Cf without a trace; U+200B becomes a space.
  3. Case-fold: lower, then upper, then lower, all with Locale.ROOT; then fold again.
  4. Word characters are letters, decimal digits and Mc. Everything else, including U+02BB and U+02BC, is a separator. Separator runs become one ASCII space; ends are trimmed.
  5. Trailing words of exactly four ASCII digits (dblp homonym suffixes) are removed, repeatedly, while another word remains.
  6. An empty result gives None.
- It is idempotent. Golden values cover diacritics, ß/ẞ, İ/ı, Greek sigma, full-width and math letters, ligatures, every kind of whitespace, ZWJ, soft hyphen, BOM, bidi marks, punctuation, emoji, homonym suffixes, Han, Japanese, Devanagari, Hangul (keys come out as conjoining jamo), Cyrillic and Arabic.
- Non-goals are pinned by tests: Cyrillic "а" stays distinct from Latin "a", "Ł" stays distinct from "L", and name order is not changed.
- Consumers:
  - storage builds the name index with it.
  - rag queries with it and replaces its local NameKey. That draft returned a String and removed all \p{M}; core keeps Mc and returns Option.

No stable-ID formula changed. QueryAuditRecord has no derived ID; recordedAt goes into no ID or hash.

ASSUMPTIONS (where the report was under-specified):
- Field names: I used `schemaVersion` (core convention) instead of rag's `auditVersion`. I dropped rag's `verificationCounts`, because the counts can be derived from `verification`.
- Fields I added: `IdentityOutcome.researcherId`, set exactly when RESOLVED and required to be in resolvedResearcherIds; and `ModelAttempt.modelId`, with modelIds required to equal exactly the set of attempted models.
- Rules I chose:
  - Token totals must be the exact sum of the attempts' counts when every attempt reports one, otherwise null. This matches rag's draft logic.
  - The three evidence lists are pairwise disjoint, and evidenceBundleId must equal EvidenceBundleId.of(queryId, graph ++ semantic).
  - The sum of stage timings must be at most latencyMs.
  - Each version list is distinct; prompt, schema and stage version lists are non-empty; metricVersions may be empty.
  - Stage names match `[a-z][a-z0-9-]{0,63}`; issue codes match `[A-Z][A-Z0-9_]{0,63}`.
  - The identity query is at most 200 code points; the issue message is at most 300 code points, non-blank, with no control characters.
  - recordedAt must be UTC `...Z` with at most 9 fraction digits; offsets are rejected.
  - Non-abstaining audits need non-empty verification; operations may be empty (no plan).
- The ragRuntime numbers in the core example file are placeholders, not tuned values.

RISKS:
- Stage timings must be non-negative and sum to at most latencyMs. If rag measures with a wall clock that steps backward, the audit is rejected and the workflow fails closed. rag should use a monotonic clock.
- rag must truncate and sanitize issue messages, because control characters and more than 300 code points are rejected. Otherwise audit writes fail.
- name-key-v1 depends on the JDK's Unicode tables. Different JDK versions between the storage index build and the rag query could produce different keys for newly assigned characters. NFKD can lengthen keys (for example U+FDFA), and core sets no key-length cap. Storage should bound its index key size.
- Stripping homonym suffixes means "Wei Zhang 0001" looks up every "Wei Zhang". This is intentional: the resolver handles the ambiguity.

MANUAL ACTION REQUIRED: Route the two fixture edits below. Then rerun `sbt check`, ideally by me or the orchestrator after the owners land them, to get a passing markTestRun. Ratify; agents do not commit.

BLOCKED-ON OWNER: storage-engineer (modules/storage), rag-engineer (modules/rag)

BLOCKED-ON EVIDENCE:
1. storage-engineer: /home/daniel/Projects/ScholarChain/modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml lacks `ragRuntime`, so StorageComponentsSuite fails at initialization (StorageComponentsSuite.scala:83). Append this top-level section after `operations:` (literal values; retrieval.vectorLimit there is 50, so 5 is valid):
ragRuntime:
  defaultRankingSize: 5
  maxResearcherNames: 4
  maxNameLength: 120
  maxFilterTermLength: 120
  resolverCandidateLimit: 5
  coauthorContextSize: 5
  maxEdgeEvidenceFetches: 10
  maxWorksPerEdge: 5
  maxPaths: 3
  maxGraphEvidenceItems: 200
  maxGraphEvidenceTokens: 40000
  semanticTopKPerIndex: 5
  maxInputTokens: 60000
  maxOutputTokens: 8000
  maxClaims: 30
  temperature: 0.0
2. rag-engineer: /home/daniel/Projects/ScholarChain/modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml lacks `ragRuntime`, so the 18 rag suites listed above fail through RagFixtures.config (RagFixtures.scala:255-267). Append the same block after `operations:`. Its values equal WorkflowHarness.settings() defaults, and 5 <= its retrieval.vectorLimit of 10. When rag-engineer reruns, it also adopts the core types: `config.ragRuntime`, core QueryAuditRecord/ModelAttempt/StageTiming/StageIssue, `NameKey.of` returning Option, and no "no-model" sentinel.

NEXT GATE: the fixture fixes by storage-engineer and rag-engineer, then `sbt check` passing with markTestRun, then code review of the whole phase diff, then human ratification.
```

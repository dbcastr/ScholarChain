# Phase 11 test report 01: test-engineer, first pass

Archived verbatim by the orchestrator from the test-engineer's final report.

```text
STATUS: BLOCKED-ON
OWNER: test-engineer
WORK ORDER: Phase 11 adversarial testing (docs/agent-runs/phase-11/prompt.md, "Testing work order" plus the test-engineer constraints).

Four new tests fail, and they stay failing on purpose. Each one exposes a production defect, listed under DEFECTS BY OWNER. Because they stay in the tree, `sbt check` is red. All other independent work is done. The one remaining dependency is a Scala 2.13 test project for Spark bridge and k-core cases (build-engineer, spec below).

FILES CREATED (all under tests/**):
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/GraphWorld.scala
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/ServiceHarness.scala
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/QueryHarness.scala
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/RepoConfig.scala
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/EvidenceWorld.scala
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/graph/GraphAdversarialSuite.scala (30 tests)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/storage/StorageAdversarialSuite.scala (20)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/config/ConfigOmissionAdversarialSuite.scala (8)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/services/ApiAdversarialSuite.scala (27)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/rag/ModelOutputAdversarialSuite.scala (20)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/rag/PromptInjectionAdversarialSuite.scala (9)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/rag/MetadataIdentityAdversarialSuite.scala (14)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/er/EntityResolutionAdversarialSuite.scala (11)
- /home/daniel/Projects/ScholarChain/tests/contracts/src/test/scala/scholarchain/contracts/config/ExampleConfigContractSuite.scala (2)

New tests: 139 adversarial plus 2 contract. The fixtures only build input rows and records. Every assertion runs the real production code paths, and no production code is copied into tests/**. RepoConfig and the contract suite read the core contract example YAML where it lives, without copying it, and fill its placeholders with obviously fake values.

FILES MODIFIED: none. No file outside tests/** was touched (`git status` shows only the untracked files above plus the orchestrator's docs/agent-runs/phase-11/).

COMMANDS RUN (all through `sbt --client` against the single sbt server already running; no second JVM was started):
- targeted runs while writing the tests: `adversarialTests/testOnly ...`, `adversarialTests/Test/compile`
- `scalafmtOnly <absolute paths of the new files>`, then `adversarialTests/Test/scalafmtCheck; contractTests/Test/scalafmtCheck`: [success]
- `sbt --client check`: exit=1 (full log at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/check1.log)
- `contractTests/test`, run explicitly because `check` stops at the failing `test` step before reaching it: Failed
- `integrationTests/test; endToEndTests/test`: [success]. Neither project has any tests (I added none).
- `sbt --client shutdown`: server disconnected, no sbt JVM left running.

TEST RESULTS (exact, observed):
`sbt check`:
- markTestAttempt: touched; scalafmtSbtCheck/scalafmtCheckAll: passed; checkBuildPolicy: OK (13 projects); Test/compile: passed.
- `test` step:
  - core: Passed 363/363
  - core2_13: Passed 363/363
  - hadoop: Passed 101/101
  - entityResolution: Passed 130/130
  - storage: Passed 381, ignored 2
  - rag: Passed 260, ignored 3
  - services: Passed 194/194
  - sparkAnalytics: Passed 119/119
  - adversarialTests: "[error] Failed: Total 274, Failed 3, Errors 0, Passed 271" (0 ignored). Of these, 139 are new tests (136 pass, 3 fail) and 135 are the existing Hadoop adversarial tests (all pass).
- `contractTests/test` and `markTestRun` did not run inside `check` because `test` failed. `.claude/.last-test-run` was not updated (it is still dated 16:20).

`contractTests/test` (explicit): "[error] Failed: Total 5, Failed 1, Errors 0, Passed 4".
`integrationTests/test`, `endToEndTests/test`: [success], 0 tests.

Failing tests (4):
1. adversarialTests: GraphAdversarialSuite "supporting-work rows that name another researcher pair do not back the edge" (GraphAdversarialSuite.scala:353)
2. adversarialTests: GraphAdversarialSuite "supporting-work rows of another window do not back the edge" (GraphAdversarialSuite.scala:368)
3. adversarialTests: EntityResolutionAdversarialSuite "duplicate DOI: a contract-valid WORK candidate of two records sharing one DOI does not abort the run" (EntityResolutionAdversarialSuite.scala:456)
4. contractTests: ExampleConfigContractSuite "entityResolution.policyVersion names the ER policy that entity resolution implements" (ExampleConfigContractSuite.scala:75)

VALIDATION RESULTS: Formatting of all new files checked clean. No live AWS integration tests were run: no ScholarChain AWS infrastructure exists yet (Terraform is Phase 12), the AWS CLI is not installed, and no approved profile was named. `storageIntegration` and `ragIntegration` were not invoked.

DEFECTS BY OWNER:

D1. storage-engineer. Severity: minor (missing evidence-consistency check on a load gate). Two tests, #1 and #2.
- Where: modules/storage/src/main/scala/scholarchain/storage/neptune/NeptuneLoadPlanner.scala:311-321 groups supporting-work rows by `edgeId` alone; the check at :455-459 compares only the count and set of works. modules/storage/src/main/scala/scholarchain/storage/rows/SparkExportRows.scala:533-538 checks that `edgeId` is well-formed, not that it belongs to the row's researcher pair and window.
- Input #1: a coauthor edge A–B, 2015–2026, whose `supporting-work-v1` rows carry the same `edgeId` but researcherA/B = (A, C).
- Input #2: the same edge with supporting rows whose window is 2020–2026 (the work's year still falls inside both windows).
- Expected: the edge is refused (MISSING_EVIDENCE) or the rows are refused (CONTRACT_VIOLATION), because the evidence belongs to another collaboration or window.
- Actual: `relationshipsByType("COAUTHORED_WITH") == 1` with `rejects == Vector()`. The edge loads, apparently backed by mismatched evidence.

D2. entity-resolution-engineer. Severity: minor (a single record aborts the whole run). Test #3.
- Where: modules/entity-resolution/src/main/scala/scholarchain/er/resolve/Resolver.scala:410 (for WORK candidates the target is `c.b.id`) and :396-398 (`encodeChecked` throws).
- Input: a WORK MatchCandidate between dblp records journals/adv/Y1 and Y2 that carry the same DOI 10.1145/3333333, so both sides have work ID doi:10.1145/3333333. The candidate passes `CoreJson.encode` (it is contract-valid because the sides differ by source record).
- Expected: the run completes, and the pair is either a candidate reject or decided without a self-pair decision.
- Actual: `java.lang.IllegalStateException: invalid MatchDecision: Invalid(Vector(Violation(targetId,SELF_PAIR,...)))`. The whole `Resolver.run` aborts, and the unrelated third record is never resolved.
- Hadoop currently skips such pairs (CandidateJobs.scala:182, EXACT_ID_PAIR_SKIPPED), so this is a robustness and contract gap rather than an active production path. Alternatively, domain-engineer could forbid such candidates in the MatchCandidate contract.

D3. domain-engineer. Severity: minor (contract drift across modules). Test #4.
- Where: modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml:109 sets `entityResolution.policyVersion: "er-v1"`. The only implemented policy is `er-policy-v2` (MatchPolicy.scala:285; modules/entity-resolution/config/er-local.yaml uses it).
- Input: the contract example as written.
- Expected: `MatchPolicy.fromConfig(example.entityResolution)` succeeds.
- Actual: Left. Also, rag's resolver rejects every candidate whose ER policy differs from the configured one (ResearcherResolver.scala:241). A deployment built from the example would therefore return LOOKUP_FAILED for every name.

BLOCKED-ON OWNER: build-engineer
BLOCKED-ON EVIDENCE: Bridge and k-core known-graph cases (and adversarial cases for Spark's own degree, component and path algorithms) can only be computed by `sparkAnalytics` (Scala 2.13). The Scala 3 test projects cannot depend on it (build.sbt:391-396). Requested project:
- project id `sparkAdversarialTests`, directory `tests/spark-adversarial` (test-engineer territory under tests/**)
- `scalaVersion := Versions.scala213`; no Compile sources (like `testProject`)
- dependencies: `sparkAnalytics % "test->compile"` and `core.jvm(Versions.scala213) % "test->compile"`; `"org.apache.spark" %% "spark-sql" % Versions.spark % Test`, because Provided does not pass through to dependents; munit % Test
- the same `forkedJvmTests` settings as sparkAnalytics (forked JVM, Java 17 opens; suggest -Xmx2g)
- `.scalafmt.conf` fileOverride for `tests/spark-adversarial` with dialect `scala213source3`
- checkBuildPolicy updated: allowed test-project edges, Test scope only, no one depends on it
- runs in `sbt check`, aggregated like adversarialTests: yes. It needs no AWS, only local Spark. If memory is a concern (about 11 GB machine), add it to explicitTestProjects as compile-only instead, and say so.

COVERAGE BY REQUIREMENT (suite: tests, and the behavior each defends):
1. Malformed and truncated DBLP XML. Existing suites, all passing: XmlAdversarialSuite (23), ScannerSyncAdversarialSuite (8), MissingFieldAdversarialSuite (18), AdversarialPipelineSuite (14). They defend: truncation becomes exactly one TRUNCATED reject; MALFORMED_XML and UNKNOWN_ENTITY rejects; XXE and billion-laughs are refused; records are read exactly once at every split boundary. Not duplicated.
2. Unicode normalization and confusables.
   - Existing: UnicodeAdversarialSuite (19), MalformedUnicodeAdversarialSuite (8).
   - New, MetadataIdentity: "confusables: a Cyrillic look-alike name does not resolve to the Latin researcher" (result NOT_FOUND, never chosen); "spelling, case and diacritic variants meet on the same key and stay ambiguous" (full-width, diacritics and dblp suffix all map to one name key).
   - New, PromptInjection: "bidi overrides and zero-width characters cannot hide instructions"; "a lone surrogate in source text is refused" (CHUNKING_FAILED).
3. Duplicate and conflicting DOI records.
   - Existing: DuplicateIdAdversarialSuite (8) and the pipeline "mixed: duplicate/conflicting" tests.
   - New, ER: "conflicting DOIs: identical bibliographic records with different DOIs are CONFLICT"; "duplicate DOI ... does not abort the run" (FAILS, D2).
4. Common author names and reordered author lists (ER suite).
   - Two tests: 30 "Wei Wang" papers with no shared evidence, at the same venue and year and at different venues and years, never merge (30 distinct researchers, 435 pair decisions, no candidate rejects).
   - Control: the same Wei Wang with three shared coauthors is ACCEPTED.
   - Reordered author lists: coauthor overlap is 3.0 and Jaccard 1.0 under every permutation, every other non-position feature is identical, and the outcome is ACCEPTED each time.
   - "Wang Wei" vs "Wei Wang" gives `name.orderSwapped = 1`.
   - Determinism: shuffling candidates and records leaves every decision and researcher ID unchanged.
5. Very large blocking groups.
   - Existing: ScaleAdversarialSuite blocks at, just over, and far above maxBlockSize.
   - New, ER: 150 "J. Smith" mentions (11,175 pairs) resolve in under 60 s, with no internally conflicting cluster, each mention assigned exactly once, and no cluster larger than 5.
   - New, ER: homonym chain — "John Smith 0001" and "0002" never share a researcher (DBLP_HOMONYM_DISTINCT, REJECTED).
6. Coauthor edges with unresolved or conflicting endpoints (Graph).
   - Unresolved endpoint gives MISSING_ENDPOINT, with no dangling relationship.
   - Conflicting versions of a vertex: both are rejected and the edge loses its endpoint.
   - Conflicting copies of an edge are all rejected; identical copies collapse into one.
   - Self-pairs and reversed endpoint order are CONTRACT_VIOLATION.
   - A forged edgeId is ID_MISMATCH.
   - Missing supporting work gives MISSING_EVIDENCE.
   - A row from another run gives RUN_MISMATCH.
   - An inverted window is refused.
   - The two supporting-row mismatch tests FAIL (D1).
7. Empty and disconnected graphs (Graph).
   - An empty export gives an empty plan; every read returns empty, not an error; the API answers 404.
   - Different components have no path at any depth from 1 to 6.
   - An isolated researcher is a degree-0 vertex, not an unknown one.
   - No path crosses into another window or policy.
8. Known-graph cases (Graph, through the runtime port).
   - Distinct degree is exact (0, 1, 2), and an edge with 3 joint works still counts one coauthor.
   - Shortest path A to E: one 4-hop path with exact nodes and edges, and the reverse path.
   - Depth bound: nothing found at depth 3, found at depth 4.
   - A 4-cycle gives both 2-hop paths in a deterministic order.
   - Barbell: every path crosses the bridge edge (a proxy only).
   - Bridge scores and k-core values: NOT covered from tests/** (blocked, see above). The spark module's own suites cover them.
9. Large-team pair expansion and common-name researcher resolution.
   - Existing: ScaleAdversarialSuite (499,500 pairs, lazy expansion).
   - New, Graph: a 60-author team loads 1,770 edges; degree is exactly 59; LIMIT is applied; a limit over the bound is refused.
   - New, MetadataIdentity, five resolver tests: five candidates give AMBIGUOUS; a homonym marker gives AMBIGUOUS; a full candidate page gives AMBIGUOUS; low confidence gives LOW_CONFIDENCE; narrowing happens only when exactly one institution matches; another ER policy or a timeout gives LOOKUP_FAILED.
10. Missing topic, institution, abstract and profile metadata (MetadataIdentity).
    - Empty lists render as "none recorded", with the exact texts asserted.
    - A missing year or venue renders as "not recorded", and no digits appear.
    - No country code is invented.
    - Blank or null fields are refused.
    - Missing provenance gives MISSING_PROVENANCE.
    - An empty or invisible-only abstract gives CHUNKING_FAILED.
    - A missing affiliation name stays None.
11. Duplicate vector keys and stale model versions (Storage).
    - Identical records under one key collapse; conflicting records under one key are all rejected regardless of order.
    - KEY_TEXT_MISMATCH is enforced.
    - A rerun reports Unchanged.
    - A metadata refresh keeps the first stored vector.
    - A stale model version gives EXISTING_CONFLICT, and the stored v1 vector is untouched.
    - EmbeddingIndexState reports Conflict.
    - VectorIndexBinder refuses to rebind an index to v2 across two processes.
12. Prompt injection in title, abstract and full-text chunks (PromptInjection).
    - A title cannot close its quotation.
    - The semantic-context block stays escaped, has exactly one close tag, and round-trips losslessly; injected counts are flagged.
    - A graph-evidence block title cannot break out.
    - Abstracts are refused unless their source is permitted.
    - An injected count in a retrieved chunk never verifies a claim.
    - The question cannot forge `<query_plan>` or close `<question>`.
    - The system prompt stays fixed.
13. LLM malformed JSON and fabricated identifiers (ModelOutput).
    - 11 malformed shapes (prose, code fences, truncation, concatenated objects, trailing commas, single quotes, null, array, {}) fail closed after exactly 3 attempts.
    - A "reasoning" field is rejected.
    - max_tokens truncation and over-budget output are refused.
    - Retry feedback never echoes the rejected model text.
    - A permanent model failure stops at once; transient failures are bounded.
    - No retry after the deadline.
    - Malformed evidence IDs and duplicate claim IDs fail decoding.
    - Unknown evidence IDs are removed: UNSUPPORTED when cited alone, PARTIALLY_SUPPORTED when mixed with real ones.
    - An unknown researcher, edge pair or work ID in a claim is not verified.
14. Unsupported answer claims (ModelOutput).
    - A wrong count in the text gives UNSUPPORTED; a wrong count in the assertion gives CONFLICTING.
    - A value claimed for another window gives CONFLICTING.
    - Vector-only evidence gives UNSUPPORTED (check MISSING).
    - A claim with no assertions cannot state a measure.
    - Superlatives, "3k" and "many" are never VERIFIED.
    - A tampered fact text (hash mismatch) is not read.
    - Naming an extra researcher gives UNSUPPORTED.
    - Control: the honest claim is VERIFIED.
15. Neptune timeout (Graph).
    - An exhausted expansion budget gives TIMEOUT (not retryable), never a partial answer.
    - The API returns 504 TIMEOUT, retryable, with no endpoint text in the body.
    - The circuit breaker opens after 3 timeouts: 503 CIRCUIT_OPEN with Retry-After, and Neptune is not called again.
    - A query that hangs is cut at 200 ms with 504.
    - Throttling gives 503 OVERLOADED.
16. DynamoDB conditional-write conflict (Storage).
    - An immutable record rewritten with different content gives CONFLICT, and the original is untouched.
    - A write that landed but lost its response becomes Unchanged.
    - When two writers race on the run head, exactly one wins.
    - A lost run-head response is recognised by its token.
    - Illegal state transitions are refused before any write.
    - Load claims are single-flight.
    - Throttling is retried and then surfaced.
17. S3 Vectors throttling and transient failure (Storage).
    - Retried with backoff exactly 50 ms then 100 ms, then written once.
    - When retries run out: RETRIES_EXHAUSTED for both keys.
    - A failed read is retried.
    - AccessDenied stops at once, never retried.
    - Bisection isolates an invalid batch and writes all 7 records.
18. Replayed workflow and idempotency (API).
    - The same key and body run once; the replay carries `Idempotent-Replayed`.
    - The canonical body is replay-equivalent.
    - A different body or mode gives 409 IDEMPOTENCY_CONFLICT.
    - Async replay returns the same job and enqueues once.
    - A failed first run is 409 IN_PROGRESS, then taken over after the window, reusing the record's query ID.
    - Malformed keys are refused and never stored.
    - Only the key hash is stored.
    - A worker message redelivered after a lost delete runs the workflow once.
    - Also: storage reruns (Unchanged) and a planner hash that does not depend on row order.
19. API authentication, authorization, malformed bodies and timeouts (API).
    - 12 bad Authorization headers each give 401 with the challenge, and the presented credential is never echoed.
    - A missing scope gives 403 naming the scope.
    - /metrics needs its scope; /healthz and /readyz are open and minimal.
    - Another principal's job is 404, identical to a missing job.
    - Idempotency records never cross principals.
    - 27 malformed bodies each give their exact typed 4xx, and the workflow is never called.
    - Body fragments are never echoed.
    - 20,000-deep nested JSON gives 400, not a crash.
    - Malformed targets give 400; graph parameters are refused, not clipped; unknown paths give 404; wrong methods give 405 with Allow.
    - A slow workflow gives 504 within its limit; an exception gives 500 with a fixed message.
20. Logging redaction (API).
    - Access logs never contain the key, idempotency key, body, query value, exception text or "Bearer", and each line is a single JSON object.
    - A forged X-Request-Id is replaced.
    - The log names the principal ID, never the key or path values.
    - API-key document errors never echo values.
    - The worker log never holds the question text.
21. Configuration omissions (Config, plus contracts).
    - Every one of the scalar keys in the example (more than 150) is refused at composition when removed.
    - Keys inside multi-key sections are reported at their own path.
    - Every removed section is refused.
    - All 33 placeholders, when unset, give an error that names the variable and echoes no value.
    - A blank or whitespace endpoint is refused.
    - Runtime bounds and GraphBinding are never defaulted.
    - Contract: the example composes the vector catalog and the workflow config; the ER policy version test FAILS (D3).

ASSUMPTIONS:
- The in-memory adapters (InMemoryGraph, InMemoryDynamoStore, InMemoryVectorStore, InMemoryMessageQueue) model the documented service semantics, as their owners state. Results against real AWS may differ.
- Contract example values stand in for deployment values.
- ER thresholds are those in er-local.yaml (0.93/0.35/0.65/0.93).
- D1 expects the supporting rows' pair and window to match their edge. This follows the planner's stated purpose ("traceability to work evidence cannot be switched off").

RISKS:
- Bridge and k-core adversarial cases are not covered from tests/** until the Spark test project exists.
- Live AWS behaviour is untested: Neptune timeouts and openCypher semantics, DynamoDB conditional semantics, S3 Vectors throttling codes, SQS redelivery.
- Socket-level HTTP limits (slow clients, oversized bodies at JdkHttpServer) are covered only by the services module's own suites, not here.
- Most core config sections do not reject unknown keys (only ragRuntime, servicesRuntime and dynamodb tables do). A misspelled duplicate key would be silently ignored. Not tested as a defect because no contract claims otherwise.
- Vector retrieval does not filter on `modelVersion`. Stale-model safety depends on index binding and the writer's existing-key check, both of which are tested.
- `sbt check` stays red until D1–D3 are fixed. `.claude/.last-test-run` was not updated, so the Stop hook may still see the marker as stale.

MANUAL ACTION REQUIRED: None from me. The orchestrator routes D1 to storage-engineer, D2 to entity-resolution-engineer, D3 to domain-engineer, and the Spark test-project spec to build-engineer. Nothing was committed.

NEXT GATE: The orchestrator reviews this exact pass/fail report and routes the defects to their owners. After the repairs, test-engineer reruns `adversarialTests/test`, `contractTests/test` and `sbt check`. Once build-engineer adds `sparkAdversarialTests`, test-engineer adds the bridge and k-core known-graph cases.
```

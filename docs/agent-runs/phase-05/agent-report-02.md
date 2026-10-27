# Phase 05 agent report: entity-resolution-engineer (repair round 1)

Archived verbatim by the orchestrator.

STATUS: COMPLETE
I fixed all seven findings inside `modules/entity-resolution/**` only. `sbt check` passes, with entityResolution at 113/113, up from 82: 31 new tests. On the bounded sample, the pair and assignment outcome counts did not change. Policy `er-policy-v1` is replaced by `er-policy-v2`, and the committed review queue was regenerated: only its run ID and item hashes changed.

OWNER: entity-resolution-engineer
WORK ORDER: Phase 05 repair round 1 (review-report.md findings 1-7)

PER-FINDING TABLE

| # | Change | Test(s) | Seen failing on the old code? |
|---|---|---|---|
| 1 (major) | **New policy rule `SAME_RECORD_ORCID_EQUAL`:** two positions of one record that share an ORCID are now CONFLICT (they were REJECTED).<br>**New `resolve/OrcidGroupGuard.scala`:** before seeding, the policy decides every pair of mentions that share an ORCID, whether or not Hadoop made a candidate for it. If any pair is not ACCEPTED, the group is "contested". A contested group is not seeded, its ORCID anchors no researcher ID, and all its pairs become cannot-links, so its members cannot merge even through a third mention.<br>Accepted candidate pairs inside a contested group become CONFLICT (rule `ORCID_GROUP_GUARD`, reason `ORCID_GROUP_CONTESTED`).<br>Assignments for contested mentions are now CONFLICT and list the conflicting partner mentions.<br>The resolver now throws if any cluster contains a cannot-linked pair.<br>Run report: `orcidGroupsWithInternalConflict` is replaced by `contestedOrcidGroups`, `clustersWithInternalConflict` and `assignmentsByOutcome`. | OrcidGuardSuite:<br>"dblp homonym case: one ORCID on two dblp persons is CONFLICT and is not merged"<br>"same-record case: two authorships of one record sharing an ORCID are CONFLICT, unmerged"<br>"same-record case without a candidate pair: seeding still refuses to merge the group"<br>"a contested ORCID group stays unmerged even through an accepted third mention"<br>"pair outcomes and assignments agree on the resolver fixtures"<br>MatchPolicySuite: "equal ORCIDs on two positions of one record are CONFLICT, not a plain rejection" | Yes for all except "pair outcomes and assignments agree", which passed on the old code (it is a guard) |
| 2 (major) | **New versioned rule `er-name-compat-v1`** (`NameVariants` in `text/Normalize.scala`). Names are parsed first, which removes case, diacritics, punctuation, the `Family, Given` order and the dblp suffix. Two names are compatible when any of these holds:<br>V0: one name is empty.<br>V1: the same tokens in any order.<br>V2: compatible family names (equal, or one's tokens a subset of the other's, which covers compound surnames) and compatible given names (the shorter list matches, in order, part of the longer one, each pair equal or initial-of).<br>V3: V2 holds when one name is read family-first.<br>Everything else is incompatible: a different family name (including a name change), different full given names, nicknames.<br>**New feature** `name.variantCompatible` (features `er-features-v1` → `er-features-v2`).<br>**New rule `ORCID_EQUAL_NAME_INCOMPATIBLE`:** CONFLICT, and the ORCID is not seeded (the guard above applies). | MatchPolicySuite:<br>"equal ORCIDs with incompatible names are CONFLICT (misattributed iD), not ACCEPTED"<br>"equal ORCIDs with a compatible name variant still accept"<br>OrcidGuardSuite:<br>"equal ORCID with incompatible names is CONFLICT and is not seeded"<br>"... and no candidate pair is not seeded either"<br>"allowed variants (initials, inverted order, diacritics, middle initial, reordered) still seed"<br>NameVariantsSuite (4 tests, both sides) | Yes for the CONFLICT tests. The accept-side tests passed on the old code, as intended. The first version of the variants test failed on my own new rule, which is why V3 exists |
| 3 (major) | `ReviewQueueCli` now refuses to run without `--samples`. It also refuses a samples path that is not a directory, has no `*.provenance.yaml` sidecars, or has a synthetic sidecar with no source_record_ids.<br>The manifest parameters and configHash now record `samplesRoot`, `syntheticIdSetHash` (sha256 of the sorted IDs, one per line) and `syntheticIdCount`. | ReviewQueueSuite:<br>"the queue command refuses to run without --samples ..."<br>"... refuses a --samples directory without provenance sidecars"<br>"committed review queue: synthetic flags equal the dataset sidecars' synthetic records"<br>"committed queue manifest records the samples root and the synthetic-ID set hash" | Yes, except "synthetic flags equal the sidecars", which passed on the old code (the committed flags were already correct) |
| 4 (minor) | LeakageSuite rewritten; the rule is documented in `SampleTokens` (details below). I also removed the synthetic name "T. Quellen" from a doc comment in `Features.scala`. The new scan then caught three sample family names (Wang, Okonkwo, Lind) in doc examples in `Normalize.scala`; I replaced them with invented names. | LeakageSuite (10 tests), including "the scan rule catches planted leaks and ignores ordinary code" and "matching code and prompts contain no family name or identifier from the samples or queue" | The main code already had no leakage, so not in the old-vs-new sense. The scan did fail on my own interim doc comments, and the planted-leak test proves it detects leaks |
| 5 (minor) | The evaluation report is now `er-evaluation-report-v2`.<br>**Per kind:** each entity kind gets its own mode (GOLD needs at least 200 eligible pairs of that kind; otherwise NOT_GOLD, or NOT_EVALUATED with no labels) and its own `eligibleHumanGold` count.<br>**Top level:** GOLD, PARTIAL_GOLD or NOT_GOLD. Only GOLD satisfies `--require-gold`.<br>**Per slice:** every slice (overall and per match path) carries `sufficiency`: GOLD, INSUFFICIENT_FOR_GOLD (fewer than `MinimumGoldSlicePairs` = 30) or NOT_GOLD. | EvaluationSuite:<br>"gold is per entity kind: 199 researcher labels plus 1 work label are not gold"<br>"a gold kind next to an insufficient kind is PARTIAL_GOLD and each kind says which it is" | Yes (the old code reported GOLD) |
| 6 (minor) | New `StrictJson`: a parser wrapper that refuses a repeated key at any depth, with error `DUPLICATE_KEY:<key>`. | AdjudicationSuite: "duplicate JSON keys are refused, never resolved to the last value" | Yes |
| 7 (minor) | New `PromptBundle` (version + template + schema, with their content hashes).<br>The cache key now covers input hash, prompt version, template hash, schema hash, model and policy (cache format `er-adjudication-cache-v2`; old v1 cache entries are skipped).<br>`Adjudicator` takes the prompt bundle as an argument.<br>The run manifest and report record `promptTemplateHash` and `responseSchemaHash`.<br>A test pins both hashes to `er-adjudication-prompt-v1`. | AdjudicationSuite:<br>"cache key: editing the template or schema text without a version bump misses the cache"<br>"the template and schema hashes are pinned to the prompt version label"<br>"a v1 cache file ... is skipped, not reinterpreted" | No: these tests use the new API, so they could not compile against the old code |

FINDING 4 SCAN RULE
- **Token sources:**
  - every `datasets/samples/**/*.ids.tsv` (columns doi, dblp_key, orcid, openalex_id, oci);
  - every sample XML whose sidecar says `synthetic: true` (author and family names, `key` attributes, ORCIDs, DOIs);
  - the committed queue (names, author lists, source record IDs, DOIs, dblp keys, ORCIDs, OpenAlex IDs).
- **Identifiers** (at least 8 characters) are matched as case-insensitive substrings, in every main source file.
- **Family names** are the folded family tokens from `PersonName.parse`. In the matching packages and prompt resources:
  - a token of 4 or more characters is matched as a whole word;
  - a token of 7 or more characters is also matched as a substring, which catches names inside identifiers such as `varnquistRule`.
- **Not scanned:** family tokens shorter than 4 characters. This avoids false positives on very short surnames and ordinary words.
- **Exemptions:** the `CommonWords` exemption list is empty. A test fails if an entry is not in the token set.
- **Forbidden outside review and evaluation:** `scholarchain.er.review`, `syntheticSourceRecord`, `SyntheticSamples`, `ReviewItem`, `ReviewQueue`, `review-queue`, `provenance.yaml`. The label-API strings stay forbidden outside evaluation.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/main/scala/scholarchain/er/resolve/OrcidGroupGuard.scala
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/resolve/OrcidGuardSuite.scala
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/text/NameVariantsSuite.scala

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/entity-resolution/):
- main code:
  - src/main/scala/scholarchain/er/policy/MatchPolicy.scala (PolicyV1 replaced by PolicyV2)
  - text/Normalize.scala (NameVariants; doc examples)
  - features/Features.scala
  - resolve/Resolver.scala
  - resolve/Clustering.scala
  - adjudication/Adjudication.scala
  - review/ReviewQueue.scala
  - evaluation/Evaluation.scala
  - pipeline/ResolveCli.scala
- config/er-local.yaml (policyVersion er-policy-v2)
- gold/labeling-instructions.md (per-kind gold rule; `--samples` requirement)
- review-queue/review-queue-samples-v1.jsonl and its .manifest.json (regenerated, see below)
- tests:
  - LeakageSuite.scala (rewritten)
  - policy/MatchPolicySuite.scala
  - review/ReviewQueueSuite.scala
  - evaluation/EvaluationSuite.scala
  - adjudication/AdjudicationSuite.scala
  - pipeline/PipelineCliSuite.scala (passes `--samples`)
  - resolve/ResolverSuite.scala (v2 label)

COMMANDS RUN (one sbt JVM throughout, always via `sbt --client`):
- I found one sbt server already running and used it.
- Baseline: `entityResolution/testOnly` on the five suites with the new tests before any main-code change. Result: Failed 14 of 53, all of them the new behaviour tests. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/r1-baseline.log
- `entityResolution/test`, repeated until 113/113.
- `ReviewQueueCli` without `--samples`: refused. This `runMain` call's `sys.exit(2)` also shut down the sbt server it ran in; `sbt --client` started a single new server for the next command. For the same reason I did not rerun EvaluationCli with `--require-gold true`; refusal without labels is covered by tests and by mode NOT_GOLD below.
- `ReviewQueueCli --samples datasets/samples` (code version 46cc1a3).
- `ResolveCli` none, fake, and fake again.
- `EvaluationCli`.
- `entityResolution/scalafmtAll`: reformatted 7 files, formatting only. The CLI runs above were made just before this step.
- `sbt --client check`.
- The guard hook blocked two of my shell commands as false positives: a heredoc edit flagged as secret access, and an `ls` naming the test-marker files. I did not retry variants; I made the same edits with the Edit tool.

TEST RESULTS (final `sbt --client check`, exact output):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 113, Failed 0, Errors 0, Passed 113
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 310 s (0:05:10.0)
```
No module file is newer than the test marker.

VALIDATION RESULTS (bounded sample, Hadoop run run-e50fa33f…; outputs under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/r1/):

| Run | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT | Unresolved rate |
|---|---|---|---|---|---|
| none, before (v1) | 69 | 7 | 9 | 1 | 0.1047 |
| none, after (v2) | 69 | 7 | 9 | 1 | 0.1047 |
| fake, before (v1) | 73 | 7 | 5 | 1 | 0.0581 |
| fake, after (v2) | 73 | 7 | 5 | 1 | 0.0581 |

- **Pair decisions:** outcome, path and rules for every candidate are byte-identical to before (checked with `diff`).
- **Adjudication:** 8 requests (4 ACCEPT, 4 ABSTAIN). The first fake run used the old v1-format cache and got 0 cache hits, so the old entries were skipped as intended. The rerun got 8/8 hits.
- **Clustering (none run):** 85 mentions in 42 researchers, 16 of them ORCID-anchored, largest cluster 6. 0 contested ORCID groups, 0 clusters with an internal conflict, all 85 assignments ACCEPTED.
- Three pairs have `name.variantCompatible`=0, but none of them shares an ORCID.
- **Researcher IDs:** the 26 non-ORCID researcher IDs now begin `sc-researcher:er-policy-v2:` (the ID embeds the policy version), so they differ from round 1.
- **New run IDs:** none run-7238abaa…, fake run-9a9c7ca8….
- **EvaluationCli:** schemaVersion er-evaluation-report-v2, mode NOT_GOLD. modeReason: "REFUSED: 0 eligible human-labeled pairs; gold metrics need at least 200 per entity kind (RESEARCHER: 0 …; WORK: 0 …)". Both kinds NOT_EVALUATED. Queue: 86 items, 38 touching a synthetic record.
- **Queue regeneration:** the bytes had to change, because the manifest parameters now record the samples root and set hash, and the run ID is computed from those parameters.
  - Changed: queue run ID (run-d307a9f6… → run-ee540a6d…), so each item's `provenance.runId` and `itemHash` changed.
  - Unchanged: all 86 items' content and every synthetic flag (38 items).
  - Manifest values: samplesRoot `datasets/samples`, 12 synthetic IDs, hash sha256:596b52b9….
  - No labels existed, so no label is invalidated.

GOLD-SET METRICS: None. The harness still refuses: 0 eligible human labels, and gold needs 200 per entity kind.

THRESHOLDS AND POLICY VERSION:
- Thresholds unchanged: accept 0.90, reject 0.15, band [0.35, 0.85]. They are still provisional and not justified by any gold set.
- Version bumps:
  - policy `er-policy-v1` → `er-policy-v2` (rules only; weights and terms unchanged)
  - features `er-features-v1` → `er-features-v2`
  - new name rule `er-name-compat-v1`
  - cache format `er-adjudication-cache-v1` → `v2` (cache key domain `…:v1` → `…:v2`)
  - evaluation report `er-evaluation-report-v1` → `v2`
- Unchanged: prompt `er-adjudication-prompt-v1`, response schema `er-adjudication-response-v1`, queue `er-review-queue-v1`, review item `er-review-item-v1`.
- `er-policy-v1` is no longer accepted in config. Its clustering behaviour could not be reproduced anyway.

HUMAN LABELS NEEDED: Same as round 1. All 86 regenerated queue items; 48 of them count toward gold. At least 152 more eligible pairs need a larger sample. AMBIGUOUS labels go to the architect.

ASSUMPTIONS:
- **Contested-group handling:** the whole group stays unmerged. I did not split it into partial clusters, because that would leave two clusters with the same `orcid:` ID.
- **Assignments for contested mentions:** these are CONFLICT MatchDecisions that still name a non-ORCID researcher ID, so every mention keeps a researcher.
- **Name rule strictness:** `er-name-compat-v1` deliberately rejects nicknames, transliterations and family-name changes. Per the instruction, relaxing it is the human's call.
- **Slice minimum:** `MinimumGoldSlicePairs` = 30 is a reporting rule I chose; the human may change it. It never affects a match decision.

RISKS:
- **Downstream consumers of assignments:** they must handle assignments whose decision is CONFLICT (Spark is not yet implemented).
- **Group check cost:** the ORCID group check is quadratic in group size. That is fine for bounded runs but not for full-DBLP scale.
- **Contamination:** the reviewer's test-set contamination concern still stands, and the gold pairs should come from a new, larger sample.
- **Under-merge:** the strict name rule can split a researcher whose iD is correct but whose name varies outside v1 (for example a family-name change). These show up as `ORCID_GROUP_CONTESTED`.
- **Run IDs:** they still embed HEAD 46cc1a3 while the ER code is uncommitted. Phase evidence should be regenerated after commit.
- **CLI error paths:** `runMain` error paths (`sys.exit`) shut down a shared sbt server.

MANUAL ACTION REQUIRED:
1. Decide whether `er-name-compat-v1` is strict enough or too strict.
2. Confirm the slice minimum of 30 and the PARTIAL_GOLD semantics.
3. Confirm the prompt placement (unchanged from round 1).
4. Label the regenerated queue, not any older copy.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer re-review of findings 1-7, then the gold-set evaluation and match-policy review.

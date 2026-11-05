# Phase 09 agent report 12: rag-engineer (follow-ups FU-1, FU-2)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 09 repair-08, FU-1 and FU-2 from review-report-05.md. Edits are only in modules/rag/** and prompts/**. answer-synthesis-v1 and its schema description were edited in place, since Phase 9 is uncommitted; the claim-verification-v1, claim-text-v1 and collaboration-workflow-v1 labels are unchanged and their meaning was edited in place. No core or storage edits. Nothing written under docs/agent-runs/. Nothing committed.

Both findings are fixed with the structural approach. `sbt -batch check` passed end to end with markTestRun (exit=0; rag 249 passed / 3 ignored). The honest benchmark is unchanged: 244 claims, 238 VERIFIED, before and after, and the honest model needed no change.

Beyond the two findings, I made one decision you should review: I tightened claim-shape-v1 further than the work order listed. The added rules are at most one relational assertion per claim, at most one IDENTITY, and an IDENTITY only beside value or relation assertions of its own researcher. They close the same lend-a-researcher route through other assertion kinds.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/SubjectRuleSuite.scala (11 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/PromptTexts.scala (regenerated from the prompt files; 2 lines changed)
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/BenchmarkSuite.scala (2 new adversarial kinds, plus a verifier-direct check for the malformed kinds)
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/CommunityTeamSuite.scala (see the test results)
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/answer-synthesis-v1.txt (one sentence replaced)
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/answer-synthesis-output-v1.schema.json (description text only; still valid JSON)

COMMANDS RUN:
- The format hook started an sbt server; I reused it with `sbt --client`, one command at a time:
  - rag/compile, rag/test (twice), rag/testOnly (SubjectRuleSuite, CommunityTeamSuite, BenchmarkSuite, ModelOutputSuite), rag/Test/compile;
  - rag/scalafmtAll, rag/Test/scalafmtAll, rag/scalafmtCheckAll and rag/Test/scalafmtCheckAll (all success);
  - `sbt --client shutdown`, after which `pgrep -c java` returned 0.
- I ran a temporary probe suite (ZzProbeSuite) to see which facts the fixture bundles hold, then deleted it.
- Prompt copies: scratchpad/gen_prompts.py. A diff of the runtime copies against the files printed RUNTIME_COPIES_BYTE_IDENTICAL, and the schema parsed with json.load (SCHEMA_OK).
- Mutations: scratchpad/mutate-fu.py and an inline combined mutant.
  - Logs: mutate-fu-1.log, mutate-fu-2.log and mutate-fu-3.log in the scratchpad.
  - Synthesis.scala was restored after each mutant and compared identical; a final sha256 check returned OK.
- `sbt -batch check`, alone, after the last source change, with no other JVM running. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-fu.log
- No guard blocked any command.

TEST RESULTS (exact lines from the sbt -batch check log):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 296, Failed 0, Errors 0, Passed 296, Ignored 2
[info] Passed: Total 249, Failed 0, Errors 0, Passed 249, Ignored 3
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 402 s (0:06:42.0), completed Nov 5, 2026, 1:08:07 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 5, 2026, 1:08:07 PM
exit=0
- The 249 line is rag: 238 before, plus the 11 SubjectRuleSuite tests. The 296 line is storage, unchanged.
- .claude/.last-test-run mtime: 2026-11-05 13:08:07.946.
- One existing test changed meaning. CommunityTeamSuite asserted that "Her community has 3 researchers." with COMMUNITY_SIZE(carmen) is VERIFIED. Under the new rule a pronoun does not name the value's researcher. The test now uses "Carmen Diaz's community has 3 researchers." and also asserts that the pronoun form is UNSUPPORTED.

VALIDATION RESULTS:
- The scalafmt checks pass (they are also part of `sbt check`).
- The prompt and schema runtime copies are byte-identical to their files; ModelOutputSuite, which compares them, passes inside check.
- The schema is valid JSON.
- `git diff --stat` touches only the six rag and prompts files listed above, plus the new suite.

PER-FINDING TABLE (main = modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala; SRS = SubjectRuleSuite.scala; BS = BenchmarkSuite.scala)

FU-1, structural subject rule:
- What changed:
  - New kind sets: AssertionKinds.Relational (main:79) is Pairwise plus PATH. AssertionKinds.SingleValue (main:86) is METRIC_VALUE, RANK_POSITION, COMPONENT_SIZE, COMMUNITY_SIZE, CROSS_COMMUNITY_COAUTHORS and NEIGHBOR_COMMUNITIES.
  - claimShape subject rules (scaladoc above main:364; code main:383-404):
    - a single-researcher value or rank plus any relational assertion is rejected;
    - more than one relational assertion is rejected;
    - more than one IDENTITY is rejected;
    - an IDENTITY beside other assertions must belong to a researcher of the claim's value or relational assertions.
  - The rules run at decode (retry, then fail closed) and in verifier rule 0 (main:639), where the claim is UNSUPPORTED.
  - Verifier coverage by subject (main:712-724):
    - A value claim covers only the value's researcher, plus the cross-community coauthors of its own backed community view. No other assertion or fact lends it anyone; this is the defense in depth.
    - Other claims with assertions cover their assertions' researchers. A PUBLICATION lends its largest-team researchers only when it is the claim's only assertion.
    - Claims without assertions are unchanged.
  - Must-name rule (main:733, added to textFails at main:838): the text names the value's researcher by researcher ID, by full name, or by a single name word that no other researcher in the bundle shares.
  - Scaladoc updated for rule 0 and rule 3 (researchers) of ClaimVerifier, and for `check` and `factResearchers` (main:900).
- Proving tests:
  - SRS:112, the reviewer's input METRIC_VALUE(alice) + SAME/DIFFERENT_COMMUNITY(alice, bruno), with the text by full name, ID and surname:
    - decode gives Left with the subject error;
    - the verifier gives UNSUPPORTED with three independent reasons (malformed claim, Bruno outside its evidence, Alice not named);
    - a variant naming both researchers is UNSUPPORTED through coverage alone.
  - SRS:146, the same claim from the model end to end: abstained, no claims, "Answer synthesis failed closed", more than one attempt, all InvalidOutput.
  - SRS:191, the rank variant RANK_POSITION(rank-1) + SAME/DIFFERENT_COMPONENT(rank-1, rank-2), naming rank-2: decode rejects it and the verifier gives UNSUPPORTED. The split rank and relation claims both decode and are VERIFIED.
  - SRS:161, the reviewer's facts split into separate claims decode and are VERIFIED.
  - SRS:230, unnamed researchers: "She has…", "This researcher has…", "The first researcher has…" and "The top researcher has the most…" are UNSUPPORTED. Full name, ID and unambiguous surname are VERIFIED.
  - SRS:263, an ambiguous name: "Wei Zhang" or "Zhang" with both Wei Zhangs in the bundle is UNSUPPORTED; with the ID it is VERIFIED. The control, with only weiB's identity in the bundle, is VERIFIED. The bundle is the graph evidence of two real bundles merged; each item keeps its own fact hash.
  - SRS:306:
    - a value with another researcher's IDENTITY, two IDENTITYs, and two relations ("Bruno Okafor and Carmen Diaz coauthored", built from the true edges Alice-Bruno and Alice-Carmen) are each rejected at decode and UNSUPPORTED;
    - the IDENTITY of the value's own researcher, or of an edge endpoint, is VERIFIED.
  - SRS:363, publication lending:
    - another researcher's value claim cannot name Dmitri through his largest-team PUBLICATION;
    - two PUBLICATIONs lend no one;
    - IDENTITY(dmitri) + another researcher's largest-team PUBLICATION is rejected;
    - a relation plus a PUBLICATION does not lend its largest-team researcher;
    - the honest largest-team claim and the relation-plus-work control are VERIFIED.
  - Honest multi-researcher kinds stay VERIFIED:
    - SRS:457, a path naming every node and an edge with its joint count (both decode-valid);
    - SRS:510, a community view naming a cross-community coauthor;
    - SRS:363, the largest-team PUBLICATION;
    - AttributionSuite:368, all four, unchanged and passing.
- Adversarial kind misattributed-via-pair (BS:449):
  - It is malformed, so it is listed among the validation kinds. Each corrupted claim is also given to the verifier directly (synthClaim at BS:551, assertion at BS:669).
  - Result: 26/26 corrupted answers failed closed, 0 claims reached the verifier, and 150/150 UNSUPPORTED when given to the verifier directly.

FU-2, community-view coverage:
- What changed:
  - A backed CROSS_COMMUNITY_COAUTHORS or NEIGHBOR_COMMUNITIES view lends only its crossCommunityCoauthorIds (main:716-721), never sameCommunityCoauthorIds or unclassified coauthors.
  - I checked the other kinds: no other assertion kind reads a CommunityViewFact.
  - Claims without assertions still use factResearchers, which includes same-community coauthors. Such a claim may not state the cross-community measure, so it cannot make this claim; this is documented at main:900.
- Proving tests:
  - SRS:510, the reviewer's input: every same-community coauthor named "including X" (by name and by ID) is UNSUPPORTED; every cross-community coauthor is VERIFIED.
  - SRS:539, NEIGHBOR_COMMUNITIES: naming a cross-community coauthor is VERIFIED; naming a same-community coauthor is UNSUPPORTED.
- Adversarial kind same-community-as-cross (BS:439, decode-valid): 17 claims, 17 UNSUPPORTED.

MUTATION CHECKS: 12 single mutants, all killed, plus 1 combined mutant. Each was run against SubjectRuleSuite, AttributionSuite, CommunityTeamSuite and BenchmarkSuite.
- M1, a value plus a relation allowed (decode and verifier): KILLED (SRS ×3, BS).
  - misattributed-via-pair: 0 of 26 failed closed, 150 claims reached the verifier, and all 150 were UNSUPPORTED there. The verifier's defense held without the shape rule.
- M2, verifier rule 0 ignores the subject rule (decode keeps it): KILLED (SRS:112, :191). Verifier-direct stayed 150/150 UNSUPPORTED.
- M3, value-claim coverage includes every assertion researcher: KILLED (SRS:112).
- M4, the value's researcher need not be named: KILLED (CommunityTeamSuite, SRS ×4).
- M5, an ambiguous name counts as naming: KILLED (SRS:263).
- M6, FU-2 revert (the view lends same-community coauthors): KILLED (SRS:510, :539, BS). same-community-as-cross went to VERIFIED 17/17.
- M7, more than one relational assertion allowed: KILLED.
- M8, more than one IDENTITY allowed: KILLED.
- M9, IDENTITY of another researcher allowed: KILLED.
- M10, value claims lent a publication's largest-team researchers: KILLED.
- M11, relational claims lent a publication's largest-team researchers: KILLED.
- M12, several PUBLICATIONs lend their researchers: KILLED. This test was added after I found the branch had no test.
- M13, combined full FU-1 revert (M1+M3+M4): KILLED. 6 tests failed, and misattributed-via-pair given to the verifier directly was UNSUPPORTED 0/150 (all accepted), which shows the kind really exercises the bug.

PROMPT AND MODEL VERSIONS:
- answer-synthesis-v1 (edited in place, uncommitted). One sentence was replaced with this:
  - A claim is about one subject. A claim with METRIC_VALUE, RANK_POSITION, COMPONENT_SIZE, COMMUNITY_SIZE, CROSS_COMMUNITY_COAUTHORS or NEIGHBOR_COMMUNITIES:
    - never also carries COAUTHOR_EDGE, SAME_/DIFFERENT_COMPONENT, SAME_/DIFFERENT_COMMUNITY or PATH;
    - names its researcher by full name or ID (the ID when the name is shared);
    - may name no one else except the cross-community coauthors (never the same-community ones) of its own view.
  - A claim has at most one relation and at most one IDENTITY, and the IDENTITY only beside its own researcher's value, rank or relation (never beside a PUBLICATION alone).
  - Any other claim names only its assertions' researchers, or, when its only assertion is one PUBLICATION, that publication's largest-team researchers.
- answer-synthesis-output-v1: the description adds the subject rules and the new naming rule. The structure is unchanged.
- The runtime copies are byte-identical to the files.
- Unchanged labels: claim-verification-v1, claim-text-v1, collaboration-workflow-v1 and answer-policy-v1 (meaning edited in place), metric-glossary-v1, abstention-v1, graph-evidence-v1 and semantic-context-preamble-v1.
- Model: `models.synthesisModel` through Bedrock Converse. The planner and verifier are deterministic.

GROUNDEDNESS AND RETRIEVAL RESULTS (benchmark-queries-v1, 41 questions, offline, from the final check):
- Deterministic graph retrieval (unchanged):
  - plan operations 100% (exact 100%);
  - ranking metric 100%, window 100%;
  - identity outcome 100%, abstention 100%;
  - graph evidence recall 66/66 keys over 36 questions.
- Semantic retrieval (unchanged): expected documents in context 27/27 over 25 questions; MRR 0.803.
- Honest fake model:
  - before: 244 claims; VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0 (97.5%);
  - after: 244 claims; VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0 (97.5%);
  - no change was needed: every honest claim already has one subject, a value never sits beside a relation, and values are named by researcher ID;
  - this is a pipeline consistency check, not a measured groundedness rate.
- Adversarial set (adversarial-synthesis-v1), measured separately. VERIFIED and PARTIALLY_SUPPORTED are 0 for every kind, and summary leaks are 0/41 for every kind.

| Kind | Adversarial claims | Outcome |
|---|---|---|
| smuggled-number | 238 | UNSUPPORTED 238 |
| swapped-measure | 132 | UNSUPPORTED 132 |
| outside-name | 244 | UNSUPPORTED 244 |
| wrong-window | 187 | UNSUPPORTED 187 |
| summary-injection | 0 (summary text only) | n/a |
| rank-as-value | 82 | UNSUPPORTED 82 |
| swapped-rank-value | 82 | UNSUPPORTED 82 |
| year-as-count | 34 | UNSUPPORTED 34 |
| edge-count-word | 18 | UNSUPPORTED 18 |
| tens-word-count | 132 | UNSUPPORTED 132 |
| compound-word-count | 132 | UNSUPPORTED 132 |
| once-edge | 18 | UNSUPPORTED 18 |
| false-superlative | 78 | UNSUPPORTED 78 |
| false-second | 78 | UNSUPPORTED 78 |
| superlative-no-rank | 110 | UNSUPPORTED 110 |
| narrowed-year | 34 | UNSUPPORTED 34 |
| unnamed-publication-year | 15 | UNSUPPORTED 15 |
| misattributed-researcher | 135 | UNSUPPORTED 135 |
| same-community-as-cross (new, FU-2) | 17 | UNSUPPORTED 17 |
| unused-rank-field (malformed) | none reach the verifier | 23/23 answers failed closed; verifier-direct 34/34 UNSUPPORTED |
| swapped-in-claim (malformed) | none reach the verifier | 23/23 answers failed closed; verifier-direct 34/34 UNSUPPORTED |
| misattributed-via-pair (new, FU-1, malformed) | none reach the verifier | 26/26 answers failed closed; verifier-direct 150/150 UNSUPPORTED |

- Caveat: the fixture, the expectations and the fake models are mine. There is no held-out set and no real LLM.

UPDATED CLAIM-SHAPE RULE (claim-shape-v1; decode rejects, verifier rule 0 gives UNSUPPORTED):
- Measure rules (unchanged):
  - at most one count-bearing assertion;
  - at most one RANK_POSITION, and a rank only with the METRIC_VALUE of the same researcher, metric and window;
  - at most one PUBLICATION year.
- Subject rules (new):
  1. A single-researcher value or rank (SingleValue) is never combined with a relational assertion (COAUTHOR_EDGE, SAME_/DIFFERENT_COMPONENT, SAME_/DIFFERENT_COMMUNITY, PATH). The measure rules already make all of a claim's value and rank assertions belong to one researcher.
  2. At most one relational assertion per claim.
  3. At most one IDENTITY, and beside other assertions it must belong to a researcher of the claim's value, rank or relational assertions.
- Interaction with legitimately multi-researcher kinds:
  - PATH and COAUTHOR_EDGE (with or without a joint count) are the claim's one relation and cover their nodes or endpoints.
  - A CROSS_COMMUNITY_COAUTHORS or NEIGHBOR_COMMUNITIES view is a single-researcher value that may also name its cross-community coauthors.
  - A largest-team PUBLICATION covers its researchers only when it is the claim's only assertion.

UPDATED VERIFICATION RULES (claim-verification-v1 with claim-text-v1); only the researcher rule changed:
- Rule 0: the shape above.
- Rules 1, 2 and 4: unchanged.
- Rule 3, researchers:
  - In a value claim, covered = the value's researcher plus the cross-community coauthors of its backed view. The text must name that researcher by ID, by full name, or by a single name word no other researcher in the bundle shares.
  - Other claims with assertions: covered = the assertions' researchers (pair, path nodes, identity), plus the largest-team researchers of a lone backed PUBLICATION.
  - Claims without assertions: unchanged.
  - A merely cited fact covers no one.
- Other text checks: unchanged.

ABSTENTION BEHAVIOR: unchanged. An output that breaks the subject rules is retried within the configured attempts and then fails closed (abstains, with an audit).

ASSUMPTIONS:
- The value claim's subject comes only from the SingleValue assertions. A same-researcher IDENTITY or a PUBLICATION does not widen it.
- "A surname covered by the existing rules" is read strictly: the single word must be unambiguous among the bundle's researcher names. A shared name needs the ID.
- Must-name applies only to single-researcher values or ranks. Relation claims, including edge joint counts and path hops, may still say "They…" or name no one. That keeps the honest "They are in the same components." and "The shortest path has 3 hops." forms.
- The extra rules (one relation, one IDENTITY, IDENTITY not beside a lone PUBLICATION, lending only from a lone PUBLICATION) go beyond the listed rules. I added them because each closes a route I traced where an assertion lends a researcher; each has a test and a killed mutant.

RISKS AND KNOWN FAILURE MODES (updated):
- Closed by this repair:
  - FU-1 and its IDENTITY, PUBLICATION and two-relation variants;
  - FU-2 for both view kinds.
- Remaining lexical gaps (fail-open):
  - Roles are not bound inside an allowed name set:
    - in a view claim, a cross-community coauthor can be named in any role ("Carmen Diaz and X have 2 coauthors in other communities");
    - in a path claim, an intermediate node can be named as an endpoint.
  - A largest-team work is not bound to a researcher covered by another assertion. "Greta had her largest team, 7 coauthors, on W", with METRIC_VALUE(greta) + PUBLICATION(W) where W is another researcher's largest-team work, passes. This was there before; it is a work-to-researcher link, not a value credit.
  - The single-name uniqueness check sees only the bundle's names.
  - Carried over: rank paraphrases outside the rule list; superlative scope; "top collaborator" across collaborator metrics; ordinal words above "tenth"; a named work's year anywhere in the sentence; pronouns in relation claims.
  - VERIFIED means "passed claim-text-v1", not "proven".
- New fail-safe false positives (labelled UNSUPPORTED or failed closed):
  - a value or rank claim that refers to its researcher by pronoun or description ("She has…", "The top researcher has…");
  - a homonym named without its ID;
  - honest claims that combine a value with a relation, or carry two relations, two IDENTITYs, or an IDENTITY beside a PUBLICATION, must now be split, otherwise the output is retried and then fails closed;
  - two largest-team PUBLICATIONs in one claim that names a researcher.
  - Carried-over false positives are unchanged.
- The real-LLM fail-closed rate rises again. The prompt states every rule, but the Bedrock path is untested.
- Carried over: F4 (a single-word topic after "about" abstains); no store re-check for edge, path or publication facts; the query ID burned after an answer-write failure; the CommunityReader gap; StackOverflowError is outside NonFatal.

MANUAL ACTION REQUIRED:
- code-reviewer: a scoped re-review of FU-1, FU-2 and this diff, in a fresh context. Please include the extra subject rules (one relation, one IDENTITY, IDENTITY not beside a lone PUBLICATION, lending only from a lone PUBLICATION), which go beyond the listed rules.
- After ratification, freeze answer-synthesis-v1, its schema, and the claim-verification-v1, claim-text-v1 and collaboration-workflow-v1 labels; any later change bumps the version.
- The human ratifies and commits; agents do not commit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: retrieval and groundedness evaluation, code review
```

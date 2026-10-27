# Phase 05 review report: code-reviewer (round 1)

Archived verbatim by the orchestrator.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 05 review, entity resolution: everything uncommitted under `modules/entity-resolution/**` against HEAD 46cc1a3 (`/home/daniel/Projects/ScholarChain/docs/agent-runs/phase-05/prompt.md`). I checked the claims in `/home/daniel/Projects/ScholarChain/docs/agent-runs/phase-05/agent-report.md` against the code.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `git status --porcelain -uall`. Only untracked files: 37 under `modules/entity-resolution/**` and 2 under `docs/agent-runs/phase-05/`. No tracked file is modified.
- `find`, `rg`, `cat`, `jq` and Read over every new main file, the prompt and schema resources, the config, the review-queue manifest, and the resolver, adjudication, evaluation, review-queue and leakage suites.
- `rg` over `datasets/samples/**` and the Hadoop source normalizers.
- `ls -l --time-style=full-iso` on the `.claude/.last-test-*` markers. `find -newer .claude/.last-test-run` over the module found no file newer than the marker.
- `jq` and `rg` over the agent's scratchpad run outputs (`.../scratchpad/v2-none/run=run-3fd66c95…/`).
- The guard blocked `pgrep -af sbt`, `sbt`, `xargs` and `cd` as outside the reviewer allowlist. I did not retry them.
TEST RESULTS: Not run; the reviewer is read-only and `sbt` and `pgrep` are blocked for this role. Observed instead: `.last-test-attempt` is at 22:52:32 and `.last-test-run` at 22:57:42. That gap matches the reported 311 s `sbt check`, and no entity-resolution file is newer than the passing marker. I could not confirm the 82/82 count independently.
VALIDATION RESULTS (gate items):
1. Exact-ID conflicts: partly met. Differing ORCIDs give CONFLICT and two researchers. Transitive merges across ORCIDs or cannot-links are blocked (Clustering.scala:76-87; ResolverSuite tests at lines 116 and 129). However, ORCID seeding overrides CONFLICT and REJECTED pair outcomes when the two mentions share an ORCID (finding 1).
2. LLM adjudication: met, with one minor gap.
   - Only UNRESOLVED in-band scores reach the adjudicator (MatchPolicy.scala:162, Resolver.scala:153).
   - ABSTAIN and invalid responses stay UNRESOLVED.
   - Invented IDs, unknown keys, and text before or after the JSON are refused; the tests cover each case.
   - The port gets only a copy of the request and cannot touch source records; there is also a test that source records are byte-identical after a run.
   - The cache key covers input hash, prompt version, model version, and policy version (Adjudication.scala:264-278, 361).
   - Gap: duplicate keys (finding 6). Cache keys use a version label only (finding 7).
3. Traceability: met. Every committed queue item verifies its `itemHash`. Both source record IDs are present in `datasets/samples/**/*.ids.tsv` and in provenance (ReviewQueueSuite:88-107). The committed queue has 38 synthetic-flagged lines, which matches the report.
4. Gold labels: met, with a robustness gap. The floor of 200 eligible HUMAN, non-AMBIGUOUS, non-synthetic pairs is enforced (Evaluation.scala:241-242, 352) and the 199/200 boundary is tested. Metrics are reported separately per entity kind and per match path. `gold/labels/` contains only `.gitkeep`. Gaps: findings 3 and 5.
5. Leakage, verified by me independently: no leakage found.
   - None of the 13 synthetic dblp names (Varnquist, Quellen, Okonkwo-Lind, Méridan, Ombrelle, Aranwyn, Kitahame, Torvay, El-Varro, Fenwright, Dovanek, Haverstrom) appears in main code; the only mention is "T. Quellen" in a doc comment (Features.scala:94).
   - No synthetic ORCIDs (0000-0000-…), record keys, or DOIs appear in main code.
   - The matching packages (input, text, ids, features, policy, adjudication, resolve, pipeline) import neither `scholarchain.er.review` nor `scholarchain.er.evaluation`, and nothing reads `syntheticSourceRecord`.
   - The rules are generic dblp and ORCID semantics, not keyed to records. `DBLP_HOMONYM_DISTINCT` and `ORCID_EQUAL_DBLP_HOMONYM_DISAGREE` apply to any four-digit dblp suffix.
   - The synthetic precision of 0.714 shows no sign of fitting the weights to the fixture.
   - The source-scan test itself is weak (finding 4).
Ownership: clean. Every implementation file is under `modules/entity-resolution/**`.
VERDICT: REQUEST_CHANGES
FINDINGS:
1. major | `modules/entity-resolution/src/main/scala/scholarchain/er/resolve/Clustering.scala:58-66` with `Resolver.scala:236-240` and `Resolver.scala:441`
   - Problem: `seedOrcids()` merges every mention that shares an ORCID before any cannot-link is recorded. A pair the policy ruled CONFLICT (`ORCID_EQUAL_DBLP_HOMONYM_DISAGREE`, MatchPolicy.scala:173-179) or REJECTED (`SAME_RECORD`, MatchPolicy.scala:169-170) is therefore already in one cluster.
   - Failure input: two dblp mentions, "Ilsa Varnquist 0001" and "Ilsa Varnquist 0002", both carrying ORCID O. Or one OpenAlex or Crossref work whose two authorships carry the same ORCID.
   - Impact:
     - Both mentions get researcher `orcid:O` with assignment outcome ACCEPTED, and one CanonicalResearcher covers both.
     - The pair's MatchDecision says CONFLICT, yet its target is the same researcher as side a.
     - In the same-record case, two coauthors collapse into one researcher, and the real coauthor edge becomes a self-pair that is dropped downstream.
     - The only signal is the reason code `CLUSTER_HAS_INTERNAL_CONFLICT` and a count, so this is a declared exact-ID conflict merged anyway, which is what gate item 1 forbids.
     - The agent report's claim that "every REJECTED or CONFLICT pair is a cannot-link" is false for this case.
     - No test covers it; the real sample happens to show `orcidGroupsWithInternalConflict: 0`.
   - Fix direction: seed ORCID groups subject to the cannot-links, or emit CONFLICT and leave unmerged any mention whose ORCID group contains a CONFLICT or REJECTED pair. Add a feature test.
   - Owner: entity-resolution-engineer
2. major | `modules/entity-resolution/src/main/scala/scholarchain/er/policy/MatchPolicy.scala:180-181` and `Clustering.scala:58-66`
   - Problem: ORCID equality gives ACCEPTED (ExactId, 0.99) and unconditional seeding with no name-compatibility guard. ORCIDs on OpenAlex and Crossref authorships flow into `mention.orcid` (`modules/hadoop/.../sources/OpenAlexNormalizer.scala`, `CrossrefNormalizer.scala`). OpenAlex is algorithmically assembled, and the module's own reliability prior is 0.75.
   - Failure input: an OpenAlex authorship "Wei Zhang" misattributed ORCID X, plus a dblp mention "Maria Rossi" with ORCID X. The names are fully incompatible (`familyEqual`=0, not reordered), yet the pair is accepted and merged.
   - Impact: an unguarded over-merge path that corrupts researcher identity and every graph metric built on it. The agent listed this as a risk but did not mitigate it.
   - Fix direction: an equal ORCID with incompatible names becomes CONFLICT and is not seeded. Add a test.
   - Owner: entity-resolution-engineer
3. major | `modules/entity-resolution/src/main/scala/scholarchain/er/review/ReviewQueue.scala:228-230` (with lines 135 and 236-244)
   - Problem: `--samples` is optional and falls back to an empty synthetic set, so the synthetic-record exclusion fails open.
   - Failure input: regenerating the queue without `--samples`. MANUAL ACTION 2 in the agent report tells the operator to regenerate the queue.
   - Impact:
     - All 38 items that touch the agent-authored synthetic records become gold-eligible (`Evaluation.scala:238-242`).
     - Neither the queue manifest's `configHash` nor its parameters record the samples root or the synthetic-ID set, so the omission cannot be detected from the artifacts.
     - The committed-queue test (ReviewQueueSuite:88-107) does not cross-check the flags against the sidecars.
     - The committed queue itself is correct.
   - Fix direction: make `--samples` required, or refuse when it is absent. Record the synthetic-set hash in the manifest. Test that the committed flags equal `SyntheticSamples.sourceRecordIds`.
   - Owner: entity-resolution-engineer
4. minor | `modules/entity-resolution/src/test/scala/scholarchain/er/LeakageSuite.scala:28-39`
   - Problem: the scan only forbids five label-API strings (`scholarchain.er.evaluation`, `GoldLabel`, `gold/labels`, `labelSource`, `er-gold-label`).
   - Failure input: matching code containing `if (name.familyKey == "varnquist")`, a hardcoded dblp key, DOI or ORCID from the samples, a read of `syntheticSourceRecord`, or a read of `review-queue/*.jsonl`. All of these pass the test.
   - Impact: the test does not prove gate item 5. The absence of leakage rests on this manual review only.
   - Fix direction: also scan the matching packages for every family name, dblp key, DOI and ORCID listed in `datasets/samples/**/*.ids.tsv`, the synthetic XML and the committed queue. Forbid `scholarchain.er.review`, `syntheticSourceRecord` and `review-queue` outside the review and evaluation packages.
   - Owner: entity-resolution-engineer
5. minor | `modules/entity-resolution/src/main/scala/scholarchain/er/evaluation/Evaluation.scala:352` (and 396-401)
   - Problem: GOLD mode is decided on the combined count across entity kinds.
   - Failure input: 199 eligible RESEARCHER labels plus 1 WORK label.
   - Impact: the report is GOLD, and WORK metrics with n=1 sit under a GOLD header. The same applies to per-path slices.
   - Fix direction: mark mode or sufficiency per kind, at minimum per slice.
   - Owner: entity-resolution-engineer
6. minor | `modules/entity-resolution/src/main/scala/scholarchain/er/adjudication/Adjudication.scala:101-107`
   - Problem: duplicate JSON keys are not refused; `ujson.read` keeps the last value. The agent disclosed this.
   - Failure input: `{"decision":"ABSTAIN",…,"decision":"ACCEPT"}`.
   - Impact: validated as ACCEPT, which contradicts the claim of a strict validator.
   - Owner: entity-resolution-engineer
7. minor | `modules/entity-resolution/src/main/scala/scholarchain/er/adjudication/Adjudication.scala:361` (and 320-339)
   - Problem: the cache key uses the prompt version label, not a hash of the template and schema text.
   - Failure input: editing `er-adjudication-prompt-v1.txt` or the response schema without bumping `Version`.
   - Impact: stale cached adjudications are served for the new prompt.
   - Fix direction: include `ContentHash` of the rendered template and schema in the key, or have a test pin it.
   - Owner: entity-resolution-engineer
ASSUMPTIONS:
- ujson keeps the last value for duplicate keys; the agent's report agrees.
- I did not re-execute the tests. Test-pass claims rest on the marker timestamps and the agent's quoted output.
- Prompt and schema placement under `modules/entity-resolution/**` follows the work order and is pending human confirmation.
RISKS:
- The policy was developed with the decisions on all 86 sample candidates visible, including the 48 non-synthetic items that are the intended gold pool. That is a test-set contamination risk, which I cannot verify either way. Recommendation: draw the 200+ gold pairs from the new, larger sample that is needed anyway, which the policy author has not seen.
- Run IDs do not change with uncommitted ER code changes: `er-fake` and `v2-fake` share `run-9a53108a…`, and a second run overwrites the same directory. Phase evidence must be regenerated after commit.
- The resolver runs in memory in a single JVM (disclosed). The LLM path has been exercised only with the fake.
MANUAL ACTION REQUIRED: The human decides whether finding 2 stays major. The spec's "exact identifiers first" permits accepting on ORCID, and I rated it major because nothing guards against misattributed ORCIDs.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes findings 1-7 to entity-resolution-engineer. Re-review after repair, including new feature tests for findings 1-3. The gold-set gate stays open until 200 or more eligible human labels exist.

# Phase 05 review report: code-reviewer (round 2)

Archived verbatim by the orchestrator.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 05 re-review, round 2. Scope: everything uncommitted under `modules/entity-resolution/**` against HEAD 46cc1a3. I checked round-1 findings 1-7 against the code, not the repair report, then reviewed the repair for regressions and re-checked gate item 5 (leakage). Inputs read: /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-05/prompt.md, review-report.md, agent-report-02.md, repair-01.md.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `git status --porcelain -uall`: only untracked files, all under `modules/entity-resolution/**` plus 5 under `docs/agent-runs/phase-05/`. No tracked file is modified.
- Read (in full): OrcidGroupGuard.scala, Clustering.scala, Resolver.scala, MatchPolicy.scala, Normalize.scala, Features.scala, ReviewQueue.scala, Adjudication.scala, Evaluation.scala (lines 180-467), ResolveCli.scala (lines 170-303).
- Read tests: OrcidGuardSuite, NameVariantsSuite, MatchPolicySuite, ReviewQueueSuite, LeakageSuite, part of ResolverSuite, and the new AdjudicationSuite tests.
- `rg` over main code for the synthetic family names, `0000-0000`, `10.5555` and `scholarchain-synthetic`: no hits.
- `rg` over datasets and the review queue for the new doc-comment names (Halvorsk, Bexa, Rubio, Rossiter, Zhaolin): no hits.
- `rg` for synthetic-set and contested-group usage.
- `cat` on the ORCID synthetic sidecar and the queue manifest; `jq` over the synthetic Crossref family names and the queue raw names.
- `ls -l --time-style=full-iso` on the test markers, and `find -newer .claude/.last-test-run` over the module: no module file is newer than the marker.
- The guard blocked three commands: `cd`, and two `rg`/`grep` calls whose quoted `|` or `\|` it split as separate commands. I did not retry them; I used Read and `rg -e` instead.
TEST RESULTS: Not run (the reviewer is read-only; I did not start sbt). Observed instead: `.last-test-attempt` is at 23:23:49 and `.last-test-run` at 23:28:59. That 310 s gap matches the reported `sbt check` elapsed time, and no ER file is newer than the passing marker. I could not confirm the 113/113 count independently.

VALIDATION RESULTS (round-1 findings, checked in code):

1. ORCID seeding overrode CONFLICT and REJECTED pairs (major): FIXED.
   - Before seeding, `OrcidGroupGuard.evaluate` (OrcidGroupGuard.scala:53-80) decides every pair of mentions in each shared-ORCID group, whether or not a candidate exists. It uses the same `policy.researcher(Features.researcher(...))` as the candidate path.
   - With equal ORCIDs a rule always decides (MatchPolicy.scala:185-207). The inputs those rules read (SameSourceRecord, OrcidEqual, DblpHomonymConflict, NameVariantCompatible) are all symmetric, so the guard and the candidate path cannot disagree because of a/b order.
   - What happens to a contested group:
     - it is not seeded (Clustering.scala:62-70);
     - all of its pairs are cannot-linked (Resolver.scala:264-267);
     - its accepted candidates become CONFLICT (Resolver.scala:245-254);
     - its ORCID anchors no researcher ID (Resolver.scala:303);
     - its members' assignments are CONFLICT (Resolver.scala:481).
   - Transitive merges are blocked:
     - Through a non-ORCID bridge (A-D accepted, then D-B): `blocker` checks the merged cluster's members against the other root's cannot set (Clustering.scala:87).
     - Through a different-ORCID bridge: the ORCID-set check at Clustering.scala:85 blocks it.
     - As a backstop, an invariant throws if any cluster holds a cannot-linked pair (Resolver.scala:291-296).
   - I found no remaining merge path for mentions whose group contains a CONFLICT or REJECTED pair.
2. Equal ORCID accepted without a name guard (major): FIXED.
   - `ORCID_EQUAL_NAME_INCOMPATIBLE` (MatchPolicy.scala:198-205) fires on `name.variantCompatible` = 0 (Features.scala:169). The feature is omitted only when a name is empty, which is the same as rule V0.
   - I traced `NameVariants.compatible` (Normalize.scala:348-378). It rejects: "Wei Zhang"/"Maria Rossi", "Rune Halvorsk"/"K. Halvorsk", "Wen"/"Wei", "Bob"/"Robert", and disjoint family names. It accepts: initials, "Family, Given", diacritics, case, a middle initial, reordering, family-first with an initial, compound or hyphenated family names, and the dblp suffix.
   - Swapping applies to one side at a time, and family-name compatibility (a subset check) and given-name compatibility (in-order subsequence) are symmetric. NameVariantsSuite tests both directions.
   - The rule is conservative, not over-permissive. For example, it treats "Rune H."/"Rune Halvorsk" (a family-name initial) as incompatible. That is an under-merge risk (see RISKS).
3. Review queue failed open without `--samples` (major): FIXED for the reported failure input.
   - `--samples` is required (ReviewQueue.scala:255-257).
   - A non-directory, a root with no sidecars, or a synthetic sidecar with no IDs is refused (ReviewQueue.scala:102-117).
   - The manifest records `samplesRoot`, `syntheticIdSetHash` and `syntheticIdCount`. The committed manifest shows count 12, which matches 3 Crossref + 8 dblp + 1 ORCID sidecar IDs.
   - ReviewQueueSuite:162-177 checks that the committed flags equal the flags recomputed from the sidecars.
   - A narrower fail-open path remains (new finding A).
4. Weak leakage scan (minor): FIXED.
   - The scan now covers identifiers from the sample `.ids.tsv` files, the synthetic XML and the queue, plus folded family tokens, as whole words or substrings.
   - The review and queue APIs are forbidden outside the review and evaluation packages.
   - A planted-leak test proves the scan detects leaks. `CommonWords` is empty and checked against the token set.
   - The queue covers the synthetic Crossref names (Okonkwo-Lind, Ombrelle, Quellen/Qüellen, Varnquist).
5. Gold mode decided across kinds (minor): FIXED.
   - Each kind has its own mode, and `--require-gold` passes only on GOLD (Evaluation.scala:394-405, 453-456).
   - Every slice carries a `sufficiency` value (Evaluation.scala:259-267).
6. Duplicate JSON keys accepted (minor): FIXED.
   - `StrictJson` refuses a repeated key at any depth (Adjudication.scala:186-227).
   - The test covers a top-level duplicate, the same value repeated, and a nested duplicate (AdjudicationSuite:262-279).
7. Cache key used only the version label (minor): FIXED.
   - The key now includes the template and schema content hashes (Adjudication.scala:326-342).
   - A test pins both hashes to `er-adjudication-prompt-v1`.
   - v1 cache entries are skipped (Adjudication.scala:368-369).
   - The run manifest records both hashes (ResolveCli.scala:237-238).

Gate item 5 (leakage), re-checked by me on the new code: no leakage found.
- OrcidGroupGuard, Resolver, Clustering, MatchPolicy and NameVariants import nothing from `review` or `evaluation`.
- No synthetic name, ORCID, DOI or dblp key appears in main code.
- The new doc-comment names (Halvorsk, Bexa, Rubio Sanz, Rossiter, Zhaolin) appear nowhere in `datasets/**` or the queue.
- The name rule is generic and keyed to no record.
- The fake adjudicator reads only request features.
- ResolveCli exposes no label, queue or sample option, and a test enforces this.

Regression review:
- Determinism: guard findings are sorted by ORCID and by IdOrdering. Cannot-links are stored in sets. Researcher IDs are computed from sorted members.
- Provenance: assignments list the partner mentions from the findings. The manifest records the policy, features, prompt and name-rule versions and hashes.
- Hardcoded values: none that belong in environment configuration. `MinimumGoldSlicePairs` = 30 is a reporting rule and is disclosed.
- Ownership: clean.

VERDICT: APPROVE (no unresolved critical or major finding; two new minor findings below). This is code review only. The gold-set gate stays open: there are 0 human labels.

FINDINGS:

A. minor | `modules/entity-resolution/src/main/scala/scholarchain/er/review/ReviewQueue.scala:102-133`
- Problem: the synthetic-set loader still fails open in two ways.
  - A `--samples` root that is a real directory with only non-synthetic sidecars returns an empty set with no error.
  - Any sidecar whose flag line is not exactly `synthetic: true` (for example `synthetic: "true"`, `synthetic: yes`, a trailing comment, or a missing line) counts as non-synthetic.
- Failure input: `ReviewQueueCli --samples datasets/samples/openalex ...`. It succeeds with 0 synthetic IDs, and every item touching a synthetic dblp or Crossref record becomes gold-eligible.
- Impact:
  - The manifest's `syntheticIdCount=0` makes the error detectable after the fact, but nothing checks it. Evaluation.scala:271-275 trusts the item flags.
  - The sidecar cross-check test (ReviewQueueSuite:162-192) is bound to the one committed queue file. It will not cover the larger new queue that the 200-label gate requires.
- Fix direction:
  - Refuse any sidecar whose `synthetic:` value is not exactly `true` or `false`.
  - Have EvaluationCli recompute `syntheticIdSetHash` from `datasets/samples` and refuse a queue whose manifest disagrees, or have the queue CLI refuse a root that does not contain every sidecar for the candidate sources.
- Owner: entity-resolution-engineer

B. minor | `modules/entity-resolution/src/test/scala/scholarchain/er/resolve/OrcidGuardSuite.scala:170-185` (covers `Resolver.scala:264-267`)
- Problem: no test exercises the pairwise cannot-links for a contested group when the contested pair has no candidate and the bridge is a mention without an ORCID.
  - In the "third mention" test, the bridge v1 is itself a member of the ORCID group, and every group pair is a candidate. Their CONFLICT outcomes already cannot-link the pairs.
  - In the two "no candidate" tests, nothing links at all.
- Failure input: delete Resolver.scala:264-267. My reading is that every current suite still passes (I traced this; I did not run it). Yet A-D accepted plus D-B accepted would then merge contested members A and B. Without that cannot-link, the invariant at Resolver.scala:291-296 has nothing to catch either.
- Impact: the finding-1 guard against the transitive merge is load-bearing but untested.
- Fix direction: a test with contested mentions A and B (for example same-record or name-incompatible), no A-B candidate, and a no-ORCID mention D with accepted candidates to both. Assert that A and B get different researcher IDs and that one D link is CONFLICT with `TRANSITIVE_CANNOT_LINK`.
- Owner: entity-resolution-engineer

ASSUMPTIONS:
- I did not re-execute tests. The pass claims rest on the marker timestamps, the absence of newer module files, and the agent's quoted output.
- Finding B's "all suites still pass" claim comes from tracing every contested-group test; `rg` shows only OrcidGuardSuite touches contested groups.
- ujson's ObjVisitor passes the key as a string-like value, so `v.toString` in StrictJson gives the key text. The nested-duplicate test supports this.

RISKS:
- Under-merge. One bad pair contests the whole ORCID group and cannot-links every member pairwise. Cases that trigger it:
  - one misattributed OpenAlex iD among many correct mentions;
  - transliterated or other-script names;
  - family-name initials such as "Rune H.";
  - name changes.

  In each case, the correct mentions of a prolific researcher are split permanently for that run. This is disclosed and conservative, and the bounded sample has 0 contested groups. The human should rule on strictness with the gold set.
- Downstream (Spark) consumers must handle assignments whose outcome is CONFLICT. They are written to `assignments/` alongside ACCEPTED ones.
- The top-level mode is GOLD when RESEARCHER is gold and WORK has no labels at all. The per-kind `NOT_EVALUATED` tells them apart, but readers of the top-level mode alone may miss it.
- Nit: the Evaluation.scala:221 scaladoc still names `er-evaluation-report-v1`.
- Carried over from round 1:
  - Test-set contamination risk: draw the 200+ gold pairs from a new, unseen sample.
  - Run IDs embed HEAD 46cc1a3 while the ER code is uncommitted, so phase evidence must be regenerated after commit.
  - The ORCID group check is quadratic in group size, which does not scale to full DBLP.

MANUAL ACTION REQUIRED:
1. Rule on whether `er-name-compat-v1` is too strict, and on the whole-group cannot-link design.
2. Confirm the slice minimum of 30 and the PARTIAL_GOLD semantics.
3. Confirm the prompt placement under `modules/entity-resolution/**`.
4. Label the regenerated queue (run `run-ee540a6d…`), not any older copy.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes minor findings A and B to entity-resolution-engineer; fixing them is optional before ratification, at the human's discretion. Then come the human phase ratification and the gold-set gate, which needs at least 200 eligible human labels per kind.

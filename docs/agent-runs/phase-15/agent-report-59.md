# Phase 15 agent report 59: entity-resolution-engineer, work order 28 (contested-ORCID analysis, preflight v2)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Orchestrator verification (read-only): `git diff -- modules/entity-resolution | sha256sum` = b9754e41fea0ebc997801dee36941ad43c5bfef4f4bc8b87a246753da9971846, as reported; 2 files changed (MemoryPreflight.scala, MemoryPreflightSuite.scala).

STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: work-order-28-er.md.

TEST RESULTS:
- `sbt --client check` exit 0, 687 s; ER 152 → 159 tests; markTestRun touched. The run included storage-engineer's in-progress modules/storage tree.
- Mutation: with the old 2400/6000 coefficients restored, MemoryPreflightSuite failed 5 of 11 tests (the 4 calibration tests and the 50K projection test).
- Gold set, local run, adjudicator none: precision 1, recall 0.9497, F1 0.9742, conflict rate 0.0133, unresolved rate 0.0089. These equal the Phase 05 figures; no decision changed.
- The guard refused 4 commands; none was retried.

## Task A: contested ORCIDs (read-only)
- **Mechanism:**
  - OrcidGroupGuard (OrcidGroupGuard.scala:53-80) groups mentions by their own source ORCID (dblp, Crossref, OpenAlex). PolicyV2 rules every pair in a group of 2 or more.
  - One non-ACCEPTED pair (SAME_RECORD_ORCID_EQUAL, ORCID_EQUAL_DBLP_HOMONYM_DISAGREE, ORCID_EQUAL_NAME_INCOMPATIBLE) contests the whole group.
  - In a contested group, every pair is cannot-linked and every member's assignment becomes CONFLICT, including collateral members that are in no bad pair (Resolver:267-289, 501, 543).
- **Consequence:**
  - Each cluster holds at most one contested mention. The 1961 NOT_ACCEPTED researchers are therefore 1961 contested mentions, 1.40% of 139,941.
  - The 4.6% figure counts fragments, not people.
- **Local reproduction:** no local 10K input exists. On the er-gold-v1 sample, 2 contested ORCID groups gave 5 CONFLICT assignments: 1.3% of mentions and 3.3% of researchers.
  - 4 of the 5 are SAME_RECORD_ORCID_EQUAL (duplicated OpenAlex authorship); 1 is a collateral dblp member.
  - Contested share of ORCID mentions by source: openalex 4.9%, dblp 2.9%.
- **Plausibility (UNVERIFIED):** about 3.8% of an estimated 51k ORCID-bearing mentions (gold 4.2%). The rate is plausible and is the designed behaviour, not a defect.
  - Phase 05: all 3 EXACT_ID CONFLICTs were gold MATCH pairs. On that path the guard has so far cost recall, and its over-merge protection is unmeasured (0 NON_MATCH labels on EXACT_ID).
- **Recommendation:**
  - Keep the guard and run the aggregate commands below first.
  - If collateral members dominate, consider a later er-policy-v3 that cannot-links only the offending pair and still seeds the rest. Gold upper bound: EXACT_ID recall 17/17, overall recall 0.965.
  - Any such change needs a held-out label set with NON_MATCH pairs, and human review of the over-merge risk.

### Human decrypting reads (aggregate counts only; nothing per researcher is printed)
Field names were checked against core MatchDecision (Graph.scala:416). First confirm the part-file names with the `ls` line.
```
R=s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-83b492995bd449aa724090e410a577742f77efd22f795fef0e3b85b6e137e3fa
aws --profile ScholarChain s3 ls --recursive "$R/"
# 0. run report counts:
aws --profile ScholarChain s3 cp "$R/reports/er-run-report.json" - | jq '{clustering, researcherPairOutcomes: .researcher.byOutcome}'
#    or from the ER step stdout:
aws --profile ScholarChain s3 cp s3://scholarchain-course-logs-577638354140/logs/emr/j-074885233Q1MU7DSDLQR/steps/s-0707454VD7MLS4NYVBM/stdout.gz - | gunzip | grep -E '"(contestedOrcidGroups|transitiveConflicts|orcidResearchers|researchers|singletons|maxClusterSize|CONFLICT|ACCEPTED)"'
A="$R/assignments/part-00000.jsonl"   # add the counts of any further .jsonl parts
# 1. contested ORCIDs and group-size distribution:
aws --profile ScholarChain s3 cp "$A" - | jq -n -r 'reduce (inputs | select(.decision == "CONFLICT") | (.features["orcid.groupSize"] // 0)) as $n ({}; .[$n | tostring] += 1) | to_entries | sort_by(.key | tonumber) | (.[] | "groupSize=\(.key) contestedMentions=\(.value) contestedOrcids=\(if .key == "0" then "unknown" else (.value / (.key | tonumber)) end)"), "TOTAL contestedMentions=\(map(.value) | add // 0) contestedOrcids=\(map(select(.key != "0") | .value / (.key | tonumber)) | add // 0)"'
# 2. researchers: CONFLICT-only vs mixed (moreThanOneConflictMention must be 0):
aws --profile ScholarChain s3 cp "$A" - | jq -n -r 'reduce (inputs | [.targetId, .decision]) as [$r, $d] ({}; .[$r][$d] += 1) | [.[]] as $rs | "researchers=\($rs | length)", "conflictOnly=\([$rs[] | select(.CONFLICT and ((.ACCEPTED // 0) + (.REJECTED // 0) + (.UNRESOLVED // 0)) == 0)] | length)", "mixedConflictAndAccepted=\([$rs[] | select(.CONFLICT and .ACCEPTED)] | length)", "moreThanOneConflictMention=\([$rs[] | select((.CONFLICT // 0) > 1)] | length)", "withRejectedOrUnresolved=\([$rs[] | select(.REJECTED or .UNRESOLVED)] | length)"'
# 3. guard reason codes per contested mention (COLLATERAL_MEMBER = in no non-accepted pair):
aws --profile ScholarChain s3 cp "$A" - | jq -n -r 'reduce (inputs | select(.decision == "CONFLICT") | if ((.features["orcid.groupNonAcceptedPairs"] // 0) == 0) then "COLLATERAL_MEMBER" else ([.reasonCodes[] | select(startswith("ORCID_GROUP_PAIR:")) | ltrimstr("ORCID_GROUP_PAIR:")] | unique | join("+")) end) as $k ({}; .[$k] += 1) | to_entries | sort_by(-.value) | .[] | "\(.value) \(.key)"'
# 4. CONFLICT share by ORCID source:
aws --profile ScholarChain s3 cp "$A" - | jq -n -r 'reduce (inputs | [(.sourceId | split(":")[1]), (if (.reasonCodes | index("ORCID_GROUP_CONTESTED")) then "contestedOrcid" elif (.reasonCodes | index("ORCID_SEED")) then "uncontestedOrcid" else "noOrcid" end)]) as [$s, $k] ({}; .[$s][$k] += 1) | to_entries[] | .key as $s | .value | ((.contestedOrcid // 0) + (.uncontestedOrcid // 0)) as $o | "source=\($s) mentions=\([.[]] | add) noOrcid=\(.noOrcid // 0) uncontestedOrcid=\(.uncontestedOrcid // 0) contestedOrcid=\(.contestedOrcid // 0) contestedShareOfOrcidMentions=\(if $o > 0 then ((.contestedOrcid // 0) / $o * 1000 | round / 1000) else null end)"'
# 5. pair-level CONFLICT decisions by rule:
aws --profile ScholarChain s3 cp "$R/decisions/conflict/part-00000.jsonl" - | jq -n -r 'reduce (inputs | "\(.entityKind) \(.rulesFired | map(select((startswith("TERM:") or . == "WEIGHTED_SCORE") | not)) | join("+"))") as $k ({}; .[$k] += 1) | to_entries | sort_by(-.value) | .[] | "\(.value) \(.key)"'
```

### Orchestrator addendum: 10K aggregates (human decrypting read of the ER step stdout, 2026-11-24)
- researchers 42,633 (confirms agent-report-58's inference); singletons 24,533; maxClusterSize 253; orcidResearchers 12,337; transitiveConflicts 16,870; **contestedOrcidGroups 101**.
- Mention assignments: ACCEPTED 137,980 and CONFLICT 1,961 (sum 139,941 = all mentions).
- So 101 contested ORCIDs (about 0.8% of ORCID researchers) exclude 1,961 mentions: **about 19.4 mentions per contested ORCID**, against 2-3 on the gold sample.
  - This points to large groups being contested whole by a few bad pairs, i.e. collateral members. Command 3 (reason codes, COLLATERAL_MEMBER share) and command 1 (size distribution) would confirm it.
- Command 0 (human read of reports/er-run-report.json):
  - clustering: clustersWithInternalConflict 0 (the cannot-link invariant holds); assignmentsByOutcome ACCEPTED 137,980, REJECTED 0, UNRESOLVED 0, CONFLICT 1,961.
  - **assignmentsCappedByUnresolvedLink 38,690 = acceptedAssignmentsBelowAcceptThreshold 38,690**: 28% of ACCEPTED assignments carry a confidence capped below the 0.90 accept threshold by an unresolved link.
  - Researcher pair outcomes: ACCEPTED 386,214 (46.1%), REJECTED 217,905 (26.0%), UNRESOLVED 158,090 (18.9%), CONFLICT 74,730 (8.9%); 836,939 in total.
  - With `--adjudicator none`, the 158,090 band pairs stay UNRESOLVED; they do not block assignment but cap its confidence.
- Command 3 (human read, reason per contested mention): ORCID_EQUAL_NAME_INCOMPATIBLE 1,920 (97.9%); COLLATERAL_MEMBER 26 (1.3%); ORCID_EQUAL_DBLP_HOMONYM_DISAGREE 9; ORCID_EQUAL_NAME_INCOMPATIBLE+SAME_RECORD_ORCID_EQUAL 6. SAME_RECORD_ORCID_EQUAL, which dominated on gold, is nearly absent.
  - Correction to the orchestrator's earlier reading: "collateral" here means a mention in no non-accepted pair. One name outlier in a group of N makes all N members "involved" through their pairs with it. So this metric cannot tell "a few outliers in a real author's group" from "an ORCID genuinely attached to several people".
  - Two candidate causes remain, both UNVERIFIED: wrong ORCIDs in the input (for example OpenAlex attribution), or er-name-compat-v1 being too strict (transliteration, initials, name order, name changes).
  - Distinguishing them needs, per contested group, the size of the largest mutually name-compatible subset against the outliers, plus command 4 (ORCID source share). That is a follow-up for entity-resolution-engineer; it does not block the next run.
- Command 1 (human read, contested-group sizes): 101 ORCIDs, 1,961 mentions, heavy-tailed.
  - Groups of 2-3: 38 ORCIDs, 99 mentions (5%).
  - **Groups of 30 or more: 19 ORCIDs, 1,414 mentions (72%).** The largest are 255, 119, 109, 97, 95, 83, 82, 73, 72 and 63; the single 255-mention ORCID alone is 13%.
  - Since a cluster holds at most one contested mention, each contested ORCID's mentions are split into separate researchers. The exclusions are concentrated on the most prolific ORCID holders, which can distort degree and ranking metrics for exactly the researchers that queries favour (UNVERIFIED that each large group is one real person).
  - This raises the priority of the outlier analysis (largest name-compatible subset against outliers, per group, starting with the 19 large groups). It does not block the next run, but it bears on graph-metric quality before the final evaluation and 50K.
- Command 2 (human read, researcher composition): researchers 42,633; conflictOnly 1,624; mixedConflictAndAccepted 337; **moreThanOneConflictMention 0** (the one-contested-mention-per-cluster invariant holds at 10K); withRejectedOrUnresolved 0.
  - 1,624 of the excluded researchers (83%) are single-mention fragments made of the contested mention alone.
  - 337 clusters also hold ACCEPTED mentions without an ORCID conflict. Under the name-index rule, those ACCEPTED mentions are excluded from name lookup with their cluster. Their number was not measured; it would be the sum of ACCEPTED over the 337 mixed researchers.
- Part-file listing (human read): every ER output directory holds a single part-00000.jsonl, so commands 1-5 apply unchanged.

## Task B: preflight recalibration (er-memory-preflight-v2)
- **Coefficients:** LiveBytesPerCandidate 2400 → 3250; LiveBytesPerMention 6000 → 7800; GcHeadroom 1.5 unchanged.
  - Derivation: the synthetic shape (2505 / 6073) × 1.162 (real 10K level, from 3280 MiB) × a 1.10 margin, rounded up.
  - Both coefficients are scaled uniformly, which is an assumption: one data point cannot separate them.
- **10K at 6g:** liveFloor 3.57 GiB, recommendedXmx 5.35 GiB, verdict OK.
- **50K at 12g** (5× mentions):

  | Candidates | liveFloor | recommendedXmx | Verdict at 12g |
  |---|---|---|---|
  | 5× | 17.83 GiB | 26.74 GiB | INSUFFICIENT |
  | 10× | 30.57 GiB | 45.86 GiB | INSUFFICIENT |

  - An r5.2xlarge (44 GiB ER heap) is OK at 5× and LOW_HEADROOM at 10×.
  - One data point is a weak calibration; re-measure on 50K.
- **Version token changed to v2:** the module contract requires a new label when coefficients change. The line format and verdict semantics are otherwise unchanged.
- **Consumers outside the module (not edited):**
  - **infra-engineer:**
    - infra/emr/steps/scholarchain-stage.sh:18, 541, 555 (the `ER_PREFLIGHT_RE` literal matches v1 only; with v2 the stage record's memoryPreflight becomes null, but the run still proceeds);
    - scripts/tests/test-emr-stage-jvm.sh and scripts/tests/lib/emr-node.sh (v1 stubs, still passing);
    - infra/terraform/README.md:809-853, variables.tf:816-823, scripts/README.md:516.
  - **experiment-engineer:**
    - experiments/tools/derive.py (v1 regex, 2400/6000 mirror);
    - experiments/tools/test_derive.py:1255, 1461-1463, where `test_er_preflight_mirror` **now fails**;
    - experiments/README.md; experiments/b-pipeline-burst/manifest.json:12.

RISKS:
- The calibration rests on one data point. At 10K, a heap between about 3.2 and 3.57 GiB is now refused.
- Until the consumers are updated: v2 stage records lose the parsed memoryPreflight member, and the derive mirror test fails.

HUMAN LABELS NEEDED: none new; the 5 Phase 05 AMBIGUOUS items remain open.

NEXT GATE: code review; the infra-engineer and experiment-engineer consumer updates before the next run; the human's guard decision after the aggregates.

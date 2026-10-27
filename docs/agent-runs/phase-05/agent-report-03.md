# Phase 05 agent report: entity-resolution-engineer (repair round 2)

Archived verbatim by the orchestrator.

STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: Phase 05 repair round 2 (review-report-02.md minor findings A and B, plus the Evaluation.scala scaladoc nit)

All changes are inside modules/entity-resolution/**. Matching semantics are unchanged: Resolver.scala ends byte-identical to its pre-mutation backup, and no policy, feature, or threshold code changed. No format changed, so no version label was bumped. On the committed queue, EvaluationCli still returns NOT_GOLD with 0 labels, and the hash check passes on that queue. Regenerating the queue gives byte-identical bytes, both queue and manifest.

PER-FINDING TABLE

| Finding | Change | Test name(s) | Observed failing before? |
|---|---|---|---|
| A1: strict sidecar flag | `SyntheticSamples.parse` and `loadSidecars` (ReviewQueue.scala). A sidecar must have exactly one line reading verbatim `synthetic: true` or `synthetic: false`, plus exactly one top-level `dataset:` line. The root is refused on a quoted value, `yes`, `True`, a trailing comment, an empty value, or a missing or repeated line. `load` keeps its signature. `sourceRecordIds` now throws instead of failing open. | ReviewQueueSuite: "the sidecar loader refuses a synthetic: value that is not exactly true or false"; "the sidecar loader accepts exactly synthetic: true and synthetic: false" | Yes for the refusal test (old code accepted `synthetic: "true"`). The accept test is a guard and passed on the old code. |
| A2: queue CLI refuses a subdirectory root | New `SyntheticSamples.requireSources` and `ReviewQueue.sourcesOf`. ReviewQueueCli refuses a root that has no sidecar for a source of any candidate side or provenance source, and then writes nothing. | ReviewQueueSuite: "the queue command refuses a --samples subdirectory that lacks a candidate source" | Yes (old code built a 14-item queue with 0 synthetic flags) |
| A3: EvaluationCli recomputes and verifies | `--samples` is now a required argument. New `EvaluationCli.verifyQueue` recomputes the synthetic set from the root and refuses when any of these fails: <queue>.manifest.json exists and decodes; its stage is the review-queue stage; every item's provenance.runId equals the manifest runId; the root has a sidecar for every source in the queue; `syntheticIdSetHash` and `syntheticIdCount` equal the recomputed values; every item side's synthetic flag equals the recomputed one (all items, so a future larger queue is covered too). Synthetic flags now use one shared rule, `SyntheticSamples.flagOf`, in both the builder and the verifier; its logic is identical to before. | PipelineCliSuite: "evaluation refuses to run without --samples"; "evaluation refuses a queue built against other samples (synthetic-ID set hash differs)" (also covers the `openalex` subdirectory); "evaluation accepts a queue whose manifest hash and item flags match the samples root"; "evaluation refuses a queue item whose synthetic flag disagrees with the samples"; "evaluation refuses a queue without its run manifest". Also ReviewQueueSuite: "committed queue: the manifest's synthetic-ID set hash matches the samples it names". The existing end-to-end test now passes `--samples`. | Yes for all five PipelineCliSuite tests and the updated end-to-end test. The ReviewQueueSuite committed-manifest test is a guard and passed on the old code. |
| B: transitive cannot-link through a no-ORCID bridge | Test only; no main-code change. The fixtures add B1/B2, two dblp homonym persons sharing contested ORCID C, with no B1-B2 candidate, and BD, a Crossref mention with no ORCID that shares venue and coauthors with both. | OrcidGuardSuite: "contested members without a candidate pair are not merged through a no-ORCID bridge". It asserts that A and B get different researcher IDs, neither is orcid:-anchored, exactly one D link is ACCEPTED, and the other is CONFLICT with TRANSITIVE_CANNOT_LINK and CLUSTER_CONSTRAINT. | Yes, by mutation. I deleted the pairwise contested-group cannot-link loop in Resolver.scala and ran `entityResolution/test`: Failed 1 of 114, and only this test failed ("contested members A and B were merged through D": both got sc-researcher:er-policy-v2:b22d2fe2…). I then restored the file and `diff` confirmed it was identical. This confirms the reviewer's reading that no other suite covers the loop. |
| Nit | The Evaluation.scala scaladoc now names `ReportVersion` / `er-evaluation-report-v2`. No `evaluation-report-v1` string is left in the module. | none (doc only) | n/a |

FILES CREATED: none

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/entity-resolution/):
- src/main/scala/scholarchain/er/review/ReviewQueue.scala
- src/main/scala/scholarchain/er/evaluation/EvaluationCli.scala
- src/main/scala/scholarchain/er/evaluation/Evaluation.scala (scaladoc only)
- src/test/scala/scholarchain/er/review/ReviewQueueSuite.scala
- src/test/scala/scholarchain/er/pipeline/PipelineCliSuite.scala
- src/test/scala/scholarchain/er/resolve/OrcidGuardSuite.scala
- gold/labeling-instructions.md (the documented EvaluationCli command now passes `--samples datasets/samples`; describes the new refusals)

COMMANDS RUN (one existing sbt server, always via `sbt --client`; no `runMain`):
- `entityResolution/testOnly OrcidGuardSuite` with the new B test: 9/9 pass.
- Mutation run (`entityResolution/test`) with the cannot-link loop removed: Failed 1 of 114, as described above. Restored and diffed.
- Finding A baseline on the old main code (`testOnly ReviewQueueSuite PipelineCliSuite`): Failed 8 of 22, all of them new or updated behaviour tests. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/r2-baseline.log
- `entityResolution/scalafmtAll; entityResolution/test`: one compile error from my own edit (a stray line), fixed. Then 123/123.
- `export entityResolution/Runtime/fullClasspath`, then the CLIs run with plain `java -cp` in a separate JVM, so `sys.exit` could not stop the shared sbt server.
- `sbt --client check`, run twice. The second run came after the labeling-instructions edit, and its output is pasted below.
- The guard hook blocked one combined shell command: a heredoc doc edit plus a `find -newer` naming the test marker. I did not retry a variant; I made the edit with the Edit tool and ran `sbt check` on its own.

TEST RESULTS (final `sbt --client check`, exact output):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 123, Failed 0, Errors 0, Passed 123
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 303 s (0:05:03.0)
```
entityResolution went from 113 to 123 tests: 1 for B, 4 in ReviewQueueSuite, 5 in PipelineCliSuite.

VALIDATION RESULTS (outputs in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/r2/):
- EvaluationCli on the committed queue (`--samples datasets/samples`, round-1 none run run-7238abaa…, empty labels directory): exit 0. Report: schemaVersion er-evaluation-report-v2, mode NOT_GOLD, modeReason "REFUSED: 0 eligible human-labeled pairs; gold metrics need at least 200 per entity kind (RESEARCHER: 0 …; WORK: 0 …)". labels read 0, eligibleHumanGold 0. Queue: 86 items, 38 with a synthetic record. The manifest hash check passed (recorded sha256:596b52b9…, 12 IDs).
- EvaluationCli `--samples datasets/samples/openalex`: exit 2, "has no provenance sidecar for source(s) crossref, dblp; pass the datasets/samples root".
- EvaluationCli without `--samples`: exit 2, "--samples is required".
- ReviewQueueCli `--samples datasets/samples/openalex` on the bounded Hadoop export run-e50fa33f…: exit 2, same message, no queue file written.
- ReviewQueueCli `--samples datasets/samples` regenerated into scratch: queue and manifest are byte-identical to the committed files (`cmp`). The queue run is still run-ee540a6d…, so existing item hashes stay valid for labeling.

GOLD-SET METRICS: none. There are 0 human labels and the mode is NOT_GOLD; no precision or recall is reported as gold.
THRESHOLDS AND POLICY VERSION: unchanged (er-policy-v2, er-features-v2, er-name-compat-v1, er-evaluation-report-v2, er-review-queue-v1).
HUMAN LABELS NEEDED: all 86 items of the committed queue (run-ee540a6d…), and a larger fresh queue to reach 200 eligible labels per kind. I created no labels.

ASSUMPTIONS:
- Sidecar dataset names equal the core SourceType wire values (dblp, openalex, orcid, crossref, opencitations). Every committed sidecar complies.
- The flag line must match exactly, with no tolerance for trailing spaces. The generator (sc_datasets.py) writes exactly that form, and every committed sidecar passes.
- Comparing the samples root path itself is not required: the recomputed hash, the count, the source coverage, and the per-item flags are the real checks. The manifest's recorded `samplesRoot` is informational.

RISKS:
- A root that is a complete copy of datasets/samples with one synthetic sidecar's IDs edited would pass the queue CLI. EvaluationCli would still catch it against the real root, but only if the human passes the real root.
- Any new dataset sidecar written by hand with a non-canonical flag line now refuses both CLIs. This is intended fail-closed behaviour, but it couples the queue and evaluation to dataset-engineer's sidecar format.
- Carried over: the whole-group cannot-link can under-merge (strictness ruling is pending); test-set contamination (draw the gold pairs from a fresh sample); run IDs embed HEAD 46cc1a3 while the ER code is uncommitted.

MANUAL ACTION REQUIRED:
1. Carried over from review round 2: rule on er-name-compat-v1 strictness and on the whole-group cannot-link; confirm the slice minimum of 30 and the PARTIAL_GOLD semantics; confirm the prompt placement.
2. When evaluating, pass `--samples datasets/samples`; the documented command in gold/labeling-instructions.md is updated.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: gold-set evaluation and match-policy review (optional code-reviewer re-check of findings A and B; then human phase ratification; gold gate needs at least 200 eligible human labels per kind)

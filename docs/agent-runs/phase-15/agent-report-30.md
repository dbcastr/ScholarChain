# Phase 15 agent report 30: entity-resolution-engineer, repair 05 item 5 (byte-identical output for malformed UTF-16)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: docs/agent-runs/phase-15/repair-05.md item 5 (review 07a, finding 2). This sits inside work order 10 (docs/agent-runs/phase-15/work-order-10-er.md).

Fixed as preferred: `Out.writeLines` now writes the same bytes as the old `getBytes(UTF_8)` path for every input, including unpaired surrogates, and the byte-identity claim stays unqualified. A new test proves it, and it fails on the old writer. `sbt check` passes.

Finding: `Out.writeLines` (ResolveCli.scala) used `Files.newBufferedWriter(p, UTF_8)`. That encoder reports malformed input, so a line with an unpaired surrogate threw `MalformedInputException: Input length = 1` part-way through a file. The previous `lines.map(_ + "\n").mkString.getBytes(UTF_8)` wrote `?` instead.

Fix: the writer is now
```scala
new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(p), encoder), 1 << 16)
```
with `encoder = UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)`. The UTF-8 encoder's replacement is `?`, one per malformed character, the same as `String.getBytes`. A lone high surrogate at the end of a line is replaced when the following `\n` arrives, just as it was in the old concatenated string. The scaladoc now states this precisely.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/main/scala/scholarchain/er/pipeline/ResolveCli.scala: the `Out` writer and encoder, its imports, and the scaladoc.
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/scale/ScaleIoSuite.scala: new test "streamed writing replaces unpaired surrogates exactly as String.getBytes(UTF_8) does". It compares the written bytes with `ls.map(_ + "\n").mkString.getBytes(UTF_8)` for:
  - a lone high surrogate before the line end;
  - a lone low surrogate;
  - a high surrogate followed by a letter;
  - a reversed pair;
  - a valid pair plus `é`;
  - a lone high surrogate at and around the 8 KiB and 64 KiB buffer boundaries.
  It also checks the `?` replacement byte and `writeText`.

COMMANDS RUN (all with `sbt --client` against the existing server 6822; I started no second sbt process and ran no scale probes):
- `entityResolution/scalafmtAll; entityResolution/Test/scalafmtAll; entityResolution/testOnly scholarchain.er.scale.ScaleIoSuite scholarchain.er.pipeline.PipelineCliSuite` → Passed: Total 20, Failed 0. This queued behind dataset-engineer's running `check`.
- Mutation check: I temporarily restored `Files.newBufferedWriter(p, UTF_8)` and ran `entityResolution/testOnly scholarchain.er.scale.ScaleIoSuite`. Result:
  ```
  ==> X ...streamed writing replaces unpaired surrogates exactly as String.getBytes(UTF_8) does ... java.nio.charset.MalformedInputException: Input length = 1
  Failed: Total 8, Failed 1
  ```
  I then restored the fix and confirmed no mutation marker remains.
- `check`.

TEST RESULTS: `sbt check`, exit 0. Exact summary:
```
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 153, Failed 0, Errors 0, Passed 153
[info] Passed: Total 492, Failed 0, Errors 0, Passed 492, Ignored 2
[info] Passed: Total 405, Failed 0, Errors 0, Passed 405, Ignored 3
[info] Passed: Total 215, Failed 0, Errors 0, Passed 215
[info] Passed: Total 125, Failed 0, Errors 0, Passed 125
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 642 s (0:10:42.0)
```
- entityResolution went from 152 to 153 tests.
- `.last-test-run` is at 19:31:37, newer than my last edits (ResolveCli.scala 19:20:49, ScaleIoSuite.scala 19:12:54).

VALIDATION RESULTS:
- Byte identity with the old writer now holds for malformed UTF-16 too, shown by the new test. It fails on the reviewed code and passes on the fix.
- No change to records, decisions, thresholds or outputs for well-formed text.
- Gold evaluation not rerun: this change only affects how malformed text is written, never a decision. The gold metrics in my previous report stand: er-policy-v2, 225 eligible human labels, P 1.0, R 0.9497, F1 0.9742, unresolved rate 0.0089.

GOLD-SET METRICS: unchanged from my previous report (see above).

THRESHOLDS AND POLICY VERSION: unchanged. er-policy-v2, accept 0.90, reject 0.15, LLM band 0.35–0.85. No new version.

HUMAN LABELS NEEDED: unchanged. The 5 AMBIGUOUS Phase 05 items remain with the architect: cand-0d874862, cand-3d4e6ec5, cand-42d2e367, cand-9fb2ef3e, cand-dff0e016.

ASSUMPTIONS:
- JDK 17 `String.getBytes(UTF_8)` and the UTF-8 encoder with `REPLACE` both write one `?` per malformed char. This is observed in the test on this JDK, not proven for all JDKs.

RISKS:
- Silently replacing malformed characters with `?` is the old behaviour, now preserved, not a new risk. A malformed name in an output is not reported. Making it fail closed would be a behaviour change and a separate decision.

MANUAL ACTION REQUIRED:
- agent-report-22's byte-identity claim is now accurate as stated; no qualification needed.
- Nothing committed.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: gold-set evaluation and match-policy review

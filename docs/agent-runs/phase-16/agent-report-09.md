# Phase 16 agent report 09: experiment-engineer, derive step for p16-repro-regen-r1 (verbatim)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 16 derive step for run p16-repro-regen-r1. Verify the raw directory and run-record.json without changing them, then generate derived tables with the committed regen_check.py to its default output.

Summary: the run SUCCEEDED, all 8 raw-file sha256 values match the run record, and all 7 Phase 15 derived directories regenerated identically (112 of 112 files equal). The derived tables are written to the default output.

FILES CREATED (derived output only):
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-repro-regen-r1/regen_targets.csv (sha256 b95d33a8169677ebab3f66f11fcaa19a3c56aa95e3f07ec17ec4a399b11060c9)
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-repro-regen-r1/regen_files.csv (caea90b20f2bcc6d7bfa9cedb384daa4556c239f63396aff62d6200e3838ab5b)
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-repro-regen-r1/summary.md (570516ea18dbd959b8d754c2d985701792d7af91d2f00f9b2619da4c7f72babd)
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-repro-regen-r1/derived-manifest.json (3558393396968671d4ae910be90d1462a1cb4243d477a82a4bd3b68f8a58e8fc). It records regen_check.py sha256 15595adf..., p16common.py sha256 5257bfcf..., input regen-results.jsonl sha256 0c4242db..., and runRecordSha256 242af5c8...

FILES MODIFIED: none. The raw directory, tools and manifests were not touched. `git status --porcelain` shows only two untracked paths: `experiments/p16-repro-regen/raw/` and `experiments/p16-evaluation/derived/`.

COMMANDS RUN:
1. find / ls / cat of the raw directory and run-record.json (read-only).
2. sha256sum of run-record.json, regen-results.jsonl, the 7 step logs, the manifest, offline_run.py and p16common.py. Also git rev-parse HEAD and git status.
3. `sed -n 1,80p` and grep on experiments/tools/regen_check.py (read-only).
4. `python3 -I experiments/tools/regen_check.py experiments/p16-repro-regen/raw/p16-repro-regen-r1`. It printed "DERIVED /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-repro-regen-r1" and exited 0.
5. One inspection command was refused by guard-dangerous. It contained `awk -F, 'NR>1 && $5!="True" ...'`, and the guard rejected it under the dynamic-command-word rule because of `$5`. I did not retry the awk form. I inspected the output with cat, grep -c and sha256sum instead.
6. A follow-up of ls, sha256sum, cat and grep -c on the derived files, plus git status.

TEST RESULTS: not applicable. No code changed, and sbt check was not run.

VALIDATION RESULTS:
- Run status: SUCCEEDED (kind offline-repro-regen, schema scholarchain-offline-experiment-run-v1). All 7 steps exited 0.
- run-record.json sha256: 242af5c88a2bf8bcbe12f73dcd6eeb01a145a24f72f3f3534ed56c1706b8c373
- Raw files against `metricLocations.rawFiles`: 8 of 8 match.
  - regen-results.jsonl 0c4242db...
  - steps/01 5a619cd6...
  - 02 0c6a1aea...
  - 03 e72d8456...
  - 04 c795eee6...
  - 05 69a53850...
  - 06 a5840415...
  - 07 4566a84e...
  - The directory holds no files beyond these 8 and run-record.json.
- Manifest binding: the recorded manifest sha256 6137d34b... equals the sha256 of experiments/p16-repro-regen/manifest.json on disk.
- Collector binding: offline_run.py 6229229e... and p16common.py 5257bfcf... both equal the recorded values.
- Commits: commitSha c51627436cfd... is the Phase 16 tooling commit. headSha 36c98622d019... equals the current HEAD, which is the approval commit "experiment-approval-p16-repro-regen-r1".
- Approval-record binding fields in the record:
  - path docs/agent-runs/phase-16/experiment-approval-p16-repro-regen-r1.md
  - sha256 df19676be6a962d227b4e09e7e2a14d19ab75519ead80390ceb45660ebccfa5d
  - approvedBy Daniel
  - expiresUtc 2026-11-30T12:00:00Z, which is after the run window 2026-11-27T22:50:49Z to 22:50:50Z
  - I did not re-hash the approval file myself, because that would mean naming its docs/agent-runs path. The human can check it with sha256sum on that path.
- Regeneration of the 7 Phase 15 derived directories (status, generator, files equal):

| Derived directory | Status | Generator | Files equal |
|---|---|---|---|
| experiments/c-embedding-backlog/derived/c-p15-10k-05-r1 | IDENTICAL | v10 b4ac442 | 9/9 |
| experiments/c-embedding-backlog/derived/c-p15-10k-05-r2 | IDENTICAL | v11 558745d | 12/12 |
| experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1 | IDENTICAL | v12 d2eaf76 | 23/23 |
| experiments/d-query-load/derived/d-query-load-p15-10k-07-r1 | IDENTICAL | v12 d2eaf76 | 21/21 |
| experiments/f-failure-recovery/derived/f-p15-10k-07-r1 | IDENTICAL | v12 d2eaf76 | 15/15 |
| experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1 | IDENTICAL | v13 495e374 | 21/21 |
| experiments/e0-fused-retrieval/derived/e0-fused-retrieval-p15-10k-07-r1 | IDENTICAL | v13 495e374 | 11/11 |

  - Total: 112 of 112 files equal and 0 mismatches. No cell in regen_files.csv says "false".
  - Each generator's sha256 equals the generatorSha256 recorded in that directory's derived-manifest.
  - Caveat on "byte-identical": 105 files compared byte for byte. The 7 derived-manifest.json files (one per directory) were compared as JSON with generator.path normalised, as the manifest specifies, because the generator ran from a scratch copy. Their regenerated bytes and sha256 differ from the committed ones. Example: c-p15-10k-05-r1 committed e869ac3f..., regenerated a8926d36....

RUN RECORDS:
- Manifest: experiments/p16-repro-regen/manifest.json (sha256 6137d34b...)
- Commit SHA: commitSha c51627436cfde89e97248a10868ee9d886a40b5b; headSha 36c98622d019652768e3ed75b9236612f3f3304f
- Snapshot: the 7 frozen Phase 15 raw directories and their committed derived-manifests. Their sha256 values are verified in the record's inputs[].
- Region: none (offline; regionReason "offline")
- Start and end: 2026-11-27T22:50:49Z to 2026-11-27T22:50:50Z
- Run ID: p16-repro-regen-r1
- Tools: python 3.15.2, git 2.53.0

RAW RESULT LOCATIONS: /home/daniel/Projects/ScholarChain/experiments/p16-repro-regen/raw/p16-repro-regen-r1/. It holds run-record.json, regen-results.jsonl and steps/01-07 logs.

DERIVED RESULTS AND LIMITATIONS:
- Measured: 7 of 7 directories IDENTICAL, 112 of 112 files equal.
- Limitation: equality for derived-manifest.json is JSON equality after normalising generator.path, not byte equality.
- Limitation: the scratch work directory is outside the repository and is not evidence. Only the per-file sha256 values in regen-results.jsonl record what was regenerated.

COST: USD 0. Offline only, with no cloud traffic and no gated scripts.

ASSUMPTIONS: the human's collector invocation is as stated in the work order. The record is consistent with it (manifest, collector and approval bindings above).

RISKS: none observed. The guard refusal of the awk command was a false positive on `$5` and did not affect results.

MANUAL ACTION REQUIRED:
- Optionally, run sha256sum on the approval record and compare it with df19676be6a962d227b4e09e7e2a14d19ab75519ead80390ceb45660ebccfa5d.
- Commit exactly these paths:
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/run-record.json
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/regen-results.jsonl
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/steps/01-regen-01.log
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/steps/02-regen-02.log
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/steps/03-regen-03.log
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/steps/04-regen-04.log
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/steps/05-regen-05.log
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/steps/06-regen-06.log
  - experiments/p16-repro-regen/raw/p16-repro-regen-r1/steps/07-regen-07.log
  - experiments/p16-evaluation/derived/p16-repro-regen-r1/derived-manifest.json
  - experiments/p16-evaluation/derived/p16-repro-regen-r1/regen_files.csv
  - experiments/p16-evaluation/derived/p16-repro-regen-r1/regen_targets.csv
  - experiments/p16-evaluation/derived/p16-repro-regen-r1/summary.md

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: reproducible run and immutable raw results reviewed by the human

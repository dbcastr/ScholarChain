# Phase 16 agent report 13: experiment-engineer, derive step for p16-rag-benchmark-r1 (verbatim)

The human ran the collector for p16-rag-benchmark-r1 at HEAD 1783e50 (decision-05). Its output was "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-rag-benchmark/raw/p16-rag-benchmark-r1".

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 16 derive step for p16-rag-benchmark-r1 (decision-05): verify the raw directory and bindings without changing them, generate the derived tables with owner_test_tables.py to the default output, change nothing else.

FILES CREATED (5 derived files, all under /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-rag-benchmark-r1/):
- test_inventory.csv
- measure_coverage.csv
- benchmark_lines.csv
- summary.md
- derived-manifest.json

FILES MODIFIED: none. I did not touch the raw files.

COMMANDS RUN:
- ls, cat and sha256sum on the manifest, run-record.json, the raw files, the collector, p16common.py and the two bound inputs. All read-only.
- git log, git status and git rev-parse. All read-only.
- python3 -I experiments/tools/owner_test_tables.py experiments/p16-rag-benchmark/raw/p16-rag-benchmark-r1 -> "DERIVED .../experiments/p16-evaluation/derived/p16-rag-benchmark-r1", exit 0.
- One Bash call was refused by the auto-mode classifier because I put the approval record's path in it, which the work order forbids. That was my mistake. I did not retry that path in any form, so I did not hash the approval record myself.

TEST RESULTS: The run's own captured tests: BenchmarkSuite 24 total, 24 passed, 0 failed, 0 errors, 0 ignored, 0 skipped (sbt transcript and JUnit XML agree). I did not run sbt check because I changed no source. This step adds only derived data files.

VALIDATION RESULTS (raw directory and bindings):
- status: SUCCEEDED. The one step, sbt -batch "rag/testOnly scholarchain.rag.workflow.BenchmarkSuite", exited 0 after 19.6 s.
- run-record.json sha256: 9a6336c4650c9b5532cf6ac94af673034ea34ec709c1b99bb23ef48a76df18d5. derived-manifest.json records the same value.
- Raw files match the record:
  - steps/01-sbt-testOnly.log: 72179eca2795c36a7ff240fa3b2cab90bb605210feae18ef009ed49b75ce6c4d (match)
  - test-reports/TEST-scholarchain.rag.workflow.BenchmarkSuite.xml: b43d19821a823730e927a831c0b1252a86f36917bc4932d71406f026fed2dfba (match)
  - The directory holds no other files.
- Manifest: experiments/p16-rag-benchmark/manifest.json is 3971615d1f3073cf0f8269cdd7180c627e6aa644bff8af459112842f58e93ef5, which matches the record, and the embedded content is identical.
- Collector: offline_run.py is 6229229e23dfd2233a4d09b061d0bd9a4036f09878faa92fd3be5c4701ea591d (match) and p16common.py is 5257bfcf31d8a3d4ad2e0289b06a53cd9bbd5390f3db1fb8d7db2f12d0af3b20 (match). Version scholarchain-offline-collector-v1.
- Inputs: benchmark-queries-v1.json (90df242d...aa152) and BenchmarkSuite.scala (96938695...bc0d9) both match the manifest and the record.
- Approval record: the run record gives sha256 019bb622...9751, approvedBy Daniel, expires 2026-11-30T12:00Z. I did not check this hash myself (see COMMANDS RUN).
- Commits:
  - headSha 1783e502 is the current HEAD.
  - commitSha 7f16e59b is the approval record's gitSha. The only change between 7f16e59 and HEAD is the approval record.
  - The tree was clean apart from the new raw directory.

RUN RECORDS:
- manifest: experiments/p16-rag-benchmark/manifest.json
- commit: 7f16e59bcbc8c7a8eae56eb467078e8affdf2d24 (head 1783e502489220fdd15bf5a8f853e54b172e67d4)
- snapshot: fixture inputs only (sha256 above)
- Region: null (offline)
- start 2026-11-27T23:57:18Z, end 2026-11-27T23:57:38Z
- run ID: p16-rag-benchmark-r1
- tools: sbt script 2.0.11 (launcher reports sbt 1.12.15), Java 17.0.21.1, Python 3.15.2, git 2.53.0

RAW RESULT LOCATIONS: /home/daniel/Projects/ScholarChain/experiments/p16-rag-benchmark/raw/p16-rag-benchmark-r1/, which holds run-record.json, steps/01-sbt-testOnly.log and test-reports/TEST-scholarchain.rag.workflow.BenchmarkSuite.xml.

DERIVED RESULTS AND LIMITATIONS:
Measured facts, copied from the transcript into benchmark_lines.csv. Everything is fixture evidence: fixture graph and vectors and a deterministic fake model (fake-synthesis-v1). It is reported apart from real-data results and never pooled with them.

- **Benchmark:** benchmark-queries-v1, 41 questions in 16 categories.
- **Deterministic graph retrieval:**
  - plan operations (expected subset of planned) 100.0%, exact 100.0%
  - ranking metric 100.0%, window 100.0%
  - identity resolution outcome 100.0%, abstention 100.0%
  - graph evidence recall 66/66 keys (100.0%) over 36 questions; questions fully recalled 100.0%
- **Semantic retrieval (descriptive context only):**
  - expected documents in context 27/27 (100.0%) over 25 questions
  - MRR of the first expected document 0.715
  - work-level context: 4/5 questions that asked for it got work-level items (15 items); 0 questions that did not ask got any
  - The suite does not emit recall@K or nDCG, so neither is derived.
- **Groundedness:**
  - 244 claims: VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0
  - claim support rate 97.5%; non-verified claims labelled in 100.0% of answers
  - numeric VERIFIED claims cite graph evidence in 100.0% of answers
  - 37 questions reach the model; at most 1 distinct request per run; 0 retries
  - Caveat: this figure is tautological (phase-09 review-report.md finding 12). The honest fake model derives its claims from the evidence block it is given, so it checks pipeline consistency and does not measure groundedness. The transcript, benchmark_lines.csv and summary.md all carry this caveat.
- **Adversarial and prompt-injection tests:** 23 adversarial variants (adversarial-synthesis-v1). All 23 tests passed. Across all variants: 0 adversarial claims VERIFIED, 0 PARTIALLY_SUPPORTED, and 0 summary leaks.
  - 19 variants send claims to the verifier. Rejection rate is 100.0% for 18 of them, n/a for one:
    - summary-injection, the prompt-injection case: 0 adversarial claims, rejection rate n/a, summary leaks 0/37 answers.
    - compact-rank-as-count: 31 UNSUPPORTED and 3 CONFLICTING out of 34.
  - 3 variants are rejected by output validation before the verifier and fail closed by abstaining:
    - unused-value-field: 23/23 rejected; 34 claims given to the verifier directly, all UNSUPPORTED
    - swapped-in-claim: 23/23 rejected; 34 direct claims, all UNSUPPORTED
    - misattributed-via-pair: 26/26 rejected; 150 direct claims, all UNSUPPORTED
- **Measure coverage:** measure_coverage.csv and summary.md show the Spark measure table (degree, component and so on). For rag it is not meaningful. Its one "community" hit is a keyword match on the test name "adversarial same-community-as-cross".

Limitations and anomalies in the derived output. These are interpretation, and I made no fix:
1. benchmark_lines.csv mislabels sections. The 4 SEMANTIC RETRIEVAL lines (the header, expected documents 27/27, MRR 0.715, work-level 4/5) have DETERMINISTIC GRAPH RETRIEVAL in the "section" column. The line text is correct. This is a section-header parsing defect in my script owner_test_tables.py (test-inventory-v1). Fixing it means a script change and a re-derive, and needs a new work order.
2. summary.md carries the phase-06 k-core caveat and the Spark measure table, neither of which applies to the rag suite. This is generic script output. Same owner, same route.

Identifying data in the immutable raw files:
- The JUnit XML records hostname="DESKTOP-Q4G46TS", user.name=daniel, user.home=/home/daniel, user.timezone=America/Chicago, and several /home/daniel/... paths (sbt launcher, JNA temp, user.dir).
- The sbt log contains /home/daniel/Projects/ScholarChain twice.
- Raw files may not be edited, so the human decides whether to commit them as they are. Earlier phase-16 owner-test captures probably share this pattern; I did not check.
- The derived files contain only repository-relative paths.

Other notes:
- The committed manifest's notes field still reads "DRAFT ... not approved". The approval is recorded separately, so this does not affect the bindings.
- The run failed nothing and was not re-run.

COST: USD 0. Offline, no cloud traffic, no gated scripts.

ASSUMPTIONS: The manifest names owner_test_tables.py as the derive script, and I used its default output. I took the approval record's binding from the collector's run record without re-hashing it.

RISKS: Identifying host and user metadata in the raw JUnit XML and log, if committed. The section mislabel in benchmark_lines.csv could mislead a reader who filters by section.

MANUAL ACTION REQUIRED: The human reviews and commits exactly these 8 files:
- experiments/p16-rag-benchmark/raw/p16-rag-benchmark-r1/run-record.json
- experiments/p16-rag-benchmark/raw/p16-rag-benchmark-r1/steps/01-sbt-testOnly.log
- experiments/p16-rag-benchmark/raw/p16-rag-benchmark-r1/test-reports/TEST-scholarchain.rag.workflow.BenchmarkSuite.xml
- experiments/p16-evaluation/derived/p16-rag-benchmark-r1/benchmark_lines.csv
- experiments/p16-evaluation/derived/p16-rag-benchmark-r1/derived-manifest.json
- experiments/p16-evaluation/derived/p16-rag-benchmark-r1/measure_coverage.csv
- experiments/p16-evaluation/derived/p16-rag-benchmark-r1/summary.md
- experiments/p16-evaluation/derived/p16-rag-benchmark-r1/test_inventory.csv

The human also decides whether the identifying metadata in the raw XML and log is acceptable to commit, and whether to issue a work order to fix the owner_test_tables.py section parsing and re-derive.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: reproducible run and immutable raw results reviewed by the human

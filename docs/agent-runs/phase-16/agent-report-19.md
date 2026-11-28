# Phase 16 agent report 19: experiment-engineer, derive step for p16-clean-build-r1

The orchestrator condensed this report. Values, hashes, quotes and findings are copied exactly. (Agent report 18 is condensed inside repair-06.md.)

The human ran the collector at HEAD e825491 (decision-05). After 120 s it moved to the background and exited 0 with "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-clean-build/raw/p16-clean-build-r1".

STATUS: COMPLETE
OWNER: experiment-engineer

## Validation
- **run-record.json:** SUCCEEDED, sha256 e44dddac6d03deedb55c6a207e79115e78709df57534b985122c04d430747a2f.
- **Raw files:** all 6 match the record, and there are no unlisted files.
  - build-summary.json 59b391f0e3e904ab45dec2b005bed9e650a65a6e393b58d8f9102b11ac2a1a00
  - steps/01-03 are empty (e3b0c442…b855)
  - steps/04-rev-parse.log 66052bdc1aea7ee79bfecbe36b52d5ec41174a2dd792d19987c1f3ca03a13ede
  - steps/05-sbt-check.log 5abc4cd83995da736b23cf106db14bd3f14b0dc5654422b4dfae159e7a9580ac
- **Bindings:**
  - manifest 146c2a0224fd6f2100ea976f635f1dc18be0323575db0070fc8f2f734fbabd49, which matches;
  - offline_run.py 6229229e…591d and p16common.py 5257bfcf…3b20, both matching;
  - no inputs, by design.
- **Approval** (taken from run-record.json): sha256 c37962d23df4511c30ea640bc7017628812243a04e7d390378a07081b9cd00dc, approvedBy Daniel, expires 2026-11-30T12:00:00Z.
- **Commits:** commitSha 6af3231, headSha e825491. The only difference between them is the approval record (`A`).
- **Build target:** 1fe6f30cb6196cb8455b38641e89abaea9cc1c53 ("human-gate: phase 15"). The manifest, the checkout argv, rev-parse and build-summary all show it. The clone was clean (status output empty).
- **Steps, all exit 0:** clone 0.822 s, checkout 0.323 s, status 0.019 s, rev-parse 0.002 s, sbt-check 1194.17 s. The run went from 2026-11-28T18:08:34Z to 18:28:29Z.
- **Guard refusal, quoted exactly:** an awk per-package summation was refused with "BLOCKED by ScholarChain guard-dangerous. The command word ('$3,p,.') is or contains a shell expansion or command substitution, so the guard cannot tell whether it names a blocked command (terraform, git, aws, rm, ...). Refused (fail closed). ... Do not retry a variant of this command." The agent did not retry it.

## Measured facts (regen_check.py)
- **Derived files:**
  - clean_build.csv c6175505fc0477f49fdcbea427bebd9697bacdc5e568ce9a8675d14ac8010b06
  - summary.md b4890b884fb3e28fcf52bdcf4c41f0a4ccdbad5bcc4aebdf0917e5fd47befd2e
  - derived-manifest.json a8cb14c911926fba388d454a74b9f11bb38a286f30b8975d9ef1e9d05627ebc2
- **Result:** `sbt -batch check` of the clean clone of 1fe6f30 exited 0 in 1194.2 s and reached markTestRun.
- **Tests:** 11 "Passed: Total" lines: 402, 402, 159, 526 (Ignored 2), 445 (Ignored 3), 224, 125, 137, 15, 286, 5. In total, 2726 tests passed, 0 failed, 0 errors, 5 ignored.
  - The 5 ignored are AWS integration suites: rag AwsIngestionSuite, SynthesisSmokeSuite and BedrockSmokeSuite; storage AwsStorageIntegrationSuite and AwsVectorIngestionSuite.
- **Attribution by project:**
  - verified: 402 and 402 are `core`, cross-built for 3 and 2.13; 5 is tests/contracts;
  - inferred from the ignored suites: 526 is storage and 445 is rag;
  - not attributed: 159, 224, 125, 137, 15 and 286, because the refusal above blocked the per-package summation.
- **Durations:** about 55 s load; 200 s compile and checks; tests 880 s.
  - Slowest suites: hadoop PipelineIntegrationSuite 115.9 s, rag BenchmarkSuite 48.1 s, SelectionScaleSuite 37.6 s.
  - QueryWorkerSuite (the F7 flake) passed: 48 tests in 24.8 s.
- **Warnings:**
  - "multiple main classes detected"
  - Hadoop: metrics already initialized, no job jar, no native library
  - Spark: loopback hostname, and a truncated plan string
  - SLF4J: no providers
- **Rejection-path output:**
  - At log lines 829 and 832, an exception: "provenance mismatch: record of crossref snapshot 2026-10-20 read from 'crossref/snapshot_date=2026-10-21/w.jsonl' …" (NormalizeJob.scala:306).
  - Two "er-memory-preflight-v2 … verdict=INSUFFICIENT" lines.
  - The agent's interpretation, not confirmed: these are probably negative tests that check rejection. No suite failed.
- The log has no "[error]" line.

## Limitations and anomalies
- **Single attempt:** one try, with warm caches, which says nothing about the F7 flake rate.
- **Stale manifest note:** the notes field still says "DRAFT". It was left alone so the approved hash stays the same.
- **Log order:** forked-JVM stderr shows up after the markTestRun line. This is cosmetic.

## Identifying metadata (decision-06; listed only)
- hostname DESKTOP-Q4G46TS and the IPs 127.0.1.1 and 10.255.255.254
- /home/daniel/… paths on 46 lines, including the scratch clone path and the coursier cache
- approvedBy Daniel
- UTC-6 log times
- toolchain versions
- Hadoop local job IDs

COST: USD 0, about 20 minutes against a 90-minute bound.

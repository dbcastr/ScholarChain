# Phase 13, agent report 05: infra-engineer (repair 02: R1, S1)

Archived verbatim by the orchestrator. Orchestrator note: the MANUAL ACTION about F5 is stale. The human set mode 755 on both scripts on 2026-11-12, as recorded in step-02.md.

```text
STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 13, repair 02 (/home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/repair-02.md). Fix R1 (review-report-02) and S1 (agent-report-03), each with self-tests that fail against the current code, then run bash -n, shellcheck and ./scripts/check.sh.

Both findings are fixed. check.sh passed all 11 gates. Each new test was shown failing first: S1 against the old library code, and R1 against the X1 conditions removed one at a time.

FILES CREATED: none in the repository. Scratch only: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/f3ab105b-e10f-4ba0-8862-c61418334db8/scratchpad/mutate_x1.py (the R1 proof generator). The mutant mini-repos it wrote were deleted after the proof.

FILES MODIFIED (all under scripts/**):
- /home/daniel/Projects/ScholarChain/scripts/lib/evidence.sh: S1 fix. `sc_ev_checksums` now runs `find . -type f ! -path ./SHA256SUMS` instead of `! -name SHA256SUMS`. Only the top-level SHA256SUMS is left out of its own list; a nested one such as packages/<run>/SHA256SUMS is now covered. The comment was updated to match.
- /home/daniel/Projects/ScholarChain/scripts/tests/test-evidence-lib.sh: S1 test. It builds a stage containing packages/run-1/SHA256SUMS and runs 5 assertions:
  - the nested file is listed;
  - there are 3 lines and the top-level file is not one of them;
  - the top-level file is not listed;
  - `sha256sum -c` verifies;
  - tampering with the nested SHA256SUMS is detected.
- /home/daniel/Projects/ScholarChain/scripts/tests/stubs/curl: R1. Four new explain scenarios, each breaking exactly one X1 condition:
  - `explain-over-vector`: vectorLimit 51, above the configured 50;
  - `explain-other-query`: the response names queryId qry-stub-other;
  - `explain-wrong-schema`: schemaVersion explain-response-v0;
  - `explain-wrong-status`: HTTP 202 with an otherwise valid body.
  - The header documents all four.
- /home/daniel/Projects/ScholarChain/scripts/tests/test-smoke-test.sh: R1. Four new cases (17 assertions). Each asserts that X1 failed with exit 50, and that the unrelated checks still passed, so each case isolates its one condition. The header was updated.
- /home/daniel/Projects/ScholarChain/scripts/tests/test-experiment-lib.sh: the optional clean-tree note, done because it was cheap. `sc_require_clean_tree` is run against a throwaway `git init` repository (nothing is staged or committed): a clean tree returns 0; an untracked file returns 20 and the file is listed. A static check confirms run-experiment.sh calls the function (line 191). 4 assertions.

scripts/smoke-test.sh is not changed: the review found it correct and the defect was only in test strength. I did not touch reports/deployments/phase-13-plan/ or experiments/**.

COMMANDS RUN:
1. `bash scripts/tests/test-evidence-lib.sh` with the new test and the OLD library: exit 1, "99 passed, 3 failed":
   - FAIL lists the nested packages/run-1/SHA256SUMS (expected '1', got '0')
   - FAIL lists all three files and not itself (expected '3', got '2')
   - FAIL a tampered nested SHA256SUMS is detected by the top-level SHA256SUMS
2. The same test after the fix: exit 0, "102 passed, 0 failed".
3. `bash scripts/tests/test-smoke-test.sh` against the unchanged smoke-test.sh: exit 0, "106 passed, 0 failed" (89 before this repair).
4. R1 mutation proof. `mutate_x1.py` copied scripts/ and infra/config/ into scratch mini-repos, each with exactly one X1 condition removed from the copied smoke-test.sh, and the copied test-smoke-test.sh ran against each copy. Nothing in the repository was mutated. Results:
   - With the pre-repair suite (the R1 block cut from the copy, 89 assertions), 4 of 7 mutants survived (rc=0, 89/0): the status==200, schemaVersion and queryId conditions and the vectorLimit bound. The graphLimit, maxPathDepth and null-plan mutants were caught. So the gap was 4 conditions, not 3: the review did not mention the HTTP status condition, and it is now covered too.
   - With the repaired suite, all 7 mutants were caught (rc=1):
     - m1-status: 105/1 (explain-wrong-status)
     - m2-schema: 104/2 (explain-wrong-schema)
     - m3-queryid: 104/2 (explain-other-query)
     - m4-graph: 104/2 (explain-over-bound)
     - m5-vector: 104/2 (explain-over-vector)
     - m6-depth: 104/2 (explain-over-depth)
     - m7-nullplan: 104/2 (explain-no-plan)
5. `bash scripts/tests/test-experiment-lib.sh`: exit 0, "74 passed, 0 failed".
6. `bash -n` on the 5 changed files: all ok.
7. `shellcheck -x -P SCRIPTDIR -S style` on the same 5 files from the repository root: exit 0, no output. My first attempt ran from scripts/ and gave SC1091/SC2034 noise, because the source directives are relative to the repository root. No gated script was changed, so none needed its own call.
8. `pgrep` before starting sbt: none was running. Then `./scripts/check.sh` (exact, no arguments, working tree): exit 0.

TEST RESULTS (./scripts/check.sh, per-gate output as printed):
- G1 PASS 13s agent constitution (validate-agent-files.sh): "RESULT: PASS"
- G2 PASS 164s hook regression cases (test-hooks.sh): "test-hooks: 796 passed, 0 failed"
- G3 PASS 1s JSON configuration parse
- G4 PASS 0s hook syntax (bash -n)
- G5 PASS 1461s sbt check (format, build policy, compile, tests, contract tests, markTestRun). sbt test totals:
  - 381, 381, 140, 425 (2 ignored), 292 (3 ignored), 196, 116, 137, 15, 286 and 5, all "Failed 0, Errors 0"
  - "[success] Total time: 1429 s"
- G6 PASS 59s dataset validation (offline):
  - validator self-tests 48/0
  - fetch-script tests 24/0
  - bounded-transfer tests 28/0
- G7 PASS 0s shell syntax: "bash -n: 26 files checked"
- G8 PASS 13s: "shellcheck 0.11.0: 26 files, -x -P SCRIPTDIR -S style" / "shellcheck: no findings"
- G9 PASS 37s script self-tests: "RESULT PASS 5 test files". Self-test counts:
  - test-evidence-lib 102/0 (was 97)
  - test-experiment-lib 74/0 (was 70)
  - test-metrics-lib 16/0
  - test-script-docs 12/0
  - test-smoke-test 106/0 (was 89)
  - Total 310 passed, 0 failed.
- G10 PASS 1s terraform fmt -recursive -check
- G11 PASS 14s terraform init -backend=false and validate
- "CHECK RESULTS target/check/20261112T195608Z-109fb36e1b92"
- "==> [check] RESULT PASS all 11 gates passed"

VALIDATION RESULTS:
- fmt: G10 PASS. validate: G11 PASS.
- bash -n: 5 changed files ok; 26 files in G7.
- shellcheck: no findings (5 changed files; 26 files in G8).
- Security scan: not applicable. No Terraform changed in this repair.

PLAN SUMMARY: not applicable. No Terraform change and no plan was run; the Phase 13 plans of record (270/0/0/0 and 329/0/0/0) are unchanged.

REQUIRED ENVIRONMENT VARIABLES (names only): none new.

HUMAN APPROVAL POINTS: none new. Phase gate only.

ASSUMPTIONS:
- configHash note (no change made). The run manifest's `configSha256` (and `config.sha256` in cloud mode) is `sc_sha256` of the configuration file's bytes (scripts/run-bounded-pipeline.sh line 297 local, line 602 cloud).
- The Spark run report's `configHash` is `ConfigDocument.canonicalHash` (modules/core/src/main/scala/scholarchain/core/config/ConfigLoader.scala:264, passed in at modules/spark/src/main/scala/scholarchain/spark/config/SparkAnalyticsConfig.scala:186). That is `sha256:` over the resolved configuration with keys sorted, one `path=value` line each and values JSON-escaped, so it ignores comments, whitespace and key order.
- The two hashes measure different things, so they differ by design: the manifest pins the exact file, and Spark pins the semantic content. This settles the "unverified" in agent-report-04.

RISKS:
- The `explain-wrong-status` scenario (202 with a valid body) is synthetic; it exists only so that removing the status==200 condition fails the suite.
- The existing archive at reports/deployments/phase-13-plan/evidence/ still has the old SHA256SUMS that leaves out packages/.../SHA256SUMS. I left it alone as instructed. It is internally consistent (10/10 OK), and that file's hash is recorded in archive.json.
- Unrelated: the guard refused one read-only grep that named run-bounded-pipeline.sh together with a pattern containing `\|`. I read the file with the Read tool instead and did not retry a variant.

MANUAL ACTION REQUIRED:
- Human: F5 from review-report-02 still stands. `chmod +x scripts/run-experiment.sh scripts/archive-evidence.sh`, or commit both as 100755.
- Optional (deploy-engineer, human decision): re-archive with the fixed library under a new archive ID if a SHA256SUMS that covers the nested file is wanted. The existing archive is immutable and is not overwritten.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code review of the repair-02 diff (scripts/lib/evidence.sh and scripts/tests/**), then human sign-off of Phase 13. No apply.
```

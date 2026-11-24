# Phase 15 review report 16: code-reviewer, work order 24 change set (F1: explain timeout 6000 ms)

Archived by the orchestrator on 2026-11-24, condensed from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: read-only adversarial review of the uncommitted infra/** and scripts/** changes against HEAD d6c3c27 (agent-report-55).

COMMANDS RUN:
- hashes: `git diff | sha256sum` 91263044… and the new test a624ebbd…, both matching;
- diffs and greps across the config, core, services, storage, terraform, scripts and experiments;
- bash -n and shellcheck on the new test: clean.
- The guard refused one grep naming a gated script. It was not retried; the Read tool was used.

TEST RESULTS: not run (read-only). From target/check/20261124T045530Z-d6c3c27c7900/check.log: test-config-read-timeouts 14/0, course-inputs 25/0, rag-runtime 15/0, script-docs 97/0, 26 test files, 12/12 gates. The changed files' mtimes predate the check start.

VERDICT: APPROVE (2 minor)

VERIFIED:
- **The bulkhead limit is the one that fires.** `store.call(timeoutMs)` → `f.get(timeoutMs)` → 504 (ReadServices.scala:198, Resilience.scala:169 and 224-227, Composition.scala:380-390).
  - Response encoding runs outside the limit.
  - No inner storage limit is shorter than 6000; 6000 now fits one or two transient retries.
  - The only core constraint is 1..300000.
- **The arithmetic holds:**
  - 6000 ≥ 5530;
  - 6000 + 5000 ≤ 15000 (X1 curl, smoke-test.sh:643);
  - 6000 < 60 s drain < 120 s maxRequest < 130 s ALB;
  - evidence: 2500 ≥ 1908, and 2500 + 5000 ≤ 15000.
- **No HTTP client calls explain.**
- **Config:**
  - the right blocks in all 4 files;
  - C2 (course = 10k) and C1 (50k = 10k with the substitution) hold;
  - config_input_binding holds;
  - the services image carries the course file, so the change goes live only after a rebuild and deploy;
  - run-bounded-pipeline requires the committed config sha to equal the deployed outputs, so no pipeline run can bind to deploy 2 or 3 outputs after this commit (intended).
- **Test:**
  - path-aware YAML reads that skip comments;
  - fails closed on missing values;
  - mutations guarded by cmp;
  - the explain-only check;
  - expected messages match;
  - follows the harness and the G9 glob.
- **Docs and security:** README rows match; the test prints numbers only and isolates credentials; no capacity change.

FINDINGS (both minor, owner infra-engineer):
- **F-1 | config comments (course, 10k, 50k :367-370; samples :352-355) and scripts/README.md:181.**
  - Issue: the evidence justification ("2 GetItem calls, decodes one item", worst 954 ms) holds only for the bundleId scope that E1 exercises. The queryId scope adds an audit read and a cold decode, and the ID-only scope runs paged GSI queries. Both are unmeasured, so their headroom against 2500 is unverified.
  - Fix: scope the comment and README row to bundleId and record the other scopes as unmeasured. Optionally have smoke record E1 and X1 latencyMs.
- **F-2 | scripts/tests/test-config-read-timeouts.sh:76-77, 91.**
  - Issue: no mutation proves that the drainSeconds, maxRequestSeconds or E1-curl relations bite. Low impact: core already bounds drain and maxRequest, and the X1 rule caps explain.
  - Also, README:187 should read "a curl limit below timeoutMs + 5 s".
  - Fix: add scratch cases (drainSeconds 5, E1 curl 7) and reword the README line.

RISKS:
- 6000 ms rests on 7 samples; F2 (warmup) is the durable fix.
- Queue wait consumes the budget above 8 concurrent explain calls.
- During a DynamoDB fault, permits are held up to 2.4× longer (bounded by the breaker).
- Pipeline runs must wait for the deploy at the fix commit.
- The live effect needs the rebuilt image.

NEXT GATE: the human decides whether F-1 and F-2 are fixed before the commit (neither blocks), then the commit, image build, plan, approval and deploy 4.

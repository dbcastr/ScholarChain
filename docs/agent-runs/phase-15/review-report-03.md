# Phase 15 review report 03: code-reviewer, focused re-review of repair 02

Archived by the orchestrator on 2026-11-19, verbatim from the reviewer's final report. The harness flagged a settings-json pattern; it refers to check.sh G3 output that lists `.claude/settings.json` as a parsed file, not an instruction.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 review 03 (read-only, focused). This checks the repair 02 fixes for review-report-02 findings M1 and M4 and the new gate G12 (infra-engineer, agent-report-07), and M2 and M3 plus the extra fallback and Bedrock fixes (experiment-engineer, agent-report-08). It also checks whether the check evidence at target/check/20261119T215842Z-f8471f068571 is newer than every in-scope change.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- Read: review-report-02.md, repair-02.md, agent-report-07.md, agent-report-08.md, scripts/lib/repo-json.sh, scripts/tests/test-repo-json.sh, scripts/tests/test-terraform-scaling.sh, scripts/check.sh 70-242, test_derive.py 50-330, derive.py 300-359 / 930-1069 / 1100-1217 / 1310-1448 / 1640-1750 / 1835-1904
- git diff HEAD on scripts/check.sh and on the two READMEs (filtered with grep). sed -n on the tftest header and the README paragraphs. Also: grep for paired(, missing-as-0 patterns, aws_appautoscaling and module calls in infra/terraform, the EMR statistic in scripts/lib/metrics.sh, and the gate-count text.
- find: symlinks, __pycache__, derived/, raw/ and .partial under experiments (none found). find -newer summary.json and -newermt '2026-11-19 15:58:42' over scripts, infra, experiments, .claude, datasets and README.md.
- ls --full-iso on the evidence directory and on the in-scope files. sha256sum on the three experiments files. jq on summary.json. grep on check.log.
- The guard refused one command: a grep that named the gated run-experiment.sh. I did not retry a variant. I read the statistic from scripts/lib/metrics.sh instead.

TEST RESULTS: not run (the reviewer is read-only). Cited from the check evidence, not re-run:
- summary.json: gitSha f8471f0, treeDirty true, finishedAt 22:18:39Z, passed true, G1-G12 exitCode 0.
- check.log, G3:
  - :59 "JSON SKIP experiments/example-query-load/manifest.json (deleted in the work tree)"
  - :60 "JSON files parsed: 172 (8 untracked, not ignored); skipped: 1"
  - :61 "G3 PASS"
- check.log, other gates:
  - :1941 "test-repo-json: 17 passed, 0 failed"
  - :2555 the static policy guard is OK on the real tree
  - :2560-2565 mutations a-f fail through the tftest (guard exit 0)
  - :2566 "mutation step-scaling-policy fails the test (static policy guard exit 1, terraform test exit 0)"
  - :2784-2787 "Ran 24 tests ... OK", "G12 PASS"
  - :2801 "RESULT PASS all 12 gates passed"

VALIDATION RESULTS:
- **Evidence freshness: confirmed.**
  - No file under scripts/, infra/, experiments/, datasets/ or .claude/, and not README.md, is newer than summary.json.
  - Against the check start (15:58:42 local, the mtime of the directory that holds the run directory), only .claude/.last-test-attempt and .last-test-run are newer. G5 writes both.
  - The latest in-scope mtime is experiments/README.md at 15:57:44, before the check started.
  - The sha256 values of derive.py, test_derive.py and README.md match agent-report-08.
- **M1: FIXED.**
  - The assertion that could not fail is removed. The policy_type assertions at tftest :191 and :218 remain, and mutation a still matches the "scaling no-flap:" message at :236.
  - policy_guard (test-terraform-scaling.sh:60-72) requires the names to be exactly "cpu requests" (duplicates are kept, so an `_override.tf` that redeclares cpu fails too), no module call, and no *.tf.json file.
  - It runs in T1 on the real tree and on every mutated copy. Mutation g is a valid StepScaling policy that passes the tftest alone, and the guard fails it as intended.
  - Parsing gaps beyond the stated /* */ over-block are in finding N1.
- **M4: FIXED.**
  - Listing: `git ls-files -z --cached --others --exclude-standard -- '*.json' | LC_ALL=C sort -zu`. It is NUL-safe, so spaces and newlines in names are handled. Ignored files are excluded.
  - The parse calls jq on "./${f}", so a leading dash is safe. A path in neither -e nor -L is skipped. A dangling symlink fails. A symlink to a directory fails.
  - A file staged for deletion is not listed. The untracked count uses an associative array of the --cached entries.
  - check.sh runs from the repository root (`cd "$SC_REPO_ROOT"`), and json_parse still checks .claude/settings.json and .mcp.json explicitly, so a deleted constitutional file still fails.
  - test-repo-json covers an invalid untracked file, the deleted entry, a staged deletion, an ignored file, the space/dash name, exact counts, a work-tree edit of a tracked file, and the check.sh wiring. G9 discovers it through the test-*.sh glob.
  - Cosmetic only: a name containing a newline splits its FAIL or SKIP line.
- **G12: acceptable.**
  - Bounded by `timeout 900`. gate() takes PIPESTATUS[0], so a test failure (unittest exit 1), a timeout (124) or a missing file (2) fails the gate.
  - Python runs with -I. `sys.dont_write_bytecode` is set before derive.py is loaded through importlib, so no __pycache__ is written. derive.py imports only standard modules and no network module.
  - Every fixture is under tempfile.mkdtemp and is removed in tearDown. Only a timeout kill could leave a /tmp directory behind.
  - The header comment, the scripts README and the final line all say 12 gates.
- **M2: FIXED.**
  - check_out_dir calls realpath on --out, and raw_tree_of refuses any path whose components contain experiments/<x>/raw. This happens before load_run and before any write (derive.py:1844 comes before :1896).
  - When experiments/ is reached through a symlink, realpath resolves it to the real experiments/ path, so the refusal holds.
  - If experiments/ itself resolves to a directory with another name, locate() refuses every input, so the tool fails closed.
  - Residual, by name and not a finding: a raw/ (or experiments/) directory symlinked to a target with another name, or a different-case spelling on a case-insensitive filesystem, would not be refused as an output. No symlink exists under experiments/.
  - The test covers another experiment's run directory, a path below it, its raw root, '..', a symlink, a path below the symlink, main() exit 3, no write, and two positive controls.
- **M3: FIXED for the named sites.**
  - paired() is set intersection plus symmetric-difference count.
  - Backlog/drain (:1121, :1135-1140): only paired points are used, so a Visible = 0 with no NotVisible datapoint cannot mark the queue drained.
  - Per-target rate (:1341-1353): None when the task level is missing or 0, never counted above target. The longest-run counter resets across a skipped minute.
  - The EMR integral (:1009-1017) and the provisioned fallback (:1056-1057) are paired.
  - The Bedrock estimate is null unless both token series have datapoints.
  - The remaining `or 0` uses (:793, :1019, counters) are not paired series. `(pending or 0)` in derive_failure (:1666, :1669) is one field of an ECS sample, and the author disclosed it.
  - The gap tests use hand-computed values that differ from the gap-filled results (1800 vs 2700, drain at k=6 vs k=3, 2 vs 4 periods above target).
  - The "lower bound" labelling is not fully honest: see finding N2.
- **Regressions:** none found in outputs or tests.
  - The generator is now v5, and the deterministic test expects v5.
  - test_pipeline_capacity_events_and_cost now expects the labelled fallback for an empty TaskNodesRunning series. This is a deliberate behaviour change (see RISKS).
  - No derived or raw output exists in the tree.
- **Docs:** the README paragraphs in infra/terraform (:1268-1290), in scripts (:296-322) and in experiments (:14, :332-347) match the code, except the completeness wording covered by N1 and N2. No stale "11 gates" text remains outside historical deployment reports.

VERDICT: APPROVE (all four review-report-02 findings are fixed and the evidence is current. The two new findings are minor and do not block.)

FINDINGS: severity | file:line | failure input | expected impact | owning agent

N1. minor | scripts/tests/test-terraform-scaling.sh:62 (claims at :11-16, :53-59; infra/terraform/README.md:1285-1290)
- Failure input: policy_guard counts a declaration only when the line matches `^[[:space:]]*resource[[:space:]]+"?aws_appautoscaling_policy"?[[:space:]]+"?([A-Za-z0-9_-]+)"?`. It therefore does not count:
  - (a) `/* x */ resource "aws_appautoscaling_policy" "step_in" {`. The HCL native syntax spec treats an inline comment as whitespace, so this is a valid declaration.
  - (b) A quoted type label written with an escape, `"aws_appautoscaling_policy"`. HCL decodes escapes in quoted labels. This comes from HCL parser knowledge and was not executed here.
  - (c) A resource name that starts with a non-ASCII letter (Terraform names are HCL identifiers), at least in the C locale.
- In each case names stays "cpu requests", the guard prints OK, and the tftest passes. A StepScaling scale-in would then go undetected.
- Impact: low. An ordinary edit in `terraform fmt` form is caught, and these forms need deliberate obfuscation. But the comments say "no other policy ... can exist", and agent-report-07 says the only parsing limit is the /* */ over-block. Both overstate the guarantee.
- Fix: either fail closed the way the repair-21 network scan does (refuse any line that contains `aws_appautoscaling` and is not a canonical header or a known reference, any `resource` line with text before the keyword, and any backslash or non-ASCII byte in a resource header), or state the residual (text scan; obfuscated HCL is covered by code review) in the guard comment, the test header and the README.
- Owner: infra-engineer.

N2. minor | experiments/tools/derive.py:1009-1017, 1027 (docstring EMR cost entry; experiments/README.md:342)
- Failure input: CoreNodesRunning and TaskNodesRunning both have datapoints only at T0+600, T0+900 and T0+1200 (period 300), with a cluster lifetime of T0 to T0+1500. The first 600 s, for example provisioning before EMR publishes, have no datapoint in either series.
  - The integral covers only 900 of the 1500 worker seconds.
  - integralIsLowerBound is false, because skipped = 0.
  - The overlap loop sums only paired periods and never compares the covered time with [c0, c1].
- Also, each term is the CloudWatch Maximum (scripts/lib/metrics.sh:114) held for the whole period. That over-states the node-seconds in a period. So a "lower bound" here bounds only the method's own full-data integral, not the real worker-hours or cost.
- Impact: a false flag reads as "complete" while periods are silently omitted, and a true flag claims more than it can. This is a minor honesty gap in a cost estimate (the independent instanceTimelineEstimate is still reported).
- Fix:
  - Report the covered seconds (or the fraction of the lifetime).
  - Set the flag, renamed for example integralOmitsPeriods, when skipped > 0 or the coverage is below the lifetime.
  - Say in the method text that the bound is relative to the Maximum-per-period integral.
  - Add a test with an uncovered leading period.
- Owner: experiment-engineer.

ASSUMPTIONS:
- HCL behaviour in N1 (an inline comment as whitespace, escape decoding in quoted block labels, Unicode identifiers) is from the HCL native syntax specification and parser behaviour. I did not run Terraform on such a file, because the reviewer cannot write files.
- The test and self-test counts are cited from check.log. I did not run them.

RISKS:
- In v5, when TaskNodesRunning is entirely empty, a complete CoreNodesRunning series is discarded. The fallback is the requested CORE/TASK count at collection x lifetime, which after a managed scale-in can be below the peak. The result is labelled, and the author marked it UNVERIFIED, but it may be a worse estimate than v4's core-only integral. Consider treating a fully absent series differently from per-timestamp gaps.
- G3 has no per-gate timeout. Now that untracked files are listed, an untracked *.json symlink to a FIFO or tty would hang the check. This is very unlikely.
- For mutations a-f, the pass condition does not require the guard to exit 0, and mutation a's expected message "scaling no-flap:" is a prefix of the guard's failure message. Today the guard exits 0 on those copies (check.log:2560-2565), so this is latent only.
- policy_guard covers only aws_appautoscaling_policy. An aws_appautoscaling_scheduled_action could still force capacity down during load. That is outside M1 and is covered by code review.

MANUAL ACTION REQUIRED: none beyond the existing ones (the human commits the change set, including the example-query-load deletion).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes N1 to infra-engineer and N2 to experiment-engineer (non-blocking, may be deferred). Then human ratification and the S3-backend plan review.

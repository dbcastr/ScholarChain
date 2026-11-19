# Phase 14 review report 07: code-reviewer (repair 04, and final C1 coherence pass)

Archived verbatim by the orchestrator on 2026-11-15. The harness flagged the report for an "instruction-shaped pattern (settings-json)". The only match is the reviewer's factual mention that `.claude/settings.local.json` appears in the Git-ignored list. It contains no instruction.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Final read-only review of Phase 14 commit candidate C1. Part A covers infra-engineer's repair 04 (docs/agent-runs/phase-14/repair-04.md; author's report agent-report-07.md; inputs review-report-05 finding 1 and its RISKS item "the eval extraction is unbounded"). Part B is a coherence pass over the whole C1 change set against HEAD b8e614c, excluding docs/agent-runs/**.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- git diff HEAD --stat; git diff HEAD on test-script-docs.sh, harness.sh, check.sh, iam.tf, locals.tf, compute.tf and LoaderCli.scala; git status --porcelain with --untracked-files=all and with --ignored.
- diff of the scratchpad r04 copies against the repository:
  - check-orig.sh vs scripts/check.sh;
  - test-docs-before.sh vs test-script-docs.sh;
  - test-after-done-comment.sh vs test-script-docs.sh;
  - check-done-comment.sh and check-done-indented.sh vs check.sh.
- grep on the r04 out-*.txt files; wc -l on check.sh and on a scratch variant; grep for the loop line in check.sh; grep for sc_warn/sc_info in common.sh; grep of workflow.tf for cmd_record_manifest, spark_run_dir and spark_run_id; grep of LoaderCli.scala; grep of the READMEs for stale claims.
- ls --time-style=full-iso on the files in scope, the r04 scratchpad, infra/terraform, backends/ and bootstrap/state-backend (directory listing only; I read no state or plan file).
- find -newer prompt.md and find -newer review-report-05.md over the source trees.
- jq on target/check/20261115T072532Z-b8e614c5eb50/summary.json and on the two latest plan summary.json files.
- grep on that check.log for results.
- Read: repair-04, agent-report-07, review-report-05, review-report-06, step-00, step-01, step-02, test-script-docs.sh (full), check.sh (full), make-copies.sh, run-copies.sh, RecordRunManifestCommand.scala, scripts/README.md lines 135-180.
- The guard refused two read-only commands, and I did not retry either:
  - a grep whose pattern held `$`;
  - a find whose name patterns included tfstate.
  I used git status --ignored instead. I did not run sbt and executed no script.
TEST RESULTS: not run (the reviewer is read-only). Observed in target/check/20261115T072532Z-b8e614c5eb50:
- check.log has "test-script-docs: 97 passed, 0 failed", "==> [script-tests] RESULT PASS 6 test files", "[check] G9 PASS (20s)" and "==> [check] RESULT PASS all 11 gates passed".
- summary.json has gitSha b8e614c5…, treeDirty true, passed true, and all of G1-G11 true.
- The run started at 07:25:32Z (01:25:32 local), after the last repository edit (check.sh at 01:24:19 local). No source file under scripts/, infra/ or modules/ changed after it.
VALIDATION RESULTS:

Part A (repair 04): CLOSED. Finding 1 and the eval-bounding risk are both resolved.

1. The headers are now accurate.
   - test-script-docs.sh:2-12 lists the eval of check.sh's loop, the six-line bound, `env` in the subshell, and the harness calls in subshells.
   - harness.sh:9-15 says the tests execute smoke-test.sh, the sourced libraries and one bounded fragment of check.sh.
   - check.sh:25-29 says the override warning goes to stderr only, before check.log exists. This is true: sc_warn writes to stderr (common.sh:43), the loop is at check.sh:85-90, and the log is created at check.sh:97-98.

2. The bound runs before any eval and fails closed on every mismatch.
   - Extraction is at test-script-docs.sh:264, the bound at :270-279, and the eval at :285, inside the passing branch only.
   - The pass condition is exact string equality: ck_block == ck_first + newline + the literal 5-line body. The RHS is fully quoted, so it is a literal match, not a pattern. ck_first is the text before the first newline and must match `^for v in SC_T_[A-Z_]+( SC_T_[A-Z_]+)*; do$`.
   - So the evaluated text is exactly the six expected lines. The only variable part is a list of `SC_T_[A-Z_]+` names, which cannot hold `$`, quotes, `;` or substitutions.
   - Every listed case fails closed:
     - `done  # x` or an indented `done`: awk runs to EOF, giving 137 lines (221-85+1, verified);
     - an extra or a missing line: 7 or 5 lines;
     - a changed body or warning text: equality fails;
     - CRLF or trailing whitespace: the regex or equality fails;
     - a missing loop: the empty block counts as 1 line.
   - Each mismatch records 4 FAILs (:293-296) and never evaluates.
   - Answer to "can the eval still run anything other than the six expected lines?": no. Even an unexpected name in the list would only `unset` an `SC_T_*` variable inside the `$( )` subshell, with sc_warn redefined locally.

3. The scratchpad demonstration matches the code.
   - test-after-done-comment.sh differs from the repository test only in the harness `source` line and `check=`.
   - check-done-comment.sh and check-done-indented.sh differ from check.sh only at the `done` line plus a sentinel line that writes a flag file.
   - check-orig.sh is the pre-repair check.sh.
   - The outputs match the report:
     - before: "sc_git_sha: command not found" and "SC_REPO_ROOT: unbound variable" (code beyond the loop ran);
     - after, control: "ok ... exactly the expected six lines", 97 passed, 0 failed;
     - after, both variants: "got 137 lines ... NOT run", the 3 "not run" FAILs, and 93 passed, 4 failed.
   - run-copies.sh deletes the flag files before each run, so "sentinel flag files: none" is meaningful.

4. check.sh's code is unchanged; only the header changed.
   - `diff check-orig.sh scripts/check.sh` shows only header lines 27-29.
   - The test diff against test-docs-before.sh is the header plus the bound block only.
   - harness.sh's non-header code still matches what review-05 approved: the list, exit 10, `+x`, and the summary notice.
   - Nothing else under scripts/, infra/ or modules/ is newer than review-report-05.md.

Part B (coherence of C1): CONSISTENT.

- Every change maps to an archived order:
  - infra/terraform/** (10 modified files plus dns.tf) and scripts/** (13 modified, plus api-hostname.sh, aws-calls.sh, test-api-hostname-lib.sh and 10 fixtures): work orders 01 and 03, repairs 02 and 04;
  - modules/storage/** (LoaderCli.scala and SparkLoadExport.scala modified; RecordRunManifestCommand.scala, RunManifestRecorder.scala and RecordRunManifestSuite.scala new): work order 02, repairs 01 and 03.
  - No storage file changed after review-report-06.
- No stray files. git status --untracked-files=all lists nothing outside those paths and docs/agent-runs. The --ignored list holds only generated output (target/, .bsp/, .terraform/, test markers), the human's .claude/settings.local.json, a root .env (not changed during the phase; I did not read it), and the bootstrap tfplan and state. Those two were written 2026-11-14 21:44-21:47 local by the human bootstrap (preflight step H1), are Git-ignored, and are not part of C1. No .orig, .bak, .rej, log or mutation copy is in the tree. All mutation and demonstration copies live in the session scratchpad outside the repository.
- Nothing outside the infra-engineer and storage-engineer territories changed:
  - no constitutional file (CLAUDE.md, docs/agents.md, .claude/**, .mcp.json);
  - no build file (.gitignore, build.sbt, project/**).
- The state machine matches the storage CLI. workflow.tf:321-324 passes `record-run-manifest --graph-run-id $.records.spark.parsed.runId --graph-run-dir $.records.spark.parsed.runDirectory` with no --max-rejects. That equals RecordRunManifestCommand.flags = {graph-run-id, graph-run-dir} (:28), and the command is registered in LoaderCli.commands (LoaderCli.scala:268-275). The Choice guard at workflow.tf:623-624 requires `run-*` and the canonical graph prefix. A directory naming another run is refused by the CLI with exit 2 (RecordRunManifestCommand.scala:62-69), so it fails closed.
- infra/terraform/backends/course.s3.hcl is absent. Only course.s3.hcl.example exists, dated 2026-11-08.
- The plans still apply. The latest review plans (20261115T054355Z-defaults and 20261115T054415Z-all-toggles) postdate the last infra/terraform edit (23:34:26 local). Their summary.json files show 280/0/0/0 and 333/0/0/0, with no stateful deletion or replacement.

VERDICT: APPROVE. There is no critical or major finding.

FINDINGS: severity | file:line | failure input | expected impact | owning agent
- None at critical or major severity.
- Residual nits for the human gate (not blocking; all infra-engineer):
  1. nit | scripts/tests/lib/harness.sh:14-15 vs scripts/tests/test-script-docs.sh:12. The harness says "Everything else in test-script-docs.sh only reads files", but the test's own header also lists harness calls in subshells, and the test runs `git check-ignore` and `find`. The two headers differ slightly. No run-time effect.
  2. nit | scripts/tests/test-script-docs.sh:13-14. The list of checks follows the new exceptions list after only a blank comment line, with no lead-in, so it can read as more exceptions. The same structure was already in HEAD.
  3. nit | scripts/README.md:177-179. It says what test-script-docs.sh checks about check.sh's loop, but not that it runs the loop with eval, bounded to six lines. Not false, only incomplete.

ASSUMPTIONS:
- The scratchpad outputs are what the drivers produced. I checked that they agree with the drivers, the diffs and the timestamps; I did not re-run them.
- I take the bootstrap state and plan files to be the human's preflight H1 bootstrap, from their timestamps and step-00-preflight.md. I did not open them.

RISKS (carried; accepted residuals for the gate):
- Exact-text coupling (intended): any edit to check.sh's loop body or warning text makes G9 fail until the expected text in test-script-docs.sh:272-276 is updated with it.
- The override warning is still not recorded in check.log or summary.json. Only the header now says so.
- Still open from review-report-05:
  - the copy tripwire is a heuristic;
  - the fixture names trigger guard over-blocks on shell commands;
  - the scanner's getline continuation can cross file boundaries;
  - the read-only scanner is heuristic for a service or operation held in a variable.
- Still open from review-report-06: no test exercises the loadExport naming branch of checkAnchorBytes (SparkLoadExport.scala:473-476). That would go to storage-engineer as optional hardening.
- The human-created deployment role and domain (step-01, step-02) are outside Terraform. They must be disclosed in human-gate.md, as those records note.

MANUAL ACTION REQUIRED: the human reviews the diff, ratifies and commits C1, and decides the residual nits above. Then, per step-00-preflight: write backends/course.s3.hcl (commit C), run plan.sh, and write the approval record (commit A).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: human gate for C1. The orchestrator records the nits as accepted residuals; the repair loop is closed as announced.
```

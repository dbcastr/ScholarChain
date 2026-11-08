# Phase 11 review report 05: code-reviewer, final review (R5 hook round, R2-4 datasets)

Archived verbatim by the orchestrator from the code-reviewer's final report.

Harness note: the hand-back was flagged as matching an instruction-shaped pattern (settings-json). The match comes from the report's read-only analysis of `.claude/settings.json` allow rules; the text contains no directive aimed at the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: docs/agent-runs/phase-11/repair-23.md. Final read-only adversarial review of the Phase 11 constitutional diff against HEAD 96654ed (R5, agent-report-18), the datasets/** R2-4 diff (agent-report-19), and the scope-3 file-change check.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- Read: repair-23, review-report-04, repair-22, agent-report-18, agent-report-19; the whole of guard-dangerous.sh (lines 1-1174); test-hooks.sh lines 380-449; test-fetch-scripts.sh lines 220-459.
- git diff --stat, and git diff of CLAUDE.md, docs/agents.md, code-reviewer.md, fetch-openalex.sh, sc_datasets.py, dataset-manifest.yaml and README.md.
- git grep on the HEAD guard (alias, GIT_CONFIG, command-word comparisons).
- jq of the settings.json allow and ask lists.
- grep -n on test-hooks.sh, docs/agents.md, fetch-openalex.sh and test-fetch-scripts.sh.
- sed -n 1,45p of common.sh.
- find -newer review-report-03.md, excluding .git and target.
- Finding 9, live check: a read-only grep whose pattern was a WRITE_RE word and whose path was under .claude/ was allowed and printed 1. The same kind of command was refused in round 4.
- No command under test was fed to any shell. Every bypass below comes from static reading and is described as a mechanism, not as runnable input.
- Session note: one of my turns was stopped by a safety classifier. I did not regenerate it. The analysis continued statically.
TEST RESULTS: not run (the reviewer is read-only). Relied on the archived reruns: test-hooks 404/0, validator PASS, validate-datasets OK (48/0, 24/0, 28/0), and `sbt check` exit 0.
VALIDATION RESULTS: each finding was traced through the cited lines of the current working tree. The guard never refused one of my Bash calls in this session.

VERDICT: REQUEST_CHANGES (one critical and six major findings in the constitutional diff). The datasets R2-4 diff alone would be APPROVE.

FINDINGS (severity | file:line | mechanism | impact | owner)

N1. critical | .claude/hooks/guard-dangerous.sh:231, :240-244, :691, :819-821, :825; docs/agents.md:123, :148, :150 | factory-engineer
- Mechanism: the floor-family test compares raw words against `^(git|terraform|...)$`.
  - It never takes the basename. It never dequotes backslashes.
  - In brace_floor_check it runs on `noq`, which deletes quoted spans entirely, so a quoted command name disappears.
  - Result: a floor command named by path is not treated as floor-family (glue_floor_check :691 and brace_floor_check :821). In brace_floor_check the same is true when the name is quoted or backslash-escaped.
- Two refusals depend on that test:
  - (a) glue_floor_check, the R5 fix for finding 7. A non-empty literal glued to a variable in an argument of a path-named terraform is not refused. The glue variant (:785) cannot rebuild the keyword, so the R3-1/finding-7 class reopens.
  - (b) The brace rule. Line 825 refuses a prefix-glued brace only for `..` ranges, not for comma alternatives. docs :123 and :148 claim "glued to a prefix/suffix is refused". The glue, separate and drop variants cannot rebuild prefix-plus-alternative. A comma brace glued to a keyword prefix in a non-detected floor command therefore passes.
- Impact:
  - The sections 1-6 literal rules (terraform apply/destroy family, for any actor; force push, for the orchestrator) can be completed by shell expansion with no refusal. For push by subagents, git_gate's qwords basename check (:664) still blocks.
  - This is outside the documented residual (whole value in a standalone variable).
  - Mitigation: the path or quoted form matches no allow rule, so the permission prompt should fire. It also bypasses the `Bash(terraform apply:*)` deny rule.
- Classification: cheap soundness. A regression against round 3 (R3's glued-`$` regex covered every command), not against HEAD.
- Fix:
  - Normalise the command word once, by dequoting and taking the basename, for FLOOR_FAMILY_RE, seg_floor_family, glue_floor_check and the brace test. Do not delete quoted spans before the family test.
  - Refuse prefix-glued comma braces, as the docs already state.
  - Add cases.

N2. major | guard-dangerous.sh:263, :293, :301, :305, :273/:661, :307, :543 | factory-engineer
- Wrappers the guard enumerates, and the docs claim are covered (:138, :157: "extracted and re-checked ... fails closed on their unresolved option forms"), still have unresolved forms that neither unwrap nor fail closed:
  - (a) No basename: the wrapper strip (:263) and extract_inners (:293) match the exact word. An enumerated wrapper (shell, xargs, env, timeout, flock, find) named by absolute path is not unwrapped. The recursive-rm gate (:543) also matches `rm` exactly, so an absolute-path rm skips it. The rm part is pre-existing in HEAD.
  - (b) Shell -c (:301) matches only a standalone `-c`. A short-option bundle containing c (the common -lc/-ec idioms) is not extracted.
  - (c) flock: util-linux also accepts the command string AFTER the lock file. After :305 drops the lock file, the inner text starts with `-c`. That c0 is not refused, because NSEG_WRAPPED is 0, so the string is never checked.
  - (d) timeout (:273 and git_gate :661) recognises only durations that start with a digit. A duration form that GNU timeout's floating-point parser accepts but that starts with a decimal point is left as c0. It does not start with `-`, so nothing fails closed.
  - (e) find (:307): a `;`-split continuation is scanned only when its first word is an action word. A continuation whose first word is another predicate, followed by a later action, is not scanned.
  - (f) xargs: when xargs's command is a bare transparent wrapper with no arguments (env, command, nice, ...), the real command name comes from stdin. The extracted inner command has no checkable c0.
- Impact:
  - Section 7 (AWS inspection-only, recursive rm, the subagent git gate) is bypassed by enumerated wrappers.
  - The docs coverage claims are false.
  - The permission prompt still fires for most of these (none are on the allow list), except through N4.
- Classification: cheap soundness, not a regression against HEAD.
- Fix:
  - Basename in normalize_segment.
  - Treat any short bundle containing c as -c for shells, script and flock-after-file.
  - Fail closed when timeout's duration does not parse, when a find continuation is not resolved, and when xargs's inner command normalises to empty.

N3. major (finding 5 PARTIAL) | guard-dangerous.sh:236-237, :867 | factory-engineer
- Mechanism: ASSIGN_RE models single and double quotes. It does not model:
  - backslash-escaped whitespace in a value;
  - an escaped `"` inside double quotes;
  - a quoted `;`, `|` or `&` in a value. The naive segmenter (:376) cuts the assignment in two before ASSIGN_RE runs, and the quote-aware rewrites run only when the command contains a newline, a parenthesis or a backtick (:867).
- In each case the tail of the value becomes c0.
- Impact:
  - The AWS and rm gates miss the real command.
  - With the quoted-separator form, git_gate's qwords stops at the unmatched quote, so the subagent git gate is missed too.
  - Section 7 only. The prompt fires, because no allow rule starts with an assignment.
- Fix: add `\\.` and `"([^"\\]|\\.)*"` to ASSIGN_RE. Run the quote-aware walker whenever the command contains a quote character.

N4. major (docs and boundary) | .claude/settings.json allow `Bash(bash -n:*)`, `Bash(sbt -batch:*)`, `Bash(sbt --client:*)`, `Bash(sbt check)`/`test`, `Bash(./scripts/check.sh)`; docs/agents.md:138 | factory-engineer
- Mechanism and impact:
  - (a) bash ignores -n in an interactive shell, and the interactive flag makes it interactive even with -c or a script file. The guard's own comment at :1146 records this for the reviewer. Section 8 refuses extra options after `bash -n` for the reviewer only. For writers, the allow rule matches the syntax-check prefix with no prompt, and the guard does not refuse an added interactive flag. Inline strings are still extracted only when `-c` is a separate word (see N2b). A script-file argument is never visible.
  - (b) The allow-listed sbt and check.sh commands run agent-authored code (tests, build definitions) with no prompt. Neither the guard nor the prompt sees it.
  - (c) The note says sections 1-6 "still fire on the literal text even inside these carriers". That is false for `make`, which the note itself lists, and for any script file: the text is not in the command.
- The docs' statement that the permission prompt is the boundary, and that no listed interpreter is on the allow list, is therefore incomplete. Harness prefix semantics are UNVERIFIED.
- Fix:
  - The guard refuses any option after `bash -n`/`sh -n` for every actor (reuse :1143-1147).
  - Document agent-authored code run through allow-listed build commands, and script files or Makefiles, as a named residual covered by review, not by the prompt.
- Classification: (a) is cheap soundness. (b) and (c) are documentation.

N5. major (regression against R4; finding 6 PARTIAL) | guard-dangerous.sh:619 | factory-engineer
- Mechanism:
  - git_config_check enumerates specific environment names.
  - GIT_CONFIG_PARAMETERS, which git reads as inline `-c` config, matches none of the patterns. `GIT_CONFIG=*` requires `=` immediately after the name.
  - R4's raw `=!` check refused a value that carried a shell alias for subagents. That check was removed as "subsumed", so this form is now allowed.
- Impact:
  - Config injection (for example a `!` alias) bypasses the subagent git gate.
  - docs :123 and :158 claim that `GIT_CONFIG_*` is refused.
  - The prompt still fires.
- Related, script-file class: `--exec-path`/GIT_EXEC_PATH and `--git-dir`/GIT_DIR/`-C` pointed at agent-written config.
- Fix: refuse `GIT_CONFIG_*=` by prefix, and GIT_EXEC_PATH. Name the repo-config route in the residuals.

N6. major (finding 12 PARTIAL) | .claude/hooks/test-hooks.sh:387-441 | factory-engineer
- The R5 cases do exercise the fixes they target (lines 391-441, each checked against the code).
- Behaviour changes with no case:
  - the finding 9 reviewer exemption: no reviewer allow case for a write-word pattern on a .claude/ path, and no paired case showing a reviewer write is still refused;
  - GIT_CONFIG_KEY_*/VALUE_* and GIT_EDITOR;
  - a quoted `!` alias, and a safe key with a `!` value;
  - the drop variant;
  - a double-quoted assignment value;
  - a non-glued floor-family brace newly refused (the only one, at :437, was already blocked).
- There is also no case for N1-N5.

N7. minor (over-block) | guard-dangerous.sh:625-628 | factory-engineer
- After the git word, every `-c` is treated as a config injection, including a subcommand's own -c: the count option of git grep, and the combined-diff option of log and show.
- These are refused for every actor, including the reviewer. Fails closed.
- Fix: stop scanning at the subcommand.

N8. minor (over-block) | guard-dangerous.sh:821 | factory-engineer
- seg_floor_family runs over the whole flattening, not per segment. A benign brace in one segment is refused when any other segment holds a floor-family word.

N9. minor (clarity) | docs/agents.md:158; guard-dangerous.sh:598-608 | factory-engineer
- git runs core.pager's value through the shell, so it is a command-string carrier, not merely "not fully inspected".
- Low impact, because git skips the pager when stdout is not a terminal (UNVERIFIED for this harness).

N10. minor (doc precision) | datasets/scripts/fetch-openalex.sh header (--full block), common.sh:31-35, README.md:34 | dataset-engineer
- "Capped" and "never exceed the printed size" rest on S3 honouring the requested Range, and on the Content-Range and byte count being checked after receipt. The AWS CLI has no client-side byte cap like curl --max-filesize.
- "Stops before any transfer" means before that object's transfer: earlier objects are kept.
- Against the fixed public bucket over HTTPS there is no realistic trigger.

CLOSURE TABLE: review-report-04 findings
| # | Status | Evidence |
|---|---|---|
| 1 | CLOSED | :709 sc_block at depth > 4; case :391 |
| 2 | PARTIAL | Option arguments closed: wrapper_opts_ok :329-339 and :732-733; timeout -s/-k at :268-271 and :654-660; cases :394-400. Open: N2(c) flock-after-file -c, N2(d) duration form |
| 3 | CLOSED | :724-728, c0 containing an expansion; cases :402-403 |
| 4 | PARTIAL | Every action in a segment, and action-word continuations, closed (:307-321; cases :406-409). Predicate-led continuation open: N2(e) |
| 5 | PARTIAL | Quoted spaces closed (:236-237, :261-262; cases :411-413). Escapes and quoted separators open: N3 |
| 6 | PARTIAL | -c, --config-env and listed variables closed (:603-633; cases :370, :416-425). GIT_CONFIG_PARAMETERS open and a regression against R4: N5 |
| 7 | PARTIAL | The c0 part and bare-name glue closed. Path-named floor command open: N1(a) |
| 8 | PARTIAL | ANSI-C closed (:845; cases :440-441). Dequoted variants, `..` and suffix closed (:825, :829-834). Prefix comma brace and family detection open: N1(b) |
| 9 | CLOSED | :513. Verified live this session. No test: N6 |
| 10 | CLOSED | docs :160 now states that the aws verb in a variable is blocked; matches :468-473 |
| 11 | PARTIAL | Best-effort note added. Remaining false claims: N1 (prefix brace, glue), N2 (wrapper fail-closed, every find action), N4 (boundary), N5 (GIT_CONFIG_*) |
| 12 | PARTIAL | See N6 |

R5 REGRESSION CHECKS
- Section 6 exemption for the reviewer: no regression.
  - Section 8 default-deny still refuses every reviewer write.
  - Allowlisted command words only. Assignment and wrapper words are refused, except time/timeout.
  - git global options are limited to -C, -P and --no-pager, which blocks -c and environment injection.
  - Write options of sort, uniq, tree, find, rg, file, date and printf are refused. sed is print-only. bash -n accepts no options. json.tool accepts at most one operand. terraform -write is refused.
  - Flags N, F, X, G, B and R are refused (:990-996).
  - Sections 1-5 still apply to the reviewer.
- git_config_check: stronger than R4 for the -c and --config-env forms, but weaker for one form (N5) and over-blocks (N7).
- Quote-aware assignment strip: additive; incomplete (N3).
- c0 expansion check: additive, sound.
- glue_floor_check: additive; family detection not normalised (N1).
- Brace drop variant: additive. It only runs floor_checks, so it cannot allow anything.
- Against HEAD, every change still only adds blocks. The regressions are against R3 (N1a) and R4 (N5), not against HEAD.

R2-4 (datasets): CLOSED
- Bounded to the manifest objects. openalex-full-plan:
  - accepts only exact manifest entries under `s3://openalex/data/jsonl/<entity>/`;
  - checks every path segment with _OA_REL_RE (alphanumeric-led, so no `..` and no empty segment);
  - refuses duplicate keys, non-integer sizes and sum mismatches;
  - EXP is the sum of the planned objects.
  - Cases 3h cover each refusal before any aws call.
- Fails closed on mismatch:
  - head size different from the manifest: refused before that object's get;
  - get: Content-Range must equal `bytes have-last/size`, and ContentLength and received bytes must equal the requested length; otherwise the chunk, part and etag files are deleted;
  - final size check before `mv`;
  - aws-object-meta is strict (integer length, plain ETag, well-formed range).
- Resume: only when the stored ETag equals the current head ETag, with `--if-match` on the get. An oversized part is discarded. A complete file is reused (3c). A wrong-size local file is refused unless --refresh is given (3g).
- `--no-sign-request`, `--region us-east-1`, `--output json`, an empty AWS_PAGER and `</dev/null` are on every call through oa_aws. The stub fails any call without --no-sign-request.
- Read-only: only s3api head-object and get-object, an anonymous GET of public data. Writes are to the local cache only. No sync, cp, ls or list calls (checked in 3b).
- The tests would fail on the pre-fix script: 3b detects any prefix sync through the stub's sync/cp emulation and byte accounting, and 3d/3e detect a missing size check. This is consistent with the reported 11 failures.
- The docs and manifest claims are accurate apart from N10. openalex.retrieval.access correctly states the manifest-only transfer and the Region.

SCOPE 3: CONFIRMED
- The only files newer than review-report-03:
  - docs/agents.md, code-reviewer.md, guard-dangerous.sh, test-hooks.sh;
  - datasets: README.md, dataset-manifest.yaml, common.sh, fetch-openalex.sh, validate-datasets.sh, sc_datasets.py, tests/test-fetch-scripts.sh;
  - phase-11 evidence: repair-20 to 23, agent-report-17 to 19, review-report-04;
  - the two test markers.
- No other production file changed.

OVERALL PHASE 11 VERDICT: REQUEST_CHANGES for the constitutional hook diff; production and datasets approved.
- Production diff: approved in review-report-03 and unchanged since. R2-3 was accepted and recorded by the human.
- Datasets R2-4: closed; only minor N10.
- Constitutional hook diff:
  - Strictly stronger than HEAD, and the reviewer's fence (F3) holds.
  - N1 is critical: sections 1-6 keyword bypass, outside the documented residuals, via unnormalised floor-family detection.
  - N2, N3 and N5 are cheap soundness gaps in enumerated wrappers. N5 is a regression against R4.
  - N4 and N11-type documentation inaccuracies remain, and N6 lists missing tests.
- As repair-22 directs, this goes to the human gate whatever the verdict. Two options:
  1. Ratify as best-effort hardening, with docs/agents.md corrected to the actual coverage.
  2. Route one more small fix set: command-word basename and dequote; refuse prefix-glued comma braces; refuse GIT_CONFIG_* by prefix; fail closed on bundled -c, flock-after-file -c, an unparsed timeout duration, an unresolved find continuation and an empty xargs inner command; refuse options after `bash -n` for every actor; add the cases.

RESIDUALS THE HUMAN ACCEPTS BY RATIFYING AS-IS
1. Section 7 (AWS inspection-only, recursive rm, the subagent git gate) is a first-word heuristic. It can be bypassed through command-string interpreters, and also through the specific enumerated-wrapper gaps N2, N3 and N5.
2. Literal-keyword rules can be completed by expansion when the floor command is path-named or quoted (N1). Until N1 is fixed, the permission prompt is the only stop.
3. A whole denylist-family argument held in a standalone variable value (documented).
4. Agent-authored code (tests, build definitions, scripts, Makefiles) run by allow-listed sbt, check.sh or `bash -n` with an interactive flag runs with no prompt and is not visible to the guard (N4).
5. core.pager's value is a shell string (N9). Repo-local git config is reachable via -C, --git-dir or --exec-path.
6. Over-blocks: N7, N8, and the documented glue and brace over-blocks.

UNVERIFIED:
- Claude Code permission matching: prefix rules, compound commands, and stripping of leading assignments.
- Whether subagent Bash calls raise the prompt in this deployment.
- That GNU timeout accepts every float form beyond the leading-decimal-point form.
- That git skips the pager when stdout is not a terminal, in this harness.
- Live anonymous ranged get-object with --if-match against s3://openalex (carried from agent-report-19).

ASSUMPTIONS:
- GNU bash with non-interactive defaults, GNU coreutils and util-linux flock.
- The archived reruns are accurate.
- Line numbers refer to the current working tree.

RISKS:
- Until N1 is fixed, the terraform keyword floor depends on the permission prompt whenever the binary is named by path or quoted.
- Section 7 is best-effort as documented, with the specific gaps above.

MANUAL ACTION REQUIRED:
- Human architect: choose between ratifying with corrected residual documentation and routing the small fix set.
- Confirm outside the repository how the permission prompt behaves (UNVERIFIED items).

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator archives this report as review-report-05.md and presents it at the human gate. Any routed fixes go to factory-engineer (N1-N9) and dataset-engineer (N10).
```

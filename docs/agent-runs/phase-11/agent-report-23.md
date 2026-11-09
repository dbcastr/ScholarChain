# Phase 12, agent report 01: factory-engineer (constitutional change: aws-mcp replaces aws-api)

Context (orchestrator): Phase 12 infra-engineer run 1 was stopped by the human before it wrote any file (`infra/` and `scripts/` held only `.gitkeep`). The human then chose to configure the new AWS MCP Server first, with these decisions: define it in the project `.mcp.json`; replace `aws-api`; keep the same actors (infra-engineer, deploy-engineer, incident-responder, orchestrator); guard `aws___run_script` with a fail-closed read-verb allowlist. The orchestrator routed the change to factory-engineer. Orchestrator verification after hand-back: `git status --porcelain` shows exactly the 10 modified control-plane files plus the untracked `docs/agent-runs/phase-12/`; `git diff --stat`: 10 files changed, 624 insertions(+), 77 deletions(-); the patch sha256 matches `55dd54b842a92dca1b1ececc1ecea77e31ce3853e8c649c0da06952af3b7d86f`.

Final report, verbatim:

```text
STATUS: COMPLETE
OWNER: factory-engineer
WORK ORDER: Constitutional change that replaces the `aws-api` MCP server with `aws-mcp` (the AWS-managed AWS MCP Server, reached through `mcp-proxy-for-aws`). Pinned version, fail-closed guard for `aws___run_script`, `aws___get_presigned_url` denied for every actor, ask prompt on every call, regression tests, and honest residuals. It interrupts Phase 12. Nothing is ratified or committed.

Everything is prepared and every required check passed. Nothing takes effect until you ratify and restart the session. One thing to know first: until you export `SCHOLARCHAIN_AWS_READONLY_PROFILE`, the new `aws-mcp` server refuses to start (by design), so Phase 12 has no MCP AWS inspection until you do.

FILES CREATED: none
FILES MODIFIED (diff summary per file):
- `/home/daniel/Projects/ScholarChain/.mcp.json`
  - The `aws-api` entry is replaced by `aws-mcp`.
  - It launches through `bash -c`, which refuses to start (exit 78) when `SCHOLARCHAIN_AWS_READONLY_PROFILE` is unset or empty. There is no fallback to the `default` profile.
  - Before starting it unsets `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN`, `AWS_MCP_PROXY_PROFILES` (which would override `--profile`) and `AWS_DEFAULT_PROFILE`.
  - It then runs `uvx mcp-proxy-for-aws@1.8.0 https://aws-mcp.us-east-1.api.aws/mcp --profile "$SCHOLARCHAIN_AWS_READONLY_PROFILE" --region "$SCHOLARCHAIN_AWS_REGION" --disable-telemetry`, with `AWS_PROFILE` and `AWS_REGION` exported too.
  - The env block sets `SCHOLARCHAIN_AWS_REGION` to `${SCHOLARCHAIN_AWS_REGION:-us-east-1}`. Only variable names appear in the file.
  - `--metadata INSTALL_SOURCE=aws-cli` is dropped: harmless, but inaccurate for a project install.
- `/home/daniel/Projects/ScholarChain/.claude/settings.json`
  - ask: `mcp__aws-api` becomes `mcp__aws-mcp`, so every aws-mcp call raises a prompt.
  - deny: adds `mcp__aws-mcp__aws___get_presigned_url` and `mcp__aws-api` (retired server).
  - The guard matcher adds `mcp__aws-mcp__.*` and keeps `mcp__aws-api__.*` so the retired server is refused.
  - No existing deny rule was removed.
- `/home/daniel/Projects/ScholarChain/.claude/hooks/guard-dangerous.sh`
  - `AWS_DESTRUCTIVE`, `check_aws_segment`, and the credential-command and database-statement patterns (now `CRED_CMD_RE`, `DB_STMT_RE`) move above `floor_checks` so the CLI and MCP share one policy. Moved verbatim apart from the two rule changes below.
  - `check_aws_segment` is tightened, so the AWS CLI is now stricter too:
    - Any `get-`/`batch-get-` operation whose words include credential(s), token(s), password or secret-value is refused. This newly catches `get-credentials`, `get-cluster-credentials-with-iam`, `get-password-data` and `batch-get-secret-value`.
    - Any `get-` operation whose words include url, presigned or signed is refused (for example `get-download-url-for-layer`, `get-*-embed-url`).
    - `--with-decryption` is refused on every `get-parameter*` operation, not only `get-parameter(s)`.
  - New section 4b handles aws-mcp:
    - Actor allowlist: orchestrator, infra-engineer, deploy-engineer, incident-responder.
    - `get_presigned_url` is refused, and so is any `aws_profile` input.
    - Tool allowlist: `run_script`, `get_tasks`, and the five reference tools. An unknown tool is refused.
    - `run_script` input may hold only `code`. The code first goes through the shell text rules (secret paths, credential commands, `AWS_DESTRUCTIVE`, database statements).
    - Then a Python checker parses it with `ast`, in `timeout 10 python3 -I -S`, and never runs it.
    - Each `call_boto3` is rewritten to a synthetic `aws <service> <operation-name>` line (boto3 `s3` becomes `s3api`) and judged by `AWS_DESTRUCTIVE` and `check_aws_segment`.
    - The checker refuses:
      - non-literal service or operation names, positional, `**` or unknown keyword arguments, and any aliasing of `call_boto3`;
      - deny-listed names (`exec`, `eval`, `compile`, `__import__`, `getattr`, `globals`, `importlib`, `boto3`, `botocore`, `aws_mcp`, `os`, `sys`, `subprocess`, ...);
      - free names the script does not bind, and imports outside `json`, `datetime`, `re`, `math`, `collections`, `itertools`, `statistics`, `decimal`, `string`, `textwrap`, `pprint`, `time`;
      - `_` attributes, dunders in names or strings, and presign / `signed_url` text;
      - class, `global` and `nonlocal` statements;
      - code over 20000 characters or 20000 syntax nodes, syntax errors, and timeouts.
    - Every `mcp__aws-api__*` call is refused with a "retired" message.
- `/home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh`: 102 new synthetic cases (`gm`/`gmj` helpers plus 12 CLI parity cases). It covers every case the work order listed, plus more. Nothing is executed.
- `/home/daniel/Projects/ScholarChain/.claude/hooks/validate-agent-files.sh`
  - Fixes a bug: the greedy MCP server-name regex mis-parsed `mcp__aws-mcp__aws___run_script` as server `aws-mcp__aws_`. It now cuts at the first `__`.
  - New checks:
    - aws-mcp tools appear only in infra-engineer, deploy-engineer and incident-responder;
    - no agent lists `get_presigned_url`, and no agent lists an aws-mcp tool outside the guard's allowlist;
    - `.mcp.json` has no `@latest`, no `aws-api` server, and pins the proxy to an exact version;
    - `settings.json` has the deny, ask and no-allow rules and the matcher.
  - The aws-api probe is replaced by four aws-mcp block/allow probes and a retired-server probe.
- `/home/daniel/Projects/ScholarChain/.claude/agents/infra-engineer.md`: the aws-api tools are replaced by `aws___run_script`, `aws___get_tasks`, `aws___search_documentation`, `aws___read_documentation`, `aws___retrieve_skill`, `aws___list_regions` and `aws___get_regional_availability` (all `mcp__aws-mcp__`). Law 2 is rewritten for aws-mcp.
- `/home/daniel/Projects/ScholarChain/.claude/agents/deploy-engineer.md` and `/home/daniel/Projects/ScholarChain/.claude/agents/incident-responder.md`: the aws-api tools are replaced by `mcp__aws-mcp__aws___run_script` and `mcp__aws-mcp__aws___get_tasks` only.
- `/home/daniel/Projects/ScholarChain/docs/agents.md`
  - §7: the AWS row now covers the shared policy and the tightened CLI rules. A new aws-mcp floor row is added.
  - New residuals 8 to 12, and a new subsection "aws-mcp `aws___run_script` coverage" with a class table and known over-blocks.
  - §8: the `aws-api` row is replaced by `aws-mcp`, with a human environment setup paragraph and new tool fences, including the `get_presigned_url` denial and the `get_tasks` justification.
  - A paragraph marked "Retired server (historical)".
- `/home/daniel/Projects/ScholarChain/CLAUDE.md`: one sentence in the security invariants now names the `aws-mcp` server as read-only inspection.

COMMANDS RUN:
- Read-only lookups:
  - `curl https://pypi.org/pypi/mcp-proxy-for-aws/json` and `.../mcp-proxy-for-aws-cli/json`, saved under the scratchpad;
  - `uvx mcp-proxy-for-aws@1.8.0 --help`, run in an empty scratchpad directory. It printed help only; no credentials or AWS calls were used.
- Validation: `jq empty` and `python3 -I -m json.tool` on both JSON files; `bash -n` and `test -x` on every hook; `shellcheck -x` on the changed hooks, compared against the HEAD copies.
- Suites: `.claude/hooks/test-hooks.sh` (baseline and final), `.claude/hooks/validate-agent-files.sh` (on the real tree and on a mutated copy as a negative test), `sbt check`.
- Several guard refusals during the work were correct floor behaviour, and I did not try variants to get around them: grep patterns containing `aws`, a recursive `rm` of a variable path, and a redirect in the same command as the marker paths.

TEST RESULTS:
- `.claude/hooks/test-hooks.sh`: baseline "527 passed, 0 failed"; final "test-hooks: 629 passed, 0 failed".
- I printed the refusal reason for every aws-mcp block case. Each block fires for its intended reason, not a generic checker failure.
- `sbt check`: rc=0. Observed lines:
  - "[info] Passed: Total 380, Failed 0, Errors 0, Passed 380" (twice), plus totals of 140, 399 (2 ignored), 274 (3 ignored), 196, 101, 15, 137, 285 and 5, all with "Failed 0, Errors 0";
  - "[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run";
  - "[success] Total time: 786 s (0:13:06.0), completed Nov 8, 2026, 5:54:22 PM".
- I made no control-plane edits after `sbt check` started.

VALIDATION RESULTS:
- `jq empty` and `python3 -m json.tool`: OK for `.mcp.json` and `.claude/settings.json`.
- `bash -n` OK and executable bit OK for all 7 hooks.
- shellcheck 0.11.0: the changed hooks add no new findings. Exactly the same pre-existing findings remain: guard 3×SC2016, SC2089, SC2090; validator 2×SC2016; tests 48×SC2016, SC2010. Shellcheck exits 1 because of these pre-existing findings.
- `validate-agent-files.sh`: "RESULT: PASS" (44 PASS lines, 0 FAIL).
- Negative test on a scratch copy: the new checks flagged `@latest`, an unpinned proxy, `get_presigned_url` in deploy-engineer, and an aws-mcp tool in spark-engineer. In that copy, outside the git repository, guard-ownership probes also fail; this is unrelated to the change, and they pass in the real tree.

AUDIT RESULTS:
- One-writer: "PASS one-writer/collision: 45 artifact probes map to the expected single owner". `guard-ownership.sh` is unchanged and no ownership paths changed.
- Collision: no new paths or routing descriptions. The tool sets of the three agents changed only within their existing roles.
- Orphan: 18 agent files, all in the `docs/agents.md` table and catalog. No lifecycle stage lost an owner.
- Tool-fence: every agent has an explicit tools field and no wildcards. code-reviewer has no write tools. aws-mcp tools appear only in infra-engineer, deploy-engineer and incident-responder. No agent has `get_presigned_url`. The validator enforces all of this.
- Floor:
  - The PreToolUse guard is still registered, and all prior regression cases pass.
  - Every line removed from the guard was moved verbatim, or replaced by a strict superset.
  - The Stop and SubagentStop hooks are unchanged. `format-scala.sh` is unchanged.
  - Secret-read, terraform, destructive-AWS and force-push deny rules are all intact (21 floor deny rules checked), and bypass mode is disabled.
  - The floor is only strengthened (tighter CLI credential and URL rules, plus the aws-mcp guard).
  - One trade-off: the server-side `READ_OPERATIONS_ONLY=true` that aws-api had has no aws-mcp equivalent. The guard and read-only IAM cover it.

AUTHORITY JUSTIFICATION:
- All ten files are factory-engineer artifacts (`docs/agents.md` §2; spec line 330: `.claude/**`, `.mcp.json`). Spec "Required MCP policy" (lines 394-401) requires least-privilege, read-only AWS API inspection and no unrestricted cloud-write tools.
- The human's binding decisions 1 to 6 (as relayed in the work order) direct the replacement. Access is not widened:
  - the same three agents and the orchestrator that held aws-api tools;
  - `run_script` + `get_tasks` replace `call_aws` + `suggest_aws_commands`;
  - the reference tools go only to infra-engineer, which already held documentation MCP tools under §8.
- I deliberately did not give reference tools to deploy-engineer or incident-responder: least privilege, and §8 grants documentation tools only to infra-engineer. You can widen this if you want.
- The CLI tightening is a floor strengthening (law 6) made for parity, as the work order requires.

PINNED VERSION AND HOW OBSERVED:
- `mcp-proxy-for-aws==1.8.0`. Observed from the PyPI JSON API (`info.version` 1.8.0; wheel and sdist uploaded 2026-11-03T17:46Z) and confirmed by `uvx mcp-proxy-for-aws@1.8.0 --help` ("MCP Proxy for AWS v1.8.0").
- Profile and Region mechanism, verified from that help and the PyPI README:
  - `--profile PROFILE [...]` falls back to `AWS_PROFILE`, and `AWS_MCP_PROXY_PROFILES` takes precedence over both, which is why the launcher unsets it;
  - `--region` is "AWS region to sign", with fallback to `AWS_REGION`;
  - `--disable-telemetry` and `--read-only` exist.

RESIDUALS ADDED (`docs/agents.md` §7, rows 8 to 12):
- 8: the guard checks text, not Python semantics. The free-name rule is flow-insensitive, so a binding in dead code (`if False: x = 1`) can launder an unknown sandbox global. Covered by read-only IAM and the prompt.
- 9: script content and results go through the AWS-hosted endpoint and sandbox.
- 10: returned data can carry credential-equivalent content (for example Lambda `GetFunction` `Code.Location`). Returned data is untrusted.
- 11: the remote tool list, schemas and annotations can change without a repo change; `get_tasks` input fields are UNVERIFIED. Covered by the tool and field allowlists.
- 12: an AWS MCP server registered in another scope under another name is not matched by the guard. Covered by the permission prompt.
- Known over-blocks are listed too:
  - iam `get-credential-report` and lambda `get-function-url-config`, CLI included;
  - any `WithDecryption` in an SSM `GetParameter*` script;
  - strings containing `__`;
  - `asyncio`, `functools` and `operator` imports;
  - run_script fields other than `code`;
  - `get_tasks` input containing the words cancel, stop, kill, delete, terminate or abort.

ASSUMPTIONS:
- Claude Code expands only `${VAR}` and `${VAR:-default}` in `.mcp.json` and leaves bare `$VAR` inside the `bash -c` string for bash (per its documentation, not observed here).
- `get_tasks` only polls tasks: its description says so, and its schema was not observed.
- The orchestrator's description of the tool names and the `code` input is accurate.

RISKS:
- `SCHOLARCHAIN_AWS_REGION` is also the SigV4 signing Region. The endpoint is us-east-1, so a different value may fail authentication (UNVERIFIED).
- I did not use `--read-only`. It might hide `run_script`, depending on remote `readOnlyHint` annotations I could not observe. The guard's tool allowlist covers newly added tools instead.
- `mcp-proxy-for-aws` is the loose-dependency library distribution. Its README recommends `mcp-proxy-for-aws-cli` (also 1.8.0), which freezes the whole dependency tree. I kept `mcp-proxy-for-aws` because your decision named it; switching would be a further ratified change if you want it.
- The tightened CLI rules may refuse a few metadata reads that agents used before.
- Scripts that rely on `aws_mcp` helpers or extra imports will be refused and need rewriting with literal `call_boto3` calls.

MANUAL ACTION REQUIRED:
1. Remove the user-scope copy: `claude mcp remove aws-mcp -s user`.
2. Export `SCHOLARCHAIN_AWS_READONLY_PROFILE` (and optionally `SCHOLARCHAIN_AWS_REGION=us-east-1`) where Claude Code inherits it, for example `~/.profile`, not below the non-interactive `return` in `~/.bashrc`.
   - No `scholarchain-readonly` profile exists on this machine. Either create one mapped to ScholarChain-READONLY, or export `default` as a deliberate, explicit choice.
   - Until this is set, `aws-mcp` refuses to start (by design).
3. In your personal `.claude/settings.local.json`, `enabledMcpjsonServers` still lists `aws-api`. Replace it with `aws-mcp` (it is your file, not part of the constitution), or approve `aws-mcp` at startup.
4. Restart the Claude Code session and approve the new `aws-mcp` project server when prompted. Then check `/mcp` to confirm the exposed tool names match the allowlist.
5. Review the full patch: `/tmp/claude-1000/-home-daniel-Projects-ScholarChain/f728435d-0519-4900-867a-460f8d7e7d5e/scratchpad/aws-mcp-constitution.patch` (929 lines, sha256 `55dd54b842a92dca1b1ececc1ecea77e31ce3853e8c649c0da06952af3b7d86f`), or run `git diff`.
6. Then ratify and commit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none. No change was needed outside the control plane. `docs/agent-runs/phase-11/*` still mentions aws-api; that is human-owned historical evidence and I left it alone.

COMPLETE DIFF: the full patch is at the path in manual action 5 (also `git diff -- CLAUDE.md docs/agents.md .claude .mcp.json`). `git status --porcelain` shows the 10 modified files above, plus the pre-existing untracked `docs/agent-runs/phase-12/`. No untracked control-plane files were created.

NEXT GATE: human constitutional ratification, then session restart. Phase 12 resumes after that.
```

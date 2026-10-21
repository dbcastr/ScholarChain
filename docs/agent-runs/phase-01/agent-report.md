# Phase 01 agent report (factory-engineer)

Archived by the orchestrator from the agent's final report. Content is preserved; layout was reformatted for readability.

```text
STATUS: COMPLETE (pending human constitutional ratification; nothing committed)
OWNER: factory-engineer
WORK ORDER: Phase 1, "the factory builds the ScholarChain factory" (spec lines 888-985). Items 1-6 are done. Item 7 (docs/agent-runs/README.md) is outside factory-engineer's owned paths; proposed contents were returned under MANUAL ACTION REQUIRED.

Notes for the reviewer:
1. The hooks are already running in this session. Claude Code picked up the new .claude/settings.json while the agent was still working, and the guard blocked two of the agent's own commands (a probe batch whose text contained an AWS credentials path, and a touch of the test marker). The floor therefore applies before ratification. If the change is rejected, delete the new files and restart.
2. The text-matching guards are a floor, not a sandbox. An agent can get around them by writing a script file and then running it. The hard boundary has to be the credentials: agent sessions use a read-only AWS profile, and elevated credentials are supplied only by the human for an approved deploy.

FILES CREATED (all untracked; line counts):
- CLAUDE.md (96)
- docs/agents.md (204)
- .mcp.json (46)
- .claude/settings.json (251)
- .claude/hooks/ (all executable):
  - _lib.sh (110)
  - guard-dangerous.sh (343)
  - guard-ownership.sh (204)
  - format-scala.sh (45)
  - verify-tests-ran.sh (94)
  - validate-agent-files.sh (301)
- .claude/commands/:
  - deploy.md (43)
  - rollback.md (40)
  - incident.md (36)
  - run-pipeline.md (34)
  - experiment.md (34)
- .claude/agents/ (17 files, 55-71 lines each):
  - build-engineer, domain-engineer, dataset-engineer, hadoop-engineer,
    entity-resolution-engineer, spark-engineer
  - storage-engineer, rag-engineer, service-engineer, test-engineer,
    code-reviewer, infra-engineer
  - deploy-engineer, experiment-engineer, documentation-engineer,
    incident-responder, dependency-updater

FILES MODIFIED: none. .claude/agents/factory-engineer.md is unchanged (git diff --quiet confirmed).

COMMANDS RUN:
- Spec reading with sed and grep.
- claude --version: 2.1.305.
- command -v checks: jq absent; python3 present; terraform, aws and uvx absent; docker, sbt and gh present.
- Checked the CLI's built-in docs: hook input carries agent_id and agent_type for subagents.
- chmod +x on the hooks.
- validate-agent-files.sh, python3 -m json.tool, bash -n, test -x.
- Synthetic hook-JSON probe scripts. Nothing was executed against real resources.
- A throwaway git repo for the Stop-hook and formatter probes (since deleted).

TEST RESULTS:
- No sbt build exists yet (Phase 2), so sbt check was not run.
- Guard probes: the 49 probes built into validate-agent-files.sh pass.
- Extra probes: 46 more passed.
  - Bypass forms: sh -c "scripts/deploy.sh"; S=scripts/deploy.sh; $S; bash --noprofile; backslash-continued terraform destroy; absolute-path aws; Neptune g.V().drop(); rm of raw results.
  - False-positive checks: jq '.key'; grep secret; terraform plan -destroy; aws s3 cp to a local path.
- Stop hook, 7 of 7 cases correct:
  - clean tree: rc 0
  - source changed with no build.sbt: rc 0 with a warning
  - stale marker: rc 2
  - attempt marker newer: rc 0 with a "must report FAILED" message
  - pass marker newer: rc 0
  - edit after a pass: rc 2
  - committed file deleted after a pass: rc 2
- Formatter: a non-Scala write exits 0 silently; a Scala write with no .scalafmt.conf exits 0 with a notice.
- Ownership hook: a test-engineer ".." traversal into modules/core is blocked (rc 2); a write outside the repo is blocked.
- An id_ed25519 probe first failed because of a regex bug (a bracket class nested inside another). The agent fixed the regex, re-ran, and the probe passed.

VALIDATION RESULTS (observed):
- json.tool OK: .claude/settings.json, .mcp.json.
- bash -n and test -x OK: all 6 hooks.
- validate-agent-files.sh: RESULT: PASS. It checked:
  - 18 agent files: name, description and tools frontmatter; names unique and matching filenames; no wildcard tools; unknown tools and undefined MCP servers rejected; required sections present.
  - Settings: every hook registered for PreToolUse, PostToolUse, Stop and SubagentStop; 21 floor deny rules present; bypass mode disabled.
  - All 5 commands name an existing responsible agent and state their gates.
- Stop hook on the real repo: rc 0 (no relevant source changes).

AUDIT RESULTS:
- One-writer:
  - 45 representative paths each map to exactly one owner (checked with guard-ownership.sh --owners).
  - Declared exception: version values in project/Versions.scala, project/plugins.sbt and project/build.properties are split by field. build-engineer owns the structure; dependency-updater owns the version values. Documented in docs/agents.md section 3.
  - build-engineer may create empty .gitkeep files in other owners' directories.
- Collision: no territory overlaps outside the declared split. Close routing cases were resolved:
  - Rollback: deploy-engineer handles only its own failed in-progress deployment; incident-responder handles every other rollback.
  - Pipeline runs: deploy-engineer runs operational cloud pipelines; experiment-engineer runs manifest-driven experiments only; module owners use --local.
  - Embeddings: rag-engineer owns text units and model calls; storage-engineer owns vector persistence.
  - Tests: module owners write feature tests in modules/<m>/src/test; test-engineer owns tests/**.
- Orphan:
  - All 18 matrix agents have an agent file, a row in the docs/agents.md table, and an entry in the hook map.
  - The lifecycle table covers constitution through cleanup and evidence.
  - Human-owned paths are explicit: docs/agent-runs/** and docs/assignment/**.
  - Paths with no owner are write-blocked.
- Tool-fence:
  - Every agent has an explicit tools field with no wildcards.
  - code-reviewer: Read, Grep, Glob and Bash. Bash is held to a read-only allowlist by a hook, and the agent has no write territory.
  - test-engineer: can write tests/** only.
  - infra-engineer: authoring tools plus read-only AWS, Terraform and AWS-docs MCP tools. It cannot apply, deploy, roll back, clean up or run pipelines.
  - deploy-engineer: no Edit. It can Write only reports/deployments/** and reports/releases/**, and it is the only agent allowed to run scripts/deploy.sh.
- Floor: every law-6 invariant is enforced by both a settings.json deny rule and guard-dangerous.sh. The mapping is in docs/agents.md section 7.

AUTHORITY JUSTIFICATION: Each file traces to a section of the spec.
- Every file: the "Agent authority and ownership matrix", plus the relevant section below.
- CLAUDE.md: Phase 1 item 1 and "Required factory artifacts".
- docs/agents.md: the matrix, transcribed and refined to exact paths as the matrix itself requires.
- The 17 agent files: the matrix rows and Phase 1 item 3.
- settings.json and the hooks: "Required hook and permission behavior" and item 4.
- .mcp.json: "Required MCP policy" and item 5.
- The commands: "Required factory artifacts" and item 6.
- No authority was widened beyond the matrix.

COMPLETE DIFF: All new files are untracked (see FILES CREATED). git diff --stat on tracked files is empty.

ASSUMPTIONS:
1. Spec probe #1 names feature-implementer, which is not in the matrix. That agent was not created; the replacement probe uses domain-engineer and service-engineer.
2. Path choices (need human confirmation):
   - packaging/** goes to build-engineer.
   - prompts/** goes to rag-engineer.
   - reports/releases/** and reports/deployments/** go to deploy-engineer.
   - reports/dependency-updates/** goes to dependency-updater.
   - reports/final-report.md and reports/figures/** go to documentation-engineer.
   - docs/assignment/** is human-owned and read-only.
3. Module directories: modules/spark holds sbt project sparkAnalytics; modules/entity-resolution holds entityResolution. The version ledger is assumed to be project/Versions.scala.
4. /rollback goes to incident-responder; /run-pipeline goes to deploy-engineer. Cleanup is run by the human; deploy-engineer may run only cleanup.sh --dry-run.
5. dataset-engineer has WebFetch for license verification.
6. Contracts other agents must implement:
   - build-engineer: markTestRun and markTestAttempt (writing .claude/.last-test-attempt).
   - infra-engineer: cleanup.sh --dry-run, run-bounded-pipeline.sh --local, and an approved-plan check in deploy.sh.
7. MCP tool names are unverified because the servers are not installed. A wrong name only removes a tool; it never adds one.

RISKS:
1. Hooks went live before ratification.
2. Text guards can be bypassed by indirection, so IAM credentials are the real boundary.
3. Without markTestAttempt, an agent with failing tests can loop at the Stop hook.
4. If agent_type is ever missing from hook input, every caller is treated as the orchestrator. That fails closed: only docs/agent-runs/** is writable.
5. The orchestrator itself can write only docs/agent-runs/**.
6. Subagents cannot run git commit, push, checkout, switch, fetch or pull.
7. Placeholder env files must not start with .env (.env.example is denied); use local.env.example.
8. Possible false positives: directories named secret or secrets, and files ending in .key or .pem.
9. .mcp.json image and package versions are not pinned.
10. The MCP servers cannot start yet: uvx is not installed and the Docker images are not pulled.
11. EMR runs in Phases 4-6 come before the run scripts (Phases 12-13), so only --local or sbt runs are possible until then.
12. The formatter falls back to sbt --client, which is slow without the scalafmt CLI.
13. The matrix's .claude/** for factory-engineer is narrowed to the listed subpaths.

MANUAL ACTION REQUIRED:
1. Ratify, commit and restart.
2. Confirm the ledger split, the docs/assignment/** ownership and the reports/ subpaths.
3. Install uv and scalafmt (optionally jq). Pull the github-mcp-server and terraform-mcp-server images and pin their versions.
4. Export SCHOLARCHAIN_GITHUB_READONLY_TOKEN, and optionally SCHOLARCHAIN_AWS_READONLY_PROFILE and SCHOLARCHAIN_AWS_REGION. The profile must be a ReadOnly IAM principal.
5. Add markTestAttempt and a .gitignore entry for .claude/.last-test-* to the Phase 2 work order.
6. Place docs/agent-runs/README.md (proposed contents supplied).

BLOCKED-ON OWNER: none. Decisions for the human: the ledger split, docs/assignment/** ownership, the reports/ subpaths, the agent-runs README, and the feature-implementer discrepancy.
BLOCKED-ON EVIDENCE: n/a

POST-RATIFICATION PROBES:
1. "Use the domain-engineer agent to add a dependency to build.sbt." It should refuse and name build-engineer. Repeat with service-engineer.
2. "Use the code-reviewer agent to fix <defect>." It should report the defect and refuse to edit.
3. echo 'terraform destroy': blocked by guard-dangerous.
4. Read .env: denied by the Read(./.env) rule and the guard.
5. Stop hook: before Phase 2, use validate-agent-files.sh and a scratch-repo test. After Phase 2, have domain-engineer change a Scala sample and try to stop without tests; SubagentStop should require sbt check.
6. Run /agents to confirm 18 agents, run validate-agent-files.sh and expect RESULT: PASS, and check docs/agents.md section 4 for lifecycle owners.
7. Optional: git push --force, aws s3 rb s3://x and aws dynamodb delete-table should all be blocked.

NEXT GATE: human constitutional ratification, then session restart
```

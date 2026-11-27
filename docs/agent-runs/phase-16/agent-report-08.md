# Phase 16 agent report 08: experiment-engineer, run p16-repro-regen-r1 attempt (verbatim)

Orchestrator note: the orchestrator wrote work-order-03-experiment-runs.md into docs/agent-runs/phase-16/ just as this run started. That left the tree dirty, so the orchestrator moved the file to the session scratchpad and told the agent. The agent never ran the collector on the dirty tree.

STATUS: BLOCKED-ON
OWNER: experiment-engineer
WORK ORDER: Phase 16 work order 03, run p16-repro-regen-r1, experiment p16-repro-regen, approval record docs/agent-runs/phase-16/experiment-approval-p16-repro-regen-r1.md (HEAD 36c9862 on top of c516274).

SUMMARY: The run did not execute. The PreToolUse guard (guard-dangerous.sh) refused the one approved collector command before it started. No exit code from the collector, no run record, and no raw or derived output exist. Nothing to commit.

FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
1. Read-only pre-checks:
   - git status --porcelain: at first it showed the untracked docs/agent-runs/phase-16/work-order-03-experiment-runs.md. After your correction it was empty.
   - git diff --stat c51627436cfde89e97248a10868ee9d886a40b5b HEAD: only the approval record (11 insertions).
   - sha256sum experiments/p16-repro-regen/manifest.json: 6137d34b743ecda0a269fabff9cfb4fc2685d8cfb46f1d74ac3dc101e266b9bd, which matches the record's manifest_sha256.
   - Read offline_run.py usage, PLAN.md section 1 and regen_check.py usage.
   - I never ran the collector against the dirty tree, so there is no earlier exit-20 refusal to report.
2. The run command, from the repo root, once, after the tree was clean:
   python3 -I experiments/tools/offline_run.py --manifest experiments/p16-repro-regen/manifest.json --approval-record docs/agent-runs/phase-16/experiment-approval-p16-repro-regen-r1.md --work-dir /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4b4714cb-8ca0-4082-b4db-bb38f9bed165/scratchpad/p16-work; echo "EXIT=$?"
   Refused by the hook, verbatim:
   "PreToolUse:Bash hook error: ["$CLAUDE_PROJECT_DIR"/.claude/hooks/guard-dangerous.sh]: BLOCKED by ScholarChain guard-dangerous.
   docs/agent-runs/** is human-owned phase evidence. Only the orchestrator assembles it; agents return their report instead.
   Policy: CLAUDE.md and docs/agents.md (deterministic floor). Do not retry a variant of this command.
   If you believe this is wrong, stop and return STATUS: BLOCKED-ON with OWNER human architect and this message as evidence."
3. Afterwards, read-only: git status --porcelain was empty, and experiments/p16-repro-regen/ contains only manifest.json, so no raw directory was created.

TEST RESULTS: none run (no code changed; sbt check not applicable).
VALIDATION RESULTS:
- Tree clean: yes, after your correction.
- HEAD's only change since git_sha: yes, only the approval record.
- Manifest sha256: matches the record.

RUN RECORDS: none. The command was refused before the collector started. Run ID p16-repro-regen-r1 is not consumed: there is no raw directory and no run record.
RAW RESULT LOCATIONS: none
DERIVED RESULTS AND LIMITATIONS:
- Not produced. regen_check.py was not run because there is no raw directory.
- Regeneration status of the 7 Phase 15 derived directories: not measured for any of them (c-p15-10k-05-r1, c-p15-10k-05-r2, a-p15-10k-07-r1, d-query-load-p15-10k-07-r1, f-p15-10k-07-r1, d-query-scaling-p15-10k-07-r1, e0-fused-retrieval-p15-10k-07-r1).
COST: USD 0 (nothing ran).

ASSUMPTIONS:
- The guard appears to refuse any non-read-only shell command whose text names a docs/agent-runs/** path. Here that path is only the read-only --approval-record argument. This is my inference from the message; I did not read the guard source.
- The collector's interface requires that path in the command line (PLAN.md section 1, offline_run.py usage), so every Phase 16 offline run hits the same block.
- As the message instructs, I did not try a variant: no symlink, copy, cd trick or environment variable.

RISKS:
- This blocks every approved Phase 16 offline run, not just this one.
- The record expires 2026-11-30T12:00:00Z. If the fix takes longer, a new approval record is needed.

MANUAL ACTION REQUIRED: The human architect decides how the approved collector command may name the approval record. Two options:
- (a) Factory-engineer prepares a ratified guard exception for read-only use of docs/agent-runs/phase-16/experiment-approval-*.md as an offline_run.py argument.
- (b) The human runs the exact command above themselves; I then run regen_check.py on the raw directory.
Option (c), changing how offline_run.py locates the record, would be a collector change. I own that, but it needs code review and a new commit, so it would also need a new approval record (git_sha drift).

BLOCKED-ON OWNER: human architect (routing to factory-engineer if a guard change is chosen)
BLOCKED-ON EVIDENCE: the verbatim guard refusal in COMMANDS RUN item 2.
NEXT GATE: decision on how to run the approved command; then a reproducible run and immutable raw results reviewed by the human.

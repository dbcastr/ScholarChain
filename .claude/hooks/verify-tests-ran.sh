#!/usr/bin/env bash
# ScholarChain Stop / SubagentStop hook: refuse completion while tests are stale.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Contract with the build (owned by build-engineer, Phase 2):
#   .claude/.last-test-run      touched by `sbt check` (markTestRun) ONLY after all tests pass.
#   .claude/.last-test-attempt  optional; touched at the start of `sbt check` (markTestAttempt).
#
# Relevant source = uncommitted (modified or untracked) files under build.sbt, *.sbt, project/,
# modules/, tests/, prompts/, datasets/samples/, datasets/schemas/, datasets/dataset-manifest.*,
# excluding generated directories.
#
#   - Stopping agent is code-reviewer             -> allow with a notice. The reviewer has no write
#     (agent_type from the hook input)              tools and may not run sbt, so it cannot cause or
#                                                   repair stale tests (Phase 11 finding F5). Every
#                                                   other actor, including the orchestrator, is gated.
#   - No relevant uncommitted changes            -> allow.
#   - Pass marker newer than every change        -> allow.
#   - Attempt marker newer than every change     -> allow, with a warning: tests ran after the last
#     (tests ran and FAILED)                        change and failed; the report must say FAILED.
#   - No build.sbt yet                            -> allow with a warning (no test command exists).
#   - Otherwise                                   -> block (exit 2): run `sbt check`.
set -uo pipefail
HOOK_NAME=verify-tests-ran
# shellcheck source=_lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"

INPUT=$(cat)
# Only the read-only reviewer is exempt. A missing or unparsable agent_type is treated as the
# orchestrator, which stays gated (fail closed).
ACTOR=orchestrator
if [[ "$(sc_json_parser)" != none ]] && sc_json_valid "$INPUT"; then ACTOR=$(sc_actor "$INPUT"); fi
if [[ "$ACTOR" == code-reviewer ]]; then
  echo '{"systemMessage":"verify-tests-ran: code-reviewer is read-only and exempt from the test-marker gate; its report must state TEST RESULTS: not run."}'
  exit 0
fi

ROOT=$(sc_root)
PASS="$ROOT/.claude/.last-test-run"
ATTEMPT="$ROOT/.claude/.last-test-attempt"

RELEVANT='^(build\.sbt|[^/]+\.sbt|project/.*|modules/.*|tests/.*|prompts/.*|datasets/(samples|schemas)/.*|datasets/dataset-manifest\.[A-Za-z]+)$'
GENERATED='(^|/)(target|\.bsp|\.bloop|\.metals|\.idea|\.vscode|project/project)(/|$)'

changed=()
if git -C "$ROOT" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  while IFS= read -r -d '' entry; do
    path=${entry:3}
    [[ "$path" =~ $RELEVANT ]] || continue
    [[ "$path" =~ $GENERATED ]] && continue
    if [[ -e "$ROOT/$path" ]]; then
      changed+=("$ROOT/$path")
    else
      # Deleted file: use its parent directory's mtime as the change time.
      parent=$(dirname "$ROOT/$path")
      while [[ ! -d "$parent" && "$parent" != "$ROOT" ]]; do parent=$(dirname "$parent"); done
      changed+=("$parent")
    fi
  done < <(git -C "$ROOT" status --porcelain=v1 -z -uall --no-renames 2>/dev/null)
else
  while IFS= read -r -d '' f; do
    rel=${f#"$ROOT"/}
    [[ "$rel" =~ $RELEVANT ]] || continue
    [[ "$rel" =~ $GENERATED ]] && continue
    changed+=("$f")
  done < <(find "$ROOT" -type f -not -path '*/.git/*' -print0 2>/dev/null)
fi

(( ${#changed[@]} == 0 )) && exit 0

newer_than_all() {   # newer_than_all <marker>
  local m=$1 f
  [[ -f "$m" ]] || return 1
  for f in "${changed[@]}"; do
    [[ "$f" -nt "$m" ]] && return 1
  done
  return 0
}

newer_than_all "$PASS" && exit 0

if [[ ! -f "$ROOT/build.sbt" ]]; then
  echo '{"systemMessage":"verify-tests-ran: relevant source changed but no build.sbt exists, so no test command can run. The agent report must state TEST RESULTS: not run (no build). Route the build to build-engineer."}'
  exit 0
fi

if newer_than_all "$ATTEMPT"; then
  echo '{"systemMessage":"verify-tests-ran: sbt check ran after the last source change but did not pass (pass marker is stale). The report must be STATUS: FAILED or BLOCKED-ON with the failing test output; it must not claim COMPLETE."}'
  exit 0
fi

{
  echo "BLOCKED by ScholarChain verify-tests-ran: source changed after the last passing test run."
  echo "Changed relevant files newer than .claude/.last-test-run (showing up to 10):"
  n=0
  for f in "${changed[@]}"; do
    if [[ ! -f "$PASS" || "$f" -nt "$PASS" ]]; then
      echo "  - ${f#"$ROOT"/}"
      n=$((n + 1)); (( n >= 10 )) && break
    fi
  done
  echo "Action: run 'sbt check' from the repository root and report its exact output."
  echo "If the tests fail and you cannot fix them inside your owned territory, still run 'sbt check' (it records the attempt), then report STATUS: FAILED or BLOCKED-ON with the failing output and the owning agent."
  echo "Do not touch the marker files; only the sbt check tasks write them."
} >&2
exit 2

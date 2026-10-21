#!/usr/bin/env bash
# ScholarChain one-writer ownership guard.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Modes:
#   (stdin JSON, no args)       PreToolUse hook for Write|Edit|MultiEdit|NotebookEdit.
#   --owners <repo-relative>    Print every agent whose territory contains the path.
#   --list-agents               Print every agent known to the ownership map.
#   --territory <agent>         Print the territory patterns of one agent.
#
# This file is the machine-readable mirror of the ownership table in docs/agents.md.
# docs/agents.md is authoritative; validate-agent-files.sh checks the two agree.
set -uo pipefail
HOOK_NAME=guard-ownership
# shellcheck source=_lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"

AGENTS=(
  factory-engineer build-engineer domain-engineer dataset-engineer hadoop-engineer
  entity-resolution-engineer spark-engineer storage-engineer rag-engineer service-engineer
  test-engineer code-reviewer infra-engineer deploy-engineer experiment-engineer
  documentation-engineer incident-responder dependency-updater
)

# Territory patterns (bash case globs; '*' also matches '/').
territory() {
  case "$1" in
    factory-engineer)           echo 'CLAUDE.md docs/agents.md .claude/agents/* .claude/hooks/* .claude/commands/* .claude/settings.json .mcp.json' ;;
    build-engineer)             echo 'build.sbt project/* .scalafmt.conf .gitignore .sbtopts .jvmopts compose.yaml compose.yml docker-compose.yaml docker-compose.yml packaging/* **/.gitkeep(placeholder-only)' ;;
    domain-engineer)            echo 'modules/core/*' ;;
    dataset-engineer)           echo 'datasets/*' ;;
    hadoop-engineer)            echo 'modules/hadoop/*' ;;
    entity-resolution-engineer) echo 'modules/entity-resolution/*' ;;
    spark-engineer)             echo 'modules/spark/*' ;;
    storage-engineer)           echo 'modules/storage/*' ;;
    rag-engineer)               echo 'modules/rag/* prompts/*' ;;
    service-engineer)           echo 'modules/services/*' ;;
    test-engineer)              echo 'tests/*' ;;
    code-reviewer)              echo '(none: read-only reviewer)' ;;
    infra-engineer)             echo 'infra/* scripts/* .github/workflows/*' ;;
    deploy-engineer)            echo 'reports/deployments/* reports/releases/*' ;;
    experiment-engineer)        echo 'experiments/* load-tests/*' ;;
    documentation-engineer)     echo 'README.md docs/* (except docs/agents.md docs/agent-runs/* docs/incidents/* docs/assignment/*) reports/final-report.md reports/figures/*' ;;
    incident-responder)         echo 'docs/incidents/*' ;;
    dependency-updater)         echo 'project/Versions.scala project/plugins.sbt project/build.properties (version values only) reports/dependency-updates/*' ;;
    orchestrator)               echo 'docs/agent-runs/* (assembling human-owned phase evidence only)' ;;
    *)                          echo '(unknown agent: no territory)' ;;
  esac
}

# Paths no agent may write with file tools.
is_frozen() {
  case "$1" in
    .claude/.last-test-run|.claude/.last-test-attempt) return 0 ;;  # written only by sbt tasks
    docs/assignment/*) return 0 ;;                                 # course specification, human-owned
    .git/*|.git) return 0 ;;
  esac
  return 1
}

# Placeholder files that build-engineer may create while laying out the skeleton.
is_placeholder() {
  case "$1" in
    .gitkeep|*/.gitkeep)
      case "$1" in
        .claude/*|docs/agent-runs/*|docs/assignment/*|docs/agents.md) return 1 ;;
      esac
      return 0 ;;
  esac
  return 1
}

# owns <agent> <repo-relative-path>
owns() {
  local a=$1 p=$2
  case "$a" in
    factory-engineer)
      case "$p" in CLAUDE.md|docs/agents.md|.claude/agents/*|.claude/hooks/*|.claude/commands/*|.claude/settings.json|.mcp.json) return 0 ;; esac ;;
    build-engineer)
      case "$p" in build.sbt|project/*|.scalafmt.conf|.gitignore|.sbtopts|.jvmopts|compose.yaml|compose.yml|docker-compose.yaml|docker-compose.yml|packaging/*) return 0 ;; esac
      is_placeholder "$p" && return 0 ;;
    domain-engineer)
      case "$p" in modules/core/*) return 0 ;; esac ;;
    dataset-engineer)
      case "$p" in datasets/*) return 0 ;; esac ;;
    hadoop-engineer)
      case "$p" in modules/hadoop/*) return 0 ;; esac ;;
    entity-resolution-engineer)
      case "$p" in modules/entity-resolution/*) return 0 ;; esac ;;
    spark-engineer)
      case "$p" in modules/spark/*) return 0 ;; esac ;;
    storage-engineer)
      case "$p" in modules/storage/*) return 0 ;; esac ;;
    rag-engineer)
      case "$p" in modules/rag/*|prompts/*) return 0 ;; esac ;;
    service-engineer)
      case "$p" in modules/services/*) return 0 ;; esac ;;
    test-engineer)
      case "$p" in tests/*) return 0 ;; esac ;;
    code-reviewer)
      return 1 ;;
    infra-engineer)
      case "$p" in infra/*|scripts/*|.github/workflows/*) return 0 ;; esac ;;
    deploy-engineer)
      case "$p" in reports/deployments/*|reports/releases/*) return 0 ;; esac ;;
    experiment-engineer)
      case "$p" in experiments/*|load-tests/*) return 0 ;; esac ;;
    documentation-engineer)
      case "$p" in
        docs/agents.md|docs/agent-runs/*|docs/incidents/*|docs/assignment/*) return 1 ;;
        README.md|docs/*|reports/final-report.md|reports/figures/*) return 0 ;;
      esac ;;
    incident-responder)
      case "$p" in docs/incidents/*) return 0 ;; esac ;;
    dependency-updater)
      case "$p" in project/Versions.scala|project/plugins.sbt|project/build.properties|reports/dependency-updates/*) return 0 ;; esac ;;
    orchestrator)
      case "$p" in docs/agent-runs/*) return 0 ;; esac ;;
  esac
  return 1
}

owners_of() {
  local p=$1 a out=()
  for a in "${AGENTS[@]}"; do
    if owns "$a" "$p"; then out+=("$a"); fi
  done
  printf '%s\n' "${out[@]+"${out[@]}"}"
}

case "${1:-}" in
  --owners)
    [[ -n "${2:-}" ]] || { echo "usage: $0 --owners <repo-relative-path>" >&2; exit 64; }
    is_frozen "$2" && exit 0
    owners_of "$2"; exit 0 ;;
  --list-agents)
    printf '%s\n' "${AGENTS[@]}"; exit 0 ;;
  --territory)
    territory "${2:-}"; exit 0 ;;
  "") ;;
  *) echo "usage: $0 [--owners <path> | --list-agents | --territory <agent>]" >&2; exit 64 ;;
esac

# ---------------- hook mode ----------------
INPUT=$(cat)
sc_require_parser
sc_json_valid "$INPUT" || sc_block "Hook input was not valid JSON; refusing the write (fail closed)."

TOOL=$(sc_json_get "$INPUT" tool_name)
case "$TOOL" in
  Write|Edit|MultiEdit|NotebookEdit) ;;
  *) exit 0 ;;
esac

ACTOR=$(sc_actor "$INPUT")
TARGET=$(sc_json_get "$INPUT" tool_input.file_path)
[[ -z "$TARGET" ]] && TARGET=$(sc_json_get "$INPUT" tool_input.notebook_path)
[[ -z "$TARGET" ]] && sc_block "The $TOOL call has no target path; ownership cannot be verified."

ROOT=$(sc_root)
ROOT_ABS=$(realpath -m -- "$ROOT")
case "$TARGET" in
  /*) ABS=$(realpath -m -- "$TARGET") ;;
  *)  ABS=$(realpath -m -- "$ROOT_ABS/$TARGET") ;;
esac

# Scratch files outside the repository are allowed only under the temp directory.
TMP_ABS=$(realpath -m -- "${TMPDIR:-/tmp}")
case "$ABS" in
  "$TMP_ABS"/*|/tmp/*) exit 0 ;;
esac

case "$ABS" in
  "$ROOT_ABS"/*) REL=${ABS#"$ROOT_ABS"/} ;;
  *) sc_block "Actor '$ACTOR' attempted to write outside the repository: $ABS" \
       "Agents write only inside their owned repository territory (or the temp directory for scratch files)." ;;
esac

if is_frozen "$REL"; then
  sc_block "Path '$REL' is frozen for all agent file tools." \
    "Test markers are written only by the sbt markTestRun/markTestAttempt tasks; docs/assignment/** is the human-owned course specification; .git/** is never edited directly."
fi

# Raw experiment results are immutable once collected.
case "$REL" in
  experiments/*/raw/*|experiments/raw/*)
    if [[ -e "$ABS" ]]; then
      sc_block "Raw experiment result '$REL' already exists and raw results are immutable." \
        "Record a new run under a new run ID instead of editing collected data."
    fi ;;
esac

if owns "$ACTOR" "$REL"; then
  exit 0
fi

OWNERS=$(owners_of "$REL" | paste -sd, -)
if [[ -z "$OWNERS" ]]; then
  OWNERS="none (unowned path: escalate to the human architect; factory-engineer must assign an owner in docs/agents.md before anyone writes it)"
fi
sc_block "Ownership violation: actor '$ACTOR' may not write '$REL'." \
  "Your territory: $(territory "$ACTOR")" \
  "Owning agent(s) for this path: $OWNERS" \
  "Action: do not edit it. Return STATUS: BLOCKED-ON naming the owning agent; the orchestrator routes the work. The orchestrator itself never edits specialist artifacts inline."

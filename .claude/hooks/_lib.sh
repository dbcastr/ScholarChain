#!/usr/bin/env bash
# ScholarChain hook library. Sourced by the other hooks; never registered directly.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Hook protocol (Claude Code): the hook receives one JSON object on stdin.
#   exit 0  -> allow / continue
#   exit 2  -> block; stderr is shown to the model as the reason
# Fields used: tool_name, tool_input.*, agent_id (present only inside a subagent),
# agent_type (subagent name), stop_hook_active.

# Name of the hook for messages; callers set HOOK_NAME before sourcing.
: "${HOOK_NAME:=scholarchain-hook}"

sc_root() {
  if [[ -n "${CLAUDE_PROJECT_DIR:-}" ]]; then
    printf '%s' "$CLAUDE_PROJECT_DIR"
  else
    git rev-parse --show-toplevel 2>/dev/null || pwd
  fi
}

# Prints which JSON parser is available: jq, python3, or none.
sc_json_parser() {
  if command -v jq >/dev/null 2>&1; then
    echo jq
  elif command -v python3 >/dev/null 2>&1; then
    echo python3
  else
    echo none
  fi
}

# sc_json_valid <json>  -> exit 0 when the text parses as a JSON object.
sc_json_valid() {
  case "$(sc_json_parser)" in
    jq) printf '%s' "$1" | jq -e 'type == "object"' >/dev/null 2>&1 ;;
    python3)
      printf '%s' "$1" | python3 -I -c '
import json, sys
try:
    d = json.load(sys.stdin)
except Exception:
    sys.exit(1)
sys.exit(0 if isinstance(d, dict) else 1)
' ;;
    *) return 1 ;;
  esac
}

# sc_json_get <json> <dotted.key.path>
# Prints the value (strings raw, other values as JSON, true as "true").
# Prints nothing for missing, null, or false.
sc_json_get() {
  local json=$1 path=$2
  case "$(sc_json_parser)" in
    jq)
      printf '%s' "$json" | jq -r --arg p "$path" \
        'getpath($p | split(".")) // empty | if type == "string" then . else tojson end' 2>/dev/null
      ;;
    python3)
      printf '%s' "$json" | python3 -I -c '
import json, sys
try:
    d = json.load(sys.stdin)
except Exception:
    sys.exit(0)
for k in sys.argv[1].split("."):
    if isinstance(d, dict) and k in d:
        d = d[k]
    else:
        sys.exit(0)
if d is None or d is False:
    sys.exit(0)
if d is True:
    sys.stdout.write("true")
elif isinstance(d, str):
    sys.stdout.write(d)
else:
    sys.stdout.write(json.dumps(d))
' "$path"
      ;;
    *) return 3 ;;
  esac
}

# Blocks the tool call with an actionable message (exit 2).
sc_block() {
  {
    printf 'BLOCKED by ScholarChain %s.\n' "$HOOK_NAME"
    printf '%s\n' "$@"
    printf 'Policy: CLAUDE.md and docs/agents.md (deterministic floor). Do not retry a variant of this command.\n'
    printf 'If you believe this is wrong, stop and return STATUS: BLOCKED-ON with OWNER human architect and this message as evidence.\n'
  } >&2
  exit 2
}

# Fail closed when no JSON parser exists (used by guard hooks).
sc_require_parser() {
  if [[ "$(sc_json_parser)" == none ]]; then
    sc_block "No JSON parser is available, so this guard cannot inspect the tool call and refuses it (fail closed)." \
      "Fix: install jq (sudo apt-get install jq) or python3, then restart Claude Code."
  fi
}

# Actor: subagent name inside a subagent, otherwise "orchestrator" (main thread).
sc_actor() {
  local input=$1 at
  at=$(sc_json_get "$input" agent_type)
  if [[ -n "$at" ]]; then printf '%s' "$at"; else printf 'orchestrator'; fi
}

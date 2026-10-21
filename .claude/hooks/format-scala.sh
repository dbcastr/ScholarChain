#!/usr/bin/env bash
# ScholarChain PostToolUse Scala formatter.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Formats the single .scala/.sbt file just written. Never blocks and never fails the tool call:
# it exits 0 when no Scala file changed, when no formatter or .scalafmt.conf exists yet, or when
# formatting fails (the failure is reported on stderr; `sbt check` remains the formatting gate).
set -uo pipefail
HOOK_NAME=format-scala
# shellcheck source=_lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"

INPUT=$(cat)
[[ "$(sc_json_parser)" == none ]] && { echo "format-scala: no jq/python3; skipping formatting (sbt check still enforces scalafmtCheck)." >&2; exit 0; }

FILE=$(sc_json_get "$INPUT" tool_input.file_path)
case "$FILE" in
  *.scala|*.sbt) ;;
  *) exit 0 ;;   # not a Scala write: nothing to do
esac
[[ -f "$FILE" ]] || exit 0

ROOT=$(sc_root)
CONF="$ROOT/.scalafmt.conf"
if [[ ! -f "$CONF" ]]; then
  echo "format-scala: $CONF does not exist yet (build-engineer creates it); skipping." >&2
  exit 0
fi

if command -v scalafmt >/dev/null 2>&1; then
  if ! out=$(timeout 120 scalafmt --non-interactive --quiet --config "$CONF" "$FILE" 2>&1); then
    printf 'format-scala: scalafmt failed for %s (not blocking; fix before sbt check):\n%s\n' "$FILE" "$out" >&2
  fi
  exit 0
fi

if command -v sbt >/dev/null 2>&1 && [[ -f "$ROOT/build.sbt" && "$FILE" == *.scala ]]; then
  if ! out=$(cd "$ROOT" && timeout 180 sbt --client "scalafmtOnly $FILE" 2>&1); then
    printf 'format-scala: sbt scalafmtOnly failed or timed out for %s (not blocking; run sbt fmt):\n%s\n' "$FILE" "$(printf '%s' "$out" | tail -n 20)" >&2
  fi
  exit 0
fi

echo "format-scala: neither the scalafmt CLI nor an sbt build is available; skipping. Install scalafmt (coursier: cs install scalafmt) for format-on-write." >&2
exit 0

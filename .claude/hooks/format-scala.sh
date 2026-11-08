#!/usr/bin/env bash
# ScholarChain PostToolUse Scala formatter.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Formats the single .scala/.sbt file just written. It exits 0 without doing anything when no
# Scala file changed, when no .scalafmt.conf exists yet, or when no formatter backend is usable.
# A formatter failure is reported on stderr and never fails the tool call; `sbt check`
# (scalafmtCheckAll) remains the formatting gate and `sbt fmt` the bulk fix.
#
# Safety design (Phase 11, review findings F4/U1):
#   - The formatter never writes the agent's file directly. It formats a private copy under
#     $ROOT/target/format-scala/<unique>/<repo-relative path> (target/ is generated and ignored; the
#     mirrored relative path keeps the .scalafmt.conf fileOverride globs, which all start with **/,
#     matching the same dialect as the original).
#   - The copy is applied with an atomic rename only if (a) the formatter succeeded, (b) the
#     formatted copy is non-empty and differs from the original only in whitespace, '*', ',' and
#     letter case (the only changes the current scalafmt configuration makes), and (c) the original
#     is byte-identical to the snapshot taken before formatting (no concurrent edit).
#   - A late write from a timed-out or queued formatter can only reach the private copy, never the
#     agent's file. sbt is invoked on one project (`<project>/scalafmtOnly`, no aggregation), so a
#     file is formatted by exactly one task; sbt-scalafmt 2.6.2's scalafmtOnly does not filter files
#     by project, so the old root-level call formatted the same file once per aggregated project in
#     parallel, each with a non-atomic truncate-then-write.
#   - The hook never starts an sbt server; it uses one only if it is already running.
#   - Afterwards the agent's file is verified (non-empty, and equal to either the snapshot or the
#     verified formatted copy); otherwise the snapshot is restored and the agent is warned (exit 2,
#     which Claude Code shows to the model for PostToolUse without undoing the tool call).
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
[[ -f "$FILE" && ! -L "$FILE" ]] || exit 0

ROOT=$(sc_root)
CONF="$ROOT/.scalafmt.conf"
if [[ ! -f "$CONF" ]]; then
  echo "format-scala: $CONF does not exist yet (build-engineer creates it); skipping." >&2
  exit 0
fi
case "$FILE" in
  "$ROOT"/*) REL=${FILE#"$ROOT"/} ;;
  *) echo "format-scala: $FILE is outside the repository; skipping." >&2; exit 0 ;;
esac

# Choose a backend before copying anything.
BACKEND=""
if command -v scalafmt >/dev/null 2>&1; then
  BACKEND=cli
elif command -v sbt >/dev/null 2>&1 && [[ -f "$ROOT/build.sbt" && "$FILE" == *.scala ]]; then
  ACTIVE="$ROOT/project/target/active.json"
  URI=""
  [[ -f "$ACTIVE" ]] && URI=$(sc_json_get "$(cat "$ACTIVE" 2>/dev/null)" uri)
  case "$URI" in
    local://*) [[ -S "${URI#local://}" ]] && BACKEND=sbt ;;
    tcp://*) BACKEND=sbt ;;
  esac
  if [[ -z "$BACKEND" ]]; then
    echo "format-scala: no scalafmt CLI and no running sbt server; skipping format-on-write (this hook never starts an sbt server). Run 'sbt fmt' before 'sbt check'." >&2
    exit 0
  fi
else
  echo "format-scala: neither the scalafmt CLI nor an sbt build is available; skipping. Install scalafmt (coursier: cs install scalafmt) for format-on-write." >&2
  exit 0
fi

# Owning sbt project (exactly one task; any project formats any path, so this only avoids
# aggregation and keeps the command scoped to the module that owns the file).
project_for() {
  case "$1" in
    modules/core/*) echo core ;;
    modules/hadoop/*) echo hadoop ;;
    modules/entity-resolution/*) echo entityResolution ;;
    modules/spark/*) echo sparkAnalytics ;;
    modules/storage/*) echo storage ;;
    modules/rag/*) echo rag ;;
    modules/services/*) echo services ;;
    tests/adversarial/*) echo adversarialTests ;;
    tests/contracts/*) echo contractTests ;;
    tests/integration/*) echo integrationTests ;;
    tests/end-to-end/*) echo endToEndTests ;;
    *) echo core ;;
  esac
}

UNIQ="$$-$RANDOM$RANDOM"
WORKDIR="$ROOT/target/format-scala/$UNIQ"
WORK="$WORKDIR/$REL"
SNAPDIR=$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-fmt.XXXXXX") || { echo "format-scala: cannot create a snapshot directory; skipping." >&2; exit 0; }
SNAP="$SNAPDIR/original"
cleanup() { rm -rf -- "$WORKDIR" "$SNAPDIR"; rmdir -- "$ROOT/target/format-scala" 2>/dev/null; true; }
trap cleanup EXIT

if [[ "$BACKEND" == sbt && ! "$WORK" =~ ^[A-Za-z0-9._/+@=,\ -]+$ ]]; then
  echo "format-scala: path contains characters that cannot be passed safely to sbt; skipping: $FILE" >&2
  exit 0
fi

cp -p -- "$FILE" "$SNAP" || { echo "format-scala: cannot snapshot $FILE; skipping." >&2; exit 0; }
mkdir -p -- "$(dirname "$WORK")" && cp -- "$FILE" "$WORK" || { echo "format-scala: cannot create the private copy; skipping." >&2; exit 0; }

fmt_ok=1
if [[ "$BACKEND" == cli ]]; then
  if ! out=$(timeout -k 5 120 scalafmt --non-interactive --quiet --config "$CONF" "$WORK" 2>&1); then
    fmt_ok=0
    printf 'format-scala: scalafmt failed for %s (not blocking; fix before sbt check):\n%s\n' "$FILE" "$(printf '%s' "$out" | tail -n 20)" >&2
  fi
else
  PROJ=$(project_for "$REL")
  if ! out=$(cd "$ROOT" && timeout -k 5 90 sbt --client "$PROJ/scalafmtOnly \"$WORK\"" 2>&1); then
    fmt_ok=0
    printf 'format-scala: sbt %s/scalafmtOnly failed or timed out for %s (not blocking; run sbt fmt). A late result can only reach the private copy.\n%s\n' "$PROJ" "$FILE" "$(printf '%s' "$out" | tail -n 20)" >&2
  fi
fi

# Significant content: everything except whitespace, '*', ',' and letter case.
sig() { tr -d '[:space:]*,' <"$1" | tr '[:upper:]' '[:lower:]'; }

warn_exit() {
  {
    echo "WARNING from ScholarChain format-scala: $1"
    echo "File: $FILE"
    echo "Verify the file content now (Read it) before continuing; run 'sbt fmt' and 'sbt check' later."
  } >&2
  exit 2
}

if (( fmt_ok )); then
  if ! cmp -s -- "$FILE" "$SNAP"; then
    echo "format-scala: $FILE changed while it was being formatted; the formatted copy was discarded." >&2
  elif [[ ! -s "$WORK" && -s "$SNAP" ]]; then
    warn_exit "the formatter produced an EMPTY result; it was discarded and your file was left unchanged."
  elif [[ "$(sig "$WORK")" != "$(sig "$SNAP")" ]]; then
    warn_exit "the formatter output differs from your file in more than whitespace, '*', ',' or case (possible truncation); it was discarded and your file was left unchanged."
  elif ! cmp -s -- "$WORK" "$SNAP"; then
    TMPNEW="$(dirname "$FILE")/.$(basename "$FILE").fmt-$UNIQ"
    if cp -- "$WORK" "$TMPNEW" && chmod --reference="$SNAP" -- "$TMPNEW" 2>/dev/null; then
      if cmp -s -- "$FILE" "$SNAP"; then
        mv -f -- "$TMPNEW" "$FILE" || rm -f -- "$TMPNEW"
      else
        rm -f -- "$TMPNEW"
        echo "format-scala: $FILE changed while it was being formatted; the formatted copy was discarded." >&2
      fi
    else
      rm -f -- "$TMPNEW"
      echo "format-scala: could not stage the formatted copy; your file was left unchanged." >&2
    fi
  fi
fi

# Final verification of the agent's file, whatever happened above.
# Restore only for an empty file or a truncated prefix of the snapshot; any other unexpected
# difference is reported, not overwritten (it could be a concurrent legitimate edit).
if [[ -s "$SNAP" ]] && ! cmp -s -- "$FILE" "$SNAP" && ! cmp -s -- "$FILE" "$WORK"; then
  s_file=$(sig "$FILE"); s_snap=$(sig "$SNAP")
  if [[ ! -s "$FILE" ]] || { (( ${#s_file} < ${#s_snap} )) && [[ "$s_snap" == "$s_file"* ]]; }; then
    cp -p -- "$SNAP" "$FILE"
    warn_exit "after formatting, the file was empty or truncated; it was RESTORED from the snapshot taken before formatting."
  elif [[ "$s_file" != "$s_snap" ]]; then
    warn_exit "the file changed unexpectedly while the formatter ran; it was NOT modified by this hook."
  fi
fi
exit 0

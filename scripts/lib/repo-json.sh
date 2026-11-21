# shellcheck shell=bash
# JSON parse of a Git work tree (gate G3 of scripts/check.sh; Phase 15 repair 02, review-report-02
# finding M4). Owner: infra-engineer. Sourced, never executed. Needs git and jq.
#
#   sc_repo_json_files           NUL-separated, sorted, de-duplicated: every *.json path in the
#                                index (tracked) or untracked and not ignored (--others
#                                --exclude-standard), from the current directory's work tree
#   sc_repo_json_parse           jq-parses each path that sc_repo_json_files lists and exists in
#                                the work tree; returns 1 when any fails
#
# Why both sets: check.sh is the definition-of-done gate BEFORE a commit, so new JSON files that are
# not yet tracked must be parsed too (they were never parsed before), and a tracked file deleted in
# the work tree but still in the index must not be parsed (jq on a missing path was a false
# failure). A deleted path is reported as "JSON SKIP <path> (deleted in the work tree)". A path
# that exists but is not a readable JSON document (including a dangling symbolic link) fails.
# Ignored files (target/, .terraform/, ...) are never listed. Output: one "JSON FAIL <path>" line
# per failure, the skip lines, and a summary line with the three counts.

sc_repo_json_files() {
  git ls-files -z --cached --others --exclude-standard -- '*.json' | LC_ALL=C sort -zu
}

sc_repo_json_parse() {
  local f bad=0 parsed=0 skipped=0 untracked=0
  local -A tracked=()
  while IFS= read -r -d '' f; do tracked["$f"]=1; done < <(git ls-files -z --cached -- '*.json')
  while IFS= read -r -d '' f; do
    if [[ ! -e "$f" && ! -L "$f" ]]; then
      echo "JSON SKIP ${f} (deleted in the work tree)"
      skipped=$((skipped + 1))
      continue
    fi
    [[ -n "${tracked["$f"]+x}" ]] || untracked=$((untracked + 1))
    parsed=$((parsed + 1))
    if jq empty "./${f}" >/dev/null 2>&1; then :; else
      echo "JSON FAIL ${f}"
      bad=1
    fi
  done < <(sc_repo_json_files)
  echo "JSON files parsed: ${parsed} (${untracked} untracked, not ignored); skipped: ${skipped} deleted in the work tree"
  return "$bad"
}

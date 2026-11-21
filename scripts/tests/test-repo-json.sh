#!/usr/bin/env bash
# Offline self-test of gate G3 of scripts/check.sh (scripts/lib/repo-json.sh). Owner:
# infra-engineer. Phase 15 repair 02, review-report-02 finding M4: G3 ran jq on every
# `git ls-files '*.json'` path, so a tracked file deleted in the work tree failed the gate until
# the commit, and new untracked JSON was never parsed before the commit.
#
#   J1 wiring: check.sh sources scripts/lib/repo-json.sh, its json_parse calls sc_repo_json_parse,
#      and gate G3 runs json_parse; no other `git ls-files` listing of JSON remains in check.sh.
#   J2 a throwaway Git repository with: a tracked valid file, a tracked file deleted in the work
#      tree (still in the index), a tracked file staged for deletion, an untracked valid file in a
#      nested directory, an untracked file whose name has a space and a leading dash, an ignored
#      invalid file, and an untracked INVALID file. Expected: the invalid untracked file fails the
#      parse (exit 1, "JSON FAIL"); the deleted file is reported as skipped and never fails; the
#      ignored file is never read; the counts are exact.
#   J3 the same repository after the invalid file is removed: exit 0.
#   J4 a tracked file made invalid in the work tree fails (the work-tree content is parsed).
#
# No AWS call, no network, no repository write (the repository lives under a private temporary
# directory; sc_t_isolate clears the git repository-selection variables).
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp

R="$SC_T_REPO"
check="${R}/scripts/check.sh"
lib="${R}/scripts/lib/repo-json.sh"

echo "J1 check.sh wiring"
# shellcheck disable=SC2016 # literal script text to find, not expansions
sc_t_grep "check.sh sources scripts/lib/repo-json.sh" '^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/repo-json\.sh"$' "$check"
jp="$(awk '/^json_parse\(\) [{]$/ { on = 1 } on { print } on && /^}$/ { exit }' "$check")"
sc_t_grep "json_parse calls sc_repo_json_parse" '^[[:space:]]+sc_repo_json_parse \|\| bad=1$' <(printf '%s\n' "$jp")
sc_t_grep "gate G3 runs json_parse" '^gate G3 "[^"]+" json_parse$' "$check"
sc_t_eq "check.sh has no other git ls-files listing" 0 "$(grep -c 'git ls-files' "$check" || true)"

# shellcheck source=scripts/lib/repo-json.sh
source "$lib"

repo="${SC_T_TMP}/repo"
mkdir -p "$repo"
(
  cd "$repo"
  git init -q .
  git config user.email selftest@example.invalid
  git config user.name selftest
  git config commit.gpgsign false
  printf '{"a": 1}\n' >tracked.json
  printf '{"d": 1}\n' >deleted.json
  printf '{"s": 1}\n' >staged-delete.json
  printf 'ignored/\n' >.gitignore
  git add tracked.json deleted.json staged-delete.json .gitignore
  git commit -q -m fixture
  rm -- deleted.json
  git rm -q -- staged-delete.json
  mkdir -p sub/dir ignored
  printf '[1, 2]\n' >sub/dir/new.json
  printf '"x"\n' >'-odd name.json'
  printf '{not json\n' >ignored/broken.json
  printf '{"unterminated": \n' >bad.json
)

out="${SC_T_TMP}/run1.out"
rc=0
(cd "$repo" && sc_repo_json_parse) >"$out" 2>&1 || rc=$?
echo "J2 untracked invalid JSON and a deleted index entry"
sc_t_eq "an invalid untracked file fails the parse" 1 "$rc"
sc_t_grep "the invalid untracked file is named" '^JSON FAIL bad\.json$' "$out"
sc_t_eq "exactly one failure" 1 "$(grep -c '^JSON FAIL ' "$out" || true)"
sc_t_grep "the file deleted in the work tree is skipped" '^JSON SKIP deleted\.json \(deleted in the work tree\)$' "$out"
sc_t_nogrep "the deleted file never fails" "JSON FAIL deleted.json" "$out"
sc_t_nogrep "a file staged for deletion is not listed" "staged-delete.json" "$out"
sc_t_nogrep "an ignored file is never read" "ignored/broken.json" "$out"
sc_t_grep "exact counts (tracked.json, sub/dir/new.json, the dash name, bad.json)" \
  '^JSON files parsed: 4 \(3 untracked, not ignored\); skipped: 1 deleted in the work tree$' "$out"
sc_t_eq "the listing holds exactly the expected paths" \
  '-odd name.json|bad.json|deleted.json|sub/dir/new.json|tracked.json' \
  "$(cd "$repo" && sc_repo_json_files | tr '\0' '|' | sed 's/|$//')"

echo "J3 valid work tree"
rm -- "${repo}/bad.json"
rc=0
(cd "$repo" && sc_repo_json_parse) >"${SC_T_TMP}/run2.out" 2>&1 || rc=$?
sc_t_eq "the parse passes once the invalid file is gone (the deletion alone does not fail it)" 0 "$rc"
sc_t_grep "counts after the removal" '^JSON files parsed: 3 \(2 untracked, not ignored\); skipped: 1 deleted in the work tree$' "${SC_T_TMP}/run2.out"

echo "J4 a tracked file made invalid in the work tree"
printf '{"a": \n' >"${repo}/tracked.json"
rc=0
(cd "$repo" && sc_repo_json_parse) >"${SC_T_TMP}/run3.out" 2>&1 || rc=$?
sc_t_eq "a modified tracked file is parsed from the work tree and fails" 1 "$rc"
sc_t_grep "the modified tracked file is named" '^JSON FAIL tracked\.json$' "${SC_T_TMP}/run3.out"

sc_t_done "test-repo-json"

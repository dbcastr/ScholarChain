# shellcheck shell=bash
# Text mutations of Terraform policy documents for the Terraform self-tests (private copies only):
# mutate_statement, add_statement, delete_statement, delete_condition, and (Phase 14 repair 33)
# mutate_document and delete_nested_block. Owner: infra-engineer. Sourced, never executed. The
# first four moved unchanged from test-terraform-state-machine-kms.sh in Phase 14 repair 32, so
# test-terraform-service-rollback-passrole.sh can use them too. Each rewrites the
# given file in place (callers pass a file inside an infra_copy, never a repository path) and prints
# the number of edits.

# mutate_statement <iam.tf> <policy document> <old line regex> <new line...>: in the
# StateMachineEncryption statement (or the statement whose sid is $SC_MUT_SID) of data
# "aws_iam_policy_document" "<policy document>", replaces the first line matching <old line regex>
# with the given lines; prints the number of replacements.
mutate_statement() {
  local file="$1" doc="$2" re="$3" tmp="${1}.mut"
  shift 3
  local new
  new="$(printf '%s\n' "$@")"
  # The regex and the replacement go through the environment: awk -v would process their
  # backslash escapes (\[ in the regex).
  # The statement is chosen by its sid: StateMachineEncryption unless SC_MUT_SID names another.
  SC_MUT_DOC="data \"aws_iam_policy_document\" \"${doc}\" {" SC_MUT_RE="$re" SC_MUT_NEW="$new" \
    SC_MUT_SID_LINE="sid       = \"${SC_MUT_SID:-StateMachineEncryption}\"" awk '
    BEGIN { doc = ENVIRON["SC_MUT_DOC"]; re = ENVIRON["SC_MUT_RE"]; new = ENVIRON["SC_MUT_NEW"]; sidline = ENVIRON["SC_MUT_SID_LINE"] }
    $0 == doc { indoc = 1 }
    indoc && /^}/ { indoc = 0 }
    indoc && /^[[:space:]]*sid[[:space:]]*=/ { line = $0; sub(/^[[:space:]]+/, "", line); insid = (line == sidline) }
    indoc && insid && !done && $0 ~ re { print new; done = 1; n++; next }
    { print }
    END { print n + 0 > "/dev/stderr" }
  ' "$file" >"$tmp" 2>"${tmp}.count"
  mv -- "$tmp" "$file"
  cat -- "${tmp}.count"
}

# add_statement <iam.tf> <policy document> <line...>: inserts the given lines (one statement) at
# the end of data "aws_iam_policy_document" "<policy document>", before its closing brace; prints
# the number of insertions.
add_statement() {
  local file="$1" doc="$2" tmp="${1}.mut"
  shift 2
  local new
  new="$(printf '%s\n' "$@")"
  SC_MUT_DOC="data \"aws_iam_policy_document\" \"${doc}\" {" SC_MUT_NEW="$new" awk '
    BEGIN { doc = ENVIRON["SC_MUT_DOC"]; new = ENVIRON["SC_MUT_NEW"] }
    $0 == doc { indoc = 1 }
    indoc && /^}/ { print new; indoc = 0; n++ }
    { print }
    END { print n + 0 > "/dev/stderr" }
  ' "$file" >"$tmp" 2>"${tmp}.count"
  mv -- "$tmp" "$file"
  cat -- "${tmp}.count"
}

# delete_statement <file> <policy document> <sid>: removes the statement block ("  statement {" to
# "  }") whose sid is <sid> from data "aws_iam_policy_document" "<policy document>" in <file>;
# prints the number of removals.
delete_statement() {
  local file="$1" tmp="${1}.mut"
  SC_MUT_DOC="data \"aws_iam_policy_document\" \"$2\" {" SC_MUT_SID_LINE="sid       = \"$3\"" awk '
    BEGIN { doc = ENVIRON["SC_MUT_DOC"]; sidline = ENVIRON["SC_MUT_SID_LINE"] }
    $0 == doc { indoc = 1 }
    indoc && /^}/ { indoc = 0 }
    indoc && !inst && /^  statement [{]$/ { inst = 1; buf = ""; hit = 0 }
    inst {
      buf = buf $0 "\n"
      line = $0; sub(/^[[:space:]]+/, "", line)
      if (line == sidline) hit = 1
      if ($0 ~ /^  [}]$/) { if (hit) n++; else printf "%s", buf; inst = 0 }
      next
    }
    { print }
    END { print n + 0 > "/dev/stderr" }
  ' "$file" >"$tmp" 2>"${tmp}.count"
  mv -- "$tmp" "$file"
  cat -- "${tmp}.count"
}

# delete_condition <file> <policy document> <sid> <condition variable>: in the statement whose
# sid is <sid> of data "aws_iam_policy_document" "<policy document>" in <file>, removes the
# condition block ("    condition {" to "    }") whose variable is <condition variable>; prints
# the number of removals.
delete_condition() {
  local file="$1" tmp="${1}.mut"
  SC_MUT_DOC="data \"aws_iam_policy_document\" \"$2\" {" SC_MUT_SID_LINE="sid       = \"$3\"" \
    SC_MUT_VAR="\"$4\"" awk '
    BEGIN { doc = ENVIRON["SC_MUT_DOC"]; sidline = ENVIRON["SC_MUT_SID_LINE"]; var = ENVIRON["SC_MUT_VAR"] }
    $0 == doc { indoc = 1 }
    indoc && /^}/ { indoc = 0 }
    indoc && /^  statement [{]$/ { insid = 0 }
    indoc && /^[[:space:]]*sid[[:space:]]*=/ { line = $0; sub(/^[[:space:]]+/, "", line); insid = (line == sidline) }
    indoc && insid && !inc && /^    condition [{]$/ { inc = 1; buf = ""; hit = 0 }
    inc {
      buf = buf $0 "\n"
      if ($0 ~ /^[[:space:]]+variable[[:space:]]*=/ && index($0, var) > 0) hit = 1
      if ($0 ~ /^    [}]$/) { if (hit) n++; else printf "%s", buf; inc = 0 }
      next
    }
    { print }
    END { print n + 0 > "/dev/stderr" }
  ' "$file" >"$tmp" 2>"${tmp}.count"
  mv -- "$tmp" "$file"
  cat -- "${tmp}.count"
}

# mutate_document <file> <policy document> <old line regex> <new line...>: in data
# "aws_iam_policy_document" "<policy document>" of <file>, replaces the first line matching
# <old line regex> (anywhere in the document, also inside a dynamic block, whose statements have
# no literal sid line) with the given lines; prints the number of replacements. Phase 14 repair 33.
mutate_document() {
  local file="$1" doc="$2" re="$3" tmp="${1}.mut"
  shift 3
  local new
  new="$(printf '%s\n' "$@")"
  SC_MUT_DOC="data \"aws_iam_policy_document\" \"${doc}\" {" SC_MUT_RE="$re" SC_MUT_NEW="$new" awk '
    BEGIN { doc = ENVIRON["SC_MUT_DOC"]; re = ENVIRON["SC_MUT_RE"]; new = ENVIRON["SC_MUT_NEW"] }
    $0 == doc { indoc = 1 }
    indoc && /^}/ { indoc = 0 }
    indoc && !done && $0 ~ re { print new; done = 1; n++; next }
    { print }
    END { print n + 0 > "/dev/stderr" }
  ' "$file" >"$tmp" 2>"${tmp}.count"
  mv -- "$tmp" "$file"
  cat -- "${tmp}.count"
}

# delete_nested_block <file> <policy document> <indent> <block header> <fragment>: in data
# "aws_iam_policy_document" "<policy document>" of <file>, removes every block that opens with the
# line "<indent><block header> {" and closes with the line "<indent>}" and that contains the fixed
# string <fragment> (for example a `dynamic "statement"` block at indent "  ", or a `condition`
# block at indent "      " inside it); prints the number of removals. Phase 14 repair 33.
delete_nested_block() {
  local file="$1" tmp="${1}.mut"
  SC_MUT_DOC="data \"aws_iam_policy_document\" \"$2\" {" SC_MUT_OPEN="$3$4 {" SC_MUT_CLOSE="$3}" \
    SC_MUT_FRAG="$5" awk '
    BEGIN { doc = ENVIRON["SC_MUT_DOC"]; openline = ENVIRON["SC_MUT_OPEN"]; closeline = ENVIRON["SC_MUT_CLOSE"]; frag = ENVIRON["SC_MUT_FRAG"] }
    $0 == doc { indoc = 1 }
    indoc && /^}/ { indoc = 0 }
    indoc && !inb && $0 == openline { inb = 1; buf = ""; hit = 0 }
    inb {
      buf = buf $0 "\n"
      if (index($0, frag) > 0) hit = 1
      if ($0 == closeline) { if (hit) n++; else printf "%s", buf; inb = 0 }
      next
    }
    { print }
    END { print n + 0 > "/dev/stderr" }
  ' "$file" >"$tmp" 2>"${tmp}.count"
  mv -- "$tmp" "$file"
  cat -- "${tmp}.count"
}

#!/usr/bin/env bash
# ScholarChain PreToolUse dangerous-command and secret-read guard.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Registered for: Bash, Read, Grep, Glob, Write, Edit, MultiEdit, NotebookEdit, mcp__aws-mcp__*,
# and mcp__aws-api__* (the retired aws-api server; every call to it is refused).
# Blocks (exit 2, actionable stderr):
#   - terraform/tofu apply, destroy, import, taint, state mutation, state reads
#   - force push and other history-destroying git operations; commits/pushes by subagents
#   - destructive or mutating AWS CLI operations (S3, DynamoDB, Neptune, S3 Vectors, ECR, KMS,
#     EMR termination and scale changes, ECS scale changes, IAM, secrets); AWS CLI from agent
#     tool calls is inspection-only
#   - destructive graph/database statements (Neptune drop/reset, SPARQL DROP/CLEAR)
#   - reads of .env files, secret directories, private keys, credential files, Terraform state
#   - shell writes to constitutional files by anyone but factory-engineer; any write to test markers
#   - mutation of immutable raw experiment results and human-owned evidence
#   - execution of gated operational scripts by agents other than their approved operator. Non-
#     executing checks (bash -n, sh -n, shellcheck, read-only readers) are allowed for every actor,
#     alone or with other read-only commands only; deploy-engineer's single cleanup form is the exact
#     'scripts/cleanup.sh --env ENV --dry-run [--var-file F.tfvars]...' tool call (D4, Phase 12 R05)
#   - any non-read-only shell command from code-reviewer (section 8: quote-aware segmentation,
#     a command allowlist, and per-command argument checks that refuse write and exec options)
#   - aws-mcp tool calls (section 4b): an unknown tool, aws___get_presigned_url, an actor outside
#     orchestrator/infra-engineer/deploy-engineer/incident-responder, and any aws___run_script whose
#     Python cannot be shown to make only call_boto3 calls with literal service and operation names
#     that pass the same inspection-only policy as the AWS CLI (check_aws_segment)
# The guard matches the raw command text, so quoted or echoed forms of prohibited commands
# (for example: echo 'terraform destroy') are also refused. That is intentional.
# Sections 1-7 first run on a deliberately naive flattening (it ignores quotes and turns every
# newline into a separator). Because over-splitting can also cut one command in two (a newline
# inside a quoted word, a ; inside $(...), or a quoted or escaped ; | & ( ) `), they run again on
# quote-aware rewrites of any command with a newline, parenthesis, backtick, quote or backslash:
# newlines inside words joined, quoted and escaped separator characters replaced by inert control
# placeholders (R6/N3), and nested constructs collapsed to a placeholder. Each flattening is additionally re-checked after bash
# quote removal (empty/partial quotes, backslash escapes, $'...'/$"..." openers), so a floor
# keyword spliced inside a word (pu''sh, ter\raform, "git" "push", -'f') is no longer invisible to
# the whole-command regexes in sections 1-6; the per-segment checks in section 7 already saw it.
# Further guards fail closed where a shell expansion the guard cannot resolve could form or hide a
# floor keyword: $IFS/${IFS}; a command word that is or contains an expansion or command
# substitution ($cmd push, $(x) push, ter${x}raform); a non-empty literal fragment glued to a
# parameter expansion inside a floor-family command (git push --for${x}), while benign forms such as
# run-$id, ${VAR}/path and cp "modules/$f.scala" stay allowed and a GLUE variant catches cross-word
# splices; an unquoted brace expansion in a floor-family segment, or one glued to a prefix (other
# than '/') or a suffix (other than '/'), with glue/separate/drop variants judging the rest
# ({--force,x}, ter{r,z}aform, ap{ply,x}); a non-trivial ANSI-C escape inside $'...'
# ($'\x74erraform'); git configuration/command injection (-c non-safe key before the subcommand or
# on clone, --config-env, --exec-path, any GIT_CONFIG* assignment, GIT_EXEC_PATH, GIT_PAGER,
# GIT_SSH*, GIT_EXTERNAL_DIFF, GIT_EDITOR, ...); options after bash -n / sh -n; and a command-running
# wrapper (eval, xargs, sh/bash/zsh/dash/ksh/script with any short-option bundle containing c,
# env/nice/command/exec/timeout option forms, flock including -c after the lock file, every find
# -exec/-execdir/-ok/-okdir action including predicate-led ';' continuations), whose inner command is
# extracted and re-checked (depth overflow fails closed) or which fails closed (unparsed timeout
# duration, xargs or shell -c whose command comes from input, find continuation -delete). Every
# command-word comparison goes through one normaliser, cmdword_norm (quote and backslash removal,
# then basename), so /usr/bin/git, "git" and g\it are all git. VAR= assignments are stripped
# quote- and escape-aware before quote removal; leading shell reserved words (! { if then else elif
# do while until coproc, and 'function NAME') are stripped too. Those extra passes only add blocks.
# Section 7's per-segment first-word checks (AWS inspection-only, recursive-rm, the subagent git
# gate) are BEST-EFFORT: open-ended command-string carriers (perl -e, python -c, node -e, awk
# system(), watch, parallel, su -c, chroot, busybox, ...), script files, Makefiles, and code run by
# allow-listed build commands (sbt, scripts/check.sh) are not visible to the guard. See
# docs/agents.md section 7 for the residuals and the layer that covers each.
# The code-reviewer allowlist (section 8) uses its own quote-aware segmenter and refuses outright
# whenever that segmenter cannot model the command exactly, including any word holding a newline or
# other control character, or an unquoted brace. A guard that runs out of its time budget refuses
# the command (fail closed).
# Regression cases: .claude/hooks/test-hooks.sh.
set -uo pipefail
HOOK_NAME=guard-dangerous
# shellcheck source=_lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"

INPUT=$(cat)
sc_require_parser
sc_json_valid "$INPUT" || sc_block "Hook input was not valid JSON; refusing the tool call (fail closed)."

TOOL=$(sc_json_get "$INPUT" tool_name)
ACTOR=$(sc_actor "$INPUT")
AGENT_ID=$(sc_json_get "$INPUT" agent_id)

# ---------------------------------------------------------------- helpers
matches() { grep -Eq -- "$1" <<<"$2"; }
# Time budget (fail closed). The hook is registered with a 30 s timeout; a guard that ran out of
# time would not have checked the command, so a very long command is refused before that point.
GUARD_BUDGET=${SCHOLARCHAIN_GUARD_BUDGET_TEST:-20}
[[ "$GUARD_BUDGET" =~ ^[0-9]+$ ]] && (( GUARD_BUDGET <= 20 )) || GUARD_BUDGET=20
budget_check() {
  if (( SECONDS >= GUARD_BUDGET )); then
    sc_block "The command is too long for the guard to check within its time limit (fail closed)." \
      "Write large files with the Write tool, and split long shell commands into smaller tool calls."
  fi
}
imatches() { grep -Eiq -- "$1" <<<"$2"; }

Q="\"'"   # quote characters, for use inside bracket expressions
# Secret-bearing paths. Approved local placeholders must NOT start with ".env"
# (use names such as local.env.example) so they stay readable.
SECRET_RE="(^|[^A-Za-z0-9_-])\.env($|[^A-Za-z0-9_-])|(^|[^A-Za-z0-9_-])\.envrc($|[^A-Za-z0-9_-])|\.aws/(credentials|config|sso|cli)|(^|[/~[:space:]${Q}=])\.ssh(/|$|[[:space:]${Q}])|(^|[/[:space:]${Q}=])id_(rsa|dsa|ecdsa|ed25519)|[A-Za-z0-9_-]\.(pem|key|p12|pfx|jks|keystore)($|[^A-Za-z0-9_.])|(^|[/[:space:]${Q}=])\.?secrets?/|\.tfstate|\.git-credentials|\.netrc|\.docker/config\.json|gh/hosts\.yml|(^|/)credentials(\.json|\.csv)?($|[^A-Za-z0-9_.-])|(^|[[:space:]${Q}=])credentials\.(json|csv)|service-account[^[:space:]]*\.json"

secret_block() {
  sc_block "Secret access denied: '$1' matches the secret-file policy (.env*, .envrc, ~/.aws credentials/config, ~/.ssh, private keys, secret directories, credential files, Terraform state)." \
    "Secrets come only from AWS Secrets Manager at runtime or approved local placeholders named like local.env.example. Reference environment-variable NAMES, never values."
}

# ---------------------------------------------------------------- file tools
case "$TOOL" in
  Read|Write|Edit|MultiEdit|NotebookEdit|Grep|Glob)
    for f in tool_input.file_path tool_input.notebook_path tool_input.path tool_input.pattern tool_input.glob; do
      v=$(sc_json_get "$INPUT" "$f")
      [[ -z "$v" ]] && continue
      # Grep's 'pattern' is a regex over file contents, not a path; only path-like fields matter for Grep.
      if [[ "$TOOL" == Grep && "$f" == tool_input.pattern ]]; then continue; fi
      if matches "$SECRET_RE" "$v"; then secret_block "$v"; fi
    done
    exit 0 ;;
esac

# ---------------------------------------------------------------- command text
CMD=""
AWS_MCP_TOOL=""
case "$TOOL" in
  Bash) CMD=$(sc_json_get "$INPUT" tool_input.command) ;;
  # aws-mcp tool input is not shell text; section 4b checks it after the shared AWS policy below.
  mcp__aws-mcp__*) AWS_MCP_TOOL=${TOOL#mcp__aws-mcp__} ;;
  # The aws-api server was replaced by aws-mcp (constitutional change, 2026-11-08). It stays matched
  # so that a copy registered in any scope is refused instead of bypassing the floor.
  mcp__aws-api__*)
    sc_block "The aws-api MCP server is retired in ScholarChain (tool '$TOOL'); its tools are refused for every actor." \
      "Use the aws-mcp server's aws___run_script with read-only call_boto3 operations (infra-engineer, deploy-engineer, incident-responder, orchestrator), or read-only AWS CLI inspection." ;;
  *) exit 0 ;;
esac
[[ -z "$CMD" && -z "$AWS_MCP_TOOL" ]] && exit 0

# Flatten: join backslash-continued lines, turn newlines into command separators.
FLAT=$(printf '%s' "$CMD" | sed -e ':a' -e 'N' -e '$!ba' -e 's/\\\n/ /g' -e 's/\n/ ; /g')

# Quote-aware passes for sections 1-7 (Phase 11 R2-1).
# FLAT turns EVERY newline into a separator and ignores quotes, so a newline inside a quoted
# word, ${...}, $(...), ( ), or backticks cut one dangerous command in two, for example
#   git -c 'x=a<NL>b' push --force   or   terraform -chdir='x<NL>' apply,
# and a separator inside a command substitution did the same on one line
#   git -c x=$(true;true) push --force.
# This walker models bash quoting, escapes, comments, $( ), ( ), backticks, ${ }, and heredocs.
# It prints a status line ("OK", or "UNSURE" when it cannot model the command exactly: case/esac,
# $[...], unbalanced quotes or parentheses, quotes or nesting inside ${...}, a heredoc inside a
# nested construct, an unusual or missing heredoc delimiter, or command substitution in an
# unquoted heredoc body), followed by the command rewritten so that:
#   - newlines that bash treats as command separators (top level, outside every quote and nested
#     construct) are kept, and every other newline becomes a space;
#   - backslash-newline continuations are removed as bash removes them (also mid-word);
#   - heredoc bodies are kept line by line (they are data, not quoted words);
#   - a ; | & ( ) or ` inside quotes or ${...}, or escaped by a backslash, becomes an inert control
#     placeholder (\001-\006), so the naive segmenter cannot cut a quoted assignment value or
#     argument in two (R6/N3: FOO='a;b' aws ..., git x 'a;b' push --force) and the whole-command
#     rules see through it;
#   - with -v mode=collapse, each outermost $( ), ( ), <( ), >( ) or backtick construct is
#     replaced by the placeholder word __CMDSUBST__ (its content is still checked by the first
#     pass), so for example a recursive rm of a computed target is refused rather than unseen.
# The caller joins every newline when the status is UNSURE. These passes only add blocks: the
# first pass on FLAT always runs as well.
read -r -d '' NL_AWK <<'AWK'
function push(x) { st[++sp] = x; if (mode == "collapse" && !cl && (x == "S" || x == "P" || x == "B")) { cl = sp; col = col "__CMDSUBST__" } }
function pop() { if (sp > 0) { if (cl == sp) cl = 0; sp-- } else unsure = 1 }
function emit(x) { if (mode == "collapse") { if (!cl && !cl0) col = col x } else out = out x }
function bnd(ch) { return ch == "" || ch == " " || ch == "\t" || ch == "\n" || index(";&|()<>", ch) > 0 }
# pq: a quoted or backslash-escaped ; | & ( ) ` is literal text, but the naive segmenter would cut
# the segment there (R6/N3). It is emitted as an inert control placeholder (\001-\006) instead.
function pq(ch) { return (ch in PQ) ? PQ[ch] : ch }
{ L[NR] = $0; s = (NR == 1 ? $0 : s "\n" $0) }
END {
  PQ[";"] = sprintf("%c", 1); PQ["|"] = sprintf("%c", 2); PQ["&"] = sprintf("%c", 3)
  PQ["("] = sprintf("%c", 4); PQ[")"] = sprintf("%c", 5); PQ["`"] = sprintf("%c", 6)
  pos = 1
  for (k = 1; k <= NR; k++) { ls[k] = pos; p2l[pos] = k; pos += length(L[k]) + 1 }
  n = length(s); sp = 0; st[0] = "T"; out = ""; col = ""; cl = 0; unsure = 0; nh = 0; prev = ""; i = 1
  while (i <= n) {
    c = substr(s, i, 1); nx = substr(s, i + 1, 1); t = st[sp]; cl0 = cl
    if (t == "A") { if (c == "'") { pop(); emit(c) } else emit(c == "\n" ? " " : pq(c)); prev = c; i++; continue }
    if (t == "C") {
      if (c == "\\") { emit(c (nx == "\n" ? " " : pq(nx))); prev = nx; i += 2; continue }
      if (c == "'") { pop(); emit(c) } else emit(c == "\n" ? " " : pq(c))
      prev = c; i++; continue
    }
    if (t == "Q") {
      if (c == "\\") { if (nx != "\n") emit(c pq(nx)); prev = nx; i += 2; continue }
      if (c == "\"") pop()
      else if (c == "`") push("B")
      else if (c == "$" && nx == "(") { push("S"); emit(c nx); prev = nx; i += 2; continue }
      else if (c == "$" && nx == "{") { push("V"); emit(c nx); prev = nx; i += 2; continue }
      else if (c == "$" && nx == "[") unsure = 1
      else { emit(c == "\n" ? " " : pq(c)); prev = c; i++; continue }
      emit(c == "\n" ? " " : c); prev = c; i++; continue
    }
    if (t == "V") {
      if (c == "}") { pop(); emit(c); prev = c; i++; continue }
      else if (c == "$" && nx == "{") { push("V"); emit(c nx); prev = nx; i += 2; continue }
      else if (c == "'" || c == "\"" || c == "`" || c == "\\" || c == "\n" || (c == "$" && (nx == "(" || nx == "["))) unsure = 1
      emit(c == "\n" ? " " : pq(c)); prev = c; i++; continue
    }
    # Command context: T (top level), S ($( )), P (( ), <( ), >( )), B (backticks), K (case).
    if (c == "\\") { if (nx == "\n") { i += 2; continue } emit(c pq(nx)); prev = nx; i += 2; continue }
    if (c == "\n") {
      if (sp > 0) { emit(" "); prev = c; i++; continue }
      emit(c); prev = c; i++
      if (nh > 0) {
        for (h = 1; h <= nh; h++) {
          found = 0
          while (i <= n) {
            k = p2l[i]; if (k == "") { unsure = 1; i = n + 1; break }
            line = L[k]; i = ls[k] + length(line) + 1
            cmp = line; if (hdash[h]) sub(/^\t+/, "", cmp)
            if (!hquo[h] && (index(line, "$(") || index(line, "`"))) unsure = 1
            emit(line "\n")
            if (cmp == hd[h]) { found = 1; break }
          }
          if (!found) unsure = 1
        }
        nh = 0
      }
      continue
    }
    if (c == "#" && t != "B" && bnd(prev)) {
      while (i <= n && substr(s, i, 1) != "\n") { emit(substr(s, i, 1)); i++ }
      prev = "#"; continue
    }
    # case ... esac is its own level K, so a pattern's ")" closes nothing; the status stays UNSURE.
    if (bnd(prev) && !bnd(c) && substr(s, i, 4) == "case" && bnd(substr(s, i + 4, 1))) { unsure = 1; push("K"); emit("case"); prev = "e"; i += 4; continue }
    if (bnd(prev) && !bnd(c) && substr(s, i, 4) == "esac" && bnd(substr(s, i + 4, 1))) { unsure = 1; if (t == "K") pop(); emit("esac"); prev = "c"; i += 4; continue }
    if (c == "'") push("A")
    else if (c == "\"") push("Q")
    else if (c == "`") { if (t == "B") pop(); else push("B") }
    else if (c == "$" && nx == "'") { push("C"); emit(c nx); prev = nx; i += 2; continue }
    else if (c == "$" && nx == "\"") { push("Q"); emit(c nx); prev = nx; i += 2; continue }
    else if (c == "$" && nx == "(") { push("S"); emit(c nx); prev = nx; i += 2; continue }
    else if (c == "$" && nx == "{") { push("V"); emit(c nx); prev = nx; i += 2; continue }
    else if (c == "$" && nx == "[") unsure = 1
    else if (c == "(") push("P")
    else if (c == ")") { if (t == "S" || t == "P") pop(); else if (t != "K") unsure = 1 }
    else if (c == "<" && nx == "<") {
      if (substr(s, i + 2, 1) == "<") { emit("<<<"); prev = "<"; i += 3; continue }
      if (sp > 0) unsure = 1
      j = i + 2; dash = 0
      if (substr(s, j, 1) == "-") { dash = 1; j++ }
      while (substr(s, j, 1) == " " || substr(s, j, 1) == "\t") j++
      rest = substr(s, j)
      if (match(rest, /^('[A-Za-z0-9_.-]+'|"[A-Za-z0-9_.-]+"|\\?[A-Za-z0-9_.-]+)/) && bnd(substr(rest, RLENGTH + 1, 1))) {
        raw = substr(rest, 1, RLENGTH); d = raw; gsub(/['"\\]/, "", d)
        nh++; hd[nh] = d; hdash[nh] = dash; hquo[nh] = (d != raw)
        emit(substr(s, i, j - i + RLENGTH)); prev = substr(raw, RLENGTH, 1); i = j + RLENGTH; continue
      }
      unsure = 1; emit("<<"); prev = "<"; i += 2; continue
    }
    emit(c); prev = c; i++
  }
  if (sp != 0 || nh > 0) unsure = 1
  print (unsure ? "UNSURE" : "OK")
  printf "%s", (mode == "collapse" ? col : out)
}
AWK

# Floor families: command words whose keywords and flags the whole-command rules police. A shell
# feature the guard cannot resolve (a glued fragment, an unquoted brace) is refused in these, and
# tolerated elsewhere. FLOOR_FAMILY_RE is only ever tested on a cmdword_norm result.
FLOOR_FAMILY_RE='^(git|terraform|tofu|terragrunt|aws|gh|find|rm)$'
# Inert placeholders the quote-aware walker emits for a quoted or escaped ; (and the others).
P_SEMI=$'\001'
# A VAR= assignment whose value may contain quoted spans and backslash escapes (finding 5, R6/N3):
# matched BEFORE quote removal, so 'FOO="a b" cmd', 'FOO=a\ b cmd' and 'FOO="a\" b" cmd' strip the
# whole assignment, not just 'FOO=a'. ASSIGN_RE needs a following command (group 3);
# ASSIGN_ONLY_RE matches a lone assignment (the whole segment, e.g. the collapse variant
# 'X=__CMDSUBST__'). Both accept NAME+=VALUE as well as NAME=VALUE (R7/N14).
ASSIGN_VAL="(\\\\.|[^[:space:]\"'\\\\]|'[^']*'|\"([^\"\\\\]|\\\\.)*\")*"
ASSIGN_RE="^[A-Za-z_][A-Za-z0-9_]*[+]?=${ASSIGN_VAL}[[:space:]]+(.*)$"
ASSIGN_ONLY_RE="^[A-Za-z_][A-Za-z0-9_]*[+]?=${ASSIGN_VAL}$"
# Leading shell reserved words that precede a command in a list or compound command body
# (for ...; do CMD; done, if CMD; then CMD; fi, ! CMD, { CMD; }, coproc CMD). Stripped like a
# wrapper; 'function NAME' and 'coproc NAME {' (R7/N15) are stripped in normalize_segment.
RESERVED_RE='^(!|\{|if|then|else|elif|do|while|until|coproc)$'

# cmdword_norm WORD: the ONE command-word normaliser (R6/N1, N2). Drops $'/$" openers, every quote
# and backslash (bash quote removal), then takes the basename, so "git", g\it, '/usr/bin/git' and
# /usr/bin/git all normalise to git. Result in CWN. Pure bash: no fork per word.
cmdword_norm() {
  local w=$1
  w=${w//\$\'/}; w=${w//\$\"/}
  w=${w//[\"\'\\]/}
  CWN=${w##*/}
}
# is_floor_family WORD: the normalised WORD is a floor-family command.
is_floor_family() { cmdword_norm "$1"; [[ "$CWN" =~ $FLOOR_FAMILY_RE ]]; }

# seg_floor_family SEGMENT: true when any word of SEGMENT, normalised, is a floor-family command.
# Quoted spans are NOT deleted first (R6/N1), so a quoted or path-named floor command counts.
seg_floor_family() {
  local -a W=(); read -r -a W <<<"$1"; local w
  for w in "${W[@]+"${W[@]}"}"; do is_floor_family "$w" && return 0; done
  return 1
}

# Strip env assignments and wrapper commands from the front of a segment; result in NSEG.
# Pure bash (no subshell or pipeline per segment): a long multi-line command has thousands of
# segments, and forking per segment pushed the guard past its 30 s hook timeout.
# Assignments are stripped quote- and escape-aware and BEFORE quote removal, so a quoted space or
# an escaped character in a value does not leak a word as the command (finding 5, R6/N3).
# Wrapper names are compared after cmdword_norm, so /usr/bin/env or "nice" is a wrapper too
# (R6/N2a); a bare trailing wrapper (xargs env) strips to an empty command. Leading reserved words
# (RESERVED_RE) are stripped as well. NSEG_WRAPPED is set to 1 when a transparent wrapper was
# stripped, so the caller can fail closed if the residual command word starts with '-' (a wrapper
# option form the guard cannot resolve, e.g. env -i CMD, nice -n 5 CMD, timeout --bad CMD).
# NSEG_BAD is set to a reason when a wrapper form cannot be resolved at all (a timeout duration
# that is not strictly numeric, R6/N2d); the caller refuses it.
normalize_segment() {
  local s=$1 fw rest tr
  s=${s#"${s%%[![:space:]]*}"}
  s=${s%"${s##*[![:space:]]}"}
  NSEG_WRAPPED=0; NSEG_BAD=""
  # NSEG_ORIG is the trimmed input; NSEG_PREFIX is the text stripped from its front (assignments,
  # wrappers, reserved words). Every branch below keeps s a suffix of NSEG_ORIG (D4: a gated-script
  # name in a stripped assignment such as BASH_ENV=... must still be seen).
  NSEG_ORIG=$s; NSEG_PREFIX=""
  local changed=1
  while [[ $changed -eq 1 ]]; do
    changed=0
    if [[ "$s" =~ $ASSIGN_RE ]]; then s=${BASH_REMATCH[3]}; changed=1; continue; fi
    if [[ "$s" =~ $ASSIGN_ONLY_RE ]]; then s=""; changed=1; continue; fi
    fw=${s%%[[:space:]]*}
    [[ -z "$fw" ]] && break
    rest=${s:${#fw}}; rest=${rest#"${rest%%[![:space:]]*}"}
    # 'coproc NAME { CMD; }': drop the keyword and the NAME; the '{' goes on the next pass (R7/N15).
    if [[ "$fw" == coproc && "$rest" =~ ^[^[:space:]]+[[:space:]]+\{([[:space:]]|$) ]]; then
      s=${rest#*[[:space:]]}; s=${s#"${s%%[![:space:]]*}"}; changed=1; continue
    fi
    if [[ "$fw" =~ $RESERVED_RE ]]; then s=$rest; changed=1; continue; fi
    # 'function NAME { CMD; }': drop the keyword and the name; the '{' goes on the next pass.
    if [[ "$fw" == function ]]; then
      if [[ "$rest" == *[[:space:]]* ]]; then s=${rest#*[[:space:]]}; else s=""; fi
      changed=1; continue
    fi
    cmdword_norm "$fw"
    case "$CWN" in
      env|nohup|time|command|exec|nice|ionice|chrt|taskset|setsid|stdbuf|unbuffer|builtin|doas|sudo)
        s=$rest; changed=1; NSEG_WRAPPED=1; continue ;;
      timeout)
        tr=$rest
        # timeout [OPTIONS] DURATION COMMAND. -s/-k/--signal/--kill-after take an argument; a few
        # flags take none. The duration must then be strictly numeric (digits, optional fraction,
        # optional s/m/h/d suffix); anything else is refused (R6/N2d), including an option the
        # loop does not know.
        while [[ "$tr" == -* ]]; do
          if [[ "$tr" =~ ^(-s|-k|--signal|--kill-after)[[:space:]]+[^[:space:]]+[[:space:]]+(.*)$ ]]; then tr=${BASH_REMATCH[2]}
          elif [[ "$tr" =~ ^(--signal=[^[:space:]]*|--kill-after=[^[:space:]]*|-v|--verbose|--preserve-status|--foreground)[[:space:]]+(.*)$ ]]; then tr=${BASH_REMATCH[2]}
          else break; fi
        done
        if [[ "$tr" =~ ^[0-9]+(\.[0-9]+)?[smhd]?([[:space:]]+(.*))?$ ]]; then tr=${BASH_REMATCH[3]}
        elif [[ -n "$tr" ]]; then
          NSEG_BAD="timeout is followed by '${tr%%[[:space:]]*}', which is not a strictly numeric duration (digits, optional fraction, optional s/m/h/d), so the guard cannot find the command timeout runs."
        fi
        s=$tr; changed=1; NSEG_WRAPPED=1; continue ;;
    esac
  done
  NSEG_PREFIX=${NSEG_ORIG:0:$(( ${#NSEG_ORIG} - ${#s} ))}
  s=${s//[\"\']/}
  s=${s#"${s%%[![:space:]]*}"}
  s=${s%"${s##*[![:space:]]}"}
  NSEG=$s
}

# extract_inners SEGMENT (quotes already stripped by normalize_segment): prints zero or more inner
# command strings carried by a command-running wrapper, one per line, so the per-segment checks can
# re-run on the real command. The wrapper name is compared after cmdword_norm (R6/N2a). Covers eval,
# xargs, a shell -c string (any short-option bundle containing c, or --command, R6/N2b), find's -exec
# family (EVERY action, finding 4), and the lock/positional wrappers flock (including -c or --command
# after the lock file, R6/N2c) and script. A segment whose first word starts with '-' (a find
# continuation produced when the naive segmenter split on ';', whether action- or predicate-led,
# R6/N2e) is also scanned for every action. Bounded recursion is enforced by the caller. xargs/flock/
# shell option forms the guard cannot resolve are failed closed by the caller, not here.
extract_inners() {
  local seg=$1 c rest
  local -a w=(); read -r -a w <<<"$seg"; local w0=${w[0]:-}
  cmdword_norm "$w0"; c=$CWN
  rest=${seg:${#w0}}; rest=${rest#"${rest%%[![:space:]]*}"}
  case "$c" in
    eval)
      printf '%s\n' "$rest" ;;
    xargs)
      while [[ "$rest" =~ ^-[^[:space:]]*[[:space:]]+(.*)$ ]]; do rest=${BASH_REMATCH[1]}; done
      printf '%s\n' "$rest" ;;
    sh|bash|zsh|dash|ksh|script)
      if [[ " $rest" =~ [[:space:]](-[A-Za-z]*c[A-Za-z]*|--command)(=|[[:space:]]+)(.*)$ ]]; then printf '%s\n' "${BASH_REMATCH[3]}"; fi ;;
    flock)
      while [[ "$rest" =~ ^-[^[:space:]]*[[:space:]]+(.*)$ ]]; do rest=${BASH_REMATCH[1]}; done
      if [[ "$rest" == *[[:space:]]* ]]; then rest=${rest#*[[:space:]]}; rest=${rest#"${rest%%[![:space:]]*}"}; else rest=""; fi
      if [[ "$rest" =~ ^(-[A-Za-z]*c[A-Za-z]*|--command)([[:space:]]+(.*))?$ ]]; then rest=${BASH_REMATCH[3]}; fi
      printf '%s\n' "$rest" ;;
  esac
  if [[ "$c" == find || "${w[0]:-}" == -* || "${w[0]:-}" == , ]]; then
    local j=0 m=${#w[@]} cmd tok
    while (( j < m )); do
      case "${w[$j]}" in
        -exec|-execdir|-ok|-okdir)
          j=$((j + 1)); cmd=""
          while (( j < m )); do
            tok=${w[$j]}
            [[ "$tok" == ";" || "$tok" == "\\;" || "$tok" == "+" || "$tok" == "$P_SEMI" || "$tok" == "\\$P_SEMI" ]] && break
            tok=${tok//\{\}/}; cmd+="$tok "; j=$((j + 1))
          done
          [[ -n "${cmd//[[:space:]]/}" ]] && printf '%s\n' "$cmd" ;;
      esac
      j=$((j + 1))
    done
  fi
}

# wrapper_opts_ok NAME WORDS...: WORDS are the arguments after the wrapper NAME (xargs or flock).
# Returns 0 only when every leading option word is a KNOWN no-argument flag; returns 1 for any
# option that takes an argument or that the guard does not recognise, so the caller can fail closed
# (an unresolved option's argument would otherwise be mistaken for the inner command, finding 2).
wrapper_opts_ok() {
  local name=$1; shift; local a
  for a in "$@"; do
    [[ "$a" == -* ]] || return 0   # first non-option word: the lock file / inner command
    case "$name" in
      xargs) [[ "$a" =~ ^(-0|-r|-t|-p|-x|--null|--no-run-if-empty|--verbose|--interactive|--exit|--open-tty)$ ]] || return 1 ;;
      flock) [[ "$a" =~ ^(-s|-x|-u|-n|-F|-o|-v|--shared|--exclusive|--unlock|--nonblock|--no-fork|--close|--verbose)$ ]] || return 1 ;;
    esac
  done
  return 0
}

# git_subcommand git ARGS...: sets GSUB to the first non-option word after git's global options.
# A long global option without '=' that is not known to take no argument is refused (R7/N13).
git_subcommand() {
  local j=1 a=("$@")
  GSUB=""
  while (( j < ${#a[@]} )); do
    case "${a[$j]}" in
      -C|-c|--git-dir|--work-tree|--namespace|--exec-path|--super-prefix|--config-env|--attr-source|--shallow-file) j=$((j + 2)) ;;
      --*=*) j=$((j + 1)) ;;
      --*) git_noarg_long "${a[$j]}" || git_long_block "${a[$j]}"; j=$((j + 1)) ;;   # R7/N13
      -*) j=$((j + 1)) ;;
      *) GSUB=${a[$j]}; return 0 ;;
    esac
  done
}
# qwords TEXT: splits TEXT into shell words without dropping quoted spaces (single quotes,
# double quotes with backslash escapes, backslash-escaped characters); QW receives the words
# with quote and backslash characters removed. Splitting stops at the first unmatched quote.
qwords() {
  local s=$1 sq="'" w re
  re="^[[:space:]]*((\\\\.|[^[:space:]\"${sq}\\\\]|${sq}[^${sq}]*${sq}|\"([^\"\\\\]|\\\\.)*\")+)"
  QW=()
  while [[ "$s" =~ $re ]]; do
    w=${BASH_REMATCH[1]}; s=${s:${#BASH_REMATCH[0]}}
    w=${w//[\"\'\\]/}; QW+=("$w")
  done
}

# ---------------------------------------------------------------- shared read-only argument checks
# Used by section 7 (gated operational scripts, D4) and by the code-reviewer allowlist (section 8).
# short_has WORD LETTERS: WORD is a short-option bundle (-x...) containing any of LETTERS.
short_has() { [[ "$1" == -[!-]* ]] && [[ "${1:1}" =~ [$2] ]]; }
SED_RE_PART='/([^/\\]|\\.)*/'
SED_ADDR="([0-9]+(~[0-9]+)?|\\\$|${SED_RE_PART}[IM]?)"
SED_ADDR2="([0-9]+|\\\$|${SED_RE_PART}[IM]?|[+~][0-9]+)"
SED_CMD="(${SED_ADDR}([[:space:]]*,[[:space:]]*${SED_ADDR2})?)?[[:space:]]*!?[[:space:]]*(p|=|l|q[0-9]*|Q[0-9]*)"
SED_SCRIPT="^[[:space:]]*${SED_CMD}([[:space:]]*;[[:space:]]*${SED_CMD})*[[:space:]]*;?[[:space:]]*$"
sed_script_ok() { [[ "$1" =~ $SED_SCRIPT ]]; }
# sed_args_ok ARGS...: the arguments after 'sed' form a print-only invocation (p, =, l, q, Q with
# line, $ or /regex/ addresses; no -i, -f, w, W, e, r). Sets SA_WHY on refusal.
sed_args_ok() {
  local a script_seen=0
  SA_WHY=""
  while (( $# )); do
    a=$1; shift
    case "$a" in
      -n|--quiet|--silent|-E|-r|--regexp-extended|-s|--separate|-z|--null-data|-u|--unbuffered|--posix|--debug|--sandbox) ;;
      -e|--expression)
        (( $# )) || { SA_WHY="sed $a needs a script."; return 1; }
        sed_script_ok "$1" || { SA_WHY="sed script '$1' is not print-only (allowed commands: p, =, l, q, Q with line, \$ or /regex/ addresses)."; return 1; }
        script_seen=1; shift ;;
      --expression=*)
        sed_script_ok "${a#--expression=}" || { SA_WHY="sed script '${a#--expression=}' is not print-only."; return 1; }
        script_seen=1 ;;
      --)
        if (( ! script_seen )) && (( $# )); then
          sed_script_ok "$1" || { SA_WHY="sed script '$1' is not print-only."; return 1; }
          script_seen=1
        fi
        set -- ;;
      -*)
        if [[ "$a" =~ ^-[nErszu]+$ ]]; then :
        elif [[ "$a" =~ ^-[nErszu]*e$ ]]; then
          (( $# )) || { SA_WHY="sed $a needs a script."; return 1; }
          sed_script_ok "$1" || { SA_WHY="sed script '$1' is not print-only."; return 1; }
          script_seen=1; shift
        elif [[ "$a" =~ ^-[nErszu]*e(.+)$ ]]; then
          sed_script_ok "${BASH_REMATCH[1]}" || { SA_WHY="sed script '${BASH_REMATCH[1]}' is not print-only."; return 1; }
          script_seen=1
        else
          SA_WHY="sed option '$a' is not allowed (-i/--in-place edit files, -f reads an uninspected script)."; return 1
        fi ;;
      *)
        if (( ! script_seen )); then
          sed_script_ok "$a" || { SA_WHY="sed script '$a' is not print-only (allowed commands: p, =, l, q, Q with line, \$ or /regex/ addresses)."; return 1; }
          script_seen=1
        fi ;;
    esac
  done
  (( script_seen )) || { SA_WHY="sed needs an explicit print-only script."; return 1; }
  return 0
}
# shellcheck_args_ok ARGS...: every option after 'shellcheck' is on the allowlist taken from
# 'shellcheck --help' (ShellCheck 0.11.0, observed 2026-11-10). No ShellCheck option executes the
# checked file or writes a file; the allowlist still fails closed on any option a later version adds.
# Options may appear anywhere (GetOpt permutes); a required argument may be attached or the next word.
# Sets SCK_WHY on refusal.
shellcheck_args_ok() {
  local a rest ch
  SCK_WHY=""
  while (( $# )); do
    a=$1; shift
    case "$a" in
      --) return 0 ;;
      --check-sourced|--external-sources|--norc|--list-optional|--help|--version|--color) ;;
      --color=auto|--color=always|--color=never) ;;
      --include=*|--exclude=*|--format=*|--enable=*|--source-path=*|--shell=*|--severity=*|--wiki-link-count=*|--rcfile=*|--extended-analysis=*) ;;
      --include|--exclude|--format|--enable|--source-path|--shell|--severity|--wiki-link-count|--rcfile|--extended-analysis)
        (( $# )) || { SCK_WHY="shellcheck $a needs an argument."; return 1; }
        shift ;;
      --*) SCK_WHY="shellcheck option '$a' is not on the guard's allowlist."; return 1 ;;
      -) ;;
      -?*)
        rest=${a:1}
        while [[ -n "$rest" ]]; do
          ch=${rest:0:1}; rest=${rest:1}
          case "$ch" in
            a|x|V) ;;
            C) rest="" ;;
            i|e|f|o|P|s|S|W)
              if [[ -z "$rest" ]]; then
                (( $# )) || { SCK_WHY="shellcheck -$ch needs an argument."; return 1; }
                shift
              fi
              rest="" ;;
            *) SCK_WHY="shellcheck option '-$ch' (in '$a') is not on the guard's allowlist."; return 1 ;;
          esac
        done ;;
    esac
  done
  return 0
}
# git_ro_args_ok ARGS...: the arguments after 'git' form a read-only subcommand with no global option
# other than -C DIR, -P or --no-pager, and no --output, --ext-diff or (for grep) -O/--open-files-in-pager.
git_ro_args_ok() {
  local -a A=("$@"); local j=0 a sub=""
  while (( j < ${#A[@]} )); do
    case "${A[$j]}" in
      -C) j=$((j + 2)) ;;
      --no-pager|-P) j=$((j + 1)) ;;
      -*) return 1 ;;
      *) sub=${A[$j]}; break ;;
    esac
  done
  [[ "$sub" =~ ^(status|diff|log|show|blame|ls-files|ls-tree|grep|shortlog|cat-file|rev-parse)$ ]] || return 1
  for a in "${A[@]:$((j + 1))}"; do
    if [[ ( "$a" == --ou* && ! "$a" =~ ^--output-indicator-(new|old|context)= ) || "$a" == --ext-diff ]]; then return 1; fi
    if [[ "$sub" == grep ]] && { short_has "$a" O || [[ "$a" == --op* ]]; }; then return 1; fi
  done
  return 0
}

# ---------------------------------------------------------------- gated operational scripts (D4)
# Phase 12 repair 05, human decision D4. The gated scripts are bound to their operator agents
# (gated_scripts_check, section 7). NON-EXECUTING uses are allowed for every actor:
#   - bash -n FILE... / sh -n FILE... (any option after -n stays refused, check_cmd_segment);
#   - shellcheck [allow-listed options] FILE...;
#   - read-only readers: cat, head, tail, wc, grep/egrep/fgrep, rg (no --pre, --hostname-bin), ls,
#     stat, file (no -C), sha256sum/sha1sum/sha512sum/md5sum, cmp, diff, test/[/[[, find (no exec,
#     delete or write action), sed with a print-only script, git status/diff/log/show/blame/ls-files/
#     ls-tree/grep/shortlog/cat-file/rev-parse (no --output, --ext-diff, grep -O).
# Every other use of a gated name is EXECUTION and is bound to the operator, exactly as before:
# direct invocation, bash/sh/source/. FILE, wrappers, xargs, find -exec, eval, a gated name in a
# stripped assignment or wrapper prefix (BASH_ENV=scripts/deploy.sh bash x), and any other command
# that names a gated script. A script is named by its basename in any word (with or without the
# scripts/ directory, so 'cd scripts && ./cleanup.sh' counts), or by an UNQUOTED glob whose basename
# matches it (scripts/clean*.sh, scripts/*.sh).
# Whole-command rule (gated_command_check): a command that names a gated script WITHOUT executing it
# (an inspection, a 'for' list, an assignment, echo/printf, or a non-executing command holding a
# matching glob) may combine it only with other non-executing commands and may not redirect output
# to a file, because a pipe (cat x | bash, ls x | xargs bash), a loop variable, an assignment, a
# command substitution or a copy could otherwise execute it.
GATED_NAMES='deploy rollback cleanup run-bounded-pipeline run-experiment archive-evidence'
GATED_QUOTE_BLIND=0   # set by check_flat while a dequoted variant is checked
GATED_LEGACY_RE='(^|[^A-Za-z0-9_-])scripts/(deploy|rollback|cleanup|run-bounded-pipeline|run-experiment|archive-evidence)\.sh'
# Commands that can run a file or a command named in their arguments. A glob naming a gated script in
# their arguments counts as execution.
GATED_RUNNERS_RE='^(bash|sh|zsh|dash|ksh|mksh|fish|csh|tcsh|busybox|source|\.|eval|exec|xargs|find|flock|script|watch|parallel|nohup|setsid|env|timeout|nice|sudo|doas|su|runuser|chroot|unshare|nsenter|perl|python|python2|python3|ruby|node|awk|gawk|mawk|nawk|make|git)$'
# deploy-engineer's only cleanup form (D4 b). The WHOLE tool-call command must match: no wrapper,
# assignment, separator, pipe, redirection, quote or other flag. The script keeps the LAST mode flag it
# parses, so '--dry-run --execute' would execute; extra flags are therefore never accepted.
CLEANUP_DRYRUN_RE='^(\./)?scripts/cleanup\.sh --env [a-z][a-z0-9-]{0,31} --dry-run( --var-file [A-Za-z0-9_][A-Za-z0-9_./-]*\.tfvars)*$'

# gated_lit_refs WORDS...: GR_LIT receives the gated names (space separated, may repeat) that a word
# names literally: its basename, or the basename after its last '=' or ':', after quote removal.
gated_lit_refs() {
  local w c b n
  GR_LIT=""
  for w in "$@"; do
    w=${w//\$\'/}; w=${w//\$\"/}; w=${w//[\"\'\\]/}
    [[ "$w" == *.sh* ]] || continue
    for c in "$w" "${w##*=}" "${w##*:}"; do
      while [[ "$c" == */ ]]; do c=${c%/}; done
      b=${c##*/}
      for n in $GATED_NAMES; do [[ "$b" == "$n.sh" ]] && GR_LIT+=" $n"; done
    done
  done
}
# gated_glob_word WORD: appends to GR_GLOB the gated names that WORD, used as a pathname pattern,
# matches by basename (or by the basename after its last '=' or ':'). Only a pattern that can reach
# the gated scripts' directory counts: its directory part is empty, or its last component is
# 'scripts', '.' or '..', or it holds a glob itself. So .claude/hooks/*.sh and scripts/lib/*.sh do
# not count, while scripts/*.sh, ./clean*, ../*.sh and s*/clean* do.
gated_glob_word() {
  local w=$1 c b n dir
  for c in "$w" "${w##*=}" "${w##*:}"; do
    while [[ "$c" == */ ]]; do c=${c%/}; done
    b=${c##*/}
    [[ -n "$b" && "$b" == *[\*\?\[]* ]] || continue
    if [[ "$c" == */* ]]; then
      dir=${c%/*}; dir=${dir##*/}
      [[ "$dir" == scripts || "$dir" == . || "$dir" == .. || "$dir" == '' || "${c%/*}" == *[\*\?\[]* ]] || continue
    fi
    for n in $GATED_NAMES; do
      # shellcheck disable=SC2053 # $b is deliberately used as a pattern
      [[ "$n.sh" == $b ]] && GR_GLOB+=" $n"
    done
  done
}
# gated_glob_refs TEXT: GR_GLOB receives the gated names matched by any word of TEXT that holds an
# UNQUOTED (and unescaped) glob character, so the shell would expand it. Quoted glob characters are
# kept in the pattern (conservative), but a word whose only glob characters are quoted is skipped:
# the shell does not expand grep -E '[a-z]*'.
gated_glob_refs() {
  local s=$1 i ch q="" w="" g=0 n=${#1}
  GR_GLOB=""
  [[ "$s" == *[\*\?\[]* ]] || return 0
  for ((i = 0; i <= n; i++)); do
    ch=${s:i:1}
    if [[ -n "$q" ]]; then
      if [[ "$q" == '"' && "$ch" == \\ ]]; then i=$((i + 1)); w+=${s:i:1}
      elif [[ "$ch" == "$q" ]]; then q=""
      else w+=$ch; fi
      continue
    fi
    case "$ch" in
      \'|\") q=$ch ;;
      \\) i=$((i + 1)); w+=${s:i:1} ;;
      ''|[[:space:]]) (( g )) && gated_glob_word "$w"; w=""; g=0 ;;
      \*|\?|\[) w+=$ch; g=1 ;;
      *) w+=$ch ;;
    esac
  done
}
# gated_inspect_ok WORDS...: WORDS (a normalised command) are one of the non-executing forms above.
gated_inspect_ok() {
  local c a; cmdword_norm "${1:-}"; c=$CWN; shift
  case "$c" in
    cat|head|tail|wc|grep|egrep|fgrep|ls|stat|sha256sum|sha1sum|sha512sum|md5sum|cmp|diff|test|'['|'[[') return 0 ;;
    file)
      for a in "$@"; do if short_has "$a" C || [[ "$a" == --com* ]]; then return 1; fi; done
      return 0 ;;
    rg)
      for a in "$@"; do if [[ "$a" =~ ^--pre($|=|-) || "$a" == --hostname-bin* ]]; then return 1; fi; done
      return 0 ;;
    find)
      for a in "$@"; do if [[ "$a" =~ ^-(delete|exec.*|ok.*|fls|fprint.*)$ ]]; then return 1; fi; done
      return 0 ;;
    sed) sed_args_ok "$@" ;;
    shellcheck) shellcheck_args_ok "$@" ;;
    bash|sh)
      [[ "${1:-}" == -n ]] || return 1
      shift
      for a in "$@"; do if [[ "$a" == -* || "$a" == +* ]]; then return 1; fi; done
      return 0 ;;
    git) git_ro_args_ok "$@" ;;
    *) return 1 ;;
  esac
}
# gated_inert_ok WORDS...: further commands that cannot execute a file, a command or their input and
# that may appear next to a non-executing use of a gated script (cd, echo, sort without -o or a
# compress program, uniq with at most one operand, ...).
gated_inert_ok() {
  local c a n=0; cmdword_norm "${1:-}"; c=$CWN; shift
  case "$c" in
    cd|pwd|echo|true|false|:|done|fi|exit|cut|tr|nl|basename|dirname|realpath|column|jq) return 0 ;;
    printf) [[ "${1:-}" != -v* ]] ;;
    sort)
      for a in "$@"; do if short_has "$a" o || [[ "$a" == --o* || "$a" == --co* ]]; then return 1; fi; done
      return 0 ;;
    uniq)
      for a in "$@"; do [[ "$a" == -* ]] || n=$((n + 1)); done
      (( n <= 1 )) ;;
    *) return 1 ;;
  esac
}
# gated_classify RAW_SEGMENT: classifies one segment for the gated-script rules.
#   GS_CLASS: NONE (no command), RUN (executes or otherwise uses a gated script; bound to the operator),
#             INSPECT (a non-executing form naming a gated script), FOR (a for/select list naming one),
#             ASSIGN (an assignment-only segment naming one), OTHERREF (echo/printf or a non-runner
#             command that names one only through a glob), INERT (no gated name; non-executing),
#             OTHER (no gated name; anything else).
#   GS_RUN: the gated names a RUN segment is bound to. GS_SEG: the normalised segment.
gated_classify() {
  local raw=$1 seg pre rest lit glob prefs="" direct c0 c0n
  local -a W=() PW=()
  GS_CLASS=NONE; GS_RUN=""
  normalize_segment "$raw"; seg=$NSEG; pre=$NSEG_PREFIX; rest=${NSEG_ORIG:${#pre}}
  GS_SEG=$seg
  read -r -a W <<<"$seg"
  gated_lit_refs "${W[@]+"${W[@]}"}"; lit=$GR_LIT
  [[ "$seg" =~ $GATED_LEGACY_RE ]] && lit+=" ${BASH_REMATCH[2]}"
  GR_GLOB=""; (( GATED_QUOTE_BLIND )) || gated_glob_refs "$rest"; glob=$GR_GLOB
  # find matches its own name patterns, quoted or not (find scripts -name '*.sh' | xargs bash).
  cmdword_norm "${W[0]:-}"
  if [[ "$CWN" == find ]]; then
    local k
    for ((k = 1; k + 1 < ${#W[@]}; k++)); do
      if [[ "${W[$k]}" =~ ^-(name|iname|path|ipath|wholename|iwholename)$ ]]; then
        GR_GLOB=""; gated_glob_word "${W[$((k + 1))]//\\/}"; glob+=$GR_GLOB
      fi
    done
  fi
  if [[ -n "$pre" ]]; then
    read -r -a PW <<<"$pre"
    gated_lit_refs "${PW[@]+"${PW[@]}"}"; prefs=$GR_LIT
    GR_GLOB=""; (( GATED_QUOTE_BLIND )) || gated_glob_refs "$pre"; prefs+=$GR_GLOB
    [[ "$pre" =~ $GATED_LEGACY_RE ]] && prefs+=" ${BASH_REMATCH[2]}"
  fi
  if [[ -z "$seg" ]]; then
    [[ -n "$prefs" ]] && GS_CLASS=ASSIGN
    return 0
  fi
  c0=${W[0]}; cmdword_norm "$c0"; c0n=$CWN
  # A gated name in a stripped assignment or wrapper word can make the command run it (BASH_ENV,
  # ENV, a wrapper argument), so it is bound to the operator whatever the command is.
  if [[ -n "$prefs" ]]; then GS_CLASS=RUN; GS_RUN="$prefs$lit$glob"; return 0; fi
  # Direct invocation: the command word itself names a gated script, literally or as a glob.
  gated_lit_refs "$c0"; direct=$GR_LIT
  GR_GLOB=""; [[ "$c0" == *[\*\?\[]* ]] && gated_glob_word "${c0//[\"\'\\]/}"; direct+=$GR_GLOB
  if [[ -n "$direct" ]]; then GS_CLASS=RUN; GS_RUN="$direct$lit$glob"; return 0; fi
  if [[ "$c0n" == for || "$c0n" == select ]]; then
    if [[ -n "$lit$glob" ]]; then GS_CLASS=FOR; else GS_CLASS=INERT; fi
    return 0
  fi
  if gated_inspect_ok "${W[@]}"; then
    if [[ -n "$lit$glob" ]]; then GS_CLASS=INSPECT; else GS_CLASS=INERT; fi
    return 0
  fi
  if [[ -n "$lit$glob" ]]; then
    if [[ "$c0n" == echo || "$c0n" == printf ]]; then GS_CLASS=OTHERREF
    elif [[ "$c0n" =~ $GATED_RUNNERS_RE ]]; then GS_CLASS=RUN; GS_RUN="$lit$glob"
    elif [[ -n "$lit" ]]; then GS_CLASS=RUN; GS_RUN=$lit
    else GS_CLASS=OTHERREF; fi
    return 0
  fi
  if gated_inert_ok "${W[@]}"; then GS_CLASS=INERT; else GS_CLASS=OTHER; fi
}
# gated_cleanup_dryrun_ok: the whole tool-call command is deploy-engineer's cleanup dry-run form.
gated_cleanup_dryrun_ok() {
  local c=$CMD
  c=${c#"${c%%[![:space:]]*}"}; c=${c%"${c##*[![:space:]]}"}
  [[ "$c" =~ $CLEANUP_DRYRUN_RE ]] || return 1
  [[ "$c" =~ (^|[[:space:]/])\.\.(/|[[:space:]]|$) ]] && return 1
  return 0
}

# ---------------------------------------------------------------- shared rule patterns
# Defined once, used by floor_checks (sections 1, 4, 5) on shell text and by section 4b on aws-mcp
# input, so the AWS CLI and the aws-mcp server are judged by the same policy.
CRED_CMD_RE='\bgh[[:space:]]+auth[[:space:]]+token\b|\bgit[[:space:]]+credential\b|\bgit[[:space:]]+config\b[^;&|]*credential|\baws[[:space:]]+configure[[:space:]]+(get|set|export-credentials|import)\b'
DB_STMT_RE='\.drop\(\)|\bDROP[[:space:]]+(ALL|GRAPH|SILENT|DEFAULT|NAMED|TABLE|DATABASE)\b|\bCLEAR[[:space:]]+(ALL|GRAPH|DEFAULT|NAMED)\b|initiateDatabaseReset|performDatabaseReset|DeleteRequest|\bTRUNCATE[[:space:]]+TABLE\b'
db_stmt_block() {
  sc_block "Destructive graph or database statement denied (Neptune drop()/reset, SPARQL DROP/CLEAR, SQL DROP/TRUNCATE, DynamoDB DeleteRequest)." \
    "Destructive data repair requires the human architect; incident-responder escalates instead of repairing."
}
AWS_DESTRUCTIVE='\baws\b.*([[:space:]]s3[[:space:]]+(rb|rm|mv|mb|presign)\b|--delete\b|\b(delete|terminate|remove|deregister|disassociate|detach|revoke|cancel|stop|disable)-[a-z0-9-]+\b|\b(purge-queue|schedule-key-deletion|batch-delete-[a-z-]+|modify-instance-(groups|fleet)|add-instance-(groups|fleet)|put-managed-scaling-policy|set-termination-protection|update-service|set-desired-capacity|update-auto-scaling-group|put-scaling-policy|register-scalable-target|update-table|run-job-flow|add-job-flow-steps|start-execution|put-bucket-policy|put-public-access-block|put-bucket-acl|put-object-acl|create-access-key|update-assume-role-policy|get-secret-value|get-login-password|get-session-token|get-authorization-token|failover-db-cluster|modify-db-cluster|modify-db-instance|reset-db-cluster-parameter-group|put-vectors|put-item|batch-write-item|update-item|transact-write-items|put-object|copy-object|restore-[a-z-]+)\b)'
# aws_destructive_block [LABEL]: LABEL names the call_boto3 operation when section 4b refuses it.
aws_destructive_block() {
  sc_block "Destructive or mutating AWS operation denied${1:+ ($1)} (S3 bucket/object deletion or writes, recursive S3 deletion, DynamoDB tables/items, Neptune clusters, S3 Vectors buckets/indexes/vectors, ECR repositories/images, KMS key deletion/disable, EMR termination or scale changes, ECS scale changes, IAM/policy changes, secret or credential retrieval)." \
    "Agents get read-only AWS inspection only (describe-*, list-*, get-* except credentials, s3 ls, query/scan reads)." \
    "Cloud changes go through reviewed Terraform plus source-controlled scripts executed by deploy-engineer after human approval; cleanup is run by the human architect."
}
# S3 Vectors data destruction (Phase 17 W2). An explicit rule for the vector-index category, with its
# own message. It is checked immediately before AWS_DESTRUCTIVE wherever AWS_DESTRUCTIVE is checked:
# shell text (section 4, on the raw text and on every quote-aware and dequoted rewrite), aws-mcp text
# rules, and every call_boto3 operation translated to 'aws s3vectors <kebab-op>' (section 4b), so
# DeleteIndex, DeleteVectorBucket, DeleteVectors and DeleteVectorBucketPolicy are covered there too.
# Every match is also matched by the generic delete-* rule in AWS_DESTRUCTIVE, which is kept
# unchanged; this rule only names the policy and route more precisely, and adds no new block.
AWS_S3VECTORS_DESTRUCTIVE='\baws\b.*\bs3vectors\b.*\bdelete-(index|vectors|vector-bucket|vector-bucket-policy)\b'
# s3vectors_destructive_block [LABEL]: LABEL names the call_boto3 operation when section 4b refuses it.
s3vectors_destructive_block() {
  sc_block "S3 Vectors deletion denied${1:+ ($1)}: data destruction. S3 Vectors indexes, vector buckets, vector bucket policies and vectors are never deleted by an agent (s3vectors delete-index, delete-vector-bucket, delete-vector-bucket-policy, delete-vectors)." \
    "Report the exact resources (vector bucket, index, vector keys) and the impact to the human architect and stop." \
    "Deletion happens only through reviewed Terraform or the human-run cleanup (scripts/cleanup.sh is executed by the human architect)."
}
# check_aws_segment SEGMENT: the AWS inspection-only allowlist, keyed on 'aws SERVICE OPERATION'.
# Section 7 calls it on every shell segment; section 4b calls it on a synthetic 'aws SERVICE
# operation-name' line for every call_boto3 operation (AWS_OP_LABEL then names the real call).
# The credential and URL rules apply to get-/batch-get- operations whose hyphen-separated words
# include credentials, tokens, a password, a secret value, or a URL (2026-11-08: a superset of the
# previous list, which missed get-credentials, get-cluster-credentials-with-iam, get-password-data,
# get-download-url-for-layer and get-*-embed-url). --with-decryption is refused on every
# get-parameter* operation (previously only get-parameter and get-parameters).
check_aws_segment() {
  local s=$1 w=() i=0 svc="" op="" pos=()
  read -r -a w <<<"$s"
  cmdword_norm "${w[0]:-}"; [[ "$CWN" == aws ]] || return 0
  i=1
  while (( i < ${#w[@]} )); do
    case "${w[$i]}" in
      --profile|--region|--output|--endpoint-url|--query|--cli-read-timeout|--cli-connect-timeout|--color|--ca-bundle|--cli-binary-format)
        i=$((i + 2)); continue ;;
      --*) i=$((i + 1)); continue ;;
    esac
    if [[ -z "$svc" ]]; then svc=${w[$i]}
    elif [[ -z "$op" ]]; then op=${w[$i]}
    else pos+=("${w[$i]}")
    fi
    i=$((i + 1))
  done
  [[ -z "$svc" || "$svc" == help ]] && return 0
  local label=${AWS_OP_LABEL:-"aws $svc $op"}
  if [[ "$svc" == s3 ]]; then
    case "$op" in
      ls|help|"") return 0 ;;
      cp|sync)
        local last=""
        if (( ${#pos[@]} > 0 )); then last=${pos[${#pos[@]}-1]}; fi
        if [[ -n "$last" && "$last" != s3://* ]]; then return 0; fi ;;
    esac
    sc_block "aws s3 $op writes to or removes from S3 and is denied for agent tool calls." \
      "Allowed: aws s3 ls, and aws s3 cp/sync from S3 to a local path. Uploads run inside approved scripts."
  fi
  if [[ "$svc" == configure && "$op" =~ ^(list|list-profiles)$ ]]; then return 0; fi
  if [[ "$svc" == logs && "$op" =~ ^(start-query|tail)$ ]]; then return 0; fi
  if [[ "$op" =~ ^(batch-)?get-(.*-)?(credentials?|tokens?|password|secret-values?)(-.*)?$ ]]; then
    sc_block "$label returns credentials, tokens, passwords or secret material and is denied."
  fi
  if [[ "$op" =~ ^(batch-)?get-(.*-)?(url|urls|presigned|signed)(-.*)?$ ]]; then
    sc_block "$label returns a pre-signed, download or embed URL, which grants access without credentials, and is denied." \
      "Inspect the resource's metadata with describe-*/list-* operations instead."
  fi
  if [[ "$op" =~ ^get-parameter ]] && [[ "$s" =~ --with-decryption ]]; then
    sc_block "$label with decryption returns secret material and is denied."
  fi
  if [[ "$op" =~ ^(describe-|list-|get-|head-|batch-get-|query-|search-|lookup-|filter-).* || "$op" =~ ^(query|scan|wait|help)$ ]]; then
    return 0
  fi
  sc_block "$label is not a read-only inspection operation and is denied for agent tool calls." \
    "Read-only verbs allowed: describe-*, list-*, get-* (no credentials), head-*, batch-get-*, query, scan, query-*, search-*, lookup-*, filter-*, wait, s3 ls." \
    "Mutations go through reviewed Terraform and approved scripts with a human gate."
}

# ---------------------------------------------------------------- 4b. aws-mcp server tools
# The aws-mcp server (mcp-proxy-for-aws in front of the AWS-hosted AWS MCP Server) runs Python in an
# AWS-hosted sandbox through aws___run_script, where call_boto3(...) can call ANY AWS API with the
# caller's credentials. The guard checks the script TEXT (a Python parse, nothing is executed); it
# does not model Python semantics. Read-only IAM on the profile named by
# SCHOLARCHAIN_AWS_READONLY_PROFILE is the backstop. Residuals: docs/agents.md section 7.
#   - Actors: orchestrator, infra-engineer, deploy-engineer, incident-responder (agent tool fences
#     narrow this further). Any other actor is refused.
#   - aws___get_presigned_url is refused for every actor (S3 upload/download URLs: a write and
#     exfiltration path). Per-call profile switching (an aws_profile input field) is refused.
#   - aws___get_tasks is allowed: it polls long-running tasks that an already-checked run_script
#     started and starts no AWS call itself. Input that names a cancel/stop/kill/delete/terminate/
#     abort action, or carries code, is refused.
#   - Reference tools (search/read documentation, retrieve_skill, list_regions,
#     get_regional_availability) are allowed; they return public reference data.
#   - Any other aws-mcp tool name is refused (fail closed), so a tool the remote server adds later
#     is not usable until a ratified change names it.
#   - aws___run_script: the input must hold only 'code'. The code goes through the shared text rules
#     (secret paths, credential commands, AWS_DESTRUCTIVE, database statements) and then through the
#     Python checker below. Every call_boto3 operation it reports is translated to a synthetic
#     'aws SERVICE operation-name' line (boto3 's3' is the CLI's 's3api') and judged by
#     AWS_DESTRUCTIVE and check_aws_segment, exactly like a CLI command. 'WithDecryption' anywhere in
#     the code counts as --with-decryption.
AWS_MCP_ACTORS='^(orchestrator|infra-engineer|deploy-engineer|incident-responder)$'
AWS_MCP_REFERENCE_TOOLS='^aws___(search_documentation|read_documentation|retrieve_skill|list_regions|get_regional_availability)$'
# The Python checker. It reads the code on stdin, parses it with ast (never compiles or runs it),
# and prints 'OP <service> <Operation> <operation-name>' per call_boto3 call, or 'REFUSE <reason>'
# with exit 3. It refuses: unparsable code, more than 20000 characters or 20000 AST nodes; a
# call_boto3 reference that is not the direct callee of a call; positional, starred, ** or unknown
# keyword arguments; a service_name or operation_name that is not a plain string literal of the
# expected shape (f-strings, concatenation, variables, calls are not literals); any name on the deny
# list (exec, eval, compile, __import__, getattr, setattr, delattr, globals, locals, vars, open,
# importlib, boto3, botocore, aws_mcp, os, sys, subprocess, ...); any name that the script neither
# binds nor finds among a small set of safe builtins (a free name could be another object the
# sandbox provides); an import outside a small set of pure-data standard modules; any attribute
# that starts with '_'; any dunder in a name or string (format-string attribute traversal); any
# 'presign' or 'signed_url' in a name, attribute or string; global, nonlocal and class definitions.
read -r -d '' AWSMCP_PY <<'PY'
import ast, re, sys

MAX_CHARS = 20000
MAX_NODES = 20000
SAFE_BUILTINS = {
    "print", "len", "range", "enumerate", "zip", "sorted", "reversed", "min", "max", "sum", "any",
    "all", "abs", "round", "str", "int", "float", "bool", "list", "dict", "set", "tuple",
    "frozenset", "isinstance", "map", "filter", "repr", "format", "divmod", "iter", "next",
    "Exception", "ValueError", "KeyError", "TypeError", "IndexError", "LookupError",
    "RuntimeError", "StopIteration", "ZeroDivisionError",
}
IMPORT_OK = {"json", "datetime", "re", "math", "collections", "itertools", "statistics",
             "decimal", "string", "textwrap", "pprint", "time"}
DENY_NAMES = {
    "exec", "eval", "compile", "__import__", "getattr", "setattr", "delattr", "hasattr",
    "globals", "locals", "vars", "dir", "open", "breakpoint", "input", "help", "memoryview",
    "type", "object", "super", "classmethod", "staticmethod", "property", "exit", "quit",
    "importlib", "builtins", "boto3", "botocore", "aws_mcp", "os", "sys", "subprocess", "socket",
    "shutil", "pathlib", "ctypes", "pickle", "marshal", "asyncio", "threading", "multiprocessing",
    "inspect", "functools", "operator", "urllib", "http", "requests", "httpx",
}
CALL = "call_boto3"
CALL_KW_OK = {"service_name", "operation_name", "region_name", "params"}
SVC_RE = re.compile(r"[a-z0-9][a-z0-9-]{0,62}")
OP_RE = re.compile(r"[A-Z][A-Za-z0-9]{0,127}")


def refuse(msg):
    sys.stdout.write("REFUSE " + msg + "\n")
    sys.exit(3)


def kebab(name):
    s = re.sub(r"(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])", "-", name)
    return s.lower()


try:
    src = sys.stdin.buffer.read().decode("utf-8", "strict")
except Exception:
    refuse("the code is not valid UTF-8")
if len(src) > MAX_CHARS:
    refuse("the code is longer than %d characters" % MAX_CHARS)
if "\x00" in src:
    refuse("the code contains a NUL character")
try:
    tree = ast.parse(src, "<aws___run_script>", "exec")
except Exception as e:
    refuse("the code does not parse as Python (%s)" % type(e).__name__)

nodes = []
try:
    for n in ast.walk(tree):
        nodes.append(n)
        if len(nodes) > MAX_NODES:
            refuse("the code has more than %d syntax nodes" % MAX_NODES)
except RecursionError:
    refuse("the code is nested too deeply to check")

ops = []
callee_ids = set()
for n in nodes:
    if isinstance(n, ast.Call) and isinstance(n.func, ast.Name) and n.func.id == CALL:
        callee_ids.add(id(n.func))
        if n.args:
            refuse("call_boto3 must be called with keyword arguments only")
        kws = {}
        for kw in n.keywords:
            if kw.arg is None:
                refuse("call_boto3 must not receive ** keyword expansion")
            if kw.arg not in CALL_KW_OK:
                refuse("call_boto3 keyword '%s' is not one of %s" % (kw.arg, sorted(CALL_KW_OK)))
            kws[kw.arg] = kw.value
        svc = kws.get("service_name")
        op = kws.get("operation_name")
        for key, val, rx in (("service_name", svc, SVC_RE), ("operation_name", op, OP_RE)):
            if not (isinstance(val, ast.Constant) and type(val.value) is str):
                refuse("call_boto3 %s must be a plain string literal (no variable, f-string, "
                       "concatenation or call)" % key)
            if not rx.fullmatch(val.value):
                refuse("call_boto3 %s '%s' does not have the expected shape" % (key, val.value[:80]))
        ops.append((svc.value, op.value))

bound = set()


def bind(name, what):
    if name is None:
        return
    if name == CALL or name in DENY_NAMES or name.startswith("__"):
        refuse("the script binds the name '%s' (%s), which is refused" % (name, what))
    bound.add(name)


for n in nodes:
    if isinstance(n, (ast.Global, ast.Nonlocal)):
        refuse("global and nonlocal statements are refused")
    if isinstance(n, ast.ClassDef):
        refuse("class definitions are refused")
    if isinstance(n, (ast.Import, ast.ImportFrom)):
        if isinstance(n, ast.ImportFrom):
            if n.level or n.module not in IMPORT_OK:
                refuse("import from '%s' is outside the allowed modules %s" % (n.module, sorted(IMPORT_OK)))
            for a in n.names:
                if a.name == "*" or a.name.startswith("_"):
                    refuse("import of '%s' from '%s' is refused" % (a.name, n.module))
                bind(a.asname or a.name, "import")
        else:
            for a in n.names:
                if a.name not in IMPORT_OK:
                    refuse("import of '%s' is outside the allowed modules %s" % (a.name, sorted(IMPORT_OK)))
                bind(a.asname or a.name, "import")
    elif isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef)):
        bind(n.name, "function")
    elif isinstance(n, ast.arg):
        bind(n.arg, "argument")
    elif isinstance(n, ast.ExceptHandler):
        bind(n.name, "exception")
    elif isinstance(n, (ast.MatchAs, ast.MatchStar)):
        bind(n.name, "match")
    elif isinstance(n, ast.MatchMapping):
        bind(n.rest, "match")
    elif isinstance(n, ast.Name) and not isinstance(n.ctx, ast.Load):
        bind(n.id, "assignment")

for n in nodes:
    if isinstance(n, ast.Name):
        if n.id == CALL:
            if id(n) not in callee_ids:
                refuse("call_boto3 is referenced other than as the direct callee of a call "
                       "(aliasing, passing or wrapping it is refused)")
            continue
        if n.id in DENY_NAMES or n.id.startswith("__"):
            refuse("the name '%s' is refused" % n.id)
        if "presign" in n.id.lower() or "signed_url" in n.id.lower():
            refuse("pre-signed URL handling ('%s') is refused" % n.id)
        if isinstance(n.ctx, ast.Load) and n.id not in bound and n.id not in SAFE_BUILTINS:
            refuse("the name '%s' is neither defined by the script nor a safe builtin" % n.id)
    elif isinstance(n, ast.Attribute):
        a = n.attr
        if a.startswith("_") or a == CALL:
            refuse("the attribute '%s' is refused" % a)
        if "presign" in a.lower() or "signed_url" in a.lower():
            refuse("pre-signed URL handling ('%s') is refused" % a)
    elif isinstance(n, ast.Constant) and isinstance(n.value, (str, bytes)):
        v = n.value if isinstance(n.value, str) else n.value.decode("latin-1")
        if CALL in v:
            refuse("a string names call_boto3")
        if "__" in v:
            refuse("a string contains a dunder ('__'), which format strings can use to reach internals")
        if "presign" in v.lower() or "signed_url" in v.lower():
            refuse("a string mentions pre-signed URLs")

for svc, op in ops:
    sys.stdout.write("OP %s %s %s\n" % (svc, op, kebab(op)))
PY

# aws_mcp_input_keys: the keys of tool_input, one per line, or __notobject__.
aws_mcp_input_keys() {
  case "$(sc_json_parser)" in
    jq) printf '%s' "$INPUT" | jq -r '.tool_input // {} | if type == "object" then keys[] else "__notobject__" end' 2>/dev/null || echo __notobject__ ;;
    *) printf '%s' "$INPUT" | python3 -I -c '
import json, sys
try:
    d = json.load(sys.stdin).get("tool_input") or {}
except Exception:
    d = None
if isinstance(d, dict):
    sys.stdout.write("".join(k + "\n" for k in d))
else:
    sys.stdout.write("__notobject__\n")
' ;;
  esac
}
# aws_mcp_text_rules TEXT: the shell floor rules that apply to any text (secret paths, credential
# commands, destructive AWS CLI verbs, destructive database statements).
aws_mcp_text_rules() {
  local t=$1
  if matches "$SECRET_RE" "$t"; then secret_block "$(printf '%s' "$t" | head -c 200)"; fi
  if matches "$CRED_CMD_RE" "$t"; then sc_block "Credential retrieval commands are denied."; fi
  if matches "$AWS_S3VECTORS_DESTRUCTIVE" "$t"; then s3vectors_destructive_block; fi
  if matches "$AWS_DESTRUCTIVE" "$t"; then aws_destructive_block; fi
  if imatches "$DB_STMT_RE" "$t"; then db_stmt_block; fi
}
aws_mcp_check() {
  local tool=$AWS_MCP_TOOL keys k text code out rc tag svc op kname line
  [[ "$ACTOR" =~ $AWS_MCP_ACTORS ]] || sc_block "aws-mcp tools are fenced to the orchestrator, infra-engineer, deploy-engineer and incident-responder. Actor: $ACTOR." \
    "Return STATUS: BLOCKED-ON naming one of those owners for the cloud inspection you need."
  if [[ "$tool" == aws___get_presigned_url ]]; then
    sc_block "aws___get_presigned_url mints S3 upload and download URLs (a write and exfiltration path) and is denied for every actor." \
      "Inspect S3 with read-only operations (ListObjectsV2, HeadObject). Uploads run only inside approved scripts."
  fi
  keys=$(aws_mcp_input_keys)
  [[ "$keys" == *__notobject__* ]] && sc_block "aws-mcp tool input is not a JSON object, so the guard cannot check it. Refused (fail closed)."
  if grep -qx 'aws_profile' <<<"$keys"; then
    sc_block "Per-call AWS profile switching (aws_profile) is refused. aws-mcp runs only with the read-only profile named by SCHOLARCHAIN_AWS_READONLY_PROFILE." \
      "Omit aws_profile."
  fi
  case "$tool" in
    aws___run_script) ;;
    aws___get_tasks)
      grep -qx 'code' <<<"$keys" && sc_block "aws___get_tasks input carries code; only aws___run_script runs code. Refused (fail closed)."
      text=$(sc_json_get "$INPUT" tool_input)
      if imatches '(cancel|abort|terminate|delete|stop|kill)' "$text"; then
        sc_block "aws___get_tasks input names a cancel, stop, kill, delete, terminate or abort action; the guard allows it only for polling. Refused (fail closed)."
      fi
      aws_mcp_text_rules "$text"
      exit 0 ;;
    *)
      [[ "$tool" =~ $AWS_MCP_REFERENCE_TOOLS ]] && exit 0
      sc_block "The aws-mcp tool '$tool' is not on the guard's tool allowlist (run_script, get_tasks, and the documentation, skill and Region reference tools). Refused (fail closed)." \
        "A new aws-mcp tool needs a ratified constitutional change (factory-engineer)." ;;
  esac
  while IFS= read -r k; do
    [[ -z "$k" || "$k" == code ]] && continue
    sc_block "aws___run_script input field '$k' is not checked by the guard (only 'code' is). Refused (fail closed)."
  done <<<"$keys"
  code=$(sc_json_get "$INPUT" tool_input.code)
  [[ -n "${code//[[:space:]]/}" ]] || sc_block "aws___run_script has no code for the guard to check. Refused (fail closed)."
  command -v python3 >/dev/null 2>&1 || sc_block "python3 is required to check aws___run_script code and is not available. Refused (fail closed)."
  aws_mcp_text_rules "$code"
  budget_check
  out=$(printf '%s' "$code" | timeout 10 python3 -I -S -c "$AWSMCP_PY" 2>/dev/null); rc=$?
  if (( rc == 3 )) && [[ "$out" == REFUSE\ * ]]; then
    sc_block "aws___run_script refused: ${out#REFUSE }." \
      "Write each AWS call as: await call_boto3(service_name=\"ec2\", operation_name=\"DescribeVpcs\", region_name=\"us-east-1\", params={...}) with literal names and a read-only operation." \
      "The aws_mcp helper module, dynamic names, imports beyond pure-data standard modules, and pre-signed URLs are refused."
  elif (( rc != 0 )); then
    sc_block "aws___run_script code could not be checked (checker exit $rc; 124 means the 10 s limit). Refused (fail closed)." \
      "Shorten the script and use only literal call_boto3 calls."
  fi
  while read -r tag svc op kname; do
    [[ "$tag" == OP ]] || continue
    line="aws $svc $kname"
    [[ "$svc" == s3 ]] && line="aws s3api $kname"
    if [[ "$kname" == get-parameter* ]] && imatches 'WithDecryption' "$code"; then line+=" --with-decryption"; fi
    AWS_OP_LABEL="call_boto3 $svc $op"
    if matches "$AWS_S3VECTORS_DESTRUCTIVE" "$line"; then s3vectors_destructive_block "$AWS_OP_LABEL"; fi
    if matches "$AWS_DESTRUCTIVE" "$line"; then aws_destructive_block "$AWS_OP_LABEL"; fi
    check_aws_segment "$line"
  done <<<"$out"
  AWS_OP_LABEL=""
}
if [[ -n "$AWS_MCP_TOOL" ]]; then
  aws_mcp_check
  exit 0
fi

# Sections 1-7 apply to every actor. floor_checks FLATTENED runs them on one flattening of the
# command; it is called on FLAT and then on each quote-aware rewrite that differs from FLAT.
# The body below is deliberately not re-indented, to keep the rules diffable.
floor_checks() {
FLAT=$1
# Variant without harmless redirections, used for write detection.
NOREDIR=$(printf '%s' "$FLAT" | sed -E 's#[0-9]*>>?[[:space:]]*/dev/null##g; s#[0-9]*>&[0-9]##g; s#&>[[:space:]]*/dev/null##g')

# Naive segments: split on ; && || | & newline ( ) $( and backticks, ignoring quotes (over-splits).
# A lone & (background) is a separator; the redirection forms >& <& &> are protected first.
SEGMENTS=$(printf '%s' "$FLAT" | sed -E 's/([<>])&/\1__SCAMP__/g; s/&>/__SCAMP__>/g; s/\$\(/\n/g; s/(&&|\|\||;|\||&|`|\(|\))/\n/g; s/__SCAMP__/\&/g')

# ---------------------------------------------------------------- 1. secrets in commands
if matches "$SECRET_RE" "$FLAT"; then
  secret_block "$(printf '%s' "$CMD" | head -c 200)"
fi
if matches '(^|[;&|[:space:]])(printenv|export[[:space:]]+-p|declare[[:space:]]+-x)([[:space:]]|$)|(^|[;&|][[:space:]]*)env[[:space:]]*($|[;&|])|/proc/[^[:space:]]*/environ' "$FLAT"; then
  sc_block "Dumping the process environment is denied because it can expose credentials." \
    "Check a specific non-secret variable instead, e.g. test -n \"\${AWS_REGION:-}\" && echo set."
fi
if matches '\$\{?[A-Z0-9_]*(SECRET|TOKEN|PASSWORD|PASSWD|PRIVATE_KEY|ACCESS_KEY)[A-Z0-9_]*' "$FLAT"; then
  sc_block "The command expands a secret-like environment variable." \
    "Never print or pass secret values in agent commands; approved scripts read them from Secrets Manager."
fi
if matches '\bjq\b[^;&|]*(\$ENV\b|(^|[^A-Za-z0-9_.$])env\b)' "$FLAT"; then
  sc_block "jq's env / \$ENV dumps the process environment, which can expose credentials." \
    "Query a specific non-secret value instead."
fi
if matches "$CRED_CMD_RE" "$FLAT"; then
  sc_block "Credential retrieval commands are denied."
fi

# ---------------------------------------------------------------- 2. terraform
TF='\b(terraform|tofu|terragrunt)\b'
if matches "${TF}[^;&|]*[[:space:]](apply|destroy|import|taint|untaint|force-unlock)([[:space:]\"']|$)" "$FLAT" \
   || matches "${TF}[^;&|]*[[:space:]]-auto-approve" "$FLAT" \
   || matches "${TF}[^;&|]*[[:space:]]state[[:space:]]+(rm|mv|push|pull|replace-provider)" "$FLAT" \
   || matches "${TF}[^;&|]*[[:space:]]workspace[[:space:]]+delete" "$FLAT"; then
  sc_block "Terraform apply/destroy/import/taint/state mutation is denied for all agent tool calls." \
    "infra-engineer may run: terraform fmt -check, terraform validate, terraform init, scripts/plan.sh (plan only)." \
    "Apply happens only through the human-approved deployment path (scripts/deploy.sh run by deploy-engineer after the human signs the plan checksum)."
fi
if matches "${TF}[^;&|]*[[:space:]]show([[:space:]]+-[A-Za-z-]+)*[[:space:]]*($|[;&|])" "$FLAT"; then
  sc_block "terraform show without a plan file prints Terraform state, which can contain secrets." \
    "Use: terraform show -json <planfile> or the plan summary written by scripts/plan.sh."
fi

# ---------------------------------------------------------------- 3. git
GIT='\bgit\b'
if matches "${GIT}[^;&|]*[[:space:]]push\b[^;&|]*([[:space:]](--force|--force-with-lease|--force-if-includes|--mirror|--delete|--prune)\b|[[:space:]]-[A-Za-z]*f[A-Za-z]*\b|[[:space:]]\+[^[:space:]]+|[[:space:]]:[^[:space:]]+)" "$FLAT"; then
  sc_block "Force push, mirror push, and remote ref deletion are denied." \
    "History is never rewritten on shared branches. The human architect pushes accepted phases."
fi
if matches "${GIT}[^;&|]*[[:space:]](reset[^;&|]*--hard|clean[^;&|]*[[:space:]]-[A-Za-z]*f|branch[^;&|]*[[:space:]]-D\b|filter-branch|filter-repo|reflog[[:space:]]+(expire|delete)|update-ref[[:space:]]+-d|gc[^;&|]*--prune|stash[[:space:]]+(drop|clear))" "$FLAT"; then
  sc_block "History- or work-destroying git operation denied (reset --hard, clean -f, branch -D, filter-branch/repo, reflog expire, update-ref -d, gc --prune, stash drop/clear)." \
    "Uncommitted work may belong to other agents or the human. Return BLOCKED-ON instead."
fi

# ---------------------------------------------------------------- 4. AWS destructive / mutating
# AWS_DESTRUCTIVE and check_aws_segment are defined above floor_checks, because section 4b (aws-mcp)
# applies the same policy to call_boto3 operations. The S3 Vectors rule runs first so that its
# specific message names the data-destruction policy; the generic rule below still applies.
if matches "$AWS_S3VECTORS_DESTRUCTIVE" "$FLAT"; then
  s3vectors_destructive_block
fi
if matches "$AWS_DESTRUCTIVE" "$FLAT"; then
  aws_destructive_block
fi

# ---------------------------------------------------------------- 5. databases, containers, hosts
if imatches "$DB_STMT_RE" "$FLAT"; then
  db_stmt_block
fi
if matches '\bdocker[[:space:]]+push\b|\bkubectl[[:space:]]+delete\b|\bsudo\b|\bmkfs(\.|[[:space:]])|\bdd\b[^;&|]*of=/dev/|(curl|wget)\b[^;&|]*\|[[:space:]]*(ba|z)?sh\b' "$FLAT"; then
  sc_block "Denied: docker push, kubectl delete, sudo, mkfs, raw device writes, or piping downloads into a shell." \
    "Image pushes happen inside approved packaging/deployment scripts with immutable Git SHA tags."
fi
if matches '\bgh[[:space:]]+(repo[[:space:]]+(delete|archive|edit|rename)|release[[:space:]]+(delete|create|edit)|secret|variable|pr[[:space:]]+merge|workflow[[:space:]]+(run|enable|disable)|api\b[^;&|]*(-X|--method)[[:space:]]*(DELETE|PUT|PATCH|POST))' "$FLAT"; then
  sc_block "Mutating GitHub CLI operation denied. GitHub access from agents is read-only."
fi
if matches '\bfind\b[^;&|]*[[:space:]](-delete|-exec[[:space:]]+rm|-execdir[[:space:]]+rm)\b' "$FLAT"; then
  sc_block "find -delete / -exec rm is denied. Delete specific generated files explicitly (for example under target/)."
fi

# ---------------------------------------------------------------- 6. protected paths written via shell
# Shell write or exec forms. Best effort for writer agents (file tools are fenced by
# guard-ownership.sh); code-reviewer is fenced by the default-deny allowlist in section 8 instead.
WRITE_RE='>|\btee\b|\bsed\b[^;&|]*[[:space:]]-[A-Za-z]*i|\bperl\b[^;&|]*[[:space:]]-[A-Za-z]*i|\b(mv|cp|rm|rmdir|chmod|chown|ln|truncate|touch|install|dd|unlink|shred|mkdir|rsync|patch|ed|ex|vi|vim|nvim|nano|emacs|tar|unzip|zip|cpio|split|csplit|curl|wget|sponge|mkfifo|mknod|xargs)\b|\bgit[[:space:]]+(checkout|restore|apply|am|stash|mv|rm|reset|clean|switch|worktree|read-tree|checkout-index|update-index)\b|\bsort\b[^;&|]*[[:space:]](-[A-Za-z0-9]*o|--o)|\buniq\b([[:space:]]+-[^[:space:]]*)*[[:space:]]+[^-;&|<>[:space:]][^;&|<>[:space:]]*[[:space:]]+[^-;&|<>[:space:]]|\btree\b[^;&|]*[[:space:]]-[A-Za-z]*[oR]|(^|[[:space:]])--output(=|[[:space:]])|\bfind\b[^;&|]*[[:space:]]-(delete|exec|execdir|ok|okdir|fprint|fls)|\bgit\b[^;&|]*[[:space:]](-O|--open-files-in-pager)|\brg\b[^;&|]*[[:space:]]--pre\b|\b(python[0-9.]*|perl|ruby|node|nodejs|deno|bun|php|lua|tclsh|Rscript|groovy|jshell)\b|(^|[;&|(`[:space:]]|/)(ba|z|da|k)?sh[[:space:]]+(-[A-Za-z]*[cis][A-Za-z]*|-)?([[:space:]]|$)|(^|[;&|(`[:space:]]|/)(ba|z|da|k)?sh[[:space:]]+[^-;&|[:space:]]'
# Known read-only invocations removed before WRITE_RE is applied, so that a writer agent may
# still run the constitution validator, syntax-check a hook, or pretty-print one JSON file.
# Each pattern must end at a command boundary, so a trailing extra operand (for example a
# json.tool OUTFILE) prevents the removal and the write is still detected.
safe_strip() {
  printf '%s' "$1" | sed -E \
    -e 's#(^|[;&|[:space:]])(bash[[:space:]]+)?(\./)?\.claude/hooks/validate-agent-files\.sh([[:space:]]+--hook)?[[:space:]]*($|[;&|])#\1 \5#g' \
    -e 's#(^|[;&|[:space:]])(ba)?sh[[:space:]]+-n([[:space:]]+[A-Za-z0-9_./][A-Za-z0-9_./-]*)+[[:space:]]*($|[;&|])#\1 \4#g' \
    -e 's#(^|[;&|[:space:]])python3?([[:space:]]+-I)?[[:space:]]+-m[[:space:]]+json\.tool([[:space:]]+--[a-z-]+)*([[:space:]]+[A-Za-z0-9_./][A-Za-z0-9_./-]*)?[[:space:]]*($|[;&|])#\1 \5#g'
}
WRCHK=$(safe_strip "$NOREDIR")
# A dequoted variant also catches forms such as m\v or 's'ort.
WRCHK2=$(printf '%s' "$WRCHK" | tr -d "\"'\\\\")
# The read-only reviewer is governed entirely by the default-deny allowlist in section 8 (it cannot
# run any write command), so section 6 does not apply to it. Skipping it here removes the over-block
# of a read-only reviewer grep whose PATTERN or PATH happens to contain a WRITE_RE word and `.claude/`
# (finding 9); a real reviewer write is still refused by section 8.
shell_writes() { [[ "$ACTOR" != code-reviewer ]] && { matches "$WRITE_RE" "$WRCHK" || matches "$WRITE_RE" "$WRCHK2"; }; }
if matches '\.claude/\.last-test-' "$NOREDIR" && shell_writes; then
  sc_block "Test markers (.claude/.last-test-run, .claude/.last-test-attempt) are written only by the sbt check tasks." \
    "Run: sbt check"
fi
if matches '(^|[^A-Za-z0-9_.-])(CLAUDE\.md|docs/agents\.md|\.claude/|\.mcp\.json)' "$NOREDIR" && shell_writes \
   && [[ "$ACTOR" != factory-engineer ]]; then
  sc_block "Constitutional files (CLAUDE.md, docs/agents.md, .claude/**, .mcp.json) may be modified only by factory-engineer, and only with human ratification. Actor: $ACTOR." \
    "Route the requested change to factory-engineer through the orchestrator."
fi
if matches 'docs/assignment/' "$NOREDIR" && shell_writes; then
  sc_block "docs/assignment/** is the human-owned course specification and is read-only for all agents."
fi
if matches 'docs/agent-runs/' "$NOREDIR" && shell_writes && [[ "$ACTOR" != orchestrator ]]; then
  sc_block "docs/agent-runs/** is human-owned phase evidence. Only the orchestrator assembles it; agents return their report instead."
fi
if matches 'experiments/([^[:space:]]*/)?raw(/|[[:space:]]|$)' "$NOREDIR" && matches '>|\btee\b|\bsed\b[^;&|]*[[:space:]]-[A-Za-z]*i|\b(mv|cp|rm|truncate|shred|dd|unlink)\b' "$NOREDIR"; then
  sc_block "Raw experiment results are immutable after collection. Record a new run under a new run ID; collectors write raw data only through approved experiment scripts."
fi

# ---------------------------------------------------------------- 7. per-segment checks
RO_GIT='^(status|diff|log|show|blame|ls-files|ls-tree|rev-parse|grep|shortlog|cat-file|describe|rev-list|merge-base|name-rev|for-each-ref)$'
RO_CMDS='^(ls|cat|head|tail|wc|grep|egrep|fgrep|rg|find|sort|uniq|diff|cmp|file|stat|tree|jq|realpath|dirname|basename|pwd|echo|printf|test|\[|true|false|sha256sum|sha1sum|md5sum|cut|tr|column|nl|comm|date|which|type)$'

# seg_core_checks SEGMENT (quote-stripped): AWS inspection-only allowlist and the recursive-rm
# restriction, keyed on the first word (normalised: /bin/rm and \rm are rm, R6/N2a).
seg_core_checks() {
  local seg=$1
  check_aws_segment "$seg"
  local -a W=(); read -r -a W <<<"$seg"
  cmdword_norm "${W[0]:-}"; [[ "$CWN" == rm ]] || return 0
  local recursive=0 t; local -a targets=()
  for t in "${W[@]:1}"; do
    case "$t" in
      --recursive|-r|-R) recursive=1 ;;
      --*) ;;
      -*) [[ "$t" =~ [rR] ]] && recursive=1 ;;
      *) targets+=("$t") ;;
    esac
  done
  (( recursive )) || return 0
  for t in "${targets[@]+"${targets[@]}"}"; do
    # A '..' path component can leave the generated directory (target/..), so it is refused (R7).
    if [[ "$t" =~ (^|/)\.\.(/|$) ]] || [[ ! "$t" =~ ^(\./)?([^[:space:]]*/)?(target|\.bsp|\.bloop|\.metals|\.terraform|node_modules|__pycache__|\.pytest_cache)(/.*)?$ && ! "$t" =~ ^/tmp/ && ! "$t" =~ ^\$\{?TMPDIR ]]; then
      local rmhint=""
      [[ "$t" == *__CMDSUBST__* ]] && rmhint="The target is computed by a command substitution, backticks, or a subshell, which the guard cannot verify. Name the generated path literally."
      [[ "$t" =~ (^|/)\.\.(/|$) ]] && rmhint="The path has a '..' component, which can leave the generated directory. Name the generated path without '..'."
      sc_block "Recursive rm of '$t' denied. Recursive deletion is allowed only for generated build output (target/, .bsp/, .bloop/, .metals/, .terraform/, node_modules/) or paths under /tmp." \
        "Use sbt clean for build output. Source, data, evidence, and experiment deletions belong to their owners and the human gate." \
        ${rmhint:+"$rmhint"}
    fi
  done
}

# gated_scripts_check RAW_SEGMENT: binds each gated operational script to its approved operator agent.
# Only a RUN segment (gated_classify) is bound; the non-executing forms (bash -n, sh -n, shellcheck,
# read-only readers) are allowed for every actor and are judged as a whole by gated_command_check.
GATED_HINT="Non-executing checks are allowed for every actor: bash -n FILE, sh -n FILE, shellcheck [options] FILE..., and read-only readers (cat, sed -n with a print-only script, grep, head, tail, wc, sha256sum, diff, git diff/show/log), alone or combined only with other read-only commands, with no output redirection to a file."
gated_scripts_check() {
  local raw=$1 d n seen=" " args
  d=${raw//[\"\'\\]/}
  [[ "$d" == *.sh* || "$d" == *[\*\?\[]* ]] || return 0
  gated_classify "$raw"
  [[ "$GS_CLASS" == RUN ]] || return 0
  args=" $GS_SEG "
  for n in $GS_RUN; do
    [[ "$seen" == *" $n "* ]] && continue
    seen+="$n "
    case "$n" in
      deploy)
        [[ "$ACTOR" == deploy-engineer ]] || sc_block "scripts/deploy.sh may be executed only by deploy-engineer after the human approves the plan checksum, account, Region, and cost bounds. Actor: $ACTOR." "Route via /deploy." "$GATED_HINT" ;;
      rollback)
        [[ "$ACTOR" == deploy-engineer || "$ACTOR" == incident-responder ]] || sc_block "scripts/rollback.sh may be executed only by deploy-engineer (failed in-progress deployment) or incident-responder (approved rollback). Actor: $ACTOR." "Route via /rollback." "$GATED_HINT" ;;
      cleanup)
        if [[ "$ACTOR" == deploy-engineer ]] && gated_cleanup_dryrun_ok; then :; else
          sc_block "scripts/cleanup.sh is destructive and is run only by the human architect in their own terminal. The one agent exception: deploy-engineer may run exactly 'scripts/cleanup.sh --env <env> --dry-run' (optionally followed by '--var-file <file>.tfvars' pairs) as the WHOLE tool call: no wrapper, assignment, pipe, redirection, other command, flag order change or extra flag. It runs under the permission prompt. Actor: $ACTOR." \
            "$GATED_HINT"
        fi ;;
      run-bounded-pipeline)
        if [[ "$ACTOR" == deploy-engineer ]]; then :
        elif [[ "$args" == *" --local "* && "$ACTOR" =~ ^(hadoop-engineer|entity-resolution-engineer|spark-engineer|test-engineer|experiment-engineer)$ ]]; then :
        else
          sc_block "scripts/run-bounded-pipeline.sh against cloud resources is executed only by deploy-engineer in an approved environment (route via /run-pipeline). Implementation agents may use --local only. Actor: $ACTOR." "$GATED_HINT"
        fi ;;
      run-experiment)
        [[ "$ACTOR" == experiment-engineer ]] || sc_block "scripts/run-experiment.sh is executed only by experiment-engineer with a committed, approved manifest (route via /experiment). Actor: $ACTOR." "$GATED_HINT" ;;
      archive-evidence)
        [[ "$ACTOR" == deploy-engineer || "$ACTOR" == experiment-engineer ]] || sc_block "scripts/archive-evidence.sh is executed only by deploy-engineer or experiment-engineer. Actor: $ACTOR." "$GATED_HINT" ;;
    esac
  done
}

# gated_command_check: the whole-command rule for non-executing uses of a gated script (D4). Runs on
# every flattening's naive segments (SEGMENTS) and its NOREDIR text.
gated_command_check() {
  local d=${FLAT//[\"\'\\]/} raw nonrun="" other="" segs=$SEGMENTS noq
  [[ "$d" == *.sh* || "$d" == *[\*\?\[]* ]] || return 0
  # Arithmetic expansion $(( ... )) cannot name a file; its '*' is not a glob. Drop simple (non-nested)
  # arithmetic before segmenting so 'echo $((3 * 4))' is not read as a glob.
  if [[ "$FLAT" == *'$(('* ]]; then
    segs=$(printf '%s' "$FLAT" | sed -E 's/\$\(\([^()]*\)\)/0/g; s/([<>])&/\1__SCAMP__/g; s/&>/__SCAMP__>/g; s/\$\(/\n/g; s/(&&|\|\||;|\||&|`|\(|\))/\n/g; s/__SCAMP__/\&/g')
  fi
  while IFS= read -r raw; do
    [[ -z "${raw//[[:space:]]/}" ]] && continue
    budget_check
    gated_classify "$raw"
    case "$GS_CLASS" in
      INSPECT|FOR|ASSIGN|OTHERREF) [[ -n "$nonrun" ]] || nonrun=${GS_SEG:-$raw} ;;
      OTHER) [[ -n "$other" ]] || other=$GS_SEG ;;
    esac
  done <<<"$segs"
  [[ -n "$nonrun" ]] || return 0
  if [[ -n "$other" ]]; then
    sc_block "The command names a gated operational script without executing it ('$nonrun'), and also runs '$other', which is not a read-only command. Through a pipe, loop variable, assignment or command substitution it could execute the script, so the combination is refused (fail closed)." \
      "Run the read-only check in its own tool call, or combine it only with read-only commands (cat, grep, head, tail, wc, sort, uniq, cut, tr, echo, printf, cd, test, sed -n print-only, git diff/show/log, shellcheck, bash -n)." "$GATED_HINT"
  fi
  # Output redirection to a file (a copy of the script). Judged on the quote-preserving flattening with
  # quoted spans and escaped characters masked, so a quoted '>' (git log --format='%h -> %s') is not a
  # redirection; the dequoted variants skip this check (their '>' may have been quoted).
  (( GATED_QUOTE_BLIND )) && return 0
  noq=$(printf '%s' "$FLAT" | sed -E "$QSPAN_SED; s#[0-9]*>>?[[:space:]]*/dev/null##g; s#[0-9]*>&[0-9-]##g; s#&>[[:space:]]*/dev/null##g")
  if [[ "$noq" == *'>'* ]]; then
    sc_block "The command names a gated operational script and redirects output to a file (or a process substitution). Copying a gated script is refused (fail closed); only redirections to /dev/null and file-descriptor duplication such as 2>&1 are allowed." \
      "Drop the redirection, or run the read-only check without it." "$GATED_HINT"
  fi
}

# git_safe_config KEY=VALUE: true only for a short allowlist of read-only display config keys whose
# value is not a path or shell command. core.pager is allowed (the control 'git -c core.pager=less
# -R log' relies on it). Its value IS a command string that git runs through the shell when stdout is
# a terminal (R6/N9); it is only screened, not parsed, so a crafted pager is a documented residual
# (docs/agents.md section 7). A value containing '/' (a path to an executable) or a leading '!' (a
# shell alias) is refused, which blocks 'core.pager=./x.sh' and '=!cmd'.
git_safe_config() {
  local kv=$1 key val
  [[ "$kv" == *=* ]] || return 1
  key=${kv%%=*}; val=${kv#*=}
  [[ "$val" == '!'* || "$val" == */* ]] && return 1
  [[ "$key" =~ ^(core\.pager|core\.quotepath|color\.[A-Za-z]+|i18n\.[A-Za-z]+)$ ]]
}
# git_noarg_long WORD: WORD is a long git GLOBAL option known to take no argument (R7/N13). Any other
# long global option written without '=' may take a separate argument the guard would mistake for the
# subcommand, so git_config_check and git_subcommand refuse it (git_long_block, fail closed).
git_noarg_long() {
  [[ "$1" =~ ^--(help|version|html-path|man-path|info-path|paginate|no-pager|no-replace-objects|no-lazy-fetch|no-optional-locks|no-advice|bare|literal-pathspecs|no-literal-pathspecs|glob-pathspecs|noglob-pathspecs|icase-pathspecs)$ ]]
}
git_long_block() {
  sc_block "git global option '$1' is not known to take no argument, so its argument could be mistaken for the subcommand and hide a -c or a commit. Refused (fail closed)." \
    "Write the option as --option=value (for example --git-dir=DIR), or omit it."
}
git_cfg_block() {
  sc_block "git $1 sets '$2', which is not an allowlisted read-only config key (allowed: core.pager, core.quotepath, color.*, i18n.* with a value that is not a path or shell command). Refused (fail closed)." \
    "Omit the option, or use only a safe display key. Ad-hoc config can run an arbitrary command."
}
# git_config_check WORDS... (dequoted): refuses git configuration/command injection for every actor
# (finding 6, R6/N5, N7):
#   - ANY word that assigns a GIT_CONFIG* variable (GIT_CONFIG, GIT_CONFIG_PARAMETERS, GIT_CONFIG_COUNT,
#     GIT_CONFIG_KEY_n, GIT_CONFIG_VALUE_n, GIT_CONFIG_GLOBAL, GIT_CONFIG_SYSTEM, ...), GIT_EXEC_PATH,
#     GIT_PAGER, GIT_SSH, GIT_SSH_COMMAND, GIT_PROXY_COMMAND, GIT_EXTERNAL_DIFF, GIT_EDITOR,
#     GIT_SEQUENCE_EDITOR or GIT_ASKPASS, anywhere in the segment;
#   - among git's GLOBAL options (before the subcommand): --config-env, --exec-path, -c KEY=VAL
#     for any KEY not on the safe allowlist, and any long option written without '=' that is neither
#     known to take no argument (git_noarg_long) nor on the argument-taking skip list (R7/N13);
#   - NAME+=VALUE is treated like NAME=VALUE (R7/N14);
#   - for 'git clone', its -c/--config options too (they configure the new repository and can run a
#     command during the clone).
# The -c scan stops at the subcommand otherwise, so a subcommand's own -c (git grep -c, git log -c)
# is not mistaken for config injection (N7).
git_config_check() {
  local -a A=("$@"); local n=${#A[@]} i w wa gitseen=0 sub=""
  for ((i = 0; i < n; i++)); do
    w=${A[$i]}
    # NAME+=VALUE is matched like NAME=VALUE (R7/N14).
    wa=$w; [[ "$w" =~ ^([A-Za-z_][A-Za-z0-9_]*)[+]=(.*)$ ]] && wa="${BASH_REMATCH[1]}=${BASH_REMATCH[2]}"
    case "$wa" in
      GIT_CONFIG*=*|GIT_EXEC_PATH=*|GIT_EXTERNAL_DIFF=*|GIT_PAGER=*|GIT_SSH=*|GIT_SSH_COMMAND=*|GIT_PROXY_COMMAND=*|GIT_EDITOR=*|GIT_SEQUENCE_EDITOR=*|GIT_ASKPASS=*)
        sc_block "git configuration/command injection through the environment ('${wa%%=*}') is refused (fail closed): it can run an arbitrary command or inject config the guard cannot inspect." \
          "Run git read-only subcommands directly; do not set GIT_CONFIG*, GIT_EXEC_PATH, GIT_PAGER, GIT_SSH_COMMAND, GIT_EXTERNAL_DIFF or similar." ;;
    esac
    if (( gitseen )) && [[ -z "$sub" ]]; then
      case "$w" in
        -c) git_safe_config "${A[$((i + 1))]:-}" || git_cfg_block -c "${A[$((i + 1))]:-}"; i=$((i + 1)) ;;
        --config-env|--config-env=*)
          sc_block "git --config-env reads config from an environment variable the guard cannot inspect. Refused (fail closed)." ;;
        --exec-path|--exec-path=*)
          sc_block "git --exec-path selects the directory git runs its subcommands from, which the guard cannot inspect. Refused (fail closed)." \
            "Run git without --exec-path." ;;
        -C|--git-dir|--work-tree|--namespace|--super-prefix|--attr-source|--shallow-file) i=$((i + 1)) ;;
        --*=*) ;;
        --*) git_noarg_long "$w" || git_long_block "$w" ;;
        -*) ;;
        *) sub=$w; [[ "$sub" == clone ]] || gitseen=0 ;;
      esac
      continue
    fi
    if [[ "${w##*/}" == git ]]; then gitseen=1; sub=""; continue; fi
    if (( gitseen )) && [[ "$sub" == clone ]]; then
      case "$w" in
        -c|--config) git_safe_config "${A[$((i + 1))]:-}" || git_cfg_block "clone $w" "${A[$((i + 1))]:-}"; i=$((i + 1)) ;;
        --config=*) git_safe_config "${w#--config=}" || git_cfg_block "clone --config" "${w#--config=}" ;;
      esac
    fi
  done
}

# git_gate RAW_SEGMENT QUOTE-STRIPPED-WORDS...: subagents never commit, tag, push, merge, rebase.
# The subcommand is located twice: on the quote-stripped words, and on a quote-preserving split of
# the raw segment (qwords), so a quoted or escaped global-option value containing a space
# (git -c 'user.name=a b' commit) cannot shift the subcommand position. git configuration injection
# is refused for EVERY actor (git_config_check), before the subagent-only commit/push gate.
git_gate() {
  local raw_seg=$1; shift; local -a W=("$@")
  if [[ "$raw_seg" == *git* || "$raw_seg" == *GIT_CONFIG* || "$raw_seg" == *GIT_EXEC_PATH* || "$raw_seg" == *GIT_PAGER* || "$raw_seg" == *GIT_SSH* || "$raw_seg" == *GIT_EXTERNAL_DIFF* || "$raw_seg" == *GIT_EDITOR* || "$raw_seg" == *GIT_SEQUENCE_EDITOR* || "$raw_seg" == *GIT_PROXY_COMMAND* || "$raw_seg" == *GIT_ASKPASS* ]]; then
    qwords "$raw_seg"; git_config_check "${QW[@]+"${QW[@]}"}"
  fi
  [[ -n "$AGENT_ID" ]] || return 0
  local -a subs=(); local sub
  cmdword_norm "${W[0]:-}"
  if [[ "$CWN" == git ]]; then git_subcommand "${W[@]}"; subs+=("$GSUB"); fi
  if [[ "$raw_seg" == *git* ]]; then
    qwords "$raw_seg"
    local q0
    while (( ${#QW[@]} )); do
      q0=${QW[0]:-}
      if [[ "$q0" == coproc && "${QW[2]:-}" == "{" ]]; then QW=("${QW[@]:2}")   # coproc NAME { (R7/N15)
      elif [[ "$q0" =~ ^[A-Za-z_][A-Za-z0-9_]*[+]?= || "$q0" =~ $RESERVED_RE || "${q0##*/}" =~ ^(env|nohup|time|command|exec|nice|ionice|chrt|taskset|setsid|stdbuf|unbuffer|builtin|doas|sudo)$ ]]; then QW=("${QW[@]:1}")
      elif [[ "${q0##*/}" == timeout ]]; then
        QW=("${QW[@]:1}")
        while [[ "${QW[0]:-}" == -* ]]; do
          case "${QW[0]}" in
            -s|-k|--signal|--kill-after) QW=("${QW[@]:2}") ;;
            --signal=*|--kill-after=*|-v|--verbose|--preserve-status|--foreground) QW=("${QW[@]:1}") ;;
            *) break ;;
          esac
        done
        [[ "${QW[0]:-}" =~ ^[0-9]+(\.[0-9]+)?[smhd]?$ ]] && QW=("${QW[@]:1}")
      else break; fi
    done
    q0=${QW[0]:-}
    if [[ "${q0##*/}" == git ]]; then git_subcommand "${QW[@]}"; subs+=("$GSUB"); fi
  fi
  for sub in "${subs[@]+"${subs[@]}"}"; do
    if [[ "$sub" =~ ^(commit|push|tag|merge|rebase|cherry-pick|am|revert|pull|fetch|switch|checkout|worktree)$ ]]; then
      sc_block "Subagents may not run 'git $sub'. The human architect ratifies and commits each phase; agents leave changes uncommitted in the working tree." \
        "Read-only git (status, diff, log, show, blame, ls-files) is allowed."
    fi
  done
}

# param_pathlike WORD: true when every '/'-separated component of WORD that contains a parameter
# expansion ($NAME or ${...}) is EXACTLY that expansion (a path component), i.e. no non-empty literal
# fragment is glued to it. Used to keep path-like forms ('${VAR}/path', '$dir/target') allowed while
# refusing keyword-forming glue ('--for${x}ce', 'pu${x}sh') in floor-family commands (finding 7).
param_pathlike() {
  local w=$1
  local exptok='(\$[A-Za-z_][A-Za-z0-9_]*|\$\{[^}]*\})'
  local littok='[A-Za-z0-9._@:+-]+'
  local pure="(${littok}|${exptok})"
  [[ "$w" =~ ^/?${pure}(/${pure})*/?$ ]]
}
# glue_floor_check SEGMENT (quote-stripped): in a floor-family command, refuse any word that glues a
# non-empty literal fragment to a parameter expansion (finding 7). The command word is normalised
# (cmdword_norm), so a path-named or backslash-escaped floor command counts (R6/N1). Command
# substitutions are ignored here (handled by the collapse pass and the command-word check);
# path-like forms are allowed.
glue_floor_check() {
  local seg=$1
  local -a W=(); read -r -a W <<<"$seg"
  is_floor_family "${W[0]:-}" || return 0
  local w t
  for w in "${W[@]}"; do
    [[ "$w" == *'$'* ]] || continue
    t=$(printf '%s' "$w" | sed -E 's/\$\([^)]*\)//g; s/`[^`]*`//g; s/__CMDSUBST__//g')
    [[ "$t" == *'$'* ]] || continue   # only command substitutions were present
    param_pathlike "$t" && continue
    sc_block "A word ('$w') in a floor-family command (git/terraform/aws/gh/find/rm) glues a shell expansion to a literal fragment, which could build a blocked keyword or flag the guard cannot resolve. Refused (fail closed)." \
      "Write command words and flags as plain literal text; keep variables as standalone path arguments."
  done
}

# shell_c_bundle WORDS...: sets SCB to the first short-option bundle containing c (-c, -lc, -ec, ...)
# or --command among WORDS, and SCB_AFTER to the number of words after it. Returns 1 when none.
# R7/N11, N12: SCB_NEXT is the word right after the bundle (empty for --command=STRING), and
# SCB_COUNT is the number of c-bundles among the leading option words (those starting with - or +).
shell_c_bundle() {
  local -a a=("$@"); local k
  SCB=""; SCB_AFTER=0; SCB_NEXT=""; SCB_COUNT=0
  for ((k = 0; k < ${#a[@]}; k++)); do
    [[ "${a[$k]}" == -* || "${a[$k]}" == +* ]] || break
    [[ "${a[$k]}" =~ ^-[A-Za-z]*c[A-Za-z]*$ || "${a[$k]}" == --command || "${a[$k]}" == --command=* ]] && SCB_COUNT=$((SCB_COUNT + 1))
  done
  for ((k = 0; k < ${#a[@]}; k++)); do
    if [[ "${a[$k]}" =~ ^-[A-Za-z]*c[A-Za-z]*$ || "${a[$k]}" == --command ]]; then
      SCB=${a[$k]}; SCB_AFTER=$(( ${#a[@]} - k - 1 )); SCB_NEXT=${a[$((k + 1))]:-}; return 0
    fi
    [[ "${a[$k]}" == --command=* ]] && { SCB=--command; SCB_AFTER=1; return 0; }
  done
  return 1
}

# check_cmd_segment RAW_SEGMENT DEPTH: normalize, then run the per-segment checks on the real
# command. When the segment is a command-running wrapper (eval, xargs, a shell -c string, find
# -exec, flock, ...), the inner command is extracted and re-checked recursively (bounded), so the
# first-word-keyed checks cannot be skipped by hiding the command behind a wrapper (R4-2). Every
# wrapper and command-name comparison uses the normalised command word c0n (R6/N1, N2a).
check_cmd_segment() {
  local raw=$1 depth=$2
  (( depth > 4 )) && sc_block "A command is nested in more wrapper levels (eval, a shell -c string, xargs, flock, find -exec) than the guard will unwrap, so it cannot identify the real command. Refused (fail closed)." \
    "Reduce wrapper nesting and call the command directly."
  budget_check
  normalize_segment "$raw"; local seg=$NSEG wrapped=$NSEG_WRAPPED
  if [[ -n "$NSEG_BAD" ]]; then
    sc_block "$NSEG_BAD Refused (fail closed)." "Write the duration as plain digits (for example timeout 30 CMD), or call the command directly."
  fi
  [[ -z "$seg" ]] && return 0
  local -a W=(); read -r -a W <<<"$seg"; local c0=${W[0]:-} c0n a
  cmdword_norm "$c0"; c0n=$CWN
  if [[ "$wrapped" == 1 && "$c0" == -* ]]; then
    sc_block "A command wrapper (env, nice, command, exec, ionice, timeout, ...) is followed by options the guard cannot resolve, so it cannot identify the real command. Refused (fail closed)." \
      "Call the command directly, without a wrapper option prefix such as env -i, nice -n, command -p or exec -a."
  fi
  # A command word that is or contains a parameter expansion or command substitution makes the
  # command name dynamic (findings 3, 7), so the guard cannot tell whether it names a blocked
  # command. '$' must be followed by an expansion-introducing character so a quote-split artifact
  # (a bare '$' left by the naive segmenter on 'rg "x)$" .') is not mistaken for one. Command-word
  # brace expansions (ter{r,z}aform) are handled by brace_floor_check.
  local c0exp='\$[{(A-Za-z0-9_@*#?!-]'
  if [[ "$c0" == *__CMDSUBST__* || "$c0" =~ $c0exp ]]; then
    sc_block "The command word ('$c0') is or contains a shell expansion or command substitution, so the guard cannot tell whether it names a blocked command (terraform, git, aws, rm, ...). Refused (fail closed)." \
      "Name the command literally; do not build a command name from a variable or command substitution."
  fi
  # A segment that starts with an option word is a find continuation left by the naive segmenter
  # (find ... \; -name x -exec CMD ...). Its actions are scanned by extract_inners; a -delete in it
  # is refused here, because the whole-command find rule cannot see across the split (R6/N2e).
  if [[ "$wrapped" == 0 && ( "$c0" == -* || "$c0" == , ) ]]; then
    for a in "${W[@]}"; do
      [[ "$a" == -delete ]] && sc_block "A find continuation (an option-led segment after a ';' split) contains -delete, which the guard cannot attribute to its find command. Refused (fail closed)." \
        "Delete specific generated files explicitly (for example under target/)."
    done
  fi
  # xargs/flock with an option the guard cannot resolve: the option argument would be mistaken for
  # the inner command (finding 2). Fail closed here (sc_block works; extract_inners runs in a subshell).
  case "$c0n" in
    xargs)
      wrapper_opts_ok xargs "${W[@]:1}" || sc_block "xargs has an option the guard does not recognise as taking no argument, so it cannot find the command xargs runs. Refused (fail closed)." "Pipe into a read-only command, or run the command directly."
      # xargs whose command normalises to nothing (xargs env, xargs nice, xargs FOO=1) runs a command
      # NAMED BY ITS INPUT, which the guard cannot see (R6/N2f).
      local xi=${seg:${#c0}}; xi=${xi#"${xi%%[![:space:]]*}"}
      while [[ "$xi" =~ ^-[^[:space:]]*[[:space:]]+(.*)$ ]]; do xi=${BASH_REMATCH[1]}; done
      [[ "$xi" == -* ]] && xi=""
      if [[ -n "${xi//[[:space:]]/}" ]]; then
        normalize_segment "$xi"
        if [[ -z "$NSEG" || -n "$NSEG_BAD" ]]; then
          sc_block "xargs runs a command whose name comes from its input (the wrapper after xargs has no command of its own), so the guard cannot identify it. Refused (fail closed)." "Name the command after xargs literally."
        fi
      fi ;;
    flock)
      wrapper_opts_ok flock "${W[@]:1}" || sc_block "flock has an option the guard does not recognise as taking no argument, so it cannot find the command flock runs. Refused (fail closed)." "Run the command directly."
      # flock [options] FILE -c STRING | --command STRING | COMMAND [ARGS] (R6/N2c).
      local -a fa=("${W[@]:1}")
      while (( ${#fa[@]} )) && [[ "${fa[0]}" == -* ]]; do fa=("${fa[@]:1}"); done
      if (( ${#fa[@]} > 1 )) && [[ "${fa[1]}" == -* ]]; then
        if [[ "${fa[1]}" =~ ^-[A-Za-z]*c[A-Za-z]*$ || "${fa[1]}" == --command ]]; then
          (( ${#fa[@]} > 2 )) || sc_block "flock $c0 FILE ${fa[1]} has no command string (it would come from input). Refused (fail closed)." "Run the command directly."
        else
          sc_block "flock has an option ('${fa[1]}') after the lock file that the guard cannot resolve, so it cannot find the command flock runs. Refused (fail closed)." "Run the command directly."
        fi
      fi ;;
    sh|bash|zsh|dash|ksh|script)
      # Any short-option bundle containing c is -c (R6/N2b). A bundle that also holds an option
      # taking an argument (-o/-O) cannot be resolved; a -c with no string reads it from input.
      if shell_c_bundle "${W[@]:1}"; then
        [[ "$SCB" == -*[oO]* ]] && sc_block "The shell option bundle '$SCB' combines -c with an option that takes an argument, so the guard cannot find the command string. Refused (fail closed)." "Write -c as its own word: bash -c 'CMD'."
        (( SCB_AFTER > 0 )) || sc_block "'$c0 $SCB' has no command string, so the string would come from input (for example xargs), which the guard cannot see. Refused (fail closed)." "Pass the command string literally."
        # The shell keeps parsing options after -c, so an option word there (--, -x, +x, a second -c)
        # means the real string comes later or from input (xargs sh -c --). Fail closed (R7/N11, N12).
        (( SCB_COUNT > 1 )) && sc_block "The shell options of '$c0' contain more than one -c bundle, so the guard cannot tell which word is the command string. Refused (fail closed)." "Write a single -c followed directly by the command string: bash -c 'CMD'."
        [[ "$SCB_NEXT" == -* || "$SCB_NEXT" == +* ]] && sc_block "'$c0 $SCB' is followed by the option word '$SCB_NEXT'; the shell keeps parsing options, so the command string comes later or from input, which the guard cannot check. Refused (fail closed)." "Write -c followed directly by the command string: bash -c 'CMD'."
      fi ;;
  esac
  # bash -n / sh -n is allow-listed as a syntax check, but an interactive option (-i) makes bash
  # ignore -n and run the file. Any option after -n, or a bundle beyond plain -n, is refused for
  # every actor (R6/N4a; the reviewer branch in section 8 applies the same rule).
  if [[ "$c0n" =~ ^(bash|sh)$ && "${W[1]:-}" =~ ^-[A-Za-z]*n[A-Za-z]*$ ]]; then
    [[ "${W[1]}" == -n ]] || sc_block "Only 'bash -n FILE...' / 'sh -n FILE...' is allowed as a syntax check; the option bundle '${W[1]}' could make the shell ignore -n and run the file. Refused (fail closed)." "Run: bash -n FILE"
    for a in "${W[@]:2}"; do
      if [[ "$a" == -* || "$a" == +* ]]; then
        sc_block "Only 'bash -n FILE...' / 'sh -n FILE...' is allowed as a syntax check; the option '$a' could make the shell ignore -n (for example -i) and run the file. Refused (fail closed)." "Run: bash -n FILE"
      fi
    done
  fi
  seg_core_checks "$seg"
  glue_floor_check "$seg"
  gated_scripts_check "$raw"
  git_gate "$raw" "${W[@]}"
  local inner
  while IFS= read -r inner; do
    [[ -z "${inner//[[:space:]]/}" ]] && continue
    check_cmd_segment "$inner" $((depth + 1))
  done < <(extract_inners "$seg")
}

gated_command_check
while IFS= read -r raw_seg; do
  budget_check
  check_cmd_segment "$raw_seg" 0
done <<<"$SEGMENTS"
}

# dequote FLATTENED: bash quote removal for one flattening. Drops $' and $" openers, then every
# quote and backslash, so a floor keyword spliced with empty/partial quotes or backslashes
# (pu''sh, ter\raform, "git" "push", -'f', ter$''raform) is seen by the whole-command regexes in
# sections 1-6, which otherwise match only literal text. Over-splitting is unchanged: the naive
# pass already ignores quotes when it cuts segments, so this only adds blocks. ANSI-C hex/octal
# escapes inside $'...' are not decoded here (the backslash is dropped); ansic_check refuses any
# $'...' that contains one, so the keyword they would decode to cannot be hidden.
dequote() {
  printf '%s' "$1" | sed -e 's/\$'\''//g' -e 's/\$"//g' | tr -d "\"'\\\\"
}

# Refuse keywords that a shell expansion the guard cannot resolve could form or hide. Operates on
# a dequoted flattening: $'...'/$"..." are already removed by dequote, and $(...) command
# substitution is excluded here ((; it is checked by the collapse pass and appears as
# __CMDSUBST__). Standalone argument expansions (echo "$HOME", cd "$dir") are deliberately allowed.
expansion_check() {
  local f=$1
  [[ "$f" != *'$'* && "$f" != *__CMDSUBST__* ]] && return 0
  # $IFS / ${IFS...} expands to whitespace: it can inject a separator or glue a keyword.
  if matches '\$\{?IFS([^A-Za-z0-9_]|$)' "$f"; then
    sc_block "The command splices \$IFS or \${IFS}, which expands to whitespace and can hide a command separator or build a floor keyword. The guard cannot resolve it and refuses it (fail closed)." \
      "Use literal separators and literal command names; do not route a command through \$IFS."
  fi
  # A variable expansion glued inside a word could form or hide a floor keyword (ter${x}raform,
  # git push --for${x}ce). Rather than refuse every glued variable (which would also reject the
  # common writer forms run-$id, $a$b, "${VAR}/path" and Scala interpolation s"run-$id"), build a
  # GLUE variant in which each $name / ${...} expands to the empty string, concatenating its
  # literal neighbours, and run the floor checks on it: ter${x}raform -> terraform and
  # git push --for${x}ce -> --force are blocked, while run-$id -> run-, "${VAR}/path" -> /path and
  # $a$b -> "" stay allowed. $( ) command substitution is left intact (the command-position check
  # below and the collapse pass handle it). A floor keyword held entirely inside a variable VALUE,
  # delivered as a standalone word, is the documented residual (docs/agents.md section 7).
  local gv
  gv=$(printf '%s' "$f" | sed -E 's/\$\{[^}]*\}//g; s/\$[A-Za-z_][A-Za-z0-9_]*//g; s/\$[@*#?!0-9-]//g')
  [[ "$gv" != "$f" ]] && floor_checks "$gv"
  # A command word that is, or starts with, an expansion or command substitution makes the command
  # name dynamic, so the guard cannot tell whether it names a floor command.
  local seg c0 segs
  segs=$(printf '%s' "$f" | sed -E 's/([<>])&/\1__SCAMP__/g; s/&>/__SCAMP__>/g; s/\$\(/\n/g; s/(&&|\|\||;|\||&|`|\(|\))/\n/g; s/__SCAMP__/\&/g')
  while IFS= read -r seg; do
    budget_check
    normalize_segment "$seg"; seg=$NSEG
    [[ -z "$seg" ]] && continue
    c0=${seg%%[[:space:]]*}
    if [[ "$c0" == '__CMDSUBST__' || "$c0" == \$* ]]; then
      sc_block "The command word is produced by an expansion or command substitution ('$c0'), so the guard cannot tell whether it names a floor command (terraform, git, aws, rm, ...). Refused (fail closed)." \
        "Name the command literally; do not store a command name in a variable or command substitution."
    fi
  done <<<"$segs"
}

# brace_floor_check FLATTENED (quote-preserving): bash expands {a,b} and {a..b} by default, even
# non-interactively, so an UNQUOTED brace expansion can build a floor keyword from fragments
# (ter{r,}aform -> terraform) or inject a flag as its own word (git push {--force,x}). Quoted and
# backslash-escaped braces are literal: to detect an unquoted brace, every quoted span and every
# backslash-escaped character is REPLACED by the letter Q (not deleted, R6/N1), so a quoted fragment
# glued to a brace ("ap"{ply,x}) still counts as glue. When an unquoted brace is present:
#   - Family rule, PER SEGMENT (R6/N8): a naive segment that holds the brace and in which any word,
#     normalised by cmdword_norm (so "git", /usr/bin/git and g\it count, R6/N1), is a floor-family
#     command (git/terraform/aws/gh/find/rm) - in the segment itself or in its separate, glue or
#     drop brace variant - is refused outright: its alternatives could build any keyword or flag. A
#     benign brace in a segment with no floor family is not refused because ANOTHER segment has one.
#   - Glue rule: a brace glued to a prefix other than '/' (ap{ply,x}, -{f,x}, x.{pem,y}, R6/N1) or to
#     a suffix other than '/' (ter{r,z}aform, {a,b}.scala), for comma lists and .. ranges alike, is
#     refused, because the dequoted variants cannot rebuild prefixAsuffix. A brace that is a whole
#     word or a whole path component (a/{b,c}/d) is not glued.
#   - The remaining benign cases are judged by running the floor checks on three DEQUOTED variants:
#     GLUE (braces/commas/.. removed and pieces concatenated), SEPARATE (braces/commas/.. -> spaces,
#     each alternative its own word), and DROP (each brace group removed entirely, so aws{,x} -> aws
#     is seen). Writer idioms with no floor family (mkdir -p a/{b,c}) survive all three.
QSPAN_SED="s/(\\\\.|\\\$'([^'\\\\]|\\\\.)*'|'[^']*'|\"([^\"\\\\]|\\\\.)*\")/Q/g"
BRACE_RE='(^|[^$])\{[^{}]*(,|\.\.)[^{}]*\}'
BRACE_PREFIX_RE='[^[:space:];&|()<>/$`]\{[^{}]*(,|\.\.)[^{}]*\}'
BRACE_SUFFIX_RE='\{[^{}]*(,|\.\.)[^{}]*\}[^[:space:];&|()<>/]'
brace_floor_check() {
  local f=$1 noq seg sq segs glue sep drop
  noq=$(printf '%s' "$f" | sed -E "$QSPAN_SED")
  matches "$BRACE_RE" "$noq" || return 0
  segs=$(printf '%s' "$f" | sed -E 's/([<>])&/\1__SCAMP__/g; s/&>/__SCAMP__>/g; s/\$\(/\n/g; s/(&&|\|\||;|\||&|`|\(|\))/\n/g; s/__SCAMP__/\&/g')
  while IFS= read -r seg; do
    [[ "$seg" == *'{'* ]] || continue   # no fork for segments without a brace
    # Fork-free prefilter: every word the family test below can see, once normalised, is a
    # substring of the dequoted segment (dq1) or of dq1 without braces, commas and dots (dq2),
    # except words the DROP variant joins across a brace group, and such a group is glued on both
    # sides, which the glue rule after this loop refuses.
    local dq1=${seg//[\"\'\\]/}; local dq2=${dq1//[\{\},.]/}
    [[ "$dq1 $dq2" =~ (git|terraform|tofu|terragrunt|aws|gh|find|rm) ]] || continue
    budget_check
    sq=$(printf '%s' "$seg" | sed -E "$QSPAN_SED")
    matches "$BRACE_RE" "$sq" || continue
    if seg_floor_family "$seg" \
       || seg_floor_family "$(printf '%s' "$seg" | tr '{},' '   ' | sed -E 's/\.\./ /g')" \
       || seg_floor_family "$(printf '%s' "$seg" | tr -d '{}' | sed -E 's/,//g; s/\.\.//g')" \
       || seg_floor_family "$(printf '%s' "$seg" | sed -E 's/\{[^{}]*\}//g')"; then
      sc_block "An unquoted brace expansion appears in a floor-family command (git/terraform/aws/gh/find/rm, also when the command is quoted or named by path); its alternatives could build any blocked keyword or flag the guard cannot enumerate. Refused (fail closed)." \
        "Quote the braces or write the names out; keep floor-family commands free of brace expansion."
    fi
  done <<<"$segs"
  if matches "$BRACE_SUFFIX_RE" "$noq" || matches "$BRACE_PREFIX_RE" "$noq"; then
    sc_block "An unquoted brace expansion is glued to a prefix or a suffix (other than a '/' path separator), so it could build a blocked keyword the guard cannot enumerate. Refused (fail closed)." \
      "Quote the braces or write the alternatives out as separate literal words (for example cp A.scala A.java dst/)."
  fi
  glue=$(dequote "$(printf '%s' "$f" | tr -d '{}' | sed -E 's/,//g; s/\.\.//g')")
  sep=$(dequote "$(printf '%s' "$f" | tr '{},' '   ' | sed -E 's/\.\./ /g')")
  drop=$(dequote "$(printf '%s' "$f" | sed -E 's/\{[^{}]*\}//g')")
  [[ "$glue" != "$f" ]] && floor_checks "$glue"
  [[ "$sep" != "$f" ]] && floor_checks "$sep"
  [[ "$drop" != "$f" ]] && floor_checks "$drop"
}

# ansic_check FLATTENED (quote-preserving): $'...' decodes \xHH, octal \NNN, \u, \U and \c escapes,
# none of which dequote() can resolve, so a floor keyword can be encoded in them ($'\x74erraform').
# Such non-trivial escapes are never needed by a legitimate writer command, so any $'...' that
# contains one is refused (fail closed). Simple escapes (\n \t \r \\ \' etc.) stay allowed.
# The scan must cross an escaped quote inside the string (\' does not end it), so the body is
# ([^'\\]|\\.)* rather than [^']* (finding 8).
ansic_check() {
  local f=$1
  if matches "\\\$'([^'\\\\]|\\\\.)*\\\\(x[0-9A-Fa-f]|[0-7]|u[0-9A-Fa-f]|U[0-9A-Fa-f]|c.)" "$f"; then
    sc_block "A \$'...' string contains a non-trivial ANSI-C escape (\\xHH, octal, \\u, \\U or \\c), which the guard cannot decode and which can hide a floor keyword. Refused (fail closed)." \
      "Write command words and flags as plain literal text; do not encode them with \$'...' escapes."
  fi
}

# check_flat FLATTENED: run sections 1-7 on a flattening and on its dequoted form, then apply the
# expansion, brace and ANSI-C guards. Dequoting and the extra guards only add blocks.
check_flat() {
  local f=$1 dq
  floor_checks "$f"
  dq=$(dequote "$f")
  # The dequoted variants have lost their quoting, so a quoted glob (grep -E '[a-z]*') would look
  # like a pathname glob. The gated-script glob and redirection checks skip them (GATED_QUOTE_BLIND);
  # the quote-preserving flattening already saw every unquoted glob and redirection (D4).
  GATED_QUOTE_BLIND=1
  [[ "$dq" != "$f" ]] && floor_checks "$dq"
  expansion_check "$dq"
  GATED_QUOTE_BLIND=0
  brace_floor_check "$f"
  ansic_check "$f"
}

check_flat "$FLAT"
# Quote-aware passes (R2-1, R6/N3). They run when the command has a newline, a parenthesis, a
# backtick, a quote, or a backslash, and only when the rewritten text differs from FLAT, so a
# plain command with no quoted or escaped separator is checked exactly as before. When the walker
# is UNSURE (or fails), every newline is joined.
if [[ "$CMD" == *$'\n'* || "$CMD" == *'('* || "$CMD" == *'`'* || "$CMD" == *[\"\'\\]* ]]; then
  for NLMODE in flat collapse; do
    NLOUT=$(printf '%s' "$CMD" | LC_ALL=C awk -v mode="$NLMODE" "$NL_AWK" 2>/dev/null) || NLOUT=FAILED
    if [[ "$NLOUT" == OK$'\n'* ]]; then
      ALT=$(printf '%s' "${NLOUT#OK$'\n'}" | sed -e ':a' -e 'N' -e '$!ba' -e 's/\n/ ; /g')
    elif [[ "$NLOUT" == UNSURE$'\n'* ]]; then
      ALT=$(printf '%s' "${NLOUT#UNSURE$'\n'}" | sed -e ':a' -e 'N' -e '$!ba' -e 's/\n/ /g')
    else
      ALT=$(printf '%s' "$CMD" | sed -e ':a' -e 'N' -e '$!ba' -e 's/\\\n//g' -e 's/\n/ /g')
    fi
    budget_check
    [[ "$ALT" != "$FLAT" ]] && check_flat "$ALT"
  done
fi

# ---------------------------------------------------------------- 8. code-reviewer: read-only shell
# Default deny. The command is segmented with a quote-aware tokenizer that models bash quoting,
# escapes, comments, $( ), ( ), separators, and redirections. When the command uses a construct
# the tokenizer cannot model exactly (heredoc, backticks, ${...}, $'...', case, unbalanced quotes),
# the reviewer's command is refused instead of being approximated. Expansions ($VAR, $(...)) and
# leading-wildcard globs are refused because they can inject option words into an allowed command.
# A word that contains a newline, carriage return, or any other control character (tab excepted)
# is refused (flag N): a newline inside a quoted word must never split one command into two
# checked segments (Phase 11 R2-1). The tokenizer output is also framed with the ASCII record
# separator (\036) instead of newlines, so the reader below cannot split a segment either.
if [[ "$ACTOR" == code-reviewer ]]; then
  read -r -d '' TOK_AWK <<'AWK'
function ew() {
  if (inw) {
    for (z = 1; z <= length(CC); z++) if (index(w, substr(CC, z, 1))) { fl("N"); break }
    cur = (nw ? cur US : "") w; nw++
  }
  w = ""; inw = 0
}
function es() { ew(); if (nw) segs[++ns] = cur; cur = ""; nw = 0 }
function fl(f) { if (index(flags, f) == 0) flags = flags f }
{ s = (NR == 1 ? $0 : s "\n" $0) }
END {
  US = "\037"; RSEP = "\036"; CC = ""
  for (z = 1; z < 32; z++) if (z != 9) CC = CC sprintf("%c", z)
  CC = CC sprintf("%c", 127)
  n = length(s); sp = 0; st[0] = "T"; flags = ""; i = 1
  while (i <= n) {
    c = substr(s, i, 1); nx = substr(s, i + 1, 1); t = st[sp]
    if (t == "A") { if (c == "'") sp--; else w = w c; i++; continue }
    if (t == "C") { if (c == "\\") { w = w c nx; i += 2; continue } if (c == "'") sp--; else w = w c; i++; continue }
    if (t == "Q") {
      if (c == "\\") { if (nx ~ /[$`"\\]/) w = w nx; else if (nx != "\n") w = w c nx; i += 2; continue }
      if (c == "\"") { sp--; i++; continue }
      if (c == "`") { fl("F"); i++; continue }
      if (c == "$") {
        if (nx == "(") { fl("X"); es(); st[++sp] = "S"; i += 2; continue }
        if (nx == "{") fl("F")
        if (nx ~ /[A-Za-z_0-9@*#?$!-]/) fl("X")
      }
      w = w c; inw = 1; i++; continue
    }
    if (c == "\\") { if (nx == "\n") { i += 2; continue } w = w nx; inw = 1; i += 2; continue }
    if (c == "'") { st[++sp] = "A"; inw = 1; i++; continue }
    if (c == "\"") { st[++sp] = "Q"; inw = 1; i++; continue }
    if (c == "$") {
      if (nx == "'") { fl("F"); st[++sp] = "C"; inw = 1; i += 2; continue }
      if (nx == "\"") { st[++sp] = "Q"; inw = 1; i += 2; continue }
      if (nx == "(") { fl("X"); es(); st[++sp] = "S"; i += 2; continue }
      if (nx == "{") fl("F")
      if (nx ~ /[A-Za-z_0-9@*#?$!-]/) fl("X")
      w = w c; inw = 1; i++; continue
    }
    if (c == "`") { fl("F"); es(); i++; continue }
    if (c == "#" && !inw) { while (i <= n && substr(s, i, 1) != "\n") i++; continue }
    if (c == "(") { es(); st[++sp] = "P"; i++; continue }
    if (c == ")") { es(); if (sp > 0) sp--; i++; continue }
    if (c == ";" || c == "|" || c == "\n") { es(); i++; continue }
    if (c == ">" || (c == "&" && nx == ">")) {
      if (inw && w ~ /^[0-9]+$/) { w = ""; inw = 0 } else ew()
      j = i + 1; if (c == "&") j++
      o = substr(s, j, 1)
      if (c == ">" && o == "&") {
        k = j + 1; d = substr(s, k, 1)
        if (d ~ /[0-9-]/) { while (substr(s, k, 1) ~ /[0-9-]/) k++; i = k; continue }
        fl("R"); i = k; continue
      }
      if (o == ">" || o == "|") j++
      if (substr(s, j, 1) == "(") { fl("R"); es(); st[++sp] = "P"; i = j + 1; continue }
      k = j; while (substr(s, k, 1) ~ /[ \t]/) k++
      if (substr(s, k, 9) == "/dev/null" && substr(s, k + 9, 1) ~ /^([ \t\n;&|()<>]|)$/) { i = k + 9; continue }
      fl("R"); i = j; continue
    }
    if (c == "<") {
      if (inw && w ~ /^[0-9]+$/) { w = ""; inw = 0 } else ew()
      if (nx == "<") { if (substr(s, i + 2, 1) == "<") { i += 3; continue } fl("F"); i += 2; continue }
      if (nx == ">") { fl("R"); i += 2; continue }
      if (nx == "&") { k = i + 2; while (substr(s, k, 1) ~ /[0-9-]/) k++; i = k; continue }
      if (nx == "(") { es(); st[++sp] = "P"; i += 2; continue }
      i++; continue
    }
    if (c == "&") { es(); i++; continue }
    if (c == " " || c == "\t") { ew(); i++; continue }
    if (!inw && (c == "*" || c == "?")) fl("G")
    if (!inw && c == "[" && nx != "" && nx !~ /[ \t\n]/) fl("G")
    if (c == "{" || c == "}") fl("B")
    w = w c; inw = 1; i++
  }
  if (sp != 0) fl("F")
  es()
  for (q = 1; q <= ns; q++) {
    m = split(segs[q], ws, US)
    if (ws[1] == "case") fl("F")
    for (r = 2; r <= m; r++) if (ws[r] == "case" && ws[r-1] ~ /^(\{|!|if|then|else|elif|do|while|until|time)$/) fl("F")
  }
  printf "FLAGS:%s%s", flags, RSEP
  for (q = 1; q <= ns; q++) printf "%s%s", segs[q], RSEP
}
AWK
  RV_ALLOWED="Allowed: git status/diff/log/show/blame/ls-files/ls-tree/grep/rev-parse/shortlog/cat-file (no --output, -O, --ext-diff), ls, cat, head, tail, wc, grep, rg (no --pre, --hostname-bin), find (no delete, exec, ok, fprint or fls actions), sort (no -o, --compress-program), uniq (at most one file), sed with a print-only script (p, =, l, q; no -i, -f, w, W, e, r), tree (no -o, -R), diff, cmp, jq, bash -n FILE, shellcheck [allow-listed options] FILE..., python3 -I -m json.tool [FILE], terraform fmt -check/validate. Use plain literal arguments with simple quoting."
  rv_block() {
    sc_block "code-reviewer is read-only. $1" "$RV_ALLOWED" \
      "Report the finding with file, line, failure input, impact, and owning agent instead."
  }
  TOKOUT=$(printf '%s' "$CMD" | LC_ALL=C awk "$TOK_AWK") || rv_block "The command could not be parsed (fail closed)."
  [[ "$TOKOUT" == FLAGS:*$'\036'* ]] || rv_block "The command could not be parsed (fail closed)."
  TFLAGS=${TOKOUT%%$'\036'*}; TFLAGS=${TFLAGS#FLAGS:}
  TSEGS=${TOKOUT#*$'\036'}
  [[ "$TFLAGS" == *N* ]] && rv_block "A word contains a newline, carriage return, or other control character. A quoted newline would make the guard check different commands from the ones the shell runs, so it is refused." \
    "Keep each quoted argument on one line; separate commands with ; or put them in separate tool calls."
  [[ "$TFLAGS" == *F* ]] && rv_block "The command uses a heredoc, backticks, \${...}, \$'...', a case statement, or unbalanced quotes, which the reviewer's guard does not approximate."
  [[ "$TFLAGS" == *X* ]] && rv_block "The command uses a variable expansion or command substitution, which could inject options into an allowed command."
  [[ "$TFLAGS" == *G* ]] && rv_block "An unquoted glob starts with a wildcard (*, ?, [...]); a matching file name could be read as an option. Prefix it with ./ or quote it."
  [[ "$TFLAGS" == *B* ]] && rv_block "An unquoted brace ({...}) can brace-expand into option words or build a command keyword, which the reviewer's guard cannot model. Quote it or write the names out."
  [[ "$TFLAGS" == *R* ]] && rv_block "code-reviewer may not redirect output to files (only to /dev/null)."

  # short_has, sed_script_ok, sed_args_ok and shellcheck_args_ok are shared with section 7 and are
  # defined with the shared read-only argument checks near the top of this file.

  # rv_args_ok CMD ARGS...: per-command argument checks. Sets RV_WHY on refusal.
  rv_args_ok() {
    local c=$1; shift
    local a k n
    case "$c" in
      sort)
        for a in "$@"; do
          if short_has "$a" o || [[ "$a" == --o* || "$a" == --co* ]]; then RV_WHY="sort -o/--output writes a file and --compress-program runs a program ('$a')."; return 1; fi
        done ;;
      uniq)
        n=0; k=0
        while (( $# )); do
          a=$1; shift
          if (( k )); then n=$((n + 1)); continue; fi
          case "$a" in
            --) k=1 ;;
            --*=*) ;;
            --s*|--ch*|--w*) (( $# )) && shift ;;
            --*) ;;
            -?*)
              if [[ "$a" =~ ^-[^fsw]*[fsw]$ ]]; then (( $# )) && shift; fi ;;
            *) n=$((n + 1)) ;;
          esac
        done
        if (( n > 1 )); then RV_WHY="uniq with a second operand writes its output to that file."; return 1; fi ;;
      tree)
        for a in "$@"; do
          if short_has "$a" oR || [[ "$a" == --o* ]]; then RV_WHY="tree -o writes a file and -R writes per-directory output files ('$a')."; return 1; fi
        done ;;
      find)
        for a in "$@"; do
          if [[ "$a" =~ ^-(delete|exec.*|ok.*|fls|fprint.*)$ ]]; then RV_WHY="find '$a' deletes, writes a file, or runs a command."; return 1; fi
        done ;;
      rg)
        for a in "$@"; do
          if [[ "$a" =~ ^--pre($|=|-) || "$a" == --hostname-bin* ]]; then RV_WHY="rg '$a' runs an external command."; return 1; fi
        done ;;
      file)
        for a in "$@"; do
          if short_has "$a" C || [[ "$a" == --com* ]]; then RV_WHY="file -C/--compile writes a magic file."; return 1; fi
        done ;;
      date)
        for a in "$@"; do
          if short_has "$a" s || [[ "$a" == --se* ]]; then RV_WHY="date -s/--set changes the system clock."; return 1; fi
        done ;;
      printf)
        if short_has "${1:-}" v; then RV_WHY="printf -v assigns a shell variable."; return 1; fi ;;
      sed)
        sed_args_ok "$@" || { RV_WHY=$SA_WHY; return 1; } ;;
      shellcheck)
        shellcheck_args_ok "$@" || { RV_WHY=$SCK_WHY; return 1; } ;;
    esac
    return 0
  }

  while IFS= read -r -d $'\036' line; do
    [[ "$line" == *[$'\n\r']* ]] && rv_block "A checked segment spans lines (fail closed)."
    IFS=$'\037' read -r -a RW <<<"$line"
    (( ${#RW[@]} )) || continue
    # Wrappers that only bound run time.
    while (( ${#RW[@]} )); do
      if [[ "${RW[0]}" == time ]]; then
        RW=("${RW[@]:1}"); [[ "${RW[0]:-}" == -p ]] && RW=("${RW[@]:1}")
      elif [[ "${RW[0]}" == timeout ]]; then
        RW=("${RW[@]:1}")
        while [[ "${RW[0]:-}" == -* ]]; do
          case "${RW[0]}" in
            -k|-s|--kill-after|--signal) RW=("${RW[@]:2}") ;;
            *) RW=("${RW[@]:1}") ;;
          esac
        done
        [[ "${RW[0]:-}" =~ ^[0-9.]+[smhd]?$ ]] || rv_block "timeout needs a numeric duration."
        RW=("${RW[@]:1}")
      else
        break
      fi
    done
    (( ${#RW[@]} )) || continue
    r0=${RW[0]}
    ok=0; RV_WHY=""
    if [[ "$r0" == git ]]; then
      sub=""; j=1
      while (( j < ${#RW[@]} )); do
        case "${RW[$j]}" in
          -C) j=$((j + 2)) ;;
          --no-pager|-P) j=$((j + 1)) ;;
          -*) sub="__opt"; break ;;
          *) sub=${RW[$j]}; break ;;
        esac
      done
      if [[ "$sub" =~ $RO_GIT ]]; then
        ok=1
        for a in "${RW[@]:$((j + 1))}"; do
          if [[ ( "$a" == --ou* && ! "$a" =~ ^--output-indicator-(new|old|context)= ) || "$a" == --ext-diff ]]; then ok=0; RV_WHY="git '$a' writes a file or runs an external diff program."; break; fi
          if [[ "$sub" == grep ]] && { short_has "$a" O || [[ "$a" == --op* ]]; }; then ok=0; RV_WHY="git grep '$a' runs a pager command."; break; fi
        done
      else
        RV_WHY="git ${sub#__opt} is not a read-only git subcommand for the reviewer (global options other than -C, -P, --no-pager are refused)."
      fi
    elif [[ "$r0" =~ $RO_CMDS || "$r0" == sed || "$r0" == shellcheck ]]; then
      rv_args_ok "${RW[@]}" && ok=1
    elif [[ "$r0" =~ ^(bash|sh)$ && "${RW[1]:-}" == -n ]]; then
      ok=1
      for a in "${RW[@]:2}"; do
        if [[ "$a" == -* || "$a" == +* ]]; then ok=0; RV_WHY="only 'bash -n FILE...' is allowed (for example -i makes bash ignore -n)."; break; fi
      done
    elif [[ "$r0" == python3 && "${RW[1]:-}" == -I && "${RW[2]:-}" == -m && "${RW[3]:-}" == json.tool ]]; then
      ok=1; n=0; j=4
      while (( j < ${#RW[@]} )); do
        a=${RW[$j]}
        case "$a" in
          --indent) j=$((j + 1)) ;;
          --sort-keys|--tab|--no-indent|--compact|--no-ensure-ascii|--json-lines|--indent=*) ;;
          -*) ok=0; RV_WHY="python3 -m json.tool option '$a' is not allowed." ;;
          *) n=$((n + 1)) ;;
        esac
        j=$((j + 1))
      done
      if (( n > 1 )); then ok=0; RV_WHY="python3 -m json.tool with a second operand writes its output to that file."; fi
    elif [[ "$r0" == terraform ]] && [[ "${RW[*]}" =~ ^terraform[[:space:]]+(-chdir=[^[:space:]]+[[:space:]]+)?(fmt[[:space:]].*-check|validate)([[:space:]]|$) ]]; then
      ok=1
      for a in "${RW[@]}"; do
        if [[ "$a" == -write* ]]; then ok=0; RV_WHY="terraform fmt -write rewrites files."; fi
      done
    fi
    if (( ! ok )); then
      if [[ -n "$RV_WHY" ]]; then rv_block "$RV_WHY"; fi
      rv_block "Command '$r0' is outside the reviewer's read-only shell allowlist."
    fi
  done < <(printf '%s' "$TSEGS")
fi

exit 0

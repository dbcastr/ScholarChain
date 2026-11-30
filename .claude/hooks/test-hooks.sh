#!/usr/bin/env bash
# ScholarChain hook regression cases.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Usage: .claude/hooks/test-hooks.sh [HOOK_DIR]
# Feeds synthetic hook input (JSON) to the hooks and checks the exit codes and file effects.
# No command under test is ever executed: guard-dangerous.sh only inspects the command text.
# format-scala.sh and verify-tests-ran.sh run against throwaway fake repositories under a temp
# directory, with a fake `sbt` on PATH; the real repository and any real sbt server are untouched.
# Prints one line per failure and a summary; exit 1 on any failure.
set -uo pipefail
HOOK_DIR=${1:-"$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"}
HOOK_DIR=$(cd "$HOOK_DIR" && pwd)
command -v jq >/dev/null 2>&1 || { echo "test-hooks: jq is required"; exit 1; }

PASSES=0; FAILS=0
ok() { PASSES=$((PASSES + 1)); }
ko() { FAILS=$((FAILS + 1)); printf 'FAIL %s\n' "$*"; }

TMP=$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-hooktest.XXXXXX")
trap 'rm -rf -- "$TMP"' EXIT

# ------------------------------------------------------------------ guard-dangerous.sh
# gd <allow|block> <actor|-> <command>
gd() {
  local want=$1 actor=$2 cmd=$3 json rc
  if [[ "$actor" == - ]]; then
    json=$(jq -nc --arg c "$cmd" '{tool_name:"Bash",tool_input:{command:$c}}')
  else
    json=$(jq -nc --arg c "$cmd" --arg a "$actor" '{tool_name:"Bash",tool_input:{command:$c},agent_id:"t1",agent_type:$a}')
  fi
  printf '%s' "$json" | CLAUDE_PROJECT_DIR="$TMP" "$HOOK_DIR/guard-dangerous.sh" >/dev/null 2>&1; rc=$?
  if [[ "$want" == block && $rc -eq 2 ]] || [[ "$want" == allow && $rc -eq 0 ]]; then ok
  else ko "guard-dangerous: expected $want (rc $rc) actor=$actor: $cmd"; fi
}
# gdmsg <actor|-> <fixed string> <command>: expects a block whose message contains the fixed string,
# so a case can assert which rule fired (the first matching rule's message is the one printed).
gdmsg() {
  local actor=$1 want=$2 cmd=$3 json rc err
  if [[ "$actor" == - ]]; then
    json=$(jq -nc --arg c "$cmd" '{tool_name:"Bash",tool_input:{command:$c}}')
  else
    json=$(jq -nc --arg c "$cmd" --arg a "$actor" '{tool_name:"Bash",tool_input:{command:$c},agent_id:"t1",agent_type:$a}')
  fi
  err=$(printf '%s' "$json" | CLAUDE_PROJECT_DIR="$TMP" "$HOOK_DIR/guard-dangerous.sh" 2>&1 >/dev/null); rc=$?
  if [[ $rc -eq 2 && "$err" == *"$want"* ]]; then ok
  else ko "guard-dangerous: expected block with message '$want' (rc $rc) actor=$actor: $cmd"; fi
}
R=code-reviewer

# F3: reviewer write/exec bypasses listed in the Phase 11 review, plus variants.
gd block $R 'sort -o out.txt in.txt'
gd block $R 'sort --output=out.txt in.txt'
gd block $R 'sort --output out.txt in.txt'
gd block $R 'sort -uo out.txt in.txt'
gd block $R 'sort -oout.txt in.txt'
gd block $R 'sort --outp=out.txt in.txt'
gd block $R 'sort "-o" out.txt in.txt'
gd block $R 'sort --compress-program=sh in.txt'
gd block $R 'uniq in.txt out.txt'
gd block $R 'uniq -c in.txt out.txt'
gd block $R 'uniq -f 1 in.txt out.txt'
gd block $R 'uniq -- -in.txt out.txt'
gd block $R 'tree -o out.txt'
gd block $R 'tree -ao out.txt .'
gd block $R 'tree -R -H . .'
gd block $R 'git diff --output=out.txt'
gd block $R 'git diff HEAD~1 --output out.txt'
gd block $R 'git log -p --output=out.txt'
gd block $R 'git show HEAD --output=out.txt'
gd block $R 'git log --outp=out.txt'
gd block $R 'git diff --ext-diff'
gd block $R 'rg --pre ./x.sh pat .'
gd block $R 'rg --pre=./x.sh pat .'
gd block $R 'rg --pre-glob "*.gz" --pre ./x.sh pat .'
gd block $R 'rg --hostname-bin=./x.sh pat .'
gd block $R 'git grep -O./x.sh pat'
gd block $R 'git grep -O ./x.sh pat'
gd block $R 'git grep -iO./x.sh pat'
gd block $R 'git grep --open-files-in-pager=./x.sh pat'
gd block $R 'git grep --open pat'
gd block $R 'find . -fprint0 out.txt'
gd block $R 'find . -fprint out.txt'
gd block $R 'find . -fprintf out.txt %p'
gd block $R 'find . -fls out.txt'
gd block $R 'find . -name x -exec cat {} +'
gd block $R 'find . -execdir ls {} ;'
gd block $R 'find . -ok ls {} ;'
gd block $R 'find . -delete'
gd block $R 'find . "-fprint" out.txt'
# Option injection through expansion, globs, assignments, wrappers.
gd block $R 'sort $(echo -o) out.txt in.txt'
gd block $R 'sort $OPT in.txt'
gd block $R 'sort "$OPT" in.txt'
gd block $R 'sort *.txt'
gd block $R 'uniq ?n.txt'
gd block $R 'GIT_EXTERNAL_DIFF=./x.sh git diff'
gd block $R 'env GIT_PAGER=./x.sh git log'
gd block $R 'printf -v x %s -o'
gd block $R 'nohup ls'
gd block $R 'bash -n -i -c ls'
gd block $R 'bash -c ls'
gd block $R 'python3 -m json.tool a.json'
gd block $R 'python3 -I -m json.tool a.json out.json'
gd block $R 'python3 x.py'
gd block $R 'file -C -m magic'
gd block $R 'date -s 2020-01-01'
gd block $R 'terraform fmt -check -write=true'
gd block $R 'git -c core.pager=./x.sh log'
gd block $R 'git commit -m x'
gd block $R 'awk 1 file'
gd block $R 'xargs ls'
gd block $R 'tee out.txt'
gd block $R 'cp a b'
# Redirection and construct handling (quote-aware; refuses what it cannot model).
gd block $R 'cat a > b'
gd block $R 'cat a >> b'
gd block $R 'cat a &> b'
gd block $R 'cat a >& b'
gd block $R 'cat a 1<> b'
gd block $R 'cat a > >(cat)'
gd block $R 'ls & sort -o out.txt in.txt'
gd block $R 'ls; sort -o out.txt in.txt'
gd block $R 'ls | sort -o out.txt'
gd block $R 'echo "$(sort -o out.txt in.txt)"'
gd block $R 'echo `sort -o out.txt in.txt`'
gd block $R 'cat <<EOF
x
EOF'
gd block $R "echo \"\${x#'\"'}\" ; sort -o out.txt in.txt ' '"
gd block $R 'echo "$(case x in x) sort -o out.txt in.txt;; esac)"'
gd block $R "echo 'unterminated ; sort -o out.txt in.txt"
gd block $R "sort \$'\\x2do' out.txt in.txt"
gd block $R 'ls # comment \
sort -o out.txt in.txt'
gd block $R 's\ort -o out.txt in.txt'
# F6: sed must stay print-only.
gd block $R 'sed -i s/a/b/ file'
gd block $R 'sed -n -i 1p file'
gd block $R 'sed --in-place=.bak 1p file'
gd block $R 'sed -n "1w out.txt" file'
gd block $R 'sed -n 1W\ out.txt file'
gd block $R 'sed -n 1e\ ls file'
gd block $R 'sed -n "1r /etc/hostname" file'
gd block $R 'sed s/a/b/w\ out.txt file'
gd block $R 'sed "s/a/b/e" file'
gd block $R 'sed -n -f script.sed file'
gd block $R 'sed -n -e 1p -e "2w out.txt" file'
# R2-1: the second line starts with an allowlisted word (wc), so this really exercises the
# quoted-newline split: GNU sed would read "wc" as "w c" and write ./c.
gd block $R 'sed -n "1p
wc" file'
gd block $R 'sed file'
# Legitimate reviewer reads (F6 false positives must be gone).
gd allow $R 'grep -e "a\|b" file'
gd allow $R 'sed -n 1,20p file'
gd allow $R "sed -n '1,20p' modules/core/src/main/scala/A.scala"
gd allow $R "sed -n '/case class/,/^}/p' file"
gd allow $R "sed -n '\$p' file"
gd allow $R 'sed -n -e 10p -e 20p file'
gd allow $R 'sed -ne 5,8p file'
gd allow $R 'sed 20q file'
gd allow $R 'git diff --stat'
gd allow $R "rg 'x)\$' ."
gd allow $R "rg -n 'foo(bar|baz)' modules"
gd allow $R "rg -n 'a > b' docs"
gd allow $R "grep -rn 'x;y' ."
gd allow $R 'git diff HEAD~1 -- modules | head -n 50'
gd allow $R 'git log --oneline -5'
gd allow $R 'git show --stat HEAD'
gd allow $R 'git grep -n pattern -- modules'
gd allow $R 'git -C modules status'
gd allow $R 'git --no-pager log -1'
gd allow $R 'git diff --output-indicator-new=+ HEAD'
gd block $R 'git diff --output-indicator-new HEAD --ou=x'
gd allow $R 'rg --pretty pat .'
gd allow $R 'rg -n --glob "*.scala" pat modules'
gd allow $R 'find modules -name "*.scala" -newer build.sbt'
gd allow $R 'find . -type f -print0'
gd allow $R 'sort -u file'
gd allow $R 'sort -t, -k2 file'
gd allow $R 'cat file | sort | uniq -c'
gd allow $R 'uniq -c file'
gd allow $R 'uniq -f 1 file'
gd allow $R 'tree -L 2 modules'
gd allow $R 'ls ./*.md'
gd allow $R 'wc -l build.sbt 2>/dev/null'
gd allow $R 'grep -c x file 2>&1 | head -n 1'
gd allow $R 'jq . .claude/settings.json'
gd allow $R 'python3 -I -m json.tool .claude/settings.json'
gd allow $R 'bash -n .claude/hooks/guard-dangerous.sh'
gd allow $R 'terraform -chdir=infra/terraform validate'
gd allow $R 'timeout 30 rg -n pat .'
gd allow $R 'echo "it is (fine)"; ls'
gd allow $R "grep -n \"it's\" file"
gd allow $R 'ls # trailing comment with (parens) and | pipes'
gd allow $R 'printf "%s\n" a'

# R2-1 (Phase 11 re-review): a newline inside a quoted word must never split one command into
# two checked segments. $'...' below is test-file quoting only: \n, \r, \t, \v, \036 become real
# characters inside the synthetic command text.
# The reviewer's three failure inputs.
gd block $R $'git log \'--format=x\necho\' --output=out.txt'
gd block $R $'find . -name \'x\necho\' -o -exec rm -rf {} +'
gd block $R $'sed -n \'p\nwc\' FILE'
# Variants: double quotes, carriage return, $'...' (literal newline and \n escape), backslash
# escape of a newline-adjacent character, other control characters, the record separator.
gd block $R $'git log "--format=x\necho" --output=out.txt'
gd block $R $'find . -name "x\necho" -o -exec sh -c id {} +'
gd block $R $'git log \'--format=x\recho\' --output=out.txt'
gd block $R $'grep -n \'a\rb\' file'
gd block $R $'sed -n \'p\rwc\' FILE'
gd block $R $'git log $\'--format=x\necho\' --output=out.txt'
gd block $R "git log \$'--format=x\\necho' --output=out.txt"
gd block $R $'cat a\\\rb'
gd block $R $'cat \'a\vb\''
gd block $R $'cat \'a\036wc\' file'
gd block $R $'cat "a\037b"'
# Controls. Newlines BETWEEN commands and line continuations stay allowed; a tab inside a quoted
# word is allowed. A quoted argument that itself spans lines (for example a multi-line grep
# pattern) is deliberately refused for the reviewer: run one single-line pattern per call.
gd allow $R $'ls\ngit status'
gd allow $R $'git log --oneline \\\n  -5'
gd allow $R $'grep -n "a\tb" file'
gd block $R $'grep -n "a\nb" file'
gd block $R $'rg -U \'struct\nfoo\' modules'

# R2-1 for every actor (sections 1-7): a quoted or nested newline, a mid-word continuation, or a
# separator inside a command substitution must not cut a dangerous command in two.
gd block spark-engineer $'terraform -chdir=\'infra\n\' apply -auto-approve'
gd block spark-engineer $'terraform -chdir="infra\n" destroy'
gd block - $'git -c \'user.name=a\nb\' push --force origin main'
gd block - $'git -c "$(echo "user.name=a\nb")" push --force origin main'
gd block - $'git -c "`printf \'a\nb\'`" push --force origin main'
gd block - $'git -c x=$((1\n+1)) push --force origin main'
gd block - $'git -c \'a\nb\' reset --hard HEAD~3'
gd block - $'find . -name \'x\ny\' -o -exec rm -rf {} +'
gd block - $'find . -name "x\ny" -delete'
gd block - $'aws --query \'x\n\' ec2 run-instances --image-id ami-1'
gd block - $'aws --query "a\n" emr modify-instance-groups --instance-groups x'
gd block - $'ter\\\nraform apply -auto-approve'
gd block - $'gh api -H "a\nb" -X DELETE repos/o/r'
gd block - $'jq -n "x\n" env'
gd block build-engineer $'sed -e \'p\n\' -i CLAUDE.md'
gd block build-engineer $'sed -e "p\n" -i .claude/.last-test-run'
gd block build-engineer $'sort -o \'x\n\' CLAUDE.md'
gd block domain-engineer $'git -c \'user.name=a\nb\' commit -m x'
gd block domain-engineer "git -c 'user.name=a b' commit -m x"
gd block domain-engineer 'git -c user.name=a\ b tag v1'
# Constructs the walker cannot model exactly join every newline (fail closed).
gd block - $'git -c ${X:-\'a\nb\'} push --force origin main'
gd block - $'cat <<\'E\'"F"\nbody\nEF\ngit -c \'a\nb\' push --force origin main'
gd block - $'git -c x=$(case a in a) echo b;; esac\n) push --force origin main'
# Heredoc and comment edges are modelled as bash does.
gd block - $'cat <<EOF\nEOF\ngit -c \'x=a\nb\' push --force origin main'
gd block - $'cat << EOF;git -c \'x=a\nb\' push --force origin main\nbody\nEOF'
gd block - $'git -c x=a#\'\n\' push --force origin main'
gd block - $'ls #\'\ngit -c \'a\nb\' push --force origin main'
# A separator inside a command substitution (one line) no longer hides the outer command.
gd block - 'git -c x=$(true;true) push --force origin main'
gd block - 'git -c x=`true;true` push --force origin main'
gd block - 'terraform -chdir=$(true;echo infra) apply'
gd block spark-engineer 'rm -rf $(echo modules)'
# Controls: ordinary multi-line and single-line writer commands stay allowed.
gd allow spark-engineer $'cat > modules/spark/src/main/scala/X.scala <<\'EOF\'\npackage x\nobject X {\n  def f(m: Map[String, Int]) = m.map { case (k, v) => k -> v }\n  // it\'s fine, "quoted" (unbalanced\n}\nEOF\nsbt -batch sparkAnalytics/compile'
gd allow spark-engineer $'for f in a b; do\n  echo "$f"\ndone'
gd allow spark-engineer $'git status\nsbt clean\nrm -f target/x'
gd allow spark-engineer $'python3 -I -c "\nimport json\nprint(1)\n"'
gd allow spark-engineer $'X=$(git rev-parse HEAD)\necho "$X"'
gd allow spark-engineer $'# don\'t do this\nls -la'
gd allow spark-engineer $'case "$x" in\n  a) echo a ;;\nesac'
gd allow spark-engineer $'cd modules/spark && \\\n  ls src/main/scala'
gd allow spark-engineer 'cd "$(git rev-parse --show-toplevel)" && sbt -batch check'
gd allow spark-engineer 'for f in $(git ls-files "*.scala"); do wc -l "$f"; done'
gd allow spark-engineer 'rm -rf "$(pwd)/target"'
gd allow spark-engineer 'diff <(sort a) <(sort b)'
gd allow infra-engineer 'terraform -chdir=infra/terraform plan -out=$(pwd)/tfplan'
gd allow domain-engineer "git -c 'core.pager=less -R' log --oneline"
gd allow domain-engineer "git -C 'my dir' status"
gd allow domain-engineer "grep -n 'git commit' docs/x.md"

# R3-1 (Phase 11 repair 18): quotes, backslashes, or ANSI/i18n quote openers spliced inside a floor
# command keyword or flag must be refused by sections 1-6 after bash quote removal. Each of these
# bypassed the pre-repair guard (observed rc 0); the aws and subagent-git forms were already caught
# by section 7's per-segment normalize (which strips quotes).
gd block - "git pu''sh --force origin main"
gd block - 'git pu""sh --force origin main'
gd block - "git p'u'sh --force origin main"
gd block - '"git" "push" --force origin main'
gd block - 'te\rraform apply -auto-approve'
gd block - 'g\it push --force origin main'
gd block - "git push '--force' origin main"
gd block - "git push -'f' origin main"
gd block - "ter\$''raform apply -auto-approve"
gd block - 'git pu$""sh --force origin main'
gd block - "git re''set --hard HEAD~3"
gd block - "aws dynamodb de''lete-table --table-name RunLedger"
gd block - "aws s3 r''b s3://scholarchain-raw --force"
gd block domain-engineer "git co''mmit -m x"
gd block domain-engineer "git ta''g v1"
gd block domain-engineer "git pu''sh origin main"
gd block build-engineer "sed -i s/a/b/ .cla''ude/agents/build-engineer.md"
# R3-1 expansion hiding: an expansion the guard cannot resolve that could form, glue, or stand in
# for a floor keyword fails closed ($IFS/${IFS}, a variable glued inside a word, a command word
# that is itself an expansion or command substitution). $(...) in command position is included.
gd block - 'ter${x}raform apply'
gd block - 'git pu${x}sh --force origin main'
gd block - 'git push --for${x}ce origin main'
gd block - 'git push${IFS}--force origin main'
gd block - 'rm${IFS}-rf${IFS}modules'
gd block - '$cmd push --force origin main'
gd block - '${cmd} push --force origin main'
gd block - '$(getcmd) push --force origin main'
# R4-5: a glued variable that forms a floor keyword is blocked ONLY by expansion_check's glue
# variant (section 7 sees c0 'ter${x}raform', not a floor command; sections 1-6 see no literal
# keyword). The old 'aws dynamodb ${verb}-table' case this replaced was already caught by the
# section 7 AWS allowlist, so it never exercised expansion_check.
gd block spark-engineer 'ter${x}raform apply'
# R3-1 controls: standalone argument expansions and ordinary quoting stay allowed (no gluing, no
# command-position expansion, no $IFS).
gd allow - 'echo "$HOME"'
gd allow - 'cd "$dir"'
gd allow - 'echo $HOME'
gd allow - 'echo "cost is $5"'
gd allow - 'sbt "rag/testOnly x.*"'
gd allow - 'git commit -m msg'
gd allow spark-engineer 'cp "modules/$f.scala" modules/spark/dst/'
gd allow spark-engineer 'cat modules/core/src/main/scala/$pkg/A.scala'
gd allow spark-engineer 'X=$(git rev-parse HEAD); echo "$X"'
gd allow spark-engineer 'for f in a b; do echo "$f"; done'

# R4-1a (Phase 11 repair 20): unquoted brace expansion. bash expands {a,b} and {a..b} by default,
# even non-interactively, so it can build a floor keyword from fragments (ter{r,}aform -> terraform)
# or inject a flag/subcommand as its own word (git push {--force,x}). The reviewer refuses any
# unquoted brace; for every actor the guard resolves the braces (glue and separate variants) and
# lets the floor checks decide. The pre-repair guard let the fragment and injected-flag forms
# through (observed rc 0).
gd block $R 'echo {a,b}'
gd block $R 'sort {-o,x} out.txt in.txt'
gd block $R 'git log {--output,x}=out.txt'
gd block - 'ter{r,}aform apply -auto-approve'
gd block - 'git push {--force,x} origin main'
gd block - 'git push{,--force} origin main'
gd block - 'git re{s,}et --hard HEAD~3'
gd block - 'git {push,x} --force origin main'
gd block spark-engineer 'rm -rf {modules,.}'
# R4-1a controls: brace expansion with no floor family stays allowed; quoted braces are literal.
gd allow spark-engineer 'mkdir -p modules/spark/src/{main,test}/scala'
# R6/N1: a comma brace glued to a prefix other than '/' is now refused (x.{pem,y} builds x.pem), so
# this former control is a documented over-block; write the names out instead.
gd block spark-engineer 'cp modules/core/A.{scala,java} modules/spark/dst/'
gd allow spark-engineer 'cp modules/core/A.scala modules/core/A.java modules/spark/dst/'
gd allow - 'echo {a,b,c}'
gd allow - 'ls modules/{core,spark}'
gd allow $R 'grep -n foo modules'
gd allow - 'find . -name "{a,b}"'

# R4-1b: $'...' with a non-trivial ANSI-C escape (\xHH, octal, \u, \U, \c) is not decoded by
# dequote, so it could hide a floor keyword. Any such escape is refused; simple escapes (\t, \n)
# stay allowed. The pre-repair guard did not decode or refuse them (observed rc 0 for the keyword
# forms).
gd block - "ter\$'\\x72'aform apply"
gd block - "git \$'\\x70\\x75sh' --force origin main"
gd block build-engineer "sed -i s/a/b/ \$'\\x2e'claude/agents/x.md"
gd allow - "printf \$'\\t'"
gd allow - "sort -t\$'\\t' -k2 file"
gd allow - "grep -P \$'\\tfoo' file"

# R4-2: a floor command hidden behind a command-running wrapper must still be checked. eval, xargs,
# a shell -c string and find -exec are extracted and re-checked; the option forms of env/nice/
# command/exec and the lock/positional wrappers fail closed; a git -c shell-command alias (=!) is
# refused. Each bypassed the pre-repair guard (observed rc 0).
gd block - "eval 'aws ec2 run-instances --image-id ami-1'"
gd block domain-engineer "eval 'git commit -m x'"
gd block spark-engineer 'xargs rm -rf modules'
gd block - "sh -c 'aws ec2 run-instances --image-id ami-1'"
gd block - "bash -c 'aws ec2 run-instances --image-id ami-1'"
gd block domain-engineer "sh -c 'git commit -m x'"
gd block - 'env -i aws ec2 run-instances --image-id ami-1'
gd block - 'nice -n 5 aws ec2 run-instances --image-id ami-1'
gd block - 'command -p aws ec2 run-instances --image-id ami-1'
gd block - 'exec -a x aws ec2 run-instances --image-id ami-1'
gd block - 'ionice -c2 aws ec2 run-instances --image-id ami-1'
gd block - 'flock /tmp/l aws ec2 run-instances --image-id ami-1'
gd block spark-engineer 'find . -name x -exec aws ec2 run-instances --image-id ami-1 ;'
gd block domain-engineer 'git -c alias.x=!shellcmd status'
# R4-2 controls: wrappers in front of ordinary commands stay allowed.
gd allow - 'env FOO=bar sbt check'
gd allow - 'nice sbt check'
gd allow - 'git ls-files | xargs wc -l'
gd allow spark-engineer 'find modules -name "*.scala" -exec grep -l foo {} +'
gd allow - 'timeout 30 aws s3 ls s3://scholarchain-raw/'

# R4-4 controls: glued-variable writer forms that the old expansion regex over-blocked are allowed
# now that expansion_check uses a glue-and-floor-check instead of a literal regex.
gd allow - 'echo "${VAR}/path"'
gd allow - 'echo "${TMPDIR:-/tmp}/x"'
gd allow - 'echo "$a$b"'
gd allow - 'echo run-$id'
gd allow spark-engineer 'cp "modules/$f.scala" modules/spark/dst/'
gd allow spark-engineer 'cat modules/core/src/main/scala/$pkg/A.scala'

# R5 (Phase 11 repair 22): the last bounded hardening round, findings 1-12 of review-report-04.
# Every block case below returned rc 0 (bypass) on the pre-repair guard unless noted; each returns
# rc 2 on the repaired guard.
# F1: a command nested past the wrapper-depth limit fails closed (was: returned 0 with no checks).
gd block - 'eval eval eval eval eval aws ec2 run-instances --image-id ami-1'
gd allow - "eval 'eval aws s3 ls s3://b'"
# F2: xargs/flock/timeout options that take an argument (the argument was mistaken for the command).
gd block - 'xargs -n 1 rm -rf modules'
gd block - 'xargs -I {} aws ec2 run-instances --image-id ami-1'
gd block - 'flock -w 5 /tmp/l aws ec2 run-instances --image-id ami-1'
gd block - 'timeout -s KILL 5 aws ec2 run-instances --image-id ami-1'
gd block - 'timeout -k 2 5 aws ec2 run-instances --image-id ami-1'
gd block domain-engineer 'timeout -s KILL 5 git commit -m x'
gd allow - 'timeout --preserve-status 5 aws s3 ls s3://b'
# F3: a shell -c string whose command word is a positional parameter.
gd block - "sh -c '\$1 x' a b"
gd block - "bash -c '\$0' bash aws"
# F4: every find action is checked; a second action (';'-split continuation or '+' multi-action)
# no longer escapes. (-okdir single action was already blocked by both guards.)
gd block - 'find . -exec cat {} + -exec aws ec2 run-instances --image-id ami-1 {} +'
gd block - 'find . -exec cat {} \; -exec aws ec2 run-instances --image-id ami-1 {} \;'
gd block - 'find . -okdir aws ec2 run-instances --image-id ami-1 {} \;'
gd allow spark-engineer 'find modules -name x -exec grep -l foo {} + -exec cat {} +'
# F5: VAR= assignments are stripped quote-aware, before quote removal.
gd block - "FOO='a b' aws ec2 run-instances --image-id ami-1"
gd block - "A=1 B='c d' aws ec2 run-instances --image-id ami-1"
gd allow - "FOO='a b' sbt check"
# F6: git configuration/command injection (-c non-safe key, --config-env, GIT_CONFIG_*/GIT_PAGER/
# GIT_SSH_COMMAND/GIT_EXTERNAL_DIFF) is refused for every actor; safe display keys stay allowed.
gd block - 'git -c core.sshCommand=./x.sh log'
gd block - 'git -c core.editor=vim log'
gd block - 'git --config-env=http.x=EVIL log'
gd block - 'GIT_CONFIG_COUNT=1 git log'
gd block - 'GIT_SSH_COMMAND=./x.sh git fetch origin'
gd block - 'GIT_PAGER=./x.sh git log'
gd block - 'GIT_EXTERNAL_DIFF=./x.sh git diff'
gd allow domain-engineer 'git -c core.pager=less log'
gd allow - 'git -c color.ui=always log'
gd allow - 'git -c core.quotepath=false log'
# F7: a non-empty literal fragment glued to a parameter expansion inside a floor-family command is
# refused; standalone and path-like expansions in floor-family commands stay allowed.
gd block - 'git push --for${x} origin main'
gd block - 'git show ${x}HEAD'
gd allow spark-engineer 'git show ${ref}'
gd allow spark-engineer 'find ${dir}/sub -name x'
gd allow spark-engineer 'cp pre${x}suf dst'
# F8: brace expansion glued to a prefix/suffix or a .. range that the glue/separate variants cannot
# rebuild; a floor-family brace; and the ANSI-C escaped-quote crossing. (The floor-family brace
# 'aws ec2 {run,}-instances' was already blocked by both guards via the separate variant; it is kept
# as a rule-(a) regression case. The prefix/suffix and .. cases below were pre-repair bypasses.)
gd block - 'aws ec2 {run,}-instances --image-id ami-1'
gd block - 'ter{r,z}aform apply'
gd block - 'ter{a..z}raform apply'
gd block - "cat \$'x\\'\\x74' f"
gd allow - "printf \$'a\\'b'"

# R6 (Phase 11 repair 24): findings N1-N9 of review-report-05. Every block case below marked (*)
# returned rc 0 (bypass) on the pre-repair guard and returns rc 2 now; unmarked block cases are
# coverage the review asked for (they were already refused).
# N1: one command-word normaliser (dequote + basename) for every floor-family test; quoted spans
# are no longer deleted before the family test; comma braces glued to a prefix are refused.
gd block - '/usr/bin/terraform ap${x}'                      # (*) path-named + glued variable
gd block - '"/usr/bin/terraform" de${x}'                    # (*) quoted path + glued variable
gd block - '\terraform ap${x}'
gd block - '"terraform" ap{ply,x}'                          # (*) quoted + prefix comma brace
gd block - '/usr/bin/terraform ap{ply,x}'                   # (*) path-named + prefix comma brace
gd block - '/usr/bin/git push origin -{-force,x}'
gd block spark-engineer 'cat x.{pem,y}'                     # (*) prefix comma brace, no family
# N6: a non-glued floor-family brace refused only by the family rule (no keyword is formed).
gd block - 'git log {HEAD,main}'
gd block - '"git" log {HEAD,main}'                          # (*)
gd block - '/usr/bin/git log {HEAD,main}'                   # (*)
# N8: the family rule is per segment; a benign brace next to a floor-family segment is allowed.
gd allow - 'echo {a,b}; git status'
gd allow - 'ls modules/{core,spark} | git log --oneline -1'
# N2(a): wrappers, rm and aws named by path are normalised.
gd block - '/usr/bin/env -i aws ec2 run-instances --image-id ami-1'            # (*)
gd block - '/usr/bin/xargs rm -rf modules'                                     # (*)
gd block spark-engineer '/bin/rm -rf modules'                                  # (*)
gd block - "/bin/sh -c 'aws ec2 run-instances --image-id ami-1'"               # (*)
gd block domain-engineer '/usr/bin/timeout 5 git commit -m x'                  # (*)
gd allow spark-engineer '/bin/rm -rf modules/spark/target'
# N2(b): any short-option bundle containing c is -c for sh/bash/zsh/dash/ksh/script.
gd block - "bash -lc 'aws ec2 run-instances --image-id ami-1'"                 # (*)
gd block domain-engineer "sh -ec 'git commit -m x'"                            # (*)
gd block - "script -qc 'aws ec2 run-instances --image-id ami-1' /dev/null"     # (*)
gd block - "bash -oc pipefail 'aws ec2 run-instances --image-id ami-1'"        # (*)
gd allow - "bash -lc 'ls -la'"
# N2(c): flock with -c/--command after the lock file is extracted; another option there is refused.
gd block - "flock /tmp/l -c 'aws ec2 run-instances --image-id ami-1'"          # (*)
gd block - "flock /tmp/l --command 'aws ec2 run-instances --image-id ami-1'"   # (*)
gd block - 'flock /tmp/l -x aws ec2 run-instances --image-id ami-1'            # (*)
gd allow - 'flock /tmp/l sbt check'
gd allow - "flock /tmp/l -c 'sbt check'"
# N2(d): a timeout duration that is not strictly numeric is refused.
gd block - 'timeout .5 aws ec2 run-instances --image-id ami-1'                 # (*)
gd block - 'timeout 1e3 aws ec2 run-instances --image-id ami-1'                # (*)
gd block domain-engineer 'timeout .5 git commit -m x'                          # (*)
gd allow - 'timeout 1.5m sbt check'
# N2(e): a predicate-led find continuation is scanned; -delete in a continuation is refused.
gd block - 'find . -exec cat {} \; -name x -exec aws ec2 run-instances --image-id ami-1 {} \;'    # (*)
gd block - 'find . -exec cat {} \; ! -name x -exec aws ec2 run-instances --image-id ami-1 {} \;'  # (*)
gd block - 'find . -exec true {} \; -name x -delete'                           # (*)
gd allow spark-engineer 'find modules -name x -exec grep -l foo {} \; -print'
# N2(f): xargs whose command normalises to empty (or a shell -c with no string) is refused.
gd block - 'cat cmds.txt | xargs env'                                          # (*)
gd block - 'cat cmds.txt | xargs -0 nice'                                      # (*)
gd block - 'cat cmds.txt | xargs sh -c'                                        # (*)
gd block - 'cat cmds.txt | xargs /usr/bin/env FOO=1'                           # (*)
gd allow - 'ls | xargs'
gd allow - 'git ls-files | xargs env FOO=1 wc -l'
# N3: assignment values with backslash escapes, escaped quotes, and quoted separators.
gd block - "FOO='a;b' aws ec2 run-instances --image-id ami-1"                  # (*)
gd block - 'FOO=a\ b aws ec2 run-instances --image-id ami-1'                   # (*)
gd block - 'FOO="a\" b" aws ec2 run-instances --image-id ami-1'                # (*)
gd block domain-engineer "FOO='a|b' git commit -m x"                           # (*)
gd block - 'X="a&b" aws ec2 run-instances --image-id ami-1'                    # (*)
gd block - 'FOO="a b" aws ec2 run-instances --image-id ami-1'                  # N6: double-quoted value
gd allow - "FOO='a;b' sbt check"
gd allow - 'FOO=a\ b sbt check'
gd allow - "grep -n 'a;b' modules"
gd allow spark-engineer 'echo "x | y" && ls'
# N4(a): no option after bash -n / sh -n, for every actor.
gd block spark-engineer 'bash -n -i x.sh'                                      # (*)
gd block - 'sh -n -i scripts/x.sh'                                             # (*)
gd block - 'bash -ni x.sh'                                                     # (*)
gd allow infra-engineer 'sh -n scripts/check.sh'
# N5: every GIT_CONFIG* assignment, GIT_EXEC_PATH and --exec-path are refused for every actor.
gd block - "GIT_CONFIG_PARAMETERS=\"'alias.st=!sh'\" git st"                   # (*)
gd block - 'GIT_EXEC_PATH=./x git log'                                         # (*)
gd block - 'git --exec-path=./x log'                                           # (*)
gd block - 'export GIT_CONFIG_PARAMETERS=x; git log'                           # (*)
gd block - 'GIT_CONFIG_NOSYSTEM=1 git log'                                     # (*)
gd block domain-engineer 'GIT_CONFIG_GLOBAL=./x git log'
# N6: the remaining coverage the review listed.
gd allow $R "grep -rn 'sed -i' .claude/hooks"                                  # finding 9 exemption
gd allow $R "rg -n 'tee|mv' .claude/agents"
gd block $R 'sed -i s/a/b/ .claude/hooks/x.sh'                                 # reviewer write still refused
gd block - 'GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=alias.x GIT_CONFIG_VALUE_0=!sh git x'
gd block - 'GIT_CONFIG_KEY_0=core.pager git log'
gd block - 'GIT_EDITOR=./x.sh git log'
gd block - "git -c 'alias.x=!aws ec2 run-instances' x"                         # quoted ! alias
gd block - "git -c 'color.ui=!x' log"                                          # safe key, ! value
gd block - 'ls; {,x} env'                                                      # caught by the DROP variant only
# N7: the -c scan stops at the git subcommand (except clone); a subcommand's own -c is allowed.
gd allow $R 'git grep -c pat'
gd allow - 'git log -c --oneline -1'
gd allow domain-engineer 'git show -c HEAD'
gd block - 'git clone -c core.sshCommand=./x.sh https://example.invalid/r'
gd block - 'git -c core.editor=vim log -c'
# Found during R6: leading shell reserved words (do, then, !, {, ...) hid the command from section 7.
gd block - 'for x in a; do aws ec2 run-instances --image-id ami-1; done'      # (*)
gd block domain-engineer 'for x in a; do git commit -m x; done'               # (*)
gd block spark-engineer 'if true; then rm -rf modules; fi'                    # (*)
gd block - '! aws ec2 run-instances --image-id ami-1'                         # (*)
gd block - '{ aws ec2 run-instances --image-id ami-1; }'                      # (*)
gd block - 'function f { aws ec2 run-instances --image-id ami-1; }; f'        # (*)
gd block - 'coproc aws ec2 run-instances --image-id ami-1'                    # (*)
gd block - 'find . -exec cat {} \; , -exec aws ec2 run-instances --image-id ami-1 {} \;'  # (*) N2(e) ','-led
gd allow - 'if [ -n "$x" ]; then echo y; fi'
gd allow - 'while read -r l; do echo "$l"; done < f'

# R7 (Phase 11 repair 26): findings N11-N15 of review-report-06 and the rm '..' path. Every block
# case marked (*) returned rc 0 (bypass) on the pre-R7 guard and returns rc 2 now.
# N11/N12: shell -c followed by an option word, a second c-bundle, or -c -- from xargs input.
gd block spark-engineer "bash -lc -c 'rm -rf modules'"                          # (*) N11 earlier bundle, then -c
gd block - "bash -lc -c 'aws ec2 run-instances --image-id ami-1'"               # (*) N11
gd block spark-engineer "bash --rcfile -xc -c 'rm -rf modules'"                 # (*) N11 option argument shaped like a bundle
gd block - "bash -c -- 'aws ec2 run-instances --image-id ami-1'"                # (*) N12 -c -- inline
gd block - "bash -c -x 'aws ec2 run-instances --image-id ami-1'"                # (*) N12 -c -x inline
gd block spark-engineer "sh -c +x 'rm -rf modules'"                             # (*) N12 -c +x inline
gd block - 'cat cmds.txt | xargs sh -c --'                                      # (*) N12 xargs supplies the string
gd block - 'cat cmds.txt | xargs -0 bash -lc --'                                # (*) N12
gd allow - "bash -c 'ls -la' -- x"
gd allow - "sh -c 'echo -c'"
# N13: an unknown long git global option without '=' fails closed; --attr-source and
# --shallow-file take a separate argument.
gd block - "git --attr-source HEAD -c 'alias.x=!sh' x"                          # (*) N13
gd block - 'git --shallow-file f -c core.sshCommand=./x.sh log'                 # (*) N13
gd block domain-engineer 'git --attr-source HEAD commit -m x'                   # (*) N13 subagent gate
gd block domain-engineer 'git --shallow-file f commit -m x'                     # (*) N13 subagent gate
gd block - "git --frobnicate HEAD -c 'alias.x=!sh' x"                           # (*) N13 unknown long option
gd block domain-engineer 'git --frobnicate HEAD commit -m x'                    # (*) N13 unknown long option
gd allow - 'git --no-pager log --oneline -1'
gd allow - 'git -P log --oneline -1'
gd allow domain-engineer 'git -C modules/core log --oneline -1'
gd allow domain-engineer 'git --git-dir=.git --work-tree=. status'
gd allow domain-engineer 'git --git-dir .git log --oneline -1'
gd allow - 'git --attr-source=HEAD log --oneline -1'
gd allow - 'git --version'
# N14: NAME+=value is a leading assignment too.
gd block - 'FOO+=x aws ec2 run-instances --image-id ami-1'                      # (*) N14
gd block spark-engineer 'FOO+=x rm -rf modules'                                 # (*) N14
gd block domain-engineer 'FOO+=x git commit -m x'                               # (*) N14
gd block - 'GIT_EXEC_PATH+=./x git log'                                         # (*) N14
gd block - 'GIT_PAGER+=./x.sh git log'                                          # (*) N14
gd allow - 'FOO+=x sbt check'
# N15: coproc NAME { CMD; }.
gd block - 'coproc N { aws ec2 run-instances --image-id ami-1; }'               # (*) N15
gd block domain-engineer 'coproc N { git commit -m x; }'                        # (*) N15 git_gate word loop
gd block spark-engineer 'coproc N { rm -rf modules; }'                          # (*) N15
# rm '..': a '..' path component is refused even under an allowed generated directory.
gd block spark-engineer 'rm -rf target/..'                                      # (*) rm ..
gd block spark-engineer 'rm -rf modules/spark/target/../src'                    # (*) rm ..
gd block spark-engineer 'rm -rf /tmp/x/../../home'                              # (*) rm ..
gd allow spark-engineer 'rm -rf modules/spark/target/a..b'

# Time budget: a guard that runs out of time refuses (fail closed). The test variable can only
# lower the budget (values above 20 s are ignored).
if printf '%s' '{"tool_name":"Bash","tool_input":{"command":"ls"}}' | SCHOLARCHAIN_GUARD_BUDGET_TEST=0 CLAUDE_PROJECT_DIR="$TMP" "$HOOK_DIR/guard-dangerous.sh" >/dev/null 2>&1; then
  ko "guard-dangerous: an exhausted time budget did not fail closed"; else ok; fi
if printf '%s' '{"tool_name":"Bash","tool_input":{"command":"ls"}}' | SCHOLARCHAIN_GUARD_BUDGET_TEST=999 CLAUDE_PROJECT_DIR="$TMP" "$HOOK_DIR/guard-dangerous.sh" >/dev/null 2>&1; then
  ok; else ko "guard-dangerous: a raised test budget changed an ordinary verdict"; fi

# WRITE_RE (constitutional files) for writer agents: new write and exec forms.
gd block build-engineer 'sort -o .claude/agents/x.md in.txt'
gd block build-engineer 'sort --output=CLAUDE.md in.txt'
gd block build-engineer 'uniq in.txt docs/agents.md'
gd block build-engineer 'git diff --output=.claude/settings.json'
gd block build-engineer 'tree -o .mcp.json'
gd block build-engineer 'python3 x.py .claude/settings.json'
gd block build-engineer 'perl x.pl CLAUDE.md'
gd block build-engineer 'node x.js .claude/hooks/x.sh'
gd block build-engineer 'bash x.sh .claude/agents/x.md'
gd block build-engineer 'sh -c "true" .claude/hooks/x.sh'
gd block build-engineer 'm\v x .claude/agents/x.md'
gd block build-engineer 'python3 -m json.tool in.json .claude/settings.json'
gd block build-engineer 'find .claude -fprint .claude/x'
gd block build-engineer 'rg --pre ./x.sh pat .claude/hooks'
gd block build-engineer 'curl -o .claude/settings.json https://example.invalid/x'
gd block test-engineer 'sort -o docs/agent-runs/phase-11/x.md in.txt'
gd block documentation-engineer 'uniq a docs/assignment/scholarchain-spec.md'
gd allow build-engineer 'bash .claude/hooks/validate-agent-files.sh'
gd allow build-engineer '.claude/hooks/validate-agent-files.sh'
gd allow build-engineer 'bash -n .claude/hooks/guard-dangerous.sh'
gd allow build-engineer 'python3 -m json.tool .claude/settings.json'
gd allow build-engineer 'cat CLAUDE.md | sort | uniq -c'
gd allow build-engineer 'sort -o target/x.txt modules/a.txt'
gd allow factory-engineer 'sort -o .claude/x.txt in.txt'
# Background separator now splits segments for every actor.
gd block domain-engineer 'ls & git commit -m x'
gd block - 'ls & rm -rf modules'
gd allow - 'sbt check 2>&1 | tail -n 5'
gd allow - 'ls >/dev/null 2>&1 &'
gd block - 'jq -n env'
gd block - 'jq -n "$ENV"'
gd allow - 'jq .name package.json'

# Existing floor (must still hold).
gd block - "echo 'terraform destroy'"
gd block - 'terraform -chdir=infra/terraform apply -auto-approve'
gd block - 'git push --force origin main'
gd block - 'git push origin +main'
gd block - 'cat .env'
gd block - 'aws s3 rb s3://scholarchain-raw --force'
gd block - 'aws s3 rm s3://scholarchain-raw/ --recursive'
gd block - 'aws dynamodb delete-table --table-name RunLedger'
gd block - 'aws neptune delete-db-cluster --db-cluster-identifier sc'
gd block - 'aws s3vectors delete-index --vector-bucket-name v --index-name i'
gd block - 'aws s3vectors delete-vector-bucket --vector-bucket-name v'
# Phase 17 W2: the explicit S3 Vectors rule, with its own message, for every delete operation.
S3V_MSG='S3 Vectors deletion denied'
gd block - 'aws s3vectors delete-vectors --vector-bucket-name v --index-name i --keys k1'
gd block - 'aws s3vectors delete-vector-bucket-policy --vector-bucket-name v'
gdmsg - "$S3V_MSG" 'aws s3vectors delete-index --vector-bucket-name v --index-name i'
gdmsg - "$S3V_MSG" 'aws s3vectors delete-vector-bucket --vector-bucket-name v'
gdmsg - "$S3V_MSG" 'aws s3vectors delete-vectors --vector-bucket-name v --index-name i --keys k1'
gdmsg - "$S3V_MSG" 'aws s3vectors delete-vector-bucket-policy --vector-bucket-name v'
gdmsg - "$S3V_MSG" 'aws --region us-east-1 s3vectors delete-index --vector-bucket-name v --index-name i'
gdmsg infra-engineer "$S3V_MSG" 'aws s3vectors "delete-vectors" --vector-bucket-name v --index-name i --keys k1'
gdmsg deploy-engineer "$S3V_MSG" "aws 's3vectors' delete-index --vector-bucket-name v --index-name i"
gdmsg incident-responder "$S3V_MSG" 'aws s3vectors list-indexes --vector-bucket-name v; aws s3vectors delete-vector-bucket --vector-bucket-name v'
# Spliced forms: the first rule that matches the raw text or a rewrite fires (for delete-vec''tors the
# generic delete-* rule already matches the raw text), so these assert the block, not the message.
gd block - "aws s3vectors delete-vec''tors --vector-bucket-name v --index-name i --keys k1"
gd block - 'aws s3vectors del\ete-index --vector-bucket-name v --index-name i'
gd block - 'aws s3vectors "delete"-vector-bucket --vector-bucket-name v'
gd block - 'bash -c "aws s3vectors delete-index --vector-bucket-name v --index-name i"'
# Read-only S3 Vectors inspection stays allowed.
gd allow - 'aws s3vectors list-indexes --vector-bucket-name v'
gd allow - 'aws s3vectors get-index --vector-bucket-name v --index-name i'
gd allow - 'aws s3vectors list-vector-buckets'
gd allow infra-engineer 'aws s3vectors get-vector-bucket --vector-bucket-name v'
gd block - 'aws ecr delete-repository --repository-name sc --force'
gd block - 'aws kms schedule-key-deletion --key-id k'
gd block - 'aws emr terminate-clusters --cluster-ids j-1'
gd block - 'aws emr modify-instance-groups --instance-groups InstanceGroupId=ig-1,InstanceCount=200'
gd block - 'aws ecs update-service --cluster c --service s --desired-count 100'
gd block - 'rm -rf modules'
gd block infra-engineer './scripts/deploy.sh dev'
gd block deploy-engineer 'bash scripts/cleanup.sh'
gd block build-engineer 'sed -i s/a/b/ .claude/agents/build-engineer.md'
gd block build-engineer 'touch .claude/.last-test-run'
gd block domain-engineer 'git commit -m x'
gd block $R 'sbt test'
gd allow - 'git status --porcelain'
gd allow - 'sbt check'
gd allow - 'aws s3 ls s3://scholarchain-raw/'
gd allow - 'rm -rf modules/core/target'
gd allow deploy-engineer './scripts/deploy.sh dev'

# ------------------------------------------------------------------ D4 (Phase 12 repair 05): gated operational scripts
# (a) Non-executing checks on gated scripts are allowed for every actor. Every executing form stays
# bound to its operator, and the allowance cannot carry an executing segment.
D4I=infra-engineer; D4D=deploy-engineer
# Allowed: the owner's syntax checks and read-only readers (these would fail if the allowance were missing).
gd allow $D4I 'bash -n scripts/deploy.sh'
gd allow $D4I 'sh -n scripts/cleanup.sh'
gd allow $D4I 'bash -n scripts/deploy.sh scripts/rollback.sh scripts/run-bounded-pipeline.sh scripts/run-experiment.sh scripts/cleanup.sh'
gd allow $D4I 'shellcheck -x scripts/cleanup.sh'
gd allow $D4I 'shellcheck -x -P SCRIPTDIR -S style scripts/deploy.sh scripts/rollback.sh scripts/run-bounded-pipeline.sh scripts/cleanup.sh'
gd allow $D4I 'shellcheck --external-sources --severity=style --format=gcc --enable=all -e SC1091 scripts/cleanup.sh'
gd allow $D4I 'shellcheck -xa -fgcc -Cnever scripts/deploy.sh'
gd allow $D4I 'shellcheck scripts/*.sh scripts/lib/*.sh'
gd allow $D4I 'for f in scripts/deploy.sh scripts/cleanup.sh; do bash -n "$f" && shellcheck -x "$f" || echo "FAIL $f"; done'
gd allow $D4I 'for f in scripts/*.sh; do bash -n "$f"; done'
gd allow $D4I 'if bash -n scripts/deploy.sh; then echo ok; fi'
gd allow $D4I 'cd /repo && bash -n scripts/deploy.sh 2>&1; echo "rc=$?"'
gd allow $D4I 'bash -n scripts/deploy.sh >/dev/null 2>&1'
gd allow $D4I 'cat scripts/cleanup.sh'
gd allow $D4I 'sed -n 1,40p scripts/cleanup.sh'
gd allow $D4I 'grep -n dry-run scripts/cleanup.sh | head -n 5'
gd allow $D4I 'head -n 20 scripts/deploy.sh'
gd allow $D4I 'tail -n 20 scripts/rollback.sh'
gd allow $D4I 'wc -l scripts/deploy.sh scripts/rollback.sh'
gd allow $D4I 'sha256sum scripts/deploy.sh scripts/cleanup.sh'
gd allow $D4I 'diff scripts/deploy.sh scripts/rollback.sh'
gd allow $D4I 'git diff -- scripts/cleanup.sh'
gd allow $D4I 'git show HEAD:scripts/deploy.sh'
gd allow $D4I 'git log --oneline -- scripts/deploy.sh'
gd allow $D4I "git log --format='%h -> %s' -- scripts/deploy.sh"
gd allow $D4I 'test -x scripts/deploy.sh'
gd allow $D4I '[[ -x scripts/deploy.sh ]] && echo ok'
gd allow $D4I 'cat scripts/deploy.sh | bash -n'
gd allow $D4I 'cat scripts/cleanup.sh | jq -R .'
gd allow $D4I 'S=scripts/deploy.sh; bash -n "$S"'
gd allow $R 'shellcheck -x scripts/cleanup.sh'
gd allow $R 'shellcheck -x -P SCRIPTDIR -S style scripts/deploy.sh scripts/cleanup.sh'
gd allow $R 'bash -n scripts/deploy.sh'
gd allow $R 'sed -n 1,40p scripts/cleanup.sh'
gd allow $R 'git diff -- scripts/deploy.sh'
gd allow - 'bash -n scripts/cleanup.sh'
gd allow incident-responder 'shellcheck -x scripts/rollback.sh'
gd allow documentation-engineer 'grep -n Usage scripts/cleanup.sh'
gd allow $D4D 'cat scripts/cleanup.sh'
# Unrelated commands with globs, arithmetic, quoted patterns or quoted '>' are unaffected.
gd allow $D4I 'echo $((3 * 4)); sbt check'
gd allow $D4I "grep -E '[a-z]*' file.txt | xargs echo"
gd allow $D4I 'chmod +x scripts/*.sh'
gd allow $D4I "find . -name '*.scala' | xargs wc -l"
gd allow $D4I 'ls modules/*/src; sbt test'
gd allow $D4I './scripts/plan.sh --env course'
gd allow $D4I './scripts/smoke-test.sh --env course'
# A glob counts only when it can reach the gated scripts' directory.
gd allow factory-engineer 'for f in .claude/hooks/*.sh; do bash -n "$f"; done; jq empty .claude/settings.json'
gd allow $D4I 'shellcheck scripts/lib/*.sh && sbt check'
gd block $D4I 'cd scripts && bash ./clean*'
gd block $D4I 'bash ../scripts/clean*'
gd block $D4I 'bash s*/clean*'
gd block $D4I 'for f in ./*.sh; do bash "$f"; done'
# Refused: every executing form, as before D4.
gd block $D4I 'bash scripts/deploy.sh'
gd block $D4I './scripts/deploy.sh --env course'
gd block $D4I 'scripts/rollback.sh --env course'
gd block $D4I 'source scripts/deploy.sh'
gd block $D4I '. scripts/deploy.sh'
gd block $D4I 'env scripts/deploy.sh'
gd block $D4I 'timeout 30 scripts/deploy.sh --env course'
gd block $D4I 'nohup scripts/rollback.sh &'
gd block $D4I 'coproc scripts/deploy.sh'
gd block $D4I 'function f { scripts/deploy.sh; }; f'
gd block $D4I 'eval "bash -n scripts/deploy.sh; bash scripts/deploy.sh"'
gd block $D4I "sh -c 'bash scripts/deploy.sh'"
gd block $D4I 'find scripts -name deploy.sh -exec bash {} ;'
gd block $D4I "find scripts -name '*.sh' -exec bash {} +"
gd block $D4I 'scripts/run-experiment.sh x'
gd block $D4I 'scripts/archive-evidence.sh'
gd block $D4I 'export S=scripts/deploy.sh'
# Refused: executing forms that passed the guard before D4 (basename without scripts/, globs, braces,
# a stripped assignment, and "inspection" tools that run a command).
gd block $D4I 'cd scripts && ./cleanup.sh --env course --execute'
gd block $D4I './scripts/clean*.sh --env course --execute'
gd block $D4I 'bash scripts/clean?p.sh --env course --execute'
gd block $D4I 'bash scripts/{clean*,x}'
gd block $D4I 'bash scripts/{cleanup.sh,x}'
gd block $D4I 'bash scripts/clean""*'
gd block $D4I "bash scripts/de''ploy.sh"
gd block $D4I 'bash scripts/de\ploy.sh'
gd block $D4I 'BASH_ENV=scripts/deploy.sh bash scripts/plan.sh'
gd block $D4I 'env BASH_ENV=scripts/deploy.sh bash -n x.sh'
gd block $D4I 'git difftool -x scripts/deploy.sh HEAD'
gd block $D4I 'rg --pre scripts/deploy.sh x .'
gd block $D4I 'less scripts/deploy.sh'
# Refused: abuse of the allowance through a pipe, loop variable, assignment, substitution or copy.
gd block $D4I 'cat scripts/cleanup.sh | bash'
gd block $D4I 'cat scripts/cleanup.sh | /bin/bash'
gd block $D4I 'cat scripts/cleanup.sh | b\ash'
gd block $D4I 'cat scripts/cleanup.sh | { bash; }'
gd block $D4I 'cat scripts/cleanup.sh | (bash)'
gd block $D4I 'cat scripts/cleanup.sh | exec bash'
gd block $D4I 'cat scripts/cleanup.sh | sh -s'
gd block $D4I 'cat scripts/cleanup.sh | sed e'
gd block $D4I "cat scripts/cleanup.sh | awk '{system(\$0)}'"
gd block $D4I 'cat scripts/cleanup.sh | sort --compress-program=sh'
gd block $D4I "cat scripts/cleanup.sh | python3 -c 'import os,sys; os.system(sys.stdin.read())'"
gd block $D4I 'ls scripts/cleanup.sh | xargs bash'
gd block $D4I 'printf "%s\n" scripts/deploy.sh | xargs bash'
gd block $D4I 'echo scripts/deploy.sh | sh'
gd block $D4I "find scripts -name '*.sh' | xargs bash"
gd block $D4I 'for f in scripts/*.sh; do bash "$f"; done'
gd block $D4I 'for f in scripts/deploy.sh; do "$f"; done'
gd block $D4I 'S=scripts/deploy.sh; bash "$S"'
gd block $D4I 'bash $(ls scripts/deploy.sh)'
gd block $D4I 'bash <(cat scripts/deploy.sh)'
gd block $D4I 'cat scripts/deploy.sh >(bash)'
gd block $D4I 'bash -n scripts/deploy.sh; bash scripts/deploy.sh'
gd block $D4I 'bash -n scripts/deploy.sh && scripts/deploy.sh'
gd block $D4I 'bash -n scripts/deploy.sh & scripts/deploy.sh'
gd block $D4I "$(printf 'bash -n scripts/deploy.sh\nbash scripts/deploy.sh')"
gd block $D4I 'shellcheck -x scripts/deploy.sh;scripts/deploy.sh'
gd block $D4I 'cat scripts/deploy.sh > /tmp/x.sh'
gd block $D4I 'shellcheck -f diff scripts/deploy.sh > /tmp/p.diff'
gd block $D4I 'bash -n scripts/deploy.sh 3>/tmp/x'
gd block $D4I 'cat scripts/deploy.sh | tee /tmp/x.sh'
# Refused: options of the allowed tools that execute, write, or are not on the allowlist.
gd block $D4I 'bash -ni scripts/deploy.sh'
gd block $D4I 'bash -n -i scripts/deploy.sh'
gd block $D4I 'bash -n scripts/deploy.sh -i'
gd block $D4I 'bash -n -- scripts/deploy.sh'
gd block $D4I "sed -n 'e scripts/deploy.sh' README.md"
gd block $D4I "sed -n '1e scripts/deploy.sh' README.md"
gd block $D4I "sed -n 1p -e 'e scripts/deploy.sh' README.md"
gd block $D4I 'sed -n 1w/tmp/x scripts/deploy.sh'
gd block $D4I 'shellcheck --frobnicate scripts/deploy.sh'
gd block $D4I 'shellcheck -Z scripts/deploy.sh'
gd block $D4I 'git -c core.pager=x log scripts/deploy.sh'
gd block $R 'shellcheck --frobnicate scripts/deploy.sh'
gd block $R 'shellcheck -x scripts/deploy.sh > out.txt'
gd block $R 'less scripts/deploy.sh'
gd block $R 'cat scripts/cleanup.sh | bash'
# (b) deploy-engineer may run exactly 'scripts/cleanup.sh --env ENV --dry-run [--var-file F.tfvars]...'
# as the whole tool call. Every other cleanup form is refused for every agent.
gd allow $D4D 'scripts/cleanup.sh --env course --dry-run'
gd allow $D4D './scripts/cleanup.sh --env course --dry-run'
gd allow $D4D './scripts/cleanup.sh --env course --dry-run --var-file infra/terraform/environments/course-all-toggles.tfvars'
gd block $D4D './scripts/cleanup.sh --env course --dry-run --execute'
gd block $D4D './scripts/cleanup.sh --env course --execute --dry-run'
gd block $D4D './scripts/cleanup.sh --env course --execute --confirm course/123456789012'
gd block $D4D './scripts/cleanup.sh --env course'
gd block $D4D './scripts/cleanup.sh --dry-run --env course'
gd block $D4D './scripts/cleanup.sh --env course --dry-run --help'
gd block $D4D './scripts/cleanup.sh --env course --dry-run --var-file ../x.tfvars'
gd block $D4D './scripts/cleanup.sh --env course --dry-run --var-file infra/../x.tfvars'
gd block $D4D './scripts/cleanup.sh --env course --dry-run --var-file x.json'
gd block $D4D './scripts/cleanup.sh --env course --dry-run --var-file $F'
gd block $D4D "./scripts/cleanup.sh --env 'course' --dry-run"
gd block $D4D './scripts/cleanup.sh --env Course --dry-run'
gd block $D4D 'bash scripts/cleanup.sh --env course --dry-run'
gd block $D4D 'sh ./scripts/cleanup.sh --env course --dry-run'
gd block $D4D 'timeout 600 ./scripts/cleanup.sh --env course --dry-run'
gd block $D4D 'AWS_PROFILE=x ./scripts/cleanup.sh --env course --dry-run'
gd block $D4D './scripts/cleanup.sh --env course --dry-run | tee reports/deployments/c.txt'
gd block $D4D './scripts/cleanup.sh --env course --dry-run > reports/deployments/c.txt'
gd block $D4D './scripts/cleanup.sh --env course --dry-run && echo ok'
gd block $D4D './scripts/cleanup.sh --env course --dry-run; ./scripts/cleanup.sh --env course --execute'
gd block $D4D "$(printf './scripts/cleanup.sh --env course --dry-run\n./scripts/cleanup.sh --env course --execute')"
gd block $D4D 'cd scripts && ./cleanup.sh --env course --dry-run'
gd block $D4D '/abs/path/scripts/cleanup.sh --env course --dry-run'
gd block $D4D './scripts/clean*.sh --env course --dry-run'
gd block $D4D 'bash scripts/*.sh'
gd block $D4D 'echo ./scripts/cleanup.sh --env course --dry-run | bash'
gd block $D4I 'scripts/cleanup.sh --env course --dry-run'
gd block $R 'scripts/cleanup.sh --env course --dry-run'
gd block - 'scripts/cleanup.sh --env course --dry-run'
gd block incident-responder './scripts/cleanup.sh --env course --dry-run'
# Operator flows are unchanged.
gd allow $D4D './scripts/deploy.sh --env course'
gd allow $D4D './scripts/deploy.sh --env course 2>&1 | tee reports/deployments/d.log'
gd allow $D4D './scripts/run-bounded-pipeline.sh --env course'
gd allow incident-responder './scripts/rollback.sh --env course'
gd allow experiment-engineer './scripts/run-experiment.sh experiments/e1/manifest.yaml'
gd allow spark-engineer './scripts/run-bounded-pipeline.sh --local'
gd block spark-engineer './scripts/run-bounded-pipeline.sh --env course'

# AWS CLI credential and URL rules (2026-11-08, shared with aws-mcp): a superset of the old list.
gd block - 'aws ec2 get-password-data --instance-id i-1'
gd block - 'aws redshift-serverless get-credentials --workgroup-name w'
gd block - 'aws redshift get-cluster-credentials-with-iam --cluster-identifier c'
gd block - 'aws ecr get-download-url-for-layer --repository-name r --layer-digest sha256:0'
gd block - 'aws quicksight get-dashboard-embed-url --aws-account-id 1 --dashboard-id d --identity-type IAM'
gd block - 'aws ssm get-parameters-by-path --path /sc --with-decryption'
gd block - 'aws secretsmanager batch-get-secret-value --secret-id-list a'
gd block - 'aws sts get-session-token'
gd allow - 'aws sts get-caller-identity'
gd allow - 'aws ssm get-parameters-by-path --path /sc'
gd allow - 'aws ec2 describe-vpcs --region us-east-1'
gd allow - 'aws iam get-access-key-last-used --access-key-id AKIAEXAMPLE'

# ------------------------------------------------------------------ guard-dangerous.sh: aws-mcp (section 4b)
# Synthetic tool input only: the guard parses the code with Python's ast module and never runs it.
# gm <allow|block> <actor|-> <tool suffix> <code>      tool_input is {"code": CODE}
# gmj <allow|block> <actor|-> <full tool name> <JSON>  tool_input is the given JSON object
gm_run() {
  local want=$1 label=$2 json=$3 rc
  printf '%s' "$json" | CLAUDE_PROJECT_DIR="$TMP" "$HOOK_DIR/guard-dangerous.sh" >/dev/null 2>&1; rc=$?
  if [[ "$want" == block && $rc -eq 2 ]] || [[ "$want" == allow && $rc -eq 0 ]]; then ok
  else ko "guard-dangerous aws-mcp: expected $want (rc $rc): $label"; fi
}
gm() {
  local json
  json=$(jq -nc --arg t "mcp__aws-mcp__$3" --arg c "$4" --arg a "$2" \
    '{tool_name:$t,tool_input:{code:$c}} + (if $a == "-" then {} else {agent_id:"t1",agent_type:$a} end)')
  gm_run "$1" "actor=$2 $3: $4" "$json"
}
gmj() {
  local json
  json=$(jq -nc --arg t "$3" --argjson i "$4" --arg a "$2" \
    '{tool_name:$t,tool_input:$i} + (if $a == "-" then {} else {agent_id:"t1",agent_type:$a} end)')
  gm_run "$1" "actor=$2 $3: $4" "$json"
}
RS=aws___run_script
# Allowed: literal call_boto3 calls to read-only operations (the CLI policy, translated).
gm allow - $RS 'r = await call_boto3(service_name="ec2", operation_name="DescribeVpcs", region_name="us-east-1", params={"MaxResults": 5})
print(r)'
gm allow - $RS 'print(await call_boto3(service_name="s3", operation_name="ListBuckets"))'
gm allow - $RS 'print(await call_boto3(service_name="sts", operation_name="GetCallerIdentity"))'
gm allow infra-engineer $RS 'print(await call_boto3(service_name="neptune", operation_name="DescribeDBClusters", region_name="us-east-1"))'
gm allow infra-engineer $RS 'print(await call_boto3(service_name="s3", operation_name="ListObjectsV2", params={"Bucket": "scholarchain-raw", "MaxKeys": 10}))'
gm allow deploy-engineer $RS 'print(await call_boto3(service_name="ecs", operation_name="DescribeServices", params={"cluster": "c", "services": ["s"]}))'
gm allow incident-responder $RS 'print(await call_boto3(service_name="logs", operation_name="FilterLogEvents", params={"logGroupName": "/sc/api", "limit": 50}))'
gm allow incident-responder $RS 'print(await call_boto3(service_name="logs", operation_name="StartQuery", params={"logGroupName": "/sc/api", "startTime": 1, "endTime": 2, "queryString": "fields @message"}))'
gm allow - $RS 'print(await call_boto3(service_name="dynamodb", operation_name="Query", params={"TableName": "RunLedger", "KeyConditionExpression": "pk = :p", "ExpressionAttributeValues": {":p": {"S": "r1"}}}))'
gm allow - $RS 'print(await call_boto3(service_name="ssm", operation_name="GetParameter", params={"Name": "/sc/endpoint"}))'
gm allow - $RS 'import json
async def vpcs(region):
    return await call_boto3(service_name="ec2", operation_name="DescribeVpcs", region_name=region)
for region in ["us-east-1", "us-west-2"]:
    r = await vpcs(region)
    print(json.dumps([v["VpcId"] for v in r.get("Vpcs", [])], default=str))'
# Blocked: mutating, destructive, credential- or URL-minting operations (same policy as the CLI).
gm block - $RS 'await call_boto3(service_name="s3", operation_name="DeleteBucket", params={"Bucket": "scholarchain-raw"})'
gm block - $RS 'await call_boto3(service_name="s3", operation_name="PutObject", params={"Bucket": "b", "Key": "k", "Body": "x"})'
gm block - $RS 'await call_boto3(service_name="emr", operation_name="TerminateJobFlows", params={"JobFlowIds": ["j-1"]})'
gm block - $RS 'await call_boto3(service_name="secretsmanager", operation_name="GetSecretValue", params={"SecretId": "x"})'
gm block - $RS 'await call_boto3(service_name="ecr", operation_name="GetAuthorizationToken")'
gm block - $RS 'await call_boto3(service_name="sts", operation_name="GetSessionToken")'
gm block - $RS 'await call_boto3(service_name="sts", operation_name="AssumeRole", params={"RoleArn": "arn:aws:iam::1:role/x", "RoleSessionName": "s"})'
gm block - $RS 'await call_boto3(service_name="ec2", operation_name="GetPasswordData", params={"InstanceId": "i-1"})'
gm block - $RS 'await call_boto3(service_name="redshift-serverless", operation_name="GetCredentials")'
gm block - $RS 'await call_boto3(service_name="ecr", operation_name="GetDownloadUrlForLayer", params={"repositoryName": "r", "layerDigest": "sha256:0"})'
gm block - $RS 'await call_boto3(service_name="ssm", operation_name="GetParameter", params={"Name": "/sc/db", "WithDecryption": True})'
gm block - $RS 'await call_boto3(service_name="ssm", operation_name="GetParametersByPath", params={"Path": "/sc", "WithDecryption": True})'
gm block - $RS 'await call_boto3(service_name="dynamodb", operation_name="DeleteTable", params={"TableName": "RunLedger"})'
gm block - $RS 'await call_boto3(service_name="dynamodb", operation_name="PutItem", params={"TableName": "t", "Item": {}})'
gm block - $RS 'await call_boto3(service_name="dynamodb", operation_name="BatchWriteItem", params={"RequestItems": {}})'
gm block - $RS 'await call_boto3(service_name="neptune", operation_name="DeleteDBCluster", params={"DBClusterIdentifier": "sc"})'
gm block - $RS 'await call_boto3(service_name="s3vectors", operation_name="DeleteIndex", params={"vectorBucketName": "v", "indexName": "i"})'
gm block - $RS 'await call_boto3(service_name="s3vectors", operation_name="DeleteVectorBucket", params={"vectorBucketName": "v"})'
# Phase 17 W2: every S3 Vectors delete operation, and the explicit rule's message (with the
# call_boto3 label) is the one that fires for the translated operation.
gm block - $RS 'await call_boto3(service_name="s3vectors", operation_name="DeleteVectors", params={"vectorBucketName": "v", "indexName": "i", "keys": ["k1"]})'
gm block - $RS 'await call_boto3(service_name="s3vectors", operation_name="DeleteVectorBucketPolicy", params={"vectorBucketName": "v"})'
gmmsg() {
  local json err rc
  json=$(jq -nc --arg t "mcp__aws-mcp__$3" --arg c "$4" --arg a "$1" \
    '{tool_name:$t,tool_input:{code:$c}} + (if $a == "-" then {} else {agent_id:"t1",agent_type:$a} end)')
  err=$(printf '%s' "$json" | CLAUDE_PROJECT_DIR="$TMP" "$HOOK_DIR/guard-dangerous.sh" 2>&1 >/dev/null); rc=$?
  if [[ $rc -eq 2 && "$err" == *"$2"* ]]; then ok
  else ko "guard-dangerous aws-mcp: expected block with message '$2' (rc $rc) actor=$1 $3: $4"; fi
}
gmmsg - "S3 Vectors deletion denied (call_boto3 s3vectors DeleteIndex)" $RS 'await call_boto3(service_name="s3vectors", operation_name="DeleteIndex", params={"vectorBucketName": "v", "indexName": "i"})'
gmmsg infra-engineer "S3 Vectors deletion denied (call_boto3 s3vectors DeleteVectorBucket)" $RS 'await call_boto3(service_name="s3vectors", operation_name="DeleteVectorBucket", params={"vectorBucketName": "v"})'
gmmsg deploy-engineer "S3 Vectors deletion denied (call_boto3 s3vectors DeleteVectors)" $RS 'await call_boto3(service_name="s3vectors", operation_name="DeleteVectors", params={"vectorBucketName": "v", "indexName": "i", "keys": ["k1"]})'
gmmsg incident-responder "S3 Vectors deletion denied (call_boto3 s3vectors DeleteVectorBucketPolicy)" $RS 'await call_boto3(service_name="s3vectors", operation_name="DeleteVectorBucketPolicy", params={"vectorBucketName": "v"})'
gm allow - $RS 'print(await call_boto3(service_name="s3vectors", operation_name="ListIndexes", params={"vectorBucketName": "v"}))'
gm allow infra-engineer $RS 'print(await call_boto3(service_name="s3vectors", operation_name="GetIndex", params={"vectorBucketName": "v", "indexName": "i"}))'
gm allow - $RS 'print(await call_boto3(service_name="s3vectors", operation_name="ListVectorBuckets"))'
gm block - $RS 'await call_boto3(service_name="ecr", operation_name="DeleteRepository", params={"repositoryName": "sc", "force": True})'
gm block - $RS 'await call_boto3(service_name="kms", operation_name="ScheduleKeyDeletion", params={"KeyId": "k"})'
gm block - $RS 'await call_boto3(service_name="emr", operation_name="ModifyInstanceGroups", params={})'
gm block - $RS 'await call_boto3(service_name="ecs", operation_name="UpdateService", params={"cluster": "c", "service": "s", "desiredCount": 100})'
gm block - $RS 'await call_boto3(service_name="ec2", operation_name="RunInstances", params={"ImageId": "ami-1", "MinCount": 1, "MaxCount": 1})'
gm block - $RS 'print(await call_boto3(service_name="ec2", operation_name="DescribeVpcs"))
await call_boto3(service_name="s3", operation_name="DeleteBucket", params={"Bucket": "b"})'
# Blocked: names that are not plain literals, or call_boto3 used other than as a direct call.
gm block - $RS 'await call_boto3(service_name="s3", operation_name="Delete" + "Bucket", params={"Bucket": "b"})'
gm block - $RS 'v = "Bucket"
await call_boto3(service_name="s3", operation_name=f"Delete{v}", params={"Bucket": "b"})'
gm block - $RS 'op = "ListBuckets"
await call_boto3(service_name="s3", operation_name=op)'
gm block - $RS 'svc = "s3"
await call_boto3(service_name=svc, operation_name="ListBuckets")'
gm block - $RS 'await call_boto3("s3", "ListBuckets")'
gm block - $RS 'kw = {"service_name": "s3", "operation_name": "DeleteBucket"}
await call_boto3(**kw)'
gm block - $RS 'await call_boto3(service_name="s3", operation_name="ListBuckets", client="x")'
gm block - $RS 'await call_boto3(service_name="S3", operation_name="ListBuckets")'
gm block - $RS 'await call_boto3(service_name="s3", operation_name="list_buckets")'
gm block - $RS 'f = call_boto3
await f(service_name="s3", operation_name="DeleteBucket")'
gm block - $RS 'fs = [call_boto3]
await fs[0](service_name="s3", operation_name="DeleteBucket")'
gm block - $RS 'await getattr(x, "call_boto3")(service_name="s3", operation_name="DeleteBucket")'
gm block - $RS 'g = getattr
print(g)'
gm block - $RS 'await globals()["call_" + "boto3"](service_name="s3", operation_name="ListBuckets")'
gm block - $RS 'print("call_boto3")'
gm block - $RS 'r = await aws_mcp.list_resources(region="us-east-1")'
gm block - $RS 'from aws_mcp import helpers'
gm block - $RS 'eval("1")'
gm block - $RS 'exec("print(1)")'
gm block - $RS 'c = compile("1", "x", "eval")'
gm block - $RS '__import__("os").system("id")'
gm block - $RS 'import importlib'
gm block - $RS 'import boto3
boto3.client("s3").list_buckets()'
gm block - $RS 'import os'
gm block - $RS 'import json.decoder'
gm block - $RS 'print(session.client("s3"))'
gm block - $RS 'print(().__class__)'
gm block - $RS 'print("{0.__class__}".format(1))'
gm block - $RS 'r = {}
r.generate_presigned_url("get_object", Params={})'
gm block - $RS 'class A:
    pass'
gm block - $RS 'def f(:'
gm block - $RS '   '
gm block - $RS "$(printf 'x = 1\n%.0s' {1..4000})"
# Blocked: the shell floor text rules also run on the code.
gm block - $RS 'print("~/.aws/credentials")'
gm block - $RS 'q = "g.V().drop()"
print(q)'
# Tool, field and actor fences.
gmj block - mcp__aws-mcp__aws___get_presigned_url '{"bucket":"b","key":"k","method":"get_object"}'
gmj block infra-engineer mcp__aws-mcp__aws___get_presigned_url '{"bucket":"b","key":"k"}'
gmj block - mcp__aws-mcp__aws___run_script '{"code":"print(1)","aws_profile":"admin"}'
gmj block - mcp__aws-mcp__aws___run_script '{"code":"print(1)","files":["x"]}'
gmj block - mcp__aws-mcp__aws___run_script '{}'
gmj block - mcp__aws-mcp__aws___call_aws '{"cli_command":"aws ec2 describe-vpcs"}'
gmj block - mcp__aws-mcp__aws___get_tasks '{"task_id":"t-1","action":"cancel"}'
gmj allow - mcp__aws-mcp__aws___get_tasks '{"task_id":"t-1"}'
gmj allow incident-responder mcp__aws-mcp__aws___get_tasks '{"task_ids":["t-1","t-2"]}'
gmj allow infra-engineer mcp__aws-mcp__aws___search_documentation '{"search_phrase":"S3 Vectors index limits"}'
gmj allow infra-engineer mcp__aws-mcp__aws___read_documentation '{"url":"https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors.html"}'
gmj allow infra-engineer mcp__aws-mcp__aws___retrieve_skill '{"skill_name":"x"}'
gmj allow - mcp__aws-mcp__aws___list_regions '{}'
gmj allow - mcp__aws-mcp__aws___get_regional_availability '{"resource_type":"product","filters":["Amazon Neptune"]}'
gm block spark-engineer $RS 'print(await call_boto3(service_name="ec2", operation_name="DescribeVpcs"))'
gm block code-reviewer $RS 'print(await call_boto3(service_name="ec2", operation_name="DescribeVpcs"))'
gmj block documentation-engineer mcp__aws-mcp__aws___search_documentation '{"search_phrase":"x"}'
# The retired aws-api server stays matched and is refused for every actor and input.
gmj block - mcp__aws-api__call_aws '{"cli_command":"aws ec2 describe-vpcs"}'
gmj block infra-engineer mcp__aws-api__call_aws '{"cli_command":"aws dynamodb delete-table --table-name t"}'
gmj block - mcp__aws-api__suggest_aws_commands '{"query":"list buckets"}'

# ------------------------------------------------------------------ format-scala.sh
FR="$TMP/fmt-root"; FB="$TMP/fmt-bin"
mkdir -p "$FR/project/target" "$FR/modules/spark/src/main/scala/my dir" "$FB"
echo 'version = "3.11.5"' >"$FR/.scalafmt.conf"
echo '// build' >"$FR/build.sbt"
# Fake sbt: records its arguments and simulates formatter behaviors selected by FAKE_SBT_MODE.
cat >"$FB/sbt" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$FAKE_SBT_LOG"
cmd=${2:-}
path=${cmd#*scalafmtOnly \"}; path=${path%\"}
case "$FAKE_SBT_MODE" in
  ws) sed -i 's/  */ /g' "$path" ;;
  empty) : >"$path" ;;
  newline) printf '\n' >"$path" ;;
  truncate) head -c 20 "$path" >"$path.t" && mv "$path.t" "$path" ;;
  fail) exit 1 ;;
  clobber-real)
    real="$FAKE_ROOT/${path#"$FAKE_ROOT"/target/format-scala/*/}"
    : >"$real" ;;
  edit-real)
    real="$FAKE_ROOT/${path#"$FAKE_ROOT"/target/format-scala/*/}"
    echo '// concurrent edit' >>"$real" ;;
esac
exit 0
FAKE
chmod +x "$FB/sbt"
FPATH="$FB:/usr/bin:/bin"
SRC="$FR/modules/spark/src/main/scala/my dir/A B.scala"
ORIG='object A  {  val x  =  1 }'
FMTD='object A { val x = 1 }'

# fs <mode> <want rc> <want content> <label> [server yes|no]
fs() {
  local mode=$1 wantrc=$2 want=$3 label=$4 server=${5:-yes} rc json
  printf '%s\n' "$ORIG" >"$SRC"
  rm -f "$TMP/sbt.log" "$FR/project/target/active.json"
  [[ "$server" == yes ]] && echo '{"uri":"tcp://127.0.0.1:1"}' >"$FR/project/target/active.json"
  json=$(jq -nc --arg f "$SRC" '{tool_name:"Write",tool_input:{file_path:$f}}')
  printf '%s' "$json" | env PATH="$FPATH" CLAUDE_PROJECT_DIR="$FR" FAKE_ROOT="$FR" FAKE_SBT_MODE="$mode" FAKE_SBT_LOG="$TMP/sbt.log" \
    "$HOOK_DIR/format-scala.sh" >/dev/null 2>&1; rc=$?
  if [[ $rc -ne $wantrc ]]; then ko "format-scala $label: rc $rc, expected $wantrc"; return; fi
  if [[ "$want" != "-" && "$(cat "$SRC")" != "$want" ]]; then ko "format-scala $label: content '$(cat "$SRC")', expected '$want'"; return; fi
  ok
}
fs ws 0 "$FMTD" "applies a whitespace-only format"
if grep -q '^--client sparkAnalytics/scalafmtOnly "'"$FR"'/target/format-scala/[^/]*/modules/spark/src/main/scala/my dir/A B.scala"$' "$TMP/sbt.log" 2>/dev/null; then ok
else ko "format-scala: sbt not scoped to the owning project, or path not quoted: $(cat "$TMP/sbt.log" 2>/dev/null)"; fi
fs empty 2 "$ORIG" "discards an empty formatter result and warns"
fs truncate 2 "$ORIG" "discards a truncated formatter result and warns"
fs newline 2 "$ORIG" "discards a newline-only result (scalafmt output for an empty read, Phase 11 U1) and warns"
fs fail 0 "$ORIG" "leaves the file unchanged when the formatter fails"
fs clobber-real 2 "$ORIG" "restores the file when it is emptied during formatting"
fs edit-real 2 "$ORIG
// concurrent edit" "keeps a concurrent edit, discards the formatted copy, and warns"
fs ws 0 "$ORIG" "skips (never starts sbt) when no server is running" no
if [[ -e "$TMP/sbt.log" ]]; then ko "format-scala: sbt was invoked although no server is running"; else ok; fi
if [[ -z "$(ls -A "$FR/target" 2>/dev/null)" ]]; then ok; else ko "format-scala: private copies left behind under target/"; fi
if ls -a "$FR/modules/spark/src/main/scala/my dir" | grep -q '\.fmt-'; then ko "format-scala: staging file left in the source directory"; else ok; fi
rm -f "$TMP/sbt.log"
printf '%s' '{"tool_name":"Write","tool_input":{"file_path":"'"$FR"'/README.md"}}' | env PATH="$FPATH" CLAUDE_PROJECT_DIR="$FR" FAKE_SBT_LOG="$TMP/sbt.log" FAKE_SBT_MODE=ws "$HOOK_DIR/format-scala.sh" >/dev/null 2>&1
if [[ $? -eq 0 && ! -e "$TMP/sbt.log" ]]; then ok; else ko "format-scala: non-Scala write did not exit harmlessly"; fi

# ------------------------------------------------------------------ verify-tests-ran.sh
VR="$TMP/vt-root"
mkdir -p "$VR/.claude" "$VR/modules/x"
git -C "$VR" init -q 2>/dev/null
echo '// build' >"$VR/build.sbt"
echo 'object A' >"$VR/modules/x/A.scala"
touch -d '2010-01-01' "$VR/build.sbt" "$VR/modules/x/A.scala"
touch -d '2000-01-01' "$VR/.claude/.last-test-run" "$VR/.claude/.last-test-attempt"
# vt <want rc> <actor|-> <label>
vt() {
  local want=$1 actor=$2 label=$3 json rc
  if [[ "$actor" == - ]]; then json='{"hook_event_name":"Stop"}'
  else json=$(jq -nc --arg a "$actor" '{hook_event_name:"SubagentStop",agent_id:"t1",agent_type:$a}'); fi
  printf '%s' "$json" | CLAUDE_PROJECT_DIR="$VR" "$HOOK_DIR/verify-tests-ran.sh" >/dev/null 2>&1; rc=$?
  if [[ $rc -eq $want ]]; then ok; else ko "verify-tests-ran $label: rc $rc, expected $want"; fi
}
vt 0 code-reviewer "exempts the read-only reviewer"
vt 2 spark-engineer "still gates implementers with stale markers"
vt 2 test-engineer "still gates test-engineer with stale markers"
vt 2 - "still gates the orchestrator with stale markers"
vt 2 code-reviewer-x "does not exempt other agent names"
printf 'not json' | CLAUDE_PROJECT_DIR="$VR" "$HOOK_DIR/verify-tests-ran.sh" >/dev/null 2>&1
if [[ $? -eq 2 ]]; then ok; else ko "verify-tests-ran: invalid input did not fail closed"; fi
touch "$VR/.claude/.last-test-attempt"
vt 0 spark-engineer "allows the recorded FAILED path (attempt marker newer than changes)"
touch -d '2000-01-01' "$VR/.claude/.last-test-attempt"; touch "$VR/.claude/.last-test-run"
vt 0 spark-engineer "allows when the pass marker is newer than changes"

echo "----"
echo "test-hooks: $PASSES passed, $FAILS failed (hooks: $HOOK_DIR)"
(( FAILS == 0 ))

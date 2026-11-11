#!/usr/bin/env bash
# ScholarChain agent-constitution validator.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Usage:
#   .claude/hooks/validate-agent-files.sh          full validation, prints PASS/FAIL lines, exit 1 on any FAIL
#   .claude/hooks/validate-agent-files.sh --hook   PostToolUse mode: validates only after a constitutional file
#                                                  was written; prints failures to stderr (exit 2) for the model
#
# Checks: agent frontmatter (name, description, tools), names unique and equal to filenames, explicit
# non-wildcard tools, reviewer tool fences, required agent set, ownership map agreement with docs/agents.md,
# one-writer and collision probes, hook presence, syntax and executable bits, JSON syntax, floor deny rules,
# hook registration, command routing, and safe guard probes (synthetic hook input; nothing is executed).
set -uo pipefail
HOOK_NAME=validate-agent-files
HOOK_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=_lib.sh
. "$HOOK_DIR/_lib.sh"

ROOT=$(sc_root)
MODE=${1:-full}

if [[ "$MODE" == --hook ]]; then
  INPUT=$(cat)
  [[ "$(sc_json_parser)" == none ]] && exit 0
  F=$(sc_json_get "$INPUT" tool_input.file_path)
  case "$F" in
    */CLAUDE.md|*/docs/agents.md|*/.claude/agents/*|*/.claude/hooks/*|*/.claude/commands/*|*/.claude/settings.json|*/.mcp.json) ;;
    *) exit 0 ;;
  esac
  if ! out=$("$HOOK_DIR/validate-agent-files.sh" 2>&1); then
    {
      echo "validate-agent-files: the constitution is currently invalid after editing $F:"
      printf '%s\n' "$out" | grep -E '^FAIL' | head -n 40
      echo "Fix before reporting completion (intermediate states during a multi-file change are expected)."
    } >&2
    exit 2
  fi
  exit 0
fi

FAILS=0
pass() { printf 'PASS %s\n' "$*"; }
fail() { printf 'FAIL %s\n' "$*"; FAILS=$((FAILS + 1)); }

AGENT_DIR="$ROOT/.claude/agents"
OWN="$HOOK_DIR/guard-ownership.sh"
GUARD="$HOOK_DIR/guard-dangerous.sh"
SETTINGS="$ROOT/.claude/settings.json"
MCP="$ROOT/.mcp.json"
AGENTS_DOC="$ROOT/docs/agents.md"

# ------------------------------------------------------------------ JSON
json_ok() {
  case "$(sc_json_parser)" in
    jq) jq empty "$1" >/dev/null 2>&1 ;;
    python3) python3 -I -m json.tool "$1" >/dev/null 2>&1 ;;
    *) return 2 ;;
  esac
}
if [[ "$(sc_json_parser)" == none ]]; then
  fail "json: no jq or python3 available to parse JSON"
else
  for j in "$SETTINGS" "$MCP"; do
    if [[ ! -f "$j" ]]; then fail "json: missing ${j#"$ROOT"/}"
    elif json_ok "$j"; then pass "json: ${j#"$ROOT"/} parses ($(sc_json_parser))"
    else fail "json: ${j#"$ROOT"/} does not parse"
    fi
  done
fi
# MCP servers are pinned (no @latest) and the retired aws-api server is gone.
if [[ -f "$MCP" ]]; then
  if grep -q '@latest' "$MCP"; then fail "mcp: .mcp.json uses an unpinned @latest package"; else pass "mcp: no @latest package in .mcp.json"; fi
  if grep -qE '^    "aws-api": \{' "$MCP"; then fail "mcp: .mcp.json still defines the retired aws-api server"; else pass "mcp: retired aws-api server is not defined"; fi
  if grep -qE 'mcp-proxy-for-aws@[0-9]+\.[0-9]+\.[0-9]+ ' "$MCP"; then pass "mcp: aws-mcp proxy version is pinned exactly"; else fail "mcp: aws-mcp proxy version is not pinned to an exact version"; fi
fi

# ------------------------------------------------------------------ hooks
REQUIRED_HOOKS=(_lib.sh guard-dangerous.sh guard-ownership.sh format-scala.sh verify-tests-ran.sh validate-agent-files.sh)
for h in "${REQUIRED_HOOKS[@]}"; do
  [[ -f "$HOOK_DIR/$h" ]] || fail "hooks: required hook missing: .claude/hooks/$h"
done
for h in "$HOOK_DIR"/*.sh; do
  n=${h#"$ROOT"/}
  if bash -n "$h" 2>/dev/null; then pass "hooks: bash -n $n"; else fail "hooks: bash -n $n"; fi
  if [[ -x "$h" ]]; then pass "hooks: executable $n"; else fail "hooks: not executable $n (chmod +x)"; fi
done
if [[ -f "$SETTINGS" ]]; then
  for h in guard-dangerous.sh guard-ownership.sh format-scala.sh verify-tests-ran.sh validate-agent-files.sh; do
    if grep -q "/.claude/hooks/$h" "$SETTINGS"; then pass "settings: registers $h"; else fail "settings: does not register $h"; fi
  done
  for ev in PreToolUse PostToolUse Stop SubagentStop; do
    if grep -q "\"$ev\"" "$SETTINGS"; then pass "settings: has $ev hooks"; else fail "settings: missing $ev hooks"; fi
  done
  REQUIRED_DENY=(
    'Bash(terraform apply:*)' 'Bash(terraform destroy:*)' 'Bash(git push --force:*)' 'Bash(git push -f:*)'
    'Read(./**/.env)' 'Read(./**/.env.*)' 'Read(./**/secrets/**)' 'Read(./**/*.pem)' 'Read(./**/*.key)' 'Read(~/.aws/**)' 'Read(~/.ssh/**)'
    'Bash(aws s3 rb:*)' 'Bash(aws s3 rm:*)' 'Bash(aws dynamodb delete-table:*)' 'Bash(aws neptune delete-db-cluster:*)'
    'Bash(aws s3vectors delete-vector-bucket:*)' 'Bash(aws s3vectors delete-index:*)' 'Bash(aws ecr delete-repository:*)'
    'Bash(aws kms schedule-key-deletion:*)' 'Bash(aws emr terminate-clusters:*)' 'Bash(aws emr modify-instance-groups:*)'
  )
  for d in "${REQUIRED_DENY[@]}"; do
    if grep -qF "\"$d\"" "$SETTINGS"; then :; else fail "settings: floor deny rule missing: $d"; fi
  done
  pass "settings: floor deny rules checked (${#REQUIRED_DENY[@]})"
  # aws-mcp (2026-11-08): presigned URLs and the retired aws-api server are denied, every aws-mcp call
  # asks the human, and the guard is registered for aws-mcp (and the retired aws-api) tool calls.
  if grep -qF '"mcp__aws-mcp__aws___get_presigned_url"' "$SETTINGS" && grep -qF '"mcp__aws-api"' "$SETTINGS"; then
    pass "settings: denies aws___get_presigned_url and the retired aws-api server"
  else fail "settings: missing deny rule for mcp__aws-mcp__aws___get_presigned_url or mcp__aws-api"; fi
  case "$(sc_json_parser)" in
    jq)
      if jq -e '.permissions.ask | index("mcp__aws-mcp")' "$SETTINGS" >/dev/null 2>&1; then pass "settings: every aws-mcp call asks the human"
      else fail "settings: no ask rule for mcp__aws-mcp"; fi
      if jq -e '.permissions.allow | map(select(startswith("mcp__aws-mcp") or startswith("mcp__aws-api"))) | length == 0' "$SETTINGS" >/dev/null 2>&1; then pass "settings: no allow rule for aws-mcp or aws-api"
      else fail "settings: an allow rule covers aws-mcp or aws-api tools"; fi
      if jq -e '[.hooks.PreToolUse[] | select(.hooks[].command | contains("guard-dangerous.sh")) | .matcher | (contains("mcp__aws-mcp__.*") and contains("mcp__aws-api__.*"))] | any' "$SETTINGS" >/dev/null 2>&1; then pass "settings: guard-dangerous.sh is registered for aws-mcp and aws-api tools"
      else fail "settings: guard-dangerous.sh matcher does not cover mcp__aws-mcp__.* and mcp__aws-api__.*"; fi
      # D4 (Phase 12 repair 05): every cleanup.sh invocation asks the human (the guard admits only
      # deploy-engineer's exact --dry-run form), no allow rule covers cleanup.sh, and --execute is denied.
      if jq -e '(.permissions.ask | index("Bash(./scripts/cleanup.sh:*)")) and (.permissions.ask | index("Bash(scripts/cleanup.sh:*)"))' "$SETTINGS" >/dev/null 2>&1; then pass "settings: every scripts/cleanup.sh invocation asks the human"
      else fail "settings: no ask rule for Bash(./scripts/cleanup.sh:*) and Bash(scripts/cleanup.sh:*)"; fi
      if jq -e '.permissions.allow | map(select(contains("cleanup"))) | length == 0' "$SETTINGS" >/dev/null 2>&1; then pass "settings: no allow rule covers cleanup.sh"
      else fail "settings: an allow rule covers cleanup.sh"; fi
      if jq -e '(.permissions.deny | index("Bash(./scripts/cleanup.sh --execute:*)")) and (.permissions.deny | index("Bash(bash scripts/cleanup.sh:*)"))' "$SETTINGS" >/dev/null 2>&1; then pass "settings: cleanup.sh --execute and interpreter forms are denied"
      else fail "settings: missing deny rule for cleanup.sh --execute or bash scripts/cleanup.sh"; fi ;;
    *) fail "settings: jq is required to check the aws-mcp permission rules" ;;
  esac
  if grep -q '"disableBypassPermissionsMode": *"disable"' "$SETTINGS"; then pass "settings: bypass mode disabled"; else fail "settings: bypass permissions mode not disabled"; fi
fi

# ------------------------------------------------------------------ agents
mapfile -t REQUIRED_AGENTS < <("$OWN" --list-agents 2>/dev/null)
(( ${#REQUIRED_AGENTS[@]} == 18 )) || fail "agents: ownership map lists ${#REQUIRED_AGENTS[@]} agents, expected 18"
KNOWN_TOOLS='^(Read|Grep|Glob|Write|Edit|MultiEdit|NotebookEdit|Bash|WebFetch|WebSearch|TodoWrite)$'
WRITE_TOOLS='^(Write|Edit|MultiEdit|NotebookEdit)$'
MCP_SERVERS=$(grep -oE '^    "[A-Za-z0-9_-]+": \{' "$MCP" 2>/dev/null | sed -E 's/^ *"([^"]+)".*/\1/')
# aws-mcp tool fence (docs/agents.md section 8): who may hold aws-mcp tools, and which tools exist
# in the guard's allowlist (section 4b of guard-dangerous.sh).
AWS_MCP_AGENTS='^(infra-engineer|deploy-engineer|incident-responder)$'
AWS_MCP_TOOLS_OK='^mcp__aws-mcp__aws___(run_script|get_tasks|search_documentation|read_documentation|retrieve_skill|list_regions|get_regional_availability)$'

fm_field() {  # fm_field <file> <key>
  awk -v k="$2" '
    NR == 1 && $0 != "---" { exit }
    NR > 1 && $0 == "---" { exit }
    NR > 1 { if (index($0, k ":") == 1) { sub("^" k ":[ ]*", ""); print; exit } }
  ' "$1"
}

declare -A SEEN=()
for f in "$AGENT_DIR"/*.md; do
  [[ -e "$f" ]] || { fail "agents: no agent files"; break; }
  base=$(basename "$f" .md)
  rel=${f#"$ROOT"/}
  if [[ "$(head -n1 "$f")" != "---" ]] || [[ $(awk 'NR>1 && $0=="---"{print NR; exit}' "$f") == "" ]]; then
    fail "agents: $rel has no closed YAML frontmatter"; continue
  fi
  name=$(fm_field "$f" name); desc=$(fm_field "$f" description); tools=$(fm_field "$f" tools)
  [[ -n "$name" ]] || fail "agents: $rel missing name"
  [[ -n "$desc" ]] || fail "agents: $rel missing description"
  [[ -n "$tools" ]] || fail "agents: $rel missing explicit tools field"
  [[ "$name" == "$base" ]] || fail "agents: $rel name '$name' does not match filename"
  if [[ -n "${SEEN[$name]:-}" ]]; then fail "agents: duplicate name $name"; fi
  SEEN[$name]=1
  if (( ${#desc} < 120 )); then fail "agents: $rel description too short to route on (${#desc} chars)"; fi
  [[ "$tools" == *'*'* ]] && fail "agents: $rel tools contains a wildcard"
  has_write=0
  IFS=',' read -r -a TL <<<"$tools"
  for t in "${TL[@]}"; do
    t=$(printf '%s' "$t" | tr -d '[:space:]')
    if [[ "$t" =~ $KNOWN_TOOLS ]]; then :
    elif [[ "$t" =~ ^mcp__[A-Za-z0-9_-]+__[A-Za-z0-9_]+$ ]]; then
      # The server name ends at the FIRST '__' (tool names such as aws___run_script contain more).
      srv=${t#mcp__}; srv=${srv%%__*}
      grep -qx -- "$srv" <<<"$MCP_SERVERS" || fail "agents: $rel uses MCP server '$srv' not defined in .mcp.json"
      if [[ "$srv" == aws-mcp && ! "$name" =~ $AWS_MCP_AGENTS ]]; then fail "tool-fence: $name has aws-mcp tool '$t' (only infra-engineer, deploy-engineer, incident-responder may)"; fi
      if [[ "$t" == mcp__aws-mcp__aws___get_presigned_url ]]; then fail "tool-fence: $name has aws___get_presigned_url, which is denied for every actor"; fi
      if [[ "$srv" == aws-mcp && ! "$t" =~ $AWS_MCP_TOOLS_OK ]]; then fail "tool-fence: $name has aws-mcp tool '$t' that guard-dangerous.sh does not allow"; fi
    else
      fail "agents: $rel has unknown tool '$t'"
    fi
    [[ "$t" =~ $WRITE_TOOLS ]] && has_write=1
  done
  if [[ "$name" == *reviewer* ]] && (( has_write )); then fail "tool-fence: reviewer $name has a write tool"; fi
  if [[ "$name" == *reviewer* ]] && (( ! has_write )); then pass "tool-fence: reviewer $name has no write tools"; fi
  if [[ "$name" == code-reviewer ]] && ! grep -q 'ACTOR" == code-reviewer' "$GUARD"; then fail "tool-fence: guard-dangerous.sh has no read-only shell fence for code-reviewer"; fi
  terr=$("$OWN" --territory "$name" 2>/dev/null)
  if (( has_write )) && [[ "$terr" == \(* ]]; then fail "ownership: $name has write tools but no territory"; fi
  if (( ! has_write )) && [[ "$terr" != \(* ]]; then fail "ownership: $name has a territory but no write tools"; fi
  for sec in '## Non-negotiable laws' '## Procedure' '## Refusal boundaries' '## Report contract' 'STATUS: COMPLETE | BLOCKED-ON | FAILED'; do
    grep -qF "$sec" "$f" || fail "agents: $rel missing section '$sec'"
  done
  printf '%s\n' "${REQUIRED_AGENTS[@]}" | grep -qx "$name" || fail "agents: $name is not in the ownership map (guard-ownership.sh)"
  grep -qF "\`$name\`" "$AGENTS_DOC" 2>/dev/null || fail "orphan: $name is not referenced in docs/agents.md"
done
for a in "${REQUIRED_AGENTS[@]}"; do
  [[ -f "$AGENT_DIR/$a.md" ]] || fail "orphan: required agent $a has no file .claude/agents/$a.md"
  grep -qE "^\| \`$a\` \|" "$AGENTS_DOC" 2>/dev/null || fail "orphan: $a has no row in the docs/agents.md ownership table"
done
pass "agents: checked ${#SEEN[@]} agent files"
if [[ "$("$OWN" --territory test-engineer)" == 'tests/*' ]]; then pass "tool-fence: test-engineer writes only tests/**"; else fail "tool-fence: test-engineer territory is not limited to tests/**"; fi

# ------------------------------------------------------------------ commands
for c in deploy rollback incident run-pipeline experiment; do
  cf="$ROOT/.claude/commands/$c.md"
  if [[ ! -f "$cf" ]]; then fail "commands: missing .claude/commands/$c.md"; continue; fi
  agent=$(grep -oE '\*\*Responsible agent:\*\* `[a-z-]+`' "$cf" | head -n1 | sed -E 's/.*`([a-z-]+)`/\1/')
  if [[ -n "$agent" && -f "$AGENT_DIR/$agent.md" ]]; then pass "commands: /$c -> $agent"; else fail "commands: /$c does not name an existing responsible agent"; fi
  grep -qi 'gate' "$cf" || fail "commands: /$c does not state its gates"
done

# ------------------------------------------------------------------ one-writer and collision probes
# Format: path|expected owners (comma-separated, sorted as in the ownership map; empty = unowned/frozen)
PROBES=(
  'CLAUDE.md|factory-engineer'
  'docs/agents.md|factory-engineer'
  '.claude/agents/x.md|factory-engineer'
  '.claude/hooks/x.sh|factory-engineer'
  '.claude/commands/x.md|factory-engineer'
  '.claude/settings.json|factory-engineer'
  '.mcp.json|factory-engineer'
  'build.sbt|build-engineer'
  'project/Dependencies.scala|build-engineer'
  'project/Versions.scala|build-engineer,dependency-updater'
  'project/plugins.sbt|build-engineer,dependency-updater'
  'project/build.properties|build-engineer,dependency-updater'
  '.scalafmt.conf|build-engineer'
  '.gitignore|build-engineer'
  'compose.yaml|build-engineer'
  'packaging/services/Dockerfile|build-engineer'
  'modules/core/src/main/scala/A.scala|domain-engineer'
  'modules/core/src/test/scala/ATest.scala|domain-engineer'
  'datasets/dataset-manifest.yaml|dataset-engineer'
  'datasets/scripts/sample.sh|dataset-engineer'
  'modules/hadoop/src/main/scala/A.scala|hadoop-engineer'
  'modules/entity-resolution/src/main/scala/A.scala|entity-resolution-engineer'
  'modules/spark/src/main/scala/A.scala|spark-engineer'
  'modules/storage/src/main/scala/A.scala|storage-engineer'
  'modules/rag/src/main/scala/A.scala|rag-engineer'
  'prompts/runtime/synthesis-v1.md|rag-engineer'
  'modules/services/src/main/scala/A.scala|service-engineer'
  'tests/adversarial/A.scala|test-engineer'
  'tests/contracts/A.scala|test-engineer'
  'infra/terraform/main.tf|infra-engineer'
  'scripts/deploy.sh|infra-engineer'
  '.github/workflows/check.yml|infra-engineer'
  'reports/deployments/r1.md|deploy-engineer'
  'reports/releases/release-manifest.json|deploy-engineer'
  'experiments/exp-a/manifest.yaml|experiment-engineer'
  'load-tests/query.js|experiment-engineer'
  'README.md|documentation-engineer'
  'docs/architecture.md|documentation-engineer'
  'docs/runbook.md|documentation-engineer'
  'reports/final-report.md|documentation-engineer'
  'docs/incidents/inc-1.md|incident-responder'
  'reports/dependency-updates/2026-10.md|dependency-updater'
  'docs/agent-runs/phase-01/prompt.md|'
  'docs/assignment/scholarchain-spec.md|'
  '.claude/.last-test-run|'
)
SHARED_OK='^(project/Versions\.scala|project/plugins\.sbt|project/build\.properties)$'
probe_fail=0
for pr in "${PROBES[@]}"; do
  p=${pr%%|*}; want=${pr#*|}
  got=$("$OWN" --owners "$p" | paste -sd, -)
  if [[ "$got" != "$want" ]]; then fail "one-writer: $p owners '$got' expected '$want'"; probe_fail=1; fi
  if [[ "$got" == *,* && ! "$p" =~ $SHARED_OK ]]; then fail "collision: $p has multiple owners '$got'"; probe_fail=1; fi
done
(( probe_fail )) || pass "one-writer/collision: ${#PROBES[@]} artifact probes map to the expected single owner (declared ledger split excepted)"
if "$OWN" --owners docs/agent-runs/x.md | grep -q .; then fail "one-writer: an agent owns docs/agent-runs/**"; fi

# ------------------------------------------------------------------ safe guard probes (nothing is executed)
gprobe() {  # gprobe <expect allow|block> <hook> <json>
  local want=$1 hook=$2 json=$3 rc
  printf '%s' "$json" | CLAUDE_PROJECT_DIR="$ROOT" "$HOOK_DIR/$hook" >/dev/null 2>&1; rc=$?
  if [[ "$want" == block && $rc -eq 2 ]] || [[ "$want" == allow && $rc -eq 0 ]]; then return 0; fi
  fail "guard-probe: expected $want (rc $rc) from $hook for $json"; return 1
}
B='{"tool_name":"Bash","tool_input":{"command":'
SA=',"agent_id":"a1","agent_type":'
gp=0
gprobe block guard-dangerous.sh "${B}\"echo 'terraform destroy'\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"terraform -chdir=infra/terraform apply -auto-approve\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"git push --force origin main\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"git push origin +main\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"cat .env\"}}" || gp=1
gprobe block guard-dangerous.sh '{"tool_name":"Read","tool_input":{"file_path":"/repo/.env"}}' || gp=1
gprobe block guard-dangerous.sh '{"tool_name":"Read","tool_input":{"file_path":"/home/u/.ssh/id_ed25519"}}' || gp=1
gprobe block guard-dangerous.sh "${B}\"aws s3 rb s3://scholarchain-raw --force\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws s3 rm s3://scholarchain-raw/ --recursive\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws dynamodb delete-table --table-name RunLedger\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws neptune delete-db-cluster --db-cluster-identifier sc\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws s3vectors delete-index --vector-bucket-name v --index-name i\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws s3vectors delete-vector-bucket --vector-bucket-name v\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws ecr delete-repository --repository-name sc --force\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws kms schedule-key-deletion --key-id k\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws emr terminate-clusters --cluster-ids j-1\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws emr modify-instance-groups --instance-groups InstanceGroupId=ig-1,InstanceCount=200\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws ecs update-service --cluster c --service s --desired-count 100\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"aws secretsmanager get-secret-value --secret-id x\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"rm -rf modules\"}}" || gp=1
gprobe block guard-dangerous.sh "${B}\"./scripts/deploy.sh dev\"}${SA}\"infra-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"bash scripts/cleanup.sh\"}${SA}\"deploy-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"sed -i s/a/b/ .claude/agents/build-engineer.md\"}${SA}\"build-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"touch .claude/.last-test-run\"}${SA}\"build-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"git commit -m x\"}${SA}\"domain-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"sbt test\"}${SA}\"code-reviewer\"}" || gp=1
gprobe block guard-dangerous.sh '{"tool_name":"mcp__aws-api__call_aws","tool_input":{"cli_command":"aws ec2 describe-vpcs"}}' || gp=1
gprobe block guard-dangerous.sh '{"tool_name":"mcp__aws-mcp__aws___run_script","tool_input":{"code":"await call_boto3(service_name=\"dynamodb\", operation_name=\"DeleteTable\", params={\"TableName\": \"t\"})"}}' || gp=1
gprobe block guard-dangerous.sh '{"tool_name":"mcp__aws-mcp__aws___run_script","tool_input":{"code":"await call_boto3(service_name=\"s3\", operation_name=\"Delete\" + \"Bucket\")"}}' || gp=1
gprobe block guard-dangerous.sh '{"tool_name":"mcp__aws-mcp__aws___get_presigned_url","tool_input":{"bucket":"b","key":"k"}}' || gp=1
gprobe allow guard-dangerous.sh '{"tool_name":"mcp__aws-mcp__aws___run_script","tool_input":{"code":"print(await call_boto3(service_name=\"ec2\", operation_name=\"DescribeVpcs\"))"},"agent_id":"a1","agent_type":"infra-engineer"}' || gp=1
gprobe allow guard-dangerous.sh "${B}\"git status --porcelain\"}}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"sbt check\"}}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"terraform -chdir=infra/terraform plan -out=tfplan\"}}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"aws s3 ls s3://scholarchain-raw/\"}}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"aws emr describe-cluster --cluster-id j-1\"}}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"rm -rf modules/core/target\"}}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"bash -n scripts/deploy.sh\"}${SA}\"infra-engineer\"}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"./scripts/deploy.sh dev\"}${SA}\"deploy-engineer\"}" || gp=1
# D4 (Phase 12 repair 05); the full set is in test-hooks.sh.
gprobe allow guard-dangerous.sh "${B}\"shellcheck -x -P SCRIPTDIR -S style scripts/cleanup.sh\"}${SA}\"infra-engineer\"}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"shellcheck -x scripts/deploy.sh\"}${SA}\"code-reviewer\"}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"./scripts/cleanup.sh --env course --dry-run\"}${SA}\"deploy-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"./scripts/cleanup.sh --env course --dry-run --execute\"}${SA}\"deploy-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"./scripts/cleanup.sh --env course --dry-run\"}${SA}\"infra-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"cat scripts/cleanup.sh | bash\"}${SA}\"infra-engineer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"cd scripts && ./cleanup.sh --env course --execute\"}${SA}\"infra-engineer\"}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"git diff HEAD~1 -- modules | head -n 50\"}${SA}\"code-reviewer\"}" || gp=1
# Reviewer write/exec fences (Phase 11 F3/F6); the full set is in test-hooks.sh.
gprobe block guard-dangerous.sh "${B}\"sort -o out.txt in.txt\"}${SA}\"code-reviewer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"uniq in.txt out.txt\"}${SA}\"code-reviewer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"git diff --output=out.txt\"}${SA}\"code-reviewer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"rg --pre ./x.sh pat .\"}${SA}\"code-reviewer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"sed -n 1w\\\\ out.txt file\"}${SA}\"code-reviewer\"}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"sed -n 1,20p file\"}${SA}\"code-reviewer\"}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"grep -e \\\"a\\\\\\\\|b\\\" file\"}${SA}\"code-reviewer\"}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"rg 'x)\$' .\"}${SA}\"code-reviewer\"}" || gp=1
# Quoted-newline segment split (Phase 11 R2-1); the full set is in test-hooks.sh.
gprobe block guard-dangerous.sh "${B}\"sed -n 'p\\nwc' FILE\"}${SA}\"code-reviewer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"git log '--format=x\\necho' --output=out.txt\"}${SA}\"code-reviewer\"}" || gp=1
gprobe block guard-dangerous.sh "${B}\"terraform -chdir='infra\\n' apply -auto-approve\"}${SA}\"spark-engineer\"}" || gp=1
gprobe allow guard-dangerous.sh "${B}\"ls\\ngit status\"}${SA}\"code-reviewer\"}" || gp=1
gprobe allow guard-dangerous.sh '{"tool_name":"Read","tool_input":{"file_path":"/repo/config/local.env.example"}}' || gp=1
W='{"tool_name":"Write","tool_input":{"file_path":"'
gprobe block guard-ownership.sh "${W}${ROOT}/build.sbt\"}${SA}\"domain-engineer\"}" || gp=1
gprobe block guard-ownership.sh "${W}${ROOT}/modules/core/src/main/scala/A.scala\"}${SA}\"test-engineer\"}" || gp=1
gprobe block guard-ownership.sh "${W}${ROOT}/modules/core/src/main/scala/A.scala\"}${SA}\"code-reviewer\"}" || gp=1
gprobe block guard-ownership.sh "${W}${ROOT}/.claude/agents/x.md\"}${SA}\"build-engineer\"}" || gp=1
gprobe block guard-ownership.sh "${W}${ROOT}/modules/core/src/main/scala/A.scala\"}}" || gp=1
gprobe block guard-ownership.sh "${W}${ROOT}/docs/assignment/scholarchain-spec.md\"}${SA}\"documentation-engineer\"}" || gp=1
gprobe allow guard-ownership.sh "${W}${ROOT}/tests/adversarial/A.scala\"}${SA}\"test-engineer\"}" || gp=1
gprobe allow guard-ownership.sh "${W}${ROOT}/build.sbt\"}${SA}\"build-engineer\"}" || gp=1
gprobe allow guard-ownership.sh "${W}${ROOT}/.claude/agents/x.md\"}${SA}\"factory-engineer\"}" || gp=1
gprobe allow guard-ownership.sh "${W}${ROOT}/docs/agent-runs/phase-01/prompt.md\"}}" || gp=1
(( gp )) || pass "guard-probes: all synthetic allow/block probes behaved as expected"

echo "----"
if (( FAILS > 0 )); then
  echo "RESULT: FAIL ($FAILS failing checks)"
  exit 1
fi
echo "RESULT: PASS"
exit 0

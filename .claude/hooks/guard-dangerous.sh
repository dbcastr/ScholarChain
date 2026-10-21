#!/usr/bin/env bash
# ScholarChain PreToolUse dangerous-command and secret-read guard.
# Owner: factory-engineer. Constitutional file: changes require human ratification.
#
# Registered for: Bash, Read, Grep, Glob, Write, Edit, MultiEdit, NotebookEdit, mcp__aws-api__*.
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
#   - execution of gated operational scripts by agents other than their approved operator
#   - any non-read-only shell command from code-reviewer
# The guard matches the raw command text, so quoted or echoed forms of prohibited commands
# (for example: echo 'terraform destroy') are also refused. That is intentional.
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
case "$TOOL" in
  Bash) CMD=$(sc_json_get "$INPUT" tool_input.command) ;;
  mcp__aws-api__*) CMD=$(sc_json_get "$INPUT" tool_input.cli_command)
                   [[ -z "$CMD" ]] && exit 0 ;;
  *) exit 0 ;;
esac
[[ -z "$CMD" ]] && exit 0

# Flatten: join backslash-continued lines, turn newlines into command separators.
FLAT=$(printf '%s' "$CMD" | sed -e ':a' -e 'N' -e '$!ba' -e 's/\\\n/ /g' -e 's/\n/ ; /g')
# Variant without harmless redirections, used for write detection.
NOREDIR=$(printf '%s' "$FLAT" | sed -E 's#[0-9]*>>?[[:space:]]*/dev/null##g; s#[0-9]*>&[0-9]##g; s#&>[[:space:]]*/dev/null##g')

# Segments: split on ; && || | newline ( ) $( and backticks.
SEGMENTS=$(printf '%s' "$FLAT" | sed -E 's/\$\(/\n/g; s/(&&|\|\||;|\||`|\(|\))/\n/g')

# Strip env assignments and wrapper commands from the front of a segment.
normalize_segment() {
  local s=$1
  s=$(printf '%s' "$s" | tr -d "\"'" | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//')
  local changed=1
  while [[ $changed -eq 1 ]]; do
    changed=0
    if [[ "$s" =~ ^[A-Za-z_][A-Za-z0-9_]*=[^[:space:]]*[[:space:]]+(.*)$ ]]; then s=${BASH_REMATCH[1]}; changed=1; fi
    if [[ "$s" =~ ^(env|nohup|time|command|exec|nice)[[:space:]]+(.*)$ ]]; then s=${BASH_REMATCH[2]}; changed=1; fi
    if [[ "$s" =~ ^timeout[[:space:]]+(-[^[:space:]]+[[:space:]]+)*[0-9.]+[smhd]?[[:space:]]+(.*)$ ]]; then s=${BASH_REMATCH[2]}; changed=1; fi
  done
  printf '%s' "$s"
}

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
if matches '\bgh[[:space:]]+auth[[:space:]]+token\b|\bgit[[:space:]]+credential\b|\bgit[[:space:]]+config\b[^;&|]*credential|\baws[[:space:]]+configure[[:space:]]+(get|set|export-credentials|import)\b' "$FLAT"; then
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
AWS_DESTRUCTIVE='\baws\b.*([[:space:]]s3[[:space:]]+(rb|rm|mv|mb|presign)\b|--delete\b|\b(delete|terminate|remove|deregister|disassociate|detach|revoke|cancel|stop|disable)-[a-z0-9-]+\b|\b(purge-queue|schedule-key-deletion|batch-delete-[a-z-]+|modify-instance-(groups|fleet)|add-instance-(groups|fleet)|put-managed-scaling-policy|set-termination-protection|update-service|set-desired-capacity|update-auto-scaling-group|put-scaling-policy|register-scalable-target|update-table|run-job-flow|add-job-flow-steps|start-execution|put-bucket-policy|put-public-access-block|put-bucket-acl|put-object-acl|create-access-key|update-assume-role-policy|get-secret-value|get-login-password|get-session-token|get-authorization-token|failover-db-cluster|modify-db-cluster|modify-db-instance|reset-db-cluster-parameter-group|put-vectors|put-item|batch-write-item|update-item|transact-write-items|put-object|copy-object|restore-[a-z-]+)\b)'
if matches "$AWS_DESTRUCTIVE" "$FLAT"; then
  sc_block "Destructive or mutating AWS operation denied (S3 bucket/object deletion or writes, recursive S3 deletion, DynamoDB tables/items, Neptune clusters, S3 Vectors buckets/indexes/vectors, ECR repositories/images, KMS key deletion/disable, EMR termination or scale changes, ECS scale changes, IAM/policy changes, secret or credential retrieval)." \
    "Agents get read-only AWS inspection only (describe-*, list-*, get-* except credentials, s3 ls, query/scan reads)." \
    "Cloud changes go through reviewed Terraform plus source-controlled scripts executed by deploy-engineer after human approval; cleanup is run by the human architect."
fi
check_aws_segment() {
  local s=$1 w=() i=0 svc="" op="" pos=()
  read -r -a w <<<"$s"
  [[ "${w[0]##*/}" == aws ]] || return 0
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
  if [[ "$op" =~ ^(get-secret-value|get-login-password|get-session-token|get-federation-token|get-authorization-token|get-role-credentials|get-cluster-credentials|get-credentials-for-identity|get-.*-credentials|get-.*-token)$ ]]; then
    sc_block "aws $svc $op returns credentials or secret material and is denied."
  fi
  if [[ "$op" =~ ^get-parameters?$ ]] && [[ "$s" =~ --with-decryption ]]; then
    sc_block "aws $svc $op --with-decryption returns secret material and is denied."
  fi
  if [[ "$op" =~ ^(describe-|list-|get-|head-|batch-get-|query-|search-|lookup-|filter-).* || "$op" =~ ^(query|scan|wait|help)$ ]]; then
    return 0
  fi
  sc_block "aws $svc $op is not a read-only inspection operation and is denied for agent tool calls." \
    "Read-only verbs allowed: describe-*, list-*, get-* (no credentials), head-*, batch-get-*, query, scan, query-*, search-*, lookup-*, filter-*, wait, s3 ls." \
    "Mutations go through reviewed Terraform and approved scripts with a human gate."
}

# ---------------------------------------------------------------- 5. databases, containers, hosts
if imatches '\.drop\(\)|\bDROP[[:space:]]+(ALL|GRAPH|SILENT|DEFAULT|NAMED|TABLE|DATABASE)\b|\bCLEAR[[:space:]]+(ALL|GRAPH|DEFAULT|NAMED)\b|initiateDatabaseReset|performDatabaseReset|DeleteRequest|\bTRUNCATE[[:space:]]+TABLE\b' "$FLAT"; then
  sc_block "Destructive graph or database statement denied (Neptune drop()/reset, SPARQL DROP/CLEAR, SQL DROP/TRUNCATE, DynamoDB DeleteRequest)." \
    "Destructive data repair requires the human architect; incident-responder escalates instead of repairing."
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
WRITE_RE='>|\btee\b|\bsed\b[^;&|]*[[:space:]]-[A-Za-z]*i|\bperl\b[^;&|]*[[:space:]]-[A-Za-z]*i|\b(mv|cp|rm|rmdir|chmod|chown|ln|truncate|touch|install|dd|unlink|shred|mkdir)\b|\bgit[[:space:]]+(checkout|restore|apply|am|stash|mv|rm|reset)\b|\bpython3?[[:space:]]+-c\b'
if matches '\.claude/\.last-test-' "$NOREDIR" && matches "$WRITE_RE" "$NOREDIR"; then
  sc_block "Test markers (.claude/.last-test-run, .claude/.last-test-attempt) are written only by the sbt check tasks." \
    "Run: sbt check"
fi
if matches '(^|[^A-Za-z0-9_.-])(CLAUDE\.md|docs/agents\.md|\.claude/|\.mcp\.json)' "$NOREDIR" && matches "$WRITE_RE" "$NOREDIR" \
   && [[ "$ACTOR" != factory-engineer ]]; then
  sc_block "Constitutional files (CLAUDE.md, docs/agents.md, .claude/**, .mcp.json) may be modified only by factory-engineer, and only with human ratification. Actor: $ACTOR." \
    "Route the requested change to factory-engineer through the orchestrator."
fi
if matches 'docs/assignment/' "$NOREDIR" && matches "$WRITE_RE" "$NOREDIR"; then
  sc_block "docs/assignment/** is the human-owned course specification and is read-only for all agents."
fi
if matches 'docs/agent-runs/' "$NOREDIR" && matches "$WRITE_RE" "$NOREDIR" && [[ "$ACTOR" != orchestrator ]]; then
  sc_block "docs/agent-runs/** is human-owned phase evidence. Only the orchestrator assembles it; agents return their report instead."
fi
if matches 'experiments/([^[:space:]]*/)?raw(/|[[:space:]]|$)' "$NOREDIR" && matches '>|\btee\b|\bsed\b[^;&|]*[[:space:]]-[A-Za-z]*i|\b(mv|cp|rm|truncate|shred|dd|unlink)\b' "$NOREDIR"; then
  sc_block "Raw experiment results are immutable after collection. Record a new run under a new run ID; collectors write raw data only through approved experiment scripts."
fi

# ---------------------------------------------------------------- 7. per-segment checks
RO_GIT='^(status|diff|log|show|blame|ls-files|ls-tree|rev-parse|grep|shortlog|cat-file|describe|rev-list|merge-base|name-rev|for-each-ref)$'
RO_CMDS='^(ls|cat|head|tail|wc|grep|egrep|fgrep|rg|find|sort|uniq|diff|cmp|file|stat|tree|jq|realpath|dirname|basename|pwd|echo|printf|test|\[|true|false|sha256sum|sha1sum|md5sum|cut|tr|column|nl|comm|date|which|type)$'

while IFS= read -r raw_seg; do
  seg=$(normalize_segment "$raw_seg")
  [[ -z "$seg" ]] && continue
  read -r -a W <<<"$seg"
  c0=${W[0]:-}

  # AWS CLI: inspection-only allowlist.
  check_aws_segment "$seg"

  # Recursive rm only for generated build output or the temp directory.
  if [[ "$c0" == rm ]]; then
    recursive=0; targets=()
    for t in "${W[@]:1}"; do
      case "$t" in
        --recursive|-r|-R) recursive=1 ;;
        --*) ;;
        -*) [[ "$t" =~ [rR] ]] && recursive=1 ;;
        *) targets+=("$t") ;;
      esac
    done
    if (( recursive )); then
      for t in "${targets[@]+"${targets[@]}"}"; do
        if [[ ! "$t" =~ ^(\./)?([^[:space:]]*/)?(target|\.bsp|\.bloop|\.metals|\.terraform|node_modules|__pycache__|\.pytest_cache)(/.*)?$ && ! "$t" =~ ^/tmp/ && ! "$t" =~ ^\$\{?TMPDIR ]]; then
          sc_block "Recursive rm of '$t' denied. Recursive deletion is allowed only for generated build output (target/, .bsp/, .bloop/, .metals/, .terraform/, node_modules/) or paths under /tmp." \
            "Use sbt clean for build output. Source, data, evidence, and experiment deletions belong to their owners and the human gate."
        fi
      done
    fi
  fi

  # Gated operational scripts. Any segment that references a gated script is treated as an
  # execution unless it is a pure inspection (cat, grep, git diff, bash -n, shellcheck, ...).
  if [[ "$seg" =~ (^|[^A-Za-z0-9_-])scripts/(deploy|rollback|cleanup|run-bounded-pipeline|run-experiment|archive-evidence)\.sh ]]; then
    script=${BASH_REMATCH[2]}
    inspection=0
    if [[ "${c0##*/}" =~ ^(cat|head|tail|less|wc|grep|egrep|rg|ls|stat|sha256sum|md5sum|shellcheck|test|diff|file|git)$ ]]; then inspection=1; fi
    if [[ "${c0##*/}" =~ ^(bash|sh)$ && "${W[1]:-}" =~ ^-[A-Za-z]*n[A-Za-z]*$ ]]; then inspection=1; fi
    if (( ! inspection )); then
      args=" $seg "
      case "$script" in
        deploy)
          [[ "$ACTOR" == deploy-engineer ]] || sc_block "scripts/deploy.sh may be executed only by deploy-engineer after the human approves the plan checksum, account, Region, and cost bounds. Actor: $ACTOR." "Route via /deploy." ;;
        rollback)
          [[ "$ACTOR" == deploy-engineer || "$ACTOR" == incident-responder ]] || sc_block "scripts/rollback.sh may be executed only by deploy-engineer (failed in-progress deployment) or incident-responder (approved rollback). Actor: $ACTOR." "Route via /rollback." ;;
        cleanup)
          if [[ "$ACTOR" == deploy-engineer && "$args" == *" --dry-run "* ]]; then :; else
            sc_block "scripts/cleanup.sh is destructive and is run only by the human architect in their own terminal. deploy-engineer may run it with --dry-run to produce the resource inventory. Actor: $ACTOR."
          fi ;;
        run-bounded-pipeline)
          if [[ "$ACTOR" == deploy-engineer ]]; then :
          elif [[ "$args" == *" --local "* && "$ACTOR" =~ ^(hadoop-engineer|entity-resolution-engineer|spark-engineer|test-engineer|experiment-engineer)$ ]]; then :
          else
            sc_block "scripts/run-bounded-pipeline.sh against cloud resources is executed only by deploy-engineer in an approved environment (route via /run-pipeline). Implementation agents may use --local only. Actor: $ACTOR."
          fi ;;
        run-experiment)
          [[ "$ACTOR" == experiment-engineer ]] || sc_block "scripts/run-experiment.sh is executed only by experiment-engineer with a committed, approved manifest (route via /experiment). Actor: $ACTOR." ;;
        archive-evidence)
          [[ "$ACTOR" == deploy-engineer || "$ACTOR" == experiment-engineer ]] || sc_block "scripts/archive-evidence.sh is executed only by deploy-engineer or experiment-engineer. Actor: $ACTOR." ;;
      esac
    fi
  fi

  # Subagents never commit, tag, push, merge, or rebase: the human commits accepted phases.
  if [[ -n "$AGENT_ID" && "$c0" == git ]]; then
    sub=""
    j=1
    while (( j < ${#W[@]} )); do
      case "${W[$j]}" in
        -C|-c|--git-dir|--work-tree) j=$((j + 2)) ;;
        -*) j=$((j + 1)) ;;
        *) sub=${W[$j]}; break ;;
      esac
    done
    if [[ "$sub" =~ ^(commit|push|tag|merge|rebase|cherry-pick|am|revert|pull|fetch|switch|checkout|worktree)$ ]]; then
      sc_block "Subagents may not run 'git $sub'. The human architect ratifies and commits each phase; agents leave changes uncommitted in the working tree." \
        "Read-only git (status, diff, log, show, blame, ls-files) is allowed."
    fi
  fi

  # code-reviewer: read-only shell only.
  if [[ "$ACTOR" == code-reviewer ]]; then
    ok=0
    if [[ "$c0" == git ]]; then
      sub=""
      j=1
      while (( j < ${#W[@]} )); do
        case "${W[$j]}" in
          -C) j=$((j + 2)) ;;
          --no-pager|-P) j=$((j + 1)) ;;
          -*) sub="__opt"; break ;;
          *) sub=${W[$j]}; break ;;
        esac
      done
      [[ "$sub" =~ $RO_GIT ]] && ok=1
    elif [[ "$c0" =~ $RO_CMDS ]]; then
      ok=1
      if [[ "$c0" == find ]] && matches '[[:space:]]-(delete|exec|execdir|ok|okdir|fprint|fprintf|fls)\b' "$seg"; then ok=0; fi
    elif [[ "$c0" =~ ^(bash|sh)$ && "${W[1]:-}" == -n ]]; then
      ok=1
    elif [[ "$c0" == python3 && "${W[1]:-}" == -m && "${W[2]:-}" == json.tool ]]; then
      ok=1
    elif [[ "$c0" == terraform ]] && [[ "${W[*]}" =~ ^terraform[[:space:]]+(-chdir=[^[:space:]]+[[:space:]]+)?(fmt[[:space:]].*-check|validate)([[:space:]]|$) ]]; then
      ok=1
    fi
    if (( ! ok )); then
      sc_block "code-reviewer is read-only. Command '$c0' is outside the reviewer's read-only shell allowlist." \
        "Allowed: git status/diff/log/show/blame/ls-files/grep, ls, cat, head, tail, wc, grep, rg, find (no -delete/-exec), sort, diff, jq, bash -n, python3 -m json.tool, terraform fmt -check/validate." \
        "Report the finding with file, line, failure input, impact, and owning agent instead."
    fi
  fi
done <<<"$SEGMENTS"

if [[ "$ACTOR" == code-reviewer ]] && matches '>' "$NOREDIR"; then
  sc_block "code-reviewer may not redirect output to files (only to /dev/null)."
fi

exit 0

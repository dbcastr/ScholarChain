# shellcheck shell=bash
# Shared helpers for scripts/*.sh. Owner: infra-engineer. Sourced, never executed.
#
# Conventions every ScholarChain operational script follows:
#   - bash strict mode (set -euo pipefail, IFS of newline and tab), set by the caller;
#   - greppable step markers:   ==> [<script>] STEP <name>
#     and a final result line:  ==> [<script>] RESULT <PASS|FAIL|...> <detail>
#   - explicit exit codes (table below), never a bare `exit 1` without a message;
#   - every cloud call has a timeout (sc_aws, sc_tf); retries only for idempotent calls (sc_retry);
#   - no interactive prompts (terraform -input=false, aws --no-cli-pager);
#   - no secret, credential or profile value is ever printed.
#
# Exit codes shared by all scripts:
#   0  success                      30 terraform command failed
#   2  usage error                  31 secret-like text found in plan output
#   10 required tool missing        40 AWS call failed
#   11 required input missing       50 smoke test failed
#   20 dirty source tree            60 rollback refused by its gate
#   21 approval record mismatch     61 rollback failed
#   22 account or Region mismatch   70 pipeline run failed
#   23 plan metadata refused        71 pipeline run did not finish in time
#   24 artifact missing or invalid  80 cleanup refused by its gate
# Added in Phase 13 (the codes above are unchanged):
#   25 experiment manifest refused  72 experiment run failed
#   26 destination already exists   90 a validation gate failed (check.sh)
#      (immutable raw results or    91 build or packaging failed (package.sh)
#      an evidence archive)         92 secret-like or forbidden file refused (archive-evidence.sh)
# Added in Phase 14 repair 33 (the codes above are unchanged):
#   62 rollback target refused: a target task definition outside its service's own family
#      (rollback.sh, scripts/lib/rollback-target.sh)

SC_NAME="${SC_NAME:-$(basename "${BASH_SOURCE[1]:-$0}" .sh)}"
# The repository that holds this library (not the caller's working directory), so a script always
# acts on its own checkout even when started from another directory.
SC_REPO_ROOT="$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --show-toplevel 2>/dev/null ||
  { cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd; })"
SC_TF_DIR="${SC_REPO_ROOT}/infra/terraform"
SC_AWS_TIMEOUT="${SC_AWS_TIMEOUT:-120}"
SC_TF_TIMEOUT="${SC_TF_TIMEOUT:-3600}"

# sc_usage <script>: the script's header comment (line 2 up to `set -euo pipefail`), unprefixed.
sc_usage() { awk 'NR == 1 { next } /^set -euo pipefail/ { exit } { sub(/^# ?/, ""); print }' "$1"; }

sc_step() { printf '==> [%s] STEP %s\n' "$SC_NAME" "$*"; }
sc_info() { printf '    [%s] %s\n' "$SC_NAME" "$*"; }
sc_warn() { printf 'WARN [%s] %s\n' "$SC_NAME" "$*" >&2; }
sc_result() { printf '==> [%s] RESULT %s\n' "$SC_NAME" "$*"; }

# sc_die <exit-code> <message...>
sc_die() {
  local code="$1"
  shift
  printf 'ERROR [%s] %s\n' "$SC_NAME" "$*" >&2
  sc_result "FAIL exit=${code} $*" >&2
  exit "$code"
}

sc_require_cmd() {
  local c
  for c in "$@"; do
    which "$c" >/dev/null 2>&1 || sc_die 10 "required command not found on PATH: $c"
  done
}

# sc_require_env <NAME>: fails without printing the value.
sc_require_env() {
  local name="$1"
  [[ -n "${!name:-}" ]] || sc_die 11 "required environment variable is not set: ${name}"
}

sc_utc_now() { date -u +%Y-%m-%dT%H:%M:%SZ; }
sc_utc_stamp() { date -u +%Y%m%dT%H%M%SZ; }

sc_git_sha() { git -C "$SC_REPO_ROOT" rev-parse HEAD; }

sc_tree_dirty() { [[ -n "$(git -C "$SC_REPO_ROOT" status --porcelain --untracked-files=normal)" ]]; }

sc_require_clean_tree() {
  if sc_tree_dirty; then
    git -C "$SC_REPO_ROOT" status --short >&2
    sc_die 20 "the source tree is dirty (uncommitted or untracked files); commit or remove them first"
  fi
}

sc_sha256() { sha256sum "$1" | cut -d' ' -f1; }

# sc_aws: the AWS CLI with a timeout, no pager and JSON output; the arguments are passed through.
# (Worded so the static scanner, scripts/tests/lib/aws-calls.sh, sees no call in this comment.)
sc_aws() { timeout "$SC_AWS_TIMEOUT" aws --no-cli-pager --output json "$@"; }

# sc_retry <attempts> <sleep-seconds> <command...>: ONLY for idempotent commands.
sc_retry() {
  local attempts="$1" pause="$2" n=1
  shift 2
  until "$@"; do
    if ((n >= attempts)); then
      return 1
    fi
    sc_warn "attempt ${n}/${attempts} failed; retrying in ${pause}s"
    sleep "$pause"
    n=$((n + 1))
  done
}

# sc_tf <args...>: terraform in the infra directory with a timeout and no prompts.
sc_tf() { timeout "$SC_TF_TIMEOUT" terraform -chdir="${SC_TF_WORKDIR:-$SC_TF_DIR}" "$@"; }

# sc_use_readonly_profile: AWS_PROFILE from SCHOLARCHAIN_AWS_READONLY_PROFILE; static keys unset.
sc_use_readonly_profile() {
  sc_require_env SCHOLARCHAIN_AWS_READONLY_PROFILE
  unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_DEFAULT_PROFILE
  export AWS_PROFILE="$SCHOLARCHAIN_AWS_READONLY_PROFILE"
  sc_info "AWS_PROFILE taken from SCHOLARCHAIN_AWS_READONLY_PROFILE (value not printed)"
}

# sc_caller_account: account ID of the current credentials.
sc_caller_account() { sc_aws sts get-caller-identity --query Account --output text; }

# sc_record_field <file> <key>: value of a "key: value" line of an approval record, read from the
# blob committed at HEAD (never from the working file), so the value is what git stores and what
# the human committed. Prints nothing when the file is not a committed regular file; callers run
# sc_require_tracked_file first and treat an empty value as a refusal.
sc_record_field() {
  local file="$1" key="$2" rel
  rel="$(sc_repo_relpath "$file")" || return 0
  git -C "$SC_REPO_ROOT" cat-file blob "HEAD:${rel}" 2>/dev/null |
    sed -n "s/^[[:space:]]*${key}:[[:space:]]*\([^[:space:]#]*\).*$/\1/p" | head -n 1
}

# sc_require_tracked_file <path> [label]: the file is a regular file (not a symlink, and reached
# through no symlinked directory) inside the repository, committed at HEAD as a regular blob
# (mode 100644 or 100755, never 120000), and byte-identical to that committed blob. Exit 21.
sc_require_tracked_file() {
  local path="$1" label="${2:-approval record}" rel mode type
  [[ ! -L "$path" ]] || sc_die 21 "${label} is a symbolic link, which is refused: $path"
  [[ -f "$path" ]] || sc_die 21 "${label} not found: $path"
  rel="$(sc_repo_relpath "$path")" ||
    sc_die 21 "${label} is outside the repository or reached through a symbolic link: $path"
  git -C "$SC_REPO_ROOT" ls-files --error-unmatch -- "$rel" >/dev/null 2>&1 ||
    sc_die 21 "${label} is not committed: $rel"
  # ls-tree prints "<mode> SP <type> SP <object> TAB <path>"; the scripts' IFS is newline and tab,
  # so split on spaces explicitly.
  IFS=' ' read -r mode type _ < <(git -C "$SC_REPO_ROOT" ls-tree HEAD -- "$rel") ||
    sc_die 21 "${label} is not in the HEAD commit: $rel"
  [[ "$type" == "blob" && ("$mode" == "100644" || "$mode" == "100755") ]] ||
    sc_die 21 "${label} is committed as mode ${mode:-?} ${type:-?}, not a regular file: $rel"
  git -C "$SC_REPO_ROOT" diff --quiet HEAD -- "$rel" ||
    sc_die 21 "${label} has uncommitted changes: $rel"
  git -C "$SC_REPO_ROOT" cat-file blob "HEAD:${rel}" | cmp -s - "$path" ||
    sc_die 21 "${label} differs from the blob committed at HEAD: $rel"
}

# sc_repo_relpath <path>: repository-relative PHYSICAL path of an existing regular file, or
# failure. The file itself must not be a symlink. Its directory is resolved with pwd -P, so a
# symlinked directory yields the real location: outside the repository it fails; inside, the
# caller checks (and git reads) the real path, never the link.
sc_repo_relpath() {
  local path="$1" physical root full
  [[ -f "$path" && ! -L "$path" ]] || return 1
  physical="$(cd "$(dirname "$path")" && pwd -P)" || return 1
  root="$(cd "$SC_REPO_ROOT" && pwd -P)" || return 1
  full="${physical}/$(basename "$path")"
  [[ "$full" == "$root"/* ]] || return 1
  printf '%s\n' "${full#"$root"/}"
}

# sc_require_approved_commit <approved-sha> <approval-record>
#
# Binds HEAD to the commit a human approved, without requiring a commit to contain its own SHA.
# The human flow is: (1) commit the code (commit C); (2) plan or build at C from a clean tree, so
# the plan metadata or the run records git_sha C; (3) write the approval record (which names C and,
# for a deployment, the plan checksum) under docs/agent-runs/ and commit ONLY that file (commit A,
# a descendant of C); (4) run the gated script at A.
# Passes only when ALL hold, else exits 21 with no mutation:
#   - <approved-sha> is a 40-hex commit that exists and is an ancestor of (or equal to) HEAD;
#   - the approval record is committed, unmodified, and lives under docs/agent-runs/;
#   - `git diff --name-only <approved-sha> HEAD` lists nothing but the approval record, so the
#     code, Terraform and scripts at HEAD are byte-identical to the approved commit.
# Any other commit between C and HEAD (code, infra, another record) is drift: re-plan and re-approve.
sc_require_approved_commit() {
  local approved="$1" record="$2" rel changed path
  [[ "$approved" =~ ^[0-9a-f]{40}$ ]] || sc_die 21 "approved Git SHA is not 40 lowercase hex: ${approved}"
  git -C "$SC_REPO_ROOT" cat-file -e "${approved}^{commit}" 2>/dev/null ||
    sc_die 21 "approved commit ${approved} does not exist in this repository"
  git -C "$SC_REPO_ROOT" merge-base --is-ancestor "$approved" HEAD ||
    sc_die 21 "HEAD $(sc_git_sha) does not descend from the approved commit ${approved}"
  sc_require_tracked_file "$record"
  rel="$(sc_repo_relpath "$record")" || sc_die 21 "approval record is outside the repository: ${record}"
  [[ "$rel" == docs/agent-runs/* ]] || sc_die 21 "approval record must live under docs/agent-runs/ (found ${rel})"
  changed="$(git -C "$SC_REPO_ROOT" diff --name-only --no-renames "$approved" HEAD --)" ||
    sc_die 21 "git diff ${approved}..HEAD failed"
  for path in $changed; do
    if [[ "$path" != "$rel" ]]; then
      printf '%s\n' "$changed" >&2
      sc_die 21 "HEAD differs from the approved commit ${approved} in ${path}; only the approval record ${rel} may differ (re-plan and re-approve)"
    fi
  done
  sc_info "HEAD $(sc_git_sha) = approved commit ${approved} plus only the approval record ${rel}"
}

# sc_env_tfvars <env>: path of the environment variable file.
sc_env_tfvars() {
  local env="$1" f
  f="${SC_TF_DIR}/environments/${env}.tfvars"
  [[ -f "$f" ]] || sc_die 2 "unknown environment '${env}': ${f} does not exist"
  printf '%s\n' "$f"
}

sc_validate_env_name() {
  [[ "$1" =~ ^[a-z][a-z0-9-]{1,11}$ ]] || sc_die 2 "invalid environment name: $1"
}

# sc_env_region <env>: the region = "..." value of environments/<env>.tfvars (default us-east-1).
sc_env_region() {
  local f r
  f="$(sc_env_tfvars "$1")"
  r="$(sed -n 's/^region[[:space:]]*=[[:space:]]*"\([a-z0-9-]*\)".*/\1/p' "$f" | head -n 1)"
  printf '%s\n' "${r:-us-east-1}"
}

# Secret-like text: AWS access key IDs, PEM private keys, credential file keys, Secrets Manager
# values, password assignments, bearer tokens, and container-registry auth values (a docker
# config.json "auth", "identitytoken" or "registrytoken" holding base64). One pattern, shared by
# plan.sh's plan-output scan, archive-evidence.sh's archive scan and run-experiment.sh's raw scan.
SC_LEAK_PATTERNS='(AKIA|ASIA)[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----|aws_secret_access_key|aws_session_token|SecretString|"password"[[:space:]]*[:=]|[Bb]earer [A-Za-z0-9._~+/=-]{20,}|"(auth|identitytoken|registrytoken)"[[:space:]]*:[[:space:]]*"[A-Za-z0-9+/]{16,}={0,2}"'

# sc_leak_scan <file...>: true (0) when any file contains secret-like text, AND when the scan
# cannot vouch for every file (a missing, unreadable or other grep error, exit 2): the scan fails
# closed (Phase 13 review F7). Binary files are scanned as text (-a), so a NUL byte does not end
# the scan of a file. Prints nothing on stdout; an unreadable file is reported as a warning (the
# path only, never content).
sc_leak_scan() {
  local rc=0
  grep -Eqa -- "$SC_LEAK_PATTERNS" "$@" 2>/dev/null || rc=$?
  case "$rc" in
    0) return 0 ;;
    1) return 1 ;;
    *)
      sc_warn "secret scan could not read every file (grep exit ${rc}); treated as secret-like (fail closed)"
      return 0
      ;;
  esac
}

# sc_leak_scan_report <file...>: file:line of each secret-like match, never the matching text, and
# file:unreadable for each argument that is not a readable regular file.
sc_leak_scan_report() {
  local f
  for f in "$@"; do
    [[ -f "$f" && -r "$f" ]] || printf '%s:unreadable\n' "$f"
  done
  grep -EHna -o -- "$SC_LEAK_PATTERNS" "$@" 2>/dev/null | cut -d: -f1,2 | sort -u || true
}

# sc_https_base_url <url>: exits 2 unless the value is https://<host>[:port] with no path, query,
# credentials or whitespace (the API base URL of the smoke test and the query-load experiment).
sc_https_base_url() {
  [[ "$1" =~ ^https://[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?(:[0-9]{1,5})?$ ]] ||
    sc_die 2 "the API base URL must be https://<host>[:port] with no path, query or credentials"
}

# sc_yaml_scalar <file> <a.b.c>: the scalar value at a dotted key path of a block-style YAML
# mapping indented by two spaces per level (the committed scholarchain-config-v1 files). Quotes
# and trailing comments are removed. Prints nothing when the path is absent; never evaluates text.
sc_yaml_scalar() {
  awk -v want="$2" '
    BEGIN { n = split(want, parts, ".") }
    /^[[:space:]]*(#|$)/ { next }
    {
      match($0, /^ */); depth = RLENGTH / 2
      line = substr($0, RLENGTH + 1); i = index(line, ":")
      if (i == 0) next
      key = substr(line, 1, i - 1); val = substr(line, i + 1)
      path[depth + 1] = key
      for (d = depth + 2; d <= 32; d++) delete path[d]
      if (depth + 1 != n) next
      ok = 1
      for (d = 1; d <= n; d++) if (path[d] != parts[d]) { ok = 0; break }
      if (!ok) next
      sub(/[[:space:]]+#.*$/, "", val); gsub(/^[[:space:]]+|[[:space:]]+$/, "", val); gsub(/"/, "", val)
      print val; exit
    }' "$1"
}

# sc_api_key_ok <NAME>: the variable holds a well-formed bearer API key (32..512 characters of the
# RFC 6750 b64token alphabet, the services' ApiKeys.isWellFormedKey). Never prints the value.
sc_api_key_ok() {
  local name="$1"
  [[ "${!name:-}" =~ ^[A-Za-z0-9._~+/=-]{32,512}$ ]]
}

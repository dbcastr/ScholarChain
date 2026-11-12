# shellcheck shell=bash
# Pipeline provenance and approval helpers. Owner: infra-engineer. Sourced after common.sh, never
# executed. Used by the bounded-pipeline script; kept here so the checks can be exercised alone.
#
# Job-jar provenance contract (the build half is owned by build-engineer; see BUILD CONTRACT):
#   every job jar built by `sbt packageJobs` carries, in META-INF/MANIFEST.MF,
#     ScholarChain-Git-Sha: <40 lowercase hex>   git rev-parse HEAD when the assembly task ran
#     ScholarChain-Git-Dirty: <true|false>       git status --porcelain --untracked-files=normal
#                                                was non-empty when the assembly task ran
#     ScholarChain-Job: <sbt project name>       hadoop | entityResolution | sparkAnalytics
#   The attributes are inside the jar, so the jar's SHA-256 (recorded in SHA256SUMS, the run
#   manifest and verified again on every EMR node) also covers them.
# The script refuses a jar unless ALL hold (exit 24):
#   1. ScholarChain-Git-Sha equals the approved commit, ScholarChain-Git-Dirty is false, and
#      ScholarChain-Job names the expected project;
#   2. the jar's modification time is not older than the approved commit's committer time;
#   3. the jar's modification time is not older than the newest tracked build input (build.sbt,
#      project/, .sbtopts, .jvmopts, modules/{core,hadoop,entity-resolution,spark}); a checkout
#      or an edit-and-revert after the build touches those files and so refuses a stale jar.
# Checks 2 and 3 are heuristics (a deliberate `touch` defeats them); check 1 is the binding one.

SC_JAR_BUILD_INPUTS=(build.sbt project .sbtopts .jvmopts modules/core modules/hadoop modules/entity-resolution modules/spark)

# sc_jar_manifest_attr <jar> <name>: value of a main-section manifest attribute (continuation
# lines unfolded, CR removed), or nothing.
sc_jar_manifest_attr() {
  local jar="$1" name="$2" mf
  # A jar without a manifest (or an unreadable one) yields nothing; the caller refuses it.
  mf="$(unzip -p "$jar" META-INF/MANIFEST.MF 2>/dev/null)" || mf=""
  printf '%s\n' "$mf" | tr -d '\r' |
    awk -v want="$name" '
      /^$/ { exit }
      /^ / { if (cur != "") val[cur] = val[cur] substr($0, 2); next }
      { i = index($0, ": "); if (i == 0) { cur = ""; next } cur = substr($0, 1, i - 1); val[cur] = substr($0, i + 2) }
      END { if (want in val) print val[want] }'
}

# sc_mtime <file>: modification time, epoch seconds.
sc_mtime() { stat -c %Y -- "$1"; }

# sc_commit_epoch <sha>: committer time of a commit, epoch seconds.
sc_commit_epoch() { git -C "$SC_REPO_ROOT" show -s --format=%ct "$1"; }

# sc_build_inputs_newest_mtime: newest modification time among the tracked build inputs.
sc_build_inputs_newest_mtime() {
  (cd "$SC_REPO_ROOT" && git ls-files -z -- "${SC_JAR_BUILD_INPUTS[@]}" | xargs -0 -r stat -c %Y --) |
    sort -n | tail -n 1
}

# sc_verify_job_jar <jar> <expected-job> <approved-sha> <approved-commit-epoch> <inputs-newest-epoch>
# Exits 24 on any failed check; on success prints one compact JSON object for the run manifest.
sc_verify_job_jar() {
  local jar="$1" job="$2" approved="$3" commit_epoch="$4" inputs_epoch="$5"
  local sha dirty mjob mtime base
  base="$(basename "$jar")"
  [[ -f "$jar" && ! -L "$jar" ]] || sc_die 24 "job jar missing or a symbolic link: ${jar}"
  sha="$(sc_jar_manifest_attr "$jar" ScholarChain-Git-Sha)"
  dirty="$(sc_jar_manifest_attr "$jar" ScholarChain-Git-Dirty)"
  mjob="$(sc_jar_manifest_attr "$jar" ScholarChain-Job)"
  [[ -n "$sha" ]] ||
    sc_die 24 "${base} carries no ScholarChain-Git-Sha manifest attribute, so it cannot be shown to come from ${approved}; 'sbt packageJobs' must embed it (build-engineer dependency, scripts/lib/provenance.sh)"
  [[ "$sha" == "$approved" ]] ||
    sc_die 24 "${base} was built at ${sha}, not at the approved commit ${approved}; run 'sbt clean packageJobs' at the approved commit"
  [[ "$dirty" == "false" ]] ||
    sc_die 24 "${base} was built from a dirty tree (ScholarChain-Git-Dirty: ${dirty:-missing}); rebuild from the clean approved commit"
  [[ "$mjob" == "$job" ]] || sc_die 24 "${base} is the ${mjob:-unnamed} job jar, expected ${job}"
  mtime="$(sc_mtime "$jar")"
  ((mtime >= commit_epoch)) ||
    sc_die 24 "${base} (modified $(date -u -d "@${mtime}" +%FT%TZ)) is older than the approved commit ${approved} ($(date -u -d "@${commit_epoch}" +%FT%TZ)); run 'sbt clean packageJobs' at that commit"
  ((mtime >= inputs_epoch)) ||
    sc_die 24 "${base} is older than a tracked build input (newest $(date -u -d "@${inputs_epoch}" +%FT%TZ)); the sources changed after the build: run 'sbt clean packageJobs'"
  jq -nc --arg job "$job" --arg jar "${jar#"$SC_REPO_ROOT"/}" --arg sum "$(sc_sha256 "$jar")" \
    --arg sha "$sha" --arg dirty "$dirty" --argjson mtime "$mtime" \
    '{job:$job, path:$jar, sha256:$sum, manifestGitSha:$sha, manifestGitDirty:($dirty == "true"), mtimeEpoch:$mtime}'
}

# sc_require_record_window <record> <expires_utc> <max-validity-seconds>
# expires_utc is YYYY-MM-DDTHH:MM:SSZ, in the future, and at most <max-validity-seconds> after the
# committer time of the commit that last changed the record. Exit 21 otherwise.
sc_require_record_window() {
  local record="$1" expires="$2" max="$3" rel exp_epoch commit_epoch now
  [[ "$expires" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]] ||
    sc_die 21 "approval record expires_utc must be YYYY-MM-DDTHH:MM:SSZ (found '${expires}')"
  exp_epoch="$(date -u -d "$expires" +%s 2>/dev/null)" || sc_die 21 "approval record expires_utc is not a valid time"
  rel="$(sc_repo_relpath "$record")" || sc_die 21 "approval record is outside the repository: ${record}"
  commit_epoch="$(git -C "$SC_REPO_ROOT" log -1 --format=%ct HEAD -- "$rel")"
  [[ "$commit_epoch" =~ ^[0-9]+$ ]] || sc_die 21 "cannot read the commit time of ${rel}"
  now="$(date -u +%s)"
  ((now < exp_epoch)) || sc_die 21 "approval record expired at ${expires}; write and commit a new record"
  ((exp_epoch - commit_epoch <= max)) ||
    sc_die 21 "approval record expires_utc is more than $((max / 3600)) hours after the record was committed; shorten it"
}

# sc_require_run_id_unused <run-id> <evidence-root>: no run manifest under <evidence-root>
# (committed or not) records this runId. Exit 21 otherwise.
sc_require_run_id_unused() {
  local run_id="$1" root="$2" m
  [[ -d "$root" ]] || return 0
  while IFS= read -r -d '' m; do
    if [[ "$(jq -r '.runId // empty' "$m" 2>/dev/null)" == "$run_id" ]]; then
      sc_die 21 "run_id ${run_id} was already used (${m#"$SC_REPO_ROOT"/}); one approval record authorizes one run"
    fi
  done < <(find "$root" -name run-manifest.json -type f -print0)
}

# sc_config_snapshots_json <config>: hadoop.snapshots of a scholarchain-config-v1 file (the
# four-space-indented keys of the two-space-indented `snapshots:` mapping directly under the
# top-level `hadoop:` key) as one compact JSON object {"dblp":"YYYY-MM-DD",...}; {} when absent.
# Values are kept as text (quotes removed); the caller decides what to require.
sc_config_snapshots_json() {
  awk '
    /^[^[:space:]#]/ { in_hadoop = ($0 ~ /^hadoop:[[:space:]]*$/); in_snap = 0; next }
    in_hadoop && /^  [^[:space:]#]/ { in_snap = ($0 ~ /^  snapshots:[[:space:]]*$/); next }
    in_hadoop && in_snap && /^    [A-Za-z0-9_-]+:/ {
      line = $0; sub(/^    /, "", line); i = index(line, ":")
      k = substr(line, 1, i - 1); v = substr(line, i + 1)
      sub(/[[:space:]]+#.*$/, "", v); gsub(/"/, "", v); gsub(/^[[:space:]]+|[[:space:]]+$/, "", v)
      print k "\t" v
    }' "$1" | jq -Rnc '[inputs | split("\t") | {(.[0]): .[1]}] | add // {}'
}

# sc_refuse_remote_urls <file...>: exit 2 if a non-comment line names a URL scheme other than
# file:// (s3://, s3a://, s3n://, http://, https://, ftp://, ...). Comment lines (first non-blank
# character '#') are skipped; a URL in a trailing comment is still refused.
sc_refuse_remote_urls() {
  local f found
  for f in "$@"; do
    found="$(grep -vE '^[[:space:]]*#' "$f" | grep -Eio '[a-z][a-z0-9+.-]*://' | grep -viE '^file://$' | sort -u | tr '\n' ' ' || true)"
    [[ -z "$found" ]] || sc_die 2 "local mode refuses remote URL schemes in $(basename "$f"): ${found}(only local paths and file:// are allowed)"
  done
}

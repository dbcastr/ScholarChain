#!/usr/bin/env bash
# Offline self-test of the experiment runner's AWS CLI operations and of its EMR soft-read policy
# (Phase 15 work order 95). Owner: infra-engineer. Reads files and sources libraries only; never
# executes scripts/run-experiment.sh and makes no AWS call (stub aws first on PATH).
#
#   1. CLI allowlist: every "<service> <operation>" that scripts/run-experiment.sh and the
#      libraries it sources call (raw aws or sc_aws, continuation lines joined, comments included;
#      scripts/tests/lib/aws-calls.sh) must be listed in
#      scripts/tests/fixtures/experiment-cli-operations.txt, the operations checked present in the
#      installed CLI's help; a listed operation that is no longer called fails too (the list stays
#      exact), and so does an operation recorded there as absent from the CLI (emr
#      list-instance-groups, which failed run c-p15-10k-05-r1 client-side). A synthetic copy of
#      the r1 line proves the scan sees it. A dynamic service word (`sc_aws "$svc" op`) prints
#      as "? ?" and fails the check (review-report-32 finding 4); the residual the scan cannot
#      see is a call whose command word is not a literal aws or sc_aws (aws-calls.sh header).
#   1b. IAM actions (review-report-32 findings 2 and 3): every allowlisted operation has one "iam"
#      record of the IAM actions the CLI command calls (emr describe-cluster is composite:
#      DescribeCluster, ListInstanceGroups, ListBootstrapActions), and the experiment_operator
#      policy document in infra/terraform/iam.tf lists every recorded action in an Allow
#      statement (action names only: resources and conditions are reviewed in the plan). A copy
#      of iam.tf without ListBootstrapActions must fail the check. HCL comments (#, //, /* */) are
#      stripped before matching (review-report-33 finding 5): copies with the action or an
#      `effect` commented out prove neither counts.
#   2. Soft-read path: sc_experiment_emr_instance_groups builds emr-instance-groups.json in the
#      shape derive.py reads from a describe-cluster output, and fails (so soft_read records a
#      collectionErrors entry) for a fleet cluster, a failure placeholder, invalid JSON or no
#      instance group; sc_experiment_emr_read_soft makes EMR reads soft for C only; static checks
#      that the runner is wired to both and has no fatal instance-group read.
#   3. Raw writes (review-report-32 finding 8): sc_experiment_write_through keeps a file only
#      when the command succeeds with non-empty output and leaves no partial file otherwise; a
#      retried read truncates the partial file per attempt, so a failed first attempt's partial
#      output never prefixes the kept file, and every retried runner read passes sc_retry
#      directly so it is unwrapped (review-report-33 finding 4);
#      sc_experiment_history_read_soft makes GetExecutionHistory soft for C only; static checks
#      that fatal reads and soft reads go through it, that no AWS call in the runner redirects
#      straight into a raw file, and that the history read comes before the C CloudWatch export
#      and cannot end a C run.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
# shellcheck source=scripts/tests/lib/aws-calls.sh
source "${SC_T_DIR}/lib/aws-calls.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-experiment-cli-ops"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/experiment.sh
source "${SC_T_REPO}/scripts/lib/experiment.sh"

runner="${SC_T_REPO}/scripts/run-experiment.sh"
allow_file="${SC_T_DIR}/fixtures/experiment-cli-operations.txt"

echo "== the libraries the runner sources"
# Lines of the form: source "$(dirname "${BASH_SOURCE[0]}")/lib/<name>.sh"
mapfile -t libs < <(sed -n -E 's|^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/([a-z-]+\.sh)"$|\1|p' "$runner")
sc_t_eq "the runner sources common, provenance, experiment, metrics and ingress (query-set leak scan; WO117)" "common.sh provenance.sh experiment.sh metrics.sh ingress.sh" "$(IFS=' '; echo "${libs[*]}")"
sc_t_eq "the runner has no other source or dot command" "${#libs[@]}" "$(grep -cE '^[[:space:]]*(source|\.)[[:space:]]' "$runner" || true)"
scan_files=("$runner")
for l in "${libs[@]}"; do
  scan_files+=("${SC_T_REPO}/scripts/lib/${l}")
  sc_t_eq "lib/${l} sources nothing further (a nested library would escape the scan)" 0 \
    "$(grep -cE '^[[:space:]]*(source|\.)[[:space:]]' "${SC_T_REPO}/scripts/lib/${l}" || true)"
done

echo "== every AWS CLI operation is in the recorded allowlist"
used="$(sc_t_aws_service_ops '[a-z0-9-]+' "${scan_files[@]}" | LC_ALL=C sort -u)"
allowed="$(grep -vE '^(#|absent |iam |$)' "$allow_file" | LC_ALL=C sort -u)"
absent="$(sed -n -E 's/^absent ([a-z0-9-]+ [a-z0-9-]+)$/\1/p' "$allow_file" | LC_ALL=C sort -u)"
printf '    operations called: %s\n' "$(tr '\n' ',' <<<"$used" | sed 's/,$//')"
if [[ -n "$used" ]]; then sc_t_pass "the scan finds the runner's operations"; else sc_t_fail "the scan finds the runner's operations"; fi
extra="$(LC_ALL=C comm -23 <(printf '%s\n' "$used") <(printf '%s\n' "$allowed"))"
sc_t_eq "no operation outside the allowlist (a dynamic or unreadable operation prints as '?')" "" "$extra"
stale="$(LC_ALL=C comm -13 <(printf '%s\n' "$used") <(printf '%s\n' "$allowed"))"
sc_t_eq "no allowlist entry that is no longer called" "" "$stale"
sc_t_eq "every allowlisted operation is a list, get or describe read" "" \
  "$(awk '$2 !~ /^(list|get|describe)-/' <<<"$allowed")"
sc_t_eq "the allowlist file is sorted (reviewable diffs)" "$allowed" "$(grep -vE '^(#|absent |iam |$)' "$allow_file")"
if [[ -n "$absent" ]]; then sc_t_pass "the allowlist records the operations known absent from the CLI"; else sc_t_fail "the allowlist records the operations known absent from the CLI"; fi
sc_t_eq "no operation known absent from the installed CLI is called" "" \
  "$(LC_ALL=C comm -12 <(printf '%s\n' "$used") <(printf '%s\n' "$absent"))"
sc_t_eq "no operation known absent from the installed CLI is allowlisted" "" \
  "$(LC_ALL=C comm -12 <(printf '%s\n' "$allowed") <(printf '%s\n' "$absent"))"
sc_t_eq "emr list-instance-groups (run c-p15-10k-05-r1) is recorded absent" "emr list-instance-groups" \
  "$(grep -x 'emr list-instance-groups' <<<"$absent" || true)"

echo "== the scan would have caught the r1 defect (synthetic lines, never the runner)"
syn="${SC_T_TMP}/r1-line.sh"
# shellcheck disable=SC2016 # literal script text to scan, not expansions
printf '%s\n' '    sc_retry 3 10 sc_aws emr list-instance-groups --cluster-id "$cluster_id" >"${raw}/emr-instance-groups.json" || fail_run "x"' >"$syn"
sc_t_eq "the r1 line is seen as emr list-instance-groups" "emr list-instance-groups" "$(sc_t_aws_service_ops '[a-z0-9-]+' "$syn")"
syn_extra="$(LC_ALL=C comm -23 <(sc_t_aws_service_ops '[a-z0-9-]+' "${scan_files[@]}" "$syn" | LC_ALL=C sort -u) <(printf '%s\n' "$allowed"))"
sc_t_eq "with the r1 line added, the allowlist check fails on it" "emr list-instance-groups" "$syn_extra"
# shellcheck disable=SC2016,SC1003 # literal script text (a trailing backslash continues the line)
printf '%s\n' 'sc_retry 3 10 sc_aws emr \' '  "$op" --cluster-id x' >"$syn"
sc_t_eq "a dynamic operation on a continuation line is '?' (never allowlisted)" "emr ?" "$(sc_t_aws_service_ops '[a-z0-9-]+' "$syn")"

echo "== a dynamic service word is '? ?' and fails the check (review-report-32 finding 4)"
# shellcheck disable=SC2016 # literal script text to scan, not expansions
printf '%s\n' '  json="$(sc_retry 3 10 sc_aws "$svc" describe-cluster --cluster-id x)"' >"$syn"
sc_t_eq "sc_aws \"\$svc\" op is '? ?'" "? ?" "$(sc_t_aws_service_ops '[a-z0-9-]+' "$syn")"
sc_t_eq "it is '? ?' whatever the service regex (never filtered out)" "? ?" "$(sc_t_aws_service_ops 'ecr' "$syn")"
syn_extra="$(LC_ALL=C comm -23 <(sc_t_aws_service_ops '[a-z0-9-]+' "${scan_files[@]}" "$syn" | LC_ALL=C sort -u) <(printf '%s\n' "$allowed"))"
sc_t_eq "with a dynamic service word added, the allowlist check fails on it" "? ?" "$syn_extra"
# shellcheck disable=SC2016
printf '%s\n' 'x="$(aws --region us-east-1 $(pick) list-things)"' >"$syn"
sc_t_eq "a command substitution as the service word is '? ?'" "? ?" "$(sc_t_aws_service_ops '[a-z0-9-]+' "$syn")"
# shellcheck disable=SC2016
printf '%s\n' 'my_aws() { aws "$@"; }' >"$syn"
sc_t_eq "a forwarder other than the sc_aws definition is '? ?'" "? ?" "$(sc_t_aws_service_ops '[a-z0-9-]+' "$syn")"
# shellcheck disable=SC2016
printf '%s\n' 'sc_aws() { timeout "$SC_AWS_TIMEOUT" aws --no-cli-pager --output json "$@"; }' >"$syn"
sc_t_eq "the sc_aws definition (the one forwarder) prints nothing" "" "$(sc_t_aws_service_ops '[a-z0-9-]+' "$syn")"
sc_t_eq "the real sc_aws definition in common.sh is that exact line" 1 \
  "$(grep -cxF "$(cat "$syn")" "${SC_T_REPO}/scripts/lib/common.sh" || true)"

echo "== IAM actions of every operation, granted by experiment_operator (review-report-32 findings 2, 3)"
iam_ops="$(awk '$1 == "iam" { print $2, $3 }' "$allow_file")"
sc_t_eq "every allowlisted operation has an iam record, and no other operation has one" "$allowed" "$(LC_ALL=C sort -u <<<"$iam_ops")"
sc_t_eq "one iam record per operation" "$(wc -l <<<"$allowed")" "$(wc -l <<<"$iam_ops")"
sc_t_eq "each iam record directly follows its operation line" "" \
  "$(awk '/^(#|$)/ { next } $1 == "iam" { if (prev != $2 " " $3) print; } { prev = $0 }' "$allow_file")"
sc_t_eq "every recorded action is service:Action, or '-' only for sts get-caller-identity" "" \
  "$(awk '$1 == "iam" { for (i = 4; i <= NF; i++) if (!($i ~ /^[a-z0-9-]+:[A-Z][A-Za-z0-9]+$/ || ($i == "-" && $2 " " $3 == "sts get-caller-identity" && NF == 4))) print }' "$allow_file")"
sc_t_eq "emr describe-cluster records the composite command's three API calls" \
  "elasticmapreduce:DescribeCluster elasticmapreduce:ListInstanceGroups elasticmapreduce:ListBootstrapActions" \
  "$(awk '$1 == "iam" && $2 == "emr" && $3 == "describe-cluster" { $1 = $2 = $3 = ""; sub(/^ +/, ""); print }' "$allow_file")"
required="$(awk '$1 == "iam" { for (i = 4; i <= NF; i++) if ($i != "-") print $i }' "$allow_file" | LC_ALL=C sort -u)"
# policy_actions <iam.tf>: the actions listed in `actions = [...]` of the experiment_operator
# policy document (single- or multi-line lists), one per line; a statement effect other than
# Allow, or a not_actions list, prints a "REFUSED" line (a listed action could then be denied).
# HCL comments are removed first (review-report-33 finding 5): `#` and `//` to the end of the line
# and `/* ... */`, also across lines, but not inside a quoted string or a `${...}`/`%{...}`
# template sequence (whose nested quotes, as in "${aws_s3_bucket.data["logs"].arn}/...", are
# tracked), so a commented-out action is not granted and a commented `effect` is not read.
# Not modelled: heredoc strings (<<EOT), which the policy document does not use.
policy_actions() {
  awk '
    # strip(s): s without HCL comments. st is a stack of open contexts across lines (s: string,
    # i: template sequence, b: brace inside a template sequence); blk is an open /* comment.
    # Also sets code: the characters of s outside every string and comment (so the `]` of an
    # index inside "${...}" does not end an actions list).
    function strip(s,   out, i, n, c, c2, top) {
      out = ""; code = ""; n = length(s); i = 1
      while (i <= n) {
        c = substr(s, i, 1); c2 = substr(s, i, 2); top = substr(st, length(st), 1)
        if (blk) { if (c2 == "*/") { blk = 0; i += 2 } else i++; continue }
        if (top == "s") {
          if (c == "\\" || c2 == "$$" || c2 == "%%") { out = out c2; i += 2; continue }
          if (c2 == "${" || c2 == "%{") { out = out c2; st = st "i"; i += 2; continue }
          if (c == "\"") st = substr(st, 1, length(st) - 1)
          out = out c; i++; continue
        }
        if (c == "#" || c2 == "//") break
        if (c2 == "/*") { blk = 1; i += 2; continue }
        if (c == "\"") st = st "s"
        else if (c == "{" && st != "") st = st "b"
        else if (c == "}" && (top == "i" || top == "b")) st = substr(st, 1, length(st) - 1)
        else if (st == "") code = code c
        out = out c; i++
      }
      return out
    }
    /^data "aws_iam_policy_document" "experiment_operator" [{]/ { on = 1; next }
    !on { next }
    { line = strip($0) }
    line ~ /^}[ \t]*$/ { exit }
    line ~ /^[ \t]*effect[ \t]*=/ && line !~ /"Allow"/ { print "REFUSED effect: " line }
    line ~ /^[ \t]*not_actions[ \t]*=/ { print "REFUSED not_actions: " line }
    line ~ /^[ \t]*actions[ \t]*=/ { inact = 1 }
    inact {
      t = line
      while (match(t, /"[a-z0-9-]+:[A-Za-z0-9]+"/)) { print substr(t, RSTART + 1, RLENGTH - 2); t = substr(t, RSTART + RLENGTH) }
      if (code ~ /\]/) inact = 0
    }' "$1"
}
iam_tf="${SC_T_REPO}/infra/terraform/iam.tf"
granted="$(policy_actions "$iam_tf" | LC_ALL=C sort -u)"
if grep -qx 'elasticmapreduce:ListClusters' <<<"$granted"; then sc_t_pass "the experiment_operator policy document is found and parsed"; else sc_t_fail "the experiment_operator policy document is found and parsed"; fi
sc_t_eq "the policy has only Allow statements and no not_actions" "" "$(grep '^REFUSED' <<<"$granted" || true)"
sc_t_eq "experiment_operator grants every recorded IAM action" "" "$(LC_ALL=C comm -23 <(printf '%s\n' "$required") <(printf '%s\n' "$granted"))"
sc_t_eq "experiment_operator does not grant ListInstanceFleets (instance-group clusters only; not widened)" "" \
  "$(grep -x 'elasticmapreduce:ListInstanceFleets' <<<"$granted" || true)"
mut_tf="${SC_T_TMP}/iam-without-list-bootstrap-actions.tf"
grep -v 'elasticmapreduce:ListBootstrapActions' "$iam_tf" >"$mut_tf"
sc_t_eq "a copy of iam.tf without ListBootstrapActions fails the check on exactly that action" "elasticmapreduce:ListBootstrapActions" \
  "$(LC_ALL=C comm -23 <(printf '%s\n' "$required") <(policy_actions "$mut_tf" | LC_ALL=C sort -u))"
sed 's/^    sid = "ReadProjectEmrClusters"$/&\n    effect = "Deny"/' "$iam_tf" >"$mut_tf"
sc_t_eq "a copy with a Deny statement is refused" 1 "$(policy_actions "$mut_tf" | grep -c '^REFUSED effect' || true)"

echo "== comments in the policy document are not read as grants or effects (review-report-33 finding 5)"
sc_t_eq "the experiment_operator document lists ListBootstrapActions on exactly one line (the mutations below edit it)" 1 \
  "$(awk '/^data "aws_iam_policy_document" "experiment_operator" [{]/ { on = 1 } on { print } on && /^}$/ { exit }' "$iam_tf" |
    grep -c '^      "elasticmapreduce:ListBootstrapActions",$' || true)"
# missing_after <sed script>: the recorded actions a mutated copy of iam.tf does not grant.
missing_after() {
  sed "$1" "$iam_tf" >"$mut_tf"
  LC_ALL=C comm -23 <(printf '%s\n' "$required") <(policy_actions "$mut_tf" | grep -v '^REFUSED' | LC_ALL=C sort -u)
}
# refused_after <sed script>: the REFUSED lines of a mutated copy.
refused_after() {
  sed "$1" "$iam_tf" >"$mut_tf"
  policy_actions "$mut_tf" | grep '^REFUSED' || true
}
bsa='"elasticmapreduce:ListBootstrapActions",'
sc_t_eq "an action commented out with # is not granted" "elasticmapreduce:ListBootstrapActions" \
  "$(missing_after "s|^      ${bsa}\$|      # ${bsa}|")"
sc_t_eq "an action commented out with // is not granted" "elasticmapreduce:ListBootstrapActions" \
  "$(missing_after "s|^      ${bsa}\$|      // ${bsa}|")"
sc_t_eq "an action inside a one-line /* */ comment is not granted" "elasticmapreduce:ListBootstrapActions" \
  "$(missing_after "s|^      ${bsa}\$|      /* ${bsa} */|")"
sc_t_eq "an action inside a multi-line /* */ comment is not granted" "elasticmapreduce:ListBootstrapActions" \
  "$(missing_after "s|^      ${bsa}\$|      /*\n      ${bsa}\n      */|")"
sc_t_eq "an action after a closed /* */ comment on its line is granted" "" \
  "$(missing_after "s|^      ${bsa}\$|      /* old */ ${bsa}|")"
sc_t_eq "an action before a trailing comment is granted, the commented one is not" "" \
  "$(missing_after "s|^      ${bsa}\$|      ${bsa} # \"elasticmapreduce:ListInstanceFleets\",|")"
sc_t_eq "the trailing-commented ListInstanceFleets is not granted" "" \
  "$(policy_actions "$mut_tf" | grep -x 'elasticmapreduce:ListInstanceFleets' || true)"
sc_t_eq "# and // inside a quoted template with nested quotes are not comments" "" \
  "$(missing_after "s|^      ${bsa}\$|      \"\${local.x[\"a#b//c\"]}\", ${bsa}|")"
sc_t_eq "an effect commented out with # is not read" "" \
  "$(refused_after 's/^    sid = "ReadProjectEmrClusters"$/&\n    # effect = "Deny"/')"
sc_t_eq "an effect commented out with // is not read" "" \
  "$(refused_after 's/^    sid = "ReadProjectEmrClusters"$/&\n    \/\/ effect = "Deny"/')"
sc_t_eq "an effect inside a /* */ comment is not read" "" \
  "$(refused_after 's/^    sid = "ReadProjectEmrClusters"$/&\n    \/*\n    effect = "Deny"\n    *\//')"
sc_t_eq "a Deny effect whose trailing comment says \"Allow\" is refused" 1 \
  "$(refused_after 's/^    sid = "ReadProjectEmrClusters"$/&\n    effect = "Deny" # "Allow"/' | grep -c '^REFUSED effect' || true)"
sc_t_eq "a not_actions list after a closed comment is refused" 1 \
  "$(refused_after 's/^    sid = "ReadProjectEmrClusters"$/&\n    \/* x *\/ not_actions = ["s3:GetObject"]/' | grep -c '^REFUSED not_actions' || true)"

echo "== instance groups from the describe-cluster output (soft read; derive.py shape)"
cl="${SC_T_TMP}/emr-cluster.json"
ig="${SC_T_TMP}/emr-instance-groups.json"
# A trimmed INSTANCE_GROUP describe-cluster output with the fields of run c-p15-10k-05-r1.
jq -n '{Cluster:{Id:"j-TEST", InstanceCollectionType:"INSTANCE_GROUP", Name:"scholarchain-course-pipeline-x",
  InstanceGroups:[
    {Id:"ig-CORE", Name:"core", Market:"ON_DEMAND", InstanceGroupType:"CORE", InstanceType:"m5.xlarge",
     RequestedInstanceCount:1, RunningInstanceCount:0, Status:{State:"TERMINATED"}},
    {Id:"ig-PRIMARY", Name:"primary", Market:"ON_DEMAND", InstanceGroupType:"MASTER", InstanceType:"m5.xlarge",
     RequestedInstanceCount:1, RunningInstanceCount:0, Status:{State:"TERMINATED"}}]}}' >"$cl"
if sc_experiment_emr_instance_groups "$cl" >"$ig"; then sc_t_pass "an INSTANCE_GROUP cluster gives instance groups"; else sc_t_fail "an INSTANCE_GROUP cluster gives instance groups"; fi
sc_t_eq "the ListInstanceGroups response shape: InstanceGroups, plus the Source of the copy" "InstanceGroups,Source" "$(jq -r 'keys | join(",")' "$ig")"
sc_t_eq "Source names the raw file and field" "emr-cluster.json Cluster.InstanceGroups" "$(jq -r '.Source | "\(.file) \(.field)"' "$ig")"
# The fields experiments/tools/derive.py reads from emr-instance-groups.json (emr_instance_groups.csv
# and the instance roles of emr_instance_rows) and the runner's resourceLimits.emrInstanceGroups.
sc_t_eq "every field derive.py and resourceLimits use is copied unchanged" \
  "ig-CORE core CORE ON_DEMAND m5.xlarge 1 0|ig-PRIMARY primary MASTER ON_DEMAND m5.xlarge 1 0" \
  "$(jq -r '[.InstanceGroups[] | [.Id, .Name, .InstanceGroupType, .Market, .InstanceType, .RequestedInstanceCount, .RunningInstanceCount] | join(" ")] | join("|")' "$ig")"
sc_t_eq "the whole group objects are kept (Status too)" "TERMINATED" "$(jq -r '.InstanceGroups[0].Status.State' "$ig")"
not_ig() {
  printf '%s' "$1" >"$cl"
  if out="$(sc_experiment_emr_instance_groups "$cl")"; then echo "accepted:${out}"; else echo "refused:${out}"; fi
}
sc_t_eq "an INSTANCE_FLEET cluster is refused (soft: collectionErrors)" "refused:" \
  "$(not_ig '{"Cluster":{"InstanceCollectionType":"INSTANCE_FLEET","InstanceFleets":[{"Id":"if-1"}]}}')"
sc_t_eq "a soft-read failure placeholder is refused" "refused:" "$(not_ig '{"error":"emr describe-cluster failed"}')"
sc_t_eq "invalid JSON is refused, with nothing printed" "refused:" "$(not_ig '{"Cluster":')"
sc_t_eq "an empty file is refused" "refused:" "$(not_ig '')"
sc_t_eq "no instance group is refused" "refused:" "$(not_ig '{"Cluster":{"InstanceCollectionType":"INSTANCE_GROUP","InstanceGroups":[]}}')"
sc_t_eq "a group without an InstanceType is refused" "refused:" \
  "$(not_ig '{"Cluster":{"InstanceCollectionType":"INSTANCE_GROUP","InstanceGroups":[{"Id":"ig-1","InstanceGroupType":"CORE"}]}}')"
sc_t_eq "a non-object document is refused" "refused:" "$(not_ig '[1,2]')"

echo "== EMR read policy per kind"
soft() { if sc_experiment_emr_read_soft "$1"; then echo soft; else echo fatal; fi; }
sc_t_eq "embedding-backlog (C): EMR reads are soft" soft "$(soft embedding-backlog)"
sc_t_eq "pipeline-baseline (A): EMR reads are fatal" fatal "$(soft pipeline-baseline)"
sc_t_eq "pipeline-burst (B): EMR reads are fatal" fatal "$(soft pipeline-burst)"
sc_t_eq "an empty kind is fatal" fatal "$(soft "")"

echo "== the runner is wired to the soft paths (static check of the script text)"
body="$(awk '/^run_pipeline_kind\(\) [{]/ { on = 1 } on { print } on && /^}$/ { exit }' "$runner")"
emr_body="$(awk '/^emr_read\(\) [{]/ { on = 1 } on { print } on && /^}$/ { exit }' "$runner")"
if [[ -n "$body" && -n "$emr_body" ]]; then sc_t_pass "run_pipeline_kind and emr_read found"; else sc_t_fail "run_pipeline_kind and emr_read found"; fi
# shellcheck disable=SC2016 # literal script text to find, not expansions
if grep -qF 'if sc_experiment_emr_read_soft "$kind"; then' <<<"$emr_body" && grep -qF 'soft_read "$name" "$what" "$@"' <<<"$emr_body"; then
  sc_t_pass "emr_read soft-reads when sc_experiment_emr_read_soft says so"
else
  sc_t_fail "emr_read soft-reads when sc_experiment_emr_read_soft says so"
fi
# shellcheck disable=SC2016
if grep -qF 'sc_experiment_emr_read_soft "$kind" || fail_run "${cluster_gap} failed"' <<<"$body"; then
  sc_t_pass "a failed cluster lookup is fatal only where EMR reads are not soft"
else
  sc_t_fail "a failed cluster lookup is fatal only where EMR reads are not soft"
fi
for f in emr-cluster.json emr-steps.json; do
  if grep -qE "^    emr_read ${f//./\\.} " <<<"$body"; then sc_t_pass "${f} goes through emr_read"; else sc_t_fail "${f} goes through emr_read"; fi
done
# shellcheck disable=SC2016
if grep -A1 -E '^    soft_read emr-instance-groups\.json ' <<<"$body" | grep -qF 'sc_experiment_emr_instance_groups "${raw}/emr-cluster.json"'; then
  sc_t_pass "emr-instance-groups.json is a soft_read of sc_experiment_emr_instance_groups"
else
  sc_t_fail "emr-instance-groups.json is a soft_read of sc_experiment_emr_instance_groups"
fi
sc_t_eq "no fail_run names the instance groups" 0 "$(grep -ciE 'fail_run[^#]*instance.?group' <<<"$body" || true)"
l_ig="$(grep -n -m 1 'soft_read emr-instance-groups.json' <<<"$body" | cut -d: -f1)"
l_cw="$(grep -n -m 1 'export_metrics sc_cw_set_embedding' <<<"$body" | cut -d: -f1)"
if [[ -n "$l_ig" && -n "$l_cw" ]] && ((l_ig < l_cw)); then
  sc_t_pass "the C CloudWatch export follows the EMR reads in the same function"
else
  sc_t_fail "the C CloudWatch export follows the EMR reads in the same function (lines ${l_ig:-?} ${l_cw:-?})"
fi

echo "== raw writes through a partial file (review-report-32 finding 8)"
wt="${SC_T_TMP}/write-through"
mkdir -p "$wt"
wt_ok() { printf '{"events":[]}\n'; }
wt_truncated() { printf '{"events":[{"id"'; return 7; }
wt_empty() { :; }
wt_silent_fail() { return 3; }
# wt_case <name> <command...>: "<rc> <file kept: yes|no> <partial left: yes|no>"
wt_case() {
  local name="$1" rc=0
  shift
  sc_experiment_write_through "${wt}/${name}" "$@" || rc=$?
  printf '%s %s %s\n' "$rc" "$([[ -e "${wt}/${name}" ]] && echo yes || echo no)" "$([[ -e "${wt}/${name}.partial" ]] && echo yes || echo no)"
}
sc_t_eq "a successful read is kept, with no partial file left" "0 yes no" "$(wt_case ok.json wt_ok)"
sc_t_eq "the kept file holds the command's output unchanged" '{"events":[]}' "$(cat "${wt}/ok.json")"
sc_t_eq "a failed read with partial output keeps no file and no partial file, and returns its code" "7 no no" "$(wt_case truncated.json wt_truncated)"
sc_t_eq "a successful read with empty output keeps no file (never a 0-byte raw file), code 1" "1 no no" "$(wt_case empty.json wt_empty)"
sc_t_eq "a failed read with no output keeps no file, and returns its code" "3 no no" "$(wt_case silent.json wt_silent_fail)"

echo "== retried raw reads truncate the partial file per attempt (review-report-33 finding 4)"
# wt_flaky: attempt 1 prints partial output and fails; later attempts succeed. The attempt number
# is kept in a file because each wt_case runs in a command substitution.
wt_count="${SC_T_TMP}/write-through-attempts"
wt_flaky() {
  local n
  n=$(($(cat "$wt_count") + 1))
  echo "$n" >"$wt_count"
  if ((n == 1)); then
    printf '{"events":[{"id"'
    return 7
  fi
  printf '{"events":[{"id":%s}]}\n' "$n"
}
wt_always_partial() { printf '{"events":[{"id"'; return 5; }
echo 0 >"$wt_count"
sc_t_eq "first attempt fails with partial output, second succeeds: kept, no partial file" "0 yes no" \
  "$(wt_case retried.json sc_retry 3 0 wt_flaky 2>/dev/null)"
sc_t_eq "the command ran twice" 2 "$(cat "$wt_count")"
sc_t_eq "the kept file holds only the second attempt's output (no failed-attempt prefix)" '{"events":[{"id":2}]}' "$(cat "${wt}/retried.json")"
if jq -e . "${wt}/retried.json" >/dev/null 2>&1; then sc_t_pass "the kept retried file is valid JSON"; else sc_t_fail "the kept retried file is valid JSON"; fi
sc_t_eq "every attempt fails with partial output: no file, no partial file, sc_retry's code 1" "1 no no" \
  "$(wt_case retried-failed.json sc_retry 2 0 wt_always_partial 2>/dev/null)"
# The control: a retry hidden behind another command word is not unwrapped, and the concatenation
# the unwrap prevents is what it would keep (documents why the runner passes sc_retry directly).
wt_hidden_retry() { sc_retry 3 0 wt_flaky; }
echo 0 >"$wt_count"
wt_case hidden.json wt_hidden_retry >/dev/null 2>&1
sc_t_eq "control: a hidden retry concatenates the attempts (so call sites must pass sc_retry directly)" \
  '{"events":[{"id"{"events":[{"id":2}]}' "$(cat "${wt}/hidden.json")"
# Call sites: every soft_read, emr_read or fatal_read of the runner that retries (continuation lines
# joined) passes sc_retry as the command word right after the raw file name and the description,
# so sc_experiment_write_through unwraps it; none hides it behind another word.
wt_sites="$(awk '{ line = $0; while (line ~ /\\[ \t]*$/) { sub(/\\[ \t]*$/, " ", line); if ((getline nxt) <= 0) break; line = line nxt }
  if (line ~ /(^|[ \t])(soft|emr|fatal)_read[ \t]+[^ \t]+[ \t]+"/ && line ~ /sc_retry/) print line }' "$runner")"
sc_t_eq "the runner's retried raw reads (history x2, describe-cluster, list-steps, list-instances, managed scaling)" 6 \
  "$(grep -c . <<<"$wt_sites" || true)"
sc_t_eq "each of them passes sc_retry <attempts> <pause> directly after the description" "" \
  "$(grep -vE '(soft|emr|fatal)_read[[:space:]]+[^[:space:]]+[[:space:]]+"[^"]*"[[:space:]]+sc_retry [0-9]+ [0-9]+ ' <<<"$wt_sites" || true)"
# shellcheck disable=SC2016 # literal script text, not expansions
sc_t_eq "control: a synthetic call site that hides sc_retry behind another word is flagged" 1 \
  "$(printf '%s\n' '  soft_read x.json "d" wrapped sc_retry 3 10 read-x || true' |
    grep -cvE '(soft|emr|fatal)_read[[:space:]]+[^[:space:]]+[[:space:]]+"[^"]*"[[:space:]]+sc_retry [0-9]+ [0-9]+ ' || true)"
hist() { if sc_experiment_history_read_soft "$1"; then echo soft; else echo fatal; fi; }
sc_t_eq "embedding-backlog (C): GetExecutionHistory is soft" soft "$(hist embedding-backlog)"
sc_t_eq "pipeline-baseline (A): GetExecutionHistory is fatal" fatal "$(hist pipeline-baseline)"
sc_t_eq "pipeline-burst (B): GetExecutionHistory is fatal" fatal "$(hist pipeline-burst)"
sc_t_eq "an empty kind: GetExecutionHistory is fatal" fatal "$(hist "")"

fn_body() { awk -v f="^$1\\\\(\\\\) [{]" '$0 ~ f { on = 1 } on { print } on && /^}$/ { exit }' "$runner"; }
soft_body="$(fn_body soft_read)"
fatal_body="$(fn_body fatal_read)"
hist_body="$(fn_body history_read)"
if [[ -n "$soft_body" && -n "$fatal_body" && -n "$hist_body" ]]; then sc_t_pass "soft_read, fatal_read and history_read found"; else sc_t_fail "soft_read, fatal_read and history_read found"; fi
# shellcheck disable=SC2016 # literal script text to find, not expansions
if grep -qF 'sc_experiment_write_through "${raw}/${name}" "$@" 2>/dev/null' <<<"$soft_body"; then
  sc_t_pass "soft_read writes through sc_experiment_write_through"
else
  sc_t_fail "soft_read writes through sc_experiment_write_through"
fi
# shellcheck disable=SC2016
if grep -qF 'sc_experiment_write_through "${raw}/${name}" "$@" ||' <<<"$fatal_body" && grep -qF 'fail_run "${what} failed' <<<"$fatal_body"; then
  sc_t_pass "fatal_read writes through sc_experiment_write_through and fails the run on failure"
else
  sc_t_fail "fatal_read writes through sc_experiment_write_through and fails the run on failure"
fi
# shellcheck disable=SC2016
if grep -qF 'fatal_read "$name" "$what" "$@"' <<<"$emr_body"; then
  sc_t_pass "the fatal EMR read (A, B) goes through fatal_read"
else
  sc_t_fail "the fatal EMR read (A, B) goes through fatal_read"
fi
# shellcheck disable=SC2016
if grep -qF 'if sc_experiment_history_read_soft "$kind"; then' <<<"$hist_body" &&
  grep -qE '^    SC_AWS_TIMEOUT=300 soft_read execution-history\.json ' <<<"$hist_body" &&
  grep -qE '^  SC_AWS_TIMEOUT=300 fatal_read execution-history\.json ' <<<"$hist_body"; then
  sc_t_pass "history_read is soft_read where sc_experiment_history_read_soft says so, fatal_read otherwise"
else
  sc_t_fail "history_read is soft_read where sc_experiment_history_read_soft says so, fatal_read otherwise"
fi
sc_t_eq "history_read's soft branch cannot end the run (no fail_run before its return)" 0 \
  "$(awk '/if sc_experiment_history_read_soft/ { on = 1 } on && /return 0/ { exit } on && /fail_run/ { n++ } END { print n + 0 }' <<<"$hist_body")"
sc_t_eq "run_pipeline_kind reads the history only through history_read" "1 0" \
  "$(grep -cE '^  history_read$' <<<"$body" || true) $(grep -c 'get-execution-history' <<<"$body" || true)"
l_hist="$(grep -n -m 1 '^  history_read$' <<<"$body" | cut -d: -f1)"
if [[ -n "$l_hist" && -n "$l_cw" ]] && ((l_hist < l_cw)); then
  sc_t_pass "the C CloudWatch export follows the history read"
else
  sc_t_fail "the C CloudWatch export follows the history read (lines ${l_hist:-?} ${l_cw:-?})"
fi
# No AWS call's stdout goes straight into a raw file (continuation lines joined): every AWS read
# reaches experiments/<id>/raw/<run>/ through sc_experiment_write_through or a variable.
direct="$(awk '{ line = $0; while (line ~ /\\[ \t]*$/) { sub(/\\[ \t]*$/, " ", line); if ((getline nxt) <= 0) break; line = line nxt }
  if (line ~ /(^|[^A-Za-z0-9_])(sc_)?aws[ \t]/ && line ~ /[>][>]?[ \t]*"[$][{]raw[}]\//) print NR ": " line }' "$runner")"
sc_t_eq "no AWS call in the runner redirects straight into a raw file" "" "$direct"
# shellcheck disable=SC2016
sc_t_eq "no command output is redirected straight into a raw file by \"\$@\"" 0 "$(grep -cF '"$@" >"${raw}/' "$runner" || true)"

sc_t_done test-experiment-cli-ops

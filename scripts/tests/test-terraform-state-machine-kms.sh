#!/usr/bin/env bash
# Checks of the state machine KMS guard (Phase 14 repairs 12 and 13; infra/terraform/iam.tf
# StateMachineEncryption, infra/terraform/tests/state_machine_kms.tftest.hcl). Owner:
# infra-engineer. The bounded pipeline run p14-sample-01 could not start: StartExecution failed
# with KmsAccessDeniedException because the execution role's only kms:GenerateDataKey grant on the
# state machine's key required kms:ViaService = states.<region>.amazonaws.com, and Step Functions
# calls KMS with the execution role's own credentials (no forward access session), so ViaService
# never matched. validate, the review plans and checkov had passed. This test makes that defect
# fail scripts/check.sh (gate G9):
#
#   K1 coverage (Phase 14 repair 13): every resource "aws_sfn_state_machine" in
#      infra/terraform/*.tf, whatever its encryption type (literal or not), has in
#      tests/state_machine_kms.tftest.hcl the seven assertions marked "kms[<name>] <kind>:" (name,
#      binding, count, shape, grant, viaservice, logdelivery), each referring to what it must
#      check (logdelivery: the document's SourceArn statements and
#      local.state_machine_log_source_arn_pattern, Phase 14 repair 14): the name
#      assertion to the resource's name and local.state_machine_names["<name>"]; the binding to its
#      customer managed key, its role R and the inline role policy P attached to R; count, shape,
#      grant and viaservice to the statements of the document D that P takes its policy from (read
#      from infra/terraform/*.tf, because P's policy attribute is unknown during a plan), and shape
#      and grant to local.state_machine_arns["<name>"]. A mere mention of the address is not
#      coverage. The scan is mutation-checked in private copies: a synthetic state machine with a
#      literal encryption type, one with a non-literal type, one named only in a (marked) name
#      assertion, the pipeline's grant assertion removed, and the pipeline role policy pointed at
#      another document, are each reported.
#   K2 rules: tests/state_machine_kms.tftest.hcl, a plan with a MOCKED AWS provider (no
#      credentials, no AWS call, no state), passes with environments/course.tfvars, and with
#      course.tfvars plus course-all-toggles.tfvars.
#   K3 mutations, each in a private copy, each must fail that test on the named assertion:
#      a. the pipeline role's StateMachineEncryption condition is put back to kms:ViaService =
#         states.us-east-1.amazonaws.com (the p14-sample-01 defect);
#      b. the service-rollback role's statement names the pipeline state machine's ARN;
#      c. the pipeline state machine is renamed, so the ARN in its role's condition no longer names it;
#      d. the pipeline role's document gains a second, unconditioned statement granting kms:Decrypt
#         and kms:GenerateDataKey on the data key; it must fail on the grant assertion and on no
#         other (Phase 14 repair 13);
#      e. the service-rollback role's document gains an unconditioned kms:* on * statement; it
#         must fail on the grant assertion (wildcard action and resource);
#      f. the pipeline role's log-delivery statement (StateMachineLogDeliveryEncryption) allows
#         any SourceArn ("*"); it must fail on the logdelivery and on the grant assertion (Phase 14
#         repair 14);
#      g. the key policy's delivery.logs.amazonaws.com statement is conditioned on
#         aws:SourceAccount instead of the SourceArn encryption context; it must fail on the key
#         policy assertion and on no other.
#      EMR log, EBS and local-disk encryption (Phase 14 repair 17; p14-sample-03 failed with
#      "Missing Permission to KMS KEY" because EMR's kms:GenerateDataKey with the pipeline role's
#      credentials was denied):
#      h. the pipeline role's EmrLogEncryptionThroughEmr statement is removed (the p14-sample-03
#         defect); it must fail on the emrlogs assertion and on no other;
#      i. that statement loses its mandatory kms:ViaService condition (only the
#         StringLikeIfExists cluster-ID context is left, which passes when EMR omits the context;
#         Phase 14 repair 18); it must fail on the emrlogs and on the grant assertion, and on no
#         other (the grant assertion accepts EMR only in the exact documented shape);
#      j. the key policy's EmrPersistentAppUiLogsBySourceArn statement loses its aws:SourceArn
#         condition; it must fail on the key policy emrlogs assertion and on no other;
#      k. the EMR service role's EbsEncryptionGrants statement loses its kms:GrantIsForAWSResource
#         condition (unconditioned kms:CreateGrant); it must fail on the ebsgrants assertion and on
#         no other.
#      Phase 14 repair 18 (code review of repair 17, major finding and minor 2):
#      l. the pipeline role's EMR statement checks the cluster-ID context with plain StringLike
#         again (the repair 17 shape, which denies when EMR omits the context); it must fail on
#         the emrlogs and on the grant assertion, and on no other;
#      m. the key policy's EmrValidateLogEncryptionKeyBySourceAccount statement makes its
#         aws:SourceAccount condition StringEqualsIfExists (no mandatory source key left); it must
#         fail on the key policy emrlogs assertion and on no other;
#      n. the pipeline role's EMR statement uses StringLike for kms:ViaService (a looser shape);
#         it must fail on the emrlogs and on the grant assertion, and on no other;
#      o. the key policy's EmrPersistentAppUiLogsBySourceAccount statement allows any cluster-ID
#         context ("*"); it must fail on the key policy emrlogs assertion and on no other;
#      p. the EMR service role's EbsEncryption statement loses kms:DescribeKey (the log-encryption
#         prerequisite); it must fail on the emr prerequisites assertion and on no other.
#   K1 also checks that the pipeline has the marked emrlogs assertion over the pipeline_states
#   document and CreateCluster's LogEncryptionKmsKeyId.
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials, AWS config files /dev/null).
# Terraform runs in private copies of the allowlisted root-module paths with private TF_DATA_DIRs
# (lib/terraform-copy.sh: no state, saved plan or backend settings file is read or copied; network
# only for the pinned provider when no cache holds it). This test creates and writes no repository
# path.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
# shellcheck source=scripts/tests/lib/terraform-copy.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/terraform-copy.sh"
# shellcheck source=scripts/tests/lib/tf-mutate.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/tf-mutate.sh"
sc_tf_select_cache

TEST_FILE="tests/state_machine_kms.tftest.hcl"

# state_machines <dir>: the names of every aws_sfn_state_machine resource in <dir>/*.tf (quoted
# or unquoted labels, any encryption type), one per line, sorted.
state_machines() {
  local f
  for f in "$1"/*.tf; do
    sed -nE 's/^[[:space:]]*resource[[:space:]]+"?aws_sfn_state_machine"?[[:space:]]+"?([A-Za-z_][A-Za-z0-9_-]*)"?[[:space:]]*[{].*$/\1/p' "$f"
  done | LC_ALL=C sort -u
}

# assert_blocks <tftest>: one line per assert block of <tftest> (comment lines dropped, whitespace
# collapsed to single spaces), from "assert {" to its closing brace.
assert_blocks() {
  awk '
    /^[[:space:]]*#/ { next }
    !inb && /^[[:space:]]*assert[[:space:]]*[{][[:space:]]*$/ { inb = 1; depth = 0; buf = "" }
    inb {
      line = $0
      buf = buf " " line
      depth += gsub(/[{]/, "{", line) - gsub(/[}]/, "}", line)
      if (depth <= 0) { gsub(/[[:space:]]+/, " ", buf); sub(/^ /, "", buf); print buf; inb = 0 }
    }
  ' "$1"
}

# marked_block <blocks> <name> <kind>: the assert blocks (lines of <blocks>) whose error_message
# starts with "kms[<name>] <kind>:".
marked_block() {
  local b marker="error_message = \"kms[$2] $3:"
  while IFS= read -r b; do
    case "$b" in
    *"$marker"*) printf '%s\n' "$b" ;;
    esac
  done <<<"$1"
  return 0
}

# has_all <text> <fragment>...: 0 when one line of <text> contains every fragment.
has_all() {
  local text="$1" b f ok
  shift
  while IFS= read -r b; do
    ok=1
    for f in "$@"; do
      case "$b" in
      *"$f"*) ;;
      *)
        ok=0
        break
        ;;
      esac
    done
    ((ok)) && return 0
  done <<<"$text"
  return 1
}

# role_policy_document <dir> <role policy>: the X of the line "policy = data.aws_iam_policy_document.X.json"
# in resource "aws_iam_role_policy" "<role policy>" of <dir>/*.tf; nothing when there is none.
role_policy_document() {
  local f
  for f in "$1"/*.tf; do
    SC_RP_HEAD="resource \"aws_iam_role_policy\" \"$2\" {" awk '
      $0 == ENVIRON["SC_RP_HEAD"] { inb = 1; next }
      inb && /^}/ { inb = 0 }
      inb && /^[[:space:]]+policy[[:space:]]*=[[:space:]]*data\.aws_iam_policy_document\.[A-Za-z0-9_-]+\.json[[:space:]]*$/ {
        sub(/^[[:space:]]+policy[[:space:]]*=[[:space:]]*data\.aws_iam_policy_document\./, ""); sub(/\.json[[:space:]]*$/, ""); print
      }
    ' "$f"
  done
}

# kms_missing <dir> <blocks> <name>: the kinds of KMS assertion that do not cover state machine
# <name> of <dir>/*.tf, space-separated, in the order name binding count shape grant viaservice
# logdelivery; empty when covered. The binding assertion names role R and role policy P; P's
# document D is read from <dir>/*.tf (exactly one), and count, shape, grant, viaservice and
# logdelivery must be about D.
kms_missing() {
  local dir="$1" blocks="$2" n="$3" bind r="" p="" d="" st arn
  local -a missing=()
  has_all "$(marked_block "$blocks" "$n" name)" \
    "aws_sfn_state_machine.${n}.name == local.state_machine_names[\"${n}\"]" || missing+=(name)
  bind="$(marked_block "$blocks" "$n" binding)"
  [[ "$bind" =~ aws_sfn_state_machine\.${n}\.role_arn\ ==\ aws_iam_role\.([A-Za-z0-9_-]+)\.arn ]] && r="${BASH_REMATCH[1]}"
  [[ -n "$r" && "$bind" =~ aws_iam_role_policy\.([A-Za-z0-9_-]+)\.role\ ==\ aws_iam_role\.${r}\.id ]] && p="${BASH_REMATCH[1]}"
  [[ -n "$p" ]] && d="$(role_policy_document "$dir" "$p")"
  [[ "$d" =~ ^[A-Za-z0-9_-]+$ ]] || d=""
  if [[ -z "$d" ]] || ! has_all "$bind" \
    "one(aws_sfn_state_machine.${n}.encryption_configuration).type == \"CUSTOMER_MANAGED_KMS_KEY\"" \
    "one(aws_sfn_state_machine.${n}.encryption_configuration).kms_key_id == aws_kms_key.data.arn"; then
    missing+=(binding)
    d="__no_document__"
  fi
  st="for s in data.aws_iam_policy_document.${d}.statement :"
  arn="toset([local.state_machine_arns[\"${n}\"]])"
  has_all "$(marked_block "$blocks" "$n" count)" "$st" \
    'c.variable == "kms:EncryptionContext:aws:states:stateMachineArn"' ']) == 1' || missing+=(count)
  has_all "$(marked_block "$blocks" "$n" shape)" "$st" "$arn" \
    'toset(s.actions) == toset(["kms:Decrypt", "kms:GenerateDataKey"])' || missing+=(shape)
  has_all "$(marked_block "$blocks" "$n" grant)" "$st" "$arn" \
    '"kms:viaservice"' '"kms:decrypt", "kms:generatedatakey"' || missing+=(grant)
  has_all "$(marked_block "$blocks" "$n" viaservice)" "$st" \
    'c.variable == "kms:ViaService"' 'startswith(v, "states.")' || missing+=(viaservice)
  has_all "$(marked_block "$blocks" "$n" logdelivery)" "$st" \
    'lower(c.variable) == "kms:encryptioncontext:sourcearn"' ']) == 1' \
    'toset([local.state_machine_log_source_arn_pattern])' || missing+=(logdelivery)
  local IFS=' '
  printf '%s' "${missing[*]}"
}

# kms_coverage_violations <dir>: one line per state machine of <dir>/*.tf that the marked
# assertions of <dir>/tests/state_machine_kms.tftest.hcl do not fully cover; nothing when all are.
kms_coverage_violations() {
  local dir="$1" t="$1/${TEST_FILE}" n m blocks
  [[ -f "$t" ]] || { echo "MISSING ${TEST_FILE}"; return 0; }
  blocks="$(assert_blocks "$t")"
  while IFS= read -r n; do
    [[ -n "$n" ]] || continue
    m="$(kms_missing "$dir" "$blocks" "$n")"
    [[ -z "$m" ]] || echo "UNCOVERED aws_sfn_state_machine.${n}: missing ${m}"
  done < <(state_machines "$dir")
}

# coverage_copy <name>: a private copy of infra/terraform/*.tf and the test file for the K1 scan;
# prints its path.
coverage_copy() {
  local mut="${SC_T_TMP}/coverage-$1"
  mkdir -p "${mut}/tests"
  cp -- "$SC_TF_ROOT"/*.tf "$mut/"
  cp -- "${SC_TF_ROOT}/${TEST_FILE}" "${mut}/tests/"
  printf '%s' "$mut"
}

echo "K1 coverage of the state machine KMS guard"
sms="$(state_machines "$SC_TF_ROOT")"
sc_t_eq "the scan finds the two state machines" $'pipeline\nservice_rollback' "$sms"
sc_t_eq "the scan finds every resource line of type aws_sfn_state_machine" \
  "$(cat -- "$SC_TF_ROOT"/*.tf | grep -cE '^[[:space:]]*resource[[:space:]]+"?aws_sfn_state_machine"?[[:space:]]')" \
  "$(printf '%s\n' "$sms" | grep -c .)"
v="$(kms_coverage_violations "$SC_TF_ROOT")"
sc_t_eq "every state machine has the seven marked KMS assertions in ${TEST_FILE}" "" "$v"
[[ -z "$v" ]] || printf '%s\n' "$v"
emr_ok=no
if has_all "$(marked_block "$(assert_blocks "${SC_TF_ROOT}/${TEST_FILE}")" pipeline emrlogs)" \
  'for s in data.aws_iam_policy_document.pipeline_states.statement :' \
  'local.emr_states["CreateCluster"].Parameters.LogEncryptionKmsKeyId == aws_kms_key.data.arn' \
  '"kms:EncryptionContext:aws:elasticmapreduce:clusterId"' '"elasticmapreduce.us-east-1.amazonaws.com"'; then
  emr_ok=yes
fi
sc_t_eq "the pipeline has the marked emrlogs assertion over pipeline_states and CreateCluster's LogEncryptionKmsKeyId (Phase 14 repair 17)" yes "$emr_ok"

all_kinds="name binding count shape grant viaservice logdelivery"
mut="$(coverage_copy literal)"
printf '\nresource "aws_sfn_state_machine" "uncovered_probe" {\n  name = "probe"\n  encryption_configuration {\n    type = "CUSTOMER_MANAGED_KMS_KEY"\n  }\n}\n' >>"${mut}/workflow.tf"
sc_t_eq "mutation: an uncovered state machine with a literal encryption type is reported" \
  "UNCOVERED aws_sfn_state_machine.uncovered_probe: missing ${all_kinds}" "$(kms_coverage_violations "$mut")"

mut="$(coverage_copy nonliteral)"
printf '\nresource aws_sfn_state_machine "nonliteral_probe" {\n  name = "probe"\n  encryption_configuration {\n    type = var.probe_encryption_type\n  }\n}\n' >>"${mut}/workflow.tf"
sc_t_eq "mutation: a state machine with a non-literal encryption type (unquoted type label) is reported" \
  "UNCOVERED aws_sfn_state_machine.nonliteral_probe: missing ${all_kinds}" "$(kms_coverage_violations "$mut")"

mut="$(coverage_copy nameonly)"
printf '\nresource "aws_sfn_state_machine" "name_only_probe" {\n  name = "probe"\n}\n' >>"${mut}/workflow.tf"
# A marked name assertion, inserted before the run block's closing brace (the file's last line).
sed -i '$d' "${mut}/${TEST_FILE}"
printf '  assert {\n    condition     = aws_sfn_state_machine.name_only_probe.name == local.state_machine_names["name_only_probe"]\n    error_message = "kms[name_only_probe] name: probe"\n  }\n}\n' >>"${mut}/${TEST_FILE}"
sc_t_eq "mutation: a state machine named only in a name assertion is reported" \
  "UNCOVERED aws_sfn_state_machine.name_only_probe: missing binding count shape grant viaservice logdelivery" \
  "$(kms_coverage_violations "$mut")"

mut="$(coverage_copy nogrant)"
awk '
  !inb && /^[[:space:]]*assert[[:space:]]*[{][[:space:]]*$/ { inb = 1; buf = ""; depth = 0 }
  inb {
    buf = buf $0 "\n"
    line = $0
    depth += gsub(/[{]/, "{", line) - gsub(/[}]/, "}", line)
    if (depth <= 0) { if (index(buf, "\"kms[pipeline] grant:") == 0) printf "%s", buf; inb = 0 }
    next
  }
  { print }
' "${SC_TF_ROOT}/${TEST_FILE}" >"${mut}/${TEST_FILE}"
sc_t_eq "mutation: removing the pipeline grant assertion is reported" \
  "UNCOVERED aws_sfn_state_machine.pipeline: missing grant" "$(kms_coverage_violations "$mut")"

mut="$(coverage_copy otherdoc)"
sed -i 's|^  policy = data\.aws_iam_policy_document\.pipeline_states\.json$|  policy = data.aws_iam_policy_document.pipeline_operator.json|' "${mut}/iam.tf"
if grep -Fxq '  policy = data.aws_iam_policy_document.pipeline_operator.json' "${mut}/iam.tf"; then
  sc_t_eq "mutation: a role policy that takes another document than the asserted one is reported" \
    "UNCOVERED aws_sfn_state_machine.pipeline: missing count shape grant viaservice logdelivery" "$(kms_coverage_violations "$mut")"
else
  sc_t_fail "mutation otherdoc not applied (the pipeline_states role policy line in iam.tf changed; update this test)"
fi

echo "K2 state machine KMS rules (terraform test, mocked AWS provider)"
copy="$(infra_copy good)"
sc_t_eq "the private copy holds no state, plan or backend file" "" \
  "$(cd "${copy}/.." && find . -mindepth 1 | forbidden_paths)"
sc_t_grep "the allowlist includes the state machine KMS test" '^infra/terraform/tests/state_machine_kms\.tftest\.hcl$' <(infra_files)
for vars in "course.tfvars" "course.tfvars course-all-toggles.tfvars"; do
  log="${SC_T_TMP}/test-${vars// /+}.log"
  IFS=' ' read -r -a vfiles <<<"$vars"
  rc=0
  tf_test "$copy" "$log" "$TEST_FILE" "${vfiles[@]}" || rc=$?
  if [[ "$rc" -eq 0 ]] && grep -Eq '^Success! [0-9]+ passed, 0 failed\.$' "$log"; then
    sc_t_pass "state_machine_kms.tftest.hcl passes with ${vars}: $(grep -E '^Success!' "$log")"
  else
    sc_t_fail "state_machine_kms.tftest.hcl with ${vars} (exit ${rc})"
    cat "$log"
  fi
done

# expect_kms_failure <label> <copy> <message fragment> [<failure count>]: the test must fail (not
# an init error) on an assertion of state_machine_kms.tftest.hcl whose message holds <message
# fragment>; with <failure count>, exactly that many assertions must fail.
expect_kms_failure() {
  local label="$1" copy="$2" frag="$3" want="${4:-}" log rc=0 got
  log="${SC_T_TMP}/test-mutated-${label}.log"
  tf_test "$copy" "$log" "$TEST_FILE" course.tfvars || rc=$?
  got="$(grep -cF 'Test assertion failed' "$log" || true)"
  if [[ "$rc" -ne 0 && "$rc" -ne 99 ]] && ((got > 0)) && [[ -z "$want" || "$got" == "$want" ]] &&
    grep -Eq 'on tests/state_machine_kms\.tftest\.hcl line [0-9]+, in run "state_machine_kms_statements"' "$log" &&
    tr '\n' ' ' <"$log" | tr -s ' ' | grep -Fq -- "$frag"; then
    sc_t_pass "mutation ${label}: the test fails on \"${frag}\" (${got} failed assertion(s), exit ${rc})"
  else
    sc_t_fail "mutation ${label}: the test did not fail on \"${frag}\"${want:+ alone} as expected (${got} failed assertion(s), exit ${rc})"
    cat "$log"
  fi
}

echo "K3 mutations of the KMS statements and the state machine name"
copy="$(infra_copy mutated)"
iam="${copy}/terraform/iam.tf"
wf="${copy}/terraform/workflow.tf"
cp -- "$iam" "${iam}.orig"
cp -- "$wf" "${wf}.orig"

n="$(mutate_statement "$iam" pipeline_states 'variable[[:space:]]*=[[:space:]]*"kms:EncryptionContext:aws:states:stateMachineArn"' \
  '      variable = "kms:ViaService"')"
n2="$(mutate_statement "$iam" pipeline_states 'values[[:space:]]*=[[:space:]]*\[local\.state_machine_arns\["pipeline"\]\]' \
  '      values   = ["states.us-east-1.amazonaws.com"]')"
if [[ "$n" == 1 && "$n2" == 1 ]] && grep -Fq 'values   = ["states.us-east-1.amazonaws.com"]' "$iam"; then
  sc_t_pass "mutation a applied: pipeline_states StateMachineEncryption uses kms:ViaService again"
  expect_kms_failure a "$copy" "kms[pipeline] viaservice: pipeline_states has a kms:ViaService condition naming Step Functions"
else
  sc_t_fail "mutation a not applied (${n}/${n2} replacements; the statement in iam.tf changed; update this test)"
fi

cp -- "${iam}.orig" "$iam"
n="$(mutate_statement "$iam" service_rollback_states 'values[[:space:]]*=[[:space:]]*\[local\.state_machine_arns\["service_rollback"\]\]' \
  '      values   = [local.state_machine_arns["pipeline"]]')"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation b applied: service_rollback_states StateMachineEncryption names the pipeline ARN"
  expect_kms_failure b "$copy" "kms[service_rollback] shape: the service_rollback_states encryption-context statement must be exactly"
else
  sc_t_fail "mutation b not applied (${n} replacements; the statement in iam.tf changed; update this test)"
fi

cp -- "${iam}.orig" "$iam"
sed -i 's|^  name       = local\.state_machine_names\["pipeline"\]$|  name       = "renamed-pipeline"|' "$wf"
if grep -Fxq '  name       = "renamed-pipeline"' "$wf"; then
  sc_t_pass "mutation c applied: the pipeline state machine is renamed"
  expect_kms_failure c "$copy" "kms[pipeline] name: aws_sfn_state_machine.pipeline is not named"
else
  sc_t_fail "mutation c not applied (the pipeline state machine name line in workflow.tf changed; update this test)"
fi

cp -- "${wf}.orig" "$wf"
n="$(add_statement "$iam" pipeline_states '' '  statement {' '    sid       = "MutationUnconditionedDataKey"' \
  '    actions   = ["kms:Decrypt", "kms:GenerateDataKey"]' '    resources = [aws_kms_key.data.arn]' '  }')"
if [[ "$n" == 1 ]] && grep -Fq 'MutationUnconditionedDataKey' "$iam"; then
  sc_t_pass "mutation d applied: pipeline_states gains an unconditioned data-key statement"
  expect_kms_failure d "$copy" "kms[pipeline] grant: pipeline_states grants kms:Decrypt or kms:GenerateDataKey on the data key in a statement scoped neither" 1
else
  sc_t_fail "mutation d not applied (${n} insertions; the policy document in iam.tf changed; update this test)"
fi

cp -- "${iam}.orig" "$iam"
n="$(add_statement "$iam" service_rollback_states '' '  statement {' '    sid       = "MutationKmsWildcard"' \
  '    actions   = ["kms:*"]' '    resources = ["*"]' '  }')"
if [[ "$n" == 1 ]] && grep -Fq 'MutationKmsWildcard' "$iam"; then
  sc_t_pass "mutation e applied: service_rollback_states gains an unconditioned kms:* on * statement"
  expect_kms_failure e "$copy" "kms[service_rollback] grant: service_rollback_states grants kms:Decrypt or kms:GenerateDataKey on the data key in a statement scoped neither"
else
  sc_t_fail "mutation e not applied (${n} insertions; the policy document in iam.tf changed; update this test)"
fi

cp -- "${iam}.orig" "$iam"
n="$(SC_MUT_SID=StateMachineLogDeliveryEncryption mutate_statement "$iam" pipeline_states \
  'values[[:space:]]*=[[:space:]]*\[local\.state_machine_log_source_arn_pattern\]' \
  '      values   = ["*"]')"
if [[ "$n" == 1 ]] && grep -Fq 'values   = ["*"]' "$iam"; then
  sc_t_pass "mutation f applied: the pipeline_states log-delivery statement allows any SourceArn"
  expect_kms_failure f "$copy" "kms[pipeline] logdelivery: pipeline_states must have exactly one log-delivery statement"
  if tr '\n' ' ' <"${SC_T_TMP}/test-mutated-f.log" | tr -s ' ' |
    grep -Fq -- "kms[pipeline] grant: pipeline_states grants kms:Decrypt or kms:GenerateDataKey on the data key in a statement scoped neither"; then
    sc_t_pass "mutation f: the same run also fails on the pipeline grant assertion"
  else
    sc_t_fail "mutation f: the run did not also fail on the pipeline grant assertion"
  fi
else
  sc_t_fail "mutation f not applied (${n} replacements; the StateMachineLogDeliveryEncryption statement in iam.tf changed; update this test)"
fi

cp -- "${iam}.orig" "$iam"
fnd="${copy}/terraform/foundation.tf"
cp -- "$fnd" "${fnd}.orig"
sed -i 's|^      variable = "kms:EncryptionContext:SourceArn"$|      variable = "aws:SourceAccount"|' "$fnd"
if [[ "$(grep -cFx '      variable = "aws:SourceAccount"' "$fnd")" -gt "$(grep -cFx '      variable = "aws:SourceAccount"' "${fnd}.orig")" ]]; then
  sc_t_pass "mutation g applied: the key policy's delivery.logs statement is no longer scoped by the SourceArn encryption context"
  expect_kms_failure g "$copy" "kms key policy logdelivery: the data key policy must have exactly one delivery.logs.amazonaws.com statement" 1
else
  sc_t_fail "mutation g not applied (the StepFunctionsLogDelivery statement in foundation.tf changed; update this test)"
fi
cp -- "${fnd}.orig" "$fnd"

n="$(delete_statement "$iam" pipeline_states EmrLogEncryptionThroughEmr)"
if [[ "$n" == 1 ]] && ! grep -Fq 'EmrLogEncryptionThroughEmr' "$iam"; then
  sc_t_pass "mutation h applied: the pipeline_states EMR log-encryption statement is removed (the p14-sample-03 defect)"
  expect_kms_failure h "$copy" "kms[pipeline] emrlogs: CreateCluster sets LogEncryptionKmsKeyId = the data key" 1
else
  sc_t_fail "mutation h not applied (${n} removals; the EmrLogEncryptionThroughEmr statement in iam.tf changed; update this test)"
fi

# also_fails_on_grant <label>: the mutated run <label> also failed on the pipeline grant assertion.
also_fails_on_grant() {
  if tr '\n' ' ' <"${SC_T_TMP}/test-mutated-${1}.log" | tr -s ' ' |
    grep -Fq -- "kms[pipeline] grant: pipeline_states grants kms:Decrypt or kms:GenerateDataKey on the data key in a statement scoped neither"; then
    sc_t_pass "mutation ${1}: the same run also fails on the pipeline grant assertion"
  else
    sc_t_fail "mutation ${1}: the run did not also fail on the pipeline grant assertion"
  fi
}

emr_role_msg="kms[pipeline] emrlogs: CreateCluster sets LogEncryptionKmsKeyId = the data key"
emr_kp_msg="kms key policy emrlogs: the data key policy must have exactly four EMR log-encryption statements"

cp -- "${iam}.orig" "$iam"
n="$(delete_condition "$iam" pipeline_states EmrLogEncryptionThroughEmr "kms:ViaService")"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation i applied: the pipeline_states EMR statement has no kms:ViaService condition"
  expect_kms_failure i "$copy" "$emr_role_msg" 2
  also_fails_on_grant i
else
  sc_t_fail "mutation i not applied (${n} removals; the EmrLogEncryptionThroughEmr statement in iam.tf changed; update this test)"
fi

cp -- "${iam}.orig" "$iam"
n="$(delete_condition "$fnd" kms_data EmrPersistentAppUiLogsBySourceArn "aws:SourceArn")"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation j applied: the key policy's EmrPersistentAppUiLogsBySourceArn statement has no aws:SourceArn condition"
  expect_kms_failure j "$copy" "$emr_kp_msg" 1
else
  sc_t_fail "mutation j not applied (${n} removals; the EmrPersistentAppUiLogsBySourceArn statement in foundation.tf changed; update this test)"
fi
cp -- "${fnd}.orig" "$fnd"

n="$(delete_condition "$iam" emr_service_inline EbsEncryptionGrants "kms:GrantIsForAWSResource")"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation k applied: the EMR service role's kms:CreateGrant is unconditioned"
  expect_kms_failure k "$copy" "kms emr_service ebsgrants: the EMR service role must allow kms:CreateGrant on the data key in exactly one statement" 1
else
  sc_t_fail "mutation k not applied (${n} removals; the EbsEncryptionGrants statement in iam.tf changed; update this test)"
fi
cp -- "${iam}.orig" "$iam"

n="$(SC_MUT_SID=EmrLogEncryptionThroughEmr mutate_statement "$iam" pipeline_states \
  'test[[:space:]]*=[[:space:]]*"StringLikeIfExists"$' '      test     = "StringLike"')"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation l applied: the pipeline_states EMR statement requires the cluster-ID context (plain StringLike, the repair 17 shape)"
  expect_kms_failure l "$copy" "$emr_role_msg" 2
  also_fails_on_grant l
else
  sc_t_fail "mutation l not applied (${n} replacements; the EmrLogEncryptionThroughEmr statement in iam.tf changed; update this test)"
fi
cp -- "${iam}.orig" "$iam"

n="$(SC_MUT_SID=EmrValidateLogEncryptionKeyBySourceAccount mutate_statement "$fnd" kms_data \
  'test[[:space:]]*=[[:space:]]*"StringEquals"$' '      test     = "StringEqualsIfExists"')"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation m applied: the key policy's EmrValidateLogEncryptionKeyBySourceAccount statement has no mandatory source key"
  expect_kms_failure m "$copy" "$emr_kp_msg" 1
else
  sc_t_fail "mutation m not applied (${n} replacements; the EmrValidateLogEncryptionKeyBySourceAccount statement in foundation.tf changed; update this test)"
fi
cp -- "${fnd}.orig" "$fnd"

n="$(SC_MUT_SID=EmrLogEncryptionThroughEmr mutate_statement "$iam" pipeline_states \
  'test[[:space:]]*=[[:space:]]*"StringEquals"$' '      test     = "StringLike"')"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation n applied: the pipeline_states EMR statement matches kms:ViaService with StringLike"
  expect_kms_failure n "$copy" "$emr_role_msg" 2
  also_fails_on_grant n
else
  sc_t_fail "mutation n not applied (${n} replacements; the EmrLogEncryptionThroughEmr statement in iam.tf changed; update this test)"
fi
cp -- "${iam}.orig" "$iam"

n="$(SC_MUT_SID=EmrPersistentAppUiLogsBySourceAccount mutate_statement "$fnd" kms_data \
  'values[[:space:]]*=[[:space:]]*\["j-\*"\]' '      values   = ["*"]')"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation o applied: the key policy's EmrPersistentAppUiLogsBySourceAccount statement allows any cluster-ID context"
  expect_kms_failure o "$copy" "$emr_kp_msg" 1
else
  sc_t_fail "mutation o not applied (${n} replacements; the EmrPersistentAppUiLogsBySourceAccount statement in foundation.tf changed; update this test)"
fi
cp -- "${fnd}.orig" "$fnd"

n="$(SC_MUT_SID=EbsEncryption mutate_statement "$iam" emr_service_inline \
  'actions[[:space:]]*=.*"kms:DescribeKey"' \
  '    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKeyWithoutPlaintext", "kms:ReEncrypt*"]')"
if [[ "$n" == 1 ]]; then
  sc_t_pass "mutation p applied: the EMR service role's EbsEncryption statement has no kms:DescribeKey"
  expect_kms_failure p "$copy" "kms emr prerequisites: the EMR service role needs an unconditioned kms:DescribeKey" 1
else
  sc_t_fail "mutation p not applied (${n} replacements; the EbsEncryption statement in iam.tf changed; update this test)"
fi
cp -- "${iam}.orig" "$iam"

sc_t_done "test-terraform-state-machine-kms"

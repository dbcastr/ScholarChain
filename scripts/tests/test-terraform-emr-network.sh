#!/usr/bin/env bash
# Checks of the EMR network guard (Phase 14 repairs 19 and 20; infra/terraform/network.tf
# aws_vpc_security_group_egress_rule.emr and local.emr_egress_required, the preconditions on
# aws_sfn_state_machine.pipeline and aws_emr_cluster.standing, tests/emr_network.tftest.hcl).
# Owner: infra-engineer. Bounded pipeline run p14-sample-04: EMR terminated cluster
# j-06593701VZKBQVVVFXB5 after 31 min in bootstrap with VALIDATION_ERROR "The security group ...
# for the master instance ... does not have any egress rule"; validate, the review plans and
# checkov had passed. This test makes that class of error fail scripts/check.sh (gate G9) as well
# as `terraform plan`:
#
#   N1 static (text scans of infra/terraform/*.tf, so best-effort; code review remains the
#      control): the three EMR-managed security groups keep lifecycle ignore_changes = [ingress,
#      egress] (Terraform never reconciles the inline rule sets, so EMR's inbound rules survive
#      every apply); no aws_security_group or aws_default_security_group block declares an inline
#      ingress or egress block, attribute or dynamic block, and no aws_security_group_rule
#      resource exists; every aws_vpc_security_group_ingress_rule and
#      aws_vpc_security_group_egress_rule resource (any name Terraform accepts) is listed between
#      the "rule-coverage" markers of tests/emr_network.tftest.hcl, so the plan-time "exact"
#      assertion reads every rule (repair 20); the one EMR egress resource takes its rules from
#      local.emr_egress_rules; the pipeline state machine and the standing cluster carry the "EMR
#      network guard" precondition. Repair 21 (review 25) fails closed on what the scans do not
#      parse: a *.tf.json file, a module block, a resource or data header not in the terraform fmt
#      form `resource|data "TYPE" "NAME" {`; and refuses a literal sg- ID in a .tf or environment
#      file and any aws_security_group(s) data source or reference.
#   N2 rules: tests/emr_network.tftest.hcl passes with environments/course.tfvars, with
#      course.tfvars plus course-all-toggles.tfvars (interface endpoints, standing cluster), and
#      with both plus a private file that sets enable_nat = false (interface endpoints only: every
#      assertion of the main run, including nat and exact, with enable_nat = false). With a
#      private file that sets enable_nat = false and enable_interface_endpoints = false (the
#      variables.tf defaults) it must fail on the guard key aws_api_path of both groups (repair 20).
#   N3 mutations, each in a private copy, each must fail:
#      a. the EMR egress resource gets for_each = {} (the p14-sample-04 state: no egress at all):
#         the plan fails on the "EMR network guard" precondition;
#      b. the core group's S3 prefix-list rule is removed from local.emr_egress_rules: the
#         precondition names core:s3_prefix_list;
#      c. the service-access rules are narrowed to 9443 (the 7.x rule, not the emr-spark-8.x one):
#         the precondition names primary:service_access_443;
#      d. an inline egress block (all traffic to 0.0.0.0/0) is added to the primary group with
#         ignore_changes removed, and an inline ingress block to the Neptune group: the N1 static
#         check reports all three;
#      e. (broadening) local.emr_egress_rules gains all TCP to the DynamoDB prefix list for both
#         groups: the guard still passes, the "exact" assertion fails;
#      f. (broadening, static) a new resource aws_vpc_security_group_egress_rule.emr_to_neptune
#         (TCP 0-65535 from the primary group to the Neptune group) not listed in the coverage
#         block: the N1 static check reports it as UNCOVERED;
#      g. (broadening, plan) the same resource, listed in the coverage block: N1 is clean and the
#         "exact" assertion fails;
#      h. (repair 20, finding 3) the EMR core group is put back into local.neptune_clients (8182
#         ingress on Neptune from EMR, which no EMR stage uses): the "exact" assertion fails.
#      Repair 21 (review 25, finding 1), each must be reported or fail:
#      i. (static) rule resources named emr-to-neptune and EmrFromNeptune, not in the coverage
#         block: both UNCOVERED, nothing else;
#      j. (static) a rule resource header with bare labels: NONCANONICAL;
#      k. (static) a bare-label dynamic ingress block on the core group and a quoted dynamic egress
#         block on the Neptune group: INLINE for both;
#      l. (static) a rules.tf.json file: TFJSON, nothing else;
#      m. (static) a module block: MODULE, nothing else;
#      n. a rule on the literal group ID sg-0bc31bc2d137b5071: LITERAL (static); listed in the
#         coverage block, the "exact" assertion fails (plan);
#      o. a rule to a group read by data "aws_security_group": DATASOURCE (static); listed in the
#         coverage block, the "exact" assertion fails (plan).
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
sc_tf_select_cache

RULES="tests/emr_network.tftest.hcl"
EMR_SGS=(emr_primary emr_core emr_service_access)

# resource_block <file> <type> <name>: the lines of one top-level resource block.
resource_block() {
  awk -v hdr="resource \"$2\" \"$3\" {" '
    $0 == hdr { inb = 1 }
    inb { print }
    inb && /^}$/ { exit }
  ' "$1"
}

# Terraform resource and data-source names: a letter or underscore, then letters, digits,
# underscores and hyphens (repair 21: the earlier [a-z0-9_] missed "emr-to-neptune" and "EmrRule").
NAME_RE='[A-Za-z_][A-Za-z0-9_-]*'

# noncanonical_headers <dir>: each line of <dir>/*.tf that opens a resource or data block (any
# indentation, quoted or bare labels) but not in the one form the scans below parse,
# `resource|data "TYPE" "NAME" {` (or `{}`) at column 0, as terraform fmt writes it. Fails closed
# on bare labels, odd spacing and one-line blocks with a body.
noncanonical_headers() {
  grep -HnE '^[[:space:]]*(resource|data)([[:space:]]|"|$)' "$1"/*.tf |
    grep -vE "^[^:]+:[0-9]+:(resource|data) \"[A-Za-z0-9_]+\" \"${NAME_RE}\" \\{\\}?\$" || true
}

# inline_rule_groups <dir>: one "TYPE.NAME" line per security group block in <dir>/*.tf that
# declares an inline ingress or egress rule: a block, an attribute, or a dynamic block with a
# quoted or bare label (repair 21).
inline_rule_groups() {
  awk '
    /^resource "aws_(default_)?security_group" "[^"]+" \{$/ { split($0, a, "\""); cur = a[2] "." a[4]; next }
    cur != "" && /^}$/ { cur = ""; next }
    cur != "" && /^[[:space:]]+(ingress|egress)[[:space:]]*(\{|=)/ { print cur }
    cur != "" && /^[[:space:]]+dynamic[[:space:]]+"?(ingress|egress)"?[[:space:]]*\{/ { print cur }
  ' "$1"/*.tf | sort -u
}

# declared_rules <dir>: every aws_vpc_security_group_{ingress,egress}_rule resource address.
declared_rules() {
  grep -hE "^resource \"aws_vpc_security_group_(ingress|egress)_rule\" \"${NAME_RE}\" \\{\$" "$1"/*.tf |
    awk -F'"' '{ print $2 "." $4 }' | sort -u || true
}

# covered_rules <tftest file>: the rule resource addresses between the rule-coverage markers.
covered_rules() {
  awk '/# rule-coverage: begin$/ { on = 1; next } /# rule-coverage: end$/ { on = 0 } on' "$1" |
    grep -oE "aws_vpc_security_group_(ingress|egress)_rule\\.${NAME_RE}" | sort -u || true
}

# value_files <dir>: <dir>/*.tf and, when present, <dir>/environments/*.tfvars.
value_files() {
  local f
  for f in "$1"/*.tf "$1"/environments/*.tfvars; do
    [[ -f "$f" ]] && printf '%s\n' "$f"
  done
  return 0
}

# static_violations <terraform dir> <tftest file>: one line per N1 violation; empty when intact.
static_violations() {
  local dir="$1" tftest="$2" sg block r f
  local -a vfiles=()
  mapfile -t vfiles < <(value_files "$dir")
  # Files and blocks the scans below do not read (repair 21, finding 1 iii): Terraform also loads
  # *.tf.json in the root module, and a module block brings in rule resources of another directory.
  for f in "$dir"/*.tf.json; do
    if [[ -e "$f" ]]; then echo "TFJSON ${f##*/}: *.tf.json files are not scanned; write HCL (.tf)"; fi
  done
  while IFS= read -r r; do
    if [[ -n "$r" ]]; then echo "MODULE ${r#"${dir}/"}: module blocks are not scanned; declare security-group rules in the root module"; fi
  done < <(grep -HnE '^[[:space:]]*module([[:space:]]|"|\{|$)' "$dir"/*.tf || true)
  while IFS= read -r r; do
    if [[ -n "$r" ]]; then echo "NONCANONICAL ${r#"${dir}/"}: write resource|data \"TYPE\" \"NAME\" { (terraform fmt)"; fi
  done < <(noncanonical_headers "$dir")
  # Group IDs that do not come from a resource of this module (finding 1 iv): a literal sg- ID in
  # a .tf or environment file, or a security-group data source. The plan-time "exact" assertion
  # keeps every rule whose group IDs are not known mock IDs as well.
  while IFS= read -r r; do
    if [[ -n "$r" ]]; then echo "LITERAL ${r#"${dir}/"}: a literal security group ID; reference the aws_security_group resource"; fi
  done < <(grep -HnE '(^|[^A-Za-z0-9_-])sg-[0-9a-f]{8,17}([^0-9A-Za-z_-]|$)' "${vfiles[@]}" || true)
  while IFS= read -r r; do
    if [[ -n "$r" ]]; then echo "DATASOURCE ${r#"${dir}/"}: a security-group data source; reference the aws_security_group resource"; fi
  done < <(grep -HnE '(^[[:space:]]*data[[:space:]]+"?aws_security_groups?"?([[:space:]]|\{|$)|data\.aws_security_groups?\.)' "$dir"/*.tf || true)
  for sg in "${EMR_SGS[@]}"; do
    block="$(resource_block "${dir}/network.tf" aws_security_group "$sg")"
    if [[ -z "$block" ]]; then
      echo "MISSING aws_security_group.${sg}"
      continue
    fi
    if ! grep -Eq '^[[:space:]]+ignore_changes[[:space:]]*=[[:space:]]*\[ingress, egress\]$' <<<"$block"; then
      echo "LIFECYCLE aws_security_group.${sg} lacks ignore_changes = [ingress, egress]"
    fi
  done
  while IFS= read -r r; do
    if [[ -n "$r" ]]; then echo "INLINE ${r} declares an inline ingress or egress rule"; fi
  done < <(inline_rule_groups "$dir")
  if grep -Eq '^resource "aws_security_group_rule" ' "$dir"/*.tf; then
    echo "LEGACY an aws_security_group_rule resource exists (use the aws_vpc_security_group_*_rule resources listed in ${RULES})"
  fi
  if [[ -z "$(covered_rules "$tftest")" ]]; then
    echo "COVERAGE ${RULES} has no rule-coverage block"
  fi
  while IFS= read -r r; do
    if [[ -n "$r" ]]; then echo "UNCOVERED ${r} is not listed in the rule-coverage block of ${RULES}"; fi
  done < <(comm -23 <(declared_rules "$dir") <(covered_rules "$tftest"))
  block="$(resource_block "${dir}/network.tf" aws_vpc_security_group_egress_rule emr)"
  if ! grep -Eq '^  for_each = local\.emr_egress_rules$' <<<"$block"; then
    echo "FOREACH aws_vpc_security_group_egress_rule.emr does not take its rules from local.emr_egress_rules"
  fi
  if [[ "$(resource_block "${dir}/workflow.tf" aws_sfn_state_machine pipeline | grep -c 'EMR network guard' || true)" != 1 ]]; then
    echo "GUARD aws_sfn_state_machine.pipeline lacks the EMR network guard precondition"
  fi
  if [[ "$(resource_block "${dir}/emr.tf" aws_emr_cluster standing | grep -c 'EMR network guard' || true)" != 1 ]]; then
    echo "GUARD aws_emr_cluster.standing lacks the EMR network guard precondition"
  fi
}

echo "N1 static: EMR groups, no inline or legacy rules, every rule resource covered, no unscanned form, no foreign group ID, plan-time guard"
v="$(static_violations "$SC_TF_ROOT" "${SC_TF_ROOT}/${RULES}")"
sc_t_eq "the EMR groups, the rule coverage, the egress resource and the preconditions are intact" "" "$v"
[[ -z "$v" ]] || printf '%s\n' "$v"
n_declared="$(declared_rules "$SC_TF_ROOT" | wc -l)"
n_covered="$(covered_rules "${SC_TF_ROOT}/${RULES}" | wc -l)"
sc_t_eq "the coverage block lists exactly the ${n_declared} declared rule resources" "$n_declared" "$n_covered"

# run_rules <label> <copy> <var files...>: the test file must pass.
run_rules() {
  local label="$1" copy="$2" log rc=0
  shift 2
  local IFS=' '
  log="${SC_T_TMP}/test-${label}.log"
  tf_test "$copy" "$log" "$RULES" "$@" || rc=$?
  if [[ "$rc" -eq 0 ]] && grep -Eq '^Success! [0-9]+ passed, 0 failed\.$' "$log"; then
    sc_t_pass "${RULES} passes with $*: $(grep -E '^Success!' "$log")"
  else
    sc_t_fail "${RULES} with $* (exit ${rc})"
    cat "$log"
  fi
}

# expect_failure <label> <copy> <message fragment> [var files...]: the test file must fail (not an
# init error) with <message fragment> in its output; var files default to course.tfvars.
expect_failure() {
  local label="$1" copy="$2" frag="$3" log rc=0
  shift 3
  [[ $# -gt 0 ]] || set -- course.tfvars
  log="${SC_T_TMP}/test-mutated-${label}.log"
  tf_test "$copy" "$log" "$RULES" "$@" || rc=$?
  if [[ "$rc" -ne 0 && "$rc" -ne 99 ]] && tr '\n' ' ' <"$log" | tr -s ' ' | grep -Fq -- "$frag"; then
    sc_t_pass "${label}: the test fails on \"${frag}\" (exit ${rc})"
  else
    sc_t_fail "${label}: the test did not fail on \"${frag}\" as expected (exit ${rc})"
    cat "$log"
  fi
}

echo "N2 EMR network rules (terraform test, mocked AWS provider)"
copy="$(infra_copy good)"
sc_t_eq "the private copy holds no state, plan or backend file" "" \
  "$(cd "${copy}/.." && find . -mindepth 1 | forbidden_paths)"
sc_t_grep "the allowlist includes the EMR network test" '^infra/terraform/tests/emr_network\.tftest\.hcl$' <(infra_files)
# Private variable files, only in this copy (environments/ of the repository is not written).
# Phase 15 work orders 43 and 45: the toggle guards refuse voyage without NAT, and EMR egress does
# not depend on the embedding provider, so the no-NAT files add the bedrock fixture of
# tests/emr_network.tftest.hcl in either provider state of course.tfvars: the Bedrock set takes
# the five s3Vectors.indexes names of the copy's deployed configuration, the Voyage set disjoint
# -v9 names, with the bedrock-sized target. A test fixture, not a deployable state.
cfg_indexes=""
while IFS= read -r entry; do
  cfg_indexes+="${cfg_indexes:+, }${entry}"
done < <(sed -n -E 's/^    (researchers|communities|abstracts|paths|topicInstitutions): ("[a-z0-9-]+")$/\1 = \2/p' \
  "${copy}/config/scholarchain-config-course.yaml")
sc_t_eq "the copy's deployed configuration names five indexes" 5 "$(grep -o ' = ' <<<"$cfg_indexes" | wc -l)"
provider_fixture=(
  'embedding_provider = "bedrock"'
  'embedding_selection_target = 9250'
  "vector_indexes = { ${cfg_indexes} }"
  'voyage_vector_indexes = { researchers = "researcher-profile-v9", communities = "collaboration-community-v9", abstracts = "paper-abstract-v9", paths = "collaboration-path-v9", topicInstitutions = "topic-institution-summary-v9" }'
)
printf '%s\n' 'enable_nat = false' "${provider_fixture[@]}" >"${copy}/terraform/environments/selftest-no-nat.tfvars"
printf '%s\n' 'enable_nat = false' 'enable_interface_endpoints = false' "${provider_fixture[@]}" \
  >"${copy}/terraform/environments/selftest-no-egress-path.tfvars"
run_rules course "$copy" course.tfvars
run_rules all-toggles "$copy" course.tfvars course-all-toggles.tfvars
run_rules all-toggles-no-nat "$copy" course.tfvars course-all-toggles.tfvars selftest-no-nat.tfvars
expect_failure "refusal no-egress-path (enable_nat = false, enable_interface_endpoints = false)" "$copy" \
  'EMR network guard: the EMR instance security groups lack required egress (group:rule): ["core:aws_api_path","primary:aws_api_path"]. aws_api_path needs enable_nat, or enable_interface_endpoints with interface endpoints for ["elasticmapreduce","kms"] (missing: ["elasticmapreduce","kms"]).' \
  course.tfvars selftest-no-egress-path.tfvars

echo "N3 mutations"
copy="$(infra_copy mutated-a)"
net_tf="${copy}/terraform/network.tf"
sed -i 's|^  for_each = local\.emr_egress_rules$|  for_each = {}|' "$net_tf"
if [[ "$(resource_block "$net_tf" aws_vpc_security_group_egress_rule emr | grep -cFx '  for_each = {}' || true)" == 1 ]]; then
  sc_t_pass "mutation a applied: the EMR egress resource has no instances"
  expect_failure "mutation a" "$copy" 'EMR network guard: the EMR instance security groups lack required egress (group:rule): ["core:aws_api_path","core:https_nat","core:s3_prefix_list","core:service_access_443","core:to_core","core:to_primary","primary:aws_api_path","primary:https_nat","primary:s3_prefix_list","primary:service_access_443","primary:to_core","primary:to_primary"]'
else
  sc_t_fail "mutation a not applied (the for_each line of aws_vpc_security_group_egress_rule.emr changed; update this test)"
fi

copy="$(infra_copy mutated-b)"
net_tf="${copy}/terraform/network.tf"
# shellcheck disable=SC2016 # ${g} is Terraform interpolation text, not a shell expansion
sed -i 's|^      for g in keys(local\.emr_instance_sgs) : "\${g}-s3" => {$|      for g in ["primary"] : "${g}-s3" => {|' "$net_tf"
# shellcheck disable=SC2016 # Terraform interpolation text, as above
if grep -Fxq '      for g in ["primary"] : "${g}-s3" => {' "$net_tf"; then
  sc_t_pass "mutation b applied: the core group loses its S3 prefix-list rule"
  expect_failure "mutation b" "$copy" 'EMR network guard: the EMR instance security groups lack required egress (group:rule): ["core:s3_prefix_list"]'
else
  sc_t_fail "mutation b not applied (the S3 entry of local.emr_egress_rules changed; update this test)"
fi

copy="$(infra_copy mutated-c)"
net_tf="${copy}/terraform/network.tf"
awk '
  /"\$\{g\}-service-access" => \{$/ { insvc = 1 }
  insvc && /^        from        = 443$/ { sub(/443/, "9443"); }
  insvc && /^        to          = 443$/ { sub(/443/, "9443"); insvc = 0 }
  { print }
' "$net_tf" >"${net_tf}.new"
mv -- "${net_tf}.new" "$net_tf"
# shellcheck disable=SC2016 # ${g} is Terraform interpolation text, not a shell expansion
if grep -A6 -F '"${g}-service-access" => {' "$net_tf" | grep -Fxq '        from        = 9443'; then
  sc_t_pass "mutation c applied: the service-access rules use 9443 instead of 443"
  expect_failure "mutation c" "$copy" '"primary:service_access_443"'
else
  sc_t_fail "mutation c not applied (the service-access entry of local.emr_egress_rules changed; update this test)"
fi

mut="${SC_T_TMP}/static-d"
mkdir -p "$mut"
cp -- "$SC_TF_ROOT"/*.tf "$mut/"
awk '
  $0 == "resource \"aws_security_group\" \"emr_primary\" {" { inb = 1 }
  inb && /^  lifecycle \{$/ { print "  egress {"; print "    protocol    = \"-1\""; print "    from_port   = 0"; print "    to_port     = 0"; print "    cidr_blocks = [\"0.0.0.0/0\"]"; print "  }"; skip = 1 }
  skip && /^    ignore_changes/ { next }
  inb && /^}$/ { inb = 0; skip = 0 }
  $0 == "resource \"aws_security_group\" \"neptune\" {" { innep = 1 }
  innep && /^  tags = / { print "  ingress {"; print "    protocol        = \"tcp\""; print "    from_port       = 0"; print "    to_port         = 65535"; print "    security_groups = [aws_security_group.emr_core.id]"; print "  }" ; innep = 0 }
  { print }
' "$SC_TF_ROOT/network.tf" >"${mut}/network.tf"
d="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_grep "mutation d: an inline egress block on the primary group is reported" '^INLINE aws_security_group\.emr_primary ' <(printf '%s\n' "$d")
sc_t_grep "mutation d: the missing ignore_changes on the primary group is reported" '^LIFECYCLE aws_security_group\.emr_primary ' <(printf '%s\n' "$d")
sc_t_grep "mutation d: an inline ingress block on the Neptune group is reported" '^INLINE aws_security_group\.neptune ' <(printf '%s\n' "$d")

# Broadening snippets (Terraform text, written to private files only).
snip_e="${SC_T_TMP}/snippet-e.hcl"
# shellcheck disable=SC2016 # ${g} is Terraform interpolation text, not a shell expansion
printf '%s\n' \
  '    {' \
  '      for g in keys(local.emr_instance_sgs) : "${g}-dynamodb" => {' \
  '        group       = g' \
  '        description = "All TCP to the DynamoDB gateway endpoint (self-test mutation e)"' \
  '        protocol    = "tcp"' \
  '        from        = 0' \
  '        to          = 65535' \
  '        cidr        = tostring(null)' \
  '        prefix_list = aws_vpc_endpoint.dynamodb.prefix_list_id' \
  '        ref         = tostring(null)' \
  '      }' \
  '    },' >"$snip_e"
snip_g="${SC_T_TMP}/snippet-g.hcl"
printf '%s\n' \
  '' \
  'resource "aws_vpc_security_group_egress_rule" "emr_to_neptune" {' \
  '  security_group_id            = aws_security_group.emr_primary.id' \
  '  description                  = "All TCP to Neptune (self-test mutation f and g)"' \
  '  referenced_security_group_id = aws_security_group.neptune.id' \
  '  ip_protocol                  = "tcp"' \
  '  from_port                    = 0' \
  '  to_port                      = 65535' \
  '}' >"$snip_g"

copy="$(infra_copy mutated-e)"
net_tf="${copy}/terraform/network.tf"
sed -i "/^  emr_egress_rules = merge($/r ${snip_e}" "$net_tf"
if grep -Fq 'self-test mutation e' "$net_tf"; then
  sc_t_pass "mutation e applied: local.emr_egress_rules gains all TCP to the DynamoDB prefix list"
  expect_failure "mutation e" "$copy" 'emr network[all] exact:'
else
  sc_t_fail "mutation e not applied (the merge( line of local.emr_egress_rules changed; update this test)"
fi

mut="${SC_T_TMP}/static-f"
mkdir -p "$mut"
cp -- "$SC_TF_ROOT"/*.tf "$mut/"
cat -- "$snip_g" >>"${mut}/network.tf"
f="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_eq "mutation f: the uncovered rule resource is the only N1 violation" \
  "UNCOVERED aws_vpc_security_group_egress_rule.emr_to_neptune is not listed in the rule-coverage block of ${RULES}" "$f"

copy="$(infra_copy mutated-g)"
net_tf="${copy}/terraform/network.tf"
cat -- "$snip_g" >>"$net_tf"
sed -i '/^      \[for r in \[aws_vpc_security_group_egress_rule\.neptune_s3_gateway\] : /{p;s/neptune_s3_gateway/emr_to_neptune/}' \
  "${copy}/terraform/${RULES}"
g="$(static_violations "${copy}/terraform" "${copy}/terraform/${RULES}")"
if [[ -z "$g" ]] && covered_rules "${copy}/terraform/${RULES}" | grep -Fxq 'aws_vpc_security_group_egress_rule.emr_to_neptune'; then
  sc_t_pass "mutation g applied: the new rule resource is covered, so N1 is clean"
  expect_failure "mutation g" "$copy" 'emr network[all] exact:'
else
  sc_t_fail "mutation g not applied (N1: ${g:-clean}; the coverage line of neptune_s3_gateway changed; update this test)"
fi

copy="$(infra_copy mutated-h)"
net_tf="${copy}/terraform/network.tf"
awk '
  /^  neptune_clients = \{$/ { innc = 1 }
  innc && /^    loader = aws_security_group\.loader_tasks\.id$/ { print; print "    emr_core = aws_security_group.emr_core.id"; innc = 0; next }
  { print }
' "$net_tf" >"${net_tf}.new"
mv -- "${net_tf}.new" "$net_tf"
if grep -A6 -Fx '  neptune_clients = {' "$net_tf" | grep -Fxq '    emr_core = aws_security_group.emr_core.id'; then
  sc_t_pass "mutation h applied: Neptune admits the EMR core group on 8182 again"
  expect_failure "mutation h" "$copy" 'emr network[all] exact:'
else
  sc_t_fail "mutation h not applied (local.neptune_clients changed; update this test)"
fi

# Repair 21 (review 25, finding 1): forms Terraform accepts that the earlier scan missed.
# static_mut <name>: a private directory holding a copy of infra/terraform/*.tf; prints its path.
static_mut() {
  local m="${SC_T_TMP}/static-$1"
  mkdir -p "$m"
  cp -- "$SC_TF_ROOT"/*.tf "$m/"
  printf '%s' "$m"
}

# i (finding 1 i): rule resource names with a hyphen and with uppercase letters, not listed in the
# coverage block, are both UNCOVERED and nothing else is reported.
mut="$(static_mut i)"
printf '%s\n' '' \
  'resource "aws_vpc_security_group_egress_rule" "emr-to-neptune" {' \
  '  security_group_id            = aws_security_group.emr_primary.id' \
  '  referenced_security_group_id = aws_security_group.neptune.id' \
  '  ip_protocol                  = "-1"' \
  '}' \
  '' \
  'resource "aws_vpc_security_group_ingress_rule" "EmrFromNeptune" {' \
  '  security_group_id            = aws_security_group.emr_core.id' \
  '  referenced_security_group_id = aws_security_group.neptune.id' \
  '  ip_protocol                  = "-1"' \
  '}' >>"${mut}/network.tf"
v="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_grep "mutation i: a hyphenated rule resource name is reported" '^UNCOVERED aws_vpc_security_group_egress_rule\.emr-to-neptune ' <(printf '%s\n' "$v")
sc_t_grep "mutation i: an uppercase rule resource name is reported" '^UNCOVERED aws_vpc_security_group_ingress_rule\.EmrFromNeptune ' <(printf '%s\n' "$v")
sc_t_eq "mutation i: exactly those two violations" 2 "$(grep -c . <<<"$v" || true)"

# j (finding 1 i, fail closed): bare block labels, which the name scans do not parse.
mut="$(static_mut j)"
printf '%s\n' '' \
  'resource aws_vpc_security_group_egress_rule emr_to_neptune {' \
  '  security_group_id            = aws_security_group.emr_primary.id' \
  '  referenced_security_group_id = aws_security_group.neptune.id' \
  '  ip_protocol                  = "-1"' \
  '}' >>"${mut}/network.tf"
v="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_grep "mutation j: a resource header with bare labels is reported" '^NONCANONICAL network\.tf:[0-9]+:resource aws_vpc_security_group_egress_rule emr_to_neptune \{' <(printf '%s\n' "$v")

# k (finding 1 ii): dynamic ingress and egress blocks, quoted and bare label, on a security group
# that keeps ignore_changes (core) and on one without it (Neptune).
mut="$(static_mut k)"
awk '
  $0 == "resource \"aws_security_group\" \"emr_core\" {" { incore = 1 }
  incore && /^  lifecycle \{$/ { print "  dynamic ingress {"; print "    for_each = [1]"; print "    content {"; print "      protocol    = \"-1\""; print "      from_port   = 0"; print "      to_port     = 0"; print "      cidr_blocks = [\"0.0.0.0/0\"]"; print "    }"; print "  }"; incore = 0 }
  $0 == "resource \"aws_security_group\" \"neptune\" {" { innep = 1 }
  innep && /^  tags = / { print "  dynamic \"egress\" {"; print "    for_each = [1]"; print "    content {"; print "      protocol    = \"-1\""; print "      from_port   = 0"; print "      to_port     = 0"; print "      cidr_blocks = [\"0.0.0.0/0\"]"; print "    }"; print "  }"; innep = 0 }
  { print }
' "$SC_TF_ROOT/network.tf" >"${mut}/network.tf"
v="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_grep "mutation k: a bare-label dynamic ingress block on the core group is reported" '^INLINE aws_security_group\.emr_core ' <(printf '%s\n' "$v")
sc_t_grep "mutation k: a quoted dynamic egress block on the Neptune group is reported" '^INLINE aws_security_group\.neptune ' <(printf '%s\n' "$v")

# l (finding 1 iii): a *.tf.json file in the root module.
mut="$(static_mut l)"
# shellcheck disable=SC2016 # ${aws_security_group...} is Terraform JSON interpolation text
printf '%s\n' '{"resource": {"aws_vpc_security_group_egress_rule": {"emr_json": {"security_group_id": "${aws_security_group.emr_primary.id}", "ip_protocol": "-1", "cidr_ipv4": "0.0.0.0/0"}}}}' \
  >"${mut}/rules.tf.json"
v="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_eq "mutation l: the *.tf.json file is the only violation" \
  "TFJSON rules.tf.json: *.tf.json files are not scanned; write HCL (.tf)" "$v"

# m (finding 1 iii): a module block in the root module.
mut="$(static_mut m)"
printf '%s\n' '' 'module "extra_rules" {' '  source = "./modules/extra-rules"' '}' >>"${mut}/network.tf"
v="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_grep "mutation m: a module block is reported" '^MODULE network\.tf:[0-9]+:module "extra_rules" \{' <(printf '%s\n' "$v")
sc_t_eq "mutation m: the module block is the only violation" 1 "$(grep -c . <<<"$v" || true)"

# n and o (finding 1 iv): a rule that names a group by a literal sg- ID (the p14-sample-04 primary
# group) or through a data source. Static: LITERAL and DATASOURCE. Plan: listed in the coverage
# block, the "exact" assertion fails because the rule's IDs are not known mock IDs (the filter
# before repair 21 kept only tuples containing "sg-mock-emr-", so both passed it).
snip_n="${SC_T_TMP}/snippet-n.hcl"
printf '%s\n' '' \
  'resource "aws_vpc_security_group_egress_rule" "literal_emr" {' \
  '  security_group_id = "sg-0bc31bc2d137b5071"' \
  '  description       = "All traffic from a literal group ID (self-test mutation n)"' \
  '  ip_protocol       = "-1"' \
  '  cidr_ipv4         = "0.0.0.0/0"' \
  '}' >"$snip_n"
snip_o="${SC_T_TMP}/snippet-o.hcl"
printf '%s\n' '' \
  'data "aws_security_group" "emr_lookup" {' \
  '  name = "scholarchain-course-emr-primary"' \
  '}' \
  '' \
  'resource "aws_vpc_security_group_egress_rule" "data_emr" {' \
  '  security_group_id            = aws_security_group.neptune.id' \
  '  description                  = "All TCP to a group read by a data source (self-test mutation o)"' \
  '  referenced_security_group_id = data.aws_security_group.emr_lookup.id' \
  '  ip_protocol                  = "tcp"' \
  '  from_port                    = 0' \
  '  to_port                      = 65535' \
  '}' >"$snip_o"

mut="$(static_mut n)"
cat -- "$snip_n" >>"${mut}/network.tf"
v="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_grep "mutation n (static): a literal sg- ID is reported" '^LITERAL network\.tf:[0-9]+:  security_group_id = "sg-0bc31bc2d137b5071"' <(printf '%s\n' "$v")
copy="$(infra_copy mutated-n)"
cat -- "$snip_n" >>"${copy}/terraform/network.tf"
sed -i '/^      \[for r in \[aws_vpc_security_group_egress_rule\.neptune_s3_gateway\] : /{p;s/neptune_s3_gateway/literal_emr/}' \
  "${copy}/terraform/${RULES}"
if covered_rules "${copy}/terraform/${RULES}" | grep -Fxq 'aws_vpc_security_group_egress_rule.literal_emr'; then
  sc_t_pass "mutation n (plan) applied: the literal-ID rule is listed in the coverage block"
  expect_failure "mutation n (plan)" "$copy" 'emr network[all] exact:'
else
  sc_t_fail "mutation n (plan) not applied (the coverage line of neptune_s3_gateway changed; update this test)"
fi

mut="$(static_mut o)"
cat -- "$snip_o" >>"${mut}/network.tf"
v="$(static_violations "$mut" "${SC_TF_ROOT}/${RULES}")"
sc_t_grep "mutation o (static): a security-group data source is reported" '^DATASOURCE network\.tf:[0-9]+:data "aws_security_group" "emr_lookup" \{' <(printf '%s\n' "$v")
sc_t_grep "mutation o (static): a reference to it is reported" '^DATASOURCE network\.tf:[0-9]+:  referenced_security_group_id = data\.aws_security_group\.emr_lookup\.id' <(printf '%s\n' "$v")
copy="$(infra_copy mutated-o)"
cat -- "$snip_o" >>"${copy}/terraform/network.tf"
sed -i '/^      \[for r in \[aws_vpc_security_group_egress_rule\.neptune_s3_gateway\] : /{p;s/neptune_s3_gateway/data_emr/}' \
  "${copy}/terraform/${RULES}"
if covered_rules "${copy}/terraform/${RULES}" | grep -Fxq 'aws_vpc_security_group_egress_rule.data_emr'; then
  sc_t_pass "mutation o (plan) applied: the data-source rule is listed in the coverage block"
  expect_failure "mutation o (plan)" "$copy" 'emr network[all] exact:'
else
  sc_t_fail "mutation o (plan) not applied (the coverage line of neptune_s3_gateway changed; update this test)"
fi

sc_t_done "test-terraform-emr-network"

#!/usr/bin/env bash
# Terraform checks of the course inputs (Phase 15 work order 13; decisions 07 and 08;
# infra/terraform/config.tf terraform_data.config_dates and config_input_binding, the selection,
# export-limit, heap and split variables, and the embedding rebalance). Owner: infra-engineer.
#
#   T1 rules: tests/course_inputs.tftest.hcl passes with environments/course.tfvars on the
#      repository files: the course values (10k input selected for deploy 1 with the retrieval
#      date 2026-11-23 (work order 17), embed-enqueue 1200 s and embed-work 3300 s bounds with
#      three sessions (work order 43), neptune-load wait 3600 s and bound 4500 s (work order 54),
#      739-minute worst case with Neptune within pipeline_timeout_minutes 750 (the variable's own
#      validation bound; 738 and 751 refused), 709 at the default 1800 s wait and 656 without, the
#      selection target with candidate cap 400000 and --max-units of the provider state that
#      course.tfvars selects (bedrock 9250 and 20000, voyage 10250 and 10500, decision-14; work
#      order 45: the file passes in both states, and test-terraform-embedding-provider.sh runs it
#      in the state that is not committed), --max-estimated-tokens
#      10000000, embed-work --max-duration-seconds 3300, --max-input-tokens 5000000 and
#      --max-dead-letters 0, --max-export-records 1500000 for 10k (work order 33), 8192 MiB
#      storage-loader and embed-enqueue, --split-max-bytes 33554432, --jvm-max-heap 6g, m5.xlarge
#      with its measured 10 GiB ER headroom (work order 22)), the per-input maps, a larger primary
#      node only (r5.2xlarge accepts 44 GiB and refuses 45, r5.xlarge accepts 19), and the
#      refusals: target 10501 and 0 (variable validation), 3600 s embed-work
#      sessions with the 1200 s embed-enqueue bound (724 minutes; toggle guards), target above
#      embedding_max_units and candidate cap below the target (toggle guards), export limit above
#      5,000,000, the 10 GiB heap of run p15-10k-01, 7 GiB and 13 GiB on m5.xlarge and an
#      unrecorded instance type (toggle guards), an unknown input, and an input declared while the
#      deployed file is another (config_input_binding). The provider switch itself is
#      test-terraform-embedding-provider.sh.
#   T2 the placeholder refusal: for 10k and 50k, in a private copy where the two filled retrieval
#      dates of the committed input file are put back to RETRIEVAL-DATE-UNSET (the diff to the
#      committed file is exactly those two lines), the deployed file is a byte-identical copy of it
#      and an extra variable file sets pipeline_input, tests/course_inputs_unfilled.tftest.hcl
#      passes, so the plan is refused by exactly terraform_data.config_dates. The 50k copy also sets
#      emr_primary_instance_type = "r5.2xlarge" (a test fixture, not a decision): its 12 GiB heap
#      does not fit an m5.xlarge primary (work order 22), and the toggle guards would refuse too.
#   T3 the committed inputs (work order 17): for 10k and 50k, the committed input file holds no
#      placeholder outside comments and its openalex and crossref snapshots are the return set's
#      retrieval date (2026-11-23); in a private copy whose deployed file is a copy of it,
#      tests/course_inputs_filled.tftest.hcl passes (50k with the r5.2xlarge fixture as in T2). On
#      the m5.xlarge primary the 50k filled plan is refused by the ER heap guard (12 GiB above the
#      6 GiB that m5.xlarge minus its 10 GiB headroom allows; work order 22).
#   T4 mutations, each in a private copy, each must make a test fail:
#      a. the deployed file differs from the 10k input by one comment line: the filled test fails
#         on the binding ("must be a byte-identical copy");
#      b. the config_dates precondition is made always true: the unfilled test fails (the expected
#         refusal does not happen);
#      c. the 10k input with one glob moved under samples/: the filled test fails on the binding's
#         glob rule.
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

RULES="tests/course_inputs.tftest.hcl"
UNFILLED="tests/course_inputs_unfilled.tftest.hcl"
FILLED="tests/course_inputs_filled.tftest.hcl"
PH="RETRIEVAL-DATE-UNSET"
# The retrieval date of the return set (datasets/subsets/subset-v2/), filled in by work order 17.
FILL_DATE="2026-11-23"

# expect_pass <label> <copy> <test file> <var files...>
expect_pass() {
  local label="$1" copy="$2" file="$3" log rc=0
  shift 3
  local IFS=' '
  log="${SC_T_TMP}/test-${label}.log"
  tf_test "$copy" "$log" "$file" "$@" || rc=$?
  if [[ "$rc" -eq 0 ]] && grep -Eq '^Success! [0-9]+ passed, 0 failed\.$' "$log"; then
    sc_t_pass "${label}: ${file} passes with $*: $(grep -E '^Success!' "$log")"
  else
    sc_t_fail "${label}: ${file} with $* (exit ${rc})"
    cat "$log"
  fi
}

# expect_fail <label> <copy> <test file> <message fragment> <var files...>: the test fails (not an
# init error) with the fragment in its output.
expect_fail() {
  local label="$1" copy="$2" file="$3" frag="$4" log rc=0
  shift 4
  log="${SC_T_TMP}/test-${label}.log"
  tf_test "$copy" "$log" "$file" "$@" || rc=$?
  if [[ "$rc" -ne 0 && "$rc" -ne 99 ]] && tr '\n' ' ' <"$log" | tr -s ' ' | grep -Fq -- "$frag"; then
    sc_t_pass "${label}: ${file} fails on \"${frag}\" (exit ${rc})"
  else
    sc_t_fail "${label}: ${file} did not fail on \"${frag}\" as expected (exit ${rc})"
    cat "$log"
  fi
}

# input_copy <name> <input> <unfilled: yes|no> [<primary type>]: a private copy whose deployed file
# is a copy of the input file (with its openalex and crossref snapshot values put back to the
# placeholder when asked) and whose environments/zz-input.tfvars sets pipeline_input (and
# emr_primary_instance_type when given); prints the copy's infra path.
input_copy() {
  local copy f
  copy="$(infra_copy "$1")"
  f="${copy}/config/inputs/scholarchain-config-course-$2.yaml"
  if [[ "$3" == "yes" ]]; then
    sed -i -E "s/^    (openalex|crossref): \"${FILL_DATE}\"\$/    \1: \"${PH}\"/" "$f"
  fi
  cp -- "$f" "${copy}/config/scholarchain-config-course.yaml"
  printf 'pipeline_input = "%s"\n' "$2" >"${copy}/terraform/environments/zz-input.tfvars"
  [[ -z "${4:-}" ]] || printf 'emr_primary_instance_type = "%s"\n' "$4" >>"${copy}/terraform/environments/zz-input.tfvars"
  printf '%s' "$copy"
}

# primary_for <input>: the primary node fixture of the 50k copies (empty for 10k: m5.xlarge).
primary_for() { if [[ "$1" == "50k" ]]; then printf 'r5.2xlarge'; fi; }

echo "T1 rules on the repository files (terraform test, mocked AWS provider)"
copy="$(infra_copy rules)"
sc_t_eq "the private copy holds no state, plan or backend file" "" "$(cd "${copy}/.." && find . -mindepth 1 | forbidden_paths)"
for f in "$RULES" "$UNFILLED" "$FILLED" infra/config/inputs/scholarchain-config-course-10k.yaml infra/config/inputs/scholarchain-config-course-50k.yaml infra/config/inputs/scholarchain-config-course-samples.yaml; do
  case "$f" in tests/*) f="infra/terraform/${f}" ;; esac
  sc_t_grep "the allowlist includes ${f}" "^${f//./\\.}\$" <(infra_files)
done
expect_pass t1 "$copy" "$RULES" course.tfvars

echo "T2 the placeholder refuses the plan (config_dates)"
for input in 10k 50k; do
  copy="$(input_copy "unfilled-${input}" "$input" yes "$(primary_for "$input")")"
  sc_t_eq "${input}: the unfilled copy differs from the committed file in exactly the two date lines" \
    "$(printf '<     crossref: "%s"\n<     openalex: "%s"\n>     crossref: "%s"\n>     openalex: "%s"' "$FILL_DATE" "$FILL_DATE" "$PH" "$PH")" \
    "$(diff "${SC_T_REPO}/infra/config/inputs/scholarchain-config-course-${input}.yaml" "${copy}/config/inputs/scholarchain-config-course-${input}.yaml" | grep '^[<>]' | LC_ALL=C sort || true)"
  sc_t_eq "${input}: the deployed copy holds the placeholder twice outside comments" 2 \
    "$(grep -v '^[[:space:]]*#' "${copy}/config/scholarchain-config-course.yaml" | grep -c "$PH" || true)"
  expect_pass "t2-${input}" "$copy" "$UNFILLED" course.tfvars zz-input.tfvars
done

echo "T3 the committed inputs carry the return set's retrieval date"
for input in 10k 50k; do
  f="${SC_T_REPO}/infra/config/inputs/scholarchain-config-course-${input}.yaml"
  sc_t_eq "${input}: the committed input holds no placeholder outside comments" 0 \
    "$(grep -v '^[[:space:]]*#' "$f" | grep -c "$PH" || true)"
  sc_t_eq "${input}: openalex and crossref are ${FILL_DATE}" \
    "$(printf '    crossref: "%s"\n    openalex: "%s"' "$FILL_DATE" "$FILL_DATE")" \
    "$(grep -E '^    (openalex|crossref): ' "$f" | LC_ALL=C sort)"
  copy="$(input_copy "filled-${input}" "$input" no "$(primary_for "$input")")"
  expect_pass "t3-${input}" "$copy" "$FILLED" course.tfvars zz-input.tfvars
done
copy="$(input_copy filled-50k-m5 50k no)"
expect_fail t3-50k-m5xlarge "$copy" "$FILLED" 'er_jvm_max_heap_gib_by_input["50k"] (12 GiB) must be at most the memory of the EMR primary node type m5.xlarge minus its headroom of 10 GiB (6 GiB)' course.tfvars zz-input.tfvars

echo "T4 mutations"
copy="$(input_copy mutated-a 10k no)"
printf '# one more line\n' >>"${copy}/config/scholarchain-config-course.yaml"
expect_fail t4a "$copy" "$FILLED" "must be a byte-identical copy of" course.tfvars zz-input.tfvars

copy="$(input_copy mutated-b 10k yes)"
sed -i 's/^      condition     = length(local\.config_unfilled_dates) == 0 && length(local\.config_placeholder_lines) == 0$/      condition     = length(local.config_unfilled_dates) >= 0/' "${copy}/terraform/config.tf"
if grep -q '^      condition     = length(local\.config_unfilled_dates) >= 0$' "${copy}/terraform/config.tf"; then
  sc_t_pass "mutation b applied: config_dates always true"
  expect_fail t4b "$copy" "$UNFILLED" "unfilled_dates_refused" course.tfvars zz-input.tfvars
else
  sc_t_fail "mutation b not applied (the config_dates condition in config.tf changed; update this test)"
fi

copy="$(infra_copy mutated-c)"
f="${copy}/config/inputs/scholarchain-config-course-10k.yaml"
sed -i "s#^    crossrefWorks: \[\"subset-v2-10k/works/\*\.jsonl\"\]\$#    crossrefWorks: [\"samples/*.jsonl\"]#" "$f"
cp -- "$f" "${copy}/config/scholarchain-config-course.yaml"
printf 'pipeline_input = "10k"\n' >"${copy}/terraform/environments/zz-input.tfvars"
if grep -q 'crossrefWorks: \["samples/\*\.jsonl"\]' "$f"; then
  sc_t_pass "mutation c applied: one glob under samples/ in the 10k input"
  expect_fail t4c "$copy" "$FILLED" "every hadoop.inputs glob must start with subset-v2-10k/" course.tfvars zz-input.tfvars
else
  sc_t_fail "mutation c not applied (the crossrefWorks line of the 10k input changed; update this test)"
fi

sc_t_done "test-terraform-course-inputs"

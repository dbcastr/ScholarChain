#!/usr/bin/env bash
# Terraform checks of the embedding provider switch (Phase 15 decision-14, work orders 43 and 45;
# infra/terraform/variables.tf embedding_provider, config.tf terraform_data.embedding_provider_binding,
# compute.tf and iam.tf Voyage key injection, vectors.tf the -v2 index set). Owner: infra-engineer.
#
# The switch has exactly two states (environments/course.tfvars, work order 45). Each state is the
# three course.tfvars lines embedding_provider, embedding_selection_target and embedding_max_units
# plus the five s3Vectors.indexes names of the deployed configuration and the three input files:
#   bedrock  "bedrock"  9250   20000  <base>-v1   (Deploy A of the safe ordering)
#   voyage   "voyage"   10250  10500  <base>-v2   (Deploy B, work order 46)
# The repository holds one of them; this test builds BOTH in private copies, whichever is
# committed, so the switch itself changes no test.
#
#   P0 the committed state: course.tfvars selects exactly one provider, its target and
#      --max-units are that state's values, the deployed file and the three input files name that
#      state's index set, and the state's test file (below) passes on the repository files with
#      course.tfvars alone.
#   P1 voyage in a private copy (the deployed file and the 10k input carry the -v2 names;
#      environments/zz-provider.tfvars sets the voyage line values): tests/embedding_provider.tftest.hcl
#      passes: voyage-4-lite and the secret ARN in the environments; SCHOLARCHAIN_VOYAGE_API_KEY
#      injected into exactly query-api, query-worker and embed-work; the execution role reads the
#      Voyage secret; no Bedrock embedding grant; S3 Vectors grants on the -v2 set only; both sets'
#      semantic-context paths; target 10500 accepted; and the refusals: bedrock with the -v2 names
#      (embedding_provider_binding), voyage without NAT (toggle guards), overlapping index sets and
#      differing base names (embedding_provider_binding), an unknown provider, a voyage model as the
#      Bedrock model (variable validations).
#   P2 bedrock in a private copy (-v1 names; the bedrock line values):
#      tests/embedding_provider_bedrock.tftest.hcl passes (nothing injected, the execution role does
#      not read the secret, Titan granted to the loader, -v1 grants, the capacity guard at 9900/9901
#      and the Voyage target 10250 refused, endpoints without NAT accepted, voyage with the -v1 names
#      refused). This state is the first apply of the safe ordering (README "Embedding provider").
#      The two copies' deployed files differ in exactly the five index lines, and the committed
#      deployed file and 10k input are byte-identical to the copy of the committed state.
#   P3 the state that is NOT committed, in its copy: tests/course_inputs.tftest.hcl and
#      tests/emr_network.tftest.hcl pass too (the committed state runs them in
#      test-terraform-course-inputs.sh and test-terraform-emr-network.sh), so the switch breaks
#      neither.
#   P4 the committed configuration files: the provider, model and secret placeholders and both
#      provider sections, and no file under infra/ holds a Voyage API key value (a key-shaped token
#      after an apiKey or VOYAGE key).
#   P5 mutations, each in a private copy, each must make a test fail:
#      a. the configuration's embeddingProvider is the literal "voyage" (not the placeholder):
#         the voyage test fails on the binding;
#      b. the binding's index-set condition is made always true: the voyage test fails (the
#         expected refusal of bedrock with the -v2 names does not happen);
#      c. the Voyage key injection is made unconditional: the bedrock test fails;
#      d. query-worker no longer marked as embedding: the voyage test fails;
#      e. a mixed state, voyage with the bedrock target 9250: course_inputs.tftest.hcl fails on the
#         state's target.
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

VOYAGE="tests/embedding_provider.tftest.hcl"
BEDROCK="tests/embedding_provider_bedrock.tftest.hcl"
INPUTS="tests/course_inputs.tftest.hcl"
NETWORK="tests/emr_network.tftest.hcl"
CFG_REL="config/scholarchain-config-course.yaml"
IN10_REL="config/inputs/scholarchain-config-course-10k.yaml"
TFVARS="${SC_T_REPO}/infra/terraform/environments/course.tfvars"

# The two states: provider -> test file, index version, target, --max-units.
declare -A STATE_TEST=([bedrock]="$BEDROCK" [voyage]="$VOYAGE")
declare -A STATE_VERSION=([bedrock]=v1 [voyage]=v2)
declare -A STATE_TARGET=([bedrock]=9250 [voyage]=10250)
declare -A STATE_MAX_UNITS=([bedrock]=20000 [voyage]=10500)
INDEX_RE='^    (researchers|communities|abstracts|paths|topicInstitutions): "[a-z-]+-v[0-9]+"$'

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

# set_indexes <file> <v1|v2>: the five s3Vectors.indexes names to that version, in place.
set_indexes() {
  sed -i -E "s/^(    (researchers|communities|abstracts|paths|topicInstitutions): \"[a-z-]+)-v[0-9]+\"\$/\\1-$2\"/" "$1"
}

# state_copy <name> <bedrock|voyage> [target]: a private copy in that state (the index names of the
# 10k input set, the deployed file a byte copy of it, environments/zz-provider.tfvars with the
# state's three line values; target overrides the state's target, for mutation e); prints the
# copy's infra path.
state_copy() {
  local copy state="$2" target="${3:-${STATE_TARGET[$2]}}"
  copy="$(infra_copy "$1")"
  set_indexes "${copy}/${IN10_REL}" "${STATE_VERSION[$state]}"
  cp -- "${copy}/${IN10_REL}" "${copy}/${CFG_REL}"
  printf 'embedding_provider = "%s"\nembedding_selection_target = %s\nembedding_max_units = %s\n' \
    "$state" "$target" "${STATE_MAX_UNITS[$state]}" >"${copy}/terraform/environments/zz-provider.tfvars"
  printf '%s' "$copy"
}

# tfvars_value <name>: the value of one top-level assignment of course.tfvars (quotes removed);
# empty unless exactly one line assigns it.
tfvars_value() {
  local lines
  lines="$(grep -E "^$1 *= *" "$TFVARS" || true)"
  if [[ -n "$lines" && "$(wc -l <<<"$lines")" == 1 ]]; then
    sed -E 's/^[a-z_]+ *= *"?([^"]*)"?$/\1/' <<<"$lines"
  fi
}

echo "P0 the committed state"
state="$(tfvars_value embedding_provider)"
case "$state" in
  bedrock) other=voyage ;;
  voyage) other=bedrock ;;
  *)
    sc_t_fail "course.tfvars must assign embedding_provider exactly once, to \"bedrock\" or \"voyage\" (got '${state}')"
    sc_t_done "test-terraform-embedding-provider"
    exit 1
    ;;
esac
sc_t_pass "course.tfvars selects the ${state} state"
sc_t_eq "course.tfvars: embedding_selection_target is the ${state} state's" "${STATE_TARGET[$state]}" "$(tfvars_value embedding_selection_target)"
sc_t_eq "course.tfvars: embedding_max_units is the ${state} state's" "${STATE_MAX_UNITS[$state]}" "$(tfvars_value embedding_max_units)"
for f in "${SC_T_REPO}/infra/${CFG_REL}" "${SC_T_REPO}"/infra/config/inputs/scholarchain-config-course-*.yaml; do
  sc_t_eq "${f##*/}: s3Vectors.indexes names the ${state} set (-${STATE_VERSION[$state]}), all five" \
    "5 5" "$(grep -cE "$INDEX_RE" "$f" || true) $(grep -cE "^    (researchers|communities|abstracts|paths|topicInstitutions): \"[a-z-]+-${STATE_VERSION[$state]}\"\$" "$f" || true)"
done
copy="$(infra_copy committed)"
sc_t_eq "the private copy holds no state, plan or backend file" "" "$(cd "${copy}/.." && find . -mindepth 1 | forbidden_paths)"
for f in "$VOYAGE" "$BEDROCK" "$INPUTS" "$NETWORK"; do
  sc_t_grep "the allowlist includes infra/terraform/${f}" "^infra/terraform/${f//./\\.}\$" <(infra_files)
done
expect_pass "p0-${state}" "$copy" "${STATE_TEST[$state]}" course.tfvars

echo "P1 voyage in a private copy"
vcopy="$(state_copy voyage voyage)"
expect_pass p1 "$vcopy" "$VOYAGE" course.tfvars zz-provider.tfvars

echo "P2 bedrock in a private copy"
bcopy="$(state_copy bedrock bedrock)"
expect_pass p2 "$bcopy" "$BEDROCK" course.tfvars zz-provider.tfvars
sc_t_eq "the two states' deployed files differ in exactly the five index names" \
  "$(printf '%s\n' abstracts communities paths researchers topicInstitutions)" \
  "$(diff "${bcopy}/${CFG_REL}" "${vcopy}/${CFG_REL}" | grep '^>' | sed -E 's/^>     ([A-Za-z]+): "[a-z-]+-v2"$/\1/' | LC_ALL=C sort || true)"
if [[ "$state" == bedrock ]]; then scopy="$bcopy"; else scopy="$vcopy"; fi
for rel in "$CFG_REL" "$IN10_REL"; do
  sc_t_eq "${rel}: the committed file is byte-identical to the ${state} copy" "" \
    "$(cmp -- "${SC_T_REPO}/infra/${rel}" "${scopy}/${rel}" 2>&1 || true)"
done

echo "P3 the state that is not committed (${other}): course inputs and EMR network rules"
if [[ "$other" == bedrock ]]; then ocopy="$bcopy"; else ocopy="$vcopy"; fi
expect_pass "p3-inputs-${other}" "$ocopy" "$INPUTS" course.tfvars zz-provider.tfvars
expect_pass "p3-network-${other}" "$ocopy" "$NETWORK" course.tfvars zz-provider.tfvars

echo "P4 the committed configuration files"
for f in "${SC_T_REPO}/infra/${CFG_REL}" "${SC_T_REPO}"/infra/config/inputs/scholarchain-config-course-*.yaml; do
  n="${f##*/}"
  sc_t_grep "${n}: models.embeddingProvider is the placeholder" '^  embeddingProvider: "\$\{SCHOLARCHAIN_EMBEDDING_PROVIDER\}"$' "$f"
  sc_t_grep "${n}: models.voyage.apiKeySecretArn is the placeholder" '^    apiKeySecretArn: "\$\{SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN\}"$' "$f"
  sc_t_grep "${n}: the bedrock section is present (60 requests per minute)" '^    embeddingRequestsPerMinute: 60$' "$f"
  sc_t_grep "${n}: the Voyage API base URL" '^    apiBaseUrl: "https://api\.voyageai\.com/v1"$' "$f"
done
# A key-shaped value: a token of at least 24 characters mixing upper case, lower case and digits
# (core VoyageEmbeddingConfig.hasCredentialShapedToken), assigned to an apiKey or VOYAGE key.
sc_t_eq "no file under infra/ assigns a key-shaped value to an apiKey or VOYAGE key" "" \
  "$(grep -rInP '(apiKey|VOYAGE)[A-Za-z_]*["'"'"']?\s*[:=]\s*["'"'"']?(?=[A-Za-z0-9_-]*[A-Z])(?=[A-Za-z0-9_-]*[a-z])(?=[A-Za-z0-9_-]*[0-9])[A-Za-z0-9_-]{24,}' "${SC_T_REPO}/infra" --include='*.tf' --include='*.tfvars' --include='*.yaml' --include='*.example' || true)"

echo "P5 mutations"
copy="$(state_copy mutated-a voyage)"
for rel in "$IN10_REL" "$CFG_REL"; do
  # shellcheck disable=SC2016 # a literal placeholder in a sed pattern, not an expansion
  sed -i 's/^  embeddingProvider: "\${SCHOLARCHAIN_EMBEDDING_PROVIDER}"$/  embeddingProvider: "voyage"/' "${copy}/${rel}"
done
if grep -q '^  embeddingProvider: "voyage"$' "${copy}/${CFG_REL}"; then
  sc_t_pass "mutation a applied: literal provider in the configuration"
  expect_fail p5a "$copy" "$VOYAGE" "must be exactly the placeholders" course.tfvars zz-provider.tfvars
else
  sc_t_fail "mutation a not applied (the embeddingProvider line changed; update this test)"
fi

copy="$(state_copy mutated-b voyage)"
sed -i 's/^      condition     = local\.config_vector_indexes == local\.active_vector_indexes$/      condition     = var.embedding_provider != ""/' "${copy}/terraform/config.tf"
if grep -q '^      condition     = var\.embedding_provider != ""$' "${copy}/terraform/config.tf"; then
  sc_t_pass "mutation b applied: the index-set binding always true"
  expect_fail p5b "$copy" "$VOYAGE" "bedrock_with_voyage_index_names_refused" course.tfvars zz-provider.tfvars
else
  sc_t_fail "mutation b not applied (the binding condition in config.tf changed; update this test)"
fi

copy="$(state_copy mutated-c bedrock)"
sed -i 's/^  voyage_api_key_secret = local\.voyage_active ? \[{$/  voyage_api_key_secret = true ? [{/' "${copy}/terraform/compute.tf"
if grep -q '^  voyage_api_key_secret = true ? \[{$' "${copy}/terraform/compute.tf"; then
  sc_t_pass "mutation c applied: the Voyage key injected under every provider"
  expect_fail p5c "$copy" "$BEDROCK" "provider injection: under bedrock no task definition may receive SCHOLARCHAIN_VOYAGE_API_KEY" course.tfvars zz-provider.tfvars
else
  sc_t_fail "mutation c not applied (the injection local in compute.tf changed; update this test)"
fi

copy="$(state_copy mutated-d voyage)"
# query-worker is the only service with priority 0; its embeds flag follows needs_secret = false.
sed -i '/^      priority      = 0$/,/^      embeds        = true$/ s/^      embeds        = true$/      embeds        = false/' "${copy}/terraform/locals.tf"
if [[ "$(grep -A2 '^      priority      = 0$' "${copy}/terraform/locals.tf" | grep -c '^      embeds        = false$')" == 1 ]]; then
  sc_t_pass "mutation d applied: query-worker not marked as embedding"
  expect_fail p5d "$copy" "$VOYAGE" "provider injection: exactly query-api and query-worker" course.tfvars zz-provider.tfvars
else
  sc_t_fail "mutation d not applied (the query-worker entry in locals.tf changed; update this test)"
fi

copy="$(state_copy mutated-e voyage "${STATE_TARGET[bedrock]}")"
if grep -qx "embedding_selection_target = ${STATE_TARGET[bedrock]}" "${copy}/terraform/environments/zz-provider.tfvars"; then
  sc_t_pass "mutation e applied: voyage with the bedrock target ${STATE_TARGET[bedrock]}"
  expect_fail p5e "$copy" "$INPUTS" "the target of the voyage state (bedrock 9250, voyage 10250)" course.tfvars zz-provider.tfvars
else
  sc_t_fail "mutation e not applied (state_copy changed; update this test)"
fi

sc_t_done "test-terraform-embedding-provider"

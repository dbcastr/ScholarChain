#!/usr/bin/env bash
# Checks of the Terraform tag guard (Phase 14 repairs 05 and 06; infra/terraform/tags.tf). Owner:
# infra-engineer. Deploy 1 stopped partway on S3 CreateBucket "InvalidTag" because the data
# buckets' Purpose tag values held ( ) , < >; validate, the review plans and checkov had passed.
# This test makes such a value fail scripts/check.sh (gate G9) as well as `terraform plan`:
#
#   T1 coverage: every `tags =` of a resource in infra/terraform/*.tf names a resource that
#      tags.tf audits (local.tag_audit); the provider default_tags are local.required_tags; every
#      `Tags =` of the state machine definitions is local.emr_tags; nothing sets tags_all; no
#      other block sets tags. A synthetic uncovered resource and a deleted audit entry, in a
#      private copy, must both be reported (the scan itself is mutation-checked).
#   T2 rules: infra/terraform/tests/tags.tftest.hcl, a plan with a MOCKED AWS provider (no
#      credentials, no AWS call, no state), passes with environments/course.tfvars, and with
#      course.tfvars plus course-all-toggles.tfvars (every toggled resource present). It asserts
#      that the committed tags are valid and that each forbidden form (value characters, length
#      and prefix; key characters, length and prefix; tag counts, 10 for S3 objects and 50
#      otherwise) fails the guard.
#   T2a copy: the private copy holds exactly the allowlisted files and no state, plan or backend
#      settings file; the filter that refuses those is checked on synthetic names.
#   T3 mutation: in a private copy, the raw bucket's Purpose value is given a parenthesis (the
#      deploy 1 defect); the same test must then fail on the tags.tf precondition.
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials, AWS config files /dev/null).
# The copy, cache and terraform-test helpers described below are in lib/terraform-copy.sh (shared
# with test-terraform-state-machine-kms.sh since Phase 14 repair 12); this test runs only
# tests/tags.tftest.hcl (tf_test's test-file filter).
# Terraform runs in a private copy of the paths the root module reads (an allowlist, infra_files:
# infra/terraform/*.tf, its lock file, tests/*.tftest.hcl, environments/*.tfvars, the pipeline
# configuration in infra/config and the EMR scripts in infra/emr), with a private TF_DATA_DIR, so
# the working data of plan.sh is never touched; `init -backend=false -lockfile=readonly` uses the
# committed provider lock. No Terraform state, saved plan or backend settings file is ever read or
# copied: the copy refuses one (exit 10) and the test asserts that the copy holds none.
#
# Network: none, except the pinned provider when no cache holds it. The provider comes from
#   1. TF_PLUGIN_CACHE_DIR when the caller set it;
#   2. else infra/terraform/.terraform/plugin-cache (created by gate G11) when it already holds,
#      for this platform, every provider version of the lock file with content matching a lock
#      h1 hash, so `init` only reads it;
#   3. else a private cache under the test's temporary directory, shared by both copies; `init`
#      then downloads the pinned provider once from the Terraform registry (registry access
#      needed, as for G11).
# This test creates and writes no repository path.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp

R="$SC_T_REPO"
TF_ROOT="${R}/infra/terraform"
# shellcheck source=scripts/tests/lib/terraform-copy.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/terraform-copy.sh"
sc_tf_select_cache

echo "T0 provider cache selection"
# A cache that lacks the locked provider, or holds a package whose content does not match the lock
# hashes, is not used (synthetic caches under SC_T_TMP; nothing is downloaded).
fake="${SC_T_TMP}/fake-cache"
mkdir -p "$fake"
if cache_usable "$fake"; then sc_t_fail "an empty cache is refused"; else sc_t_pass "an empty cache is refused"; fi
fake_platform="$(timeout 60 terraform version -json | jq -r '.platform')"
while IFS='|' read -r addr ver _; do
  mkdir -p "${fake}/${addr}/${ver}/${fake_platform}"
  printf 'not a provider\n' >"${fake}/${addr}/${ver}/${fake_platform}/terraform-provider-probe"
done < <(lock_providers "${TF_ROOT}/.terraform.lock.hcl")
if cache_usable "$fake"; then
  sc_t_fail "a cache whose package does not match the lock h1 hash is refused"
else
  sc_t_pass "a cache whose package does not match the lock h1 hash is refused"
fi
sc_t_grep "the lock file names the aws provider with an h1 hash" '^registry\.terraform\.io/hashicorp/aws\|[0-9.]+\| .*h1:' <(lock_providers "${TF_ROOT}/.terraform.lock.hcl")

# tag_carriers <dir>: one line per tag assignment in <dir>/*.tf (top level of the directory only),
# as <file>|<line>|<kind>|<block>|<text>. kind: tags, tags_all or Tags. block: the enclosing
# top-level block, "resource TYPE.NAME", "provider NAME" or "other KEYWORD".
tag_carriers() {
  local f
  for f in "$1"/*.tf; do
    awk -F'"' -v file="${f##*/}" '
      /^resource "/ { blk = "resource " $2 "." $4; next }
      /^provider "/ { blk = "provider " $2; next }
      /^[a-z]/ { split($0, w, /[ {]/); blk = "other " w[1]; next }
      /^[[:space:]]+(tags|tags_all|Tags)[[:space:]]*=/ {
        line = $0
        sub(/^[[:space:]]+/, "", line)
        kind = line
        sub(/[[:space:]]*=.*/, "", kind)
        printf "%s|%d|%s|%s|%s\n", file, FNR, kind, blk, line
      }
    ' "$f"
  done
}

# audited <guard file> <TYPE.NAME>: the address appears, as a whole reference, on a non-comment
# line of the guard file.
audited() {
  local pat="${2//./\\.}"
  grep -v '^[[:space:]]*#' "$1" | grep -Eq -- "(^|[^A-Za-z0-9_])${pat}([^A-Za-z0-9_]|\$)"
}

# coverage_violations <dir>: prints one line per tag carrier that the guard in <dir>/tags.tf does
# not cover; prints nothing when everything is covered.
coverage_violations() {
  local dir="$1" guard="$1/tags.tf" file ln kind blk text
  [[ -f "$guard" ]] || { echo "MISSING ${guard##*/}"; return 0; }
  while IFS='|' read -r file ln kind blk text; do
    case "${kind}|${blk}" in
      "tags|resource "*)
        audited "$guard" "${blk#resource }" || echo "UNCOVERED ${file}:${ln} ${blk#resource }"
        ;;
      "tags|provider aws")
        [[ "$text" == "tags = local.required_tags" ]] || echo "DEFAULT-TAGS ${file}:${ln} ${text}"
        ;;
      "Tags|"*)
        [[ "$text" =~ ^Tags[[:space:]]*=[[:space:]]*local\.emr_tags$ ]] || echo "STATE-MACHINE-TAGS ${file}:${ln} ${text}"
        ;;
      "tags_all|"*)
        echo "TAGS-ALL ${file}:${ln} ${text}"
        ;;
      *)
        echo "UNKNOWN-CARRIER ${file}:${ln} ${blk}: ${text}"
        ;;
    esac
  done < <(tag_carriers "$dir")
}

echo "T1 coverage of the tag guard"
# Sanity of the scan itself: it sees the carriers this repair is about (36 assignments at the
# time of writing; a lower bound keeps the test stable when resources are added).
carriers="$(tag_carriers "$TF_ROOT")"
n_carriers="$(printf '%s\n' "$carriers" | grep -c '|' || true)"
if ((n_carriers >= 30)); then
  sc_t_pass "found ${n_carriers} tag assignments in infra/terraform/*.tf"
else
  sc_t_fail "found only ${n_carriers} tag assignments in infra/terraform/*.tf (expected at least 30; scan broken?)"
fi
sc_t_grep "the scan sees the data bucket tags" '^data_lake\.tf\|[0-9]+\|tags\|resource aws_s3_bucket\.data\|' <(printf '%s\n' "$carriers")
sc_t_grep "the scan sees the provider default_tags" '^providers\.tf\|[0-9]+\|tags\|provider aws\|tags = local\.required_tags$' <(printf '%s\n' "$carriers")
sc_t_grep "the scan sees the RunJobFlow Tags" '^workflow\.tf\|[0-9]+\|Tags\|' <(printf '%s\n' "$carriers")
v="$(coverage_violations "$TF_ROOT")"
sc_t_eq "every tag assignment is covered by tags.tf" "" "$v"
[[ -z "$v" ]] || printf '%s\n' "$v"

mut="${SC_T_TMP}/coverage"
mkdir -p "$mut"
cp -- "$TF_ROOT"/*.tf "$mut/"
printf '\nresource "aws_sns_topic" "uncovered_probe" {\n  name = "probe"\n  tags = { Name = "probe" }\n}\n' >>"${mut}/foundation.tf"
v="$(coverage_violations "$mut")"
sc_t_grep "mutation: an uncovered resource with tags is reported" '^UNCOVERED foundation\.tf:[0-9]+ aws_sns_topic\.uncovered_probe$' <(printf '%s\n' "$v")
cp -- "$TF_ROOT/foundation.tf" "$mut/foundation.tf"
grep -v 'aws_vpc\.main\.tags' "$TF_ROOT/tags.tf" >"${mut}/tags.tf"
v="$(coverage_violations "$mut")"
sc_t_grep "mutation: a resource removed from local.tag_audit is reported" '^UNCOVERED network\.tf:[0-9]+ aws_vpc\.main$' <(printf '%s\n' "$v")

echo "T2a private copy of infra/ (allowlist; no state, plan or backend file)"
# The filter itself, on synthetic names (no real state file is touched).
probe_names=$'infra/terraform/bootstrap/state-backend/terraform.tfstate\ninfra/terraform/terraform.tfstate.backup\ninfra/terraform/bootstrap/state-backend/bootstrap.tfplan\ninfra/terraform/backends/course.s3.hcl\ninfra/terraform/.terraform/terraform.tfstate\ninfra/terraform/backends/course.s3.hcl.example\ninfra/terraform/tags.tf'
sc_t_eq "the filter flags state, plan and backend files only" \
  $'infra/terraform/bootstrap/state-backend/terraform.tfstate\ninfra/terraform/terraform.tfstate.backup\ninfra/terraform/bootstrap/state-backend/bootstrap.tfplan\ninfra/terraform/backends/course.s3.hcl\ninfra/terraform/.terraform/terraform.tfstate' \
  "$(printf '%s\n' "$probe_names" | forbidden_paths)"

echo "T2 tag rules (terraform test, mocked AWS provider)"
copy="$(infra_copy good)"
sc_t_eq "the private copy holds no state, plan or backend file" "" \
  "$(cd "${copy}/.." && find . -mindepth 1 | forbidden_paths)"
sc_t_eq "the private copy holds exactly the allowlisted files" \
  "$(infra_files | LC_ALL=C sort)" "$(cd "${copy}/.." && find . -mindepth 1 \( -type f -o -type l \) -printf '%P\n' | LC_ALL=C sort)"
sc_t_grep "the allowlist includes the tag guard test" '^infra/terraform/tests/tags\.tftest\.hcl$' <(infra_files)
for vars in "course.tfvars" "course.tfvars course-all-toggles.tfvars"; do
  log="${SC_T_TMP}/test-${vars// /+}.log"
  IFS=' ' read -r -a vfiles <<<"$vars"
  rc=0
  tf_test "$copy" "$log" tests/tags.tftest.hcl "${vfiles[@]}" || rc=$?
  if [[ "$rc" -eq 0 ]] && grep -Eq '^Success! [0-9]+ passed, 0 failed\.$' "$log"; then
    sc_t_pass "tags.tftest.hcl passes with ${vars}: $(grep -E '^Success!' "$log")"
  else
    sc_t_fail "tags.tftest.hcl with ${vars} (exit ${rc})"
    cat "$log"
  fi
done

echo "T3 mutation: a parenthesis in the raw bucket Purpose value fails the guard"
copy="$(infra_copy mutated)"
locals_tf="${copy}/terraform/locals.tf"
sed -i 's|purpose = "raw source snapshots S3Zone.Raw |purpose = "raw source snapshots (S3Zone.Raw) |' "$locals_tf"
if grep -Fq 'purpose = "raw source snapshots (S3Zone.Raw) ' "$locals_tf"; then
  sc_t_pass "mutation applied to the private copy of locals.tf"
  log="${SC_T_TMP}/test-mutated.log"
  rc=0
  tf_test "$copy" "$log" tests/tags.tftest.hcl course.tfvars || rc=$?
  if [[ "$rc" -ne 0 && "$rc" -ne 99 ]] &&
    grep -Fq 'Resource precondition failed' "$log" &&
    grep -Eq 'on tags\.tf line [0-9]+, in resource "terraform_data" "tag_guards"' "$log" &&
    grep -Fq 'local.tag_violations is tuple with 1 element' "$log"; then
    sc_t_pass "the mutated Purpose value fails the tags.tf precondition (exit ${rc}, one violation)"
  else
    sc_t_fail "the mutated Purpose value did not fail the tags.tf precondition as expected (exit ${rc})"
    cat "$log"
  fi
else
  sc_t_fail "mutation not applied (the raw Purpose value in locals.tf changed; update this test)"
fi

sc_t_done "test-terraform-tags"

# shellcheck shell=bash
# VPC endpoint inventory (Phase 14 repair 15). Owner: infra-engineer. Sourced after
# scripts/lib/common.sh, never executed.
#
#   sc_vpce_inventory  the VPC endpoints in the stack VPC, with the ones Terraform does not manage
#                      flagged (cleanup T7), read-only
#
# Why: from emr-spark-8.0.0 on, EMR itself creates an interface VPC endpoint (service
# aws.api.<region>.emr-service-cell01, tag Name = emr-service-vpce) in the VPC of a private-subnet
# cluster (infra/terraform/README.md "EMR release and applications"). Terraform does not manage it,
# so the destroy of cleanup X3 does not delete it: the subnets and security groups it uses, and
# the VPC, can then fail to delete (DependencyViolation), and the endpoint keeps billing hourly.
# This inventory only LISTS such endpoints. Whether cleanup --execute should remove them is an open
# human decision; nothing here deletes or changes anything.
#
# It lives here (not inline in cleanup.sh) so the offline self-test
# scripts/tests/test-vpc-endpoints-lib.sh can run it against the stub aws without executing a
# gated script.

# sc_vpce_inventory <project> <environment>: cleanup inventory T7 (read calls only: ec2
# describe-vpcs and describe-vpc-endpoints). Finds the stack VPC by its Terraform tags (Name =
# <project>-<environment>-vpc, Project, Environment) and prints every VPC endpoint in it as
#   <endpoint id> <type> <state> <service name> Name=<Name tag> <terraform|NOT-TERRAFORM>[ EMR-CREATED]
# (tab-separated). EMR-CREATED marks Name = emr-service-vpce or an emr-service service name
# (aws.api.<region>.emr-service-cell01). "terraform" means all of: not EMR-CREATED, a service name
# that starts with com.amazonaws. (infra/terraform/network.tf creates only
# com.amazonaws.<region>.* endpoints), and the provider default tags ManagedBy = terraform,
# Project and Environment of this stack (infra/terraform/locals.tf required_tags); anything else is
# NOT-TERRAFORM. EMR-CREATED forces NOT-TERRAFORM whatever the tags say (Phase 14 repair 16: EMR
# may copy the cluster tags, which include this stack's default tags, onto the endpoint it
# creates). Then a count line and, when any endpoint is not Terraform's, a note on the cleanup
# consequence. Names go to the AWS CLI as filter values and to jq with --arg, never spliced into a
# query. A failed call prints a "(... failed)" line and the inventory continues; it returns 0.
sc_vpce_inventory() {
  local project="$1" env="$2" json vpc ids
  local -a vpcs=()
  if [[ ! "$project" =~ ^[a-z][a-z0-9-]{0,31}$ || ! "$env" =~ ^[a-z][a-z0-9-]{0,31}$ ]]; then
    echo "(project or environment name is malformed: T7 skipped)"
    return 0
  fi
  local name="${project}-${env}-vpc"
  if ! json="$(sc_aws ec2 describe-vpcs \
    --filters "Name=tag:Name,Values=${name}" "Name=tag:Project,Values=${project}" "Name=tag:Environment,Values=${env}")"; then
    echo "(ec2 describe-vpcs failed)"
    return 0
  fi
  if ! ids="$(jq -r '.Vpcs[]?.VpcId // empty' <<<"$json")"; then
    echo "(ec2 describe-vpcs returned unreadable output)"
    return 0
  fi
  mapfile -t vpcs < <(grep -E '^vpc-[0-9a-f]{8,17}$' <<<"$ids" || true)
  if [[ ${#vpcs[@]} -eq 0 ]]; then
    echo "${name} (absent: no VPC, so no endpoint)"
    return 0
  fi
  local total=0 foreign=0 lines
  for vpc in "${vpcs[@]}"; do
    echo "### ${vpc} (${name})"
    if ! json="$(sc_aws ec2 describe-vpc-endpoints --filters "Name=vpc-id,Values=${vpc}")"; then
      echo "(ec2 describe-vpc-endpoints failed for ${vpc})"
      continue
    fi
    if ! lines="$(jq -r --arg p "$project" --arg e "$env" '
      .VpcEndpoints[]?
      | (reduce (.Tags // [])[] as $t ({}; .[$t.Key] = $t.Value)) as $tags
      | (($tags.Name // "") == "emr-service-vpce" or ((.ServiceName // "") | test("emr-service"))) as $emr
      | (if ($emr | not) and ((.ServiceName // "") | startswith("com.amazonaws."))
            and $tags.ManagedBy == "terraform" and $tags.Project == $p and $tags.Environment == $e
         then "terraform" else "NOT-TERRAFORM" end) as $managed
      | [.VpcEndpointId, (.VpcEndpointType // "?"), (.State // "?"), (.ServiceName // "?"),
         ("Name=" + ($tags.Name // "")), ($managed + (if $emr then " EMR-CREATED" else "" end))] | @tsv' <<<"$json")"; then
      echo "(ec2 describe-vpc-endpoints returned unreadable output for ${vpc})"
      continue
    fi
    [[ -z "$lines" ]] || printf '%s\n' "$lines"
    total=$((total + $(grep -c . <<<"$lines" || true)))
    foreign=$((foreign + $(grep -c 'NOT-TERRAFORM' <<<"$lines" || true)))
  done
  echo "endpoints: ${total}; not managed by Terraform: ${foreign}"
  if ((foreign > 0)); then
    echo "NOTE: the destroy (X3) does not remove the NOT-TERRAFORM endpoints above; while they exist the subnets, security groups and VPC they use may fail to delete (DependencyViolation), and interface endpoints bill hourly. cleanup.sh removes nothing outside Terraform: removing them is a separate human decision."
  fi
}

# shellcheck shell=bash
# Service-rollback target checks (Phase 14 repair 33, review 35). Owner: infra-engineer. Sourced
# after scripts/lib/common.sh by scripts/rollback.sh, never executed.
#
#   sc_rollback_prefix        the stack prefix named by a pre-deploy-state record
#   sc_rollback_target_check  a target task definition revision belongs to its own service's family
#
# Why: the service-rollback role may pass every service task role (iam.tf PassServiceTaskRoles,
# repair 32). If a service could be updated to another service's task definition, it would run
# that service's code under that service's task role in its own security group (for example
# query-worker on query-api's task definition). Terraform allows each service only its own family
# (iam.tf service_rollback_states, one UpdateService statement per service, repair 33); rollback.sh
# refuses the same mismatch before it reads AWS or starts any execution, with a clear message
# instead of an AccessDenied inside a state machine execution. The functions live here so the
# offline self-test scripts/tests/test-rollback-target-lib.sh can run them without executing the
# gated rollback.sh. Exit code 62 (scripts/lib/common.sh): rollback target refused.

# sc_rollback_prefix <cluster name> <service-rollback state machine ARN>: prints <prefix> when the
# cluster is named "<prefix>-cluster" (compute.tf aws_ecs_cluster.main, the ecs_cluster_name output
# that deploy.sh records) and the state machine is named "<prefix>-service-rollback" (locals.tf
# state_machine_names). Otherwise exit 62. Run it in a command substitution followed by
# `|| exit $?`, so the refusal ends the caller.
sc_rollback_prefix() {
  local cluster="$1" sm="$2" prefix
  [[ "$cluster" =~ ^([a-z0-9][a-z0-9-]*)-cluster$ ]] ||
    sc_die 62 "the record's cluster '${cluster}' is not named <prefix>-cluster; the service families cannot be derived"
  prefix="${BASH_REMATCH[1]}"
  [[ "$sm" =~ ^arn:aws[a-z-]*:states:[a-z0-9-]+:[0-9]{12}:stateMachine:(.+)$ && "${BASH_REMATCH[1]}" == "${prefix}-service-rollback" ]] ||
    sc_die 62 "the record's state machine '${sm}' is not ${prefix}-service-rollback of the record's cluster ${cluster}"
  printf '%s\n' "$prefix"
}

# sc_rollback_target_check <prefix> <service> <task definition ARN> <region> <account>: returns 0
# when the target is a revision ARN arn:<partition>:ecs:<region>:<account>:task-definition/
# <prefix>-<service>:<revision> (the form deploy.sh records from describe-services) and prints
# nothing. Otherwise exit 62 with a message that names the service, the target and the expected
# family: a malformed service name, a target that is not a task definition revision ARN, a target
# in another account or Region, or a target of another family (another service's, a pipeline
# family, another stack's).
sc_rollback_target_check() {
  local prefix="$1" svc="$2" td="$3" region="$4" account="$5"
  local re='^arn:aws[a-z-]*:ecs:([a-z0-9-]+):([0-9]{12}):task-definition/([A-Za-z0-9_-]+):([1-9][0-9]*)$'
  [[ "$svc" =~ ^[a-z0-9][a-z0-9-]*$ ]] ||
    sc_die 62 "the record names a malformed service '${svc}'"
  [[ "$td" =~ $re ]] ||
    sc_die 62 "${svc}: target '${td}' is not a task definition revision ARN (arn:...:task-definition/<family>:<revision>)"
  [[ "${BASH_REMATCH[1]}" == "$region" && "${BASH_REMATCH[2]}" == "$account" ]] ||
    sc_die 62 "${svc}: target ${td} is in account ${BASH_REMATCH[2]}, Region ${BASH_REMATCH[1]}, not the record's account ${account}, Region ${region}"
  [[ "${BASH_REMATCH[3]}" == "${prefix}-${svc}" ]] ||
    sc_die 62 "${svc}: target ${td} is of family ${BASH_REMATCH[3]}, not ${prefix}-${svc}; a service is only ever rolled back to a revision of its own family (Phase 14 repair 33)"
}

# Plan summary (scripts/plan.sh "summary" step). Owner: infra-engineer.
# Input: `terraform show -json <plan>`. Output: the summary.json object. Tested by
# scripts/tests/test-plan-summary.sh on synthetic plan JSON.
#
#   add, change, destroy, replace    resource action counts (no-op and read excluded)
#   stateful_*                       actions on stateful resource types, deletions or replacements
#   iam_changes, iam_action_counts   every aws_iam_* change
#   high_cost_creations              creations of NAT gateways, Neptune instances, EMR clusters,
#                                    ALBs, interface endpoints, and ECS services created with a
#                                    desired count above 0
#   high_cost_capacity_increases     (Phase 15 repair 01, review-report-01 finding 3) capacity
#                                    raised on a create or an update: an ECS service whose
#                                    desired_count goes up (for example query-worker 0 -> 1), and an
#                                    Application Auto Scaling target whose max_capacity goes up
#                                    (each extra task is billed while the autoscaler uses it).
#                                    Each entry: {address, attribute, before, after}
#   instance_class_changes           (Phase 15 work order 76, review-report-27 finding 1) an in-place
#                                    update of an aws_neptune_cluster_instance whose instance_class
#                                    differs before and after (for example db.t4g.medium ->
#                                    db.r8g.large, about 3x the hourly rate). Neptune resizes the
#                                    writer in place (a restart, an outage), and an update is not a
#                                    creation, so neither list above shows it. Listed in either
#                                    direction (the program does not rank classes), so a scale-back
#                                    is listed too. A replacement is not listed here: its new
#                                    instance is already a high-cost creation. A review item for the
#                                    human reading the plan; no deployment gate reads it. Same entry
#                                    shape as above.
#   resource_types                   changed resources per type

def acts: .change.actions;
def is_replace: (acts | index("create")) != null and (acts | index("delete")) != null;
def stateful_types:
  ["aws_s3_bucket", "aws_dynamodb_table", "aws_neptune_cluster", "aws_neptune_cluster_instance",
   "aws_s3vectors_vector_bucket", "aws_s3vectors_index", "aws_sqs_queue", "aws_kms_key",
   "aws_secretsmanager_secret", "aws_ecr_repository", "aws_cloudwatch_log_group", "aws_emr_cluster"];
def is_stateful: .type as $t | stateful_types | index($t) != null;
def raised($attr):
  (.change.before // {} | .[$attr] // 0) as $b
  | (.change.after // {} | .[$attr] // 0) as $a
  | if ($a | type) == "number" and ($b | type) == "number" and $a > $b
    then {address, attribute: $attr, before: (.change.before // {} | .[$attr]), after: $a}
    else empty end;

[.resource_changes[] | select((acts != ["no-op"]) and (acts != ["read"]))] as $rc
| {
    add:     ([$rc[] | select(acts == ["create"])] | length),
    change:  ([$rc[] | select(acts == ["update"])] | length),
    destroy: ([$rc[] | select(acts == ["delete"])] | length),
    replace: ([$rc[] | select(is_replace)] | length),
    stateful_deletions_or_replacements:
      [$rc[] | select(is_stateful) | select((acts | index("delete")) != null) | .address],
    stateful_actions:
      [$rc[] | select(is_stateful) | {address, actions: acts}],
    stateful_action_counts:
      ([$rc[] | select(is_stateful) | (acts | join("/"))] | group_by(.) | map({(.[0]): length}) | add // {}),
    iam_changes:
      [$rc[] | select(.type | startswith("aws_iam_")) | {address, actions: acts}],
    iam_action_counts:
      ([$rc[] | select(.type | startswith("aws_iam_")) | (acts | join("/"))] | group_by(.) | map({(.[0]): length}) | add // {}),
    high_cost_creations:
      [$rc[] | select((acts | index("create")) != null)
             | select(.type == "aws_nat_gateway" or .type == "aws_neptune_cluster_instance"
                      or .type == "aws_emr_cluster" or .type == "aws_lb"
                      or (.type == "aws_vpc_endpoint" and .change.after.vpc_endpoint_type == "Interface")
                      or (.type == "aws_ecs_service" and (.change.after.desired_count // 0) > 0))
             | .address],
    high_cost_capacity_increases:
      [$rc[] | select((acts | index("create")) != null or acts == ["update"])
             | if .type == "aws_ecs_service" and acts == ["update"] then raised("desired_count")
               elif .type == "aws_appautoscaling_target" then raised("max_capacity")
               else empty end],
    instance_class_changes:
      [$rc[] | select(.type == "aws_neptune_cluster_instance" and acts == ["update"])
             | (.change.before // {} | .instance_class) as $b
             | (.change.after // {} | .instance_class) as $a
             | select($b != $a)
             | {address, attribute: "instance_class", before: $b, after: $a}],
    resource_types: ([$rc[] | .type] | group_by(.) | map({(.[0]): length}) | add // {})
  }

# shellcheck shell=bash
# The X2 gate of scripts/cleanup.sh --execute (Phase 15 work order 128). Owner: infra-engineer.
# Sourced after common.sh, never executed; no AWS call, so scripts/tests/test-x2-gate-lib.sh
# exercises it offline on synthetic `terraform show -json` plans.
#
# X2 plans cleanup_mode=true with the deployment's variable files. That plan may only lift
# protections, so the gate refuses (cleanup.sh exit 80, nothing applied) every resource change
# whose actions contain "delete", with ONE tolerated exception:
#   a replacement (actions exactly ["delete","create"] or ["create","delete"]) of a managed
#   aws_ecs_task_definition that is not a deposed object.
# Why the exception: a re-plan of an unchanged stack can still replace every task definition,
# because ECS returns defaults the configuration omits (an empty linuxParameters.capabilities.add,
# systemControls, volumesFrom and, for tasks without ports, portMappings; hostPort equal to the
# container port under awsvpc) and the provider compares container_definitions as JSON, which
# forces a replacement (ECS normalization drift; observed in the cleanup of 2026-11-27, nine task
# definitions with no image, command, environment, CPU or memory change). A task definition holds
# no data, its old revision stays registered (skip_destroy = true in infra/terraform/compute.tf,
# so the "delete" half only drops it from the state), and X3 removes it from the state anyway.
# Still refused: any delete-only action (["delete"], of any type, a task definition and a deposed
# object included: it means the variable files differ from the deployed ones, for example a tier
# that another var file enabled), and any replacement or delete of every other resource type.

# sc_x2_classify: reads `terraform show -json` of the cleanup-mode plan on stdin and prints one
# line per resource change whose actions contain "delete":
#   tolerate <address> <actions joined by "/">   (a task definition replacement, see above)
#   refuse <address> <actions joined by "/">     (everything else)
# Nothing is printed for creates, updates, reads and no-ops. Fails closed (non-zero, so the caller
# refuses) when stdin is empty (for example `terraform show` exiting 0 with no output), holds more
# than one JSON value, is not a JSON object, has no string format_version (every plan rendered by
# `terraform show -json` has one), or has a resource_changes that is present but not an array.
# Only an entry whose mode is exactly "managed" can be tolerated; a missing or null mode is
# refused.
sc_x2_classify() {
  jq -nr '
    input as $plan
    | if ([inputs] | length) > 0 then error("more than one JSON value on input") else $plan end
    | if type != "object" then error("the plan is not a JSON object") else . end
    | if (.format_version | type) != "string" then error("the plan has no format_version string") else . end
    | if (.resource_changes // []) | type != "array" then error("resource_changes is not an array") else . end
    | (.resource_changes // [])[]
    | select((.change.actions // []) | index("delete"))
    | (.change.actions) as $a
    | (if .mode == "managed"
          and .type == "aws_ecs_task_definition"
          and .deposed == null
          and ($a == ["delete", "create"] or $a == ["create", "delete"])
        then "tolerate" else "refuse" end)
      + " \(.address) \($a | join("/"))"'
}

# sc_x2_select <tolerate|refuse> <sc_x2_classify output>: the "<address> <actions>" lines of that
# kind, in plan order, without the prefix (empty when there are none).
sc_x2_select() {
  local kind="$1" classified="$2"
  [[ "$kind" == "tolerate" || "$kind" == "refuse" ]] || sc_die 2 "sc_x2_select: unknown kind '${kind}'"
  awk -v k="$kind" '$1 == k { sub(/^[^ ]+ /, ""); print }' <<<"$classified"
}

#!/usr/bin/env bash
# EMR bootstrap action: install one ScholarChain release on every node. Owner: infra-engineer.
#
# Arguments (set by the Step Functions RunJobFlow parameters or aws_emr_cluster.standing):
#   $1  artifacts bucket
#   $2  code version: 40-hex Git SHA of the release (job jars under releases/<sha>/)
#   $3  configuration object key (config/<env>/<sha256>/scholarchain-config.yaml, written by
#       Terraform from infra/config/scholarchain-config-<env>.yaml; the sha256 of the downloaded
#       file must equal the key's <sha256> segment)
#   $4  pipeline environment object key (emr/env/pipeline.env, rendered by Terraform; non-secret)
#
# Installs:
#   /opt/scholarchain/lib/{hadoop,entity-resolution,spark-analytics}.jar  (SHA-256 verified)
#   /opt/scholarchain/bin/scholarchain-stage.sh
#   /etc/scholarchain/{scholarchain-config.yaml,pipeline.env,code-version,config-sha256}
#
# Exit codes: 0 installed; 2 bad arguments; 3 download failed; 4 checksum mismatch (job jars or
# configuration).
set -euo pipefail
IFS=$'\n\t'

step() { printf '==> [scholarchain-bootstrap] %s\n' "$*"; }
die() {
  local code="$1"
  shift
  printf 'ERROR [scholarchain-bootstrap] %s\n' "$*" >&2
  exit "$code"
}

[[ $# -eq 4 ]] || die 2 "expected 4 arguments: bucket code-version config-key env-key"
bucket="$1"
code_version="$2"
config_key="$3"
env_key="$4"

[[ "$bucket" =~ ^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$ ]] || die 2 "invalid bucket name"
[[ "$code_version" =~ ^[0-9a-f]{40}$ ]] || die 2 "code version must be a 40-hex Git SHA"
[[ "$config_key" =~ ^config/[a-z][a-z0-9-]{1,11}/([0-9a-f]{64})/scholarchain-config\.yaml$ ]] || die 2 "invalid configuration key"
config_sha256="${BASH_REMATCH[1]}"
[[ "$env_key" =~ ^emr/env/[A-Za-z0-9._-]+$ ]] || die 2 "invalid environment key"

# Idempotent download with bounded retries.
fetch() {
  local src="$1" dst="$2" attempt
  for attempt in 1 2 3; do
    if timeout 300 aws s3 cp --only-show-errors "$src" "$dst"; then
      return 0
    fi
    step "retry ${attempt}/3: $src"
    sleep $((attempt * 5))
  done
  die 3 "download failed: $src"
}

work="$(mktemp -d /tmp/scholarchain-bootstrap.XXXXXX)"
trap 'rm -rf "$work"' EXIT

step "release ${code_version}"
release="s3://${bucket}/releases/${code_version}"
fetch "${release}/SHA256SUMS" "$work/SHA256SUMS"
for jar in hadoop.jar entity-resolution.jar spark-analytics.jar; do
  fetch "${release}/${jar}" "$work/${jar}"
done

step "verify checksums"
(cd "$work" && sha256sum --check --strict --quiet SHA256SUMS) || die 4 "job jar checksum mismatch"

fetch "s3://${bucket}/${config_key}" "$work/scholarchain-config.yaml"
step "verify configuration checksum"
[[ "$(sha256sum "$work/scholarchain-config.yaml" | cut -d' ' -f1)" == "$config_sha256" ]] ||
  die 4 "configuration checksum differs from its key ${config_key}"
fetch "s3://${bucket}/${env_key}" "$work/pipeline.env"

step "read stage script key from the pipeline environment"
stage_key="$(sed -n "s/^export SCHOLARCHAIN_EMR_STAGE_SCRIPT_KEY='\(.*\)'$/\1/p" "$work/pipeline.env")"
[[ "$stage_key" =~ ^emr/steps/[A-Za-z0-9._-]+\.sh$ ]] || die 2 "pipeline environment has no valid stage script key"
fetch "s3://${bucket}/${stage_key}" "$work/scholarchain-stage.sh"

step "install"
sudo install -d -m 0755 /opt/scholarchain/bin /opt/scholarchain/lib /etc/scholarchain
for jar in hadoop.jar entity-resolution.jar spark-analytics.jar; do
  sudo install -m 0644 "$work/${jar}" "/opt/scholarchain/lib/${jar}"
done
sudo install -m 0755 "$work/scholarchain-stage.sh" /opt/scholarchain/bin/scholarchain-stage.sh
sudo install -m 0644 "$work/scholarchain-config.yaml" /etc/scholarchain/scholarchain-config.yaml
sudo install -m 0644 "$work/pipeline.env" /etc/scholarchain/pipeline.env
printf '%s\n' "$code_version" | sudo tee /etc/scholarchain/code-version >/dev/null
printf '%s\n' "$config_sha256" | sudo tee /etc/scholarchain/config-sha256 >/dev/null

step "installed release ${code_version}"

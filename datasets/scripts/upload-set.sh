#!/usr/bin/env bash
# Raw-zone upload manifest, upload commands (printed only) and read-only post-upload check for
# subset-v2. Owner: dataset-engineer.
#
# This script never uploads, deletes or overwrites anything, and has no option that would. The
# upload is a manual step of the human with the deployment principal (datasets/README.md,
# "subset-v2 runbook"); a scripted upload would belong to infra-engineer under scripts/. No bucket
# name, account or profile is embedded or written: the bucket comes only from the environment
# variable SCHOLARCHAIN_RAW_BUCKET, and credentials only from the caller's session.
#
# Modes (one is required):
#   --manifest       no network. For every upload/<dataset>/snapshot_date=<d>/<label>/ prefix of the
#                    workdir: writes meta/SHA256SUMS (sha256sum -c compatible, every object of the
#                    prefix except itself), work/upload-manifest.tsv (key, bytes, sha256 of every
#                    object) and return/subset-v2/raw-zone-upload.yaml (per prefix: objects, bytes,
#                    SHA-256 of the SHA256SUMS file; the object list inline when a prefix has at most
#                    200 objects).
#   --print-upload   no network. Prints, for the human to review and run with the deployment
#                    principal, one `aws s3 cp --recursive` command per subset-v2 prefix (first with
#                    --dryrun), with the bucket written as ${SCHOLARCHAIN_RAW_BUCKET}. Executes nothing.
#   --check          read-only post-upload check. DRY RUN by default: prints the read-only requests it
#                    would make and exits without calling AWS. With --execute (and SCHOLARCHAIN_RAW_BUCKET
#                    set) it makes them with the session's credentials: per prefix one
#                    `aws s3api list-objects-v2` (key and size of every object, paginated by the CLI) and
#                    `aws s3api head-object` on every object of a prefix with at most 50 objects, else on
#                    20 objects chosen by SHA-256 of the key; plus head-object on the pinned DTD. Checks
#                    counts, sizes, no unexpected keys under the prefix, and ServerSideEncryption aws:kms.
#                    Writes return/subset-v2/raw-zone-check.yaml (no bucket name, account, ARN or key ID)
#                    and exits 1 on any mismatch.
#
# Options: --workdir DIR (default ${SCHOLARCHAIN_DATASET_CACHE}/subset-v2), --execute (only with --check)

SC_DATASET=upload-set
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

MODE=""
WORKDIR=""
EXECUTE=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --manifest) MODE=manifest ;;
    --print-upload) MODE=print-upload ;;
    --check) MODE=check ;;
    --execute) EXECUTE=1 ;;
    --workdir) WORKDIR="$2"; shift ;;
    -h|--help) sed -n '2,31p' "$0"; exit 0 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
  shift
done
[[ -n "$MODE" ]] || sc_die "choose --manifest, --print-upload or --check"
[[ "$EXECUTE" == "0" || "$MODE" == "check" ]] || sc_die "--execute applies only to --check (the read-only check)"
sc_require_cmd python3
WD="$(sc_subset_workdir "$WORKDIR")"
RESP="${WD}/work/raw-zone-check"
PLAN="${RESP}/plan.tsv"

make_plan() {
  [[ -s "${WD}/return/subset-v2/raw-zone-upload.yaml" ]] || sc_die "run upload-set.sh --manifest first"
  mkdir -p "$RESP"
  "${SC_ACQ[@]}" raw-zone-plan --workdir "$WD" > "$PLAN"
}

# The printed commands carry ${SCHOLARCHAIN_RAW_BUCKET} literally, never its value.
# shellcheck disable=SC2016
case "$MODE" in
  manifest)
    "${SC_ACQ[@]}" upload-manifest --workdir "$WD"
    ;;
  print-upload)
    make_plan
    printf '# Upload commands for the human (deployment principal; SSE-KMS by bucket default). Nothing was run.\n'
    printf '# Review each with --dryrun first, then run it without --dryrun. Each creates keys only under its subset-v2 prefix.\n'
    while IFS=$'\t' read -r kind target _; do
      [[ "$kind" == "list" ]] || continue
      printf 'aws s3 cp --recursive --only-show-errors --dryrun "%s/upload/%s" "s3://${SCHOLARCHAIN_RAW_BUCKET}/%s"\n' "$WD" "$target" "$target"
    done < "$PLAN"
    printf '# Then check (read-only): SCHOLARCHAIN_RAW_BUCKET=<bucket> datasets/scripts/upload-set.sh --check --execute\n'
    ;;
  check)
    make_plan
    nlist="$(grep -c "^list" "$PLAN" || true)"; nhead="$(grep -c "^head" "$PLAN" || true)"
    if [[ "$EXECUTE" != "1" ]]; then
      sc_log "DRY RUN: would make ${nlist} s3api list-objects-v2 and ${nhead} s3api head-object read-only requests:"
      while IFS=$'\t' read -r kind target _; do
        case "$kind" in
          list) printf 'aws s3api list-objects-v2 --bucket "${SCHOLARCHAIN_RAW_BUCKET}" --prefix "%s"\n' "$target" ;;
          head) printf 'aws s3api head-object --bucket "${SCHOLARCHAIN_RAW_BUCKET}" --key "%s"\n' "$target" ;;
        esac
      done < "$PLAN"
      sc_log "nothing was called; re-run with --check --execute (and SCHOLARCHAIN_RAW_BUCKET set) after the upload"
      exit 0
    fi
    [[ -n "${SCHOLARCHAIN_RAW_BUCKET:-}" ]] || sc_die "set SCHOLARCHAIN_RAW_BUCKET to the raw-zone bucket name"
    sc_require_cmd aws
    find "$RESP" -maxdepth 1 -type f -name '*.json' -delete
    n=0
    while IFS=$'\t' read -r -u 3 kind target fname; do
      case "$kind" in
        list)
          AWS_PAGER="" aws s3api list-objects-v2 --bucket "$SCHOLARCHAIN_RAW_BUCKET" --prefix "$target" \
            --query 'Contents[].{Key:Key,Size:Size}' --output json < /dev/null > "${RESP}/${fname}" ||
            printf '{"__error__": true}\n' > "${RESP}/${fname}"
          ;;
        head)
          AWS_PAGER="" aws s3api head-object --bucket "$SCHOLARCHAIN_RAW_BUCKET" --key "$target" \
            --output json < /dev/null > "${RESP}/${fname}" 2> /dev/null ||
            printf '{"__error__": true}\n' > "${RESP}/${fname}"
          ;;
        *) sc_die "unexpected plan line: ${kind}" ;;
      esac
      n=$((n + 1))
    done 3< "$PLAN"
    sc_log "${n} read-only requests made"
    "${SC_ACQ[@]}" raw-zone-compare --workdir "$WD" --plan "$PLAN" --responses "$RESP"
    ;;
esac

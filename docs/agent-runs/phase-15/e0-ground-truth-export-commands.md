# Phase 15: e0-fused-retrieval ground-truth export commands (for the human, broader role)

From experiment-engineer, work order 118 parts A and B (agent-reports 131 and 133), consolidated by the orchestrator on 2026-11-26.

**Revision 2:** five datasets instead of three. graph-nodes and graph-edges carry institution names and AFFILIATED_WITH, AUTHORED and HAS_TOPIC edges for the institution and topic labels. Provenance is written by the committed `experiments/tools/inputs_provenance.py` instead of an inline script.

- **Experiment:** `e0-fused-retrieval`, kind `query-set`.
- **Source:** the p15-10k-07 Spark load exports.
- **KMS:** the graph bucket is SSE-KMS with the data key, so `aws s3 cp` needs kms:Decrypt through the broader role. If it fails with a KMS AccessDenied, stop and report it; do not change any policy.
- **Every command is read-only on AWS.** Each download is checked against the export's own `_manifest.json` (sha256 and bytes). The provenance tool exits with a MISMATCH message if anything differs.

```bash
# 0. Setup (your broader profile), from the repo root
export AWS_PROFILE=<your-broader-profile> AWS_REGION=us-east-1
EXP=experiments/e0-fused-retrieval
B=scholarchain-course-graph-577638354140
P=graph/spark-graph-analytics/run=run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576/load-exports
DS="researcher-metrics coauthor-edges semantic-summaries graph-nodes graph-edges"

# 1. List and size
aws s3 ls "s3://$B/$P/_manifest.json"
for d in $DS; do echo "== $d"; aws s3 ls --recursive --summarize "s3://$B/$P/$d/"; done
```

**Choose the download location from the step 1 output.** Add up the five "Total Size" lines.
- **50 MiB (52,428,800 bytes) or less:**
  ```bash
  DEST=$EXP/inputs; KIND=in-repo
  ```
- **More than 50 MiB:** a filtered extract is then committed by experiment-engineer.
  ```bash
  DEST=$HOME/scholarchain-scratch/e0-fused-retrieval/inputs; KIND=scratch-outside-repo
  ```

```bash
# 2. Download (writes local files only)
mkdir -p "$EXP/inputs" "$DEST"
T0=$(date -u +%Y-%m-%dT%H:%M:%SZ)
aws s3 cp --only-show-errors "s3://$B/$P/_manifest.json" "$EXP/inputs/_manifest.json"
for d in $DS; do aws s3 cp --recursive --only-show-errors --exclude '_temporary/*' "s3://$B/$P/$d/" "$DEST/$d/"; done
T1=$(date -u +%Y-%m-%dT%H:%M:%SZ)

# 3a. SHA256SUMS
{ (cd "$EXP/inputs" && sha256sum _manifest.json); (cd "$DEST" && find $DS -type f -name 'part-*.jsonl.gz' | LC_ALL=C sort | xargs sha256sum); } > "$EXP/inputs/SHA256SUMS"

# 3b. ETag, VersionId, size, LastModified per object (read-only head-object)
for k in "$P/_manifest.json" $(cd "$DEST" && find $DS -type f -name 'part-*.jsonl.gz' | LC_ALL=C sort | sed "s#^#$P/#"); do
  printf '%s\t%s\n' "$k" "$(aws s3api head-object --bucket "$B" --key "$k" --query '[ETag,VersionId,ContentLength,LastModified]' --output text)"
done > "$EXP/inputs/s3-head-objects.tsv"

# 3c. Principal name only, then provenance.json (MISMATCH means the download is incomplete: redo steps 2-3)
PRINCIPAL=$(aws sts get-caller-identity --query Arn --output text | cut -d/ -f2)
echo "principal name: $PRINCIPAL"
python3 -I experiments/tools/inputs_provenance.py --exp-dir "$EXP" --kind "$KIND" --bucket "$B" --prefix "$P" \
  --principal "$PRINCIPAL" --started "$T0" --ended "$T1" --aws-cli "$(aws --version 2>&1)" --datasets $DS
```

**Check the printed principal name** before committing. It should be just your role or user name.

```bash
# 4. Commit, before the manifest and the approval record.
# Case in-repo:
git add experiments/e0-fused-retrieval/inputs/
# Case scratch-outside-repo (the full .gz files stay outside the repo):
git add experiments/e0-fused-retrieval/inputs/_manifest.json experiments/e0-fused-retrieval/inputs/SHA256SUMS experiments/e0-fused-retrieval/inputs/s3-head-objects.tsv experiments/e0-fused-retrieval/inputs/provenance.json
git commit -m "phase-15: e0-fused-retrieval ground-truth inputs (p15-10k-07 load exports, 5 datasets; human export per decision-20)"
```

Then tell the orchestrator the five sizes from step 1 and the KIND you used.

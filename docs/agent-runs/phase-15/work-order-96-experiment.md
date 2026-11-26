# Phase 15 work order 96: experiment-engineer, derive.py flags empty or unparseable raw files (agent-report-115 follow-up)

Issued by the orchestrator on 2026-11-26 after agent-report-116.

## Change (experiments/tools/derive.py and test_derive.py only)
1. **Empty or unparseable raw files:** any raw file listed in run-record.json that is empty (0 bytes) or that does not parse as the expected JSON is listed under "Collection errors" in summary.md and collection_errors.csv, with its name and the reason. The case seen is r1's 0-byte emr-instance-groups.json. Values derived from it stay empty, never 0.
2. **Source key:** emr-instance-groups.json now carries an extra `Source` key (`{"file":"emr-cluster.json","field":"Cluster.InstanceGroups"}`) from infra-engineer's fix (agent-report-116; scripts/lib/experiment.sh sc_experiment_emr_instance_groups). Confirm derive still reads it correctly and treats it as a normal document, not an error document. Optionally show the source in the A/B summary.
3. Add tests that fail without the change: a 0-byte raw file, an unparseable raw file, and the new instance-groups shape with `Source`.

## Constraints
- **Do not modify any raw file.** The r1 raw directory is immutable.
- **Do not overwrite the r1 derived directory.** It was produced by derive v10 and is committed evidence of that version. To check the new behaviour on r1, derive into the session scratchpad and report the difference.
- Bump the generator version (v10 → v11), and add a README section in the style of the earlier "derive.py vN" sections.
- scripts/** is infra-engineer's and was just changed; do not touch it.
- No AWS, no gated scripts, no commit.
- Run `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` and report its output.
- Report `git diff HEAD -- experiments | sha256sum`, excluding nothing; the untracked r1 raw and derived directories are not in a git diff.

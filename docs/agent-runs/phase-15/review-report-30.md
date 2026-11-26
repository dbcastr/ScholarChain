# Phase 15 review report 30: code-reviewer, the experiments refresh (work order 87; APPROVE, 4 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.
- **Scope:** the experiments/** diff from work order 86 against HEAD b90f754. The reviewer confirmed the hash, fd50d0ed3e763cc18b364124206fb2215b0f221f2d17c09835abe39998430c20.

VERDICT: APPROVE

## Verified
- **derive.py v10:**
  - The PIPELINE EXECUTION line (derive.py:2166-2173) reads the execution status and is absent on SUCCEEDED.
  - An absent embedding-model series gives `[]`/None/None, never 0 (derive.py:1524-1534). metrics.sh:104-110 and :156 match the derive keys, and deploys 8 and 12 run provider voyage.
  - burstProjection: only the rule text changed. The reviewer redid the arithmetic: 26.74 GiB INSUFFICIENT at 12 GiB, and an export of 5,325,410 > 2,500,000.
  - Output stays byte-identical, and the raw-tree refusal is intact.
  - The new tests bite (exact text, position and null assertions).
- **Manifest notes:** every checked fact matches the p15-10k-05 and p15-10k-07 run manifests and reports, the deploy 8 and 12 outputs, course.tfvars, the config, decision-14 and the cited Scala lines. The proposed sha256 values match.
- **C on a FAILED source run:** accepted. The runner refuses only RUNNING executions (run-experiment.sh:258-271, :567), and v10 reports the failed status.
- **Readiness:** confirmed. Deploy 12 binds p14-sample-08 runs. Metrics, rankings and the RunLedger are read by graphRunId; names by erRunId (CollaborationWorkflow.scala:1120, StorageComponents.scala:115); vectors by modelVersion only; Neptune has no run filter. Rebinding the two variables is sufficient in code.
- **Schema:** notes are at most 2,000 characters, with no forbidden characters and no URLs. Bounds are unchanged.
- **Ownership:** clean.

## Findings (all minor, routed to experiment-engineer)
1. README.md:1055-1060: the "Budget" section still says no runnable experiment needs the rebind, which contradicts the readiness finding and the D preconditions.
2. README.md:178-181: approval records are told to use `git_sha: <commit E>`. After the first run's evidence is committed, later records pinned to E are refused (common.sh:78-83, 189-196). git_sha should be the current HEAD at approval time.
3. README.md:82-83: citing ResearcherResolver.scala:238 is imprecise. The bound-run evidence is CollaborationWorkflow.scala:1120. The conclusion stands.
4. README.md:18 says manifests hold "no command, path or URL", but all notes hold repository paths and a derive command. The enforced schema (lib/experiment.sh:113-116) forbids only URLs, backquotes, `$(` and backslashes.

## Risks
- G1, the experiment-operator role's KMS access for DescribeExecution, is UNVERIFIED. A and C need it.
- C's data start expiring about 2026-12-10 04:36Z, so the 2026-12-09 deadline is right.
- G3's justification is stale under Voyage.

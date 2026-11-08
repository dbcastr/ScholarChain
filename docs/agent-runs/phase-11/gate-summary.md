# Phase 11 gate summary (assembled by the orchestrator for the human gate)

This is not the human gate record. The human architect writes `human-gate.md` and `commit.txt`. Nothing in Phase 11 has been committed.

## Phase gate status (spec Phase 11)

| Gate condition | Status | Evidence |
|---|---|---|
| No critical or major verified finding remains in the production diff | Met | review-report-03: the production diff was approved and has not changed since. Datasets: R2-4 closed in review-report-05, N10 closed in review-report-06 |
| No critical or major verified finding remains in the constitutional hook diff | Met only as far as the agreed bounded process goes | review-report-06's N11–N16 and the rm `..` finding were micro-fixed in R7 (agent-report-22). Per the human decision in repair-26 there was no re-review. The residuals listed below are accepted only by ratification |
| Every production behaviour has a relevant test | Met | review-report-02 and review-report-03 phase-gate sections; test-report-02 |
| All tests pass under their declared profiles | Met | Last `sbt check` exit 0 (agent-report-20): core 380, core2_13 380, ER 140, storage 399 (2 ignored), rag 274 (3 ignored), services 196, hadoop 101, sparkAdversarialTests 15, sparkAnalytics 137, adversarialTests 285, contractTests 5. validate-datasets OK. test-hooks 527/0 and validator PASS (orchestrator rerun) |
| No reviewer wrote production code | Met | Every code-reviewer report lists FILES CREATED/MODIFIED: none |
| Repair records identify owners and rerun evidence | Met | repair-01 … repair-26, agent-report-01 … agent-report-22, review-report (01) … review-report-06, test-report, test-report-02 |

## Findings and outcome

| Finding | Owner | Outcome |
|---|---|---|
| F1: oversize teams silently excluded from edge measures | domain → storage → rag → spark | Closed. Full researcher-metrics-v2 chain |
| F2: unresolved ER links reported as confidence 1.0 | entity-resolution-engineer | Closed |
| F3–F6: hooks (reviewer write fence, formatter safety, Stop gate, sed) | factory-engineer | F3: the reviewer fence is closed (review-report-04/05). F4–F6: closed |
| F7: range downloads had no byte cap | dataset-engineer | Closed. Two related gaps were also fixed |
| D1, D2, D3, B1 | storage, ER, domain, build | Closed |
| R2-2: rag exactness taken from uncited evidence | rag-engineer | Closed |
| R2-1, R3-1, R4-*, N1–N16, rm `..`: guard bypass classes | factory-engineer | Fixed through R7. Section 7 is documented as best-effort |
| R2-4: OpenAlex `aws s3 sync` was not bounded to the manifest | dataset-engineer | Closed (manifest-only ranged transfer) |

## Human decisions already made in this session

1. Hooks F3–F6: "Prepare diff now".
2. f920af1: "Disclose only".
3. F1 runtime: "Full v2 chain now".
4. Do not commit during the phase.
5. Hook diff after review-report-04: "One last bounded round".
6. R2-3, ER policy label: "Accept and record". `er-policy-v2` covers the confidence cap.
7. R2-4: "Fix now".
8. GET /v1/explain: "Keep status only". It is an audit view; responses that carry an answer include the uncertainty label.
9. After review-report-05: "Small fix set + docs, then gate".
10. N10: "Fix wording now".
11. After review-report-06: "Micro-fix, no new review".

## Residuals the human accepts by ratifying (docs/agents.md §7)

1. Section 7's first-word checks (AWS inspection-only, recursive rm, the subagent git gate) are best-effort. Command-string interpreters (perl -e, python -c, node -e, awk system(), watch, parallel, su -c, chroot, busybox, …) can get around them. The settings permission prompt is the boundary.
2. Agent-authored code run through allow-listed `sbt` commands and `./scripts/check.sh`. Only code review covers it; neither the guard nor the prompt does.
3. Script files and Makefiles. Their contents are never visible to the guard.
4. Repository-local git config (`git config`, `-C` or `--git-dir` pointed at agent-written config).
5. The value of `core.pager` is a shell string. It is screened, not parsed.
6. A whole denylist-family argument held in a standalone variable (`terraform $sub`, `git push $ref`).
7. Shell function bodies built dynamically.
8. Disclosed by R7 and not fixed:
   - `coproc NAME` followed by `while`, `until` or `if`;
   - a standalone `GIT_*=` assignment segment before git, which matters only if the variable is already exported.
9. The documented over-blocks, all of which fail closed:
   - prefix-glued braces;
   - non-trivial `$'…'` escapes;
   - unknown wrapper options;
   - unlisted long git global options written without `=`, including search patterns such as `rg -n git --hidden`;
   - shell `-c` followed by options;
   - rm targets containing `..`;
   - a dynamic command word in a loop body;
   - `git --exec-path`.
10. UNVERIFIED: whether Claude Code raises the permission prompt for subagent Bash calls that match no allow rule, and how its prefix matching treats compound commands. The prompt is the expected backstop for items 1 and 4–8, but this has not been proven.

## Other items for the gate record

- **Hooks are already live.** The hook diff is on disk and active, even though it is not ratified. After ratifying (or reverting), restart the session.
- **The guard `.key` false positive remains.** Agents use the Edit tool as a workaround.
- **Recommended later work orders:**
  - CoreJson null and string strictness, outside ResearcherMetrics (domain-engineer);
  - U2, the Neptune path-expansion load test (storage-engineer);
  - the AMBIGUOUS gold items cand-0d874862, cand-3d4e6ec5, cand-42d2e367, cand-9fb2ef3e and cand-dff0e016, for the human to label;
  - the Test classpaths carry scala-library 2.13.18 versus 2.13.17 (build-engineer or dependency-updater);
  - at full DBLP scale, COMPONENT scope may weaken most structural answers;
  - the clustersWithInternalConflict symmetry invariant has not been verified;
  - Spark `metricVersion` stays `graph-metrics-v1`;
  - the fetch-openalex.sh log string still says "cap";
  - the OpenAlex `--full` download is now serial and so slower;
  - the aws-api MCP server is deprecated; a migration guide is at https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md (`.mcp.json`, factory-engineer).
- **f920af1** is recorded as a process disclosure ("Disclose only").

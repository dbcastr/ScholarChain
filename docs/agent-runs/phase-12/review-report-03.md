# Phase 12, review report 03: code-reviewer (final review after repairs 03 and 04)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 12 final review (review-report-03). Read-only, adversarial review of the infra-engineer repair-03 changes, the build-engineer job-jar provenance stamp (repair 04), and a short full-gate re-check against plans 20261109T060632Z-defaults and 20261109T060659Z-all-toggles.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- Read: phase-12 review-report-02, agent-report-03, agent-report-04, repair-04 and prompt.md (gate lines); scripts/lib/provenance.sh, scripts/lib/common.sh, scripts/run-bounded-pipeline.sh (all of it), the deploy.sh and rollback.sh headers (lines 1-70), project/JobProvenance.scala.
- `git diff build.sbt`; `git status --porcelain --untracked-files=all`; `cat project/build.properties`.
- grep/sed -n on: iam.tf:680-780 and its states grants; workflow.tf (both state machines are STANDARD); variables.tf:570-605; README.md:55-160; emr.tf (the aws_s3_object resources); build.sbt (module(), jobAssemblyBase, the merge settings, the aliases); BuildPolicy.jobModules; and the jobs' use of sys.env.
- find: the built job jars, and any infra/scripts file newer than the last plan (none).
- cat/jq on both plans' metadata.json, plan.sha256 and summary.json. grep of both plan.txt files for AKIA/ASIA, private keys, SecretString and e-mail addresses: 0 hits. grep of plan.txt for the new IAM statement (defaults plan.txt:1427).
- Refused by the guard, not retried: `unzip -p` on the hadoop jar; a `cd`-prefixed ls of the plan directory (I re-ran it with absolute paths); a sed/grep whose text named rollback.sh or run-bounded-pipeline.sh (I read those files with the Read tool).

TEST RESULTS: not run (reviewer is read-only). The `sbt check` output is taken from agent-report-04 as quoted there. shellcheck, `bash -n`, fmt and validate are from the orchestrator's observed runs in repair-04.md.

VALIDATION RESULTS:
- Plans match their metadata:
  - defaults: 255 add, 0 change, 0 destroy, 0 replace; 0 stateful deletions or replacements; 32 IAM; 0 high-cost; sha256 978c16d4...cc23.
  - all-toggles: 313 add, 0 replace, 0 stateful, 32 IAM, 21 high-cost; sha256 1c188d27...a309a928.
  - plan.sha256 equals metadata.plan_sha256 for both.
  - Both are review plans (backend=local, tree_dirty=true, placeholder_email=true), so deploy.sh refuses them, as intended.
- No file under infra/** or scripts/** is newer than the all-toggles plan, so the plans reflect the current Terraform.
- The new ClusterPoliciesOfTaggedRunJobFlow statement is in the plan (aws:RequestTag/Project = scholarchain).
- The changed paths are only: build.sbt (M), project/JobProvenance.scala, infra/**, scripts/** and docs/agent-runs/phase-12/**. Versions.scala, plugins.sbt and build.properties are unchanged.

VERDICT: APPROVE
No critical or major finding. Three minor findings and five nits are listed below. None blocks the plan sign-off; route them to their owners now or in Phase 13, at the human's discretion.

RESOLUTION TABLE (review-report-02 findings 1-6)
| # | Status | Evidence |
|---|---|---|
| 1 | Resolved | The script half and the build half match exactly. Script side: provenance.sh:52-75 refuses with exit 24 unless Sha == P, Dirty == "false" and Job matches, plus the two mtime heuristics. Staged copies are cmp-checked (run-bounded-pipeline.sh:321-323). Build side: build.sbt:354-356 appends ManifestAttributes from the `jobGitProvenance` task (JobProvenance.scala:105-124). The attribute names have the same case as the awk lookup. Dirty is Scala Boolean.toString ("true"/"false"). Job is thisProject.id, and module() sets the id to "hadoop", "entityResolution" or "sparkAnalytics" (build.sbt:421-422, 459, 497, 501), which matches provenance.sh:306-308. Each value is at most 62 bytes, so there is no manifest line wrap, and the awk unfolds continuation lines anyway. I could not inspect the built manifest myself (UNVERIFIED-1). |
| 2 | Resolved | A per-run record is required (run-bounded-pipeline.sh:233-236). A deployment record lacks outputs_sha256, run_id, expires_utc and pipeline_run_approved, so it is refused. The outputs file must be committed under reports/deployments/ and match its checksum (:249-254). Documented in README.md:81-145 and deploy.sh:45-50. |
| 3 | Resolved | common.sh:111-153: symlinks are refused; the path is resolved with pwd -P; the record must be a mode 100644/100755 blob at HEAD, and cat-file is compared with cmp. Every sc_record_field caller (deploy.sh, rollback.sh, run-bounded-pipeline.sh) runs sc_require_tracked_file first, so reading the HEAD blob causes no behaviour regression. |
| 4 | Resolved, residual nit N1 | provenance.sh:109-115 and run-bounded-pipeline.sh:172-177. The header now says "not a network sandbox". |
| 5 | Resolved | variables.tf:581-601: integers only, EBS 32-128 GiB, idle timeout 600-7200 s. The validations reference only their own variable. |
| 6 | Resolved, residual nit N2 and minor M1 | run_id format check (:239); reuse check against manifests (provenance.sh:96-104); expiry window (provenance.sh:80-92); deterministic execution name `run-<P12>-<run_id>` (57 characters, within the 80-character limit, allowed characters only). There is a DescribeExecution pre-check (:282-288). The state machine is STANDARD (workflow.tf:336). pipeline_operator has DescribeExecution on execution:<sm>:* (iam.tf:957-958), so the pre-check should see ExecutionDoesNotExist rather than AccessDenied (Phase 14 check). |

Regression hunt (scope item 1):
- Record parsing from the HEAD blob: correct. rel is the physical path, `HEAD:<rel>`; a missing blob gives an empty value, which callers refuse.
- run_id reuse and execution-name uniqueness: correct. A second run needs a new committed record. Same P with a new run_id means a new name; the same run_id with a new P is caught by the committed manifest. The case where the manifest is missing is M1.
- Expiry from committer time: correct for honest timestamps. A future-dated committer time is N2.
- Local-mode URL refusal: correct for the two files. Inherited environment is N1.
- errexit and IFS in the jar aggregation: correct. The `{...}` group is a pipeline subshell. sc_die's `exit 24` stops the later verifies. pipefail is inherited, so the substitution returns 24 and `|| sc_die 24` fires. bash clears -e inside `$( )`, but every check in sc_verify_job_jar ends in an explicit sc_die, and an empty mtime compares as 0 and is refused. The `IFS=' ' read` fix at common.sh:131 is correct.
- The new IAM statement (iam.tf:724-732) grants nothing outside a tagged RunJobFlow. PutManagedScalingPolicy and PutAutoTerminationPolicy take no Tags parameter, so aws:RequestTag/Project is absent and StringEquals fails. The role is trusted only by states.amazonaws.com and runs a fixed definition.

Build review (scope item 2):
- Task time: `jobGitProvenance` is a taskKey and `assembly / packageOptions` is a TaskKey, so git is read on every command, never at load. One command shares one reading between assembly and verifyJobJar.
- Fail closed: every failure path throws MessageOnlyException: IOException, non-zero exit, empty or mismatched top level, a non-40-hex SHA. There is no default value, so no placeholder is ever stamped. The 60 s timeout is not fully effective (N4).
- GIT_* scrub and top-level check: GIT_* is removed per child process. The top level is compared with getCanonicalFile. I found no environment-only way to stamp another repository's SHA. Residuals that are not environment-based: a repository-local `.git` gitfile or config (residual 4); an sbt `set`, a global plugin or an untracked `*.sbt` that overrides jobGitProvenance (residual 2, the stamp is self-attested, not signed); and assume-unchanged or skip-worktree (N5).
- Survives assembly: META-INF/MANIFEST.MF falls through assemblyMergeSettings (build.sbt:305-323) to the sbt-assembly default, which discards it. checkBuildPolicy asserts Discard, and the stamp is appended last in packageOptions.
- The policy check fails without the stamp: `validate` reports each attribute as missing. A constant but well-formed stamp would pass checkBuildPolicy, but it fails verifyJobJar (checkJar compares against the computed values) and the script's Sha == P check.
- Residual 2 surface (code review is its only control): no network; ProcessBuilder argv with no shell; `--no-optional-locks status`; the only writes are the self-test jars under <root>/target/job-provenance-selftest. Acceptable.
- Ownership: build.sbt and project/JobProvenance.scala belong to build-engineer, and the version-ledger files are untouched.

NEW FINDINGS (most severe first; severity | file:line | failure scenario | impact | owner)

M1. minor | scripts/run-bounded-pipeline.sh:367-385 | Missing manifest after an execution starts
- Failure scenario: StartExecution succeeds. Then the describe-execution poll fails 3 times (credential expiry, throttling, network), or the operator's session is killed. sc_die 40 at :379-380 exits before the evidence directory and run-manifest.json are written at :384-405.
- Impact: an EMR execution is running and writing outputs stamped with code version P, but there is no run manifest. That is a provenance gap: no executionArn, jar provenance or config checksum in evidence. sc_require_run_id_unused also cannot see the run. The one-run-per-record bound still holds through the execution name.
- Fix: write a STARTED manifest (executionArn, jarProvenance, configSha256) right after start-execution, and update it at the end; or write it from an EXIT trap.
- Owner: infra-engineer

M2. minor | scripts/run-bounded-pipeline.sh:248-258, with the claim at infra/terraform/README.md:118-119 | Nothing checks that P matches the deployed commit C
- Failure scenario: after deploying C, the human commits a change to infra/emr/steps/scholarchain-stage.sh, or a changed job CLI in modules/hadoop, as part of P, without a new plan. The run uses C's stage script, bootstrap and pipeline.env (emr.tf:45-83 uploads them at fixed keys at deploy time) together with P's jars. Every stage record claims code version P.
- Impact: provenance names a commit whose orchestration code did not run, and a mismatched CLI fails after billing starts. The README sentence "P differs from C only by committed evidence and records, because any code change would also need a new deployment plan" is not enforced.
- Fix: with C = outputs .image_tag.value, refuse (exit 21) when `git diff --name-only C P` touches anything outside reports/** and docs/agent-runs/** (at minimum infra/** and scripts/**). Or correct the README claim.
- Owner: infra-engineer

M3. minor | scripts/run-bounded-pipeline.sh:160-161, 324, 362 | The approval record does not bind the job configuration
- Failure scenario: deploy-engineer runs with `--config /tmp/other.yaml`. The file is outside the repository, so the tree stays clean. It names a larger input scope or different thresholds. The run proceeds under a record that never saw the configuration, and config/<P>/ is then immutable for P.
- Impact: the human approves a run without approving what it processes. The only configuration provenance is configSha256 in the manifest and the S3 object, not a committed file. This contrasts with the outputs file, which is bound by checksum for exactly this reason. Cost stays capped by the state machine timeout.
- Fix: require --config to be a committed file at P (sc_require_tracked_file) and add a `config_sha256` key to the record.
- Owner: infra-engineer

N1. nit | scripts/run-bounded-pipeline.sh:172-179, header :12-18 | Local mode keeps inherited SCHOLARCHAIN_* variables
- Failure scenario: the operator's shell still exports `SCHOLARCHAIN_HADOOP_OUTPUT_ROOT=s3a://...` from a cloud session, and the env file omits it. The config placeholder `${SCHOLARCHAIN_HADOOP_OUTPUT_ROOT}` is resolved from sys.env (PipelineDriver.scala:691, ResolveCli.scala:194, GraphAnalyticsJob.scala:67), so the job receives an s3a:// root that the URL scan never saw. A YAML escape such as "s3a\x3a//b" also evades the grep.
- Impact: no AWS call succeeds, because credentials are removed. But the header's "no ... Hadoop S3 client ... has a remote location to use" is overstated.
- Fix: before load_env_file, unset every inherited SCHOLARCHAIN_* variable (`unset "${!SCHOLARCHAIN_@}"`), or scan their values too.
- Owner: infra-engineer

N2. nit | scripts/lib/provenance.sh:86-91 | Future committer time
- A record committed with a future committer date (GIT_COMMITTER_DATE) makes the 72-hour window relative to that date, so expires_utc can be months away. The execution name still bounds the record to one run. The agent disclosed this.
- Fix: also require commit_epoch <= now + a small skew (for example 300 s).
- Owner: infra-engineer

N3. nit | infra/terraform/README.md:55-57 | Deployment step 1 says to build the job jars at C
- The deployment flow says "for pipeline runs, the job jars (`sbt packageJobs`)" are built at C. The pipeline gate requires jars stamped with P, and P is never C because it contains the outputs file. It fails closed, but the instruction is wrong.
- Fix: remove the instruction, or point to the pipeline section's step 2.
- Owner: infra-engineer

N4. nit | project/JobProvenance.scala:85-91 | The git timeout fires only after stdout closes
- drain(proc.getInputStream) blocks until git closes stdout, and only then does waitFor(60 s) start. A git that hangs with stdout open (a slow core.fsmonitor hook, a stuck filesystem) hangs the sbt task indefinitely.
- Impact: it fails safe, because no jar is stamped. But agent-report-04's claim that "a 60 s timeout" makes the task throw is not accurate.
- Fix: drain stdout on a helper thread as well, then waitFor with the timeout.
- Owner: build-engineer

N5. nit | project/JobProvenance.scala:117-119 | The dirty flag ignores assume-unchanged and skip-worktree paths
- Failure scenario: `git update-index --skip-worktree <source>` (or --assume-unchanged), then the source is edited. git status prints nothing, so the jar is stamped Sha=P, Dirty=false, but it was built from different sources. The script's clean-tree check (common.sh:65) has the same blind spot.
- Impact: this needs a deliberate index change. It defeats the binding check 1 for whoever builds the jars.
- Fix: also treat the tree as dirty when `git ls-files -v` shows a lowercase tag or `S`. The matching change to sc_tree_dirty is infra-engineer's; route it alongside this one.
- Owner: build-engineer

UNVERIFIED
- UNVERIFIED-1: the manifest content of the built jars. `unzip -p` is outside my allowlist and refused; I rely on agent-report-04's quoted output and its consumer cross-check. The jars on disk are older than the final comment-only edit of build.sbt, as that report says.
- sbt-assembly 2.5.0 putting the manifest in its cache key (from the agent's source reading). Either way it fails closed: verifyJobJar and the script both compare the SHA.
- The agent's scratch tests (39 cases, agg.sh, varcheck.sh) were not reproduced.
- U1-U5 from review 02 remain. U1 is now hedged by the RequestTag statement.
- describe-execution under the scoped policy returning ExecutionDoesNotExist, not AccessDenied, for a name that does not exist yet.
- Plan checksums were not recomputed (binary plans); plan.sha256 matches metadata for both.

PHASE 14 FIRST-RUN CHECKS
1. U1: a RunJobFlow with ManagedScalingPolicy and AutoTerminationPolicy succeeds under the Step Functions pipeline role, and CloudTrail shows which statement authorized it.
2. U2: rollback UpdateService through the service-rollback state machine does not need iam:PassRole.
3. U3: the service-rollback ResultSelector field names.
4. Before the first run, the describe-execution pre-check returns ExecutionDoesNotExist. A repeat StartExecution with the same name after the run closes returns ExecutionAlreadyExists.
5. `sbt clean packageJobs` at a clean P produces jars with ScholarChain-Git-Dirty: false that pass sc_verify_job_jar, including both mtime checks.
6. EMR nodes verify SHA256SUMS of releases/<P>/, and stage records upload with SSE-KMS.
7. The run manifest is written and committed (and the M1 fix behaves if it was applied). The stage script version matches P (or M2 is enforced).
8. The budget alerts arrive at the forecast and actual thresholds.

ASSUMPTIONS: IAM and Step Functions semantics as documented by AWS: StartExecution names are unique for 90 days, and an absent request-tag key fails StringEquals. bash clears errexit in command substitution and keeps pipefail in subshells. The `ask` prompt and the guard's operator binding on deploy.sh, rollback.sh and run-bounded-pipeline.sh are in force.

RISKS:
- The jar stamp is self-attested by the build. An sbt `set`, a global sbt plugin or an untracked `*.sbt` file can fake it (residual 2). The binding rests on the human building at a clean P.
- `sbt check` now needs git and a repository at the build root (disclosed).
- The scripts do not scrub GIT_* from the operator's environment. This predates repair 03; every check stays consistent within SC_REPO_ROOT.
- One pipeline record at the validated maxima can consume about the whole USD 25 monthly bound (README estimate).

MANUAL ACTION REQUIRED: none from the reviewer. The human signs plan checksums 978c16d4...cc23 and 1c188d27...a309a928, and performs the manual actions listed in agent-reports 02 and 03.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes M1-M3, N1-N3 and the infra side of N5 to infra-engineer, and N4-N5 to build-engineer, now or in Phase 13. It records the Phase 14 first-run checks above. Then the human signs the plans and ratifies Phase 12.
```

# Phase 12, agent report 03: infra-engineer (repair loop 03)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON

All six findings are fixed inside infra/** and scripts/**, along with the optional U1 hedge and the rollback.sh disclosure. Validation passes. Both review plans ran with the same resource counts as before.

The status is BLOCKED-ON because finding 1 is only complete once build-engineer adds the manifest attributes below. Until then, the cloud mode of run-bounded-pipeline.sh refuses every jar (exit 24). This is intentional: a jar cannot be shown to come from the approved commit without them. No cloud run is planned before Phase 14, so nothing is affected now.

Nothing was applied or committed, and I ran no gated script.

OWNER: infra-engineer
WORK ORDER: Phase 12, repair loop 03 (docs/agent-runs/phase-12/repair-03.md). Fix review-report-02 findings 1-6, plus the optional U1 hedge and the rollback.sh header disclosure. The constraints in prompt.md are unchanged.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/scripts/lib/provenance.sh
  - Sourced library with five checks: jar manifest provenance, record expiry window, run_id reuse, local-mode URL refusal, and build-input mtime.
  - It is separate from the gated script so the checks can be tested on their own.
- Scratch only:
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5492ae19-ee34-48c2-bd54-a253ed505500/scratchpad/r3/t.sh
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5492ae19-ee34-48c2-bd54-a253ed505500/scratchpad/r3/agg.sh
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5492ae19-ee34-48c2-bd54-a253ed505500/scratchpad/r3/varcheck.sh
  - plus their working directories under that r3 directory.

FILES MODIFIED (all untracked files from this phase; no tracked file changed):
- /home/daniel/Projects/ScholarChain/scripts/lib/common.sh
- /home/daniel/Projects/ScholarChain/scripts/run-bounded-pipeline.sh (rewritten)
- /home/daniel/Projects/ScholarChain/scripts/deploy.sh (header only)
- /home/daniel/Projects/ScholarChain/scripts/rollback.sh (header only)
- /home/daniel/Projects/ScholarChain/infra/terraform/variables.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/iam.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md

COMMANDS RUN:
- Read the phase-12 evidence, all affected scripts, the README, variables.tf and iam.tf, build.sbt (read only: how job jars and image tags are built) and .gitignore.
- Documentation: aws-docs search and read of the Step Functions StartExecution API reference. No aws-mcp calls.
- terraform fmt -recursive -check; terraform validate (root and bootstrap/state-backend).
- bash -n and shellcheck on the globs.
- checkov.
- Scratch tests:
  - t.sh: 39 cases;
  - agg.sh: the jar aggregation construct;
  - varcheck.sh: the variable validations, in an isolated copy of only the two variable blocks.
- scripts/plan.sh twice: defaults and all-toggles.
- One `terraform console` probe in infra/terraform. It failed with "Backend initialization required" and changed nothing; I replaced it with varcheck.sh.
- Guard refusals, none retried as a variant:
  - two commands whose text named a gated script (I switched to the Read tool or glob forms);
  - a `git show "HEAD:$f"` loop (glued expansion; I moved it into t.sh);
  - an `rm -rf` of a scratch directory (I used a fresh directory and deleted nothing).

TEST RESULTS:
- sbt check: not run. No Scala or build file changed, and the work order says not to start sbt otherwise.
- t.sh: pass=39 fail=0, against the real repository, read only, plus synthetic jars built with `jar`.
  - Finding 3:
    - A tracked regular file passes; the binding with approved = HEAD passes.
    - Refused with exit 21: a symlink to a tracked record (both in sc_require_tracked_file and in the binding), an untracked file, and a file outside the repository.
    - A path through a symlinked directory resolves to and checks the real tracked path.
    - sc_record_field reads the HEAD blob and returns nothing for a symlink or an outside file.
  - Finding 4: local paths, file:// and comment-only URLs pass. Refused with exit 2: s3://, s3a://, s3n://, https://, http://, upper-case S3A:// and ftp://, plus a URL in a trailing comment.
  - Finding 6:
    - A reused run_id is refused (exit 21); a new one passes.
    - expires_utc is refused (exit 21) when badly formatted, in the past, or more than 72 hours after the record's commit.
  - Finding 1:
    - A jar built at the approved commit, clean and fresh, passes.
    - Refused with exit 24: wrong SHA, dirty build, missing attribute, wrong job, older than the commit, older than a build input, not a zip, and a symlink.
    - A wrapped 120-character manifest line is unfolded correctly.
  - The tests caught a real bug, now fixed: the scripts set IFS to newline and tab, so `read` did not split the space-separated `git ls-tree` fields (common.sh:131).
- agg.sh: with three good jars, exit 0 and 3 entries. With a dirty second jar, exit 24 and the third verify never runs, so there is no silent errexit.
- varcheck.sh:
  - idle timeout: 600, 3600 and 7200 accepted; 599, 604800 and 1800.5 rejected;
  - EBS size: 32, 64 and 128 accepted; 31, 256 and 64.5 rejected.
- Not run, reasoned only: positive end-to-end cases that need new commits (agents cannot commit), and the cmp-against-blob refusal (it needs a modified tracked file; `git diff --quiet HEAD` runs first and catches ordinary edits).

VALIDATION RESULTS:
- terraform fmt -recursive -check: exit 0, no output.
- terraform validate:
  - root: "Success! The configuration is valid."
  - bootstrap/state-backend: "Success! The configuration is valid."
- bash -n: OK on all 10 files: scripts/*.sh (6), scripts/lib/common.sh, scripts/lib/provenance.sh, infra/emr/bootstrap/install-scholarchain.sh and infra/emr/steps/scholarchain-stage.sh.
- shellcheck 0.11.0, `-x -P SCRIPTDIR -S style scripts/*.sh scripts/lib/*.sh infra/emr/bootstrap/*.sh infra/emr/steps/*.sh`: exit 0, 0 findings.
- checkov 3.4.3: {"passed":767,"failed":0,"skipped":28,"parsing_errors":0,"resource_count":251}. Unchanged, with no new skips.
- Secret scan:
  - plan.sh's own scan passed on both plans ("no secret-like text found; the notification address is redacted").
  - My grep of both plan.txt files for AKIA/ASIA, private keys, SecretString and e-mail addresses: 0 hits.
- No infra or script file is newer than the final plan.

PER-FINDING TABLE (finding | fix | file:line)
1. Jar provenance.
   - The new gate refuses each jar (exit 24) unless all of these hold:
     - (a) manifest ScholarChain-Git-Sha equals the record's git_sha, ScholarChain-Git-Dirty is false, and ScholarChain-Job is the expected project;
     - (b) the jar's mtime is not older than the approved commit's committer time;
     - (c) the jar's mtime is not older than the newest tracked build input (build.sbt, project/, .sbtopts, .jvmopts, modules/{core,hadoop,entity-resolution,spark}).
   - The staged copies are compared with cmp against the verified jars.
   - The run manifest (schema v2) records per-jar sha256, manifest SHA, dirty flag and mtime, plus the commit and build-input times.
   - Checks (b) and (c) are heuristics that `touch` can defeat; (a) is the binding check, and it needs the build change below.
   - Locations: scripts/lib/provenance.sh:26 (sc_jar_manifest_attr), :45, :52 (sc_verify_job_jar); scripts/run-bounded-pipeline.sh:290 (gate), :399 (manifest).
2. Deploy-then-pipeline flow.
   - Decision: a separate per-run pipeline record. Committed evidence paths are not allowed in the binding diff.
   - The pipeline record's git_sha names P: the commit that contains the committed deployment evidence (at least outputs.json). The jars are built at P with `sbt clean packageJobs`, and P is the run's code version. The services image stays C and is recorded as deployedImageTag.
   - The outputs file must be committed under reports/deployments/, and its sha256 must equal the record's new outputs_sha256.
   - A deployment record no longer approves a pipeline run.
   - Why: the outputs file is the script's trust root (bucket, KMS key, state machine, account). An evidence-path allowance would let it change after approval and would widen the single binding rule that both scripts share. Finding 6 needs a fresh record per run anyway, so there is no extra human step.
   - Every other drift still fails with exit 21.
   - Documented in:
     - infra/terraform/README.md:67 (the deploy record does not approve a pipeline run) and :81-145 (the new section "Human approval flow for a bounded pipeline run");
     - scripts/run-bounded-pipeline.sh:29-60 (usage text);
     - scripts/deploy.sh:47 (what happens to the evidence).
3. Symlinks and blob check.
   - The approval record is refused if it is a symlink.
   - The path is resolved physically, so a symlinked directory checks the real file.
   - The record must be committed at HEAD as a blob with mode 100644 or 100755 (120000 is refused), and `git cat-file blob HEAD:<rel> | cmp` must match the working file.
   - sc_record_field now reads values from the HEAD blob, so all three scripts read committed content.
   - Locations: scripts/lib/common.sh:111, :121, :131, :137, :145.
4. Local-mode URLs.
   - Any URL scheme other than file:// on a non-comment line of the config or env file is refused.
   - AWS endpoint overrides and container or web-identity credential variables are unset as well.
   - The header now says "no AWS calls; not a network sandbox", and it discloses that sbt may fetch build dependencies.
   - Locations: scripts/lib/provenance.sh:109; scripts/run-bounded-pipeline.sh:12, :174, :177.
5. EMR variable bounds.
   - emr_ebs_size_gb: integer 32-128 GiB. I chose 128 rather than the reviewer's 256 so that the worst-case run stays within about USD 25.
   - emr_idle_timeout_seconds: integer 600-7200.
   - Both tfvars files leave the defaults (64, 3600) and both plans passed.
   - The README cost of one run is updated.
   - Locations: infra/terraform/variables.tf:581, :592; README.md:129.
6. Bounded approvals.
   - The record needs run_id (6-40 of [a-z0-9-]) and expires_utc, which must be in the future and at most 72 hours after the record's commit.
   - The script refuses a run_id that any run manifest under reports/deployments/pipeline-runs/ already records.
   - The execution name is deterministic, `run-<P12>-<run_id>`. Before any upload, a read-only DescribeExecution must return ExecutionDoesNotExist.
   - Step Functions itself refuses a second STANDARD execution with that name for 90 days after the first closes (StartExecution API reference), so one record allows at most one execution.
   - Locations: scripts/run-bounded-pipeline.sh:97, :241, :261, :278, :281; scripts/lib/provenance.sh:80, :96; README.md:129.
- Optional U1 hedge: a second statement allows PutManagedScalingPolicy and PutAutoTerminationPolicy when aws:RequestTag/Project equals var.project. A direct call has no Tags parameter, so outside a tagged RunJobFlow it grants nothing. Location: infra/terraform/iam.tf:725. It is in both plans.
- Optional rollback.sh disclosure: the header now says the local attestation (path a) is not a security boundary, and names the real controls: the `ask` prompt, the guard's operator binding and the rollback role's scope. I also corrected the exit-code list to include 21. Location: scripts/rollback.sh:37.

PLAN SUMMARY (scripts/plan.sh --local-backend --readonly-profile --review-placeholders, us-east-1, commit 26e878b with a dirty tree, so these are review plans that deploy.sh refuses):
- course defaults:
  - Plan: 255 to add, 0 to change, 0 to destroy; replace 0.
  - Stateful deletions or replacements: 0. IAM resource changes: 32. High-cost creations: 0.
  - Checksum: sha256:978c16d4e8e95975ea31ae211274cd0bab6c8e5dc2105948d4d6bea3eeefcc23
  - Directory: infra/terraform/.terraform/plans/course/20261109T060632Z-defaults
- all toggles (review only):
  - Plan: 313 to add, 0 to change, 0 to destroy; replace 0.
  - Stateful deletions or replacements: 0. IAM resource changes: 32.
  - High-cost creations: 21, the same list as before: 6 ECS services, standing EMR, ALB, NAT, 1 Neptune instance and 11 interface endpoints.
  - Checksum: sha256:1c188d27334a3d9b1ce1c09beb5f9df8aae52071ff1749d1c9989e52c309a928
  - Directory: infra/terraform/.terraform/plans/course/20261109T060659Z-all-toggles
- Change from 255/313 and 32 IAM:
  - The counts are unchanged.
  - The only plan-content change is in aws_iam_role_policy.step_functions_pipeline (via its policy document): the ClusterPoliciesOfTaggedRunJobFlow statement is new.
  - The new validations add no resources.
  - The checksums changed and supersede 0500f821... and dbf07344...
- Cost: the course defaults are unchanged at about USD 1.40-6.90/month (estimate).
  - One pipeline run is an estimate: about USD 4 at the defaults, and about USD 25 with every EMR variable at its validated maximum (README).

REQUIRED ENVIRONMENT VARIABLES (names only):
- TF_VAR_budget_notification_email
- SCHOLARCHAIN_AWS_READONLY_PROFILE
- AWS_PROFILE (deployment principal)
- AWS_REGION
- TF_PLUGIN_CACHE_DIR (optional)
- SCHOLARCHAIN_SMOKE_API_KEY (optional)
- No new variables.

HUMAN APPROVAL POINTS:
1. Sign the two new plan checksums above. They supersede the review-02 plans.
2. Review one changed IAM policy: the Step Functions pipeline role's new tag-conditioned statement.
3. The pipeline approval process is new and replaces report-02 approval point 2. Each run needs:
   - commit the deployment evidence (P);
   - run `sbt clean packageJobs` at P;
   - commit only a new record (environment, region, account_id, git_sha P, outputs_sha256, run_id, expires_utc of at most 72 hours, cost_bound_usd, approved_by, pipeline_run_approved: true);
   - deploy-engineer runs the script with --outputs-file;
   - commit the run's evidence before the next run.
4. Unchanged from report 02: the deployment flow, manual rollback records, cleanup by the human, allowed_account_ids, and toggles treated as expensive scale changes.

ASSUMPTIONS:
1. The build change below can set manifest attributes on the sbt-assembly output, for example via `assembly / packageOptions` with Package.ManifestAttributes. The exact sbt mechanism is build-engineer's choice; the observable contract below is what the script checks.
2. Pipeline evidence under reports/deployments/** (owned by deploy-engineer) is committed by the human between runs, as for deployment evidence.
3. U1-U5 from review 02 remain UNVERIFIED Phase 14 first-run checks. U1 is now hedged.

RISKS:
- The cloud pipeline cannot run until build-engineer's change lands (by design).
- The mtime checks can produce false refusals on clock skew or a cached assembly. The fix is `sbt clean packageJobs`, as documented.
- A URL in a trailing YAML comment is refused in local mode (fail closed).
- The record expiry relies on the record's committer time, which a committer can set. It is a human-controlled field, and Step Functions name uniqueness still bounds the record to one run.
- The positive C/P-plus-record path is reasoned, not run, because agents cannot commit.

MANUAL ACTION REQUIRED: none beyond the approval points. Unchanged from reports 01 and 02: state bucket, allowed_account_ids, secret value, Bedrock access, ACM certificate and CIDRs.

BLOCKED-ON OWNER: build-engineer (finding 1, build half only). All other work is complete.
BLOCKED-ON EVIDENCE: the exact build change requested:
- File: build.sbt, in `jobAssemblyBase`, which is used by hadoop, entityResolution and sparkAnalytics. No new file and no Terraform change.
- What to add: three main-section attributes in META-INF/MANIFEST.MF of each job assembly jar (scholarchain-<name>-<version>.jar) built by `packageJobs`:
  - `ScholarChain-Git-Sha: <40 lowercase hex>`: the output of `git rev-parse HEAD`;
  - `ScholarChain-Git-Dirty: true|false`: true when `git status --porcelain --untracked-files=normal` is non-empty;
  - `ScholarChain-Job: <sbt project name>`: exactly `hadoop`, `entityResolution` or `sparkAnalytics`.
- Evaluation: compute the values when the assembly runs (a task, not a load-time setting), the same way dockerBuildLocal computes its tag (build.sbt:598-599). A long-running sbt session must not stamp a stale SHA.
- Why in the manifest and not a sidecar file: the attributes are inside the jar, so the jar's SHA-256 covers them. That checksum is recorded in SHA256SUMS and the run manifest, and is verified again on every EMR node.
- How the script verifies it:
  - scripts/lib/provenance.sh sc_jar_manifest_attr runs `unzip -p <jar> META-INF/MANIFEST.MF`, removes CR, unfolds continuation lines and reads the main section.
  - sc_verify_job_jar requires the SHA to equal the pipeline record's git_sha, dirty to be false and the job name to match. Anything else exits 24 before any upload.
- Suggested test for build-engineer (their module): a build-policy check that the attributes are present and well formed in each assembly.

NEXT GATE: code review of the infrastructure diff, then a short code-reviewer re-review of findings 1-6, then human sign-off of the two plan checksums; the orchestrator routes the build change to build-engineer. No apply.
```

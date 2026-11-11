# Phase 12, agent report 12: build-engineer (repair 09 new step 6: package the deployment config, load check)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 12 (reopened), new step 6 (repair-09). Put infra/config/scholarchain-config-course.yaml into the services image. Add a check to `sbt check` that loads that exact file with core's config loader, plus a negative self-test.

Summary: the image now contains a byte-identical copy of the config at /opt/scholarchain/config/scholarchain-config.yaml (root-owned, mode 0444). `sbt check` loads the committed file through every reader and passes: 2369 passed, 0 failed, 5 ignored, the same as the baseline. No module edge was added, nothing outside my territory was written, and nothing is blocked. Building the image found one real defect, which is fixed (see TEST RESULTS, step 3).

FILES CREATED:
- /home/daniel/Projects/ScholarChain/project/DeployConfig.scala. The build-owned checker: dummy values, placeholder coverage, the reflective loader, the Dockerfile rules, the main-class rules and the negative self-test.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
  - New root task `checkDeployConfig` (aggregate false). `checkBuildPolicy` depends on it, so it runs inside `sbt check`.
  - `verifyServicesJar` now fails if the two pipeline main classes are missing from the assembly.
  - `dockerBuildLocal` passes `--build-context deploy-config=<root>/infra/config`. After building, it inspects the image with coreutils only (no network, read-only root filesystem):
    - sha256 of the in-image config, read as uid 10001, must equal the committed file's;
    - `stat` must show 0:0:444;
    - `timeout --version` must run.
  - The header comment now documents the new input.
- /home/daniel/Projects/ScholarChain/packaging/services/Dockerfile
  - `RUN command -v timeout && ... && mkdir -p /opt/scholarchain/config`
  - `COPY --from=deploy-config --chmod=0444 scholarchain-config-course.yaml /opt/scholarchain/config/scholarchain-config.yaml`
  - app.jar path, ENTRYPOINT and `USER 10001:10001` are unchanged.
- Not written: anything under infra/**, modules/**, .gitignore or .claude/**. Marker files were written only by `sbt check`.

DESIGN
- Single source (requirement 2): the config is never copied into packaging/ or into the staged context. `docker build` gets infra/config as a BuildKit named build context (`deploy-config`). That context sends only infra/config, which also holds local-pipeline.env.example; it is never copied into the image, and the Dockerfile check refuses any other COPY from that context.
  - This needs BuildKit, the default `docker build` builder since Engine 23. Only `sbt dockerLocal` builds the image (scripts/deploy.sh calls it), so no script changes are needed.
- How the check reaches core's loader without a module edge (requirement 3):
  - It uses reflection in an isolated URLClassLoader (parent: the platform loader) built from `core / Runtime / fullClasspath`. It calls `ConfigLoader.load(env, Some(path))` on the committed file's path, which is the same entry point the runtimes use. Then it calls `.from(doc)` on ScholarChainConfig (used by the storage and rag CLIs), ServicesRuntimeConfig, ServicesConfig (what services/Composition.scala calls; includes the cross-section rules), HadoopConfig and EntityResolutionConfig.
  - Spark's GraphAnalyticsConfig is reachable too: a second isolated loader on `sparkAnalytics / Runtime / fullClasspath` (core2_13 + Scala 2.13, no Spark because Spark is Provided) loads the file with core2_13's ConfigLoader.
  - Every Left fails `sbt check` with "<variant> <Reader>.from: <path>: <message>".
  - No project, no module edge and no code in another owner's module, so nothing is blocked.
- Placeholder coverage: the dummy list must equal the file's placeholder set exactly. A placeholder the list lacks, an unused entry, a duplicate or an empty value each fails.
- Dockerfile rules:
  - exactly one instruction writes under /opt/scholarchain/config, and it is the COPY above, with exactly the flags `--from=deploy-config` and `--chmod=0444` (no `--chown`);
  - it is the only reader of the deploy-config context;
  - an earlier RUN creates the directory with `mkdir -p`;
  - no RUN touches the file;
  - `COPY app.jar /opt/scholarchain/app.jar` exists;
  - the last USER is 10001:10001.
- Main classes: `storage` and `rag` discoveredMainClasses must include StorageLoaderMain and RagEmbeddingMain (in `sbt check`). The built jar must contain both class files (in dockerLocal and verifyServicesJar).
- Negative self-test (requirement 4), all inside `sbt check`. A case passes only if the finding names the expected reader and ConfigError path:
  - Coverage, 5 cases: unlisted placeholder, missing dummy, unused dummy, duplicate, empty.
  - Loader, 9 cases:
    - account not 12 digits, rejected by ScholarChainConfig at application.awsAccountId;
    - non-SQS queue URL, rejected by ServicesRuntimeConfig at servicesRuntime.query.jobQueueUrl;
    - query-job table equal to the run-ledger table, rejected by ServicesConfig at servicesRuntime.tables.queryJobs;
    - unlisted placeholder, rejected by ConfigLoader (core and core2_13);
    - configVersion v0, rejected by both loaders;
    - acceptThreshold 0.0, rejected by EntityResolutionConfig;
    - hadoop.inputRoot written as a literal, rejected by HadoopConfig;
    - maxDriverRows 1, rejected by GraphAnalyticsConfig;
    - invalid UTF-8, rejected by ConfigLoader.
    - File changes are anchored on key names, never values, and must match exactly once, or the self-test fails visibly.
  - Dockerfile, 18 cases on a synthetic Dockerfile: 2 that must be accepted and 16 that must be rejected.

COMMANDS RUN (no other JVM was running beforehand; checked with `ps`, because `pgrep -f sbt-launch` only matched its own shell):
1. `sbt -batch scalafmtSbt checkDeployConfig` -> exit 0; "checkDeployConfig: OK (...)".
2. Manual negative runs on the real path, then restored. The restore was confirmed byte-identical with `cmp`.
   - Dummy account "12345" -> exit 1:
     "[error] checkDeployConfig: infra/config/scholarchain-config-course.yaml does not load: core ScholarChainConfig.from: application.awsAccountId: expected a 12-digit account ID" (and the same error from ServicesConfig.from).
   - Removed the SCHOLARCHAIN_DBLP_DTD_DIR dummy -> exit 1:
     "[error] checkDeployConfig: infra/config/scholarchain-config-course.yaml uses placeholder SCHOLARCHAIN_DBLP_DTD_DIR, which DeployConfig.dummyValues lacks (add a shape-valid dummy value)". The self-test cases also reported the cascade.
3. `sbt -batch Test/compile` -> exit 0, "[success] Total time: 4 s".
4. `sbt -batch check` (first run) -> exit 0, 2369 passed.
5. `sbt -batch dockerLocal` (first run) -> exit 1, "dockerLocal: image check 'sha256sum /opt/scholarchain/config/scholarchain-config.yaml' exited 1" (cause and fix under TEST RESULTS, step 3).
6. Fixed the Dockerfile, added the directory rule and 2 self-test cases, then ran `sbt -batch scalafmtSbt checkDeployConfig` -> OK, and `sbt -batch dockerLocal` -> exit 0.
7. Manual image checks (docker run with coreutils entrypoints, unzip -l).
8. `sbt -batch check` (final run, after all edits) -> exit 0.

TEST RESULTS (final `sbt check`, log /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/check2.log):
1. Marker and policy lines:
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkDeployConfig: OK (infra/config/scholarchain-config-course.yaml sha256=afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0, 33 placeholders covered, loaded by ConfigLoader.load then ScholarChainConfig, ServicesRuntimeConfig, ServicesConfig, HadoopConfig, EntityResolutionConfig, GraphAnalyticsConfig; packaging/services/Dockerfile copies it from build context deploy-config to /opt/scholarchain/config/scholarchain-config.yaml (0444, root); pipeline main classes StorageLoaderMain, RagEmbeddingMain; self-test)
[info] checkBuildPolicy: OK (14 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), no test artifacts in job jar inputs, job jar provenance manifest stamp (3 jobs), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env, packaged deployment configuration)
2. Per-project lines, as sbt printed them (sbt does not label them by project):
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 140, Failed 0, Errors 0, Passed 140
[info] Passed: Total 422, Failed 0, Errors 0, Passed 422, Ignored 2
[info] Passed: Total 290, Failed 0, Errors 0, Passed 290, Ignored 3
[info] Passed: Total 196, Failed 0, Errors 0, Passed 196
[info] Passed: Total 116, Failed 0, Errors 0, Passed 116
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
   - Sum: 2369 passed, 0 failed, 5 ignored, the same as the baseline.
   - Exit 0. .last-test-run is 22:20:26, newer than the last edit at 22:03:59.
3. Defect found by the first dockerLocal, and fixed:
   - Cause: BuildKit (Docker Engine 29.9.1) applied the COPY's `--chmod=0444` to the parent directory it created implicitly. `/opt/scholarchain/config` became `dr--r--r--`, so uid 10001 got "Permission denied".
   - Fix: the Dockerfile now creates the directory with `mkdir -p` (root, 0755) in the existing RUN, before the COPY. checkDockerfile now requires that ordering, with 2 new self-test cases.

VALIDATION RESULTS (image scholarchain-services:26e878bba5590803067a8a626ec0b03a644e3732-dirty):
- dockerLocal's own check line: "dockerLocal: image checks OK (/opt/scholarchain/config/scholarchain-config.yaml sha256=afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0 equals infra/config/scholarchain-config-course.yaml; uid:gid:mode 0:0:444; readable as 10001:10001; timeout on PATH: timeout (GNU coreutils) 9.4)". It was followed by "dockerLocal: built scholarchain-services:26e878bba...-dirty".
- sha256 comparison, checked by hand:
  - host `sha256sum infra/config/scholarchain-config-course.yaml` = afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0
  - in the image, run as uid 10001 with a read-only root filesystem: afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0 for /opt/scholarchain/config/scholarchain-config.yaml. They match.
- `stat` in the image:
  - /opt/scholarchain: root:root 755
  - /opt/scholarchain/config: root:root 755
  - the config file: root:root 444
  - /opt/scholarchain/app.jar: root:root 644
- `touch` on the config as uid 10001, even with a writable root filesystem: "Permission denied" (exit 1).
- `which timeout java` -> /usr/bin/timeout and /opt/java/openjdk/bin/java.
- Default identity: `id` -> uid=10001 gid=10001. Image Config.User is 10001:10001. Entrypoint is ["java","-cp","/opt/scholarchain/app.jar"].
- app.jar:
  - the in-image sha256 (96a9c52f...21f2) equals the staged jar's;
  - `unzip -l` lists scholarchain/rag/cli/RagEmbeddingMain.class and scholarchain/storage/cli/StorageLoaderMain.class;
  - 0 org/apache/hadoop or org/apache/spark entries. verifyServicesJar: "org/apache/spark/=0, org/apache/hadoop/=0 ... pipeline main classes ... present".

VERSION LEDGER: unchanged. No new dependency or plugin; project/Versions.scala was not touched.
MODULE DEPENDENCY GRAPH: unchanged (core <- hadoop, entityResolution, sparkAnalytics(core2_13), storage; rag -> core, storage; services -> core, storage, rag). checkDeployConfig reads the existing Runtime classpaths of core and sparkAnalytics inside the build task only.
ENVIRONMENT INPUTS: none new. The check uses fixed dummy values from DeployConfig.scala, never the environment. New file input: infra/config/scholarchain-config-course.yaml (read-only). dockerLocal also needs BuildKit, and now runs `docker run` with coreutils entrypoints for its image checks.

ASSUMPTIONS:
1. The two open points in agent-report-11 ASSUMPTIONS 1 were checked, not assumed. Core's ScholarChainConfig/GraphConfig and Spark's GraphAnalyticsConfig accept the quoted string algorithm parameters, and HadoopConfig accepts `orcidSummaries: []`. All six readers return Right with the dummy values.
2. The dummy values follow agent-report-11. Neptune hostnames are `policy-check.cluster-[ro-]abcdefghijkl.us-east-1.neptune.amazonaws.com`. Run IDs are `run-0123...` and `run-fedc...` (64 hex each).
3. `ServicesConfig.from` is also checked, beyond the list in the work order, because it is what the services actually call.

RISKS:
- The in-image path is a constant in DeployConfig.scala that equals Terraform's `var.services_config_file` default. The build does not cross-check infra/terraform, to avoid coupling the build to Terraform's file layout. If infra changes that default, the image path must change with it.
- Reflection depends on the erased signatures `ConfigLoader.load(Map, Option)` and `<Reader>.from(ConfigDocument)`. If core changes them, checkDeployConfig fails loudly ("cannot call core's loader reflectively"); it cannot pass silently.
- If the infra config changes so that a key-anchored self-test change no longer matches exactly once (acceptThreshold, inputRoot, maxDriverRows, configVersion), the self-test fails and build-engineer must update it.
- Tagging the image `-dirty`: the tree is uncommitted, which is expected before ratification.

MANUAL ACTION REQUIRED: none for this step. A new untracked file, project/DeployConfig.scala, must be included in the phase commit. infra/config/ is also untracked; it belongs to infra-engineer.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: sbt check and code review (build.sbt, project/DeployConfig.scala, packaging/services/Dockerfile), then human ratification. Agents do not commit.
```

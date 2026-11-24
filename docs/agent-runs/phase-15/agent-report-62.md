# Phase 15 agent report 62: infra-engineer, work order 29 (consumers of preflight v2 and of the name-index exclusions)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Orchestrator verification (read-only):
  - `git diff -- infra scripts | sha256sum` = 9acd8d855ce6f61cf13fa9c80004aac05d84715133f0bf7ba3cbc8990590abd9, as reported (6 files);
  - the other module hashes are unchanged (storage 1a2321cd…, entity-resolution b9754e41…, experiments 4afd5f0e…);
  - the combined `git diff | sha256sum` = 685f42ee1ef67e80de1cd10713674287322d80ba1a19a6b35e041a132b5ecdf9 (17 files, +1244/-162).

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: work-order-29-infra.md.

## Change
- **infra/emr/steps/scholarchain-stage.sh:** `ER_PREFLIGHT_RE` captures `er-memory-preflight-v[1-9][0-9]{0,5}`, and `memoryPreflight.version` records the captured label. v1 still parses.
- **scripts/tests:**
  - the emr-node.sh stub prints v2, with a new `STUB_ER_PREFLIGHT_LINES` knob;
  - test-emr-stage-jvm.sh adds block J9b (regex table, the real 10K v2 line, a historical v1 line, malformed lines after a v2 line) and mutations MJ22-24.
- **Documentation:**
  - variables.tf (comments and the `loader_max_rejects` description only; values unchanged, 10k = 6, 50k = 12);
  - infra/terraform/README.md: v2 figures, the observed p15-10k-02 figures, and the 50K heap risk (26.74 / 45.86 GiB recommended against 12g);
  - scripts/README.md.

## Validation
- test-emr-stage-jvm: 160 passed, 0 failed. Against the old script: 147 passed, 13 failed (the new checks).
- terraform fmt -check and validate: PASS. bash -n and shellcheck (-x): PASS. Security scan: not run (no IAM or resource change).
- **`./scripts/check.sh`: `RESULT PASS all 12 gates passed`.**
  - G5 sbt check 709 s, with markTestRun;
  - G9 865 s, 26 test files;
  - G12 test_derive.py 33 tests, the post-work-order-30 count.
- The guard refused 3 commands; none was retried.
- Item 4: the iam.tf:385 `reports/storage-load/run=*/rejects/*` grant (PutObject and GetObject) covers `<target>.exclusions.jsonl`; no Terraform change is needed. Inferred from code.
- Expected plan: no resource change from Terraform text. The stage script reaches EMR as an S3 object, so it will update at the next deploy.

## Item 5: assessment of an exclusion-fraction bound (not implemented)
- **Flag route:** a storage flag plus a Terraform variable. It must be ordered image-before-Terraform, because an unknown flag exits 2.
- **Config-contract route (preferred by the agent):** `storageRuntime.nameIndex.maxExclusionFraction` in core plus the per-input configs. It is versioned with configSha256, at the cost of a core contract change.
- **Risk:** p15-10k-02 had 4.6%, so a bound must sit above that (for example 0.10). A trip fails late in the pipeline. Until decided, the zero-candidate guard and the exclusions report give visibility.

RISKS:
- The 10k heap margin is thin: 6g is 1.12× the v2 recommendation (LOW_HEADROOM at about +12% input, INSUFFICIENT at about +68%).
- 50K at 12g would be refused under v2; recorded as a risk only.

NEXT GATE: code review of the combined change set (work orders 27-30).

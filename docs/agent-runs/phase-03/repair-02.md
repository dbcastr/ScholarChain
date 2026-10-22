# Phase 03 repair 02

Trigger: code-reviewer round 2 (`review-report-02.md`) returned APPROVE with minors A, B and C plus a linkage-keys nit.

## Routing

| Finding | Severity | Owner | Result (per owner report) |
|---|---|---|---|
| A: Python bytecode written under `datasets/scripts/lib/__pycache__/` | minor | dataset-engineer | Fixed. Python runs as `python3 -I -B` everywhere, and `sys.dont_write_bytecode = True` is set before `exec_module`. The stray .pyc and its directory were deleted. New gate step "6/6 no Python bytecode under datasets/" was tested against planted files and fails as intended. |
| B: DOI cache file names collide (`tr '/:' '__'`) | minor | dataset-engineer | Fixed. The cache key is `doi_cache_key()` = `doi_url_quote(doi_normalize(doi), keep_slash=False)`, falling back to `sha256-<hex>` above 200 characters. It is used by the Crossref, OpenAlex and OpenCitations fetchers. The new stub-curl tests fail with the old naming. The sample data bytes are unchanged; the local download cache (outside the repo) was renamed with `mv -n`. |
| C: core comments say identifiers-v1 | cosmetic | domain-engineer | Fixed. Three comment lines now say identifiers-v2; no code, formula or fixture changed. |
| Nit: linkage-keys.md:28 lists two of the four decoded DOI URL forms | nit | dataset-engineer | Fixed. All four forms are listed, matching identifiers.yaml. |

Open optional item: `__pycache__/` in `.gitignore` (owner build-engineer), not done in this phase.

## Rerun evidence (observed by the orchestrator on the final tree)

`bash datasets/scripts/validate-datasets.sh`, exit 0 (summary lines):
```
validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)
validate-samples: OK (18 sample files; hashes, provenance, identifiers, and privacy checks pass)
validator self-tests: 45 passed, 0 failed
fetch-script tests: 12 passed, 0 failed
bounded-by-default OK (every fetch script defaults to --metadata; every --full path is gated by --confirm-full-download)
no-bytecode OK (no __pycache__, .pyc or .pyo under datasets/)
validate-datasets: OK
```

`sbt -batch check`, exit 0 (filtered lines):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```

Ownership scan (`git status --porcelain`): changes are only under `datasets/**`, `modules/core/**` and `docs/agent-runs/**`. No `__pycache__` or `.pyc` exists under `datasets/`.

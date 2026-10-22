# Phase 03 review report: code-reviewer, round 3 (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 03 review, round 3. Scoped read-only re-review of the repair-02 lines (A, B, C, linkage-keys nit), checking for regressions and ownership drift.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: git status --porcelain --untracked-files=all; grep/rg over datasets/** and modules/core/**; find for __pycache__/*.pyc/*.pyo; bash -n on validate-datasets.sh, tests/test-fetch-scripts.sh, common.sh, fetch-crossref.sh, fetch-openalex.sh and fetch-opencitations.sh (all clean). I also read the touched files directly. A few grep commands with `|` alternation were blocked by the guard hook. I ran them again as rg with `-e` or used Read instead. Nothing was left unchecked because of the hook.
TEST RESULTS: not run (reviewer is read-only). The orchestrator's evidence in docs/agent-runs/phase-03/repair-02.md shows: validate-datasets OK, 45 validator self-tests, 12 fetch-script tests, no-bytecode OK, sbt check 137/137 on both Scala versions.
VALIDATION RESULTS:
- A (bytecode): verified.
  - Every python3 call in datasets/** uses `-I -B`: common.sh:80,87,132; validate-datasets.sh:19,31; run-validator-tests.sh:8; test-fetch-scripts.sh:151,202,203; make-samples.sh; and the fetch-* scripts. The manifest commands at dataset-manifest.yaml:468,574 also use `-I -B`.
  - test_validators.py:26 sets `sys.dont_write_bytecode = True` before `spec.loader.exec_module` at line 32.
  - validate-datasets.sh:60 is correct. `find "${HERE}/.."` covers datasets/. It matches `-type d -name __pycache__` OR `-type f` named *.pyc/*.pyo. The outer grouping makes `-print` apply to both branches. Step 6 runs after the self-tests (step 4), so it catches bytecode they would write. Step 1 now uses ast.parse instead of py_compile, which also writes no bytecode.
  - `find` over datasets/ and modules/ finds no __pycache__, .pyc or .pyo.
- B (cache key): verified, sc_datasets.py:223-243.
  - The key is `quote(normalized, safe="")`, so only [A-Za-z0-9._~-] stay literal and everything else, including '%' and '/', becomes %XX. That makes it injective and limits it to [A-Za-z0-9._~%-]. It is also safe on case-insensitive filesystems: literal ASCII letters are lowercase after normalization, and uppercase appears only inside escapes because '%' itself is always escaped.
  - A normalized DOI matches 10(.[0-9]+)+/..., so the key always starts with "10." and has no '/'. It can never be '.', '..' or a traversal string.
  - The `sha256-` fallback starts with 's' and quoted keys start with '1', so they cannot collide. The length check counts characters, which equal bytes here because the key is all ASCII.
  - Invalid input is rejected in every path. Non-UTF-8 argv bytes become surrogates and are rejected. A leading '-' fails in argparse with a non-zero exit, so the DOI is skipped.
  - All three fetchers compute `safe="$(sc_doi_cache_key ...)" || { skip; continue; }` before any URL or file name is used: fetch-crossref.sh:69, fetch-openalex.sh:127, fetch-opencitations.sh:79.
  - Test 1b (test-fetch-scripts.sh:100-145) would fail on the old `tr '/:' '__'` naming. That naming gives 10.1002_a_b for both DOIs, so the expected `work-10.1002%2Fa%3Ab.json` and `work-10.1002%2Fa%2Fb.json` files would be missing. Case and prefix variants would also create extra requests and files, which the request-count and file-count assertions catch. The unit test at test_validators.py:407-434 checks the exact keys, that variants collapse to one key, injectivity, the filename alphabet, the not-'.'/'..' rule, and the fallback.
- C (core comments): verified. ExternalIdentifiers.scala:8 and :234 and ExternalIdentifierSuite.scala:4 now say identifiers-v2, which matches identifiers.yaml:10. All three lines are doc comments. These files are untracked, so there is no git baseline to diff. I relied on that and on the 137/137 rerun.
- Nit (linkage-keys.md:28): verified. It lists all four resolver URL forms, matching identifiers.yaml:75, sc_datasets.py:123 and ExternalIdentifiers.scala:21-24. Line 32 now documents doi_cache_key.
- Regressions: none found. bash -n is clean on every touched script. The fetchers' URL encoding and invalid-DOI skipping are unchanged and still covered by tests 1 and 1a.
- Ownership: clean. git status shows only untracked paths under datasets/**, modules/core/** and docs/agent-runs/phase-03/**, with no tracked modifications.
VERDICT: APPROVE
FINDINGS:
- cosmetic | datasets/scripts/validate-datasets.sh:5 | the header comment still says "py_compile of the helper library", but line 31 now uses ast.parse | a misleading comment only; behavior is correct and writes no bytecode | dataset-engineer
ASSUMPTIONS: The rerun output in repair-02.md is accurate as the orchestrator observed it. The core comment changes are comment-only, which I judged from the current text because the files have no git baseline.
RISKS: `__pycache__/` is still not in .gitignore (optional, build-engineer). The validate-datasets step-6 gate covers datasets/ only. modules/core/src/test/resources/scholarchain/core/stable-id-oracle.py:6 documents `python3 -I` without -B. Running a script directly does not write its own bytecode, and sbt does not invoke it, so this has no current impact.
MANUAL ACTION REQUIRED: none
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator can present Phase 03 for human ratification. The cosmetic comment fix can be routed to dataset-engineer or deferred.

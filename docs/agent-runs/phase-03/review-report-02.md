# Phase 03 review report: code-reviewer, round 2 (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 03 review, round 2. Read-only adversarial re-review of the uncommitted datasets/** and modules/core/** tree against round-1 findings 1-10 (docs/agent-runs/phase-03/review-report.md), the human decisions and repairs recorded in docs/agent-runs/phase-03/repair-01.md, and the regression checklist in the work order.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
- `git status --porcelain --untracked-files=all` (also with `--ignored`), `git diff HEAD --stat`, `git ls-files -m`
- `find`, `ls -la`, `cat`, `head`, `grep`
- Read on every repaired file: ExternalIdentifiers.scala, StableIds.scala, Provenance.scala, Runtime.scala (QueryPlan, RunManifest), Graph.scala (MatchDecision), ConfigLoader.scala, Validation.scala (canonicalSet), CoreJson.scala (map codecs), ExternalIdentifierSuite, StableIdContractSuite, ValidationSuite, ConfigSuite (partial-placeholder test), stable-id-oracle.py, query-plan-v1.json, run-manifest-v1.json, sc_datasets.py (DOI, quoting, DOCTYPE and DTD-pin validators), identifiers.yaml, common.sh, fetch-dblp.sh, fetch-openalex.sh, fetch-opencitations.sh, fetch-crossref.sh, test-fetch-scripts.sh, run-validator-tests.sh, test_validators.py (DOI tests), dataset-manifest.yaml (dblp block), dblp.md, linkage-keys.md, the dblp sample headers and sidecar, and .gitignore.
- The guard hook blocked some piped or regex commands (xargs, sed, and grep patterns containing `|` or parentheses). I used Read instead. Nothing was retried in a variant form.

TEST RESULTS: not run (reviewer is read-only). The only evidence is what the orchestrator observed, cited from repair-01.md: `sbt -batch check` passed 137/137 on core and on core2_12, and `validate-datasets.sh` printed OK with "fetch-script tests: 9 passed, 0 failed". I could not run `python3 -I stable-id-oracle.py` because it is not on my allowlist. So I have not independently confirmed that the regenerated v2 constants (9c278a69…, 790ff6b9…, 53e89470…) are the oracle's output. I only confirmed that the Scala suite asserts them.

VALIDATION RESULTS (verification of round-1 findings):
1. Major, dblp dated DTD: FIXED.
   - fetch-dblp.sh:30-31 pins the DTD `dblp-2023-06-28.dtd` with sha256 03ec35cb…5f897d. It is fetched from the year directory (line 61), checked against the published MD5 and the pinned SHA-256 (lines 76-78), and refused if the DOCTYPE names a different DTD (lines 85-93).
   - The pinned values agree across fetch-dblp.sh:31, dataset-manifest.yaml:128/138-145/120/134, dblp.md:3/11 and repair-01.md: 13134 B, md5 96e4283e…, sha256 03ec35cb…, schema_version dblp-dtd-2023-06-28, and the stored object name.
   - The values are internally plausible. 28 Jun 2023 was a Wednesday, matching the recorded Last-Modified. The rolling DTD has the same byte count, which fits a comment that differs only by a date string of equal length ("May 10, 2023" vs "Jun 28, 2023").
   - Both samples declare the dated DTD. The validator checks it (sc_datasets.py:701-774) and has tests (test_validators.py:193-223, 533-536). test-fetch-scripts.sh:152-159 asserts that the script defaults equal the manifest pin.
   - Reverting the script to the rolling dblp.dtd would fail test-fetch-scripts.sh:125-138. I could not verify the upstream values themselves offline.
2. DOI idempotence: FIXED. Only the four resolver-URL forms are decoded (ExternalIdentifiers.scala:52-58). The round-1 input is pinned at ExternalIdentifierSuite:51-81 with a fixed-point loop; reverting to decoding bare names fails line 53.
3. Python/core DOI divergence: FIXED.
   - I compared sc_datasets.py:85-197 with ExternalIdentifiers.scala:48-132 step by step: surrogate rejection, Java-trim, ASCII-folded prefix order (URL forms, then `doi:`), strict %XX decoding with an identical end-of-string bound, strict UTF-8 including encoded surrogates, the ASCII `10(\.[0-9]+)+/.+` grammar, forbidden chars (Zs/Zl/Zp/Cc equals Java isWhitespace ∪ isSpaceChar ∪ isISOControl), and ASCII-only lowercasing.
   - Result: equivalent. Python's extra fixed-point guard at line 195 can never fire, and it is harmless.
   - Core's vectors are transcribed in test_validators.py:325-368. identifiers.yaml:16-29 states the regex dialect.
4. Partial placeholder: FIXED. `WholePlaceholder` is applied at ConfigLoader.scala:29/159 and enforced by envString:198-211. Tested at ConfigSuite:122-145 (prefix, suffix, double, padded).
5. Own-source provenance: FIXED. Provenance.checkOwnSource (Provenance.scala:117-137) is called at Bibliographic.scala:78 and 182. Tested at ValidationSuite:81-117, including the nested mention case and the allowed-enrichment case.
6. Canonical order: FIXED. Checks.canonicalSet (Validation.scala:117-126) is applied to Provenance.sources (by an injective key), sourceRecordIds, RunManifest.datasetSnapshots and inputRunIds. `Provenance.canonical` and `RunManifest.create` produce exactly what the validator accepts (distinct, then sorted with IdOrdering), and ValidationSuite:137-145 and 562-576 show this. Map keys are written sorted (CoreJson.scala:14-29).
7. Researcher anchor: FIXED, and it conforms to the decision (dblp > openalex > crossref > orcid > opencitations).
   - StableIds.scala:184-227 hashes the domain tag `scholarchain:researcher:v2`, the policyVersion, `anchor-source-priority-v1` and the anchor.
   - The oracle (stable-id-oracle.py:56-81) implements the same rule.
   - Tests StableIdContractSuite:112-171 include a crossref mention that sorts first joining the cluster, and a priority set that must equal SourceType.values, so a new source forces a decision.
8. OpenCitations DOI encoding: FIXED. All three fetchers use `sc_doi_url_quote`, which normalizes and then quotes with only RFC 3986 unreserved characters kept, plus `/` when requested. The stub-curl tests fail on raw `#?<>;` (test-fetch-scripts.sh:60-96).
9. QueryPlan audit: FIXED. `questionHash` is required, and `modelId`/`promptVersion` must be set together (Runtime.scala:191-243). Tested at ValidationSuite:482-498. The re-frozen query-plan-v1.json key order matches the case-class field order. Keeping the label "v1" is acceptable because nothing has been committed yet.
10. MatchDecision target: FIXED, and it conforms to the decision. A RESEARCHER decision needs `ResearcherId.isValid` and a WORK decision needs `WorkId.isValid` (Graph.scala:279-288). Tested at ValidationSuite:188-211, including `openalex:A123` and a bad ORCID checksum.
- Other recorded decisions:
  - OpenAlex author IDs are evidence only: ResearcherId.isValid rejects `openalex:` (StableIds.scala:229-233; test at line 187).
  - Work-ID order DOI > dblp > OpenAlex > OMID: StableIds.scala:149, tested at lines 64-81.
- API key handling:
  - The key is passed only through a `printf` builtin in a piped group into `curl --config -` (fetch-openalex.sh:86-90), so it is never on argv.
  - No script uses `set -x` or xtrace.
  - Logged URLs do not contain the key, and the only references in the repository are to the variable name.
- Ownership: clean. There are no tracked modifications. All untracked paths are under datasets/**, modules/core/** or docs/agent-runs/phase-03/**.

VERDICT: APPROVE. There are no unresolved critical or major findings. The three minor findings below should be routed, and finding A must be handled before the commit.

FINDINGS: severity | file:line | failure input | expected impact | owning agent

A. minor | datasets/scripts/tests/run-validator-tests.sh:4,8 together with datasets/scripts/tests/test_validators.py:25-26
   - Failure input: `export PYTHONDONTWRITEBYTECODE=1` has no effect because the tests run `python3 -I`, and -I implies -E, which ignores every PYTHON* variable. test_validators.py then loads sc_datasets through `importlib.util.spec_from_file_location`/`exec_module`, and that writes bytecode.
   - Observed: an untracked file `datasets/scripts/lib/__pycache__/sc_datasets.cpython-314.pyc` (74,660 bytes, timestamp 17:48, which matches the rerun) is present. It is not covered by .gitignore.
   - Impact: `git add datasets/` would commit an interpreter-specific binary. That is a distribution mistake and a stale artifact.
   - Fix (dataset-engineer): use `python3 -I -B`, or set `sys.dont_write_bytecode = True` before exec_module.
   - Human: delete the .pyc before committing.
   - Optional (build-engineer): add `__pycache__/` to .gitignore.

B. minor | datasets/scripts/fetch-crossref.sh:69; fetch-openalex.sh:127; fetch-opencitations.sh:79
   - Failure input: cache file names are built from the raw DOI with `tr '/:' '__'`, which is not injective. A DOI file containing `10.1002/a:b` and then `10.1002/a/b` maps both to `work-10.1002_a_b.json`. The cached-file reuse check (common.sh:86 and api_get) then returns the first DOI's JSON for the second DOI.
   - Separately, case variants or prefix variants of the same DOI create duplicate cache entries.
   - Impact: the wrong linkage record can be cached and sampled. This is the "wrong resource cached under the DOI's file name" part of round-1 finding 8, and the repair did not address it.
   - Fix: derive the name from the normalized DOI, for example `doi_url_quote(normalized, keep_slash=False)`, which is injective and filename-safe, or from its sha256.
   - Owner: dataset-engineer.

C. minor (cosmetic, non-blocking; the known leftover) | modules/core/src/main/scala/scholarchain/core/ids/ExternalIdentifiers.scala:8 and modules/core/src/test/scala/scholarchain/core/ids/ExternalIdentifierSuite.scala:4
   - Failure input: both say they mirror "identifiers-v1", but the code implements the identifiers-v2 DOI rule (v1 percent-decoded bare names).
   - Impact: documentation and contract drift only, with no behavior effect. A reader could take the v1 rule as core's rule.
   - Line 234 (ROR "UNVERIFIED in identifiers-v1") is still true under v2, but it should be relabeled at the same time.
   - Owner: domain-engineer.
   - A related nit: datasets/schemas/linkage-keys.md:28 lists the decoded forms as "`https://doi.org/` and `dx.doi.org`" and omits `http://doi.org/`. identifiers.yaml is authoritative and correct. Owner: dataset-engineer.

ASSUMPTIONS:
- The orchestrator-observed `sbt check` (137/137 on both Scala versions) and `validate-datasets.sh` OK results in repair-01.md are accurate. I did not observe them.
- The regenerated researcher-ID constants in StableIdContractSuite are the actual output of stable-id-oracle.py. The repair records that the vectors were regenerated, but no oracle output is archived.
- Upstream facts (DTD bytes and hashes, the 301 redirect, Last-Modified) are judged for internal consistency only.

RISKS:
- OpenAlex key transport: I could not verify offline that the OpenAlex API honors `Authorization: Bearer` rather than an `api_key` query parameter. If it does not, the key is silently unused. That is a functional issue only; there is no exposure.
- A key value containing `"` or `\` would be misparsed by curl's config syntax.
- The forbidden-character set relies on the Unicode tables of the JVM (Java 17, Unicode 13) and of Python (3.14, Unicode 16). Zs/Zl/Zp/Cc have been stable across those versions, but a future change to a Unicode category could split core and the dataset gate.
- Carried over from round 1 (not regressions): two dblp records sharing one DOI get the same workId; a dblp-only work's ID changes when it later gains a DOI; RunId reuse when `attempt` is not bumped.

MANUAL ACTION REQUIRED:
- Before committing, delete `datasets/scripts/lib/__pycache__/sc_datasets.cpython-314.pyc` (human), or have dataset-engineer fix finding A and re-run.
- Replay `python3 -I modules/core/src/test/resources/scholarchain/core/stable-id-oracle.py` and archive its output next to the suite constants in docs/agent-runs/phase-03/ (orchestrator or test-engineer).

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: the orchestrator routes finding A (with the human removing the .pyc, and optionally build-engineer updating .gitignore) and finding B to dataset-engineer, and finding C to domain-engineer (linkage-keys nit to dataset-engineer). These are non-blocking minors; a re-review is needed only for the repaired lines. Then the human ratifies and commits phase 03.

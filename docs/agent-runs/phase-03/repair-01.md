# Phase 03 repair 01

Trigger: code-reviewer round 1 (`review-report.md`), verdict REQUEST_CHANGES, 1 major and 9 minor findings.

## Human decisions (recorded by the orchestrator from the architect's answers, 2026-10-21)

| Question | Decision |
|---|---|
| Researcher ID anchor (finding 7) | **Source priority.** The anchor is the smallest mention ID among mentions from the highest-priority source present: dblp > openalex > crossref > orcid > opencitations. |
| MatchDecision.targetId for RESEARCHER (finding 10) | **ResearcherId only** (`orcid:` with a valid checksum, or `sc-researcher:`). Candidate external IDs belong in features or evidence. |
| OpenAlex author IDs as canonical researcher IDs | **Evidence only.** The spec's `openalex:A123` example is illustrative. |
| Work-ID preference order | **Confirmed:** DOI > dblp key > OpenAlex W > OMID. |

## Routing

| Finding | Severity | Owner | Result (per owner report) |
|---|---|---|---|
| 1 dblp dated DTD `dblp-2023-06-28.dtd` not pinned | major | dataset-engineer | Fixed. DTD pinned from https://dblp.org/xml/release/dblp-2023-06-28.dtd (→ drops.dagstuhl.de): 13134 B; published MD5 96e4283e71886dec2173718957293648 matches; sha256 03ec35cb34a4227572a0e89da407b06b6e44a6cc23e19cabc3b49b702a5f897d. `schema_version` is now dblp-dtd-2023-06-28. fetch-dblp.sh refuses a release whose DOCTYPE names a different DTD. The validator checks the DOCTYPE of every sample. The synthetic sample's DOCTYPE was aligned. |
| 2 DOI normalization not idempotent | minor | domain-engineer | Fixed. Only the four doi.org / dx.doi.org URL forms are percent-decoded; bare and `doi:` forms are taken verbatim. Prefixes are matched with ASCII-only folding, the digits must be ASCII, and the output is a fixed point. |
| 3 Python DOI normalizer diverges from core | minor | dataset-engineer | Fixed. It mirrors core's final rule, which the orchestrator relayed mid-task. identifiers.yaml was bumped to identifiers-v2 with an ASCII regex dialect, and core's test vectors were transcribed. |
| 4 Partial placeholder accepted for env-specific config keys | minor | domain-engineer | Fixed. The whole scalar must be exactly one `${SCHOLARCHAIN_...}` placeholder. |
| 5 Provenance may omit the record's own source | minor | domain-engineer | Fixed. WorkRecord and AuthorMention must name their own source and sourceRecordId in provenance. |
| 6 Non-canonical RunManifest and Provenance ordering accepted | minor | domain-engineer | Fixed. A new NON_CANONICAL_ORDER violation enforces distinct sorted order. Producers get `Provenance.canonical`. |
| 7 Researcher anchor unstable under enrichment | minor | domain-engineer | Fixed per the human decision. The anchor policy is `anchor-source-priority-v1` and the researcher domain tag is v2 (an ID formula change). The oracle vectors were regenerated. |
| 8 OpenCitations DOI not URL-encoded | minor | dataset-engineer | Fixed. A shared `doi_url_quote` is used by all three API fetchers. The new fetch-script tests use a stub curl and pass the mutation check. |
| 9 QueryPlan lacks model/prompt audit | minor | domain-engineer | Fixed. `questionHash` is required; `modelId` and `promptVersion` are optional but must be set together. `query-plan-v1.json` was re-frozen. |
| 10 MatchDecision.targetId unconstrained | minor | domain-engineer | Fixed per the human decision. RESEARCHER decisions require a valid ResearcherId; WORK decisions require a valid WorkId. |

Additional changes by dataset-engineer:
- `OPENALEX_API_KEY` was renamed to `SCHOLARCHAIN_OPENALEX_API_KEY` and moved off curl's argv, so it is passed via `curl --config -` on stdin.
- Known cosmetic leftover: a core doc comment still says identifiers-v1 (domain-engineer's file).

## Rerun evidence (observed by the orchestrator on the final tree)

`bash datasets/scripts/validate-datasets.sh` (tail):
```
fetch-script tests: 9 passed, 0 failed
== 5/5 bounded-by-default static check
bounded-by-default OK (every fetch script defaults to --metadata; every --full path is gated by --confirm-full-download)
validate-datasets: OK
```

`sbt -batch check` (filtered lines):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```

Next: code-reviewer round 2.

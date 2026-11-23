# Phase 15 agent report 28: dataset-engineer, repair 05 items 1-3 (dirty-tree preflight, redaction text, batch cross-checks)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: docs/agent-runs/phase-15/repair-05.md items 1-3 (review-report-07b findings 1-3), on top of work order 11.

## Summary

**1 (major): a dirty tree is now refused before any long step, and the venue lists live under `$W`.**
- New `preflight()` in `datasets/scripts/lib/sc_acquire.py`. All 8 return-file generators run it as their first statement: dblp-count, dblp-extract, bulk-fetch, filter-subset, collect-orcid-ids, orcid-extract, upload-manifest, raw-zone-compare.
- It refuses, with an actionable message:
  - any input file that resolves inside the repository checkout: venue lists, DOI lists, the ORCID archive, iD files, the dblp release;
  - a checkout that is not a git checkout;
  - a dirty tree (it lists up to 5 `git status --porcelain` lines).
  - The input check comes first and also holds when the tree rule is waived.
- `SCHOLARCHAIN_ALLOW_DIRTY_TREE=1` is for tests only. It lets a generator run, but the return files still record the true tree state, so validate-return still refuses them.
- New `sc_acquire.py preflight` subcommand. The runbook runs it at step 0 and again before the 57 GB ORCID download.
- Runbook (datasets/README.md):
  - step 0 adds the preflight and says to keep the checkout clean and put every created file under `$W`;
  - the STOP step says to save the lists as `$W/venues-v50.txt` and `$W/venues-v10.txt`;
  - step 2 now uses those paths.
- The manifest's `subset_extract_command` and the `subset-dblp.sh` help text say the same.
- **Correction:** my agent-report-23 said "The runbook covers this". That was not true for this path. It is covered now by the preflight and the corrected runbook.

**2 (minor): the redaction text now matches the code (I chose the text-matches-code option).**
- New constant `REDACT_RULE_TEXT`, used for `rule_text`: "Remove every email:email element ({http://www.orcid.org/ns/email}email) with its leading whitespace; the email:emails container is kept. The result must parse as XML and contain no email:email element, else the record is not written (redaction_failed)."
- The `redact_orcid` docstring, the manifest's `orcid.subset.redaction_rule` and `datasets/subsets/templates/orcid-extract.yaml` say the same.
- No text anywhere still claims "no element of that namespace".
- I did not strengthen the code. Treating any other element of the e-mail namespace as a failure would silently drop real records (counted as redaction_failed) for an unknown element.
- Test: the constant, the template and the manifest all carry the accurate wording. Behaviour is pinned too: the container is kept, and an email:email under another prefix fails.

**3 (minor): every uploaded JSONL batch is now checked against its record.**
- `_cross_checks` builds the expected batch set per prefix:
  - from the three 50K retrieval YAMLs: Crossref works, OpenAlex works, OpenAlex entities;
  - from every 10K entry of `filter-subset-v2-10k.yaml`: Crossref works, OpenAlex works and entities.
- It requires each uploaded `<entity>/<batch>.jsonl` in raw-zone-upload.yaml to have the recorded SHA-256 and size.
- It also refuses any JSONL in those prefixes that no record names, because a Hadoop glob would ingest it.
- This replaces the old Crossref-50K-only check.
- Three tamper tests: an OpenAlex 50K authors batch with the wrong SHA-256, a 10K Crossref batch with the wrong size, and a stray `works-99999.jsonl` in the 10K OpenAlex prefix.

**sbt.** I changed no Scala. I edited `datasets/dataset-manifest.yaml`, which the Stop hook counts as relevant, so I ran `sbt --client check` against the sbt 2.0 server that was already up. That started no second JVM.
- Note: at first I waited on PID 671458 (`timeout 3000 sbt --client check`). It was another agent's run, most likely storage-engineer's; it ended at 19:08:08.
- My own run was `sbtn ... check` (PID 685331). It ended at 19:20:04 and touched `.last-test-run`.

FILES CREATED: none in this repair (`preflight` is a new function and subcommand in an existing file).
FILES MODIFIED:
- datasets/scripts/lib/sc_acquire.py: preflight, cmd_preflight, the calls in 8 generators, REDACT_RULE_TEXT, docstring, batch cross-check
- datasets/scripts/tests/test_acquire.py: 3 new cases
- datasets/scripts/tests/test-subset-v2.sh: stub-git preflight cases, the input-inside-checkout case, 3 tamper cases, SCHOLARCHAIN_ALLOW_DIRTY_TREE for the shared dirty tree
- datasets/scripts/subset-dblp.sh: help text and range
- datasets/README.md: runbook steps 0, STOP, 2, 4
- datasets/dataset-manifest.yaml: redaction_rule, subset_extract_command
- datasets/subsets/templates/orcid-extract.yaml: rule_text

COMMANDS RUN:
- `python3 -I -B datasets/scripts/tests/test_acquire.py`
- `bash datasets/scripts/tests/test-subset-v2.sh`
- `bash -n` on subset-dblp.sh and test-subset-v2.sh, then the full gate, which runs `bash -n` on all 17 scripts
- `shellcheck -x` on 13 scripts
- `bash datasets/scripts/validate-datasets.sh`
- `sbt --client check`
- read-only `ps`, `grep` and `tail` to follow the runs
- A scratch Python file in the scratchpad inserted the preflight calls (asserting all 8 were inserted).
- No guard refusal in this repair. No network, AWS call or commit.

TEST RESULTS:
- `sbt --client check`: exit 0.
  - Totals 381, 381, 152, 492 (2 ignored), 405 (3 ignored), 215, 125, 137, 286, 15, contract 5, all "Failed 0, Errors 0".
  - "Test run scholarchain.hadoop.config.LocalRawZoneSuite finished: 0 failed, 0 ignored, 3 total".
  - "[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run" (19:20:04).
- subset-v2 unit tests: 22 passed, 0 failed.
- subset-v2 end-to-end tests: 41 passed, 0 failed (36 before; 2 preflight and 3 tamper cases added).

VALIDATION RESULTS:
- `validate-datasets.sh` exit 0:
  - validate-manifest: OK (5 datasets, 4 required, all 35 required fields present per dataset)
  - validate-samples: OK (21 sample files)
  - validator self-tests: 48 passed, 0 failed; subset-v2 unit tests: 22 passed, 0 failed; fetch-script tests: 24 passed, 0 failed; bounded-transfer tests: 28 passed, 0 failed; subset-v2 tests: 41 passed, 0 failed
  - bounded-by-default OK; no-bytecode OK
  - validate-return: OK (templates; 11 provenance files)
  - final line "validate-datasets: OK"
  - The two "WARNING tree_state dirty ... SCHOLARCHAIN_ALLOW_DIRTY_TREE=1 (tests only)" lines in the output are the expected test log.
- `shellcheck -x`: exit 0 on all 13 scripts.
- `bash -n`: OK.

VERIFIED SOURCES AND LICENSES: unchanged by this repair (agent-report-23).
UNVERIFIED ITEMS: unchanged (agent-report-23). The preflight relies on the laptop's `git status --porcelain` listing untracked files, which is git's default (reviewer's assumption, not re-checked).

ASSUMPTIONS:
- Text-matches-code is the right choice for finding 2. Strengthening the code would risk losing real records to an unknown element of the e-mail namespace.
- The human runs every generator from the clean clone.

RISKS:
- Any later untracked file in the checkout stops the next generator at once. That is intended; the fix is to move the file under `$W`.
- Open, not fixed (outside items 1-3, a reviewer RISK): `fetch-openalex.sh` cannot pass `--max-requests` through, so an entity set above 150,000 is refused before any request (fail-closed). It is a one-line addition if wanted.

MANUAL ACTION REQUIRED:
- Orchestrator: route the repaired lines to the code-reviewer re-review (sc_acquire.py preflight, the 8 call sites, REDACT_RULE_TEXT and the batch cross-check; README runbook steps 0, STOP, 2, 4; the manifest's redaction_rule and subset_extract_command).
- Human: no new action. The runbook now says to keep the venue lists under `$W`.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer re-review of the repaired lines, then human ratification of commit C2

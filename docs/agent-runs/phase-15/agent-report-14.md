# Phase 15 agent report 14: experiment-engineer, repair 04 (review-report-06 findings 2 and 3)

Archived by the orchestrator on 2026-11-20, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 15 repair 04, experiment-engineer part. Fixes review-report-06 findings 2 and 3 (docs/agent-runs/phase-15/repair-04.md). No AWS calls, no runs, no commits. Writes only under experiments/**.

FILES CREATED: none in the repository. The scratch mutation copy is under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/rev/ and is not part of the repo.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/experiments/README.md
  - Finding 2 (old line 144). "Expected plan" now says that against the deploy 14 state, `aws_appautoscaling_policy.requests["query-api"]` is a **create** with target_value 4, not an in-place update, because deploy 14 has no autoscaling resources. It also says the cpu policy and the scalable target are creates and the `service_autoscaling` output is new. An in-place 10 -> 4, with managed-alarm replacement, would happen only against a C1' state applied without this change.
  - Finding 3, the README part (old line 597). The `firstAttemptBoundNote` row now matches what the field contains: the D design bound (8 first attempts per minute; fast-failure retries can add more), calendar-minute Sums that are null unless the series has 60 s periods, the caveat about sliding windows, and that throttled attempts are in InvocationThrottles. It says explicitly that the note does not state the scope. A new `scope` row says the account-wide, per-model-ID coverage (other callers count) is in the `scope` field, along with the list-price estimate caveat.
  - The sentence after the table now reads "retries, faster first attempts and other callers in the account can all add calls".
  - New paragraph in the "derive.py v7" section recording the repair 04 rewording and why the version stays v7.
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py (summary.md line, about lines 1840-1844). The causal clause "so retries or other callers added calls" is replaced by "; retries, faster first attempts or other callers can add calls; this is a measured comparison, not a cause". The new line in summary.md:
  `(maximum N; the D design allows 8 first attempts per minute; retries, faster first attempts or other callers can add calls; this is a measured comparison, not a cause). See bedrock_per_minute.csv.**`
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py (test_synthesis_invocations_compared_with_first_attempt_bound). No existing assertion matched the old clause; the tests only matched the line prefix. I added an assertIn on the full new line and an assertNotIn for "added calls". The test count stays at 27.

GENERATOR VERSION: kept at `scholarchain-experiment-derive-v7`.
- No summary.json field, CSV, plot, derived-manifest field or raw format changed. Only the summary.md text changed.
- No v7 derived output exists yet. `grep -rl --include=*.json derive-v7 experiments` returned nothing, and no experiments/*/raw or experiments/*/derived directory exists. So no two different v7 summary.md files can exist.

COMMANDS RUN:
- Read the work order, review-report-06, and the target lines (sed/grep).
- Edited with the Edit tool and one python3 heredoc replacement on README.md, with exact-count asserts.
- `grep -rl --include=*.json "derive-v7" experiments`: no output.
- `ls -d experiments/*/raw experiments/*/derived`: neither exists.
- One combined read-only grep/find command was refused by guard-dangerous (a `*/raw/*` find pattern combined with other commands). I did not retry it and split the checks as shown above.
- Mutation check in a scratchpad copy: putting the old causal wording back into derive.py made test_derive.py fail ("Ran 27 tests ... FAILED (failures=1)").
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` in the repository.

TEST RESULTS (exact tail of the output; all 27 test lines above it end in "... ok"):
```
test_synthesis_invocations_compared_with_first_attempt_bound (__main__.DeriveTests.test_synthesis_invocations_compared_with_first_attempt_bound) ... ok
test_time_parsing_and_format (__main__.DeriveTests.test_time_parsing_and_format) ... ok
test_unrecovered_episode_is_reported (__main__.DeriveTests.test_unrecovered_episode_is_reported) ... ok

----------------------------------------------------------------------
Ran 27 tests in 0.192s

OK
```
`sbt check` was not run. It is not part of this work order; infra-engineer runs the final ./scripts/check.sh after both repairs.

VALIDATION RESULTS: the mutation check above shows that the new assertion fails if the causal clause comes back.

RUN RECORDS: none. There were no runs, so there is no manifest execution, commit SHA, snapshot, Region, start/end time or run ID.
RAW RESULT LOCATIONS: none. No raw results exist or were touched.
DERIVED RESULTS AND LIMITATIONS: no derived results were produced. The text change affects future summary.md files only.
COST: USD 0, no AWS calls.

ASSUMPTIONS:
- The deploy 14 facts (no autoscaling resources, `service_autoscaling` output absent) are as review-report-06 verified them. I did not inspect AWS.

RISKS:
- No manifest parameters or bounds changed.
- The d-query-scaling "(now 10)" staleness that review-report-06 mentioned is out of scope here and was not changed.

MANUAL ACTION REQUIRED: none from this part. At S3-backend plan review, the human checks for creates (not an update), as README line 144 now says.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: infra-engineer fixes finding 1 and runs the final ./scripts/check.sh. The orchestrator checks the diff (agent-report-14.md for this part). Then the human reviews and commits C1'.

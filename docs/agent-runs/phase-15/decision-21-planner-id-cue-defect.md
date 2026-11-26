# Phase 15 decision 21: the planner ID-after-cue defect is documented, not fixed; e0 measures it

Recorded by the orchestrator on 2026-11-26 from the human architect's words: "Lets just document it for now. as part of the experiment".

## The defect
- **Found by:** experiment-engineer (agent-report-133); confirmed by code-reviewer (review-report-40).
- **Owner:** rag-engineer.
- **Mechanism** (modules/rag/.../QueryPlanner.scala):
  - The ID pass (IdToken, line 375) finds the full `sc-researcher:…` or `orcid:…` ID.
  - The person-cue pass (PersonCues, lines 401-411; the `Ref` word pattern at line 396 excludes ':') captures only the fragment before the colon, `sc-researcher` or `orcid`, after cues such as "coauthors of", "worked with" or "research of".
  - `coveredBy` (lines 270-275) tests `ids.exists(text.contains)`, meaning "does the fragment contain an ID". A prefix of an ID does not, so the fragment becomes an unparsed name (line 285), and the workflow abstains (CollaborationWorkflow.scala:292).
- **Effect:** an ID-form subject right after a person cue gets an abstention instead of an answer. Name-form questions, and ID questions without a cue (for example "how many distinct coauthors does <ID> have"), are unaffected. It fails safe: an abstention, never a wrong answer.
- **Proposed fix (not applied):** also treat a fragment as covered when a found ID starts with it, or when the cue match overlaps an ID token's span; add planner tests. It would need rag-engineer, review, the check, an image rebuild, and a plan and deploy.

## Decision
- No fix before the e0 run or in Phase 15. The defect is reported as a measured negative result (spec :2139).
- e0 probe q11 ("coauthors of <ID>") is expected to abstain because of this defect. q33 (an ID with no cue) is the control and is expected to answer. derive reports the probes separately from the overall means (review-report-40 risk).
- documentation-engineer carries the mechanism and the proposed fix into the known-defects and limitations sections in Phase 17.

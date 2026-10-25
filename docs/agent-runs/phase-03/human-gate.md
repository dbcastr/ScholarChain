# Phase 03 human gate: define contracts, configuration, and dataset manifests

## What I reviewed
- Reviewed all sample data collected from databases. Also checked all fake sample data created for sake of testing.
- Checked all files created included datasets and files in core directory.
- Reviewed all tests that were written.


## Checks performed 
- Checked each record had provenance.
- Checked all sources, liscence, and identifier of all datasets.
- Wire-format contract tests passed.
- Dataset manifest validation passed.
- Pair ordering and time-window tests pass.
- Checked sample scripts don't silently download large files,

## Decisions made in this phase
- Selected DBLP, OpenAlex, ORCID Crossref, and OpenCitations (used mainly for author matching)

## Code
ACCEPTED. No manual edits. Also accepted repairs.

## Remaining risk
- Still have to test on larger amounts of data from databases.
# Phase 04 human gate: implement the ScholarChain Hadoop MapReduce pipeline

## What I reviewed
- Reviewed all Hadoop jobs created and reviewed if logic made sense
- Reviewed all tests per hadoop job to make sure cases are valid
- Reviewed normalizers make sense for each data set


## Checks performed 
- Checked that real MapReduce jobs execute. (using sample data in integ tests)
- Checked DBLP parser handles record boundaries correctly (unit tests)
- Checked pair generation passes hand-checkable papers with 1, 2, 3, and larger author lists 
    (test exists for this)
- Counters and reject outputs are visible (viewed through integ test logs)
- Repeated runs with the same input produce equivalent logical output through tests.
- Sample results contain provenance (viewed)
- Also checked that test engineer adds adversarial XML, Unicode, missing-field, duplicate-ID, common-name, and
    giant-team cases

## Decisions made in this phase
- Pipeline design
- Which datasets are normalized
- Large team value threshold for now is 10 (may be adjusted later)

## Code
ACCEPTED. No manual edits. Also accepted repairs.

## Remaining risk
- Still have to ingest on larger amounts of data from databases.
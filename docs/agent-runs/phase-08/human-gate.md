# Phase 08: create embeddings and populate S3 Vectors

## What I reviewed
- Reviewed all files created
- Reviewed agent reports and deffered some tests for future AWS phases
- Had to enforce agents to only work in their given directories, S3 cleanup for later in the project
- Checked the preamble for Bedrock LLM that will answer ScholarChain answers.
  Preamble includes delimiters to defend against possible malicious prompt injection in database sources.

## Checks performed 
- Long text is not stuffed into vector metadata. Key is computed from text hash.
- The embedding model version is stored (in metadata)
- Source text or generated profile content can be fetched from the vector result through its ordinary S3 pointer (hash and runID must match vector. tests exist for this in smoke suite)
- Smoke tests pass
- Exact counts, shortest paths, components, and bridge metrics come from graph or metric stores, not vector similarity (verified by text suite tests)
- Cost and object counts are reported 
(current estimate cost for 10k ingestion run: $0.15 typically and under $0.65 worst case)
  
## Code
ACCEPTED. No manual edits. Also accepted repairs.

## Remaining risk/limitations
- AWS infrastructure still has to be setup.
- Moving ingesting of 10,000 vector later for when infrastructure is setup.
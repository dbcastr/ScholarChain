# Phase 05 follow-up report: hadoop-engineer (local run on er-gold-v1)

Archived verbatim by the orchestrator.

STATUS: COMPLETE
OWNER: hadoop-engineer
WORK ORDER: Phase 05 follow-up. Create a new Hadoop config for the er-gold-v1 sample, run the local bounded pipeline, and report the candidates. No review queue and no ER change.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/config/hadoop-local-er-gold.yaml. It is a copy of hadoop-local-bounded.yaml. A header comment was added and exactly three inputs changed:
  - dblp: ["dblp/*.xml", "er-gold-v1/dblp/*.xml"]
  - crossrefWorks: ["crossref/*.jsonl", "er-gold-v1/crossref/*.jsonl"]
  - openalexWorks: the two existing entries plus "er-gold-v1/openalex/works-er-sample-v1.jsonl"
  - Every threshold and bound is identical (checked with diff), including maxBlockSize 50 and maxPairExpansionTeamSize 100.
FILES MODIFIED: none. hadoop-local-bounded.yaml is untouched, no Hadoop code changed, and no dataset or ER file was touched.

COMMANDS RUN:
- `pgrep` for sbt, then `sbt --client "export hadoop/Test/fullClasspath"` to get the classpath. Hadoop dependencies are Provided, so the Test classpath is needed.
- Plain `java -cp <classpath> scholarchain.hadoop.pipeline.PipelineDriver --config modules/hadoop/config/hadoop-local-er-gold.yaml --code-version 46cc1a3a44bdd576cad4acf95297e42886e3192e --attempt 1`. Exit 0.
  - Env: SCHOLARCHAIN_HADOOP_INPUT_ROOT=<repo>/datasets/samples, SCHOLARCHAIN_HADOOP_OUTPUT_ROOT=<scratch>/hadoop-er-gold, SCHOLARCHAIN_DBLP_DTD_DIR=<repo>/modules/hadoop/src/test/resources/scholarchain/hadoop/dtd.
  - The DTD is the test-resource copy. No other copy of dblp-2023-06-28.dtd exists in the repo.
- Python (`-I`) analysis scripts over the output, in the scratchpad.
- A second run into a separate scratch directory for the determinism check (see below).
- `sbt --client check`, twice. The first attempt got "sbt server disconnected" (exit 1) after the entityResolution and core tests had passed. The retry on the same server passed with exit 0.

TEST RESULTS: `sbt --client check` final lines, exit 0 (retry run):
```
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130      (entityResolution)
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101      (hadoop)
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135      (adversarialTests)
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3          (contractTests)
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 317 s (0:05:17.0)
```
I added no test, because no code or committed config changed.

VALIDATION RESULTS:
- Run ID: run-0e19bb9a2e11ccc4e3a458a91618af4541384074ada95c13f26787724d82b5c3
- Run directory: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/hadoop-er-gold/run=run-0e19bb9a2e11ccc4e3a458a91618af4541384074ada95c13f26787724d82b5c3/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20
  - A symlink to it is at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/runlink.
  - Candidates are in candidates/match-candidates/part-r-0000{0,1}. The graph export manifest is graph-export-manifest.json in the run directory.
- All 5 stages ran. Reject reconciliation is true (14 emitted, 14 written).
- Determinism: I ran the same config and code version into a second scratch output root, /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/hadoop-er-gold-repeat/. It gets a different run ID because the output root is part of the config hash. All 14 part files for candidates, works, mentions and team pairs were identical after masking the run ID. That extra directory is also under the scratchpad. I could not delete it because the guard blocked recursive rm. It is harmless.

COUNTERS AND REJECTS:
- Normalize:
  - dblp: 76 input, 67 accepted, 9 rejected.
  - Crossref: 57 input, 57 accepted.
  - OpenAlex: 65 input, 65 accepted.
  - OpenCitations: 134 accepted, 2 rejected.
  - ORCID: 7 input, 5 accepted, 2 rejected.
  - Written: works 180, mentions 382, venues 87, institutions 62, topics 132, citations 134, profiles 7, rejects 14.
- Rejects (14): dblp UNSUPPORTED_RECORD_TYPE 6, dblp NO_AUTHORS 2, dblp MISSING_YEAR 1, dblp INVALID_ORCID 1, OpenCitations IDENTIFIER_CONFLICT 2, ORCID_ERROR_DOCUMENT 1, ORCID MISSING_NAME 1. None is a silent drop.
- Identifiers: 96 groups, largest group 6 (orcid:0000-0000-0000-001X).
- Blocking: 357 blocks, 754 candidate drafts, 163 EXACT_ID_PAIR_SKIPPED, 51 singleton blocks.
- Candidates: 754 drafts in, 359 DUPLICATE, 395 RESEARCHER.MATCH_CANDIDATES.
- Teams: 67 teams, 132 authorships, 202 pairs emitted, 41 single-author teams, 2 LARGE_AUTHOR_TEAM (size 11-20), 113 skipped as non-team sources.
- Oversize blocks: 0. There is no oversize counter in any report. Largest block 7 (R|ilsa|v), against maxBlockSize 50.
- Oversize teams: 0 over maxPairExpansionTeamSize 100. Largest team 12 (doi:10.1007/978-3-319-18164-6_30). Largest pair expansion 66 for the same DOI.
- dblp truncated records 0, oversize records 0.

MATCH CANDIDATES (395 in total, all RESEARCHER, 0 WORK, all candidateIds unique):

| Source pair | All | Both sides non-synthetic | Of those, same work | Of those, different work |
|---|---|---|---|---|
| crossref+dblp | 124 | 105 | 100 | 5 |
| crossref+openalex | 133 | 133 | 129 | 4 |
| dblp+openalex | 105 | 105 | 100 | 5 |
| crossref+crossref | 10 | 6 | 4 | 2 |
| dblp+dblp | 17 | 2 | 0 | 2 |
| openalex+openalex | 6 | 6 | 4 | 2 |
| Total | 395 | 357 | 337 | 20 |

- Synthetic means the source record ID is in a synthetic sample's ids.tsv (dblp-synthetic-coauthorship and works-synthetic) or contains "synthetic". OpenAlex has no synthetic sample.
- Comparison with the earlier 86 candidates (48 non-synthetic): non-synthetic candidates are 357 now, so 309 more than before.
- Cross-source same-work pairs without a synthetic side: 329 now (100 + 129 + 100). dataset-engineer predicted about 319 (274 new plus 45 existing). So the new files give about 284 new same-work pairs against the 274 estimate (+3.6%), and the total is 329 against 319. The estimate held. maxBlockSize 50 and the pair bounds caused no loss.
- The 357 figure includes 8 same-source same-work pairs and 20 different-work (name-collision) pairs. Whether those are eligible for gold is the matcher's and ER's call. I only checked the synthetic flag.
- Eligibility beyond the synthetic flag is ER's rule and I did not apply it. If it matches the old 48 of 86 rule, about 357 should qualify, well over 200.

ASSUMPTIONS:
- No bound was changed. None was needed, since the largest block is 7 and the largest team is 12.
- The code version is the 46cc1a3a... SHA you specified, although HEAD is now 1c35480. The run ID embeds that SHA and the output root.
- Because the run ID depends on the output root, ER must use this exact run directory. A fresh run elsewhere gives a different run ID and a different queue item hash.
- The DTD directory used is the test-resource copy, the same one earlier agents used.

RISKS:
- The run lives in /tmp scratch and is not in the repository. It is lost if the scratchpad is cleaned.
- The sample is reference-work heavy (dataset-engineer's note). The long author lists give the largest team of 12.
- `sbt --client check` dropped its connection once and passed on retry. I do not know the cause. It may be the shared server, or the post-edit hook starting a second one.

MANUAL ACTION REQUIRED: none from me. The human still owns DQ-09, the open dataset ratification gate.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
OUTPUT PATHS: see VALIDATION RESULTS. Logs are in the same scratchpad: er-gold-run.log, er-gold-run2.log, check.log and check2.log. The analysis script is an.py. The classpath is hadoop-cp.txt.
NEXT GATE: entity-resolution-engineer runs ResolveCli on the run directory above, then ReviewQueueCli --samples datasets/samples to regenerate the queue. Human review of hadoop-local-er-gold.yaml and commit follow.

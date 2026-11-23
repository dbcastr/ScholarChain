# Phase 15 agent report 35: dataset-engineer, work order 15 (proposed V50 and V10 venue lists, DQ-10)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report. The input is the human's count pass, run on the laptop at C2 (ae04d88) with a clean tree.

I've written both lists to the scratchpad. **V10 has 10,621 works (+6.2% over the 10,000 target) and V50 has 50,781 (+1.6%), in the default 2010-2026 window.** The community is data management plus data mining, with the SIGMOD/VLDB venues as V10. Every V10 stream is also in V50. A check script confirmed the files are sorted and unique, use the `journals/<x>` / `conf/<x>` form, exclude journals/corr, and that V10 sits inside V50.

All counts are exact. Besides the two named inputs, I also read the two full count tables the count pass left under `$HOME/scholarchain-cache/subset-v2/work/dblp-count/`. Their SHA-256 values match `dblp-count.yaml`, and they give exact per-year counts, so the window splits below are exact. Nothing in the cache was changed.

**Year window: keep 2010-2026.** It is the only window the count pass covered, so it is the only one with exact numbers. The catch is that the 2003-2014 graph window only gets 2010-2014 data: 21% of V50 and 22% of V10. Filling that window would mean rerunning `--count --years 2003-2026` and shrinking the lists.

## V50 (`venues-v50.txt`, 15 streams)
```
conf/cikm
conf/edbt
conf/icde
conf/icdm
conf/kdd
conf/sigmod
conf/wsdm
journals/datamine
journals/is
journals/pacmmod
journals/pvldb
journals/tkdd
journals/tkde
journals/tods
journals/vldb
```

## V10 (`venues-v10.txt`, 5 streams, all inside V50)
```
conf/sigmod
journals/pacmmod
journals/pvldb
journals/tods
journals/vldb
```

## Summary tables
| | V10 | V50 |
|---|---|---|
| Streams | 5 | 15 |
| Works 2010-2014 | 2,347 | 10,866 |
| Works 2015-2026 | 8,274 | 39,915 |
| Works 2020-2026 | 5,726 | 27,672 |
| **Total works 2010-2026** | **10,621** | **50,781** |
| DOI share / expected DOI count | 0.923 / 9,802 | 0.964 / 48,953 |
| Author mentions | 49,064 (4.62 per work) | 228,263 (4.50 per work) |
| ORCID share (of mentions) / mentions with `orcid=` | 0.318 / 15,621 | 0.421 / 96,188 |
| Estimated distinct ORCID iDs | about 4,000-6,000 (estimate) | about 25,000-40,000 (estimate) |

The distinct ORCID iD figures are estimates, not measurements. They assume 2.5-4 ORCID-carrying mentions per distinct iD; the exact numbers come from the `--extract` pass. All other figures are exact.

Works per year never drop below 416 for V10 or 1,915 for V50, so every year is covered. 2026 is a partial year (823 and 3,868 works).

## Per-stream figures (2010-2014 / 2015-2026 / total; DOI share; ORCID share; mentions per work)
- journals/pvldb: 1082 / 3835 / 4917; 0.834; 0.139; 4.80
- conf/sigmod: 912 / 2409 / 3321; 1.000; 0.328; 4.43
- journals/pacmmod: 0 / 1160 / 1160; 1.000; 0.987; 4.79 (SIGMOD research papers since 2023)
- journals/vldb: 202 / 632 / 834; 1.000; 0.368; 4.53
- journals/tods: 151 / 238 / 389; 0.992; 0.460; 3.67
- conf/icde: 1001 / 4074 / 5075; 1.000; 0.181; 4.58
- journals/tkde: 873 / 4517 / 5390; 1.000; 0.700; 4.72
- conf/edbt: 579 / 1540 / 2119; 0.738; 0.162; 3.80
- journals/is: 320 / 1172 / 1492; 1.000; 0.465; 3.73
- conf/kdd: 1126 / 6522 / 7648; 0.981; 0.594; 5.29
- conf/icdm: 1612 / 3937 / 5549; 1.000; 0.201; 3.89
- conf/wsdm: 397 / 1774 / 2171; 0.983; 0.500; 4.21
- journals/tkdd: 120 / 1236 / 1356; 0.996; 0.681; 4.49
- journals/datamine: 207 / 907 / 1114; 1.000; 0.404; 3.65
- conf/cikm: 2284 / 5962 / 8246; 0.968; 0.449; 4.31

## Why this community
- **It matches the benchmark.** The RAG fixtures (`modules/rag/src/test/scala/scholarchain/rag/RagFixtures.scala` and `benchmark-queries-v1.json`) assume the topics "Query optimization", "Join ordering", "Graph neural networks" and "Community detection". They also use a "Database Systems Laboratory" institution and a databases community. Data management plus data mining covers both the database topics and the graph-mining topics.
- **V10 is the flagship core.** It is SIGMOD (conf/sigmod, plus PACMMOD from 2023), PVLDB, the VLDB Journal and TODS.
- **V50 adds closely related venues.** These are the second-tier database venues (ICDE, TKDE, EDBT, Information Systems) and the main data-mining venues (KDD, ICDM, WSDM, TKDD, DMKD). CIKM spans databases, information retrieval and knowledge management, which gives real cross-community bridges for the bridge and community questions.
- **Team sizes are small.** The highest average is 5.29 mentions per work (KDD), so no stream should inflate entity-resolution blocks.
- **Left out on purpose:**
  - conf/vldb has a 0.25 DOI share.
  - journals/debu and conf/cidr have no DOIs.
  - DASFAA, SDM, PAKDD, KAIS, PODS, ICDT and SSDBM would overshoot the target, or bring low ORCID shares for little gain.
  - ICML, IJCAI and NeurIPS have almost no DOIs.

**Rejected alternative: bioinformatics** (Bioinformatics, PLOS CB, BMC Bioinformatics, BIBM, TCBB, NAR). It would match the "protein structure prediction" topic and has good DOI coverage. But NAR averages 9.27 authors per work and Database averages 7.45, which would inflate entity-resolution blocks. BIBM's ORCID share is only 0.147, and that community fits the database and graph questions poorly.

## Things to weigh before approving
1. **V10's ORCID share (0.318) is lower than V50's (0.421).** PVLDB, the biggest V10 stream, is at 0.139. The ORCID coverage of the 10K graph will lean on SIGMOD and PACMMOD.
2. **PVLDB's DOI share is 0.834,** so about 816 V10 works can't be looked up in Crossref or OpenAlex by DOI.
3. **Two optional tweaks:**
   - Dropping journals/tods brings V10 to 10,232.
   - Adding conf/pods and conf/icdt (465 and 428 works) brings V10 to 11,514, which is beyond +10%, so I'd leave them out.
4. **Team size is only checked on average.** The tables have no per-work maximum, so extreme individual papers can't be ruled out until extraction.

## Report contract
```text
STATUS: COMPLETE
OWNER: dataset-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-15-dataset.md (propose V50 and V10 venue lists, DQ-10)
FILES CREATED:
  /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/venues-v50.txt (sha256 7bf0f734c802a19feefb69683a5b5ee4b901a10fe66d7d2b90b09f91b4c5be84)
  /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/venues-v10.txt (sha256 3958324585dffa8cb26660781179089f635a0eee6418eeb4a2af77ea597420ea)
  Helpers, scratchpad only: look.py, stats.py, peryear.py, check.py (same scratchpad directory)
FILES MODIFIED: none (no repository writes; nothing under $HOME/scholarchain-cache changed)
COMMANDS RUN:
  - Read the work order, the subset-dblp.sh header, sc_acquire.py read_venues and count code, and the RAG fixtures and benchmark queries (all read-only).
  - sha256sum of dblp-stream-summary-top.tsv, work/dblp-count/dblp-stream-summary.tsv and work/dblp-count/dblp-stream-year.tsv: all three match dblp-count.yaml.
  - python3 -I scratchpad scripts (look.py, stats.py, peryear.py, check.py) over those tables.
  - No network, no sbt, no commits.
TEST RESULTS: not applicable (no code change; sbt excluded by the work order)
VALIDATION RESULTS: check.py printed "ok: format, sorted, unique, no corr, V10 inside V50; 15 5". The totals were recomputed from the written files and match the tables above.
VERIFIED SOURCES AND LICENSES: the source is dblp-2026-10-03.xml.gz; dblp-count.yaml records MD5 cbd329100ea1bbb2873fa2f6d414ea00 as both published and computed. No license facts were changed.
UNVERIFIED ITEMS: the distinct ORCID iD counts (estimates; exact numbers come from --extract); per-work maximum team size (not in the count tables).
ASSUMPTIONS: 2.5-4 ORCID-carrying mentions per distinct iD (for the estimate only); the DBLP stream keys reflect the venues as named (conf/sigmod includes companion and demo tracks).
RISKS: V10's ORCID share is 0.318; 2010-2014 is only about 21% of each list, so the 2003-2014 window is thin; 2026 is partial; PVLDB's DOI share is 0.834.
MANUAL ACTION REQUIRED: the human approves or edits the lists and the 2010-2026 window, copies the approved files into $W (outside the repository), and runs subset-dblp.sh --extract --v50 $W/venues-v50.txt --v10 $W/venues-v10.txt. Optionally rerun --count --years 2003-2026 if fuller 2003-2014 coverage is wanted.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: dataset validation tests and manifest review, then human ratification (human approval of the venue lists and window before --extract)
```

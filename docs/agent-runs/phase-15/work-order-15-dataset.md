# Phase 15 work order 15: dataset-engineer, propose the V50 and V10 venue lists (DQ-10)

Issued by the orchestrator on 2026-11-22. Decisions: decision-07 and decision-08. C2 is committed as ae04d88 with a clean tree.

## Input (the human's count pass, already run on the laptop)

- `$HOME/scholarchain-cache/subset-v2/return/subset-v2/dblp-count.yaml`
- `$HOME/scholarchain-cache/subset-v2/return/subset-v2/dblp-stream-summary-top.tsv`
  - the top 1500 streams, by year, with DOI and `orcid=` shares.
- The human's console summary: 12,998,506 records, 6,389,132 eligible works in 2010-2026, 6,923 streams. The release MD5 cbd329100ea1bbb2873fa2f6d414ea00 was verified against the published value.

## Task

Propose two venue lists for the human to approve. Each is one `journals/<x>` or `conf/<x>` stream per line, in the format subset-dblp.sh `--extract` expects.
- **V50:** about 50,000 eligible works in the year window.
- **V10:** about 10,000 eligible works. Every V10 line must also be in V50.
- **Year window:** recommend one. The default is 2010-2026.

## Selection criteria, in priority order

1. **One coherent research community,** so that the coauthor graph is dense and connected and the benchmark question classes have substance: paths, components, communities, bridges, temporal change across the windows 2003-2014 and 2015-2026, topics and institutions. Prefer a family of related venues, for example one subfield's main conferences and journals. Check the RAG benchmark fixtures in modules/rag (read-only) for the topics the questions assume, and prefer a community that fits them.
2. **V10 is the dense core of V50:** the flagship venues of the same community, so that the 10K and 50K graphs are comparable and nested.
3. **A high DOI share,** which drives Crossref and OpenAlex coverage, and a high `orcid=` share, which drives ORCID coverage. Report both shares for each list.
4. **Coverage of both graph windows:** works in 2010-2014 as well as 2015-2026.
5. **Exclusions:** journals/corr (refused by the tool); venues with extreme team sizes that would inflate ER blocks; non-research streams.
6. **Hit the targets within about ±10%,** using the exact counts from the TSV for the chosen window.

## Output

- Write the two proposed files to your scratchpad, /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/venues-v50.txt and venues-v10.txt, and print both lists in full in your report.
- Give a short table per list:
  - streams;
  - works per window;
  - total works;
  - DOI share and ORCID share;
  - the expected DOI count and an estimated ORCID iD count;
  - an estimated mention count, if the TSV allows it.
- State the community you chose and why, and one alternative you rejected.
- Do not write anything into the repository and do not touch the files in `$HOME/scholarchain-cache`. The human copies the approved files into `$W`.
- No downloads, no network, no commits. Read-only, apart from the two scratchpad files.

End with the common report contract (docs/agents.md section 10).

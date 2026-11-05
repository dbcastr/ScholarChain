# Phase 09 repair 03: rag-engineer adopts the core and storage ports

## Finding routed

- Source: storage-engineer, agent-report-03.md, `STATUS: COMPLETE`, BLOCKED-ON none.
- storage-engineer implemented:
  - the storage fixture `ragRuntime` section;
  - `ResearcherNameIndex` and `ResearcherNameCandidate`, with the loader, the in-memory fake, and the DynamoDB adapter in EntityLinkCache (access patterns EL4 and EL5);
  - `MetricsReader.metricsWithCommunitySize`;
  - public `GraphReader.works`;
  - `QueryAuditRepository` in the EvidenceBundle table (EB4, immutable, no TTL).
- Observed `sbt -batch check` exit=1:
  - storage passes 284/284 (2 ignored).
  - The only failing task is rag/Test/test: 81 failures, all `ConfigError(ragRuntime,required key is missing)` (the known missing rag fixture section).
- The optional `CommunityReader` was not added, because the `communities` and `community-edges` Spark datasets are not in the verified load export that storage loads.

## Orchestrator scoping decision

- `CommunityReader` is not routed in this phase. Routing it would need spark-engineer (load-export change) and then storage-engineer again.
- The CommunityAnalystAgent requirements on cross-community edges and neighbouring communities are served by rag's existing bounded cross-community view (CROSS_COMMUNITY_COAUTHORS), now with community size from `metricsWithCommunitySize`.
- This is a gap the human architect should accept or reject at the gate.

## Owner and change

- rag-engineer, fresh context:
  - add the rag fixture `ragRuntime` section (agent-report-02.md, item 2);
  - replace `RagRuntimeSettings` with `config.ragRuntime`;
  - replace the rag-local `QueryAuditRecord` and its parts with the core types, and the local `NameKey` with core `NameKey.of`;
  - drop the "no-model" sentinel;
  - adapt `ResearcherDirectory` to `ResearcherNameIndex`;
  - use `metricsWithCommunitySize`, `GraphReader.works`, and `QueryAuditRepository.putChecked`;
  - address the risks domain-engineer raised (monotonic timings, sanitized and truncated issue messages);
  - reach a passing `sbt check` with markTestRun.

## Pending routing

- code-reviewer reviews the whole phase diff.

# Graph checks (graph-checks-v2), run p16-graph-integrity-r1

Run status: SUCCEEDED. Measured values only; interpretation is not part of this file.

Pass rates: Clopper-Pearson 95 % (Wilson when n >= 10). Sampled checks assume independent draws. A failed check is a finding for its owner, not a label change.

| group | check | window | compared | failed | pass rate |
|---|---|---|---|---|---|
| closure | edge endpoints have a metric row in the window | 1936-2026 | 28086 | 0 | 1 |
| degree | distinctCoauthorCount equals distinct neighbours | 1936-2026 | 28347 | 0 | 1 |
| degree | distinctCoauthorCount equals distinct neighbours (degreeMeasuresComplete rows) | 1936-2026 | 28347 | 0 | 1 |
| degree | weightedDegree equals the sum of jointPublicationCount | 1936-2026 | 28347 | 0 | 1 |
| components | componentSize equals the recomputed component size | 1936-2026 | 28347 | 0 | 1 |
| components | componentId partition equals the recomputed partition | 1936-2026 | 1422 | 0 | 1 |
| k-core | coreness equals the recomputed coreness | 1936-2026 | 28347 | 0 | 1 |
| communities | communitySize equals the members of the community in the window | 1936-2026 | 28347 | 0 | 1 |
| communities | community count and cross-community edges equal the Spark window report | 1936-2026 | 2 | 0 | 1 |
| bridges | bridgeScore equals the recomputed cross-community degree (given the exported communities) | 1936-2026 | 28347 | 5382 | 0.810139 |
| paths | seeded pair: a path exists iff both ends share a componentId | 1936-2026 | 200 | 0 | 1 |
| closure | edge endpoints have a metric row in the window | 2003-2014 | 5955 | 0 | 1 |
| degree | distinctCoauthorCount equals distinct neighbours | 2003-2014 | 6091 | 0 | 1 |
| degree | distinctCoauthorCount equals distinct neighbours (degreeMeasuresComplete rows) | 2003-2014 | 6091 | 0 | 1 |
| degree | weightedDegree equals the sum of jointPublicationCount | 2003-2014 | 6091 | 0 | 1 |
| components | componentSize equals the recomputed component size | 2003-2014 | 6091 | 0 | 1 |
| components | componentId partition equals the recomputed partition | 2003-2014 | 634 | 0 | 1 |
| k-core | coreness equals the recomputed coreness | 2003-2014 | 6091 | 0 | 1 |
| communities | communitySize equals the members of the community in the window | 2003-2014 | 6091 | 0 | 1 |
| communities | community count and cross-community edges equal the Spark window report | 2003-2014 | 2 | 0 | 1 |
| bridges | bridgeScore equals the recomputed cross-community degree (given the exported communities) | 2003-2014 | 6091 | 645 | 0.894106 |
| paths | seeded pair: a path exists iff both ends share a componentId | 2003-2014 | 200 | 0 | 1 |
| closure | edge endpoints have a metric row in the window | 2015-2026 | 23499 | 33 | 0.998596 |
| degree | distinctCoauthorCount equals distinct neighbours | 2015-2026 | 23639 | 14 | 0.999408 |
| degree | distinctCoauthorCount equals distinct neighbours (degreeMeasuresComplete rows) | 2015-2026 | 23639 | 14 | 0.999408 |
| degree | weightedDegree equals the sum of jointPublicationCount | 2015-2026 | 23639 | 14 | 0.999408 |
| components | componentSize equals the recomputed component size | 2015-2026 | 23639 | 19219 | 0.186979 |
| components | componentId partition equals the recomputed partition | 2015-2026 | 1132 | 1 | 0.999117 |
| k-core | coreness equals the recomputed coreness | 2015-2026 | 23639 | 49 | 0.997927 |
| communities | communitySize equals the members of the community in the window | 2015-2026 | 23639 | 79 | 0.996658 |
| communities | community count and cross-community edges equal the Spark window report | 2015-2026 | 2 | 1 | 0.5 |
| bridges | bridgeScore equals the recomputed cross-community degree (given the exported communities) | 2015-2026 | 23639 | 4576 | 0.806422 |
| paths | seeded pair: a path exists iff both ends share a componentId | 2015-2026 | 200 | 0 | 1 |
| paths | e0 path subject q12: BFS hops equal the label (null = none within maxDepth) | 2015-2026 | 1 | 0 | 1 |
| paths | e0 path subject q13: BFS hops equal the label (null = none within maxDepth) | 2015-2026 | 1 | 0 | 1 |
| paths | e0 path subject q14: BFS hops equal the label (null = none within maxDepth) | 2015-2026 | 1 | 0 | 1 |
| duplicates | nodeId is unique |  | 195491 | 0 | 1 |
| duplicates | graph edgeId is unique |  | 491875 | 0 | 1 |
| integrity | AFFILIATED_WITH: both endpoints exist as nodes |  | 22598 | 0 | 1 |
| integrity | AFFILIATED_WITH: endpoint types as pre-registered |  | 22598 | 0 | 1 |
| integrity | AUTHORED: both endpoints exist as nodes |  | 49064 | 0 | 1 |
| integrity | AUTHORED: endpoint types as pre-registered |  | 49064 | 0 | 1 |
| integrity | COAUTHORED_WITH: both endpoints exist as nodes |  | 242251 | 0 | 1 |
| integrity | COAUTHORED_WITH: endpoint types as pre-registered |  | 242251 | 0 | 1 |
| integrity | HAS_TOPIC: both endpoints exist as nodes |  | 29349 | 0 | 1 |
| integrity | HAS_TOPIC: endpoint types as pre-registered |  | 29349 | 0 | 1 |
| integrity | PUBLISHED_IN: both endpoints exist as nodes |  | 10633 | 0 | 1 |
| integrity | PUBLISHED_IN: endpoint types as pre-registered |  | 10633 | 0 | 1 |
| integrity | RESOLVES_TO: both endpoints exist as nodes |  | 137980 | 0 | 1 |
| integrity | RESOLVES_TO: endpoint types as pre-registered |  | 137980 | 0 | 1 |
| orphans | Researcher nodes with a RESOLVES_TO or an AUTHORED edge |  | 42633 | 1624 | 0.961907 |
| orphans | Work nodes with an AUTHORED edge |  | 10633 | 13 | 0.998777 |
| orphans | AuthorMention nodes with a RESOLVES_TO edge |  | 139941 | 1961 | 0.985987 |
| duplicates | coauthor edgeId is unique |  | 242251 | 0 | 1 |
| duplicates | canonical pair is unique per window |  | 242251 | 0 | 1 |
| duplicates | no self-pair |  | 242251 | 0 | 1 |
| duplicates | canonical order researcherA < researcherB |  | 242251 | 0 | 1 |
| duplicates | edgeId follows the core CoauthorEdgeId formula |  | 242251 | 0 | 1 |
| integrity | coauthor edge endpoints are Researcher nodes |  | 242251 | 0 | 1 |
| support | jointPublicationCount equals the supporting works (teamSources filter) |  | 242251 | 0 | 1 |
| support | representativeWorkIds are supporting works (teamSources filter) |  | 242251 | 0 | 1 |
| support | at least one supporting work (teamSources filter) |  | 242251 | 0 | 1 |
| support | jointPublicationCount equals the supporting works (no source filter) |  | 242251 | 0 | 1 |
| support | representativeWorkIds are supporting works (no source filter) |  | 242251 | 0 | 1 |
| support | at least one supporting work (no source filter) |  | 242251 | 0 | 1 |
| duplicates | one metric row per researcher and window |  | 58077 | 0 | 1 |
| integrity | metric researcherId is a Researcher node |  | 58077 | 0 | 1 |
| orphans | Researcher nodes with a metric row in some window |  | 42633 | 14286 | 0.664907 |
| provenance | sampled graph-nodes: provenance complete and bound to the graph run |  | 50 | 0 | 1 |
| provenance | sampled graph-nodes: sourceRecordIds consistent with the node ID |  | 34 | 0 | 1 |
| provenance | sampled graph-edges: provenance complete and bound to the graph run |  | 50 | 0 | 1 |
| provenance | sampled coauthor-edges: provenance complete and bound to the graph run |  | 50 | 0 | 1 |
| provenance | sampled researcher-metrics: provenance complete and bound to the graph run |  | 50 | 0 | 1 |
| integrity | export record counts (informational) |  | 0 | 0 |  |
| provenance | e0 served METRIC_RECORD values equal the export row |  | 130 | 0 | 1 |
| raw-source | sampled dblp Work: its dblp key is in the 10K dblp file |  | 50 | 0 | 1 |
| raw-source | sampled dblp Work: title matches the dblp record |  | 50 | 0 | 1 |
| raw-source | sampled dblp Work: year matches the dblp record |  | 50 | 0 | 1 |
| raw-source | sampled dblp Work: author list matches (homonym number removed) |  | 50 | 0 | 1 |
| raw-source | sampled dblp Work: author list matches exactly |  | 50 | 0 | 1 |
| raw-source | sampled DOI Work: its DOI is in the crossref or openalex 10K files |  | 50 | 0 | 1 |
| raw-source | sampled DOI Work: crossref and openalex sourceRecordIds are in those files |  | 0 | 0 |  |

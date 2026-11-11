# Phase 12, repair 07: routing hadoop-engineer's BLOCKED-ON items (step 4)

Source: `agent-report-08.md`. hadoop-engineer's D2 work is done: 116 hadoop tests pass, and a local bounded run succeeds on the new layout. `sbt check` is red because of 14 failures in test-engineer's `AdversarialPipelineSuite`. Its fixtures still use the old layout, and the new check refuses them, as intended.

## Routing (sequential; one sbt process at a time)

| Order | Owner | Work |
|---|---|---|
| 4a | domain-engineer | Contract wording in `modules/core`. `HadoopConfig.scala` lines 13, 38, 221 and 234: globs are relative to each dataset's snapshot prefix, `inputRoot` is the raw-zone root, and `dblpDtdDirectory` is the dblp snapshot prefix. `scholarchain-config-v1.example.yaml` lines 324-333: drop the leading dataset directory from the globs, and document the input root and DTD values. Optionally add `core` validation that mirrors hadoop's. Run first, so that test-engineer's single `sbt check` covers any knock-on effect in contract tests. |
| 4b | test-engineer | Update `tests/adversarial/.../hadoop/pipeline/AdversarialPipelineSuite.scala` to raw-layout-v1 (fixture roots, globs, a DTD per input root, reject `inputFile` paths), plus any contract test affected by 4a. The adversarial intent of each case must be kept. Run `sbt check` until it is green. |

## Noted for the human (not routed)

- The full ORCID input is a `.tar.gz` (`ORCID_2025_10_summaries.tar.gz`), which the Hadoop input format cannot read directly. This predates D2. For the course sample, infra-engineer's cloud config can leave the orcid globs empty (meaning unused) or point them at extracted sample files. A full-scale ORCID ingest would need a decision: extract it upstream (dataset-engineer) or add tar support (hadoop-engineer).

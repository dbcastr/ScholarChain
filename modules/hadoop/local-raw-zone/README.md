# Local raw zone (owner: hadoop-engineer)

The Hadoop stage reads raw inputs only in the canonical raw-zone layout of the dataset manifest
(decision D2, policy `raw-layout-v1`, `scholarchain.hadoop.io.RawLayout`):

```
<input root>/<dataset_id>/snapshot_date=YYYY-MM-DD/...
```

This directory is that layout on the local filesystem, for local bounded runs and the hadoop
tests. It holds no data of its own. Each snapshot directory contains relative symbolic links to the
committed samples, which stay where dataset-engineer keeps them under `datasets/samples/`:

| Snapshot prefix | Link | Target |
|---|---|---|
| `dblp/snapshot_date=2026-10-03/` | `samples` | `datasets/samples/dblp` |
| | `er-gold-v1` | `datasets/samples/er-gold-v1/dblp` |
| | `dblp-2023-06-28.dtd` | `modules/hadoop/src/test/resources/scholarchain/hadoop/dtd/dblp-2023-06-28.dtd` (test fixture DTD declaring the entities the samples use; the real DTD sits in the S3 dblp snapshot prefix) |
| `openalex/snapshot_date=2026-10-14/` | `samples`, `er-gold-v1` | `datasets/samples/openalex`, `datasets/samples/er-gold-v1/openalex` |
| `orcid/snapshot_date=2025-10-20/` | `samples` | `datasets/samples/orcid` |
| `crossref/snapshot_date=2026-10-21/` | `samples`, `er-gold-v1` | `datasets/samples/crossref`, `datasets/samples/er-gold-v1/crossref` |
| `opencitations/snapshot_date=2026-09-08/` | `samples` | `datasets/samples/opencitations` |

The snapshot dates equal `hadoop.snapshots` in `modules/hadoop/config/hadoop-local-*.yaml` (the
manifest's dates; crossref's manifest date is TBD, and the samples were retrieved on 2026-10-21).
`LocalRawZoneSuite` checks that every link resolves inside the repository and that both local
configurations expand every glob here.

Local run environment (names only; values are local paths):

```
SCHOLARCHAIN_HADOOP_INPUT_ROOT=<repo>/modules/hadoop/local-raw-zone
SCHOLARCHAIN_DBLP_DTD_DIR=<repo>/modules/hadoop/local-raw-zone/dblp/snapshot_date=2026-10-03
SCHOLARCHAIN_HADOOP_OUTPUT_ROOT=<scratch directory>
```

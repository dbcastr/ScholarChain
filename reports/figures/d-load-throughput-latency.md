# Figure: D-load throughput and median latency by concurrency

Owner: documentation-engineer. Phase 17, 2026-11-28.

Data: [`experiments/p16-evaluation/derived/p16-perf-tables-r1/dload_levels.csv`](../../experiments/p16-evaluation/derived/p16-perf-tables-r1/dload_levels.csv)
(perf-tables-v3, derived from the raw results of run `d-query-load-p15-10k-07-r1`, 2026-11-26). The values below were
copied by hand from that file; nothing was re-measured or re-derived. Every level has n = 8, so every point is
descriptive. The p50 interval uses order statistics [X(2), X(n-1)] (coverage 0.929687) and assumes i.i.d. requests.

The plotted run's own SVG plots are
[`throughput_by_level.svg`](../../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/throughput_by_level.svg)
and [`latency_by_level.svg`](../../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/latency_by_level.svg).
This Markdown figure exists so the final report can show the values inline.

```mermaid
xychart-beta
    title "D-load: throughput (requests per second) by concurrent clients"
    x-axis "concurrent clients" ["1", "2", "4", "8"]
    y-axis "requests per second" 0 --> 1.2
    bar [0.153301, 0.306384, 0.552448, 1.028807]
```

```mermaid
xychart-beta
    title "D-load: median latency (ms) by concurrent clients"
    x-axis "concurrent clients" ["1", "2", "4", "8"]
    y-axis "p50 latency (ms)" 0 --> 8000
    line [6394, 6369, 6750, 7290]
```

| Clients | n | Errors | Throughput (rps) | p50 ms | p50 interval ms | p95 = p99 = max ms |
|---|---|---|---|---|---|---|
| 1 | 8 | 0 | 0.153301 | 6394 | 6255-6859 | 6978 |
| 2 | 8 | 0 | 0.306384 | 6369 | 6291-6590 | 6700 |
| 4 | 8 | 0 | 0.552448 | 6750 | 6551-7432 | 7589 |
| 8 | 8 | 0 | 1.028807 | 7290 | 7136-7321 | 7776 |

Errors: [`d-query-load` derived summary](../../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/summary.md),
as cited in [`docs/evaluation.md`](../../docs/evaluation.md) section 5.

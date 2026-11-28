# Performance tables (perf-tables-v3), run p16-perf-tables-r1

Measured values only; one run of each experiment, so there is no run-to-run variability.

D-scaling segment bounds: {"T1": "2026-11-26T19:07:00Z", "T2": "2026-11-26T19:09:00Z", "desiredChange": ["2026-11-26T19:07:00Z", 1, 2], "runningChange": ["2026-11-26T19:08:00Z", 1, 2]}.

| role | segment | n | p50 | p95 | p50 interval | label |
|---|---|---|---|---|---|---|
| primary | segment before | 63 | 5943 | 6617 | 5894-6056 | moving-block bootstrap, assumes stationarity within the segment |
| primary | segment transition | 19 | 5964 | 9906 | none | descriptive (n below minSegmentForBootstrap), no interval |
| primary | segment after | 38 | 5993 | 6361 | 5935-6057 | moving-block bootstrap, assumes stationarity within the segment |
| secondary | whole run, block bootstrap | 120 | 5978 | 6488 | 5909-6021 | assumption not satisfied: the run spans the scale-out |
| secondary | whole run, order statistics | 120 | 5978 | 6488 | 5919-6009 | assumes i.i.d., not satisfied; coverage p50 0.954948, p95 0.959428; p99 point value only |


e0: 3 negative-latency rows listed in e0_latency.csv (raw rows unchanged).

Spark totals of experiment A are reported from the raw run report (decision-02).

EMR (A) limitation: TotalNodesRequested was already 3 at the first sample (2026-11-26T04:34:00Z), so the TotalNodesRunning increase row (2026-11-26T04:39:00Z, 1 to 3) and the TotalNodesRequested increase row (2026-11-26T04:59:00Z, 1 to 3) in scaling_delays.csv come from different episodes. The selection rule (first increase in each series) is unchanged; it was not altered after seeing the data.

EMR (A) trigger limitation (left-censored delays): the EMR trigger (ContainerPending > 0, value 85 at 2026-11-26T04:34:00Z) is the first ContainerPending sample of the export (export window start 2026-11-26T04:24:20Z), so the EMR delays in scaling_delays.csv measured from it are left-censored: the true trigger may precede the first sample, and the true delays may then be longer than delay_low_s and delay_high_s.

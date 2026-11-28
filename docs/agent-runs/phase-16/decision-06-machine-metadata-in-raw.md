# Phase 16 decision 06: machine metadata in the raw test captures is accepted

Recorded by the orchestrator on 2026-11-28 from the human architect's words: "for run 4 tell me exactly what was leaked. If it's nothing too sensitive its fine, this will be going public only for a short time."

## What the raw sbt and JUnit captures contain
The orchestrator read the p16-spark-known-graphs-r1 raw files. The p16-rag-benchmark-r1 files have the same pattern.
- **JUnit XML `<properties>`:**
  - hostname `DESKTOP-Q4G46TS`;
  - `user.name` `daniel`;
  - `user.home` `/home/daniel`;
  - `user.dir` `/home/daniel/Projects/ScholarChain`;
  - `user.timezone` `America/Chicago`;
  - `user.language` `en`;
  - OS `Linux 6.18.58.1-microsoft-standard-WSL2`;
  - Java 17.0.21.1 (Ubuntu);
  - local cache and temp paths under `/home/daniel/.cache` and `/run/user/1000`, which reveal the uid 1000.
- **sbt log:**
  - the repository path, twice;
  - one Spark WARN: "Your hostname, DESKTOP-Q4G46TS, resolves to a loopback address: 127.0.1.1; using 10.255.255.254 instead (on interface lo)". Both addresses are local loopback or WSL-internal, not routable from the internet.
- **Not present:** credentials, tokens, keys, AWS account data, email addresses, or personal data beyond the username and timezone.

## Decision
The human accepts committing these raw files as they are. The orchestrator assessed the content as not sensitive, which meets the human's condition. This applies to run 4 (already committed in 7f16e59), run 5 and later sbt-based captures (p16-clean-build). Raw files stay immutable.

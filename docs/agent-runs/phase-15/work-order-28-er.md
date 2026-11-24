# Phase 15 work order 28: entity-resolution-engineer (contested-ORCID rate check, memory preflight recalibration)

Routed by the orchestrator on 2026-11-24 on the human instruction "Yes let both agents run in parallel. The preflight recalibration can go in the same order." Runs in parallel with work-order-27 (storage-engineer, modules/storage only).

## Evidence (p15-10k-02, agent-report-58 and its addenda)
- ER run run-83b492995bd449aa724090e410a577742f77efd22f795fef0e3b85b6e137e3fa, policy er-policy-v2, `--adjudicator none`, 10K input; SUCCEEDED in 8 min 12 s with `--jvm-max-heap 6g`.
- Name index: 40,672 researchers indexed; 1,961 excluded because at least one assignment is CONFLICT (no REJECTED or UNRESOLVED), i.e. about 4.6% of at least 42,633 researchers. Resolver.scala:543 makes an assignment CONFLICT when the mention's ORCID is contested by OrcidGroupGuard; Resolver.scala:271 and 304 make pair-level CONFLICT.
- ER outputs (KMS-encrypted; readable only by the human with a decrypting profile), s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-83b49299…/: decisions 9 objects 1.50 GB; pair-decisions 2 objects 1.69 GB; assignments 2 objects 217 MB; researchers 2 objects 32.6 MB; rejects and adjudication empty.
- Memory: preflight line `er-memory-preflight-v1: candidates=842092 mentions=139941 liveFloor=2.66 GiB recommendedXmx=4.00 GiB maxHeap=6.00 GiB verdict=OK`; resources readMs 84,679, resolveMs 219,042, writeMs 88,347.
  - G1 GC log (human read): maximum heap after any pause 3280 MiB over the whole run; 0 Full GC; final minute `4825M->2881M(5380M)`, pauses 1.3-2.0 ms.
  - Node samples: peak job-tree RSS 5,835,440 kB; minimum MemAvailable 2,772,188 kB; MemTotal 16,170,152 kB.
- 50K plan context (agent-report-50): fixed heaps samples 6g, 10k 6g, 50k 12g; recommended 50K primary r5.2xlarge (headroom 20 GiB).

## Task A: contested-ORCID rate (read-only analysis, no production change)
1. From the code, explain precisely when OrcidGroupGuard contests an ORCID and how a contested ORCID propagates to CONFLICT assignments and to whole researchers. Estimate whether about 4.6% of researchers is plausible for DBLP plus ORCID/OpenAlex/Crossref enrichment, citing evidence (gold set, sample runs, dataset notes) and marking estimates UNVERIFIED.
2. Check whether a local copy of the 10K input exists under datasets/ or target/. If one does, you may run the ER locally on it (bounded; no cloud) to reproduce the CONFLICT counts.
3. Otherwise, write the exact read-only commands for the human to run with `aws --profile ScholarChain s3 cp … - | …` over the ER outputs above. They must print only aggregate counts, never names, ORCIDs or other personal data. Targets: number of contested ORCIDs; distribution of mentions and researchers per contested ORCID; the guard's reason codes; the number of researchers that are CONFLICT-only versus mixed; and the CONFLICT share by source of the ORCID if the records carry it. Check that each field name you use exists in the core MatchDecision/CanonicalResearcher wire format.
4. Recommend: keep the guard as is, tune it (with the gold-set impact on precision, recall and over-merge), or investigate the input. Do not change the guard or the policy version in this order.

## Task B: memory preflight recalibration (production change in modules/entity-resolution)
1. Calibrate the er-memory-preflight liveFloor model so that at candidates=842092, mentions=139941 it estimates at least the observed 3280 MiB (treat it as an upper bound on live data), with an explicit, documented safety margin. Keep earlier sample-run observations consistent if they are recorded in the repository.
2. Keep the verdict semantics and the preflight line format; if the version string must change (for example er-memory-preflight-v2), say why and list every consumer, read-only, outside the module with its owner.
3. Report the new values for the 10K run at maxHeap 6g (the verdict must stay OK) and the projections for the 50K input at maxHeap 12g, stating the scaling assumption and that one data point is a weak calibration.
4. Feature tests in modules/entity-resolution/src/test/** that fail under the old coefficients (the 10K observation case) and check the verdict boundaries.

## Common
- `sbt check` must pass; include its exact output. Use `sbt --client` for every sbt command so both agents share one sbt server. If a failure is confined to modules/storage, report it and rerun later rather than touching that module.
- Write only under modules/entity-resolution/**. No AWS calls, no commits.
- Return the common report contract with the diff summary and `git diff -- modules/entity-resolution | sha256sum`.

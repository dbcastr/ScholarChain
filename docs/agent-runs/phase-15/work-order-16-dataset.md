# Phase 15 work order 16: dataset-engineer, record the returned subset-v2 set in the manifest (C3)

Issued by the orchestrator on 2026-11-23. Evidence: acquisition-record-01.md. Input: datasets/subsets/subset-v2/, returned by the human. validate-datasets passed on it.

## Task (datasets/** only)
1. **Validate the returned set.** Confirm it is the C2.1 (5c4c1dd) set: run `validate-return` and `validate-datasets.sh`, and quote their output.
2. **Update datasets/dataset-manifest.yaml from the returned files only**, never from estimates:
   - dblp: retrieval date, observed size, integrity sha256, and the dblp-subset-v2 entries for both inputs (venue lists and their sha256, years, record counts, bytes, sha256);
   - crossref and openalex: `snapshot_date` 2026-11-23, batch sha256 values and counts, request totals and windows;
   - orcid: snapshot 2026-10-22, the extract counts per tier (requested, records, missing, malformed), the redaction counts, and residual_email_like_records 83, recorded as accepted in acquisition-record-01;
   - storage objects and observed upload bytes;
   - resolve the open questions that are now answered (DQ-10 venue lists; record the abstract-drop default for DQ-11 unless decided otherwise).
3. **Correct estimates the real data contradicts:** for example the ORCID record size (about 150 KB, not 15 KB) and the upload size. Keep `hadoop_globs_recommended` consistent with the uploaded prefixes.
4. **Follow-up from review-report-11 (minor):** add a test of the ORCID extract early-break path where every requested iD is present, asserting fewer members read than the archive holds and the computed MD5 equal to the archive MD5.

## Gates
- validate-datasets.sh, the Python and shell tests, bash -n and shellcheck must pass, with exact output in your report.
- A manifest change counts for the Stop hook, so run `sbt check` once. Only infra-engineer runs alongside you; it will wait for your finish before its final check.sh.
- No network, no AWS calls, no commits.

End with the common report contract (docs/agents.md section 10).

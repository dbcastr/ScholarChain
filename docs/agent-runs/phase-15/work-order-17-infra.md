# Phase 15 work order 17: infra-engineer, fill the retrieval dates and select the 10K input (C3)

Issued by the orchestrator on 2026-11-23. Evidence: acquisition-record-01.md. The returned set is datasets/subsets/subset-v2/ (validated). Design: agent-report-26 and decision-08.

## Task (infra/** and scripts/** only)
1. In both `infra/config/inputs/scholarchain-config-course-10k.yaml` and `-50k.yaml`, replace `RETRIEVAL-DATE-UNSET` for crossref and openalex with **2026-11-23**, the snapshot date in the returned crossref-retrieval and openalex-works and -entities files. Check that orcid is 2026-10-22 and dblp is 2026-10-03, and that every glob matches the prefixes actually uploaded (datasets/subsets/subset-v2/raw-zone-upload.yaml).
2. **Select the 10K input for deploy 1:** copy the 10k input file byte for byte over `infra/config/scholarchain-config-course.yaml`, and set `pipeline_input = "10k"` in course.tfvars. The guards must pass: config_input_binding and config_dates. checkDeployConfig in sbt check must load it.
3. **Re-check the ORCID scale assumption:** records average about 150 KB, so 10K is about 1.75 GB in about 12,400 files. Confirm the stage and task bounds still hold: the ORCID combine split of 64 MiB gives about 28 splits, plus the EMR stage timeout and EBS. Note any bound that needs attention, but change nothing beyond items 1-2 without reporting first.
4. Update infra/terraform/README.md where it describes the placeholder state.

## Gates
- terraform fmt and validate, the tftests including the filled-date tests, checkov.
- The local-backend review plan, with its summary.
- **Final `./scripts/check.sh`:** run it only after the orchestrator tells you dataset-engineer has finished. Its manifest edits are read by your config tests. Report the check path and the 12 gate lines, plus before-and-after hashes.
- No S3-backend plan, no apply, no commits.

End with the common report contract, including HUMAN APPROVAL POINTS.

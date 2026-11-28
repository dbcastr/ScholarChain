# Phase 16 review report 09: code-reviewer, severity spot-check (decision-10)

Recorded by the orchestrator on 2026-11-28. The verdict and findings are copied exactly; the rest is condensed.

**VERDICT: REQUEST_CHANGES**

## Scope
A read-only check of the factory-metrics-v5 severity parse against the 11-row seeded sample
experiments/p16-evaluation/derived/p16-factory-evidence-r1/severity_check_sample.csv. The reviewer counted the findings
in each review report by hand. The guard refused none of its commands. The parser was not run, because python3 is not
on the reviewer's allowlist; the reviewer's reconstruction of the parser's rules reproduces every recorded
parsed_severities value exactly.

## Per-row results (the `agrees` column, recorded here because the derived CSV is not edited)
| path | parsed_severities | reviewer counts | agrees | reason |
|---|---|---|---|---|
| phase-03/review-report-03.md | {} | {cosmetic: 1} | N | "cosmetic" is not in the word list, and the line is a bullet (line 29) |
| phase-09/review-report-02.md | {} | {major: 1, minor: 4} | N | IDs `N1.` to `N5.` (lines 65-100) |
| phase-09/review-report-05.md | {} | {minor: 2} | N | `FU-1.`, `FU-2.` (lines 138, 153) |
| phase-10/review-report-08.md | {} | {} | Y | "FINDINGS: none" (line 91) |
| phase-11/review-report-03.md | {critical: 2, minor: 3} | {critical: 2, minor: 3} | Y | borderline: a closure "Nit" (line 99) excluded |
| phase-11/review-report-06.md | {} | {critical: 2, major: 4, minor: 1} | N | IDs `N11.` to `N16.`, plus one out-of-scope major, pre-existing |
| phase-11/review-report.md | {} | {major: 3, minor: 3, nit: 1} | N | `- F1 \| major` bullets (lines 27-90) |
| phase-14/review-report-02.md | {minor: 3} | {minor: 3} | Y | expected format |
| phase-15/review-report-12.md | {minor: 3} | {minor: 3} | Y | expected format |
| phase-15/review-report-18.md | {} | {minor: 2} | N | `## Findings (minor, ...)` heading (line 17) |
| phase-16/review-report-04.md | {} | {major: 1, minor: 3} | N | letter IDs `A.` to `D.` (lines 84-120) |

- **Agreement:** 4 of 11 (descriptive; Clopper-Pearson about 0.11 to 0.69, computed by hand).
- **Direction:** every disagreement is a finding the parser missed. There were no false counts.
- **Findings using the parser's own words:** by hand critical 4, major 8, minor 24, nit 1 (37 in all); parsed critical
  2, major 0, minor 9, nit 0 (11 in all). 0 of 8 major findings were recovered.
- In the sample, 8 rows parse as {}, and only 1 of them truly has no findings.

## Findings (copied exactly)
1. major | experiments/tools/factory_metrics.py:103 (`NUMBERED_SEV_RE`), :104 (`HEADING_RE`), :257-269 (`severities`) | Failure input: review findings written as `N1. major |` (phase-09/review-report-02.md:65), `FU-1. minor` (phase-09/review-report-05.md:138), `N11. critical` (phase-11/review-report-06.md:26), `- F1 | major` (phase-11/review-report.md:27), `## Findings (minor, owner infra-engineer)` followed by numbered items (phase-15/review-report-18.md:17-19), and `A. major |` (phase-16/review-report-04.md:84) each parse as zero findings. In the seeded sample, 26 of 37 findings that use the parser's own severity words are missed, including 8 of 8 major findings. The same file already accepts letter and prefixed IDs elsewhere (DESIGN_RES, line 139: `^\W*(?:[A-Z]?\d+|[A-Z])\.\s*\**\s*(?:critical|major|minor|nit)\b`), but NUMBERED_SEV_RE does not, so the file is internally inconsistent. | Expected impact: findings_by_severity.csv undercounts every severity, unevenly (majors most), and its `reviews_without_parsed_findings` column counts reviews whose findings were not parsed as if they had no findings. | Owner: experiment-engineer
2. major | experiments/tools/factory_metrics.py:446 (reliability label "medium (format varies by phase)"); experiments/p16-evaluation/PLAN.md:756 | Failure input: the decision-10 sample itself. Agreement is 4 of 11 (Clopper-Pearson about 0.11 to 0.69), and every error goes the same way. | Expected impact: reporting findings_by_severity.csv as "medium" reliability, or as counts, is an unsupported claim. At most it supports "lower bound, systematically undercounting, especially major findings". Changing the parser after this check is a post-run rule change: it needs a new pre-registered version and a re-run, or the table must be relabelled. The human decides which. | Owner: experiment-engineer (tool and label); the PLAN row is the plan owner's
3. minor | experiments/tools/factory_metrics.py:103-104 (severity word list) | Failure input: `- cosmetic | datasets/scripts/validate-datasets.sh:5 | ...` (phase-03/review-report-03.md:29). | Expected impact: a real finding with a severity outside the four words is dropped, and the report is counted as having no parsed findings. The four tabulated columns are unaffected unless "cosmetic" is mapped to nit. | Owner: experiment-engineer

## Orchestrator disposition
The human chose **"Relabel only"** over a factory-metrics-v6 parser fix. Effects:
- No tool change and no re-derive. findings_by_severity.csv stays as it is.
- Findings 1 and 3 are accepted as recorded defects and are not repaired. Finding 2 is resolved in the write-up, which
  reports the table as a lower bound that systematically undercounts, most of all for major findings. It cites this
  spot-check (4 of 11 agree; 11 of 37 findings recovered; 0 of 8 major), and it does not use the "medium" label.
- Rows of `reviews_without_parsed_findings` are not presented as reviews without findings.
- Changing the parser after seeing this check would risk fitting the rule to the sample, which is one reason for not
  doing it.

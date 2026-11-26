# Phase 15 review report 42: code-reviewer, ingress helper and check.sh G12 (work order 125, prompt-only; APPROVE, 2 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.

- **Scope:** diff 1faec34b…c7de and test aa154be9…1663, both matching.
- **Checks run:** bash -n and shellcheck clean on all changed files.

VERDICT: APPROVE

## Verified
- **Secrecy:** the helper prints only file:line. Patterns reach grep through `-f <(…)`, never argv, and stderr goes to /dev/null. Whole-address boundaries reject longer numbers. All CIDR entries are covered through the existing parser. The G9 invariant is unchanged and still meaningful.
- **Fail closed:** a missing helper gives `ingress-address-scan:unavailable`, and an unreadable file gives `:unreadable`. Success and FAILED paths both reach sc_qs_leaks. The review-report-39 interrupt fix is covered by a test.
- **Sourcing ingress.sh:** no side effects, no AWS calls, no name collisions. The cli-ops list matches the source order.
- **G12:** both tests always run; any failure, a missing file or a timeout fails the gate; worst case 1,800 s. G1-G11 are unchanged.
- **Tests** cover the helper, fail-closed behaviour and no expansion in sc_qs_leaks.

## Minor findings (owner infra-engineer)
1. **ingress.sh:324 (via sc_ingress_cidr_list:62-65):** a set but malformed variable (for example a bare address with no /n) yields no CIDR, so the scan passes silently (fail-open on operator misconfiguration). Fix: emit `ingress-address-scan:unparseable`, or validate at the query-set gate; add a test.
2. **ingress.sh:315-317 comment:** it overclaims "never part of a longer address". The right boundary allows a trailing "." (for example `….23.5`). This over-match is fail-safe. Reword, and optionally add a trailing-period test.

**Nits:** G12 has no self-test of check.sh itself; the cli-ops source-order check is order-sensitive.

## Orchestrator disposition (2026-11-26)
- Both minors are **deferred to the end-of-phase cleanup round**, not fixed now. Fixing them would invalidate the full check running on this frozen tree (work order 124).
- **Finding 1 cannot occur in the e0 run.** The orchestrator checked TF_VAR_ingress_allowed_cidrs in the session environment by shape only, without printing it: it is set with 1 well-formed `a.b.c.d/n` entry and 1 address token, so the parser yields the address and the scan is active. Finding 2 is fail-safe.
- Both stay open as recorded follow-ups for infra-engineer.

## Risks
- Reformatted address forms (`ec2-a-b-c-d`, in-addr.arpa) are not recognised, as before.
- An invalid UTF-8 byte before an address would not match (low risk for jq output).
- G12 can add up to 30 min in the worst case.

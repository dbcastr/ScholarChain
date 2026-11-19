# Phase 14 step 01: API domain (human prerequisite)

Human decision (2026-11-14): the ALB certificate is managed in Terraform (ACM, DNS validation in a
Route 53 hosted zone of the deployment account). The domain is a human purchase made outside
Terraform, like the state bucket bootstrap. Terraform reads the zone and never owns it.

Domain registered by the human through Route 53 Domains: `scholarchaindcast24.click`.

Read-only verification by the orchestrator (aws-mcp `run_script`, human-approved prompt,
2026-11-14). Account `577638354140`:

| Check | Result |
|---|---|
| route53 ListHostedZones | 1 zone: `scholarchaindcast24.click.`, public, id `Z0575830390C9CIRGE45K`, 2 records (the registrar-created NS and SOA) |
| route53domains ListDomains | `scholarchaindcast24.click`, auto-renew on, expiry 2027-11-15T01:50:32Z |
| s3 ListBuckets (filter `tfstate`) | none: the state bucket is not created yet |

An earlier check, the same day before registration, found no hosted zone and no domain.

Disclose in `human-gate.md`: the domain registration and its auto-created hosted zone are
human-made and outside Terraform. Auto-renew is on (an annual charge).

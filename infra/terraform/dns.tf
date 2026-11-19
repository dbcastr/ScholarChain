# API hostname: ACM certificate, DNS validation and the alias record (Phase 14, human decision
# 2026-11-14: the certificate is managed in Terraform).
#
# Ownership boundary. The domain and its public hosted zone are HUMAN-OWNED: the human registered
# the domain through Route 53 Domains, and the registrar created the zone (NS and SOA only). This
# stack only READS the zone (data source below) and creates records inside it:
#   - always, when var.api_domain_name and var.api_hosted_zone_name are set: the ACM validation
#     CNAME of the certificate (and the certificate itself, and the validation wait);
#   - only with enable_ingress: the alias A record from the API hostname to the ALB.
# Terraform never creates, imports or deletes the zone or the domain, and no repository script
# changes them. scripts/cleanup.sh removes the certificate and these records through the Terraform
# destroy, lists them first (inventory T6), and leaves the zone and the registration in place.
#
# Why the certificate does not depend on enable_ingress: a public ACM certificate is free, DNS
# validation takes minutes, and with the certificate created and validated in deploy 1 (ingress
# off) the ALB of deploy 2 attaches an already ISSUED certificate. Leaving api_domain_name empty
# removes all of it (and enable_ingress then fails closed in the toggle guards).
#
# Why there is no certificate-ARN input any more (the former ingress certificate variable): the HTTPS
# listener takes its certificate only from aws_acm_certificate_validation.api, which exists only
# after ACM reports the certificate ISSUED. A free-form ARN could name a certificate for another
# host, an expired one, or one still pending validation, and the plan could not tell. Reintroducing
# an imported certificate is a reviewed change.

locals {
  api_dns_enabled = var.api_domain_name != "" && var.api_hosted_zone_name != ""

  # Validation options keyed by domain name. flatten() of the splat keeps this valid when the
  # certificate has count 0; the for_each of the record below is keyed by the hostname variable,
  # so its keys are known at plan time even before ACM returns the record values.
  api_certificate_validation_options = {
    for o in flatten(aws_acm_certificate.api[*].domain_validation_options) : o.domain_name => o
  }
}

# The human-owned public zone (read-only). The lookup fails, and so does the plan, if no public
# zone or more than one public zone has this name in the account.
data "aws_route53_zone" "api" {
  count = local.api_dns_enabled ? 1 : 0

  name         = var.api_hosted_zone_name
  private_zone = false
}

resource "aws_acm_certificate" "api" {
  count = local.api_dns_enabled ? 1 : 0

  domain_name       = var.api_domain_name
  validation_method = "DNS"

  # Non-exportable public certificate: no charge (exportable public certificates are billed).
  options {
    certificate_transparency_logging_preference = "ENABLED"
    export                                      = "DISABLED"
  }

  tags = { Name = "${local.prefix}-api" }

  # A replacement certificate is issued before the old one is detached from the listener.
  lifecycle {
    create_before_destroy = true
  }
}

# The validation CNAME in the human-owned zone. allow_overwrite = false: an existing record of the
# same name (one the human created) fails the apply instead of being taken over.
resource "aws_route53_record" "api_certificate_validation" {
  for_each = local.api_dns_enabled ? toset([var.api_domain_name]) : toset([])

  zone_id         = data.aws_route53_zone.api[0].zone_id
  name            = local.api_certificate_validation_options[each.key].resource_record_name
  type            = local.api_certificate_validation_options[each.key].resource_record_type
  records         = [local.api_certificate_validation_options[each.key].resource_record_value]
  ttl             = 300
  allow_overwrite = false
}

# Waits until ACM reports the certificate ISSUED. The 30-minute bound is well inside the 3600 s
# Terraform timeout of scripts/deploy.sh (SC_TF_TIMEOUT), and the wait runs in parallel with the
# rest of the apply because only the certificate and its record precede it. A timeout fails the
# apply (deploy.sh records APPLY_FAILED); the certificate keeps validating on the ACM side for up
# to 72 hours, so a re-plan and re-apply later finds it issued.
resource "aws_acm_certificate_validation" "api" {
  count = local.api_dns_enabled ? 1 : 0

  certificate_arn         = aws_acm_certificate.api[0].arn
  validation_record_fqdns = [for r in aws_route53_record.api_certificate_validation : r.fqdn]

  timeouts {
    create = "30m"
  }
}

# The API hostname -> the ALB (only with enable_ingress; the toggle guards require the hostname
# and the zone whenever enable_ingress is true). IPv4 only: the ALB is not dual-stack.
# evaluate_target_health = false: a single simple record has no alternative to fail over to; API
# health is checked by scripts/smoke-test.sh (H3, target health) and the alarms.
resource "aws_route53_record" "api_alias" {
  count = var.enable_ingress && local.api_dns_enabled ? 1 : 0

  zone_id         = data.aws_route53_zone.api[0].zone_id
  name            = var.api_domain_name
  type            = "A"
  allow_overwrite = false

  alias {
    name                   = aws_lb.api[0].dns_name
    zone_id                = aws_lb.api[0].zone_id
    evaluate_target_health = false
  }
}

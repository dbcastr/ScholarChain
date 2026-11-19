# Approved ingress (toggle enable_ingress): one internet-facing Application Load Balancer in the
# public subnets, HTTPS only (no port 80 listener at all), TLS 1.2+ policy, invalid headers
# dropped, access logs to the access-logs bucket, path-based routing to the five APIs, and a
# default 404 for every other path. Client sources are var.ingress_allowed_cidrs (network.tf).
# Authentication is the services' bearer API key (modules/services/.../auth/ApiKeys.scala).
#
# The certificate is the DNS-validated ACM certificate of var.api_domain_name (dns.tf), and the
# alias record of that hostname points at this ALB.
#
# TLS terminates at the ALB; the tasks serve HTTP (the JDK HTTP server of the services) on their
# private subnet addresses, reachable only from the ALB security group.

resource "aws_lb" "api" {
  #checkov:skip=CKV2_AWS_28:AWS WAF (about USD 5/month per web ACL plus rules) exceeds the course cost bound; ingress is limited to at most 8 canonical approved client CIDRs of /16 or narrower (validated in variables.tf, so 0.0.0.0/0 and split equivalents are rejected) and bearer API keys.
  count = var.enable_ingress ? 1 : 0

  name                       = "${local.prefix}-api"
  internal                   = false
  load_balancer_type         = "application"
  subnets                    = aws_subnet.public[*].id
  security_groups            = [aws_security_group.alb.id]
  drop_invalid_header_fields = true
  enable_deletion_protection = local.protect
  idle_timeout               = 130
  desync_mitigation_mode     = "strictest"

  access_logs {
    bucket  = aws_s3_bucket.access_logs.id
    prefix  = "alb"
    enabled = true
  }

  depends_on = [aws_s3_bucket_policy.access_logs]
}

resource "aws_lb_target_group" "api" {
  #checkov:skip=CKV_AWS_378:TLS terminates at the ALB; targets are private task addresses reachable only from the ALB security group, and the services' JDK HTTP server has no TLS listener.
  for_each = var.enable_ingress ? local.api_services : {}

  name                 = substr("${local.prefix}-${each.key}", 0, 32)
  port                 = each.value.port
  protocol             = "HTTP"
  target_type          = "ip"
  vpc_id               = aws_vpc.main.id
  deregistration_delay = 70

  health_check {
    path                = "/healthz"
    matcher             = "200"
    interval            = 15
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
}

resource "aws_lb_listener" "https" {
  count = var.enable_ingress ? 1 : 0

  load_balancer_arn = aws_lb.api[0].arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-Res-2021-06"
  # Only the Terraform-managed certificate, and only once ACM reports it ISSUED (dns.tf).
  certificate_arn = one(aws_acm_certificate_validation.api[*].certificate_arn)

  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "application/json"
      message_body = "{\"error\":{\"code\":\"NOT_FOUND\"}}"
      status_code  = "404"
    }
  }

  lifecycle {
    precondition {
      condition     = length(aws_acm_certificate_validation.api) == 1
      error_message = "The HTTPS listener needs the issued Terraform-managed certificate: set api_domain_name and api_hosted_zone_name."
    }
  }
}

resource "aws_lb_listener_rule" "api" {
  for_each = var.enable_ingress ? local.api_services : {}

  listener_arn = aws_lb_listener.https[0].arn
  priority     = each.value.priority

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.api[each.key].arn
  }

  condition {
    path_pattern {
      values = each.value.path_patterns
    }
  }
}

# Two secrets. "platform" is made here: database role passwords and signing keys, never seen by a person.
# "integrations" holds what only the operator can supply (mail, Razorpay, GST details); Terraform creates it empty
# and never overwrites what is filled in. Docs: docs/deployment.md.

resource "random_password" "role" {
  for_each = toset(["OWNER_PASSWORD", "APP_PASSWORD", "RELAY_PASSWORD", "ADMIN_PASSWORD", "FORECAST_PASSWORD"])
  length   = 40
  special  = false
}

resource "random_password" "key" {
  for_each = toset(["JWT_SECRET", "DATA_KEY"])
  length   = 64
  special  = false
}

resource "aws_secretsmanager_secret" "platform" {
  name                    = "${var.name}/platform"
  description             = "Database role passwords, signing keys and the Redis address"
  recovery_window_in_days = var.protect ? 30 : 0
}

resource "aws_secretsmanager_secret_version" "platform" {
  secret_id = aws_secretsmanager_secret.platform.id
  secret_string = jsonencode(merge(
    { for k, v in random_password.role : k => v.result },
    { for k, v in random_password.key : k => v.result },
    { REDIS_URL = var.redis_url }
  ))
}

locals {
  integration_keys = ["SMTP_HOST", "SMTP_PORT", "SMTP_USERNAME", "SMTP_PASSWORD", "RAZORPAY_KEY_ID", "RAZORPAY_KEY_SECRET", "RAZORPAY_WEBHOOK_SECRET",
    "RAZORPAY_OAUTH_CLIENT_ID", "RAZORPAY_OAUTH_CLIENT_SECRET", "PLATFORM_LEGAL_NAME", "PLATFORM_GSTIN", "PLATFORM_STATE_CODE", "PLATFORM_ADDRESS",
  "ANDROID_APP_CERT_SHA256", "APPLE_APP_ID"]
}

resource "aws_secretsmanager_secret" "integrations" {
  name                    = "${var.name}/integrations"
  description             = "Filled in by the operator: mail, Razorpay and the platform's GST details"
  recovery_window_in_days = var.protect ? 30 : 0
}

resource "aws_secretsmanager_secret_version" "integrations" {
  secret_id     = aws_secretsmanager_secret.integrations.id
  secret_string = jsonencode(merge({ for k in local.integration_keys : k => "" }, { SMTP_PORT = "587" }))
  lifecycle {
    ignore_changes = [secret_string]
  }
}

locals {
  platform_secret     = aws_secretsmanager_secret.platform.arn
  integrations_secret = aws_secretsmanager_secret.integrations.arn
  from_platform       = { for k in ["APP_PASSWORD", "RELAY_PASSWORD", "ADMIN_PASSWORD", "JWT_SECRET", "DATA_KEY", "REDIS_URL"] : k => "${local.platform_secret}:${k}::" }
  from_integrations   = { for k in local.integration_keys : k => "${local.integrations_secret}:${k}::" if !contains(["ANDROID_APP_CERT_SHA256", "APPLE_APP_ID"], k) }
}

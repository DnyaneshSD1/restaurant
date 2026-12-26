# Alarms to an SNS topic, one CloudWatch dashboard, and an error count from the API's logs. The same conditions are
# written as Prometheus rules in infra/monitoring/alerts.yml; docs/operations.md says what to do for each.

# Not encrypted with a key: alarm messages carry no personal or payment data, and CloudWatch cannot publish to a
# topic under the AWS-managed SNS key.
resource "aws_sns_topic" "alarms" {
  name = "${var.name}-alarms"
}

resource "aws_sns_topic_subscription" "email" {
  for_each  = toset(var.alarm_emails)
  topic_arn = aws_sns_topic.alarms.arn
  protocol  = "email"
  endpoint  = each.value
}

locals {
  alb      = { LoadBalancer = var.alb_arn_suffix }
  api_tg   = { LoadBalancer = var.alb_arn_suffix, TargetGroup = var.api_target_group_arn_suffix }
  web_tg   = { LoadBalancer = var.alb_arn_suffix, TargetGroup = var.web_target_group_arn_suffix }
  platform = { environment = var.environment }
  actions  = [aws_sns_topic.alarms.arn]

  # Figures from the API's own metrics (sent by the collector), with the same limits as the Prometheus rules.
  platform_alarms = {
    outbox-backlog         = { metric = "platform_outbox_oldest_seconds", threshold = 300, periods = 5, missing = "notBreaching", text = "Events have waited over 5 minutes to reach Kafka; live screens and notifications are behind" }
    webhooks-stuck         = { metric = "platform_webhooks_stuck", threshold = 0, periods = 10, missing = "notBreaching", text = "Payment or delivery webhooks are not being processed" }
    summaries-behind       = { metric = "platform_rollup_lag_seconds", threshold = 600, periods = 5, missing = "notBreaching", text = "Reports are over 10 minutes behind live orders" }
    forecast-failed        = { metric = "platform_forecast_last_failed", threshold = 0, periods = 5, missing = "notBreaching", text = "The last nightly forecast run failed" }
    forecast-stale         = { metric = "platform_forecast_ok_hours", threshold = 30, periods = 30, missing = "notBreaching", text = "No good forecast run for over 30 hours" }
    notifications-failing  = { metric = "platform_notifications_failed_hour", threshold = 20, periods = 10, missing = "notBreaching", text = "Over 20 emails or texts failed in the last hour" }
    database-pool-waiting  = { metric = "hikaricp_connections_pending", threshold = 0, periods = 5, missing = "notBreaching", text = "Requests are waiting for a database connection" }
  }
}

resource "aws_cloudwatch_metric_alarm" "platform" {
  for_each            = local.platform_alarms
  alarm_name          = "${var.name}-${each.key}"
  alarm_description   = "${each.value.text}. Runbook: docs/operations.md#${each.key}"
  namespace           = "RestaurantPlatform"
  metric_name         = each.value.metric
  dimensions          = local.platform
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = each.value.periods
  datapoints_to_alarm = each.value.periods
  threshold           = each.value.threshold
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = each.value.missing
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

# The API stopped sending figures at all: the collector or every task is down.
resource "aws_cloudwatch_metric_alarm" "no_metrics" {
  alarm_name          = "${var.name}-api-silent"
  alarm_description   = "No figures from the API for 10 minutes. Runbook: docs/operations.md#api-down"
  namespace           = "RestaurantPlatform"
  metric_name         = "platform_outbox_waiting"
  dimensions          = local.platform
  statistic           = "SampleCount"
  period              = 300
  evaluation_periods  = 2
  threshold           = 1
  comparison_operator = "LessThanThreshold"
  treat_missing_data  = "breaching"
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

resource "aws_cloudwatch_metric_alarm" "unhealthy" {
  for_each            = { api = local.api_tg, web = local.web_tg }
  alarm_name          = "${var.name}-${each.key}-down"
  alarm_description   = "No healthy ${each.key} task behind the load balancer. Runbook: docs/operations.md#api-down"
  namespace           = "AWS/ApplicationELB"
  metric_name         = "HealthyHostCount"
  dimensions          = each.value
  statistic           = "Minimum"
  period              = 60
  evaluation_periods  = 2
  threshold           = 1
  comparison_operator = "LessThanThreshold"
  treat_missing_data  = "breaching"
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

# More than 2% of requests failing with a server error, over 5 minutes with real traffic.
resource "aws_cloudwatch_metric_alarm" "errors" {
  alarm_name          = "${var.name}-api-errors"
  alarm_description   = "More than 2% of API requests are failing. Runbook: docs/operations.md#api-errors"
  evaluation_periods  = 5
  datapoints_to_alarm = 5
  threshold           = 2
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = local.actions
  ok_actions          = local.actions
  metric_query {
    id          = "rate"
    expression  = "IF(requests > 50, 100 * errors / requests, 0)"
    label       = "Percent of API requests failing"
    return_data = true
  }
  metric_query {
    id = "errors"
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "HTTPCode_Target_5XX_Count"
      dimensions  = local.api_tg
      period      = 60
      stat        = "Sum"
    }
  }
  metric_query {
    id = "requests"
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "RequestCount"
      dimensions  = local.api_tg
      period      = 60
      stat        = "Sum"
    }
  }
}

resource "aws_cloudwatch_metric_alarm" "slow" {
  alarm_name          = "${var.name}-api-slow"
  alarm_description   = "API responses take over a second for 1 request in 20. Runbook: docs/operations.md#slow-responses"
  namespace           = "AWS/ApplicationELB"
  metric_name         = "TargetResponseTime"
  dimensions          = local.api_tg
  extended_statistic  = "p95"
  period              = 300
  evaluation_periods  = 2
  threshold           = 1
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

resource "aws_cloudwatch_metric_alarm" "ecs" {
  for_each            = { api-cpu = ["api", "CPUUtilization"], api-memory = ["api", "MemoryUtilization"], web-memory = ["web", "MemoryUtilization"] }
  alarm_name          = "${var.name}-${each.key}"
  alarm_description   = "${each.value[0]} tasks above 85% ${lower(each.value[1])} even after scaling. Runbook: docs/operations.md#memory-high"
  namespace           = "AWS/ECS"
  metric_name         = each.value[1]
  dimensions          = { ClusterName = var.cluster_name, ServiceName = each.value[0] }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 3
  threshold           = 85
  comparison_operator = "GreaterThanThreshold"
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

resource "aws_cloudwatch_metric_alarm" "db" {
  for_each = {
    cpu         = { metric = "CPUUtilization", threshold = 80, op = "GreaterThanThreshold", text = "Database CPU above 80%" }
    storage     = { metric = "FreeStorageSpace", threshold = 10737418240, op = "LessThanThreshold", text = "Less than 10 GB of database storage free" }
    connections = { metric = "DatabaseConnections", threshold = 400, op = "GreaterThanThreshold", text = "Over 400 database connections" }
  }
  alarm_name          = "${var.name}-db-${each.key}"
  alarm_description   = "${each.value.text}. Runbook: docs/operations.md#database"
  namespace           = "AWS/RDS"
  metric_name         = each.value.metric
  dimensions          = { DBInstanceIdentifier = var.db_identifier }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 3
  threshold           = each.value.threshold
  comparison_operator = each.value.op
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

resource "aws_cloudwatch_metric_alarm" "redis_memory" {
  alarm_name          = "${var.name}-redis-memory"
  alarm_description   = "Redis above 80% memory. Runbook: docs/operations.md#database"
  namespace           = "AWS/ElastiCache"
  metric_name         = "DatabaseMemoryUsagePercentage"
  dimensions          = { ReplicationGroupId = var.redis_id }
  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 3
  threshold           = 80
  comparison_operator = "GreaterThanThreshold"
  alarm_actions       = local.actions
  ok_actions          = local.actions
}

# Errors written to the API's log: a sudden burst usually means a broken provider or a bad release.
resource "aws_cloudwatch_log_metric_filter" "api_errors" {
  name           = "${var.name}-api-log-errors"
  log_group_name = var.api_log_group
  pattern        = "{ $.log.level = \"ERROR\" }" # the API logs in ECS JSON: {"log":{"level":"ERROR",...}}
  metric_transformation {
    name          = "api_log_errors"
    namespace     = "RestaurantPlatform"
    value         = "1"
    default_value = "0"
  }
}

resource "aws_cloudwatch_metric_alarm" "api_log_errors" {
  alarm_name          = "${var.name}-api-log-errors"
  alarm_description   = "Over 50 errors in the API's log in 5 minutes. Runbook: docs/operations.md#api-errors"
  namespace           = "RestaurantPlatform"
  metric_name         = "api_log_errors"
  statistic           = "Sum"
  period              = 300
  evaluation_periods  = 1
  threshold           = 50
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = local.actions
}

resource "aws_cloudwatch_dashboard" "this" {
  dashboard_name = var.name
  dashboard_body = jsonencode({
    widgets = [
      { type = "metric", x = 0, y = 0, width = 12, height = 6, properties = { title = "Requests and server errors", region = var.region, stat = "Sum", period = 60,
        metrics = [["AWS/ApplicationELB", "RequestCount", "LoadBalancer", var.alb_arn_suffix], [".", "HTTPCode_Target_5XX_Count", ".", "."]] } },
      { type = "metric", x = 12, y = 0, width = 12, height = 6, properties = { title = "API response time, p95 (s)", region = var.region, stat = "p95", period = 60,
        metrics = [["AWS/ApplicationELB", "TargetResponseTime", "LoadBalancer", var.alb_arn_suffix, "TargetGroup", var.api_target_group_arn_suffix]],
      annotations = { horizontal = [{ value = 0.5, label = "Dashboard target" }] } } },
      { type = "metric", x = 0, y = 6, width = 12, height = 6, properties = { title = "Outbox and webhooks", region = var.region, stat = "Maximum", period = 60,
        metrics = [["RestaurantPlatform", "platform_outbox_oldest_seconds", "environment", var.environment], [".", "platform_webhooks_stuck", ".", "."]] } },
      { type = "metric", x = 12, y = 6, width = 12, height = 6, properties = { title = "Jobs", region = var.region, stat = "Maximum", period = 300,
        metrics = [["RestaurantPlatform", "platform_rollup_lag_seconds", "environment", var.environment], [".", "platform_forecast_ok_hours", ".", "."], [".", "platform_notifications_failed_hour", ".", "."]] } },
      { type = "metric", x = 0, y = 12, width = 12, height = 6, properties = { title = "Tasks: CPU and memory (%)", region = var.region, stat = "Average", period = 60,
        metrics = [["AWS/ECS", "CPUUtilization", "ClusterName", var.cluster_name, "ServiceName", "api"], [".", "MemoryUtilization", ".", ".", ".", "."], [".", "CPUUtilization", ".", ".", ".", "web"]] } },
      { type = "metric", x = 12, y = 12, width = 12, height = 6, properties = { title = "Database", region = var.region, stat = "Average", period = 60,
        metrics = [["AWS/RDS", "CPUUtilization", "DBInstanceIdentifier", var.db_identifier], [".", "DatabaseConnections", ".", "."]] } },
    ]
  })
}

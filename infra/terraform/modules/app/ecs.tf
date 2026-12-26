# The API, the website's server, and three tasks run on demand or on a schedule: migrations, first-time database
# setup and the nightly forecasts. All run on Fargate in private subnets.

resource "aws_ecs_cluster" "this" {
  name = var.name
  setting {
    name  = "containerInsights"
    value = "enhanced"
  }
}

resource "aws_service_discovery_http_namespace" "this" {
  name        = var.name
  description = "Lets the website's server reach the API inside the VPC"
}

resource "aws_cloudwatch_log_group" "api" {
  name              = "/platform/${var.environment}/api"
  retention_in_days = var.log_days
}

resource "aws_cloudwatch_log_group" "web" {
  name              = "/platform/${var.environment}/web"
  retention_in_days = var.log_days
}

resource "aws_cloudwatch_log_group" "jobs" {
  name              = "/platform/${var.environment}/jobs"
  retention_in_days = var.log_days
}

resource "aws_cloudwatch_log_group" "metrics" {
  name              = "/platform/${var.environment}/metrics"
  retention_in_days = 14
}

# The collector beside each API task reads /actuator/prometheus on the private management port and sends chosen
# figures to CloudWatch, where the alarms watch them. Request latency per endpoint stays in Prometheus terms on the
# dashboard; the load balancer's own latency drives the alarm.
resource "aws_ssm_parameter" "collector" {
  name = "/${var.name}/collector-config"
  type = "String"
  value = yamlencode({
    receivers = {
      prometheus = {
        config = {
          scrape_configs = [{
            job_name        = "platform-api"
            scrape_interval = "60s"
            metrics_path    = "/actuator/prometheus"
            static_configs  = [{ targets = ["localhost:8081"] }]
          }]
        }
      }
    }
    processors = { batch = {} }
    exporters = {
      awsemf = {
        namespace               = "RestaurantPlatform"
        log_group_name          = aws_cloudwatch_log_group.metrics.name
        dimension_rollup_option = "NoDimensionRollup"
        metric_declarations = [{
          dimensions             = [["environment"]]
          metric_name_selectors  = ["^platform_.*", "^hikaricp_connections_pending$", "^hikaricp_connections_active$"]
          label_matchers         = [{ label_names = ["application"], regex = "platform-api" }]
        }]
      }
    }
    service = { pipelines = { metrics = { receivers = ["prometheus"], processors = ["batch"], exporters = ["awsemf"] } } }
  })
}

locals {
  log = {
    for k, g in { api = aws_cloudwatch_log_group.api.name, web = aws_cloudwatch_log_group.web.name, jobs = aws_cloudwatch_log_group.jobs.name } :
    k => { logDriver = "awslogs", options = { "awslogs-group" = g, "awslogs-region" = var.region, "awslogs-stream-prefix" = k } }
  }
  db_url = "jdbc:postgresql://${var.db_address}:5432/platform?sslmode=require"
  api_environment = {
    SPRING_PROFILES_ACTIVE = "${var.environment},aws"
    PLATFORM_ENVIRONMENT   = var.environment
    DB_URL                 = local.db_url
    DB_POOL                = tostring(var.db_pool)
    KAFKA_SERVERS          = var.kafka_bootstrap
    PUBLIC_ORIGIN          = "https://${var.domain}"
    MAIL_FROM              = var.mail_from
    STORAGE_BUCKET         = aws_s3_bucket.media.bucket
    STORAGE_REGION         = var.region
    MEDIA_ORIGIN           = "https://${aws_cloudfront_distribution.media.domain_name}"
    RAZORPAY_OAUTH_MODE    = var.environment == "prod" ? "live" : "test"
    JAVA_TOOL_OPTIONS      = "-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
  }
  api_secrets = merge(local.from_platform, local.from_integrations)
}

resource "aws_ecs_task_definition" "api" {
  family                   = "${var.name}-api"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.api.cpu
  memory                   = var.api.memory
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.api.arn
  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }
  container_definitions = jsonencode([
    {
      name              = "api"
      image             = "${var.images.api}:${var.image_tag}"
      essential         = true
      memoryReservation = var.api.memory - 256
      portMappings = [
        { name = "http", containerPort = 8080, protocol = "tcp", appProtocol = "http" },
        { name = "management", containerPort = 8081, protocol = "tcp" },
      ]
      environment       = [for k, v in local.api_environment : { name = k, value = v }]
      secrets           = [for k, v in local.api_secrets : { name = k, valueFrom = v }]
      logConfiguration  = local.log.api
      stopTimeout       = 60 # finishes requests in flight
    },
    {
      name              = "collector"
      image             = "public.ecr.aws/aws-observability/aws-otel-collector:v0.43.3"
      essential         = false
      memoryReservation = 128
      secrets           = [{ name = "AOT_CONFIG_CONTENT", valueFrom = aws_ssm_parameter.collector.arn }]
      logConfiguration  = local.log.api
    },
  ])
}

resource "aws_ecs_service" "api" {
  name                              = "api"
  cluster                           = aws_ecs_cluster.this.id
  task_definition                   = aws_ecs_task_definition.api.arn
  desired_count                     = var.api.min
  launch_type                       = "FARGATE"
  health_check_grace_period_seconds = 90
  enable_execute_command            = false
  propagate_tags                    = "SERVICE"
  network_configuration {
    subnets          = var.private_subnet_ids
    security_groups  = [var.app_security_group_id]
    assign_public_ip = false
  }
  load_balancer {
    target_group_arn = aws_lb_target_group.api.arn
    container_name   = "api"
    container_port   = 8080
  }
  service_connect_configuration {
    enabled   = true
    namespace = aws_service_discovery_http_namespace.this.arn
    service {
      port_name      = "http"
      discovery_name = "api"
      client_alias {
        port     = 8080
        dns_name = "api"
      }
    }
  }
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  lifecycle {
    ignore_changes = [desired_count] # autoscaling owns it
  }
  depends_on = [aws_lb_listener_rule.api]
}

resource "aws_ecs_task_definition" "web" {
  family                   = "${var.name}-web"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.web.cpu
  memory                   = var.web.memory
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.plain.arn
  container_definitions = jsonencode([{
    name         = "web"
    image        = "${var.images.web}:${var.image_tag}"
    essential    = true
    portMappings = [{ name = "web", containerPort = 3000, protocol = "tcp" }]
    environment = [
      { name = "PUBLIC_ORIGIN", value = "https://${var.domain}" },
      { name = "API_ORIGIN", value = "http://api:8080" },
      { name = "NODE_OPTIONS", value = "--max-old-space-size=${floor(var.web.memory * 0.7)}" },
    ]
    secrets = [
      { name = "ANDROID_APP_CERT_SHA256", valueFrom = "${local.integrations_secret}:ANDROID_APP_CERT_SHA256::" },
      { name = "APPLE_APP_ID", valueFrom = "${local.integrations_secret}:APPLE_APP_ID::" },
    ]
    logConfiguration = local.log.web
  }])
}

resource "aws_ecs_service" "web" {
  name                              = "web"
  cluster                           = aws_ecs_cluster.this.id
  task_definition                   = aws_ecs_task_definition.web.arn
  desired_count                     = var.web.min
  launch_type                       = "FARGATE"
  health_check_grace_period_seconds = 30
  propagate_tags                    = "SERVICE"
  network_configuration {
    subnets          = var.private_subnet_ids
    security_groups  = [var.app_security_group_id]
    assign_public_ip = false
  }
  load_balancer {
    target_group_arn = aws_lb_target_group.web.arn
    container_name   = "web"
    container_port   = 3000
  }
  service_connect_configuration {
    enabled   = true
    namespace = aws_service_discovery_http_namespace.this.arn
  }
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }
  lifecycle {
    ignore_changes = [desired_count]
  }
  depends_on = [aws_lb_listener.https, aws_ecs_service.api]
}

# ---- Scaling on CPU, between the minimum and maximum set per environment ----

resource "aws_appautoscaling_target" "this" {
  for_each           = { api = var.api, web = var.web }
  service_namespace  = "ecs"
  resource_id        = "service/${aws_ecs_cluster.this.name}/${each.key}"
  scalable_dimension = "ecs:service:DesiredCount"
  min_capacity       = each.value.min
  max_capacity       = each.value.max
  depends_on         = [aws_ecs_service.api, aws_ecs_service.web]
}

resource "aws_appautoscaling_policy" "cpu" {
  for_each           = aws_appautoscaling_target.this
  name               = "${var.name}-${each.key}-cpu"
  policy_type        = "TargetTrackingScaling"
  service_namespace  = each.value.service_namespace
  resource_id        = each.value.resource_id
  scalable_dimension = each.value.scalable_dimension
  target_tracking_scaling_policy_configuration {
    target_value       = 60
    scale_in_cooldown  = 300
    scale_out_cooldown = 60
    predefined_metric_specification {
      predefined_metric_type = "ECSServiceAverageCPUUtilization"
    }
  }
}

# ---- Tasks run on demand ----

# Each release: apply migrations with the new image before its API tasks start. The only holder of the owner's password.
resource "aws_ecs_task_definition" "migrate" {
  family                   = "${var.name}-migrate"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 512
  memory                   = 1024
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.plain.arn
  container_definitions = jsonencode([{
    name             = "migrate"
    image            = "${var.images.api}:${var.image_tag}"
    essential        = true
    entryPoint       = ["java", "-Dloader.main=com.platform.Migrate", "-cp", "/app.jar", "org.springframework.boot.loader.launch.PropertiesLauncher"]
    environment      = [{ name = "DB_URL", value = local.db_url }]
    secrets          = [{ name = "OWNER_PASSWORD", valueFrom = "${local.platform_secret}:OWNER_PASSWORD::" }]
    logConfiguration = local.log.jobs
  }])
}

# Once, on a new database: create the roles and the database, as RDS's master user.
resource "aws_ecs_task_definition" "db_setup" {
  family                   = "${var.name}-db-setup"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 256
  memory                   = 512
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.plain.arn
  container_definitions = jsonencode([{
    name      = "db-setup"
    image     = "${var.images.db_setup}:${var.image_tag}"
    essential = true
    environment = [
      { name = "PGHOST", value = var.db_address },
      { name = "PGSSLMODE", value = "require" },
    ]
    secrets = concat(
      [
        { name = "POSTGRES_USER", valueFrom = "${var.db_master_secret_arn}:username::" },
        { name = "PGPASSWORD", valueFrom = "${var.db_master_secret_arn}:password::" },
      ],
      [for k in ["OWNER_PASSWORD", "APP_PASSWORD", "RELAY_PASSWORD", "ADMIN_PASSWORD", "FORECAST_PASSWORD"] : { name = k, valueFrom = "${local.platform_secret}:${k}::" }]
    )
    logConfiguration = local.log.jobs
  }])
}

resource "aws_ecs_task_definition" "forecast" {
  family                   = "${var.name}-forecast"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 512
  memory                   = 1024
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.plain.arn
  container_definitions = jsonencode([{
    name      = "forecast"
    image     = "${var.images.forecast}:${var.image_tag}"
    essential = true
    command   = ["python", "forecast.py"] # once; the schedule below runs it nightly
    environment = [
      { name = "PGHOST", value = var.db_address },
      { name = "PGDATABASE", value = "platform" },
      { name = "PGSSLMODE", value = "require" },
    ]
    secrets          = [{ name = "FORECAST_PASSWORD", valueFrom = "${local.platform_secret}:FORECAST_PASSWORD::" }]
    logConfiguration = local.log.jobs
  }])
}

resource "aws_scheduler_schedule" "forecast" {
  name                         = "${var.name}-forecast"
  schedule_expression          = "cron(15 2 * * ? *)"
  schedule_expression_timezone = "Asia/Kolkata"
  flexible_time_window {
    mode = "OFF"
  }
  target {
    arn      = aws_ecs_cluster.this.arn
    role_arn = aws_iam_role.scheduler.arn
    ecs_parameters {
      task_definition_arn = aws_ecs_task_definition.forecast.arn
      launch_type         = "FARGATE"
      network_configuration {
        subnets          = var.private_subnet_ids
        security_groups  = [var.app_security_group_id]
        assign_public_ip = false
      }
    }
    retry_policy {
      maximum_retry_attempts       = 2
      maximum_event_age_in_seconds = 3600
    }
  }
}

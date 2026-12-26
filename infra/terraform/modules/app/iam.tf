data "aws_caller_identity" "current" {}

data "aws_partition" "current" {}

locals {
  assume_ecs = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Principal = { Service = "ecs-tasks.amazonaws.com" }, Action = "sts:AssumeRole" }]
  })
  kafka_resources = [
    var.kafka_cluster_arn,
    "arn:${data.aws_partition.current.partition}:kafka:${var.region}:${data.aws_caller_identity.current.account_id}:topic/${var.kafka_cluster_name}/*",
    "arn:${data.aws_partition.current.partition}:kafka:${var.region}:${data.aws_caller_identity.current.account_id}:group/${var.kafka_cluster_name}/*",
  ]
}

# Starts tasks: pulls images, reads the secrets they are given, writes their logs.
resource "aws_iam_role" "execution" {
  name                 = "${var.name}-task-execution"
  path                 = var.iam_path
  permissions_boundary = var.permissions_boundary_arn
  assume_role_policy   = local.assume_ecs
}

resource "aws_iam_role_policy_attachment" "execution" {
  role       = aws_iam_role.execution.name
  policy_arn = "arn:${data.aws_partition.current.partition}:iam::aws:policy/service-role/AmazonECSTaskExecutionRolePolicy"
}

resource "aws_iam_role_policy" "execution_secrets" {
  role = aws_iam_role.execution.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Effect = "Allow", Action = ["secretsmanager:GetSecretValue"], Resource = [local.platform_secret, local.integrations_secret, var.db_master_secret_arn] },
      { Effect = "Allow", Action = ["ssm:GetParameters"], Resource = [aws_ssm_parameter.collector.arn] },
    ]
  })
}

# What the API itself may do: media in its bucket, Kafka through IAM, metrics to CloudWatch.
resource "aws_iam_role" "api" {
  name                 = "${var.name}-api"
  path                 = var.iam_path
  permissions_boundary = var.permissions_boundary_arn
  assume_role_policy   = local.assume_ecs
}

resource "aws_iam_role_policy" "api" {
  role = aws_iam_role.api.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Effect = "Allow", Action = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"], Resource = "${aws_s3_bucket.media.arn}/*" },
      { Effect = "Allow", Action = ["s3:ListBucket"], Resource = aws_s3_bucket.media.arn },
      {
        Effect = "Allow"
        Action = ["kafka-cluster:Connect", "kafka-cluster:DescribeCluster", "kafka-cluster:CreateTopic", "kafka-cluster:DescribeTopic", "kafka-cluster:ReadData",
        "kafka-cluster:WriteData", "kafka-cluster:WriteDataIdempotently", "kafka-cluster:AlterGroup", "kafka-cluster:DescribeGroup"]
        Resource = local.kafka_resources
      },
      { Effect = "Allow", Action = ["cloudwatch:PutMetricData"], Resource = "*", Condition = { StringEquals = { "cloudwatch:namespace" = "RestaurantPlatform" } } },
      { Effect = "Allow", Action = ["logs:CreateLogStream", "logs:PutLogEvents", "logs:DescribeLogStreams", "logs:CreateLogGroup"], Resource = "${aws_cloudwatch_log_group.metrics.arn}:*" },
    ]
  })
}

# The website's server and the jobs need nothing beyond their logs.
resource "aws_iam_role" "plain" {
  name                 = "${var.name}-plain-task"
  path                 = var.iam_path
  permissions_boundary = var.permissions_boundary_arn
  assume_role_policy   = local.assume_ecs
}

# EventBridge Scheduler starts the nightly forecast task.
resource "aws_iam_role" "scheduler" {
  name                 = "${var.name}-scheduler"
  path                 = var.iam_path
  permissions_boundary = var.permissions_boundary_arn
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Principal = { Service = "scheduler.amazonaws.com" }, Action = "sts:AssumeRole" }]
  })
}

resource "aws_iam_role_policy" "scheduler" {
  role = aws_iam_role.scheduler.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Effect = "Allow", Action = ["ecs:RunTask"], Resource = [replace(aws_ecs_task_definition.forecast.arn, "/:\\d+$/", ":*")] },
      { Effect = "Allow", Action = ["iam:PassRole"], Resource = [aws_iam_role.execution.arn, aws_iam_role.plain.arn] },
    ]
  })
}

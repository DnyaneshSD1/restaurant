output "cluster_name" {
  value = aws_ecs_cluster.this.name
}

output "cluster_arn" {
  value = aws_ecs_cluster.this.arn
}

output "api_service" {
  value = aws_ecs_service.api.name
}

output "web_service" {
  value = aws_ecs_service.web.name
}

output "migrate_task_definition" {
  value = aws_ecs_task_definition.migrate.arn
}

output "db_setup_task_definition" {
  value = aws_ecs_task_definition.db_setup.arn
}

output "alb_arn_suffix" {
  value = aws_lb.this.arn_suffix
}

output "api_target_group_arn_suffix" {
  value = aws_lb_target_group.api.arn_suffix
}

output "web_target_group_arn_suffix" {
  value = aws_lb_target_group.web.arn_suffix
}

output "api_log_group" {
  value = aws_cloudwatch_log_group.api.name
}

output "media_bucket" {
  value = aws_s3_bucket.media.bucket
}

output "secrets_arn" {
  value = aws_secretsmanager_secret.platform.arn
}

output "integrations_secret_arn" {
  value = aws_secretsmanager_secret.integrations.arn
}

output "url" {
  value = "https://${var.domain}"
}

output "url" {
  value = module.app.url
}

output "cluster" {
  value = module.app.cluster_name
}

output "migrate_task_definition" {
  value = module.app.migrate_task_definition
}

output "db_setup_task_definition" {
  value = module.app.db_setup_task_definition
}

output "private_subnet_ids" {
  value = module.network.private_subnet_ids
}

output "app_security_group_id" {
  value = module.network.app_security_group_id
}

output "integrations_secret_arn" {
  value       = module.app.integrations_secret_arn
  description = "Fill in mail, Razorpay and GST details here after the first apply"
}

output "alarm_topic_arn" {
  value = module.monitoring.alarm_topic_arn
}

output "db_address" {
  value = aws_db_instance.this.address
}

output "db_arn" {
  value = aws_db_instance.this.arn
}

output "db_identifier" {
  value = aws_db_instance.this.identifier
}

output "db_master_secret_arn" {
  value = aws_db_instance.this.master_user_secret[0].secret_arn
}

output "redis_url" {
  value     = "rediss://:${random_password.redis.result}@${aws_elasticache_replication_group.this.primary_endpoint_address}:6379"
  sensitive = true
}

output "redis_id" {
  value = aws_elasticache_replication_group.this.id
}

output "kafka_bootstrap" {
  value = data.aws_msk_bootstrap_brokers.this.bootstrap_brokers_sasl_iam
}

output "kafka_cluster_arn" {
  value = aws_msk_serverless_cluster.this.arn
}

output "kafka_cluster_name" {
  value = aws_msk_serverless_cluster.this.cluster_name
}

output "kms_key_arn" {
  value = aws_kms_key.data.arn
}

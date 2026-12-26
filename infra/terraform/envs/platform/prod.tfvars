# Production: three zones, a standby database, a Redis replica, backups copied to Hyderabad. Replace the domain,
# zone and emails with your own. Sizes suit the first few hundred restaurants; docs/performance.md says when to grow.
environment    = "prod"
domain         = "app.example.in"
hosted_zone_id = "Z0000000000000000000"
mail_from      = "no-reply@example.in"
alarm_emails   = ["oncall@example.in"]

vpc_cidr           = "10.50.0.0/16"
zone_count         = 3
nat_per_zone       = true
db_instance_class  = "db.r7g.large"
db_storage_gb      = 100
db_multi_az        = true
backup_days        = 35
snapshot_keep_days = 90
backup_copy        = true
redis_node_type    = "cache.r7g.large"
redis_replicas     = 1
api                = { cpu = 2048, memory = 4096, min = 2, max = 8 }
web                = { cpu = 1024, memory = 2048, min = 2, max = 6 }
db_pool            = 20
log_days           = 90
protect            = true

# permissions_boundary_arn = "arn:aws:iam::123456789012:policy/core-ServiceRolePermissionsBoundary"

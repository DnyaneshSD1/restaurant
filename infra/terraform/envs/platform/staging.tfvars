# Staging: one of everything, small, and easy to tear down. Replace the domain, zone and emails with your own.
environment    = "staging"
domain         = "staging.example.in"
hosted_zone_id = "Z0000000000000000000"
mail_from      = "no-reply@staging.example.in"
alarm_emails   = []

zone_count        = 2
nat_per_zone      = false
db_instance_class = "db.t4g.medium"
db_multi_az       = false
backup_days       = 3
redis_replicas    = 0
api               = { cpu = 1024, memory = 2048, min = 1, max = 2 }
web               = { cpu = 512, memory = 1024, min = 1, max = 2 }
log_days          = 14
protect           = false

# permissions_boundary_arn = "arn:aws:iam::123456789012:policy/core-ServiceRolePermissionsBoundary"

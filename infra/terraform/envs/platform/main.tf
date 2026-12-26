# One environment (staging or prod) of the platform. The same code serves both; staging.tfvars and prod.tfvars hold
# the differences, and each has its own state:
#   terraform init -backend-config=staging.backend.hcl && terraform apply -var-file=staging.tfvars -var image_tag=<commit>

terraform {
  required_version = ">= 1.10"
  required_providers {
    aws    = { source = "hashicorp/aws", version = "~> 6.0" }
    random = { source = "hashicorp/random", version = "~> 3.6" }
  }
  backend "s3" {}
}

provider "aws" {
  region = var.region
  default_tags {
    tags = { Project = "restaurant-platform", Environment = var.environment, ManagedBy = "terraform" }
  }
}

# A second region for copies of the daily database snapshots, in production.
provider "aws" {
  alias  = "dr"
  region = var.backup_copy_region
  default_tags {
    tags = { Project = "restaurant-platform", Environment = var.environment, ManagedBy = "terraform" }
  }
}

locals {
  name = "platform-${var.environment}"
}

data "aws_ecr_repository" "this" {
  for_each = toset(["api", "web", "forecast", "db-setup"])
  name     = "restaurant-platform/${each.key}"
}

resource "aws_backup_vault" "dr" {
  count    = var.backup_copy ? 1 : 0
  provider = aws.dr
  name     = "${local.name}-dr"
}

module "network" {
  source                   = "../../modules/network"
  name                     = local.name
  region                   = var.region
  cidr                     = var.vpc_cidr
  zone_count               = var.zone_count
  nat_per_zone             = var.nat_per_zone
  iam_path                 = var.iam_path
  permissions_boundary_arn = var.permissions_boundary_arn
}

module "data" {
  source                   = "../../modules/data"
  name                     = local.name
  vpc_id                   = module.network.vpc_id
  data_subnet_ids          = module.network.data_subnet_ids
  app_security_group_id    = module.network.app_security_group_id
  db_instance_class        = var.db_instance_class
  db_storage_gb            = var.db_storage_gb
  db_multi_az              = var.db_multi_az
  backup_days              = var.backup_days
  snapshot_keep_days       = var.snapshot_keep_days
  backup_copy_vault_arn    = var.backup_copy ? aws_backup_vault.dr[0].arn : null
  redis_node_type          = var.redis_node_type
  redis_replicas           = var.redis_replicas
  protect                  = var.protect
  iam_path                 = var.iam_path
  permissions_boundary_arn = var.permissions_boundary_arn
}

module "app" {
  source                = "../../modules/app"
  name                  = local.name
  environment           = var.environment
  region                = var.region
  domain                = var.domain
  hosted_zone_id        = var.hosted_zone_id
  mail_from             = var.mail_from
  vpc_id                = module.network.vpc_id
  public_subnet_ids     = module.network.public_subnet_ids
  private_subnet_ids    = module.network.private_subnet_ids
  app_security_group_id = module.network.app_security_group_id
  images = {
    api      = data.aws_ecr_repository.this["api"].repository_url
    web      = data.aws_ecr_repository.this["web"].repository_url
    forecast = data.aws_ecr_repository.this["forecast"].repository_url
    db_setup = data.aws_ecr_repository.this["db-setup"].repository_url
  }
  image_tag                = var.image_tag
  db_address               = module.data.db_address
  db_master_secret_arn     = module.data.db_master_secret_arn
  redis_url                = module.data.redis_url
  kafka_bootstrap          = module.data.kafka_bootstrap
  kafka_cluster_arn        = module.data.kafka_cluster_arn
  kafka_cluster_name       = module.data.kafka_cluster_name
  api                      = var.api
  web                      = var.web
  db_pool                  = var.db_pool
  log_days                 = var.log_days
  protect                  = var.protect
  waf_rate_limits          = var.waf_rate_limits
  iam_path                 = var.iam_path
  permissions_boundary_arn = var.permissions_boundary_arn
}

module "monitoring" {
  source                      = "../../modules/monitoring"
  name                        = local.name
  environment                 = var.environment
  region                      = var.region
  alarm_emails                = var.alarm_emails
  cluster_name                = module.app.cluster_name
  alb_arn_suffix              = module.app.alb_arn_suffix
  api_target_group_arn_suffix = module.app.api_target_group_arn_suffix
  web_target_group_arn_suffix = module.app.web_target_group_arn_suffix
  api_log_group               = module.app.api_log_group
  db_identifier               = module.data.db_identifier
  redis_id                    = module.data.redis_id
}

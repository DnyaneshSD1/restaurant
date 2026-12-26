variable "environment" {
  type = string
}

variable "region" {
  type    = string
  default = "ap-south-1"
}

variable "image_tag" {
  type        = string
  description = "The commit whose images to run; set by the deploy workflow"
}

variable "domain" {
  type = string
}

variable "hosted_zone_id" {
  type = string
}

variable "mail_from" {
  type = string
}

variable "alarm_emails" {
  type    = list(string)
  default = []
}

variable "vpc_cidr" {
  type    = string
  default = "10.40.0.0/16"
}

variable "zone_count" {
  type    = number
  default = 2
}

variable "nat_per_zone" {
  type    = bool
  default = false
}

variable "db_instance_class" {
  type    = string
  default = "db.t4g.medium"
}

variable "db_storage_gb" {
  type    = number
  default = 50
}

variable "db_multi_az" {
  type    = bool
  default = false
}

variable "db_pool" {
  type    = number
  default = 20
}

variable "backup_days" {
  type    = number
  default = 7
}

variable "snapshot_keep_days" {
  type    = number
  default = 35
}

variable "backup_copy" {
  type    = bool
  default = false
}

variable "backup_copy_region" {
  type    = string
  default = "ap-south-2" # Hyderabad: copies stay in India
}

variable "redis_node_type" {
  type    = string
  default = "cache.t4g.small"
}

variable "redis_replicas" {
  type    = number
  default = 0
}

variable "api" {
  type    = object({ cpu = number, memory = number, min = number, max = number })
  default = { cpu = 1024, memory = 2048, min = 1, max = 3 }
}

variable "web" {
  type    = object({ cpu = number, memory = number, min = number, max = number })
  default = { cpu = 512, memory = 1024, min = 1, max = 2 }
}

variable "log_days" {
  type    = number
  default = 30
}

variable "protect" {
  type    = bool
  default = true
}

variable "waf_rate_limits" {
  type    = object({ all = number, auth = number, qr = number })
  default = { all = 3000, auth = 300, qr = 1500 }
}

variable "iam_path" {
  type    = string
  default = "/"
}

variable "permissions_boundary_arn" {
  type    = string
  default = null
}

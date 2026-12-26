variable "name" {
  type        = string
  description = "Prefix for every resource, such as platform-staging"
}

variable "environment" {
  type        = string
  description = "staging or prod; also the Spring profile"
  validation {
    condition     = contains(["staging", "prod"], var.environment)
    error_message = "Use staging or prod."
  }
}

variable "region" {
  type = string
}

variable "domain" {
  type        = string
  description = "Where restaurants open the platform, such as app.example.in"
}

variable "hosted_zone_id" {
  type        = string
  description = "Route 53 zone for the domain; the certificate is validated and the address published there"
}

variable "mail_from" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "public_subnet_ids" {
  type = list(string)
}

variable "private_subnet_ids" {
  type = list(string)
}

variable "app_security_group_id" {
  type = string
}

variable "images" {
  type        = object({ api = string, web = string, forecast = string, db_setup = string })
  description = "Repository URLs, without tags"
}

variable "image_tag" {
  type        = string
  description = "The release to run: the git commit the images were built from"
}

variable "db_address" {
  type = string
}

variable "db_master_secret_arn" {
  type = string
}

variable "redis_url" {
  type      = string
  sensitive = true
}

variable "kafka_bootstrap" {
  type = string
}

variable "kafka_cluster_arn" {
  type = string
}

variable "kafka_cluster_name" {
  type = string
}

variable "api" {
  type    = object({ cpu = number, memory = number, min = number, max = number })
  default = { cpu = 1024, memory = 2048, min = 2, max = 6 }
}

variable "web" {
  type    = object({ cpu = number, memory = number, min = number, max = number })
  default = { cpu = 512, memory = 1024, min = 2, max = 4 }
}

variable "db_pool" {
  type        = number
  default     = 20
  description = "Connections per API task; tasks × pool must stay under the database's limit"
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
  type        = object({ all = number, auth = number, qr = number })
  default     = { all = 3000, auth = 300, qr = 1500 }
  description = "Requests per address per five minutes"
}

variable "iam_path" {
  type    = string
  default = "/"
}

variable "permissions_boundary_arn" {
  type    = string
  default = null
}

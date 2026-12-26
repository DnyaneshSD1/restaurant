variable "name" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "data_subnet_ids" {
  type = list(string)
}

variable "app_security_group_id" {
  type        = string
  description = "The tasks' security group; the only one allowed in"
}

variable "postgres_major" {
  type    = string
  default = "16"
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

variable "backup_days" {
  type        = number
  default     = 7
  description = "Point-in-time recovery window, 1 to 35 days"
}

variable "snapshot_keep_days" {
  type    = number
  default = 35
}

variable "backup_copy_vault_arn" {
  type        = string
  default     = null
  description = "A backup vault in another region to copy daily snapshots to"
}

variable "redis_node_type" {
  type    = string
  default = "cache.t4g.small"
}

variable "redis_replicas" {
  type    = number
  default = 0
}

variable "protect" {
  type        = bool
  default     = true
  description = "Deletion protection and a final snapshot; false only for throwaway environments"
}

variable "iam_path" {
  type    = string
  default = "/"
}

variable "permissions_boundary_arn" {
  type    = string
  default = null
}

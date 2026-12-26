variable "name" {
  type        = string
  description = "Prefix for every resource, such as platform-staging"
}

variable "region" {
  type = string
}

variable "cidr" {
  type    = string
  default = "10.40.0.0/16"
}

variable "zone_count" {
  type    = number
  default = 2
  validation {
    condition     = var.zone_count >= 2 && var.zone_count <= 3
    error_message = "Use two or three zones."
  }
}

variable "nat_per_zone" {
  type    = bool
  default = false
}

variable "flow_logs" {
  type    = bool
  default = true
}

variable "iam_path" {
  type    = string
  default = "/"
}

variable "permissions_boundary_arn" {
  type        = string
  default     = null
  description = "Attached to every IAM role this module makes, for accounts that require one"
}

variable "name" {
  type = string
}

variable "environment" {
  type = string
}

variable "region" {
  type = string
}

variable "alarm_emails" {
  type        = list(string)
  default     = []
  description = "People told when an alarm goes off; each confirms by email first"
}

variable "cluster_name" {
  type = string
}

variable "alb_arn_suffix" {
  type = string
}

variable "api_target_group_arn_suffix" {
  type = string
}

variable "web_target_group_arn_suffix" {
  type = string
}

variable "api_log_group" {
  type = string
}

variable "db_identifier" {
  type = string
}

variable "redis_id" {
  type = string
}

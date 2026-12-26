# Once per AWS account: image repositories and the roles GitHub Actions takes on to deploy, by OIDC, with no stored
# keys. Staging and production can share an account (as here) or each run this in their own.

terraform {
  required_version = ">= 1.10"
  required_providers {
    aws = { source = "hashicorp/aws", version = "~> 6.0" }
  }
  backend "s3" {}
}

provider "aws" {
  region = var.region
  default_tags {
    tags = { Project = "restaurant-platform", Environment = "shared", ManagedBy = "terraform" }
  }
}

variable "region" {
  type    = string
  default = "ap-south-1"
}

variable "github_repository" {
  type        = string
  description = "owner/name of the repository that deploys, such as aadesh/restaurant-platform"
}

variable "environments" {
  type    = list(string)
  default = ["staging", "prod"]
}

variable "deploy_policy_arns" {
  type        = list(string)
  default     = ["arn:aws:iam::aws:policy/AdministratorAccess"]
  description = "What a deploy may do. Terraform manages networks, databases and roles, so this is broad; the boundary below narrows it"
}

variable "iam_path" {
  type    = string
  default = "/"
}

variable "permissions_boundary_arn" {
  type    = string
  default = null
}

variable "create_github_oidc_provider" {
  type        = bool
  default     = true
  description = "False when the account already has token.actions.githubusercontent.com"
}

resource "aws_ecr_repository" "this" {
  for_each             = toset(["api", "web", "forecast", "db-setup"])
  name                 = "restaurant-platform/${each.key}"
  image_tag_mutability = "IMMUTABLE" # a commit's image never changes, so a rollback runs exactly what ran before
  image_scanning_configuration {
    scan_on_push = true
  }
  encryption_configuration {
    encryption_type = "AES256"
  }
}

resource "aws_ecr_lifecycle_policy" "this" {
  for_each   = aws_ecr_repository.this
  repository = each.value.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "Keep the last 60 releases"
      selection    = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = 60 }
      action       = { type = "expire" }
    }]
  })
}

resource "aws_iam_openid_connect_provider" "github" {
  count          = var.create_github_oidc_provider ? 1 : 0
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

data "aws_caller_identity" "current" {}

locals {
  oidc_arn = var.create_github_oidc_provider ? aws_iam_openid_connect_provider.github[0].arn : "arn:aws:iam::${data.aws_caller_identity.current.account_id}:oidc-provider/token.actions.githubusercontent.com"
}

# One role per GitHub environment, usable only by workflow jobs that run in that environment (so production needs
# the approval configured on GitHub's "prod" environment).
resource "aws_iam_role" "deploy" {
  for_each             = toset(var.environments)
  name                 = "restaurant-platform-deploy-${each.key}"
  path                 = var.iam_path
  permissions_boundary = var.permissions_boundary_arn
  max_session_duration = 7200
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Federated = local.oidc_arn }
      Action    = "sts:AssumeRoleWithWebIdentity"
      Condition = {
        StringEquals = {
          "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
          "token.actions.githubusercontent.com:sub" = "repo:${var.github_repository}:environment:${each.key}"
        }
      }
    }]
  })
}

resource "aws_iam_role_policy_attachment" "deploy" {
  for_each   = { for pair in setproduct(var.environments, var.deploy_policy_arns) : "${pair[0]}|${pair[1]}" => pair }
  role       = aws_iam_role.deploy[each.value[0]].name
  policy_arn = each.value[1]
}

# Building images happens before any environment is chosen, so pushing has its own small role, for master only.
resource "aws_iam_role" "push" {
  name                 = "restaurant-platform-image-push"
  path                 = var.iam_path
  permissions_boundary = var.permissions_boundary_arn
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Federated = local.oidc_arn }
      Action    = "sts:AssumeRoleWithWebIdentity"
      Condition = {
        StringEquals = {
          "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
          "token.actions.githubusercontent.com:sub" = "repo:${var.github_repository}:ref:refs/heads/master"
        }
      }
    }]
  })
}

resource "aws_iam_role_policy" "push" {
  role = aws_iam_role.push.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Effect = "Allow", Action = ["ecr:GetAuthorizationToken"], Resource = "*" },
      {
        Effect   = "Allow"
        Action   = ["ecr:BatchCheckLayerAvailability", "ecr:BatchGetImage", "ecr:CompleteLayerUpload", "ecr:InitiateLayerUpload", "ecr:PutImage", "ecr:UploadLayerPart", "ecr:DescribeImages"]
        Resource = [for r in aws_ecr_repository.this : r.arn]
      },
    ]
  })
}

output "repositories" {
  value = { for k, r in aws_ecr_repository.this : k => r.repository_url }
}

output "push_role_arn" {
  value = aws_iam_role.push.arn
}

output "deploy_role_arns" {
  value = { for k, r in aws_iam_role.deploy : k => r.arn }
}

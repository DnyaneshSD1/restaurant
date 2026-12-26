# Deployment

The platform runs on AWS in Mumbai (`ap-south-1`), built with Terraform from `infra/terraform` and deployed by GitHub Actions (`.github/workflows/deploy.yml`). Staging and production use the same code; `staging.tfvars` and `prod.tfvars` hold what differs.

## What runs where

| Part | AWS service | Staging | Production |
|---|---|---|---|
| Website and API address | Application Load Balancer with AWS WAF, certificate from ACM | One address, `/api/*` to the API | Same |
| API | ECS Fargate, private subnets | 1–2 tasks, 1 vCPU, 2 GB | 2–8 tasks, 2 vCPU, 4 GB, scaled on CPU |
| Website's server | ECS Fargate; calls the API inside the VPC | 1–2 tasks | 2–6 tasks |
| Database | RDS PostgreSQL 16, encrypted, TLS only | `db.t4g.medium`, one zone, 3 days of point-in-time recovery | `db.r7g.large`, standby in a second zone, 35 days of point-in-time recovery, daily snapshots kept 90 days and copied to Hyderabad |
| Cache (rate limits, ended sessions) | ElastiCache Redis 7, TLS and a password | One node | Primary and replica |
| Events | Amazon MSK Serverless, IAM sign-in | Same | Same |
| Menu photos and logos | S3, private, through CloudFront | Same | Same |
| Nightly forecasts | ECS task started by EventBridge Scheduler at 02:15 India time | Same | Same |
| Secrets | Secrets Manager: `platform-<env>/platform` (made by Terraform) and `platform-<env>/integrations` (filled by you) | | |
| Logs | CloudWatch Logs: `/platform/<env>/api`, `/web`, `/jobs`; WAF blocks in `aws-waf-logs-platform-<env>` | 14 days | 90 days |
| Metrics and alarms | CloudWatch, from the load balancer, ECS, RDS and the API's own figures | | Alarms email the on-call list |

Each API task runs a small collector beside it that reads the API's metrics on its private management port (8081) and sends them to CloudWatch. That port is never behind the load balancer; `/actuator` paths return 404 from outside.

## One-time setup

You need an AWS account (or two, for separate staging and production), a Route 53 hosted zone for your domain, and Terraform 1.10 or newer.

1. **A bucket for Terraform's state**, once per account, versioned and encrypted:

   ```sh
   aws s3api create-bucket --bucket <state-bucket> --region ap-south-1 --create-bucket-configuration LocationConstraint=ap-south-1
   aws s3api put-bucket-versioning --bucket <state-bucket> --versioning-configuration Status=Enabled
   aws s3api put-public-access-block --bucket <state-bucket> --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
   ```

2. **Image repositories and deploy roles** (`envs/shared`), once per account:

   ```sh
   cd infra/terraform/envs/shared
   cp backend.hcl.example backend.hcl            # put in the bucket name
   cp terraform.tfvars.example terraform.tfvars  # your GitHub repository, and your permissions boundary if the account needs one
   terraform init -backend-config=backend.hcl && terraform apply
   ```

   If your account requires a permissions boundary on every role (for example `core-ServiceRolePermissionsBoundary`), set `permissions_boundary_arn` here and in the environment's tfvars; every role Terraform makes then carries it. Set `iam_path` if roles must sit under a path. If the account already trusts GitHub's OIDC provider, set `create_github_oidc_provider = false`.

3. **Settings for each environment**: edit `infra/terraform/envs/platform/staging.tfvars` and `prod.tfvars` with your domain, Route 53 zone ID, sender address and alarm emails, and commit them. They hold no secrets. A deploy refuses to run while they still say `example.in`.

4. **GitHub**:
   - Repository variables: `AWS_REGION` (`ap-south-1`), `TF_STATE_BUCKET`, `AWS_PUSH_ROLE_ARN` (the `push_role_arn` output).
   - Environments `staging` and `prod`, each with the variable `AWS_DEPLOY_ROLE_ARN` (from `deploy_role_arns`). Give `prod` **required reviewers**: that is the production approval.

5. **The first deploy.** Push to `master` (or run **Deploy** by hand). Staging is built in about 25 minutes the first time; most of it is RDS and CloudFront.

6. **Fill in the integrations secret** (`platform-<env>/integrations`, also printed as `integrations_secret_arn`) in the Secrets Manager console: the SMTP server for email (for example Amazon SES's SMTP endpoint with SMTP credentials; verify the sender's domain in SES first), and, when you have them, the Razorpay keys and the platform's GST details. Empty Razorpay or GST values switch those features off honestly. Then restart the API so it reads them: `aws ecs update-service --cluster platform-<env> --service api --force-new-deployment`.

7. **The first Super Admin**: as in DEVELOPMENT.md, but against the deployed database. Run `tools/create-platform-admin.sh` from a machine that can reach it (for example with `aws ecs execute-command` turned on briefly, or a bastion), or insert the row through the RDS query editor.

8. **Razorpay's webhook addresses** point at `https://<domain>/api/v1/webhooks/...`, as shown in the Payments page.

9. **Format the Terraform files once**: `terraform fmt -recursive infra/terraform`, commit, and remove `continue-on-error` from the Formatting step in `ci.yml` so formatting is enforced from then on. (The files were written without access to Terraform's formatter; `terraform validate` already runs in CI.)

## How a release goes out

`deploy.yml` runs after CI passes on `master`:

1. **Images**: the API, website, forecast job and database setup are built once per commit and pushed to ECR, tagged with the commit. Tags cannot be overwritten, so a commit's images never change.
2. **Staging**, then **production** after approval, each by `deploy-environment.yml`:
   1. Terraform makes sure the network, data stores and the two one-off tasks exist.
   2. **Database setup** runs: missing roles and the database are created, and each role's password is set from the secret. It is safe every time.
   3. **Migrations** run with the new image (`com.platform.Migrate`), the only task holding the owner's password. API tasks have Flyway switched off.
   4. Terraform applies everything else: new task definitions for the API and website. ECS starts new tasks, waits for them to pass health checks, then drains the old ones. If new tasks keep failing, ECS rolls back by itself.
   5. A smoke test checks the website, a public API call, and that `/actuator` is not reachable.

**Migrations must work with the release before them**, because old tasks keep serving while new ones start. Add a column, table or index in one release; stop using and then remove the old one in a later release. Never rename in place.

## Rolling back

Run **Deploy** by hand (Actions, Deploy, Run workflow) with the earlier commit. Its images are still in ECR, so nothing is rebuilt. Database changes are not rolled back; because migrations only add, the earlier release runs against the newer database. If a migration itself must be undone, write a new migration that does it.

## Costs to expect

At list prices in Mumbai, staging runs at roughly US$250–350 a month (most of it NAT, the load balancer, RDS and Fargate), and production at the sizes in `prod.tfvars` at roughly US$1,100–1,500 a month before data transfer. MSK Serverless and CloudWatch scale with use. Check with the AWS Pricing Calculator before launch.

## Changing sizes

Edit the tfvars and let the pipeline apply them. `api.max` × `db_pool` must stay well under the database's connection limit (about 1,700 on `db.r7g.large`). Moving RDS to a larger class causes a short failover in production (the standby takes over); do it in a quiet hour.

## Tearing down staging

`protect = false` in staging lets `terraform destroy -var-file=staging.tfvars -var image_tag=<any>` remove everything, database included. Production keeps deletion protection and a final snapshot.

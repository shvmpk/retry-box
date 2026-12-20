# RetryBox single-host AWS deployment kit

This directory is a ready-to-use, **not yet applied** deployment kit for running RetryBox on a
single EC2 instance in AWS. Nothing here has been provisioned automatically, and CI only validates
the configuration. Run the steps below when you decide to enable a live deployment.

The stack is the full collection of services: PostgreSQL, RabbitMQ, the API and worker containers,
the dashboard, Prometheus, Grafana, and Caddy as the public HTTPS/HTTP entrypoint. Docker images are
built by GitHub Actions and pulled from Amazon ECR; there are no AWS access keys stored in GitHub.
Deployment uses GitHub OIDC and AWS Systems Manager (SSM) Run Command, and there is no inbound SSH.

```text
GitHub Actions (OIDC role)
  │ push images by git SHA
  v
Amazon ECR
  │ SSM Run Command: git checkout <sha>, docker compose pull/up
  v
EC2 instance (Docker Compose)
  └─ Caddy :80/:443 (basic auth, health probes public) ──> dashboard:80 ──> api:8080
     internal: postgres, rabbitmq, api, worker x2, prometheus, grafana
     loopback-only: 127.0.0.1:9090 Prometheus, 127.0.0.1:3001 Grafana, 127.0.0.1:15672 RabbitMQ UI
```

## Files

| File | Purpose |
| --- | --- |
| `compose.prod.yaml` | Production Compose stack. Only Caddy publishes public ports; monitoring and RabbitMQ management bind to loopback. |
| `Caddyfile` | Caddy reverse proxy with basic auth for the dashboard/API and unauthenticated readiness/liveness probes. Supports `:80` or a domain with automatic HTTPS. |
| `env.example` | Reference environment file showing every variable. Copy to an untracked env file for manual runs or let Terraform generate `/opt/retrybox/.env`. |
| `deploy-on-instance.sh` | Runs on the EC2 instance over SSM. Pulls the requested ECR images, updates the stack, checks API readiness, and rolls back to the previous image set on failure. |
| `terraform/` | Terraform for the EC2 instance, ECR repositories, security group, Elastic IP, instance IAM profile, and the GitHub OIDC deploy role. |
| `../.github/workflows/deploy.yml` | Dormant deployment workflow: builds images for `linux/amd64`, pushes them to ECR, runs the SSM command, and smoke-tests the public URL. |
| `../monitoring/` | Prometheus scrape config, the `RetryBoxDeadLetterQueueGrowing` alert rule, Grafana datasource provisioning, and the `RetryBox Operations` dashboard. |

## Prerequisites

- An AWS account and credentials with permissions to create EC2, ECR, IAM, and Elastic IP resources
  for the initial `terraform apply` (for example, an administrator profile in the target account).
  The deployed GitHub workflow itself only uses OIDC and scoped permissions.
- A default VPC and at least one default subnet in the target region, or adjust the networking in
  `terraform/main.tf` to use your own VPC/subnets.
- Terraform `>= 1.6.0` (CI validates with Terraform `1.9.8`).
- This GitHub repository pushed to `main` with Actions enabled (`shvmpk/retry-box` by default; change
  `github_repo` if you use a fork).
- Docker Hub reachable from the instance so it can pull PostgreSQL, RabbitMQ, Prometheus, Grafana,
  and Caddy images. ECR images are pulled with the instance role.

## 1. Provision AWS resources with Terraform

```bash
cd deploy/terraform
cp terraform.tfvars.example terraform.tfvars
# Edit terraform.tfvars: set region, instance_type, allowed_cidrs, site_address, etc.
terraform init
terraform plan -out=retrybox.tfplan
terraform apply retrybox.tfplan
```

`terraform.tfvars` and Terraform state are git-ignored. Keep state secure or move it to a remote
backend before using this for a long-lived environment.

Useful variables:

| Variable | Default | Notes |
| --- | --- | --- |
| `aws_region` | `us-east-1` | Region for EC2, ECR, and IAM resources. |
| `instance_type` | `t3.medium` | 4 GiB is a practical starting size for running the full Compose stack. |
| `allowed_cidrs` | `["0.0.0.0/0"]` | Restrict public 80/443 access to operator IPs if this is not a public demo. |
| `site_address` | `:80` | `:80` gives plain HTTP on the Elastic IP. Set a domain such as `retrybox.example.com` after pointing its DNS A record at `public_ip` for automatic HTTPS. |
| `demo_enabled` | `true` | Enables demo mode for the `demo` tenant so the dashboard is populated and the worker-kill drill has a long-running job. Set `false` for a real deployment. |
| `allowed_tenants` | `demo` | Comma-separated tenant allowlist. |
| `worker_replicas` | `2` | Number of worker containers in the stack. |
| `spring_profiles_active` | `default` | Keep `default` with `demo_enabled = true`. For a real deployment set `demo_enabled = false` and `spring_profiles_active = "prod"` to disable Swagger/API docs and use ECS JSON logs. |
| `dashboard_basic_auth_user` / `dashboard_basic_auth_hash` | `admin` / hash of `admin` | Change before exposing publicly. Generate a hash with `docker run --rm caddy:2-alpine caddy hash-password --plaintext 'your-password'`. |

After `apply`, Terraform prints:

- `instance_id` → GitHub Actions variable `EC2_INSTANCE_ID`
- `public_ip` / `public_url` → use `public_url` for the GitHub Actions variable `PUBLIC_URL`
- `aws_region` → GitHub Actions variable `AWS_REGION` (unless `us-east-1`)
- `github_deploy_role_arn` → GitHub Actions variable `AWS_ROLE_ARN`
- `ecr_api_repository_url` and `ecr_dashboard_repository_url` → repositories named `retrybox` and
  `retrybox-dashboard`
- `grafana_admin_password` (sensitive) → Grafana login for the loopback-only UI
- `operator_access` → SSM port-forwarding commands for Grafana, Prometheus, and RabbitMQ

The instance boot script installs Docker, the AWS CLI, and the SSM Agent, writes
`/opt/retrybox/.env` with generated database/broker/Grafana credentials and the basic-auth settings,
and clones this repository to `/opt/retrybox/repo`. It does not start containers; the first
deployment workflow run pulls and starts the stack.

## 2. Configure GitHub Actions variables

In the GitHub repository, open **Settings → Secrets and variables → Actions → Variables** and add:

| Variable | Required | Value |
| --- | --- | --- |
| `AWS_ROLE_ARN` | yes | Terraform output `github_deploy_role_arn` |
| `EC2_INSTANCE_ID` | yes | Terraform output `instance_id` |
| `AWS_REGION` | optional | Terraform output `aws_region` (defaults to `us-east-1` in the workflow) |
| `PUBLIC_URL` | recommended | Terraform output `public_url`; enables the post-deploy public health smoke test |

No AWS secrets or access keys are required in GitHub. The workflow assumes the deploy role through
GitHub OIDC, and the role trust policy only accepts tokens for `refs/heads/main` in this repository
(`github_repo` / `github_branch` in Terraform). If you want manual approval before a deployment,
add a protected GitHub environment to the `deploy` job; because GitHub then issues the
`environment:<name>` subject instead of the branch subject, update the IAM trust condition to allow
that environment (and keep deployment branches restricted to `main`).

## 3. Run the first deployment

Open **Actions → Deploy to EC2 → Run workflow** on `main`. The workflow:

1. Builds the API/worker and dashboard images for `linux/amd64` and pushes them to ECR tagged with
   the commit SHA.
2. Sends an SSM Run Command that checks out that commit under `/opt/retrybox/repo`, logs in to ECR
   on the instance, and runs `deploy/deploy-on-instance.sh`.
3. The instance pulls the images, runs `docker compose up -d --remove-orphans --wait`, checks API
   readiness, and rolls back to the previous image set if any step fails.
4. Smoke-tests `PUBLIC_URL/actuator/health/readiness` when `PUBLIC_URL` is set.

A manual run on `main` is always allowed (other refs cannot assume the OIDC role). Automatic
deployment after a successful CI run on `main` stays **dormant** until you add the repository
variable `AWS_DEPLOY_ENABLED` with value `true`. Without that variable, CI deploys nothing.

Verify the public endpoint:

```bash
curl -fsS "https://retrybox.example.com/actuator/health/readiness"   # or http://<public_ip>/...
```

The dashboard/API are protected by Caddy basic auth (default `admin` / `admin` unless you changed
the hash in `.env`). The health endpoints above are intentionally unauthenticated for smoke checks.
The dashboard is at the public URL; Swagger UI is under `/swagger-ui.html` behind the same auth
(disabled when `spring_profiles_active = "prod"`).

## Operator access to internal tools

Prometheus (`9090`), Grafana (`3001`), and RabbitMQ management (`15672`) are bound to loopback on
the EC2 instance. Open them through SSM port forwarding; run the command printed in
`terraform output operator_access`:

```bash
aws ssm start-session --target "$EC2_INSTANCE_ID" \
  --document-name AWS-StartPortForwardingSession \
  --parameters '{"portNumber":["3001"],"localPortNumber":["3001"]}'
# then open http://localhost:3001 and log in with admin + `terraform output -raw grafana_admin_password`

aws ssm start-session --target "$EC2_INSTANCE_ID" \
  --document-name AWS-StartPortForwardingSession \
  --parameters '{"portNumber":["9090"],"localPortNumber":["9090"]}'
# then open http://localhost:9090/alerts

aws ssm start-session --target "$EC2_INSTANCE_ID" \
  --document-name AWS-StartPortForwardingSession \
  --parameters '{"portNumber":["15672"],"localPortNumber":["15672"]}'
# RabbitMQ UI: retrybox / RETRYBOX_RABBITMQ_PASSWORD from /opt/retrybox/.env
```

The Grafana `RetryBox Operations` dashboard and the `RetryBoxDeadLetterQueueGrowing` Prometheus
alert are provisioned from the files under `monitoring/`. See [`docs/RUNBOOK.md`](../docs/RUNBOOK.md)
for recovery procedures, [`docs/OBSERVABILITY.md`](../docs/OBSERVABILITY.md) for signals and
monitoring, and [`docs/INCIDENT_REPORT.md`](../docs/INCIDENT_REPORT.md) for the worker-kill drill
report.

## Deploying a new commit and rollback

- Push to `main` after CI passes (with `AWS_DEPLOY_ENABLED=true`) or run **Deploy to EC2** manually.
  Images are immutable per commit SHA.
- If the rollout fails, `deploy-on-instance.sh` automatically restores the previous
  `/opt/retrybox/images.env`, runs `docker compose up` again, and verifies API readiness.
- For a manual rollback, run **Deploy to EC2** from an earlier commit through
  `workflow_dispatch`, or edit `/opt/retrybox/images.env` on the instance and rerun
  `bash deploy/deploy-on-instance.sh` with the desired image tags. Do not edit the database or
  broker volumes unless you intend to lose data.

## Destroying the deployment

```bash
cd deploy/terraform
terraform destroy
```

This removes the EC2 instance, Elastic IP, ECR repositories, and IAM resources. It does not carry
the instance's Docker volumes; they are deleted with the instance. Re-run `terraform apply` and a
deployment workflow run to create a fresh environment.

## Current status and security notes

- **Not deployed:** the workflow is manual/dormant, and no `terraform apply` has been run as part of
  this repository's setup. CI validates Terraform, Compose, Prometheus, Grafana JSON, and Caddy
  configuration without AWS credentials.
- The default Terraform configuration keeps `demo_enabled = true` and
  `spring_profiles_active = "default"` so a live demo has a populated dashboard and a long-running
  sample job for the worker-kill drill. Set `demo_enabled = false` and
  `spring_profiles_active = "prod"` before carrying real workloads; the `prod` profile rejects demo
  mode, disables Swagger/API docs, and writes ECS JSON logs.
- Caddy basic auth is a single shared operator login, not per-user authentication or tenant
  authorization. See the security scope in the main README before exposing real tenant data.
- Grafana uses a generated admin password written to `/opt/retrybox/.env` (mode `0600`) and is not
  reachable publicly.
- `t3.medium` (4 GiB) is a practical starting size for the full stack; treat it as a starting point
  and size for your own load.

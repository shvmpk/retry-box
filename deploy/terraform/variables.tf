variable "aws_region" {
  description = "AWS region for the EC2 instance, ECR repositories, and IAM resources."
  type        = string
  default     = "us-east-1"
}

variable "project_name" {
  description = "Name prefix for AWS resources."
  type        = string
  default     = "retrybox"
}

variable "instance_type" {
  description = "EC2 instance type. t3.medium (4 GiB) comfortably runs the full Compose stack."
  type        = string
  default     = "t3.medium"
}

variable "allowed_cidrs" {
  description = "CIDR blocks allowed to reach the public 80/443 entrypoint. Tighten this if not running a public demo."
  type        = list(string)
  default     = ["0.0.0.0/0"]
}

variable "site_address" {
  description = "Caddy site address: a domain such as retrybox.example.com for automatic HTTPS, or :80 for plain HTTP on the Elastic IP."
  type        = string
  default     = ":80"
}

variable "github_repo" {
  description = "GitHub repository allowed to assume the deploy role and cloned onto the instance (owner/name)."
  type        = string
  default     = "shvmpk/retry-box"
}

variable "github_branch" {
  description = "Branch allowed to deploy through OIDC (the push target used by the deploy workflow)."
  type        = string
  default     = "main"
}

variable "github_oidc_thumbprint" {
  description = "TLS thumbprint for GitHub's OIDC provider. AWS ignores this value for GitHub, but the API still requires one."
  type        = string
  default     = "6938fd4d98bab03faadb97b34396831e3780aea1"
}

variable "demo_enabled" {
  description = "Enable demo mode on the live demo stack (populated dashboard and long-running jobs for the failure drill). Set false for a real deployment."
  type        = bool
  default     = true
}

variable "allowed_tenants" {
  description = "Comma-separated tenant allowlist passed as RETRYBOX_ALLOWED_TENANTS."
  type        = string
  default     = "demo"
}

variable "spring_profiles_active" {
  description = "Active Spring profile for the API and worker. Keep \"default\" when demo_enabled is true (the prod profile rejects demo mode). Set to \"prod\" for a real deployment to disable Swagger/API docs and use ECS JSON logs."
  type        = string
  default     = "default"
}

variable "worker_replicas" {
  description = "Number of worker containers in the production Compose stack."
  type        = number
  default     = 2
}

variable "dashboard_basic_auth_user" {
  description = "Basic-auth username protecting the public dashboard and API."
  type        = string
  default     = "admin"
}

variable "dashboard_basic_auth_hash" {
  description = "Bcrypt hash for the basic-auth password. Generate with: docker run --rm caddy:2-alpine caddy hash-password --plaintext 'your-password'. The default is the hash for 'admin'."
  type        = string
  default     = "$2a$14$n86uCPQnQ09vB2VO6MwRK.yMrcMAMlQNsUY2ZlHBBY451X9MYxkjS"
}

output "aws_region" {
  description = "AWS region where the stack is deployed. Set the GitHub Actions variable AWS_REGION to this value if not us-east-1."
  value       = var.aws_region
}

output "instance_id" {
  description = "EC2 instance id. Set the GitHub Actions variable EC2_INSTANCE_ID to this value."
  value       = aws_instance.retrybox.id
}

output "public_ip" {
  description = "Elastic IP attached to the instance. Create a DNS A record for the domain here before using HTTPS."
  value       = aws_eip.retrybox.public_ip
}

output "public_url" {
  description = "Public entrypoint derived from site_address. Set the GitHub Actions variable PUBLIC_URL to this value."
  value       = var.site_address == ":80" ? "http://${aws_eip.retrybox.public_ip}" : "https://${var.site_address}"
}

output "ecr_api_repository_url" {
  description = "ECR repository for the API/worker image (repository name: retrybox)."
  value       = aws_ecr_repository.api.repository_url
}

output "ecr_dashboard_repository_url" {
  description = "ECR repository for the dashboard image (repository name: retrybox-dashboard)."
  value       = aws_ecr_repository.dashboard.repository_url
}

output "github_deploy_role_arn" {
  description = "IAM role for GitHub Actions OIDC. Set the GitHub Actions variable AWS_ROLE_ARN to this value."
  value       = aws_iam_role.github_deploy.arn
}

output "grafana_admin_password" {
  description = "Grafana admin password written to /opt/retrybox/.env on the instance. Open Grafana through SSM port forwarding."
  value       = random_password.grafana.result
  sensitive   = true
}

output "operator_access" {
  description = "SSM port-forwarding commands to open loopback-only operator tools."
  value = {
    grafana             = "aws ssm start-session --target ${aws_instance.retrybox.id} --document-name AWS-StartPortForwardingSession --parameters '{\"portNumber\":[\"3001\"],\"localPortNumber\":[\"3001\"]}'"
    grafana_url         = "http://localhost:3001"
    prometheus          = "aws ssm start-session --target ${aws_instance.retrybox.id} --document-name AWS-StartPortForwardingSession --parameters '{\"portNumber\":[\"9090\"],\"localPortNumber\":[\"9090\"]}'"
    prometheus_url      = "http://localhost:9090"
    rabbitmq_management = "aws ssm start-session --target ${aws_instance.retrybox.id} --document-name AWS-StartPortForwardingSession --parameters '{\"portNumber\":[\"15672\"],\"localPortNumber\":[\"15672\"]}'"
    rabbitmq_url        = "http://localhost:15672"
  }
}

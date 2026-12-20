#!/usr/bin/env bash
#
# Runs on the EC2 instance (invoked over SSM Run Command by .github/workflows/deploy.yml
# after the requested commit is checked out under /opt/retrybox/repo).
#
# Pulls the requested ECR image tags, updates the Compose stack, verifies API readiness, and
# rolls back to the previous image set when the rollout fails.
set -Eeuo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
STATE_DIR="${STATE_DIR:-/opt/retrybox}"
ENV_FILE="${ENV_FILE:-$STATE_DIR/.env}"
IMAGES_FILE="${IMAGES_FILE:-$STATE_DIR/images.env}"
PREVIOUS_IMAGES_FILE="${PREVIOUS_IMAGES_FILE:-$STATE_DIR/previous-images.env}"
HAD_PREVIOUS=0

: "${AWS_REGION:?AWS_REGION is required}"
: "${RETRYBOX_API_IMAGE:?RETRYBOX_API_IMAGE is required}"
: "${RETRYBOX_DASHBOARD_IMAGE:?RETRYBOX_DASHBOARD_IMAGE is required}"

if [[ ! -f "$ENV_FILE" ]]; then
  echo "ERROR: environment file $ENV_FILE is missing; run terraform apply first." >&2
  exit 1
fi

mkdir -p "$STATE_DIR"

compose() {
  docker compose \
    --env-file "$ENV_FILE" \
    --env-file "$IMAGES_FILE" \
    -f "$REPO_ROOT/deploy/compose.prod.yaml" \
    "$@"
}

on_error() {
  local rc=$?
  set +e
  echo "Deployment failed (exit $rc); collecting container status and recent logs..." >&2
  compose ps >&2
  compose logs --tail=100 api worker dashboard caddy >&2
  if [[ "$HAD_PREVIOUS" == "1" && -f "$PREVIOUS_IMAGES_FILE" ]]; then
    echo "Rolling back to the previous image set..." >&2
    cp "$PREVIOUS_IMAGES_FILE" "$IMAGES_FILE"
    compose up -d --remove-orphans --wait --wait-timeout 240 >&2
    compose exec -T api curl -fsS http://localhost:8080/actuator/health/readiness >&2
    echo "Rollback completed." >&2
  else
    echo "No previous deployment available to roll back to." >&2
  fi
  exit "$rc"
}

if [[ -f "$IMAGES_FILE" ]]; then
  cp "$IMAGES_FILE" "$PREVIOUS_IMAGES_FILE"
  HAD_PREVIOUS=1
fi

umask 077
printf 'RETRYBOX_API_IMAGE=%s\nRETRYBOX_DASHBOARD_IMAGE=%s\n' \
  "$RETRYBOX_API_IMAGE" "$RETRYBOX_DASHBOARD_IMAGE" > "$IMAGES_FILE.tmp"
mv "$IMAGES_FILE.tmp" "$IMAGES_FILE"

trap on_error ERR

ECR_REGISTRY="${RETRYBOX_API_IMAGE%%/*}"
echo "Logging in to ECR registry $ECR_REGISTRY"
aws ecr get-login-password --region "$AWS_REGION" \
  | docker login --username AWS --password-stdin "$ECR_REGISTRY"

compose config --quiet
compose pull
compose up -d --remove-orphans --wait --wait-timeout 240
compose exec -T api curl -fsS http://localhost:8080/actuator/health/readiness

trap - ERR

echo "Deployment succeeded:"
echo "  API/worker image: $RETRYBOX_API_IMAGE"
echo "  Dashboard image:  $RETRYBOX_DASHBOARD_IMAGE"
compose ps

#!/bin/bash
# Canonical copy — the workspace stack (DEFRA/trade-imports-animals-workspace,
# docker/stack) stages and runs this in its floci-init container.
# Endpoint-driven so it works both from a sidecar container (FLOCI_URL
# set) and inside a floci container (defaults to localhost).
set -euo pipefail

ENDPOINT="${FLOCI_URL:-http://localhost:4566}"
export AWS_REGION="${AWS_REGION:-eu-west-2}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-$AWS_REGION}"
export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-test}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-test}"

aws() { command aws --endpoint-url="$ENDPOINT" --region "$AWS_REGION" "$@"; }

# S3 buckets (|| true makes creation idempotent on restart)
aws s3 mb s3://cdp-uploader-quarantine || true
aws s3 mb s3://trade-imports-animals-documents || true

# SQS queues (|| true makes creation idempotent on restart). Assumes queue
# attributes haven't changed between runs — if they have (e.g. after a local
# config change), the existing queue will be silently reused with its stale
# attributes. Recreate the container to force a clean queue in that case.
aws sqs create-queue --queue-name cdp-clamav-results || true
aws sqs create-queue --queue-name cdp-uploader-download-requests || true
aws sqs create-queue --queue-name mock-clamav || true
aws sqs create-queue --queue-name cdp-uploader-scan-results-callback.fifo \
  --attributes FifoQueue=true,ContentBasedDeduplication=true || true

# DynamoDB session table for cdp-uploader (|| true makes creation idempotent on restart)
aws dynamodb create-table --table-name cdp-uploader-session \
  --attribute-definitions AttributeName=id,AttributeType=S \
  --key-schema AttributeName=id,KeyType=HASH \
  --provisioned-throughput ReadCapacityUnits=1,WriteCapacityUnits=1 || true
aws dynamodb update-time-to-live --table-name cdp-uploader-session \
  --time-to-live-specification Enabled=true,AttributeName=expiresAt || true

# S3 event notifications — trigger mock virus scanner when files land in quarantine
MOCK_CLAMAV_ARN="arn:aws:sqs:${AWS_REGION}:000000000000:mock-clamav"
aws s3api put-bucket-notification-configuration \
  --bucket cdp-uploader-quarantine \
  --notification-configuration "{\"QueueConfigurations\":[{\"Id\":\"mock-virus-scan\",\"QueueArn\":\"${MOCK_CLAMAV_ARN}\",\"Events\":[\"s3:ObjectCreated:*\"]}]}"

# SNS FIFO topic for outbox event relay — consumed by trade-imports-dynamics-gateway (EUDPA-208)
# (|| true makes creation idempotent on restart)
# ContentBasedDeduplication=false matches the CDP platform default and real dev.
# The outbox publisher (OutboxPublishService) supplies an explicit MessageDeduplicationId
# (event id) per send, so content-based dedup is not needed — keeping local like-for-like.
aws sns create-topic --name trade_imports_animals_eu_notifications.fifo \
  --attributes FifoTopic=true,ContentBasedDeduplication=false || true

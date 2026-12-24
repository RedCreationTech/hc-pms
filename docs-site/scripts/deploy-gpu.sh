#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SITE_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
GPU_HOST="${GPU_HOST:-gpu}"
REMOTE_DIR="${REMOTE_DIR:-/mnt/hc-pms-34269/docs-site}"
PUBLIC_URL="${PUBLIC_URL:-http://106.12.6.24:34269/docs/}"

cd "${SITE_DIR}"

echo "[deploy-gpu] Building docs-site with DOCS_BASE=/docs/ ..."
DOCS_BASE=/docs/ npm run build

echo "[deploy-gpu] Ensuring remote directory ${GPU_HOST}:${REMOTE_DIR} ..."
ssh "${GPU_HOST}" "mkdir -p '${REMOTE_DIR}'"

echo "[deploy-gpu] Syncing dist/ to ${GPU_HOST}:${REMOTE_DIR}/ ..."
rsync -avz --delete src/.vitepress/dist/ "${GPU_HOST}:${REMOTE_DIR}/"

echo "[deploy-gpu] Published! Checking ${PUBLIC_URL} ..."
curl -sI --max-time 10 "${PUBLIC_URL}" | head -n 5 || true
echo "[deploy-gpu] Live URL: ${PUBLIC_URL}"

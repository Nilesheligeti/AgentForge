#!/usr/bin/env bash
# Check the local health endpoints of the AI engine and the backend.
# Usage: ./scripts/check-health.sh
set -u

AI_ENGINE_URL="${AI_ENGINE_URL:-http://127.0.0.1:8000}"
BACKEND_URL="${BACKEND_URL:-http://127.0.0.1:8080}"

status=0

check() {
  local name="$1"
  local url="$2"
  local body
  if body="$(curl -fsS --max-time 5 "$url" 2>/dev/null)"; then
    echo "[OK]   $name -> $url : $body"
  else
    echo "[FAIL] $name -> $url is not reachable"
    status=1
  fi
}

check "ai-engine" "$AI_ENGINE_URL/health"
check "backend" "$BACKEND_URL/api/health"
check "backend actuator" "$BACKEND_URL/actuator/health"

exit "$status"

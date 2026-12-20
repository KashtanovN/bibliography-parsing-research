#!/usr/bin/env bash
# Smoke checks for a running, disposable Compose deployment; no external metadata requests.
set -euo pipefail
if ! binding=$(docker compose port frontend 80); then
  echo 'Failed to resolve the published frontend port' >&2
  exit 1
fi
if [[ ! "$binding" =~ ^127\.0\.0\.1:([0-9]{1,5})$ ]]; then
  echo "Unexpected frontend port binding: $binding" >&2
  exit 1
fi
port=${BASH_REMATCH[1]}
if (( 10#$port < 1 || 10#$port > 65535 )); then
  echo "Invalid frontend port: $port" >&2
  exit 1
fi
base="http://127.0.0.1:$port"
invalid='{"identifier":"not-a-valid-identifier!"}'
temp_dir=$(mktemp -d)
trap 'rm -rf "$temp_dir"' EXIT
body="$temp_dir/body"
header="$temp_dir/header"
large="$temp_dir/large"
head -c 32769 /dev/zero > "$large"

expect() {
  if [[ "$1" != "$2" ]]; then
    echo "Expected HTTP $2, got $1" >&2
    cat "$body" >&2
    exit 1
  fi
}

# The proxy enforces size and rate before the Java application. Both import
# paths share its import zone as well as the general API zone.
expect "$(curl -sS -o "$body" -D "$header" -w '%{http_code}' \
  -H 'Content-Type: application/json' --data-binary "@$large" "$base/api/import")" 413
for path in /api/import /api/import/; do
  expect "$(curl -sS -o "$body" -w '%{http_code}' -H 'Content-Type: application/json' \
    --data "$invalid" "$base$path")" 400
done
limited=false
for attempt in {1..6}; do
  paths=(/api/import /api/import/)
  status=$(curl -sS -o "$body" -D "$header" -w '%{http_code}' -H 'Content-Type: application/json' \
    --data "$invalid" "$base${paths[$((attempt % 2))]}")
  if [[ "$status" == 429 ]]; then
    limited=true
    # Only the application sets Retry-After; this should be a proxy rejection.
    if grep -qi '^Retry-After:' "$header"; then exit 1; fi
    break
  fi
  expect "$status" 400
done
[[ "$limited" == true ]]

# Direct backend checks from inside its container, using an isolated client ID
# so the proxy smoke test and periodic health checks do not use this limit.
docker compose exec -T backend curl -sS -o /dev/null -w '%{http_code}' \
  http://127.0.0.1:8000/api/health/ | grep -qx 200
expect "$(docker compose exec -T backend curl -sS -o /dev/null -w '%{http_code}' \
  -H 'X-Real-IP: 192.0.2.10' -H 'Content-Type: application/json' \
  --data-binary @- http://127.0.0.1:8000/api/import/ < "$large")" 413
for attempt in {1..20}; do
  paths=(/api/import /api/import/)
  expect "$(docker compose exec -T backend curl -sS -o /dev/null -w '%{http_code}' \
    -H 'X-Real-IP: 192.0.2.11' -H 'Content-Type: application/json' \
    --data "$invalid" "http://127.0.0.1:8000${paths[$((attempt % 2))]}")" 400
done
expect "$(docker compose exec -T backend curl -sS -o /dev/null -D - \
  -H 'X-Real-IP: 192.0.2.11' -H 'Content-Type: application/json' \
  --data "$invalid" http://127.0.0.1:8000/api/import/ > "$header"; \
  awk 'NR == 1 { print $2 }' "$header")" 429
grep -qi '^Retry-After: 60' "$header"
echo 'Compose HTTP checks passed'

#!/usr/bin/env bash
# Usage: send-webhook.sh <fixture.json> [player-uuid]
# Signs a Tebex fixture with the dev secret and posts it to the local pantebex service.
set -euo pipefail
FIXTURE=${1:?usage: $0 <fixture.json> [uuid]}
UUID=${2:-}
SECRET=${TEBEX_WEBHOOK_SECRET:-dev-secret}
URL=${PANTEBEX_URL:-http://localhost:8080/tebex/webhook}

BODY=$(jq -c --arg id "$(uuidgen)" --arg uuid "$UUID" '
  .id = $id
  | if $uuid != "" then
      (if .subject.customer.username then .subject.customer.username.id = $uuid else . end)
      | (.subject.products[]? | select(.username) | .username.id) |= $uuid
    else . end' "$FIXTURE")
# X-Signature = hex(HMAC-SHA256(secret, hex(SHA-256(body))))
HASH=$(printf '%s' "$BODY" | sha256sum | cut -d' ' -f1)
SIG=$(printf '%s' "$HASH" | openssl dgst -sha256 -hmac "$SECRET" | awk '{print $NF}')
curl -sS -o /dev/stderr -w 'HTTP %{http_code}\n' -X POST "$URL" \
  -H 'Content-Type: application/json' -H "X-Signature: $SIG" --data-binary "$BODY"

#!/usr/bin/env bash
# 单条问答：POST /api/chat
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ -f "$ROOT/.env" ]]; then set -a; . "$ROOT/.env"; set +a; fi
BASE="${BASE_URL:-http://localhost:${SERVER_PORT:-8080}}"
Q="${*:-商用房抵押的折算率是多少？}"

python3 - "$BASE" "$Q" <<'PY'
import json, sys, urllib.request
base, question = sys.argv[1], sys.argv[2]
req = urllib.request.Request(
    base + "/api/chat",
    data=json.dumps({"question": question}).encode("utf-8"),
    headers={"Content-Type": "application/json"},
    method="POST",
)
with urllib.request.urlopen(req, timeout=120) as resp:
    body = json.loads(resp.read().decode("utf-8"))
print(json.dumps(body, ensure_ascii=False, indent=2))
PY

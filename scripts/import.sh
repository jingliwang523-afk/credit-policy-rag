#!/usr/bin/env bash
# 导入语料：POST /api/documents/import
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ -f "$ROOT/.env" ]]; then set -a; . "$ROOT/.env"; set +a; fi
BASE="${BASE_URL:-http://localhost:${SERVER_PORT:-8080}}"
DIR="${1:-${DOCS_DIR:-./data/docs}}"

echo "导入目录：$DIR"
curl -sS -X POST "$BASE/api/documents/import" \
  -H 'Content-Type: application/json' \
  -d "{\"dir\": \"$DIR\"}" | python3 -m json.tool

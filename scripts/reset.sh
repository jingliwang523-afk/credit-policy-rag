#!/usr/bin/env bash
# 清空知识库（文档 + 条款 + 向量指纹 + 问答日志）。
# 什么时候需要：换了 embedding 模型 / 改了切分规则要重导 / 想从干净的库重新跑。
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
if [[ -f .env ]]; then set -a; . ./.env; set +a; fi
read -r -p "这会清空知识库里的全部文档、条款和向量指纹，确认？[y/N] " ans
[[ "$ans" == "y" || "$ans" == "Y" ]] || { echo "已取消"; exit 1; }
docker exec rag-postgres psql -U "${DB_USERNAME:-rag}" -d rag \
  -c "TRUNCATE kb_clause, kb_document, kb_meta, qa_log RESTART IDENTITY CASCADE;" \
  -c "SELECT (SELECT count(*) FROM kb_clause) AS clauses, (SELECT count(*) FROM kb_meta) AS meta;"
echo "已清空。重新导入：./scripts/import.sh"

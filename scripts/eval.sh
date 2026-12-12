#!/usr/bin/env bash
# 一键跑评测：20 条用例 → 终端摘要 + eval/report.md
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
if [[ -f .env ]]; then set -a; . ./.env; set +a; fi

JAR="$(ls -1 target/credit-policy-rag-*.jar 2>/dev/null | grep -v '\.original' | head -1 || true)"
if [[ -z "${JAR}" ]]; then
  echo "未找到 jar，先打包……"
  ./mvnw -q -B -DskipTests package
  JAR="$(ls -1 target/credit-policy-rag-*.jar 2>/dev/null | grep -v '\.original' | head -1)"
fi

# web-application-type=none：评测只跑批，不起 Tomcat，跑完自动退出
exec java -jar "$JAR" \
  --run-eval \
  --spring.main.web-application-type=none \
  --logging.level.root=WARN \
  --logging.level.com.wjl.rag=INFO

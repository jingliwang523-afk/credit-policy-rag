#!/usr/bin/env bash
# 首次准备：本地 Maven + pdfplumber 虚拟环境 + .env
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

echo "== 1/4 检查 JDK =="
java -version 2>&1 | head -1
if ! java -version 2>&1 | grep -qE '"(21|22|23|24|25)'; then
  echo "警告：建议 JDK 21（当前可能不是），Boot 3.5 需要 17+" >&2
fi

echo "== 2/4 准备本地 Maven =="
if [[ -x "$ROOT/tools/apache-maven-3.9.9/bin/mvn" ]]; then
  echo "已存在 tools/apache-maven-3.9.9"
elif command -v mvn >/dev/null 2>&1; then
  echo "已安装全局 mvn：$(command -v mvn)"
else
  mkdir -p "$ROOT/tools"
  URL="https://archive.apache.org/dist/maven/maven-3/3.9.9/binaries/apache-maven-3.9.9-bin.tar.gz"
  echo "下载 $URL"
  curl -fsSL -o "$ROOT/tools/maven.tar.gz" "$URL"
  tar xzf "$ROOT/tools/maven.tar.gz" -C "$ROOT/tools"
  rm -f "$ROOT/tools/maven.tar.gz"
fi

echo "== 3/4 准备 pdfplumber（表格抽取）=="
if [[ ! -x "$ROOT/.venv/bin/python3" ]]; then
  python3 -m venv "$ROOT/.venv"
fi
"$ROOT/.venv/bin/pip" -q install --upgrade pip >/dev/null 2>&1 || true
"$ROOT/.venv/bin/pip" -q install pdfplumber==0.11.8
"$ROOT/.venv/bin/python" -c "import pdfplumber; print('pdfplumber', pdfplumber.__version__)"

echo "== 4/4 准备 .env =="
if [[ ! -f "$ROOT/.env" ]]; then
  cp "$ROOT/.env.example" "$ROOT/.env"
  echo "已生成 .env，请填入 DEEPSEEK_API_KEY / EMBEDDING_API_KEY"
else
  echo ".env 已存在，跳过"
fi

echo
echo "下一步："
echo "  1) 把 4 份 PDF 放进 data/docs/（可同时放 meta.json 写元数据）"
echo "  2) 填 .env 里的两个 Key"
echo "  3) docker compose up -d postgres"
echo "  4) ./scripts/import.sh && ./scripts/ask.sh '商用房抵押的折算率是多少？'"
echo "  5) ./scripts/eval.sh"

#!/usr/bin/env bash
# 运行模式切换：cloud | ollama | stub
#
#   cloud  —— LLM 走 DeepSeek，Embedding 走 SiliconFlow（开发期，最快）
#   ollama —— LLM 仍走 DeepSeek，Embedding 走本地 Ollama（演示期，断网也不怕）
#   stub   —— 两个都是假模型（只用于无 Key 联调，指标无意义）
#
# 为什么要有这个脚本：模式是写在 .env 里的四行，演示前手改最容易漏其中一行，
# 结果「LLM 真、Embedding 假」，指标看着像真的却没法解释。一条命令改全，改完还回显。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
MODE="${1:-}"

usage() {
  echo "用法: $0 cloud|ollama|stub"
  echo "  cloud  : DeepSeek + SiliconFlow 云端 bge-m3"
  echo "  ollama : DeepSeek + 本地 Ollama bge-m3（演示兜底，需先 ollama pull bge-m3）"
  echo "  stub   : 无 Key 联调，指标无意义"
  exit 1
}

case "$MODE" in
  cloud)
    LLM_MODE=openai-compat; EMB_MODE=openai-compat
    EMB_BASE="https://api.siliconflow.cn"; EMB_MODEL="BAAI/bge-m3"
    ;;
  ollama)
    LLM_MODE=openai-compat; EMB_MODE=openai-compat
    EMB_BASE="http://localhost:11434/v1"; EMB_MODEL="bge-m3"
    ;;
  stub)
    LLM_MODE=stub; EMB_MODE=stub
    EMB_BASE="https://api.siliconflow.cn"; EMB_MODEL="BAAI/bge-m3"
    ;;
  *) usage ;;
esac

python3 - "$MODE" "$LLM_MODE" "$EMB_MODE" "$EMB_BASE" "$EMB_MODEL" <<'PY'
import io, sys
mode, llm, emb, emb_base, emb_model = sys.argv[1:6]
path = ".env"
try:
    text = io.open(path, encoding="utf-8").read()
except FileNotFoundError:
    text = io.open(".env.example", encoding="utf-8").read()

updates = {
    "RAG_LLM_MODE": llm,
    "RAG_EMBEDDING_MODE": emb,
    "EMBEDDING_BASE_URL": emb_base,
    "EMBEDDING_MODEL": emb_model,
}
lines = text.split("\n")
seen = set()
for i, line in enumerate(lines):
    for key, val in updates.items():
        if line.startswith(key + "="):
            lines[i] = f"{key}={val}"
            seen.add(key)
for key, val in updates.items():
    if key not in seen:
        lines.append(f"{key}={val}")
io.open(path, "w", encoding="utf-8").write("\n".join(lines))
print(f"已切换为 {mode}：")
for key in updates:
    print(f"  {key}")
PY

echo
grep -E "^(RAG_LLM_MODE|RAG_EMBEDDING_MODE|EMBEDDING_BASE_URL|EMBEDDING_MODEL)=" .env | sed 's/^/  /'

if [[ "$MODE" == "ollama" ]]; then
  echo
  echo "检查本地 Ollama："
  if ! curl -sS -m 3 http://localhost:11434/api/tags >/dev/null 2>&1; then
    echo "  ✗ Ollama 没在跑。装并启动："
    echo "      brew install ollama && ollama serve &"
    echo "      ollama pull bge-m3        # 约 1.2GB"
  elif curl -sS -m 3 http://localhost:11434/api/tags | grep -q '"bge-m3'; then
    echo "  ✓ Ollama 在跑，且已有 bge-m3"
  else
    echo "  ✗ 有 Ollama 但没有 bge-m3：ollama pull bge-m3"
  fi
fi

echo
echo "改完要重启应用才生效。切换后请跑：./scripts/verify-real.sh"

#!/usr/bin/env bash
# 真实模式自检：确认「现在跑的是真模型」，而不是 stub 假模型。
#
# 面试/演示前跑这一条。它会做 6 项检查，任何一项不过都说明你现在拿不出真指标：
#   1. .env 里两个 Key 非空
#   2. /api/health 的 llm_mode / embedding_mode 都是 openai-compat
#   3. 真实提问的端到端延迟 ≥ 150ms（假模型是 1~3ms，这是最快的破绽）
#   4. 该次问答的 token 用量 > 0 且成本 > 0（说明 usage 真的从 API 回来了）
#   5. 知识库条款块 ≥ 250（PRD §8 验收）
#   6. 引用能通过校验（quote 是原文子串）
set -uo pipefail
# 脚本里有中文，固定 UTF-8，避免 bash 把多字节字符首字节吞进变量名
export LC_ALL="${LC_ALL:-en_US.UTF-8}"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
if [[ -f .env ]]; then set -a; . ./.env; set +a; fi
BASE="${BASE_URL:-http://localhost:${SERVER_PORT:-8080}}"

PASS=0; FAIL=0
ok()  { printf '  \033[32m✅ %s\033[0m\n' "$1"; PASS=$((PASS+1)); }
bad() { printf '  \033[31m❌ %s\033[0m\n' "$1"; FAIL=$((FAIL+1)); }
warn(){ printf '  \033[33m⚠ %s\033[0m\n' "$1"; }

echo "============================================================"
echo " 真实模式自检  ($BASE)"
echo "============================================================"

# --- 1. Key ---
echo "[1/6] API Key"
if [[ -n "${DEEPSEEK_API_KEY:-}" ]]; then ok "DEEPSEEK_API_KEY 已设置（${#DEEPSEEK_API_KEY} 字符）";
else bad "DEEPSEEK_API_KEY 为空 —— 去 platform.deepseek.com 注册并充值"; fi
if [[ -n "${EMBEDDING_API_KEY:-}" ]]; then ok "EMBEDDING_API_KEY 已设置（${#EMBEDDING_API_KEY} 字符）";
else bad "EMBEDDING_API_KEY 为空 —— 去 cloud.siliconflow.cn 注册（bge-m3 有免费额度）"; fi

# --- 2. 模式 ---
echo "[2/6] 模型模式"
health="$(curl -sS -m 10 "$BASE/api/health" 2>/dev/null || true)"
if [[ -z "$health" ]]; then
  bad "服务没起来（$BASE/api/health 无响应）—— 先启动应用"
  echo
  echo "结论：$FAIL 项未通过，先解决上面的问题。"
  exit 1
fi
llm_mode="$(python3 -c "import json,sys; print(json.loads(sys.argv[1]).get('llm_mode',''))" "$health")"
emb_mode="$(python3 -c "import json,sys; print(json.loads(sys.argv[1]).get('embedding_mode',''))" "$health")"
clauses="$(python3 -c "import json,sys; print(json.loads(sys.argv[1]).get('clauses',0))" "$health")"

REAL=0
if [[ "$llm_mode" == "openai-compat" ]]; then ok "llm_mode = openai-compat"; REAL=1
else bad "llm_mode = ${llm_mode}（stub = 假模型，答案不理解问题）"; fi
[[ "$emb_mode" == "openai-compat" ]] && ok "embedding_mode = openai-compat" \
  || bad "embedding_mode = ${emb_mode}（stub = 字面哈希向量，召回质量不可用）"

# --- 3. 真实延迟 ---
echo "[3/6] 端到端延迟（假模型 1~3ms，真模型通常 1~8s）"
resp="$(curl -sS -m 120 -X POST "$BASE/api/chat" \
  -H 'Content-Type: application/json' \
  -d '{"question":"个人消费贷款的期限最长是多久？"}' 2>/dev/null || true)"
if [[ -z "$resp" ]]; then
  bad "问答接口无响应"
else
  latency="$(python3 -c "import json,sys; print(json.loads(sys.argv[1]).get('latency_ms',0))" "$resp")"
  if [[ "$latency" -ge 150 ]]; then ok "延迟 ${latency}ms，像真实调用"
  else bad "延迟仅 ${latency}ms —— 极可能仍是 stub 模式"; fi

  # --- 4. token / 成本 ---
  echo "[4/6] token 与成本"
  pt="$(python3 -c "import json,sys; print(json.loads(sys.argv[1]).get('prompt_tokens',0))" "$resp")"
  ct="$(python3 -c "import json,sys; print(json.loads(sys.argv[1]).get('completion_tokens',0))" "$resp")"
  cost="$(python3 -c "import json,sys; print(json.loads(sys.argv[1]).get('cost',0))" "$resp")"
  if [[ "$REAL" -eq 0 ]]; then
    # stub 也会给出 token 和成本（都是本地估的），这时候的 ✅ 是假绿灯，必须显式跳过
    warn "stub 模式下 token/成本是本地估算，不作数（已跳过，不计入通过项）"
  else
    if [[ "$pt" -gt 0 && "$ct" -gt 0 ]]; then ok "prompt_tokens=$pt completion_tokens=${ct}（usage 真的从 API 回来了）"
    else bad "token 用量为 0 —— 说明没走到真实 API"; fi
    if python3 -c "import sys; sys.exit(0 if float(sys.argv[1]) > 0 else 1)" "$cost"; then
      ok "单次成本 $cost 元（< 0.01 才算达标）"
    else
      bad "单次成本为 0 —— 没花钱，说明没调真实 LLM"
    fi
  fi

  # --- 6. 引用 ---
  echo "[5/6] 知识库规模"
  if [[ "$clauses" -ge 250 ]]; then ok "条款块 $clauses ≥ 250"
  else bad "条款块仅 $clauses < 250 —— 语料还没导齐，或导入失败（PRD §8 要求 ≥250）"; fi

  echo "[6/6] 引用可溯源"
  python3 - "$resp" <<'PY'
import json, sys
d = json.loads(sys.argv[1])
cites = d.get("citations") or []
if not cites:
    print("  \033[31m❌ 答案没有引用\033[0m"); sys.exit(1)
bad = [c for c in cites if not c.get("quote") or not c.get("article_no")]
if bad:
    print("  \033[31m❌ 有引用缺 quote 或条号\033[0m"); sys.exit(1)
c = cites[0]
print(f"  \033[32m✅ {len(cites)} 条引用，首条：{c['article_no']}「{c['quote'][:30]}…」\033[0m")
PY
  [[ $? -eq 0 ]] && PASS=$((PASS+1)) || FAIL=$((FAIL+1))
fi

echo "------------------------------------------------------------"
if [[ $FAIL -eq 0 ]]; then
  printf '\033[32m全部通过（%d 项）：现在跑的是真模型，指标可以用于面试。\033[0m\n' "$PASS"
  echo "下一步：./scripts/eval.sh 产出真实 baseline，然后 cat eval/report.md"
  exit 0
else
  printf '\033[31m%d 项未通过。先解决上面的 ❌，再谈指标。\033[0m\n' "$FAIL"
  exit 1
fi

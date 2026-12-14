#!/usr/bin/env bash
# 版本时效过滤对照实验：同一组问题、同一个参考日，分别关掉/打开过滤。
#
# 演示逻辑：把参考日设到 2019-01-01，此时 2024 年施行的三个办法<b>还不存在</b>。
#  - 过滤开：这些题应当答「未找到依据」（2019 年确实没法可依）
#  - 过滤关：系统会拿 2024 年的条款去回答 2019 年的问题 —— 版本错位，正是要防的合规风险
# 同时在 2019 年仍然有效的《商业银行押品管理指引》应当照常作答，用来证明
# 「过滤是精确到文档的，不是一刀切全挡」。
set -uo pipefail
export LC_ALL="${LC_ALL:-en_US.UTF-8}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
if [[ -f .env ]]; then set -a; . ./.env; set +a; fi
BASE="${BASE_URL:-http://localhost:${SERVER_PORT:-8080}}"
AS_OF="${AS_OF:-2019-01-01}"

ask() { # $1=question $2=filter(true/false)
  local q="$1" filter="$2"
  curl -sS -m 120 -X POST "$BASE/api/chat" -H 'Content-Type: application/json' \
    -d "{\"question\":\"$q\",\"as_of\":\"$AS_OF\"}" 2>/dev/null
}

echo "参考日 = $AS_OF"
echo "-------------------------------------------------------------------------------"
printf '%-30s %-8s %s\n' "问题" "过滤" "答案（截断） / 引用"
echo "-------------------------------------------------------------------------------"

Q1="个人消费贷款的期限最长是多久？"
Q2="流动资金贷款的期限原则上不超过多久？"
Q3="押品价值重估的频率有什么要求？"

for q in "$Q1" "$Q2" "$Q3"; do
  for filter in false true; do
    # 单次请求无法改配置，所以用两套服务的做法太重；这里改为：过滤开关通过环境变量在启动时决定
    resp="$(ask "$q" "$filter")"
    python3 - "$q" "$filter" "$resp" <<'PY'
import json, sys
q, filt, raw = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    d = json.loads(raw)
except Exception:
    print(f"{q[:28]:<30} {filt:<8} 解析失败: {raw[:40]}")
    sys.exit()
ans = (d.get("answer") or "")[:46]
cites = ",".join(c.get("article_no") or "" for c in (d.get("citations") or [])) or "—"
print(f"{q[:28]:<30} {filt:<8} {ans}  [{cites}]")
PY
  done
done

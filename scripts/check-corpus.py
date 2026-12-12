#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
语料预检：在调 API、导库之前，先判断这 4 份 PDF 能不能用。

为什么需要它：整个项目最贵的返工是「导了 300 条才发现 PDF 是扫描件」
或者「条款切出来是 0 条」。这两件事都能在 30 秒内查出来，不必等花钱。

检查项：
  1. 有没有文本层（扫描件 = 没有）
  2. 每页平均字符数（太低说明图多字少，或被抽成乱码）
  3. 「第X条」能识别出多少条、条号序列是否有断号
  4. 表格能检出多少个
  5. 乱码率（PDF 字体没有 ToUnicode 时抽出来是方块/私用区字符）
  6. 康熙部首占比（这类字符会被自动修复，但值得知道）

用法：
    ./.venv/bin/python scripts/check-corpus.py [目录，默认 data/docs]
"""
import os
import re
import sys
import unicodedata

try:
    import pdfplumber
except ImportError:
    print("缺少 pdfplumber：./.venv/bin/pip install pdfplumber", file=sys.stderr)
    sys.exit(2)

# 与 Java 侧 ClauseSplitter 的条号正则保持一致
ARTICLE = re.compile(r"^\s*第\s*([一二三四五六七八九十百零〇0-9]{1,8})\s*条(?=$|[\s\u3000、.．:：])")
CJK = re.compile(r"[\u4e00-\u9fff]")
# 康熙部首 / CJK 兼容汉字：会被 TextNormalizer.fixCjkCompatibility 修好
RADICAL = re.compile(r"[\u2e80-\u2fdf\uf900-\ufaff]")
# 私用区 / 替换符：字体编码坏了才会出现
BROKEN = re.compile(r"[\ue000-\uf8ff\ufffd]")
ALLOWED_PUNCT = set("，。、；：？！（）《》〈〉“”‘’—…·％%.,;:?!()[]{}<>\"'-_/\\|=+*#@&$~`\n\r\t ")


def fix_compat(text):
    """把康熙部首 / CJK 兼容汉字修回统一汉字。

    必须和 Java 侧 TextNormalizer.fixCjkCompatibility 保持一致，
    否则预检会低估条数——踩过：同一份 PDF，预检报 6 条，实际 40 条。
    """
    out = []
    for ch in text:
        code = ord(ch)
        if 0x2E80 <= code <= 0x2FDF or 0xF900 <= code <= 0xFAFF:
            out.append(unicodedata.normalize("NFKC", ch))
        else:
            out.append(ch)
    return "".join(out)


def cjk_numeral(n):
    """把「三十」这类中文数字转成整数，用于查断号。"""
    digits = {"零": 0, "〇": 0, "一": 1, "二": 2, "三": 3, "四": 4, "五": 5,
              "六": 6, "七": 7, "八": 8, "九": 9}
    units = {"十": 10, "百": 100, "千": 1000}
    if n.isdigit():
        return int(n)
    total, section, number = 0, 0, 0
    for ch in n:
        if ch in digits:
            number = digits[ch]
        elif ch in units:
            unit = units[ch]
            if number == 0:
                number = 1
            section += number * unit
            number = 0
        else:
            return None
    return total + section + number


def analyze(path):
    out = {"file": os.path.basename(path), "pages": 0, "chars": 0, "articles": 0,
           "tables": 0, "radicals": 0, "broken": 0, "numbers": [], "error": None}
    try:
        with pdfplumber.open(path) as pdf:
            out["pages"] = len(pdf.pages)
            texts = []
            for page in pdf.pages:
                try:
                    texts.append(page.extract_text() or "")
                except Exception:
                    texts.append("")
                try:
                    out["tables"] += len(page.find_tables())
                except Exception:
                    pass
            text = "\n".join(texts)
    except Exception as exc:
        out["error"] = f"{type(exc).__name__}: {exc}"
        return out

    out["chars"] = len(text.strip())
    out["radicals"] = len(RADICAL.findall(text))
    out["broken"] = len(BROKEN.findall(text))

    numbers = []
    for line in fix_compat(text).splitlines():
        m = ARTICLE.match(line)
        if m:
            n = cjk_numeral(m.group(1))
            if n:
                numbers.append(n)
    out["articles"] = len(numbers)
    out["numbers"] = numbers
    return out


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "docs")
    if not os.path.isdir(root):
        print(f"目录不存在：{root}", file=sys.stderr)
        return 2
    pdfs = sorted(f for f in os.listdir(root) if f.lower().endswith(".pdf"))
    if not pdfs:
        print(f"{root} 里没有 PDF。先把语料放进去。")
        return 1

    print(f"预检目录：{root}\n")
    header = f"{'文件':<34}{'页':>4}{'字符':>8}{'条':>5}{'表':>4}{'部首':>6}{'乱码':>6}  判定"
    print(header)
    print("-" * len(header))

    total_articles = 0
    fatal = 0
    warnings = []
    for name in pdfs:
        path = os.path.join(root, name)
        r = analyze(path)
        short = name if len(name) <= 32 else name[:29] + "…"
        if r["error"]:
            print(f"{short:<34}{'':>4}{'':>8}{'':>5}{'':>4}{'':>6}{'':>6}  ❌ 打不开：{r['error']}")
            fatal += 1
            continue

        per_page = r["chars"] / max(1, r["pages"])
        verdict = "✅ 可用"
        if per_page < 50:
            verdict = "❌ 几乎无文本（扫描件？）"
            fatal += 1
        elif r["chars"] > 0 and r["broken"] / r["chars"] > 0.02:
            verdict = "❌ 乱码率高（字体编码问题）"
            fatal += 1
        elif r["articles"] == 0:
            verdict = "⚠ 未识别到「第X条」"
            warnings.append(f"{name}：没有「第X条」，会走兜底切分（条号为空，引用无法定位）")
        elif r["articles"] < 5:
            verdict = "⚠ 条数很少，确认是否选对了文件"
            warnings.append(f"{name}：只识别到 {r['articles']} 条，可能不是制度正文")

        # 断号检查
        if r["numbers"]:
            nums = r["numbers"]
            missing = [n for n in range(min(nums), max(nums) + 1) if n not in nums]
            if missing and len(missing) <= 10:
                warnings.append(f"{name}：条号断号 {missing}（可能是附件/表格里的条号，或切分漏了）")

        total_articles += r["articles"]
        print(f"{short:<34}{r['pages']:>4}{r['chars']:>8}{r['articles']:>5}"
              f"{r['tables']:>4}{r['radicals']:>6}{r['broken']:>6}  {verdict}")

    print("-" * len(header))
    print(f"合计：{len(pdfs)} 份文件，约 {total_articles} 条，PRD §8 要求 ≥250 条块")
    if total_articles < 250:
        print(f"⚠ 条款数 {total_articles} < 250：要么语料不够 4 份，要么文件选短了")
    if warnings:
        print("\n需要注意：")
        for w in warnings:
            print("  - " + w)
    if fatal:
        print(f"\n有 {fatal} 份文件不可用，先换文件再导库（否则只是白花 embedding 的钱）")
        return 1
    print("\n结论：可以导入。建议先导 1 份、人工抽查 20 条切分边界，再批量（PRD §10）。")
    return 0


if __name__ == "__main__":
    sys.exit(main())

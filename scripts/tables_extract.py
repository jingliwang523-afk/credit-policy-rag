#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
PDF 表格旁路抽取（pdfplumber）。

为什么单独一个脚本而不是用 PDFBox 抽表格：
  PDFBox 只给「文本 + 坐标」，表格会被拍平成一串错位文字（"住宅 70% 商用房 60%"），
  列与列的对应关系丢失。pdfplumber 能给出 cell 网格，所以表格这一路交给它，
  正文仍走 PDFBox——两路结果在 Java 侧按 (page, y) 合并。

用法：
  python3 tables_extract.py <input.pdf> [--out tables.json]

输出（stdout 与文件内容一致）：
{
  "file": "xxx.pdf",
  "page_count": 12,
  "tables": [
    {"index": 0, "page": 3, "top": 120.4, "bottom": 288.9,
     "x0": 62.0, "x1": 533.0,
     "header": ["押品类别", "折算率上限"],
     "rows": [["住宅", "70%"], ["商用房", "60%"]],
     "text": "【表格】押品类别 ｜ 折算率上限\\n住宅 ｜ 70%\\n商用房 ｜ 60%"}
  ],
  "error": null
}

失败时永不抛非零退出码：输出 {"tables": [], "error": "..."}，
让调用方（Java）按 PRD §10 自动降级为纯文本，不阻塞整体导入。
"""
import argparse
import json
import sys

SEP = " ｜ "


def _clean_cell(v):
    if v is None:
        return ""
    return " ".join(str(v).replace("\n", " ").split())


def _looks_like_junk(rows):
    """
    过滤装饰性伪表格。

    真实语料里踩到的坑：网页打印出来的 PDF，pdfplumber 会把**导航栏**和**页脚**
    当成表格检出来——比如「首页 新闻资讯 鑫锋党建」和「版权所有：… 备案号：…」。
    这类伪表格有两个稳定特征：列数只有 1（内容都是一整块文字）、或非空格子太少。
    """
    if not rows:
        return True
    flat = [c for row in rows for c in row if c]
    if not flat:
        return True
    # 列数：取所有行里最宽的一行
    ncols = max((len(row) for row in rows), default=0)
    if ncols < 2:
        return True
    # 真正有内容的格子太少 → 是版面元素不是表格
    if len(flat) < 2:
        return True
    if len(rows) < 2:
        return True
    if sum(len(c) for c in flat) < 12:
        return True
    # 正文表格不会全是导航/版权字样
    junk_words = ("首页", "版权所有", "备案号", "网站地图", "关于我们", "分享到")
    if all(any(w in c for w in junk_words) for c in flat):
        return True
    return False


def _split_header(raw):
    """
    把 extract() 的第一行当表头，其余当数据行。

    为什么不用 pdfplumber 的 table.rows：0.11.x 里它是 Row 对象且不保证可迭代
    （会抛 "Row object is not iterable"），而 extract() 给的是纯二维 list，
    行为稳定、语义也正好——第一行就是表头。
    """
    if not raw:
        return [], []
    header = raw[0]
    if not any(_clean_cell(c) for c in header):
        return [], raw
    return header, raw[1:]


def render_text(header, rows):
    """渲染成 embedding / LLM 友好的扁平文本，表头只出现一次。"""
    lines = []
    if header:
        lines.append("【表格】" + SEP.join(_clean_cell(c) for c in header))
    for r in rows:
        cells = [_clean_cell(c) for c in r]
        if not any(cells):
            continue
        lines.append(SEP.join(cells).strip())
    return "\n".join(lines)


def extract(path):
    import pdfplumber  # 延迟导入，便于 --help 在无依赖时也能用

    tables_out = []
    with pdfplumber.open(path) as pdf:
        page_count = len(pdf.pages)
        for pno, page in enumerate(pdf.pages, start=1):
            try:
                found = page.find_tables()
            except Exception as exc:  # 单页失败不影响整体
                print(f"[warn] page {pno} find_tables failed: {exc}", file=sys.stderr)
                continue
            for t in found:
                try:
                    raw = t.extract()
                except Exception as exc:
                    print(f"[warn] page {pno} extract failed: {exc}", file=sys.stderr)
                    continue
                if not raw or _looks_like_junk(raw):
                    continue
                header, body = _split_header(raw)
                text = render_text(header, body)
                if not text.strip():
                    continue
                tables_out.append(
                    {
                        "index": len(tables_out),
                        "page": pno,
                        "top": round(float(t.bbox[1]), 2),
                        "bottom": round(float(t.bbox[3]), 2),
                        "x0": round(float(t.bbox[0]), 2),
                        "x1": round(float(t.bbox[2]), 2),
                        "header": [_clean_cell(c) for c in (header or [])],
                        "rows": [[_clean_cell(c) for c in r] for r in body],
                        "text": text,
                    }
                )
    return page_count, tables_out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("pdf")
    ap.add_argument("--out", default=None)
    args = ap.parse_args()

    result = {"file": args.pdf, "page_count": 0, "tables": [], "error": None}
    try:
        page_count, tables = extract(args.pdf)
        result["page_count"] = page_count
        result["tables"] = tables
    except Exception as exc:  # 任何异常都降级，不阻塞导入
        result["error"] = f"{type(exc).__name__}: {exc}"

    payload = json.dumps(result, ensure_ascii=False)
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            f.write(payload)
    sys.stdout.write(payload)
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从中国政府网（国务院公报）抓取三份**已废止**的旧版办法，生成可检索 PDF。

为什么要它：版本时效过滤要证明「不做过滤会把废止条款答出去」，就必须有旧版文件在库里。
这三份是 2024 年三个办法明文废止的旧版（见新办法附则：「《XX暂行办法》同时废止」）。

**来源与完整性**：正文来自 gov.cn 国务院公报页面，脚本会校验条数并在 PDF 里
写明来源 URL 和抓取日期。生成的是文字层 PDF（reportlab 绘制），不是扫描件。

依赖：
    ./.venv/bin/pip install "reportlab==3.6.13"

用法：
    ./.venv/bin/python scripts/dev/build_legacy_pdfs.py
"""
import html
import io
import os
import re
import sys
import urllib.request
from datetime import date

from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer

FONT_PATH = "/Library/Fonts/Arial Unicode.ttf"

DOCS = [
    {
        "name": "流动资金贷款管理暂行办法（银监会令2010年第1号）.pdf",
        "title": "流动资金贷款管理暂行办法",
        "doc_no": "中国银行业监督管理委员会令2010年第1号",
        "effective_from": "2010-02-12",
        "url": "https://www.gov.cn/gongbao/content/2010/content_1677870.htm",
        "expect_articles": 42,
    },
    {
        "name": "固定资产贷款管理暂行办法（银监会令2009年第2号）.pdf",
        "title": "固定资产贷款管理暂行办法",
        "doc_no": "中国银行业监督管理委员会令2009年第2号",
        "effective_from": "2009-10-27",
        "url": "https://www.gov.cn/gongbao/content/2010/content_1539396.htm",
        "expect_articles": 43,
    },
    {
        "name": "个人贷款管理暂行办法（银监会令2010年第2号）.pdf",
        "title": "个人贷款管理暂行办法",
        "doc_no": "中国银行业监督管理委员会令2010年第2号",
        "effective_from": "2010-02-12",
        "url": "https://www.gov.cn/gongbao/content/2010/content_1688570.htm",
        "expect_articles": 47,
    },
]

UA = ("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120 Safari/537.36")
ARTICLE = re.compile(r"^第[一二三四五六七八九十百零〇]+条")


def fetch(url):
    req = urllib.request.Request(url, headers={
        "User-Agent": UA,
        "Accept": "text/html,application/xhtml+xml",
        "Accept-Language": "zh-CN,zh;q=0.9",
    })
    with urllib.request.urlopen(req, timeout=40) as resp:
        raw = resp.read()
    for enc in ("utf-8", "gb18030"):
        try:
            return raw.decode(enc)
        except UnicodeDecodeError:
            continue
    return raw.decode("utf-8", errors="replace")


def extract_lines(raw_html):
    """去标签、按块换行、定位「第一章」到「相关稿件/附件」之间的正文。"""
    t = re.sub(r"(?is)<(script|style)[^>]*>.*?</\1>", "", raw_html)
    t = re.sub(r"(?i)</p\s*>|<br\s*/?>|</div\s*>|</h\d\s*>", "\n", t)
    t = re.sub(r"(?s)<[^>]+>", "", t)
    t = html.unescape(t)

    lines = []
    for raw in t.split("\n"):
        line = raw.replace("\u3000", " ").replace("\xa0", " ").strip()
        line = re.sub(r"\s+", " ", line)
        if line:
            lines.append(line)

    start = next((i for i, l in enumerate(lines) if l.startswith("第一章")), None)
    if start is None:
        raise SystemExit("找不到「第一章」，页面结构可能变了")
    end = len(lines)
    for i in range(start, len(lines)):
        if "相关稿件" in lines[i] or lines[i].startswith("附件"):
            end = i
            break
    return lines[start:end]


def build_pdf(doc, lines, out_dir):
    from reportlab.pdfbase import pdfmetrics
    from reportlab.pdfbase.ttfonts import TTFont

    if "CN" not in pdfmetrics.getRegisteredFontNames():
        pdfmetrics.registerFont(TTFont("CN", FONT_PATH))

    title_style = ParagraphStyle("t", fontName="CN", fontSize=16, leading=22, spaceAfter=10)
    meta_style = ParagraphStyle("m", fontName="CN", fontSize=9, leading=14, textColor="#555555")
    body = ParagraphStyle("b", fontName="CN", fontSize=10.5, leading=17, spaceAfter=3)

    path = os.path.join(out_dir, doc["name"])
    pdf = SimpleDocTemplate(path, pagesize=A4, title=doc["title"],
                            leftMargin=56, rightMargin=56, topMargin=56, bottomMargin=56)
    story = [
        Paragraph(esc(doc["title"]), title_style),
        Paragraph(esc(doc["doc_no"]), meta_style),
        Paragraph(esc("来源：" + doc["url"]), meta_style),
        Paragraph(esc("抓取日期：" + date.today().isoformat()
                      + "（正文取自国务院公报，本文档由脚本生成文字层 PDF）"), meta_style),
        Spacer(1, 10),
    ]
    for line in lines:
        story.append(Paragraph(esc(line), body))
    pdf.build(story)
    return path


def esc(text):
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def main():
    out_dir = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(
        os.path.abspath(__file__)))), "data", "docs")
    os.makedirs(out_dir, exist_ok=True)
    ok = True
    for doc in DOCS:
        print(f"抓取 {doc['title']} …")
        lines = extract_lines(fetch(doc["url"]))
        articles = sum(1 for l in lines if ARTICLE.match(l))
        status = "✅" if articles == doc["expect_articles"] else "⚠"
        print(f"  正文 {len(lines)} 行，{articles} 条（预期 {doc['expect_articles']}）{status}")
        if articles != doc["expect_articles"]:
            ok = False
            print("  条数不符，先别入库——可能是页面改版或抓到的是残缺版")
            continue
        path = build_pdf(doc, lines, out_dir)
        print(f"  已生成 {path}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成一份「带真实表格的内部模拟制度」，用于 TABLE 类别评测与 pdfplumber 表格旁路验证。

**这是内部模拟制度，不是公开监管文件。** 内容由我编写，仅供评测使用，
文件名与正文都标注「内部模拟」，避免和真实语料混淆。

为什么要它：真实语料里没有带附表的制度（押品指引的网页版没有附表），
pdfplumber 表格旁路一直没有「真实战绩」。这份文档带 3 张带边框的表格，
可以检验：表格是否被单独切块、表头是否保留、按表格数字回答是否命中。

依赖：./.venv/bin/pip install "reportlab==3.6.13"
用法：./.venv/bin/python scripts/dev/make_table_eval_doc.py
"""
import os
import sys

from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer, Table, TableStyle

FONT_PATH = "/Library/Fonts/Arial Unicode.ttf"
pdfmetrics.registerFont(TTFont("CN", FONT_PATH))
H1 = ParagraphStyle("H1", fontName="CN", fontSize=15, leading=21, spaceAfter=8)
H2 = ParagraphStyle("H2", fontName="CN", fontSize=12, leading=18, spaceBefore=10, spaceAfter=6)
P = ParagraphStyle("P", fontName="CN", fontSize=10.5, leading=17, spaceAfter=4)
CELL = ParagraphStyle("C", fontName="CN", fontSize=9.5, leading=14)

TITLE = "XX银行押品抵质押率管理实施细则（内部模拟）"
DOC_NO = "内部模拟制度 · 仅用于评测，非真实制度"

# (chapter, [(article_no, text)], [(header, rows)]) —— 表格挂在所在章的最后一条之后
CHAPTERS = [
    ("第一章 总则", [
        ("a", "第一条", "为规范押品抵质押率管理，明确各类押品的抵质押率和评估要求，制定本细则。本细则为内部模拟制度，仅用于系统评测。"),
        ("a", "第二条", "本细则所称押品包括住宅、商用房、工业厂房、机器设备、存货、应收账款和土地使用权。"),
    ]),
    ("第二章 抵质押率与评估", [
        ("a", "第三条", "各类押品的最高抵质押率及评估报告有效期如下表所示。"),
        ("t", ["押品类型", "最高抵质押率", "评估报告有效期"], [
            ["住宅", "70%", "一年"],
            ["商用房", "60%", "一年"],
            ["工业厂房", "50%", "两年"],
            ["机器设备", "40%", "两年"],
            ["存货", "30%", "半年"],
            ["应收账款", "50%", "半年"],
            ["土地使用权", "50%", "一年"],
        ]),
        ("a", "第四条", "押品价值重估频率按押品特性确定，具体如下表所示。"),
        ("t", ["押品类型", "重估频率"], [
            ["住宅", "每年一次"],
            ["商用房", "每年一次"],
            ["工业厂房", "每两年一次"],
            ["机器设备", "每两年一次"],
            ["存货", "每季度一次"],
            ["应收账款", "每季度一次"],
        ]),
        ("a", "第五条", "保证金类押品按面值的100%认定，应收账款按面值的50%认定。"),
        ("a", "第六条", "押品处置时的折价底线如下表所示。"),
        ("t", ["处置方式", "折价底线"], [
            ["拍卖", "评估价值的70%"],
            ["变卖", "评估价值的60%"],
            ["协议折价", "评估价值的50%"],
        ]),
    ]),
]


def main():
    out_dir = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(
        os.path.abspath(__file__)))), "data", "docs")
    os.makedirs(out_dir, exist_ok=True)
    path = os.path.join(out_dir, TITLE + ".pdf")

    doc = SimpleDocTemplate(path, pagesize=A4, title=TITLE,
                            leftMargin=56, rightMargin=56, topMargin=64, bottomMargin=56)
    story = [Paragraph(TITLE, H1), Paragraph(DOC_NO, P), Spacer(1, 8)]

    for chapter, items in CHAPTERS:
        story.append(Paragraph(chapter, H2))
        for item in items:
            if item[0] == "a":
                story.append(Paragraph("%s %s" % (item[1], item[2]), P))
            else:
                header, rows = item[1], item[2]
                data = [[Paragraph(c, CELL) for c in header]]
                for row in rows:
                    data.append([Paragraph(c, CELL) for c in row])
                t = Table(data, colWidths=[150, 150, 140] if len(header) == 3 else [200, 200])
                t.setStyle(TableStyle([
                    ("GRID", (0, 0), (-1, -1), 0.8, colors.black),
                    ("BACKGROUND", (0, 0), (-1, 0), colors.whitesmoke),
                    ("VALIGN", (0, 0), (-1, -1), "MIDDLE"),
                ]))
                story.extend([Spacer(1, 6), t, Spacer(1, 8)])

    doc.build(story)
    print("wrote", path)


if __name__ == "__main__":
    sys.exit(main())

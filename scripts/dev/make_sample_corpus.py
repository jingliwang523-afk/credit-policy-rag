#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成「合成语料」用于端到端冒烟（不含真实制度内容，只用于验证链路）。

为什么要它：真实的 4 份 PDF 到位之前，也要能验证
PDF 解析 → 条款切分 → 表格旁路 → 入库 → 检索 → 生成 → 引用校验 → 评测 这条链路。
它生成的是我编的条文，**不能**用来产出任何指标结论。

依赖（仅此脚本需要，brew/pip 都行）：
    ./.venv/bin/pip install "reportlab==3.6.13"
字体：macOS 自带 /Library/Fonts/Arial Unicode.ttf；其他平台改 FONT_PATH。

用法：
    ./.venv/bin/python scripts/dev/make_sample_corpus.py [输出目录]
默认输出到 ./data/tmp/sample
"""
import os
from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer, Table, TableStyle

FONT_PATH = "/Library/Fonts/Arial Unicode.ttf"
pdfmetrics.registerFont(TTFont("CN", FONT_PATH))
H1 = ParagraphStyle("H1", fontName="CN", fontSize=16, leading=22, spaceAfter=10)
H2 = ParagraphStyle("H2", fontName="CN", fontSize=12, leading=18, spaceBefore=10, spaceAfter=6)
P = ParagraphStyle("P", fontName="CN", fontSize=10.5, leading=17, spaceAfter=4)

import sys
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
    os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "data", "tmp", "sample")
os.makedirs(OUT, exist_ok=True)


def build(fname, title, doc_no, chapter_blocks, table=None):
    path = os.path.join(OUT, fname)
    doc = SimpleDocTemplate(path, pagesize=A4, title=title,
                            leftMargin=56, rightMargin=56, topMargin=64, bottomMargin=56)
    story = [Paragraph(title, H1), Paragraph(doc_no, P), Spacer(1, 8)]
    for chapter, articles in chapter_blocks:
        story.append(Paragraph(chapter, H2))
        for no, text in articles:
            story.append(Paragraph("%s %s" % (no, text), P))
        if table and table[0] == chapter:
            data = [[Paragraph(c, P) for c in table[1]]]
            for row in table[2]:
                data.append([Paragraph(c, P) for c in row])
            t = Table(data, colWidths=[120, 120, 200])
            t.setStyle(TableStyle([
                ("GRID", (0, 0), (-1, -1), 0.8, colors.black),
                ("BACKGROUND", (0, 0), (-1, 0), colors.whitesmoke),
                ("VALIGN", (0, 0), (-1, -1), "MIDDLE"),
            ]))
            story.extend([Spacer(1, 6), t, Spacer(1, 6)])
    doc.build(story)
    print("wrote", path)


build("商业银行押品管理指引.pdf", "商业银行押品管理指引", "银监发〔2017〕16号", [
    ("第一章 总则", [
        ("第一条", "为规范商业银行押品管理，有效防范信用风险，根据《中华人民共和国银行业监督管理法》等法律法规，制定本指引。"),
        ("第二条", "本指引所称押品，是指债务人或第三人提供的、用于担保债权的财产或权利，包括住宅、商用房、工业厂房、土地使用权、机器设备、存货、应收账款和保证金。"),
        ("第三条", "商业银行应当建立押品管理制度，明确押品范围、估值、抵质押率、保管和处置等要求。"),
    ]),
    ("第二章 押品范围与估值", [
        ("第四条", "下列财产可以用于担保：住宅、商用房、工业厂房、土地使用权、机器设备、存货、应收账款、保证金。"),
        ("第五条", "商业银行应当对押品价值进行评估，评估报告的有效期一般不超过一年；超过一年的应当重新评估。"),
        ("第六条", "押品价值评估可以委托具备资质的第三方评估机构，也可以由商业银行自行评估。"),
        ("第七条", "以存货设定质押的，应当核实存货的真实性、权属和可变现性，并落实仓储监管。"),
        ("第八条", "以应收账款设定质押的，应当在中国人民银行征信中心动产融资统一登记公示系统办理登记。"),
        ("第九条", "抵押期间，商业银行应当要求抵押人对抵押物投保财产保险，保险金额不低于押品评估价值，并指定商业银行为第一受益人。"),
    ]),
    ("第三章 抵质押率", [
        ("第十条", "商业银行应当根据押品类型、变现能力和市场波动情况，审慎确定抵质押率上限。"),
        ("第十一条", "各类押品的抵质押率不得超过本指引附表规定的上限，具体如下表所示。"),
        ("第十二条", "同一押品原则上不得为多笔授信业务重复提供担保；确需重复担保的，应当扣减可担保额度并报有权审批人审批。"),
        ("第十三条", "押品价值明显下降时，商业银行应当重新估值，并可以要求追加担保、压缩授信额度或提前收回贷款。"),
    ]),
    ("第四章 押品保管与处置", [
        ("第十四条", "押品在抵质押期间由商业银行负责保管的，应当入库保管并定期盘点；由出质人保管的，应当落实监管措施。"),
        ("第十五条", "押品处置可以采取拍卖、变卖、协议折价等方式，处置所得优先用于清偿所担保的债权。"),
        ("第十六条", "保证金质押与保证担保不同：保证金质押以金钱特定化并移交占有为要件，保证担保以第三人信用为担保，二者不得混同。"),
    ]),
], table=("第三章 抵质押率",
          ["押品类别", "抵质押率上限", "说明"],
          [["住宅", "70%", "以评估价值为基数"],
           ["商用房", "60%", "以评估价值为基数"],
           ["工业厂房", "50%", "以评估价值为基数"],
           ["土地使用权", "50%", "以评估价值为基数"],
           ["机器设备", "40%", "以评估价值为基数"]]))

build("流动资金贷款管理办法.pdf", "流动资金贷款管理办法", "银保监发〔2024〕2号", [
    ("第一章 总则", [
        ("第一条", "为规范流动资金贷款业务，根据《中华人民共和国银行业监督管理法》等法律法规，制定本办法。"),
        ("第二条", "本办法所称流动资金贷款，是指贷款人向借款人发放的用于借款人日常生产经营周转的本外币贷款。"),
    ]),
    ("第二章 受理与调查", [
        ("第三条", "贷款人应当要求借款人提供营业执照、公司章程、财务报表、贷款用途说明等材料。"),
        ("第四条", "贷款人应当对借款人的经营情况、财务状况和还款能力进行调查，并形成书面调查报告。"),
        ("第五条", "流动资金贷款期限一般不超过三年；期限超过一年的，应当采用分期还款方式。"),
        ("第六条", "贷款人应当加强贷款资金支付管理，采用受托支付方式的，应当审核借款人交易资料的真实性。"),
    ]),
])

build("个人贷款管理办法.pdf", "个人贷款管理办法", "银保监发〔2024〕3号", [
    ("第一章 总则", [
        ("第一条", "为规范个人贷款业务，保护借款人合法权益，制定本办法。"),
        ("第二条", "本办法所称个人贷款，是指贷款人向符合条件的自然人发放的用于个人消费、生产经营等用途的贷款。"),
    ]),
    ("第二章 业务要求", [
        ("第三条", "个人贷款应当坚持面谈面签制度，核实借款人的真实身份和借款用途。"),
        ("第四条", "个人消费贷款期限一般不超过五年，个人经营贷款期限一般不超过十年。"),
        ("第五条", "贷款人应当建立借款人信用评价体系，合理确定贷款额度和利率。"),
    ]),
])

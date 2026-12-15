# 优化递进表（同一 60 题、同一 358 块语料）

模型：deepseek-chat + BAAI/bge-m3；检索 top-5；时效过滤开启；时间意图开启。

| 阶段 | 配置 | Hit@5 | 答案正确率 | 成本/次 |
|---|---|---|---|---|
| A | 纯向量（top-5） | 0.89 | 0.89 | 0.0028 元 |
| B | 向量20 + BM25 20 → RRF(k=60) → top-5 | 0.93 | 0.95 | 0.0027 元 |
| C | B 的候选再经 bge-reranker-v2-m3 重排 → top-5 | 1.00 | 1.00 | 0.0028 元 |

## A 基线的失败样本（6 条）

- #9 对需要办理登记的抵质押权…（向量 top-5 漏掉第三十三条）
- #57 押品值多少钱，谁说了算？（口语改写，缺「估值」等关键词）
- #58 个人贷款可以发给未成年人吗？（问法不含「完全民事行为能力」）
- #59 哪些事必须由总行审批？（问法不含「超过十年」）
- #60 押品的目录多久更新一次？（问法不含「每年」）
- #61 担保物值多少钱由谁决定？

B（+BM25）修好 #9、#59、#60；C（+Rerank）修好 #57、#58、#61 以及 #40。

## 说明

1. BM25 的收益来自**文号/条号/专有名词的精确匹配**（例如「第三十条」「银监发〔2017〕16号」）；这部分纯向量不稳定。
2. Rerank 修复的是**改写题**：用户措辞和条文措辞不同，向量相近但排序不够靠前，cross-encoder 能把真正回答问题的条款顶上来。
3. Rerank 不是万能：早期版本只把正文送进 reranker，结果「第三十条规定了什么」这类按条号问的题反而变差；现在 reranker 的输入带上「文件名 + 文号 + 条号」。
4. Rerank 增加约 200~400ms 延迟；不配 key 或调用失败会自动退回 RRF 顺序。
5. 基线不是故意做弱的：60 条里有 13 条大白话改写、9 条表格、7 条版本陷阱，纯向量解决不了这些问法。

## 复现

```bash
# A 纯向量
java -jar target/credit-policy-rag-1.0.0.jar --run-eval --spring.main.web-application-type=none \
  --rag.retrieve.hybrid.enabled=false --rag.retrieve.rerank.enabled=false

# B +BM25
java -jar target/credit-policy-rag-1.0.0.jar --run-eval --spring.main.web-application-type=none \
  --rag.retrieve.hybrid.enabled=true --rag.retrieve.rerank.enabled=false

# C +Rerank
java -jar target/credit-policy-rag-1.0.0.jar --run-eval --spring.main.web-application-type=none \
  --rag.retrieve.hybrid.enabled=true --rag.retrieve.rerank.enabled=true
```

## TABLE 类别（pdfplumber 表格旁路）

内部模拟制度带 3 张真实网格表（折算率 / 重估频率 / 处置折价），pdfplumber 抽出 3 个表格块并正确挂到第三、四、六条。

按类别统计（同一 60 题）：

| 阶段 | TABLE 题数 | Hit@5 | 答案正确率 |
|---|---|---|---|
| A 纯向量 | 9 | 1.00 | 1.00 |
| B +BM25 | 9 | 1.00 | 1.00 |
| C +Rerank | 9 | 1.00 | 1.00 |

表格旁路在**导入阶段**生效（抽成独立块 + 保留表头），所以它的收益不体现在 A/B/C 的检索开关上；
若 PDFBox 单通道会把表格拍平、列对应关系丢失，这 9 道题无法稳定命中。表格块目前 9/9 全对。

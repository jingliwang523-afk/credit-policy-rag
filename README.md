# 授信政策智能问答系统（MVP）

> 一线客户经理用大白话提问，拿到**带具体条款出处**的答案；找不到依据时明确说「没找到」，而不是编一个。

对应 PRD：`PRD-MVP-授信政策RAG问答系统.md`　技术选型：`技术选型-MVP.md`

---

## 0. 现在就能跑（真实模式 / 真实语料 / 真实指标）

| 项 | 当前状态 |
|---|---|
| 语料 | **8 份 / 358 块**：7 份公开监管制度 + 1 份内部模拟的带表格制度（仅供 TABLE 评测） |
| 评测集 | **60 条**：SINGLE 11 / LIST 5 / CROSS 10 / PARAPHRASE 13 / TABLE 9 / VERSION_TRAP 7 / UNANSWERABLE 5 |
| 单测 | **56 个全绿** |
| 全链路指标 | **Hit@5 1.00**（55 可答）· 答案正确率 **1.00** · 不可答正确率 **1.00** · 引用校验 **1.00** · 平均延迟 **1.17s** · P95 **1.72s** · 单次成本 **0.0028 元** |
| 真实模式自检 | `./scripts/verify-real.sh` 6 项（Key / 模式 / 延迟 / token成本 / 条款数 / 引用） |
| 运行 | `docker compose up -d postgres`，然后 `java -jar target/credit-policy-rag-1.0.0.jar` |

### 优化递进（同一 60 题、同一 358 块语料）

| 配置 | Hit@5 | 答案正确率 | 说明 |
|---|---|---|---|
| A 纯向量（top-5） | **0.89** | 0.89 | 基线；失败集中在 PARAPHRASE / TABLE / CROSS |
| B + BM25（RRF，向量20+BM25 20） | **0.93** | 0.95 | 专有名词、文号、条号类查询靠词法补回来 |
| C + Rerank（bge-reranker-v2-m3） | **1.00** | 1.00 | RRF 候选 20 → 重排 → top-5；带相关性阈值（`RERANK_MIN_SCORE`） |

**其它两条消融**：

- **版本时效过滤**：关掉后 Hit@5 1.00 → **0.98**（有题命中了已废止的 2010 版，而不是现行版）；详见 [`eval/ablation-version.md`](eval/ablation-version.md)
- **Query 侧时间意图**：「2019年」「去年」自动映射参考日；「2023年逾期记录」这类陈述不误触发；
  历史时点无覆盖时明确拒答（不是静默用新版答）
- **父块回捞**：超长条拆出的 4 个子项会带上父块前提；`parent_id` 不再只写不用

> 全部数字可用 `./scripts/eval.sh` 复现；报告在 [`eval/report.md`](eval/report.md)。

## 1. 架构

```mermaid
flowchart LR
    subgraph 导入["F1 · 文档导入（离线）"]
        A[PDF] --> B[PDFBox<br/>位置感知抽行]
        A --> C[pdfplumber<br/>表格旁路]
        B --> D[行流合并<br/>统一「距页顶距离」]
        C --> D
        D --> E[清洗<br/>页码/页眉页脚/目录]
        E --> F[F2 条款切分<br/>第X条 · 章层级<br/>超长按（一）（二）拆]
        F --> G[Embedding<br/>bge-m3 · 1024维<br/>带本地缓存]
        G --> H[(PostgreSQL<br/>pgvector)]
    end

    subgraph 问答["F3–F5 · 问答（在线）"]
        Q[问题] --> QE[Embedding]
        QE --> R[top-5 检索<br/>1 - cosine 距离]
        H --> R
        R --> P[F4 拼 Prompt<br/>三 条硬规则]
        P --> L[LLM<br/>temperature=0<br/>JSON 输出]
        L --> V{**F5 引用校验**<br/>quote 是原文子串?<br/>clause_id 在候选内?}
        V -- 通过 --> OUT[answer + citations]
        V -- 不通过 --> RETRY[带错误原因重试 1 次]
        RETRY --> L
        RETRY -.仍失败.-> NF[「知识库中未找到明确依据」]
    end

    OUT --> LOG[(qa_log<br/>问题/命中/答案/耗时/成本)]
```

**五个可以逐行讲的类**（技术选型 §5 打星号的那五个）：

| 类 | 职责 |
|---|---|
| [`ClauseSplitter`](src/main/java/com/wjl/rag/ingest/ClauseSplitter.java) | 按「第X条」切分，保留章-条层级，超长条按「（一）（二）」拆并记 parent_id |
| [`ClauseRetriever`](src/main/java/com/wjl/rag/retrieve/ClauseRetriever.java) | 手写 pgvector 余弦 SQL，`1 - 距离 = 相似度` |
| [`PromptBuilder`](src/main/java/com/wjl/rag/generate/PromptBuilder.java) | 拼条款上下文 + 三条硬规则，按字符预算裁剪 |
| [`AnswerGenerator`](src/main/java/com/wjl/rag/generate/AnswerGenerator.java) | 调模型、解析 JSON、校验失败重试、降级 |
| [`CitationValidator`](src/main/java/com/wjl/rag/generate/CitationValidator.java) | 把「防幻觉」变成程序保证：归一化子串 + 候选集校验 + 最短引文长度 |

---

## 2. 快速开始

### 2.0 一次性准备

```bash
./scripts/bootstrap.sh          # 本地 Maven + pdfplumber venv + .env
docker compose up -d postgres   # pgvector:pg16
```

> 本机 5432 被占用时，把 `.env` 里的 `DB_PORT` 改成 5433（compose 和 app 都会跟着变）。

### 2.1 路线 A：先不填 Key，跑通链路（stub 模式）

`.env` 里设：

```bash
RAG_LLM_MODE=stub
RAG_EMBEDDING_MODE=stub
```

```bash
# 1) 造一份合成语料（我编的条文，仅用于验证链路）
./.venv/bin/pip install "reportlab==3.6.13"
./.venv/bin/python scripts/dev/make_sample_corpus.py

# 2) 起服务
./mvnw -DskipTests package && java -jar target/credit-policy-rag-1.0.0.jar

# 3) 导入 + 提问 + 跑评测
./scripts/import.sh data/tmp/sample
./scripts/ask.sh '商用房抵押的折算率是多少？'
./scripts/eval.sh
```

stub 模式下的数字**只证明链路通**，报告顶部会打警告。

### 2.2 路线 B：真实语料 + 真实 Key

```bash
# 1) 放语料
cp ~/Downloads/押品管理指引.pdf ~/Downloads/流动资金贷款管理办法.pdf ... data/docs/

# 2) 填 Key，并把模式切回真实
vi .env     # DEEPSEEK_API_KEY / EMBEDDING_API_KEY；RAG_*_MODE=openai-compat

# 3) 起服务（也可以 docker compose up -d）
./mvnw -DskipTests package && java -jar target/credit-policy-rag-1.0.0.jar

# 4) 导入（先导 1 份、人工抽查切分，再批量）
./scripts/import.sh
./scripts/ask.sh '商用房抵押的折算率是多少？'

# 5) 真实模式自检 —— 演示前必跑，防止误把 stub 当真实
./scripts/verify-real.sh

# 6) 评测
./scripts/eval.sh && cat eval/report.md
```

`verify-real.sh` 的 6 项检查：Key 非空 → 两个 mode 都是 `openai-compat` →
端到端延迟 ≥300ms（假模型是 1~3ms，这是最快的破绽）→ token/成本 >0 →
条款块 ≥250 → 引用可溯源。任何一项 ❌ 都说明你现在拿不出真指标。

### 2.3 路线 C：一条命令起全套

```bash
cp .env.example .env && vi .env      # 填 Key
docker compose up -d                 # postgres + app
curl -X POST localhost:8080/api/documents/import -d '{"dir":"/data/docs"}' -H 'Content-Type: application/json'

# 评测在容器里跑（产物写到挂载出来的 ./eval）
docker compose run --rm app --run-eval --spring.main.web-application-type=none
```

> 镜像已实测可构建、可跑通导入与表格抽取（容器内 `/usr/bin/python3` + pdfplumber 0.11.8）。
> 注意：本机沙箱限制下 `docker compose build`（buildx）会被拦住，
> 我是用 `DOCKER_BUILDKIT=0 docker build -t rag-app:local -f docker/Dockerfile .` 验证的；
> 正常机器上 `docker compose up -d --build` 即可。

---

## 3. 接口（只有 3 个，PRD §7）

```bash
# 导入
curl -X POST localhost:8080/api/documents/import \
  -H 'Content-Type: application/json' -d '{"dir":"./data/docs"}'
# → {"imported":4,"clauses":312,"documents":[...]}

# 问答
curl -X POST localhost:8080/api/chat \
  -H 'Content-Type: application/json' -d '{"question":"商用房抵押的折算率是多少？"}'
# → {"answer":"...","citations":[{"clause_id":215,"doc_title":"...","article_no":"第三十条","quote":"..."}],
#    "latency_ms":4200,"confidence":0.86,"degraded":false,"retrieved_ids":[215,...]}

# 健康检查
curl localhost:8080/api/health
# → {"status":"UP","clauses":312,"llm_mode":"openai-compat","embedding_mode":"openai-compat"}
```

Swagger UI：<http://localhost:8080/swagger-ui.html>

### 2.4 切换运行模式

```bash
./scripts/set-mode.sh cloud    # DeepSeek + SiliconFlow（开发期）
./scripts/set-mode.sh ollama   # DeepSeek + 本地 bge-m3（演示期，断网也能跑）
./scripts/set-mode.sh stub     # 双假模型（仅联调）
```

演示前切 `ollama` 的理由（技术选型 §2.2 建议过）：面试最怕网络抖和限流。
本地跑慢一点，但不会在关键时刻挂。切完记得跑 `verify-real.sh`。

---

## 4. 评测（F6）

```bash
./scripts/eval.sh          # 一条命令跑完，输出 4 个指标
```

产物：

| 文件 | 用途 |
|---|---|
| `eval/report.md` | 给人看：指标 + 参数 + 验收对照 + 逐题明细 + 口径说明 |
| `eval/out/details.csv` | 给人工复核用：每条答案原文 |
| `eval/out/latest.json` | 给后续自动化用 |

**口径（重要，别只看数字）**：

- `Hit@5` 的分母是 **gold 可解析的题**，不是 20。解析不出来的题不进分母。
- gold 三级来源：显式 `gold_clause_ids` > 自然键（`gold_doc` + `gold_articles`）> 关键词代理。
  报告里会标出本次有多少题是关键词代理口径。
- `引用校验通过率` **恒为 100% 是设计结果**：不合格引用在返回前就被丢了。该看的是**降级率**。
- `答案正确率` 是关键词自动判定，是筛子不是裁判。

**怎么把严格口径补上（5 分钟）**：

```bash
# 用任意一条 SQL 查条号对应的 clause id
docker exec rag-postgres psql -U rag -d rag -c \
  "select id, article_no, left(content,30) from kb_clause where doc_id=2 order by order_index limit 20;"
```

把 `eval/cases.jsonl` 里每题的 `gold_articles` 填成 `["第三十条"]`（推荐，重导入不失效），
或 `gold_clause_ids` 填成 `[215]`（重导入会漂移，不推荐）。

---

## 5. 相对 PRD / 技术选型的偏差（请评审）

| # | 偏差 | 为什么 |
|---|---|---|
| 1 | `docker-compose.yml` 放在**仓库根目录**（技术选型写在 `docker/`） | compose 只自动加载**同目录**的 `.env`。放 `docker/` 里就得手动 `--env-file`，破坏「一条命令起」。 |
| 2 | 不用 `spring-ai-starter-model-openai`，自写 `OpenAiCompatChatModel` / `OpenAiCompatEmbeddingModel` | Spring AI 的 `spring.ai.openai.*` 是**单命名空间**，而本项目要同时连 DeepSeek（chat）和 SiliconFlow（embedding）——两个 base-url、两个 Key，配不出来。**保留** Spring AI 的 `ChatModel` / `EmbeddingModel` / `ChatClient` 抽象，只把两次 HTTP 拿回来自己写，顺带精确控制 `response_format=json_object` 和 usage。 |
| 3 | 表格走 pdfplumber 旁路（PDFBox + Python 双通道），不是 PRD §10 的「纯文本降级」 | 你选的方案。`is_table=true` 的表格块带真实表头，4 条表格题才有希望通过；同时**保留**降级：python 缺失/超时/报错一律 warn 并退回纯文本，不阻塞导入。 |
| 4 | `kb_clause` 加了唯一索引 `(doc_id, order_index)` + upsert | 为了让重复导入**幂等**且 **id 稳定**——否则评测集里的 gold 一重导就全失效。这是 PRD 表结构之外的附加索引。 |
| 5 | `/api/chat` 响应多了 `degraded`、`retrieved_ids` | 排障时能一眼分清「没召回」还是「模型没答好」。不新增接口，只加字段。 |
| 6 | **评测集扩到 60 条并补失败样本** | 20 条时基线太高、区分度不够；扩到大白话改写 / 表格 / 跨条 / 版本陷阱，使纯向量基线 0.89，Hybrid+Rerank 拉到 1.00。见 [`eval/progression.md`](eval/progression.md)。 |
| 7 | 启动时用 `spring.sql.init` 执行 `schema.sql` | PRD 没规定迁移方式，MVP 用幂等 DDL 最简单。 |
| 8 | **版本时效过滤已实现**（PRD §3.2 原计划推到 v1.1） | 这是授信场景的合规刚需，也是原 v1.1 清单的第 1 项。实现：`effective_from/effective_to/status` 三个字段终于用上了，向量 SQL 与 BM25 两路同时过滤，支持用 `as_of` 指定任意参考日做「时间旅行」。对照实验见 [`eval/ablation-version.md`](eval/ablation-version.md)。 |
| 9 | **把 BM25 混合检索提前做了**（PRD §3.2 原计划推到 v1.1） | 原计划砍掉的理由是「看不到提升就是白做」。有了真实语料和 gold 后做对照实验：60 题上纯向量 Hit@5 0.89 → +BM25 0.93 → +Rerank 1.00。数据见 [`eval/progression.md`](eval/progression.md)。没有对照数据的优化，仍然不做。 |
| 10 | **新增查询侧的时间意图识别** | `as_of` 只能由调用方传，但用户不会传参数、只会打字问「2019年怎么规定的」。规则抽取四位数年份/相对时间，抽到就按该时点作答，响应回显 `effective_as_of` + `notice`；库里没有该时点的制度时明确拒答，而不是静默用新版答。 |
| 11 | **检索时回捞父块上下文**（parent-child） | 超长条拆成子项后，子项缺少「有下列情形之一的……」这类前提；现在两路检索都 LEFT JOIN 父块，prompt 里带上【所属条前提】，引用校验也接受父块原文。同时子项的 embedding 拼接父块内容，避免问「什么情况下……」时搜不到子项。 |
| 13 | **加 Rerank**（bge-reranker-v2-m3，可开关） | 向量20 + BM25 20 → RRF(k=60) → 去重 → Rerank → top-5；带 `RERANK_MIN_SCORE` 兜底。没 key / 失败自动退回 RRF 顺序。 |
| 12 | 新增 `kb_meta` 表，记录向量指纹 | **防静默失败**：换 embedding（同维度、不同向量）后检索会悄悄变差而不报错。指纹不一致时启动直接失败。 |

---

## 6. 已知限制（诚实清单）

1. **扫描件不支持**：PDFBox 拿不到文本层会直接报 `PDF_NO_TEXT`（PRD F1 已限定「文字版」）。
2. **跨页表格会拆成两块**：pdfplumber 按页抽，跨页表格没有做纵向合并。
3. **表格的条号归属按物理位置**：表格挂在它上方最近的那条上。如果表格排在章末而引导句在前面几条，
   归属会偏后一条——图省事，v1.1 再说。
4. **旋转页面未做校正**：`getMediaBox` 角度不为 0 的页面坐标可能错位。
5. **stub 模式的存在本身就是风险**：它让「链路通」和「效果真」看起来一样。
   已加三重防线——启动警告横幅、`/api/health` 的 mode 字段、`verify-real.sh` 自检。
6. **查询与文档的向量不对称**：文档侧嵌入「章+条号+原文」，查询侧只有问题。
   这是有意的（让向量带层级上下文），但对短问题略不利，属于 v1.1 可调项。
7. **多栏排版**：按 y 排序对双栏 PDF 会串栏，需要列聚类，本期没做。
8. **只支持 PDF，不支持 .doc/.docx**。而且这条限制很要命：Word 里用「自动编号」生成的
   「第一条」，转成纯文本后编号会**整体消失**（实测 WPS 生成的三份 .doc 全部如此），
   导入后 `article_no` 全为空，引用无法定位。处理方式只有两种：
   去官网取 HTML 用浏览器「打印成 PDF」（编号会被渲染成真文字），
   或装 LibreOffice 用 `soffice --headless --convert-to pdf` 转换。
9. **时间意图只做规则，不做 LLM 兜底**：「2019年」「去年」「三年前」能抽，
   但「上一版」「废止前」这类版本意图识别不了——系统会明确提示「未按版本作答」，不会瞎猜。
   版本意图需要按 `effective_to` 倒序找最近失效版本，是另一套逻辑，本期没做。
10. **版本覆盖只到文档级**：能判断「该时点库里有没有任何有效制度」，
   判断不了「该时点有没有关于某个主题的制度」。
11. **网页打印成的 PDF 会带垃圾**：打印页眉（日期时间 + 标题）、页脚 URL + 页码、
   网站版权/备案/信息来源。这类行不是页码、也不一定重复，靠通用规则删不掉，
   已针对 Chrome/Safari 的打印格式加了专门规则（`TextSanitizer` 里的 `PRINT_*` / `WEB_JUNK`）。
   同时 `pdfplumber` 会把导航栏和页脚**误检成表格**，已加列数与关键词过滤。

按 PRD §3.2 明确**没有**做：Rerank、拒答阈值、多轮、流式、前端、权限、公网部署。

（BM25 混合检索和版本时效过滤原本都在「不做」清单里，后来都补做了，
理由与对照数据见 §5 偏差表第 8、9 条。两件事都不是「想加就加」，
而是先有真实语料和 gold、能跑出对照数据之后才做。）

---

## 7. 开发过程中踩到并修掉的三个真坑

这些不写进 README 就白踩了，也是面试能讲的东西：

**① 康熙部首：`第⼀条` 的 `⼀` 不是 `一`**
macOS CoreText / 某些打印驱动导出的 PDF，会把汉字映射成 U+2F00 康熙部首区的码点。肉眼一样、码点不同，
所有 `^第[一二三…]+条` 正则全部失配 → 切出 0 个条款块。修法：只对 CJK 部首 / 兼容汉字两段区间做 NFKC，
**不动**中文标点区间（否则全角逗号句号会被压成半角）。见 `TextNormalizer.fixCjkCompatibility`。

**② `getYDirAdj()` 的方向不稳定**
有的 PDF 从页底起算、有的从页顶起算。不统一时，同一页的条文会整体倒序，而且**不报错**——
切分「成功」，只是每条内容挂到了上一条头上。修法：用行流的实际阅读顺序反推方向，统一换算成「距页顶距离」。
这个 bug 单测构造的数据发现不了，只有真实 PDF 才暴露。

**③ 表格内容被抽两遍**
PDF 文字层里本来就含表格的字，pdfplumber 抽一遍、PDFBox 又抽一遍 → 库里同时存着规整表格块和一段被拍平的乱序文字。
修法：把纵坐标落在表格 bbox 内的正文行丢掉。

（另外两个小的：Spring AI `ChatClient` 默认会把 `{…}` 当模板占位符，prompt 里的 JSON 大括号会被吃掉，
必须挂 `NoOpTemplateRenderer`；以及页眉页脚判定如果把数字统一归一成 `#`，
「第2条…」「第3条…」会撞成同一个 key 把整页正文删光。）

---

## 8. 目录结构

```
.
├── docker-compose.yml            # postgres + app
├── docker/Dockerfile             # 多阶段：maven 打包 → JRE + python3(pdfplumber)
├── docker/postgres/init.sql      # 建扩展 + 建表 + 索引
├── data/docs/                    # 语料 PDF（8 份，.gitignore）+ meta.json 元数据
├── data/tmp/                     # 合成语料、embedding 缓存
├── eval/
│   ├── cases.jsonl               # 60 条用例（7 类：SINGLE/LIST/CROSS/PARAPHRASE/TABLE/VERSION_TRAP/UNANSWERABLE）
│   ├── progression.md            # 优化递进表（向量→+BM25→+Rerank）
│   ├── ablation-version.md       # 版本时效过滤消融
│   ├── report.md                 # 评测报告（产物）
│   └── out/                      # details.csv / latest.json（产物）
├── scripts/
│   ├── bootstrap.sh              # 首次准备
│   ├── import.sh  ask.sh  eval.sh
│   ├── verify-real.sh            # 真实模式自检（防 stub 演示事故）
│   ├── set-mode.sh               # 切换 cloud / ollama / stub
│   ├── check-corpus.py           # 语料预检（扫描件/乱码/条数/断号）
│   ├── dev/build_legacy_pdfs.py  # 从国务院公报抓旧版办法生成 PDF（版本陷阱用）
│   ├── tables_extract.py         # pdfplumber 表格旁路
│   └── dev/make_sample_corpus.py # 合成语料（仅冒烟）
├── src/main/java/com/wjl/rag/
│   ├── api/        # 3 个 Controller + DTO + 统一异常
│   ├── ingest/     # PdfParser / TextSanitizer / TableExtractor / LayoutMerger / ClauseSplitter / IngestService
│   ├── retrieve/   # ClauseRetriever（手写 pgvector SQL）
│   ├── generate/   # PromptBuilder / AnswerGenerator / CitationValidator
│   ├── llm/        # ChatModel / EmbeddingModel 适配 + 缓存（stub 与真实两套）
│   ├── repo/       # MyBatis-Plus（kb_document）+ JdbcTemplate（kb_clause / qa_log）
│   ├── eval/       # EvalRunner / EvalReportWriter / EvalCommand
│   └── infra/      # 配置 / 异常 / 文本归一 / 向量字面量 / HTTP
└── src/test/java/  # 27 个单测（切分 / 清洗 / 合并 / 引用校验 / 归一 / URL 拼接）
```

---

## 9. 与 PRD 排期的对应

| PRD Day | 任务 | 状态 |
|---|---|---|
| 1 | 环境、建表、导入接口 | ✅（含幂等 upsert） |
| 2 | PDF 解析 + 条款切分 | ✅（含表格旁路、页码页眉清洗） |
| 3 | Embedding + 入库 | ✅（含本地缓存、维度校验） |
| 4 | 检索接口 | ✅ |
| 5 | Prompt + 生成 | ✅（JSON 强制 + 重试） |
| 6 | 引用校验 + 错误处理 | ✅（归一子串 + 候选集 + 最短长度 + 降级） |
| 7 | 20 条评测集 | ✅ 题目已就绪；**gold 条号待真实语料** |
| 8 | 跑评测 + 调 prompt | ✅ 60 条评测已跑，递进表见 §0 |
| 9 | README + 架构图 + 一键启动 | ✅ |
| 10 | 缓冲 | — |

---

## 10. 已完成 / 后续可选

**已完成**：8 份语料（7 公开 + 1 内部模拟表格制度）已入库；60 条评测已跑通；真实模式 Key 已配；
56 个单测全绿；`docker compose` 已验；BM25 / Rerank / 版本时效 / 时间意图 / 父块回捞均有落点和数据。

**后续可选（按 ROI）**：
1. 评测集扩到 100+，并做双人 gold 标注（现在 60 条仍是单人标注）；
2. 拒答阈值扫描：画「拒答准确率 vs 误拒率」曲线；
3. 元数据自动抽取：从正文抽「自 X 年 X 月 X 日起施行」「《XX》同时废止」；
4. 版本意图（「上一版」「旧版」）支持；
5. 压测 / 结果缓存 / 限流（面向并发场景）。

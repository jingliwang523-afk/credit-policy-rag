-- =====================================================================
-- 授信政策 RAG · schema（幂等，启动时自动执行）
-- 对应 PRD §6 数据模型
-- =====================================================================
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS kb_document (
    id              BIGSERIAL PRIMARY KEY,
    title           VARCHAR(256) NOT NULL,
    doc_no          VARCHAR(128),
    version         VARCHAR(32),
    effective_from  DATE,
    effective_to    DATE,
    status          VARCHAR(16) DEFAULT 'EFFECTIVE',
    source_path     VARCHAR(512),
    created_at      TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE IF NOT EXISTS kb_clause (
    id          BIGSERIAL PRIMARY KEY,
    doc_id      BIGINT NOT NULL REFERENCES kb_document(id) ON DELETE CASCADE,
    chapter     VARCHAR(128),
    article_no  VARCHAR(32),
    item_no     VARCHAR(16),
    parent_id   BIGINT,
    order_index INT,
    content     TEXT NOT NULL,
    is_table    BOOLEAN DEFAULT FALSE,
    embedding   vector(1024)
);

-- 向量索引：HNSW + 余弦距离（<=> 算子）
CREATE INDEX IF NOT EXISTS idx_clause_vec ON kb_clause USING hnsw (embedding vector_cosine_ops);
-- 导入幂等：同一文档内 order_index 唯一，重复导入走 upsert
CREATE UNIQUE INDEX IF NOT EXISTS uq_clause_doc_order ON kb_clause (doc_id, order_index);
CREATE INDEX IF NOT EXISTS idx_clause_doc ON kb_clause (doc_id);
CREATE INDEX IF NOT EXISTS idx_clause_article ON kb_clause (doc_id, article_no);

CREATE TABLE IF NOT EXISTS qa_log (
    id          BIGSERIAL PRIMARY KEY,
    question    TEXT,
    retrieved   BIGINT[],
    answer      TEXT,
    citations   JSONB,
    latency_ms  INT,
    cost        NUMERIC(10,6),
    created_at  TIMESTAMPTZ DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_qa_log_created ON qa_log (created_at DESC);

-- 向量指纹：记录当前库里的向量是哪套模型/模式生成的。
-- 为什么要这张表：换 embedding 模型（甚至只是 SiliconFlow→Ollama 的同名 bge-m3）
-- 维度不变、代码不报错，但向量空间完全不同，检索会静默变差。这条记录用来把静默失败变成启动报错。
CREATE TABLE IF NOT EXISTS kb_meta (
    key         VARCHAR(64) PRIMARY KEY,
    value       TEXT,
    updated_at  TIMESTAMPTZ DEFAULT now()
);

package com.wjl.rag.infra;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 全部可调参数外置（PRD 技术选型 §4「铁律二」）：
 * 调优时改配置不改代码，评测报告里能写清用的是哪组参数。
 */
@ConfigurationProperties(prefix = "rag")
public class RagProperties {

    private Ingest ingest = new Ingest();
    private Chunk chunk = new Chunk();
    private Retrieve retrieve = new Retrieve();
    private Prompt prompt = new Prompt();
    private Llm llm = new Llm();
    private Embedding embedding = new Embedding();
    private Table table = new Table();
    private Cite cite = new Cite();
    private Eval eval = new Eval();
    private Pricing pricing = new Pricing();

    public Ingest getIngest() { return ingest; }
    public void setIngest(Ingest ingest) { this.ingest = ingest; }
    public Chunk getChunk() { return chunk; }
    public void setChunk(Chunk chunk) { this.chunk = chunk; }
    public Retrieve getRetrieve() { return retrieve; }
    public void setRetrieve(Retrieve retrieve) { this.retrieve = retrieve; }
    public Prompt getPrompt() { return prompt; }
    public void setPrompt(Prompt prompt) { this.prompt = prompt; }
    public Llm getLlm() { return llm; }
    public void setLlm(Llm llm) { this.llm = llm; }
    public Embedding getEmbedding() { return embedding; }
    public void setEmbedding(Embedding embedding) { this.embedding = embedding; }
    public Table getTable() { return table; }
    public void setTable(Table table) { this.table = table; }
    public Cite getCite() { return cite; }
    public void setCite(Cite cite) { this.cite = cite; }
    public Eval getEval() { return eval; }
    public void setEval(Eval eval) { this.eval = eval; }
    public Pricing getPricing() { return pricing; }
    public void setPricing(Pricing pricing) { this.pricing = pricing; }

    public static class Ingest {
        private String docsDir = "./data/docs";
        private String metaOverrides = "";
        public String getDocsDir() { return docsDir; }
        public void setDocsDir(String docsDir) { this.docsDir = docsDir; }
        public String getMetaOverrides() { return metaOverrides; }
        public void setMetaOverrides(String metaOverrides) { this.metaOverrides = metaOverrides; }
    }

    public static class Chunk {
        /** 单条超过该字符数，按（一）（二）二次切分，记 parent_id */
        private int maxChars = 600;
        private int minChars = 4;
        public int getMaxChars() { return maxChars; }
        public void setMaxChars(int maxChars) { this.maxChars = maxChars; }
        public int getMinChars() { return minChars; }
        public void setMinChars(int minChars) { this.minChars = minChars; }
    }

    public static class Retrieve {
        private int topK = 5;
        /** 相似度下限（仅纯向量模式生效）；0 表示不过滤 */
        private double minScore = 0.0;
        private Hybrid hybrid = new Hybrid();
        private Effective effective = new Effective();
        private Rerank rerank = new Rerank();
        public int getTopK() { return topK; }
        public void setTopK(int topK) { this.topK = topK; }
        public double getMinScore() { return minScore; }
        public void setMinScore(double minScore) { this.minScore = minScore; }
        public Hybrid getHybrid() { return hybrid; }
        public void setHybrid(Hybrid hybrid) { this.hybrid = hybrid; }
        public Effective getEffective() { return effective; }
        public void setEffective(Effective effective) { this.effective = effective; }
        public Rerank getRerank() { return rerank; }
        public void setRerank(Rerank rerank) { this.rerank = rerank; }

        /** 重排（v1.1）：向量20 + BM25 20 → RRF 去重 → Rerank → top-5 */
        public static class Rerank {
            private boolean enabled = true;
            private String baseUrl = "https://api.siliconflow.cn";
            private String apiKey = "";
            private String model = "BAAI/bge-reranker-v2-m3";
            /** 送进 rerank 的候选数（RRF 之后取前 N 条） */
            private int candidates = 20;
            /** 相关性兜底阈值：relevance_score 低于它就不进 prompt */
            private double minScore = 0.0;
            private int timeoutSeconds = 30;
            public boolean isEnabled() { return enabled; }
            public void setEnabled(boolean enabled) { this.enabled = enabled; }
            public String getBaseUrl() { return baseUrl; }
            public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
            public String getApiKey() { return apiKey; }
            public void setApiKey(String apiKey) { this.apiKey = apiKey; }
            public String getModel() { return model; }
            public void setModel(String model) { this.model = model; }
            public int getCandidates() { return candidates; }
            public void setCandidates(int candidates) { this.candidates = candidates; }
            public double getMinScore() { return minScore; }
            public void setMinScore(double minScore) { this.minScore = minScore; }
            public int getTimeoutSeconds() { return timeoutSeconds; }
            public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        }

        /** 版本时效过滤（v1.1）：只召回在参考日有效的制度版本 */
        public static class Effective {
            private boolean enabled = true;
            /** 参考日 yyyy-MM-dd；留空 = 今天。用于演示「某一时点的有效版本」与对照实验 */
            private String asOf = "";
            public boolean isEnabled() { return enabled; }
            public void setEnabled(boolean enabled) { this.enabled = enabled; }
            public String getAsOf() { return asOf; }
            public void setAsOf(String asOf) { this.asOf = asOf; }
        }

        /** BM25 + 向量混合检索（v1.1） */
        public static class Hybrid {
            private boolean enabled = true;
            /** 每路先召回多少条，再融合 */
            private int candidates = 20;
            /** RRF 的 k，原论文经验值 60 */
            private int rrfK = 60;
            public boolean isEnabled() { return enabled; }
            public void setEnabled(boolean enabled) { this.enabled = enabled; }
            public int getCandidates() { return candidates; }
            public void setCandidates(int candidates) { this.candidates = candidates; }
            public int getRrfK() { return rrfK; }
            public void setRrfK(int rrfK) { this.rrfK = rrfK; }
        }
    }

    public static class Prompt {
        private int maxContextChars = 4000;
        public int getMaxContextChars() { return maxContextChars; }
        public void setMaxContextChars(int maxContextChars) { this.maxContextChars = maxContextChars; }
    }

    public static class Llm {
        /** openai-compat | stub */
        private String mode = "openai-compat";
        private String baseUrl = "https://api.deepseek.com";
        private String apiKey = "";
        private String model = "deepseek-chat";
        private double temperature = 0.0;
        private int maxTokens = 800;
        private int timeoutSeconds = 60;
        private boolean jsonMode = true;
        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public double getTemperature() { return temperature; }
        public void setTemperature(double temperature) { this.temperature = temperature; }
        public int getMaxTokens() { return maxTokens; }
        public void setMaxTokens(int maxTokens) { this.maxTokens = maxTokens; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public boolean isJsonMode() { return jsonMode; }
        public void setJsonMode(boolean jsonMode) { this.jsonMode = jsonMode; }
    }

    public static class Embedding {
        /** openai-compat | stub */
        private String mode = "openai-compat";
        private String baseUrl = "https://api.siliconflow.cn";
        private String apiKey = "";
        private String model = "BAAI/bge-m3";
        private int dimensions = 1024;
        private int batchSize = 16;
        private int timeoutSeconds = 60;
        private String cacheFile = "./data/tmp/embedding-cache.jsonl";
        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public int getDimensions() { return dimensions; }
        public void setDimensions(int dimensions) { this.dimensions = dimensions; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public String getCacheFile() { return cacheFile; }
        public void setCacheFile(String cacheFile) { this.cacheFile = cacheFile; }
    }

    public static class Table {
        private boolean enabled = true;
        private String python = "./.venv/bin/python3";
        private String script = "./scripts/tables_extract.py";
        private int timeoutSeconds = 180;
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getPython() { return python; }
        public void setPython(String python) { this.python = python; }
        public String getScript() { return script; }
        public void setScript(String script) { this.script = script; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
    }

    public static class Cite {
        private int minQuoteChars = 6;
        private int maxRetry = 1;
        public int getMinQuoteChars() { return minQuoteChars; }
        public void setMinQuoteChars(int minQuoteChars) { this.minQuoteChars = minQuoteChars; }
        public int getMaxRetry() { return maxRetry; }
        public void setMaxRetry(int maxRetry) { this.maxRetry = maxRetry; }
    }

    public static class Eval {
        private String cases = "./eval/cases.jsonl";
        private String report = "./eval/report.md";
        private String outputJson = "./eval/out/latest.json";
        public String getCases() { return cases; }
        public void setCases(String cases) { this.cases = cases; }
        public String getReport() { return report; }
        public void setReport(String report) { this.report = report; }
        public String getOutputJson() { return outputJson; }
        public void setOutputJson(String outputJson) { this.outputJson = outputJson; }
    }

    public static class Pricing {
        private double inputPerMtok = 2.0;
        private double outputPerMtok = 8.0;
        public double getInputPerMtok() { return inputPerMtok; }
        public void setInputPerMtok(double inputPerMtok) { this.inputPerMtok = inputPerMtok; }
        public double getOutputPerMtok() { return outputPerMtok; }
        public void setOutputPerMtok(double outputPerMtok) { this.outputPerMtok = outputPerMtok; }
    }
}

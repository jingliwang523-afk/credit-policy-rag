package com.wjl.rag.llm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OpenAiCompatEmbeddingModelTest {

    @Test
    @DisplayName("base-url 不带 /v1 时补上")
    void appendsV1() {
        assertThat(OpenAiCompatEmbeddingModel.joinUrl("https://api.siliconflow.cn", "/v1/embeddings"))
                .isEqualTo("https://api.siliconflow.cn/v1/embeddings");
        assertThat(OpenAiCompatEmbeddingModel.joinUrl("https://api.deepseek.com", "/v1/chat/completions"))
                .isEqualTo("https://api.deepseek.com/v1/chat/completions");
    }

    @Test
    @DisplayName("base-url 已带 /v1 时不重复拼接")
    void doesNotDoubleV1() {
        assertThat(OpenAiCompatEmbeddingModel.joinUrl("https://api.deepseek.com/v1", "/v1/chat/completions"))
                .isEqualTo("https://api.deepseek.com/v1/chat/completions");
    }

    @Test
    @DisplayName("结尾多余的斜杠被去掉")
    void trimsTrailingSlash() {
        assertThat(OpenAiCompatEmbeddingModel.joinUrl("http://localhost:11434/v1/", "/v1/embeddings"))
                .isEqualTo("http://localhost:11434/v1/embeddings");
    }
}

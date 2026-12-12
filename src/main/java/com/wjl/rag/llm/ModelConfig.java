package com.wjl.rag.llm;

import com.wjl.rag.infra.JsonHttpClient;
import com.wjl.rag.infra.RagProperties;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 模型装配：同一套上层代码，通过 {@code rag.*.mode} 在「真实 API」和「无 Key 假模型」之间切换。
 *
 * <p>用 {@code @ConditionalOnProperty} 而不是 Spring profile，是因为这两个开关是
 * 正交的（可能聊天用真模型、embedding 用 stub 省配额），profile 表达不了组合。
 */
@Configuration
public class ModelConfig {

    @Bean
    @ConditionalOnProperty(prefix = "rag.llm", name = "mode", havingValue = "stub")
    public ChatModel stubChatModel(RagProperties props) {
        return new StubChatModel(props.getLlm());
    }

    @Bean
    @ConditionalOnProperty(prefix = "rag.llm", name = "mode", havingValue = "openai-compat",
            matchIfMissing = true)
    public ChatModel openAiCompatChatModel(JsonHttpClient http, RagProperties props) {
        return new OpenAiCompatChatModel(http, props.getLlm());
    }

    @Bean
    @ConditionalOnProperty(prefix = "rag.embedding", name = "mode", havingValue = "stub")
    public EmbeddingModel stubEmbeddingModel(RagProperties props) {
        return new StubEmbeddingModel(props.getEmbedding());
    }

    @Bean
    @ConditionalOnProperty(prefix = "rag.embedding", name = "mode", havingValue = "openai-compat",
            matchIfMissing = true)
    public EmbeddingModel openAiCompatEmbeddingModel(JsonHttpClient http, EmbeddingCache cache,
                                                     RagProperties props) {
        return new OpenAiCompatEmbeddingModel(http, cache, props.getEmbedding());
    }

    @Bean
    public ChatClient chatClient(ChatModel chatModel) {
        return ChatClient.builder(chatModel).build();
    }
}

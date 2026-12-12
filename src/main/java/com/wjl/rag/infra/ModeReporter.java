package com.wjl.rag.infra;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.wjl.rag.ingest.EmbeddingGuard;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时把「现在用的是真模型还是假模型」用警告框打出来。
 *
 * <p>为什么值得单独一个类：这套工程为了「无 Key 也能验证链路」内置了 stub 模式，
 * 而 stub 模式的问题是<b>看起来一切正常</b>——接口有响应、引用能校验、报告有数字。
 * 一旦演示时忘了切回真实模式，讲的就是一组假指标。这个横幅是最后一道人工防线，
 * 配合 {@code /api/health} 的 {@code llm_mode} 字段和一个开机自检脚本使用。
 */
@Component
public class ModeReporter implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ModeReporter.class);

    private final RagProperties props;
    private final EmbeddingGuard embeddingGuard;

    public ModeReporter(RagProperties props, EmbeddingGuard embeddingGuard) {
        this.props = props;
        this.embeddingGuard = embeddingGuard;
    }

    @Override
    public void run(ApplicationArguments args) {
        String llm = props.getLlm().getMode();
        String embedding = props.getEmbedding().getMode();
        // 启动即校验向量指纹：换 embedding 而没重新入库，是静默失败，必须在这里挡住
        embeddingGuard.verify();

        boolean stubLlm = "stub".equalsIgnoreCase(llm);
        boolean stubEmbedding = "stub".equalsIgnoreCase(embedding);

        if (stubLlm || stubEmbedding) {
            log.warn("""
                    ============================================================
                      ⚠ 当前是 STUB 模式（无 Key 联调），不是真实问答
                        LLM       : {}
                        Embedding : {}
                      这个模式下答案不理解问题、指标没有任何意义。
                      面试/演示前必须确认 /api/health 里兩個 mode 都是 openai-compat。
                    ============================================================""",
                    llm, embedding);
            return;
        }

        log.info("""
                ============================================================
                  真实模式
                    LLM       : {} / {}
                    Embedding : {} / {}（{} 维）
                  /api/health 可复核这两个 mode。
                ============================================================""",
                llm, props.getLlm().getModel(),
                embedding, props.getEmbedding().getModel(), props.getEmbedding().getDimensions());
    }
}

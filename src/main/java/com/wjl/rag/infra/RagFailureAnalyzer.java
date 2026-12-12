package com.wjl.rag.infra;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * 把 {@link RagException} 渲染成 Spring Boot 标准的「Description / Action」方块，
 * 而不是一屏 Java 堆栈。
 *
 * <p>为什么值得做：最常见的启动失败是「Key 没配」，这是**使用者问题**不是代码 bug，
 * 给他 60 行 CGLIB 代理栈只会让人以为项目坏了。这类错误应该像 IDE 报错一样，
 * 直接告诉他缺什么、去哪里配。
 *
 * <p>注册方式见 {@code src/main/resources/META-INF/spring.factories}。
 */
public class RagFailureAnalyzer extends AbstractFailureAnalyzer<RagException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, RagException cause) {
        return new FailureAnalysis(cause.getMessage(), action(cause), cause);
    }

    private static String action(RagException cause) {
        return switch (cause.getCode()) {
            case "LLM_KEY_MISSING" -> """
                    在 .env 里填 DEEPSEEK_API_KEY（platform.deepseek.com 注册并充值 10 元就够）。
                    如果只想先验证工程链路，执行 ./scripts/set-mode.sh stub。""";
            case "EMBEDDING_KEY_MISSING" -> """
                    在 .env 里填 EMBEDDING_API_KEY（cloud.siliconflow.cn 注册，bge-m3 有免费额度）。
                    或者执行 ./scripts/set-mode.sh ollama 改用本地 bge-m3；
                    也可以 ./scripts/set-mode.sh stub 先验证工程链路。""";
            case "EMBEDDING_MISMATCH" -> """
                    库里的向量是另一套 embedding 生成的。两条路：
                      ./scripts/reset.sh                    清库后重新导入（推荐）
                      或者把 .env 的 EMBEDDING_* 改回原来那套配置""";
            default -> "查看上方日志中 com.wjl.rag 的 DEBUG 输出定位问题。";
        };
    }
}

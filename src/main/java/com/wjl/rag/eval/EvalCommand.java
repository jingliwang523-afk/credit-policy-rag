package com.wjl.rag.eval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 命令行入口：{@code java -jar app.jar --run-eval}（或 {@code ./scripts/eval.sh}）。
 *
 * <p>为什么用 ApplicationRunner 而不是加一个 {@code POST /api/eval/run}：
 * PRD §7 明确「只有 3 个接口，不加任何看起来完整的多余接口」。
 * 评测是开发者动作，不是产品功能，不该出现在 API 表面。
 */
@Component
public class EvalCommand implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(EvalCommand.class);

    private final EvalRunner runner;
    private final EvalReportWriter writer;

    public EvalCommand(EvalRunner runner, EvalReportWriter writer) {
        this.runner = runner;
        this.writer = writer;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!args.containsOption("run-eval")) {
            return;
        }
        int exitCode = 0;
        try {
            EvalReport report = runner.run();
            writer.write(report);
        } catch (RuntimeException e) {
            log.error("评测失败：{}", e.getMessage(), e);
            exitCode = 1;
        }
        System.exit(exitCode);
    }
}

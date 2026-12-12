package com.wjl.rag;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 授信政策智能问答系统（MVP）。
 *
 * <p>启动：{@code docker compose up} 或 {@code ./mvnw spring-boot:run}。
 * 跑评测：{@code ./scripts/eval.sh}（等价于带 {@code --run-eval} 启动）。
 */
@SpringBootApplication
@ConfigurationPropertiesScan("com.wjl.rag.infra")
@MapperScan("com.wjl.rag.repo")
public class RagApplication {

    public static void main(String[] args) {
        SpringApplication.run(RagApplication.class, args);
    }
}

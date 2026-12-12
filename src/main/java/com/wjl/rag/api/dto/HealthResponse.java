package com.wjl.rag.api.dto;

public record HealthResponse(String status, int clauses, String llmMode, String embeddingMode) {
}

package com.example.ragbot.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 检索调试用的可选参数覆盖。
 * 所有字段均可为 null：null 表示沿用 application.yml 中的全局默认配置。
 * 由 /api/chat/retrieve 与 /api/chat/stream 共同透传，覆盖全局检索配置。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RetrievalOptions(
        Integer topK,                // 最终返回条数
        Integer candidateK,          // 每路召回的候选数量
        Double similarityThreshold,  // 向量相似度阈值
        String fusion,               // RRF / WEIGHTED
        Integer rrfK,                // RRF 平滑常数 k
        Double vectorWeight,         // 加权融合时向量权重
        Double bm25Weight,           // 加权融合时 BM25 权重
        Boolean rerankEnabled,       // 本次是否启用 rerank
        String mode                  // 检索方式：hybrid / vector(semantic) / bm25(fulltext)
) {
    public static RetrievalOptions defaults() {
        return new RetrievalOptions(null, null, null, null, null, null, null, null, null);
    }
}

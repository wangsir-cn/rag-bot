package com.example.ragbot.agent.tools;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 知识库检索工具（RAG）—— 调用现有 rag-bot 后端的检索 API
 */
@Component
public class RagQueryTools {

    private static final Logger log = LoggerFactory.getLogger(RagQueryTools.class);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Value("${agent.rag-backend-url:http://localhost:8080}")
    private String ragBackendUrl;

    @Tool(name = "rag_query", description = "在知识库中检索相关文档片段。knowledgeBaseId 是知识库 ID，query 是检索问题。返回相关文档片段。")
    public String ragQuery(
            @ToolParam(name = "query", description = "检索问题") String query,
            @ToolParam(name = "knowledgeBaseId", description = "知识库 ID（UUID）") String knowledgeBaseId,
            @ToolParam(name = "topK", description = "返回结果数，默认 5") Integer topK) {
        int k = topK != null ? topK : 5;
        log.info("RAG query: kb={}, query={}", knowledgeBaseId, query);
        try {
            // 调用 rag-bot 的调试检索接口（无需登录态的检索接口）
            String url = ragBackendUrl + "/api/kb/" + knowledgeBaseId + "/search?query="
                    + java.net.URLEncoder.encode(query, "UTF-8") + "&topK=" + k;
            // 简化：直接调 chat 接口的检索逻辑。这里用 fetch 方式调用调试接口。
            // 实际生产中应注入 RagService 直接调用
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body();
            if (body == null || body.isEmpty() || response.statusCode() != 200) {
                return "检索失败（HTTP " + response.statusCode() + "）: " + (body != null ? body.substring(0, Math.min(body.length(), 500)) : "空");
            }
            // 简化解析 JSON
            return body.length() > 6000 ? body.substring(0, 6000) + "\n...(截断)" : body;
        } catch (Exception e) {
            log.error("RAG query failed", e);
            return "知识库检索失败: " + e.getMessage();
        }
    }

    @Tool(name = "list_knowledge_bases", description = "列出可用的知识库。")
    public String listKnowledgeBases() {
        try {
            String url = ragBackendUrl + "/api/kb";
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? response.body() : "获取知识库列表失败";
        } catch (Exception e) {
            return "获取失败: " + e.getMessage();
        }
    }
}

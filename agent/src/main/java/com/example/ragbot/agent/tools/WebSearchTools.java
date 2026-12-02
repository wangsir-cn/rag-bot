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
 * Web 搜索工具（通过 DuckDuckGo HTML 接口，无需 API key）
 */
@Component
public class WebSearchTools {

    private static final Logger log = LoggerFactory.getLogger(WebSearchTools.class);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Value("${agent.websearch.provider:duckduckgo}")
    private String provider;

    @Tool(name = "web_search", description = "搜索互联网获取信息。query 是搜索关键词，返回标题+摘要+URL 列表。")
    public String webSearch(
            @ToolParam(name = "query", description = "搜索关键词") String query,
            @ToolParam(name = "maxResults", description = "返回结果数，默认 5") Integer maxResults) {
        int max = maxResults != null ? maxResults : 5;
        log.info("Web search: {} (max {})", query, max);
        try {
            // DuckDuckGo HTML endpoint
            String url = "https://html.duckduckgo.com/html/?q=" + java.net.URLEncoder.encode(query, "UTF-8");
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AgentBot/1.0")
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body();
            if (body == null || body.isEmpty()) {
                return "搜索无结果";
            }

            // Parse DuckDuckGo HTML results
            java.util.List<String> results = new java.util.ArrayList<>();
            int idx = 0;
            int pos = 0;
            while ((pos = body.indexOf("result__a", pos)) != -1 && idx < max) {
                int hrefStart = body.indexOf("href=\"", pos);
                int hrefEnd = body.indexOf("\"", hrefStart + 6);
                if (hrefStart < 0 || hrefEnd < 0) { pos++; continue; }
                String href = body.substring(hrefStart + 6, hrefEnd);

                int titleEnd = body.indexOf("</a>", hrefEnd);
                String title = body.substring(hrefEnd + 1, titleEnd).replaceAll("<[^>]+>", "").trim();

                // snippet
                int snipStart = body.indexOf("result__snippet", pos);
                String snippet = "";
                if (snipStart > 0 && snipStart < pos + 2000) {
                    int snipTagEnd = body.indexOf(">", snipStart) + 1;
                    int snipEnd = body.indexOf("</a>", snipTagEnd);
                    if (snipEnd > snipTagEnd) {
                        snippet = body.substring(snipTagEnd, snipEnd).replaceAll("<[^>]+>", "").trim();
                    }
                }
                results.add("[" + (idx + 1) + "] " + title + "\n    URL: " + href + "\n    " + snippet);
                idx++;
                pos = titleEnd + 4;
            }
            return results.isEmpty() ? "搜索无结果（可能被限流，稍后重试）" : String.join("\n", results);
        } catch (Exception e) {
            log.error("Web search failed", e);
            return "搜索失败: " + e.getMessage();
        }
    }
}

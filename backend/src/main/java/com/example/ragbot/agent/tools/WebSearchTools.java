package com.example.ragbot.agent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Web 搜索工具
 * - Tavily（配了 TAVILY_API_KEY 时用，质量高）
 * - DuckDuckGo（无 key 时兜底，免费）
 */
@Component
public class WebSearchTools {

    private static final Logger log = LoggerFactory.getLogger(WebSearchTools.class);
    private static final ObjectMapper mapper = new ObjectMapper();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Value("${TAVILY_API_KEY:}")
    private String tavilyApiKey;

    @PostConstruct
    public void init() {
        if (isTavilyConfigured()) {
            // 只打印前缀，避免把完整 key 写进日志
            log.info("WebSearchTools: Tavily 已启用（key={}...）",
                    tavilyApiKey.substring(0, Math.min(8, tavilyApiKey.length())));
        } else {
            log.warn("WebSearchTools: 未读取到 TAVILY_API_KEY，web_search 将回退到 DuckDuckGo。"
                    + "请确认项目根目录 .env 中有 TAVILY_API_KEY=，且服务是从项目根或 backend/ 下启动的。");
        }
    }

    /** Tavily key 是否可用（供接口/诊断使用） */
    public boolean isTavilyConfigured() {
        return tavilyApiKey != null && !tavilyApiKey.isBlank();
    }

    /** 当前生效的搜索通道 */
    public String currentProvider() {
        return isTavilyConfigured() ? "tavily" : "duckduckgo";
    }

    @Tool(name = "web_search", description = "搜索互联网获取信息。query 是搜索关键词，返回标题+摘要+URL 列表。")
    public String webSearch(
            @ToolParam(name = "query", description = "搜索关键词") String query,
            @ToolParam(name = "maxResults", description = "返回结果数，默认 5") Integer maxResults) {
        int max = maxResults != null ? maxResults : 5;
        log.info("Web search: {} (max {})", query, max);

        if (isTavilyConfigured()) {
            return tavilySearch(query, max);
        }
        return duckDuckGoSearch(query, max);
    }

    /** Tavily API（https://tavily.com） */
    private String tavilySearch(String query, int max) {
        try {
            String url = "https://api.tavily.com/search";
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("query", query);
            payload.put("max_results", max);
            payload.put("search_depth", "advanced");
            payload.put("include_answer", true);
            String body = mapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    // 新版 Tavily 用 Bearer 鉴权；老接口读 body 里的 api_key，两个都带上更稳
                    .header("Authorization", "Bearer " + tavilyApiKey.trim())
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                return "Tavily 鉴权失败（HTTP " + response.statusCode() + "）：API Key 无效或已失效，请到 tavily.com 重新生成后更新 .env";
            }
            if (response.statusCode() == 432 || response.statusCode() == 429) {
                return "Tavily 额度已用尽或请求过于频繁（HTTP " + response.statusCode() + "），请稍后重试或更换 Key";
            }
            if (response.statusCode() != 200) {
                return "Tavily 搜索失败（HTTP " + response.statusCode() + "）: "
                        + (response.body() != null ? response.body().substring(0, Math.min(300, response.body().length())) : "");
            }
            JsonNode root = mapper.readTree(response.body());
            List<String> results = new ArrayList<>();
            JsonNode items = root.path("results");
            if (items.isArray()) {
                int idx = 0;
                for (JsonNode item : items) {
                    if (idx >= max) break;
                    String title = item.path("title").asText("");
                    String url2 = item.path("url").asText("");
                    String snippet = item.path("content").asText("");
                    results.add("[" + (idx + 1) + "] " + title + "\n    URL: " + url2 + "\n    " + snippet);
                    idx++;
                }
            }
            if (results.isEmpty()) return "搜索无结果";
            String answer = root.path("answer").asText("");
            if (!answer.isBlank()) {
                return "摘要：" + answer + "\n\n" + String.join("\n", results);
            }
            return String.join("\n", results);
        } catch (Exception e) {
            log.error("Tavily search failed", e);
            return "搜索失败: " + e.getMessage();
        }
    }

    /** DuckDuckGo HTML（免费兜底） */
    private String duckDuckGoSearch(String query, int max) {
        try {
            String url = "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8);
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

            List<String> results = new ArrayList<>();
            int idx = 0;
            int pos = 0;
            while ((pos = body.indexOf("result__a", pos)) != -1 && idx < max) {
                int hrefStart = body.indexOf("href=\"", pos);
                int hrefEnd = body.indexOf("\"", hrefStart + 6);
                if (hrefStart < 0 || hrefEnd < 0) { pos++; continue; }
                String href = body.substring(hrefStart + 6, hrefEnd);

                int titleEnd = body.indexOf("</a>", hrefEnd);
                String title = body.substring(hrefEnd + 1, titleEnd).replaceAll("<[^>]+>", "").trim();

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

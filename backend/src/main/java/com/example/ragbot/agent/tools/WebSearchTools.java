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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Web 搜索工具
 * - Tavily（配了 TAVILY_API_KEY 时用，质量高）
 * - DuckDuckGo（无 key 时兜底，免费）
 *
 * <p>降级策略：Tavily「连着不上」或「额度用尽」累计到 {@code fail-threshold}（默认 3）次，
 * 就切到 DuckDuckGo，并开启一个 {@code probe-interval-seconds}（默认 300 秒）的降级窗口。
 * 窗口内所有请求直接走 DuckDuckGo，不再白等 Tavily 的超时；窗口到期后放一次请求去探测，
 * 探测成功即恢复 Tavily 并把失败计数清零，探测失败则重新开一个窗口。
 * 任何一次 Tavily 成功都会把「连续失败」计数清零，所以偶发抖动不会触发降级。</p>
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

    @Value("${agent.web-search.tavily-url:https://api.tavily.com/search}")
    private String tavilyUrl;

    @Value("${agent.web-search.duckduckgo-url:https://html.duckduckgo.com/html/}")
    private String duckDuckGoUrl;

    /** 连续失败多少次后降级到 DuckDuckGo */
    @Value("${agent.web-search.fail-threshold:3}")
    private int failThreshold = 3;

    /** 降级窗口时长（秒），窗口内直接走 DuckDuckGo，到期后放一次请求探测 Tavily */
    @Value("${agent.web-search.probe-interval-seconds:300}")
    private long probeIntervalSeconds = 300;

    /** Tavily 连续失败次数（任何一次成功即清零） */
    private final AtomicInteger tavilyConsecutiveFailures = new AtomicInteger();

    /** Tavily 降级窗口的截止时间戳（毫秒），0 表示从未降级 */
    private volatile long tavilySuspendUntil;

    @PostConstruct
    public void init() {
        if (isTavilyConfigured()) {
            // 只打印前缀，避免把完整 key 写进日志
            log.info("WebSearchTools: Tavily 已启用（key={}...），连续失败 {} 次后降级到 DuckDuckGo",
                    tavilyApiKey.substring(0, Math.min(8, tavilyApiKey.length())), failThreshold);
        } else {
            log.warn("WebSearchTools: 未读取到 TAVILY_API_KEY，web_search 将回退到 DuckDuckGo。"
                    + "请确认项目根目录 .env 中有 TAVILY_API_KEY=，且服务是从项目根或 backend/ 下启动的。");
        }
    }

    /** Tavily key 是否可用（供接口/诊断使用） */
    public boolean isTavilyConfigured() {
        return tavilyApiKey != null && !tavilyApiKey.isBlank();
    }

    /** 是否处于降级窗口内 */
    public boolean isTavilySuspended() {
        long until = tavilySuspendUntil;
        return until != 0L && System.currentTimeMillis() < until;
    }

    /** 当前生效的搜索通道 */
    public String currentProvider() {
        if (!isTavilyConfigured()) return "duckduckgo";
        return isTavilySuspended() ? "duckduckgo" : "tavily";
    }

    @Tool(name = "web_search", description = "搜索互联网获取信息。query 是搜索关键词，返回标题+摘要+URL 列表。")
    public String webSearch(
            @ToolParam(name = "query", description = "搜索关键词") String query,
            @ToolParam(name = "maxResults", description = "返回结果数，默认 5") Integer maxResults) {
        int max = maxResults != null ? maxResults : 5;
        log.info("Web search: {} (max {})", query, max);

        if (!isTavilyConfigured()) {
            return duckDuckGoSearch(query, max);
        }
        if (isTavilySuspended()) {
            log.info("Tavily 降级中（连续失败 {} 次），本次走 DuckDuckGo", tavilyConsecutiveFailures.get());
            return duckDuckGoSearch(query, max);
        }
        if (tavilySuspendUntil != 0L) {
            // 窗口已到期，放这一次请求去探测 Tavily 是否恢复
            tavilySuspendUntil = 0L;
            log.info("Tavily 降级窗口结束，发起探测请求");
        }

        TavilyOutcome outcome = tavilySearch(query, max);
        if (!outcome.channelFailure()) {
            onTavilySuccess();
            return outcome.text();
        }
        int failures = onTavilyFailure(outcome.reason());
        if (failures >= failThreshold) {
            // 达到阈值：本次已经失败，直接补一次 DuckDuckGo，别让这一轮断了结果
            return duckDuckGoSearch(query, max);
        }
        return outcome.text();
    }

    /** Tavily 调用结果：channelFailure=true 表示通道本身不可用（计入降级统计） */
    private record TavilyOutcome(String text, boolean channelFailure, String reason) {}

    /** Tavily API（https://tavily.com） */
    private TavilyOutcome tavilySearch(String query, int max) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("query", query);
            payload.put("max_results", max);
            payload.put("search_depth", "advanced");
            payload.put("include_answer", true);
            String body = mapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(tavilyUrl))
                    .header("Content-Type", "application/json")
                    // 新版 Tavily 用 Bearer 鉴权
                    .header("Authorization", "Bearer " + tavilyApiKey.trim())
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            int code = response.statusCode();
            if (code == 401 || code == 403) {
                return new TavilyOutcome("Tavily 鉴权失败（HTTP " + code
                        + "）：API Key 无效或已失效，请到 tavily.com 重新生成后更新 .env", true, "auth HTTP " + code);
            }
            if (code == 432 || code == 429) {
                return new TavilyOutcome("Tavily 额度已用尽或请求过于频繁（HTTP " + code
                        + "），已切换到备用搜索通道", true, "quota HTTP " + code);
            }
            if (code >= 500) {
                return new TavilyOutcome("Tavily 服务异常（HTTP " + code + "）", true, "server HTTP " + code);
            }
            if (code != 200) {
                // 4xx 里的参数类错误不算通道问题，不计入降级统计
                return new TavilyOutcome("Tavily 搜索失败（HTTP " + code + "）: " + truncate(response.body(), 300),
                        false, "");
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
            if (results.isEmpty()) return new TavilyOutcome("搜索无结果", false, "");
            String answer = root.path("answer").asText("");
            if (!answer.isBlank()) {
                return new TavilyOutcome("摘要：" + answer + "\n\n" + String.join("\n", results), false, "");
            }
            return new TavilyOutcome(String.join("\n", results), false, "");
        } catch (Exception e) {
            // 超时、连接失败、DNS 解析失败等都算「不通」
            log.error("Tavily search failed", e);
            return new TavilyOutcome("搜索失败: " + e.getMessage(), true, e.getClass().getSimpleName());
        }
    }

    /** DuckDuckGo HTML（免费兜底） */
    private String duckDuckGoSearch(String query, int max) {
        try {
            String url = duckDuckGoUrl + "?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8);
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

    /** Tavily 成功一次：清零连续失败计数，解除降级窗口 */
    private void onTavilySuccess() {
        tavilySuspendUntil = 0L;
        int previous = tavilyConsecutiveFailures.getAndSet(0);
        if (previous > 0) {
            log.info("Tavily 已恢复，连续失败计数由 {} 清零", previous);
        }
    }

    /** 记录一次 Tavily 失败，返回当前连续失败次数 */
    private int onTavilyFailure(String reason) {
        int failures = tavilyConsecutiveFailures.incrementAndGet();
        if (failures >= failThreshold && !isTavilySuspended()) {
            tavilySuspendUntil = System.currentTimeMillis() + probeIntervalSeconds * 1000L;
            log.warn("Tavily 连续失败 {} 次（{}），降级到 DuckDuckGo，{} 秒后重新探测",
                    failures, reason, probeIntervalSeconds);
        } else if (failures < failThreshold) {
            log.warn("Tavily 失败 {}/{}（{}），未达降级阈值", failures, failThreshold, reason);
        }
        return failures;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.substring(0, Math.min(max, s.length()));
    }
}
